package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.config.PublishTarget;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.ContentPropertyRecord;
import org.example.model.CreateDocumentResult;
import org.example.model.PublishDocumentResult;
import org.example.model.UpdateDocumentStatusResult;
import org.example.service.ContentPropertyService;
import org.example.service.DocumentCreationService;
import org.example.service.DocumentStatusService;
import org.example.service.PublicationService;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real-Confluence integration test of the {@code publish_document} business path
 * ({@link PublicationService}) against a real Confluence Data Center 8.2.3.
 *
 * <p>The test drives the business services directly (not the MCP tool handlers),
 * with a real {@link ConfluenceClient} gateway and a controlled test
 * {@link UserConfirmationProvider} — no live MCP client and no real Elicitation.
 *
 * <p>Test-data safety:
 * <ul>
 *   <li>every object created by the test carries a unique UUID suffix in its title;</li>
 *   <li>the source parent is the dedicated test drafts parent
 *       ({@code CONFLUENCE_TEST_DRAFTS_PARENT_ID}), asserted to be separate from the
 *       application drafts parent;</li>
 *   <li>the target parent is a fresh top-level page created by the test;</li>
 *   <li>the test never moves, edits or deletes pre-existing user documents; it only
 *       publishes documents it created itself;</li>
 *   <li>created objects are intentionally retained for manual inspection (their IDs are
 *       printed), because the test cannot prove ownership of any other object.</li>
 * </ul>
 *
 * <p>The test is disabled unless {@code CONFLUENCE_INTEGRATION_TEST=true}.
 */
@EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
class ConfluencePublishDocumentIT {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int PAGE_SIZE = 100;
    /** Upper bound on paginated pages to scan, guarding against runaway pagination. */
    private static final int MAX_PAGES = 1000;

    // --- 1: full happy path — publish an approved document to an allowed target ---

    @Test
    void publishesApprovedDocumentToAllowedTarget() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        ConfluenceClient client = new ConfluenceClient();
        requireIsolatedTestRoots(client, spaceKey, catalogRootId, draftsParentId);
        TemplateService templates = new TemplateService(client);
        DocumentCreationService documents = new DocumentCreationService(client, draftsParentId);
        DocumentStatusService statusService = new DocumentStatusService(client);
        ContentPropertyService properties = new ContentPropertyService(client);

        String suffix = UUID.randomUUID().toString();

        // 2: a separate target parent page (fresh, top-level, in the test space).
        String targetParentId = createTargetParent(client, spaceKey, suffix);

        // 3 & 4: a managed document with status approved, its Content Properties and
        // a valid status history (created through the real services).
        String pageId = createApprovedDocument(client, templates, documents, statusService,
                catalogRootId, draftsParentId, suffix);

        // 5: verify the original location via /child/page (not ancestors).
        assertEquals(ChildCheck.FOUND, isDirectChild(client, draftsParentId, pageId),
                "Before publication the document must be a direct child of the source parent");

        // Capture the initial state for the preservation checks.
        ContentPropertyRecord docBefore = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY);
        ContentPropertyRecord historyBefore = properties.get(pageId, DocumentCreationService.HISTORY_PROPERTY);
        List<String> attachmentsBefore = attachmentFingerprints(client, pageId);

        // 6: publish with confirmation through a controlled test provider.
        // The target is allowed through the same allowlist mechanism that
        // CONFLUENCE_PUBLISH_TARGETS populates in production.
        PublicationService publication = new PublicationService(
                client, List.of(new PublishTarget(spaceKey, targetParentId)));
        PublishDocumentResult result =
                publication.publishDocument(pageId, spaceKey, targetParentId, confirmingProvider());

        // 7: success=true, code=OK.
        assertTrue(result.success(), "publish must succeed: " + result.code() + " / " + result.error_message());
        assertEquals("OK", result.code());
        assertEquals("approved", result.from_status());
        assertEquals("published", result.to_status());
        assertEquals(pageId, result.page_id());
        assertEquals(targetParentId, result.target_parent_page_id());
        assertFalse(result.completed_steps().isEmpty(), "A successful publication must record its completed steps");
        assertTrue(result.completed_steps().contains("clear_pending_publication"),
                "A successful publication must complete the pending-marker cleanup step");

        // 8: the new parent, verified via /child/page (not only ancestors).
        assertEquals(ChildCheck.FOUND, isDirectChild(client, targetParentId, pageId),
                "After publication the document must be a direct child of the target parent");
        assertEquals(ChildCheck.NOT_FOUND, isDirectChild(client, draftsParentId, pageId),
                "After publication the document must no longer be a child of the source parent");

        // 9: status published and publishedAt set; the page version was incremented by the move.
        ContentPropertyRecord docAfter = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY);
        assertEquals("published", docAfter.value().path("status").asText());
        assertTrue(docAfter.value().path("publishedAt").isTextual(), "publishedAt must be set");
        Instant.parse(docAfter.value().path("publishedAt").asText());
        assertEquals(docBefore.value().path("currentPageVersion").asInt() + 1,
                docAfter.value().path("currentPageVersion").asInt(),
                "The move must increment the page version exactly once");

        // 10: the publication event is recorded in the history (last event, matching eventId).
        ContentPropertyRecord historyAfter = properties.get(pageId, DocumentCreationService.HISTORY_PROPERTY);
        JsonNode events = historyAfter.value().path("events");
        assertTrue(events.isArray() && !events.isEmpty(), "The status history must not be empty");
        JsonNode lastEvent = events.get(events.size() - 1);
        assertEquals("approved", lastEvent.path("fromStatus").asText());
        assertEquals("published", lastEvent.path("toStatus").asText());
        assertEquals("user-confirmed", lastEvent.path("actorType").asText());
        assertEquals(result.event_id(), lastEvent.path("eventId").asText(),
                "The history event must carry the same eventId as the result");

        // 11: no pendingPublication marker remains.
        assertFalse(docAfter.value().has("pendingPublication"),
                "A successful publication must clear the pendingPublication marker");

        // 12: Content Properties and attachments are preserved.
        assertEquals(docBefore.id(), docAfter.id(), "The ai-document property ID must be preserved");
        assertEquals(docBefore.key(), docAfter.key(), "The ai-document property key must be preserved");
        assertEquals(historyBefore.id(), historyAfter.id(), "The history property ID must be preserved");
        assertEquals(historyBefore.key(), historyAfter.key(), "The history property key must be preserved");
        assertEquals(attachmentsBefore, attachmentFingerprints(client, pageId),
                "The attachments must be preserved after the move");

        // End-to-end: get_document_metadata reports the published, consistent document.
        JsonNode metadata = documents.getDocumentMetadata(pageId);
        assertTrue(metadata.path("is_managed_document").asBoolean());
        assertEquals("published", metadata.path("status").asText());
        assertTrue(metadata.path("version_consistent").asBoolean(),
                "After publication the document must be version-consistent");
        assertTrue(metadata.path("history_consistent").asBoolean(),
                "After publication the status history must be reported as consistent");

        System.out.println("[integration] Publish IT left published document " + pageId
                + " under target parent " + targetParentId + " (space " + spaceKey
                + ") for manual inspection.");
    }

    // --- 2: unknown target page — rejected before any write ---

    @Test
    void rejectsUnknownTargetPageWithoutWrites() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        ConfluenceClient client = new ConfluenceClient();
        requireIsolatedTestRoots(client, spaceKey, catalogRootId, draftsParentId);
        TemplateService templates = new TemplateService(client);
        DocumentCreationService documents = new DocumentCreationService(client, draftsParentId);
        DocumentStatusService statusService = new DocumentStatusService(client);
        ContentPropertyService properties = new ContentPropertyService(client);

        String suffix = UUID.randomUUID().toString();
        String pageId = createApprovedDocument(client, templates, documents, statusService,
                catalogRootId, draftsParentId, suffix);

        // A target that is allowed by the allowlist but does not exist in Confluence.
        String unknownTargetId = findNonExistentPageId(client);
        PublicationService publication = new PublicationService(
                client, List.of(new PublishTarget(spaceKey, unknownTargetId)));
        PublishDocumentResult result = publication.publishDocument(
                pageId, spaceKey, unknownTargetId, confirmingProvider());

        assertFalse(result.success());
        assertEquals("TARGET_PAGE_NOT_FOUND", result.code());

        // No writes: the document is unchanged and still under the source parent.
        ContentPropertyRecord doc = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY);
        assertEquals("approved", doc.value().path("status").asText());
        assertFalse(doc.value().has("pendingPublication"),
                "A rejected publication must not leave a pending marker");
        assertEquals(ChildCheck.FOUND, isDirectChild(client, draftsParentId, pageId),
                "A rejected publication must not move the document");

        System.out.println("[integration] Publish IT (unknown target) left document " + pageId
                + " (space " + spaceKey + ") for manual inspection.");
    }

    // --- 3: declined confirmation — rejected before any write ---

    @Test
    void rejectsDeclinedConfirmationWithoutWrites() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        ConfluenceClient client = new ConfluenceClient();
        requireIsolatedTestRoots(client, spaceKey, catalogRootId, draftsParentId);
        TemplateService templates = new TemplateService(client);
        DocumentCreationService documents = new DocumentCreationService(client, draftsParentId);
        DocumentStatusService statusService = new DocumentStatusService(client);
        ContentPropertyService properties = new ContentPropertyService(client);

        String suffix = UUID.randomUUID().toString();
        String pageId = createApprovedDocument(client, templates, documents, statusService,
                catalogRootId, draftsParentId, suffix);
        String targetParentId = createTargetParent(client, spaceKey, suffix);

        PublicationService publication = new PublicationService(
                client, List.of(new PublishTarget(spaceKey, targetParentId)));
        PublishDocumentResult result = publication.publishDocument(
                pageId, spaceKey, targetParentId, decliningProvider());

        assertFalse(result.success());
        assertEquals("DECLINED_BY_USER", result.code());
        assertEquals("DECLINED_BY_USER", result.confirmation_outcome());

        // No writes: the document is unchanged and still under the source parent.
        ContentPropertyRecord doc = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY);
        assertEquals("approved", doc.value().path("status").asText());
        assertFalse(doc.value().has("pendingPublication"),
                "A declined publication must not leave a pending marker");
        assertEquals(ChildCheck.FOUND, isDirectChild(client, draftsParentId, pageId),
                "A declined publication must not move the document");
        assertEquals(ChildCheck.NOT_FOUND, isDirectChild(client, targetParentId, pageId),
                "A declined publication must not place the document under the target");

        System.out.println("[integration] Publish IT (declined) left document " + pageId
                + " and target parent " + targetParentId + " (space " + spaceKey
                + ") for manual inspection.");
    }

    // --- 4: target not in the allowlist — rejected before any Confluence call ---

    @Test
    void rejectsTargetNotInAllowlist() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");

        // The requested target is not in the allowlist (which contains a different pair).
        PublicationService publication = new PublicationService(
                new ConfluenceClient(), List.of(new PublishTarget(spaceKey, "111111")));
        PublishDocumentResult result = publication.publishDocument(
                "222222", spaceKey, "333333", confirmingProvider());

        assertFalse(result.success());
        assertEquals("PUBLISH_TARGET_NOT_ALLOWED", result.code());
    }

    // --- helpers ---

    /**
     * Creates a managed document under the test drafts parent and drives it to
     * {@code approved} through the real status-transition service, producing a valid
     * status history. Returns the created page ID.
     */
    private String createApprovedDocument(ConfluenceClient client, TemplateService templates,
                                          DocumentCreationService documents, DocumentStatusService statusService,
                                          String catalogRootId, String draftsParentId, String suffix)
            throws Exception {
        JsonNode template = selectActiveTemplate(client, templates, catalogRootId);
        String templateId = template.path("id").asText();
        int templateVersion = MAPPER.readTree(client.getPage(templateId))
                .path("version").path("number").asInt(-1);
        assertTrue(templateVersion >= 1, "The selected template must expose its page version");

        String title = "Publish IT document " + suffix;
        String content = "<h1>Publish IT document</h1><p>suffix " + suffix + "</p>";

        CreateDocumentResult created = documents.createDocument(title, templateId, templateVersion, content, false);
        assertTrue(created.success(), "create_document failed: " + created.error_code()
                + " / " + created.error_message());
        String pageId = created.page_id();
        assertTrue(pageId.matches("\\d+"), "create_document must return a numeric page_id");
        logCreatedObject(suffix, "managed document", pageId, created.space_key(), title);

        UpdateDocumentStatusResult toReview =
                statusService.updateDocumentStatus(pageId, "review", null, confirmingProvider());
        assertTrue(toReview.success(), "draft->review failed: " + toReview.code()
                + " / " + toReview.error_message());

        UpdateDocumentStatusResult toApproved =
                statusService.updateDocumentStatus(pageId, "approved", null, confirmingProvider());
        assertTrue(toApproved.success(), "review->approved failed: " + toApproved.code()
                + " / " + toApproved.error_message());

        return pageId;
    }

    /** Creates a fresh top-level page in the given space and returns its ID. */
    private String createTargetParent(ConfluenceClient client, String spaceKey, String suffix) throws Exception {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("type", "page");
        payload.put("title", "Publish IT target parent " + suffix);
        payload.putObject("space").put("key", spaceKey);
        ObjectNode storage = payload.putObject("body").putObject("storage");
        storage.put("value", "<p>Publish IT target parent " + suffix + "</p>");
        storage.put("representation", "storage");

        JsonNode created = MAPPER.readTree(client.createPage(MAPPER.writeValueAsString(payload)));
        String id = created.path("id").asText("");
        assertTrue(id.matches("\\d+"), "target parent creation must return a numeric page ID");
        logCreatedObject(suffix, "target parent", id, spaceKey, "Publish IT target parent " + suffix);
        return id;
    }

    private JsonNode selectActiveTemplate(ConfluenceClient client, TemplateService templates, String catalogRootId)
            throws Exception {
        JsonNode results = MAPPER.readTree(templates.listTemplates(catalogRootId, 0, PAGE_SIZE)).path("results");
        assertTrue(results.isArray() && !results.isEmpty(),
                "The configured test template catalog must contain at least one active template");
        String requestedType = optionalEnv("CONFLUENCE_TEST_TEMPLATE_TYPE");
        for (JsonNode candidate : results) {
            JsonNode property = MAPPER.readTree(client.getContentProperty(
                    candidate.path("id").asText(), DocumentCreationService.TEMPLATE_PROPERTY));
            String type = property.path("value").path("templateType").asText("");
            if (requestedType == null || requestedType.equals(type)) {
                return candidate;
            }
        }
        fail("No active template in the test catalog has templateType=" + requestedType);
        return null;
    }

    /**
     * Checks whether {@code pageId} is a direct child of {@code parentId} using full
     * {@code /child/page} pagination — the same source of truth the service uses, not
     * the {@code ancestors} field.
     */
    private ChildCheck isDirectChild(ConfluenceClient client, String parentId, String pageId) throws Exception {
        int start = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            JsonNode response = MAPPER.readTree(client.listChildPages(parentId, start, PAGE_SIZE));
            JsonNode results = response.path("results");
            if (!results.isArray()) {
                throw new IllegalStateException("Unexpected /child/page response for parent " + parentId);
            }
            for (JsonNode child : results) {
                if (pageId.equals(child.path("id").asText())) {
                    return ChildCheck.FOUND;
                }
            }
            if (results.size() < PAGE_SIZE) {
                return ChildCheck.NOT_FOUND;
            }
            if ((long) start + PAGE_SIZE < 0) {
                throw new IllegalStateException("Offset overflow while paginating /child/page for parent " + parentId);
            }
            start += PAGE_SIZE;
        }
        throw new IllegalStateException("Exceeded " + MAX_PAGES
                + " pages while searching /child/page for parent " + parentId);
    }

    /** Stable fingerprints (id@version) of the page attachments, sorted for comparison. */
    private List<String> attachmentFingerprints(ConfluenceClient client, String pageId) throws Exception {
        List<String> fingerprints = new ArrayList<>();
        int start = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            JsonNode response = MAPPER.readTree(client.listAttachments(pageId, start, PAGE_SIZE));
            JsonNode results = response.path("results");
            if (!results.isArray()) {
                throw new IllegalStateException("Unexpected /child/attachment response for page " + pageId);
            }
            for (JsonNode att : results) {
                fingerprints.add(att.path("id").asText() + "@" + att.path("version").path("number").asInt());
            }
            if (results.size() < PAGE_SIZE) {
                fingerprints.sort(String::compareTo);
                return fingerprints;
            }
            if ((long) start + PAGE_SIZE < 0) {
                throw new IllegalStateException("Offset overflow while paginating /child/attachment for page " + pageId);
            }
            start += PAGE_SIZE;
        }
        throw new IllegalStateException("Exceeded " + MAX_PAGES
                + " pages while listing /child/attachment for page " + pageId);
    }

    /**
     * Returns a page ID confirmed absent by an unambiguous HTTP 404.
     *
     * <p>Only a 404 proves absence: a 403/401/5xx means the absence cannot be confirmed
     * (the page may exist but be inaccessible), so the test fails closed instead of
     * masking an access problem as "page not found". The number of attempts is bounded.
     */
    private String findNonExistentPageId(ConfluenceClient client) throws Exception {
        long[] candidates = {9_999_999_999L, 9_999_999_998L, 9_999_999_997L, 9_999_999_996L, 9_999_999_995L};
        for (long candidate : candidates) {
            try {
                client.getPage(String.valueOf(candidate));
                // The page exists — try the next candidate.
            } catch (ConfluenceApiException e) {
                if (e.statusCode() == 404) {
                    return String.valueOf(candidate);
                }
                throw new AssertionError("Cannot confirm absence of page " + candidate
                        + ": unexpected HTTP " + e.statusCode()
                        + ". Refusing to use an unverified target for the negative test.", e);
            }
        }
        fail("Could not confirm a non-existent page ID: all " + candidates.length
                + " candidates existed in Confluence");
        return null;
    }

    private static UserConfirmationProvider confirmingProvider() {
        return request -> ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
    }

    private static UserConfirmationProvider decliningProvider() {
        return request -> ConfirmationResult.of(ConfirmationOutcome.DECLINED_BY_USER);
    }

    /** Immediately records a created object so it stays identifiable if a later step fails. */
    private static void logCreatedObject(String runUuid, String role, String pageId, String spaceKey, String title) {
        System.out.println("[integration] Created " + role + ": run=" + runUuid
                + " pageId=" + pageId + " space=" + spaceKey + " title=" + title);
    }

    /**
     * Fails closed unless the test roots are verifiably isolated from the production roots.
     *
     * <p>The production root IDs are read from the same environment variables the
     * application uses ({@code CONFLUENCE_TEMPLATES_ROOT_ID},
     * {@code CONFLUENCE_DRAFTS_PARENT_ID}). Their absence is NOT treated as isolation:
     * without known production roots the test cannot prove it will not touch production
     * data, so the check fails.
     */
    private void requireIsolatedTestRoots(ConfluenceClient client, String spaceKey,
                                          String catalogRootId, String draftsParentId) throws Exception {
        // Production roots must be present so isolation can actually be verified.
        String prodCatalogRootId = requiredEnv("CONFLUENCE_TEMPLATES_ROOT_ID");
        String prodDraftsParentId = requiredEnv("CONFLUENCE_DRAFTS_PARENT_ID");

        // The two test roots must be distinct from each other.
        assertNotEquals(catalogRootId, draftsParentId,
                "The test template catalog root and the test drafts parent must be different pages");

        // Neither test root may coincide with a production root.
        assertNotEquals(catalogRootId, prodCatalogRootId,
                "The test template catalog root must not be the production template catalog root");
        assertNotEquals(catalogRootId, prodDraftsParentId,
                "The test template catalog root must not be the production drafts parent");
        assertNotEquals(draftsParentId, prodCatalogRootId,
                "The test drafts parent must not be the production template catalog root");
        assertNotEquals(draftsParentId, prodDraftsParentId,
                "The test drafts parent must not be the production drafts parent");

        // Both test roots must exist, be pages, and live in the expected test space.
        assertTestRootPage(client, spaceKey, catalogRootId, "the test template catalog root");
        assertTestRootPage(client, spaceKey, draftsParentId, "the test drafts parent");
    }

    /** Verifies a test root exists, is a page, and belongs to the expected test space. */
    private void assertTestRootPage(ConfluenceClient client, String spaceKey, String pageId, String role)
            throws Exception {
        JsonNode page = MAPPER.readTree(client.getPage(pageId));
        assertEquals("page", page.path("type").asText(), role + " must be a page");
        assertEquals(spaceKey, page.path("space").path("key").asText(),
                role + " must belong to the test space " + spaceKey);
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        assertNotNull(value, "Environment variable is not set: " + name);
        assertFalse(value.isBlank(), "Environment variable must not be blank: " + name);
        return value.trim();
    }

    private static String optionalEnv(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private enum ChildCheck {
        FOUND, NOT_FOUND
    }
}
