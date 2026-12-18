package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.config.ConfluenceConfig;
import org.example.config.PublishTarget;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.CreateDocumentResult;
import org.example.model.DocumentUpdateResult;
import org.example.model.PublishDocumentResult;
import org.example.service.ContentPropertyService;
import org.example.service.DocumentCreationService;
import org.example.service.DocumentMetadataValidator;
import org.example.service.DocumentUpdateService;
import org.example.service.DraftDiscardService;
import org.example.service.DraftVersionSyncService;
import org.example.service.PublicationService;
import org.example.service.StatusHistoryValidator;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Live, end-to-end lifecycle test against an isolated Confluence test hierarchy.
 * It exercises real REST operations and substitutes only the MCP Elicitation UI
 * with deterministic confirming/declining providers.
 *
 * Successful runs trash every page they created and verify each deletion with GET 404.
 * Failed runs retain all known page IDs for diagnosis.
 */
class ConfluenceDocumentLifecycleIT {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void completesFullDocumentLifecycleAndSafetyBranches() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");
        String publishParentId = requiredEnv("CONFLUENCE_TEST_PUBLISH_PARENT_ID");
        assertTrue(catalogRootId.matches("\\d+") && draftsParentId.matches("\\d+")
                && publishParentId.matches("\\d+"), "Test hierarchy page IDs must be numeric");
        assertNotEquals(optionalEnv("CONFLUENCE_TEMPLATES_ROOT_ID"), catalogRootId,
                "Test template catalog must be isolated from the application catalog");
        assertNotEquals(optionalEnv("CONFLUENCE_DRAFTS_PARENT_ID"), draftsParentId,
                "Test drafts parent must be isolated from the application drafts parent");

        ConfluenceClient client = new ConfluenceClient(ConfluenceConfig.fromEnvironment());
        TemplateService templates = new TemplateService(client);
        ContentPropertyService properties = new ContentPropertyService(client);
        DocumentCreationService creation = new DocumentCreationService(client, draftsParentId);
        PublicationService publication = new PublicationService(
                client, List.of(new PublishTarget(spaceKey, publishParentId)));
        DocumentUpdateService updates = new DocumentUpdateService(client, draftsParentId);
        DraftVersionSyncService sync = new DraftVersionSyncService(client);
        DraftDiscardService discard = new DraftDiscardService(client);

        assertPageInSpace(client, catalogRootId, spaceKey, "test template catalog");
        assertPageInSpace(client, draftsParentId, spaceKey, "test drafts parent");
        assertPageInSpace(client, publishParentId, spaceKey, "test publication parent");
        String templateId = selectActiveTemplate(client, templates, catalogRootId,
                optionalEnv("CONFLUENCE_TEST_TEMPLATE_TYPE"));
        int templateVersion = pageVersion(MAPPER.readTree(client.getPage(templateId)));

        String run = UUID.randomUUID().toString();
        String sourceId = null;
        String workingId = null;
        String conflictWorkingId = null;
        String discardDraftId = null;
        boolean verified = false;
        try {
            // 1. Create a managed draft and verify its initial state.
            String initialTitle = "Lifecycle E2E " + run;
            String initialBody = "<h1>Lifecycle E2E</h1><p>Initial content " + run + "</p>";
            CreateDocumentResult created = creation.createDocument(
                    initialTitle, templateId, templateVersion, initialBody, false);
            sourceId = created.page_id();
            logPage(run, "source", sourceId, created.error_code());
            assertTrue(created.success(), "create_document failed: " + created.error_code()
                    + " / " + created.error_message());
            assertManagedState(client, properties, sourceId, "draft", draftsParentId);

            // 2. Simulate a manual Confluence UI edit, then reconcile metadata without rewriting content.
            String editedDraftBody = initialBody + "<p>Manual draft edit " + run + "</p>";
            int afterManualDraftEdit = editBodyThroughRest(client, sourceId, editedDraftBody);
            var draftSync = sync.sync(sourceId);
            assertTrue(draftSync.success(), "sync_document_draft failed: " + draftSync.code()
                    + " / " + draftSync.error_message());
            assertEquals(afterManualDraftEdit, draftSync.actual_page_version());
            assertManagedState(client, properties, sourceId, "draft", draftsParentId);
            assertEquals(editedDraftBody, storageBody(MAPPER.readTree(client.getPage(sourceId))));

            // 3. Declined publication must be a no-op; accepted publication moves the same page.
            int preDeclineVersion = pageVersion(MAPPER.readTree(client.getPage(sourceId)));
            PublishDocumentResult declinedPublish = publication.publishDocument(
                    sourceId, spaceKey, publishParentId, decliningProvider());
            assertFalse(declinedPublish.success(), "Declined publication must not succeed");
            assertEquals("DECLINED_BY_USER", declinedPublish.code());
            assertEquals(preDeclineVersion, pageVersion(MAPPER.readTree(client.getPage(sourceId))));
            assertManagedState(client, properties, sourceId, "draft", draftsParentId);

            PublishDocumentResult published = publication.publishDocument(
                    sourceId, spaceKey, publishParentId, confirmingProvider());
            assertTrue(published.success(), "publish_document failed: " + published.code()
                    + " / " + published.error_message());
            assertEquals("published", published.to_status());
            assertManagedState(client, properties, sourceId, "published", publishParentId);
            JsonNode publishedBeforeUpdate = MAPPER.readTree(client.getPage(sourceId));
            String permanentUrl = permanentPageUrl(client, sourceId);
            String publishedTitle = publishedBeforeUpdate.path("title").asText();
            String publishedBody = storageBody(publishedBeforeUpdate);
            int publishedVersion = pageVersion(publishedBeforeUpdate);

            // 4. Create a working copy. It must be a draft under the isolated drafts parent.
            DocumentUpdateResult createdUpdate = updates.createDocumentUpdate(
                    sourceId, "E2E revision " + run);
            workingId = createdUpdate.working_page_id();
            logPage(run, "working-copy", workingId, createdUpdate.code());
            assertTrue(createdUpdate.success(), "create_document_update failed: " + createdUpdate.code()
                    + " / " + createdUpdate.error_message());
            assertManagedState(client, properties, workingId, "draft", draftsParentId);
            assertEquals(publishedBody, storageBody(MAPPER.readTree(client.getPage(workingId))));
            assertEquals(publishedVersion, createdUpdate.details().get("source_page_version"));

            // 5. A parent-only move of the published source after the snapshot is allowed.
            // It advances the Confluence version but must not invalidate the content baseline.
            movePageParentThroughRest(client, sourceId, catalogRootId);
            assertEquals(catalogRootId, directParentId(MAPPER.readTree(client.getPage(sourceId))));

            // 6. Simulate manual editing of the working copy and sync its page version.
            String revisedBody = publishedBody + "<p>Manual revision edit " + run + "</p>";
            String revisedTitle = publishedTitle + " revised " + run;
            int revisedWorkingVersion = editContentThroughRest(client, workingId, revisedTitle, revisedBody);
            var workingSync = sync.sync(workingId);
            assertTrue(workingSync.success(), "working-copy sync failed: " + workingSync.code()
                    + " / " + workingSync.error_message());
            assertEquals(revisedWorkingVersion, workingSync.actual_page_version());
            assertManagedState(client, properties, workingId, "draft", draftsParentId);

            // 7. Declining apply must preserve both pages; confirming applies content and trashes copy.
            DocumentUpdateResult declinedApply = updates.publishDocumentUpdate(workingId, decliningProvider());
            assertFalse(declinedApply.success(), "Declined update must not succeed");
            assertEquals("DECLINED_BY_USER", declinedApply.code());
            assertEquals(publishedBody, storageBody(MAPPER.readTree(client.getPage(sourceId))));
            assertEquals(revisedBody, storageBody(MAPPER.readTree(client.getPage(workingId))));

            DocumentUpdateResult applied = updates.publishDocumentUpdate(workingId, confirmingProvider());
            assertTrue(applied.success(), "publish_document_update failed: " + applied.code()
                    + " / " + applied.error_message() + "; details=" + applied.details());
            assertTrue(applied.applied());
            assertTrue(applied.working_copy_deleted());
            JsonNode sourceAfterApply = MAPPER.readTree(client.getPage(sourceId));
            assertEquals(sourceId, sourceAfterApply.path("id").asText());
            assertEquals(permanentUrl, permanentPageUrl(client, sourceAfterApply.path("id").asText()),
                    "The stable pageId permalink must remain unchanged after title updates");
            assertEquals(revisedBody, storageBody(sourceAfterApply));
            assertEquals(revisedTitle, sourceAfterApply.path("title").asText(),
                    "A deliberately changed working-copy title must be applied to the source");
            assertEquals(catalogRootId, directParentId(sourceAfterApply),
                    "Applying an update must preserve a parent-only move made after the snapshot");
            assertManagedState(client, properties, sourceId, "published", catalogRootId);
            assertNotFound(client, workingId, "applied working copy");
            workingId = null; // Already moved to trash and independently verified by the service.

            // 8. A source content edit after snapshot must block applying a later working copy.
            DocumentUpdateResult conflictCopy = updates.createDocumentUpdate(
                    sourceId, "Expected conflict " + run);
            conflictWorkingId = conflictCopy.working_page_id();
            assertTrue(conflictCopy.success(), "Could not create conflict working copy: " + conflictCopy.code());
            String externallyChangedBody = revisedBody + "<p>Concurrent source edit " + run + "</p>";
            editBodyThroughRest(client, sourceId, externallyChangedBody);
            DocumentUpdateResult conflict = updates.publishDocumentUpdate(
                    conflictWorkingId, confirmingProvider());
            assertFalse(conflict.success(), "Applying a stale working copy must be blocked");
            assertEquals("SOURCE_CONTENT_CHANGED", conflict.code());
            assertEquals(externallyChangedBody, storageBody(MAPPER.readTree(client.getPage(sourceId))));
            JsonNode conflictSourcePage = MAPPER.readTree(client.getPage(sourceId));
            var conflictSourceDoc = properties.get(sourceId,
                    DocumentCreationService.DOCUMENT_PROPERTY).value();
            DocumentMetadataValidator.validate(conflictSourceDoc);
            assertEquals("published", conflictSourceDoc.path("status").asText());
            assertFalse(conflictSourceDoc.hasNonNull("pendingUpdate"));
            StatusHistoryValidator.validate(properties.get(sourceId,
                    DocumentCreationService.HISTORY_PROPERTY).value(), "published");
            assertEquals(externallyChangedBody, storageBody(conflictSourcePage));

            // 9. Discarding a working copy must not affect its published source.
            DraftDiscardService.Result declinedDiscard = discard.discard(conflictWorkingId, decliningProvider());
            assertFalse(declinedDiscard.success());
            assertEquals("DECLINED_BY_USER", declinedDiscard.code());
            assertEquals(externallyChangedBody, storageBody(MAPPER.readTree(client.getPage(sourceId))));
            DraftDiscardService.Result discardedWorking = discard.discard(
                    conflictWorkingId, confirmingProvider());
            assertTrue(discardedWorking.success(), "Working-copy discard failed: " + discardedWorking.code());
            assertNotFound(client, conflictWorkingId, "discarded working copy");
            conflictWorkingId = null;
            assertEquals(externallyChangedBody, storageBody(MAPPER.readTree(client.getPage(sourceId))));

            // 10. Discarding a new draft also requires confirmation and leaves no readable page.
            CreateDocumentResult disposable = creation.createDocument(
                    "Discard E2E " + run, templateId, templateVersion,
                    "<p>Disposable draft " + run + "</p>", false);
            discardDraftId = disposable.page_id();
            assertTrue(disposable.success(), "Could not create disposable draft: " + disposable.error_code());
            DraftDiscardService.Result declinedDraftDiscard = discard.discard(
                    discardDraftId, decliningProvider());
            assertFalse(declinedDraftDiscard.success());
            assertEquals("DECLINED_BY_USER", declinedDraftDiscard.code());
            assertEquals("draft", properties.get(discardDraftId,
                    DocumentCreationService.DOCUMENT_PROPERTY).value().path("status").asText());
            DraftDiscardService.Result discardedDraft = discard.discard(
                    discardDraftId, confirmingProvider());
            assertTrue(discardedDraft.success(), "Draft discard failed: " + discardedDraft.code());
            assertNotFound(client, discardDraftId, "discarded new draft");
            discardDraftId = null;

            verified = true;
            System.out.printf("[LIFECYCLE-IT] VERIFIED run=%s source=%s; all lifecycle and safety checks passed%n",
                    run, sourceId);
        } finally {
            if (verified) {
                Exception cleanupFailure = null;
                cleanupFailure = cleanup(client, workingId, "working copy", run, cleanupFailure);
                cleanupFailure = cleanup(client, conflictWorkingId, "conflict working copy", run, cleanupFailure);
                cleanupFailure = cleanup(client, discardDraftId, "discard draft", run, cleanupFailure);
                cleanupFailure = cleanup(client, sourceId, "source document", run, cleanupFailure);
                if (cleanupFailure != null) throw cleanupFailure;
            } else {
                System.err.printf("[LIFECYCLE-IT] FAILURE: retaining test pages. run=%s source=%s working=%s conflictWorking=%s discardDraft=%s%n",
                        run, sourceId, workingId, conflictWorkingId, discardDraftId);
            }
        }
    }

    private static int editBodyThroughRest(ConfluenceClient client, String pageId, String newBody)
            throws Exception {
        JsonNode current = MAPPER.readTree(client.getPage(pageId));
        return editContentThroughRest(client, pageId, current.path("title").asText(), newBody);
    }

    private static int editContentThroughRest(ConfluenceClient client, String pageId,
                                              String newTitle, String newBody) throws Exception {
        JsonNode current = MAPPER.readTree(client.getPage(pageId));
        int nextVersion = pageVersion(current) + 1;
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("id", pageId);
        payload.put("type", "page");
        payload.put("title", newTitle);
        payload.putObject("space").put("key", current.path("space").path("key").asText());
        ObjectNode storage = payload.putObject("body").putObject("storage");
        storage.put("value", newBody);
        storage.put("representation", "storage");
        payload.putObject("version").put("number", nextVersion);
        client.updatePage(pageId, MAPPER.writeValueAsString(payload));
        JsonNode updated = MAPPER.readTree(client.getPage(pageId));
        assertEquals(nextVersion, pageVersion(updated));
        assertEquals(newTitle, updated.path("title").asText());
        assertEquals(newBody, storageBody(updated));
        return nextVersion;
    }


    private static void movePageParentThroughRest(ConfluenceClient client, String pageId, String parentId)
            throws Exception {
        JsonNode current = MAPPER.readTree(client.getPage(pageId));
        int nextVersion = pageVersion(current) + 1;
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("id", pageId);
        payload.put("type", "page");
        payload.put("title", current.path("title").asText());
        payload.putObject("space").put("key", current.path("space").path("key").asText());
        ObjectNode storage = payload.putObject("body").putObject("storage");
        storage.put("value", storageBody(current));
        storage.put("representation", "storage");
        payload.putObject("version").put("number", nextVersion);
        payload.putArray("ancestors").addObject().put("id", parentId);
        client.updatePage(pageId, MAPPER.writeValueAsString(payload));
        JsonNode moved = MAPPER.readTree(client.getPage(pageId));
        assertEquals(nextVersion, pageVersion(moved));
        assertEquals(parentId, directParentId(moved));
        assertEquals(storageBody(current), storageBody(moved), "Moving a page must not change its content");
    }

    private static void assertManagedState(ConfluenceClient client, ContentPropertyService properties,
                                           String pageId, String expectedStatus, String expectedParent)
            throws Exception {
        JsonNode page = MAPPER.readTree(client.getPage(pageId));
        assertEquals(pageId, page.path("id").asText());
        assertEquals(expectedParent, directParentId(page));
        var doc = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY).value();
        DocumentMetadataValidator.validate(doc);
        assertEquals(expectedStatus, doc.path("status").asText());
        assertEquals(pageVersion(page), doc.path("currentPageVersion").asInt());
        assertFalse(doc.hasNonNull("pendingStatusEvent"));
        assertFalse(doc.hasNonNull("pendingPublication"));
        assertFalse(doc.hasNonNull("pendingUpdate"));
        var history = properties.get(pageId, DocumentCreationService.HISTORY_PROPERTY).value();
        StatusHistoryValidator.validate(history, expectedStatus);
    }

    private static String selectActiveTemplate(ConfluenceClient client, TemplateService templates,
                                               String rootId, String requestedType) throws Exception {
        JsonNode catalog = MAPPER.readTree(templates.listTemplates(rootId, 0, 100));
        for (JsonNode candidate : catalog.path("results")) {
            String id = candidate.path("id").asText("");
            if (id.isBlank() || !templates.isActiveTemplate(id)) continue;
            JsonNode property = MAPPER.readTree(client.getContentProperty(
                    id, DocumentCreationService.TEMPLATE_PROPERTY));
            String type = property.path("value").path("templateType").asText("");
            if (requestedType == null || requestedType.equals(type)) return id;
        }
        fail("No active template in isolated test catalog " + rootId
                + (requestedType == null ? "" : " with templateType=" + requestedType));
        return null;
    }

    private static UserConfirmationProvider confirmingProvider() {
        return request -> ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
    }

    private static UserConfirmationProvider decliningProvider() {
        return request -> ConfirmationResult.of(ConfirmationOutcome.DECLINED_BY_USER);
    }

    private static void assertPageInSpace(ConfluenceClient client, String pageId,
                                          String spaceKey, String label) throws Exception {
        JsonNode page = MAPPER.readTree(client.getPage(pageId));
        assertEquals("page", page.path("type").asText(), label + " must be a page");
        assertEquals(spaceKey, page.path("space").path("key").asText(), label + " must be in test space");
    }

    private static String directParentId(JsonNode page) {
        JsonNode ancestors = page.path("ancestors");
        assertTrue(ancestors.isArray() && !ancestors.isEmpty(), "Page must expose its ancestors");
        return ancestors.get(ancestors.size() - 1).path("id").asText();
    }

    private static int pageVersion(JsonNode page) {
        int version = page.path("version").path("number").asInt(0);
        assertTrue(version > 0, "Confluence page must have a positive version");
        return version;
    }

    private static String storageBody(JsonNode page) {
        String body = page.path("body").path("storage").path("value").asText(null);
        assertNotNull(body, "Confluence page response must include body.storage.value");
        return body;
    }

    /**
     * Confluence's /display/{space}/{title} webui URL is title-derived and therefore
     * changes when a page is renamed. The stable permalink is the pageId-based URL.
     */
    private static String permanentPageUrl(ConfluenceClient client, String pageId) {
        assertNotNull(pageId);
        assertFalse(pageId.isBlank());
        return client.absoluteConfluenceUrl("/pages/viewpage.action?pageId=" + pageId);
    }

    private static void assertNotFound(ConfluenceClient client, String pageId, String role) throws Exception {
        try {
            client.getPage(pageId);
            fail(role + " remains readable after deletion: " + pageId);
        } catch (ConfluenceApiException e) {
            assertEquals(404, e.statusCode(), role + " should return HTTP 404 after deletion");
        }
    }

    private static Exception cleanup(ConfluenceClient client, String pageId, String role,
                                     String run, Exception previous) {
        if (pageId == null || !pageId.matches("\\d+")) return previous;
        try {
            System.out.printf("[LIFECYCLE-IT] cleanup role=%s page=%s run=%s%n", role, pageId, run);
            try { client.deletePage(pageId); }
            catch (ConfluenceApiException e) { if (e.statusCode() != 404) throw e; }
            assertNotFound(client, pageId, role);
        } catch (Exception e) {
            if (previous == null) return e;
            previous.addSuppressed(e);
        }
        return previous;
    }

    private static void logPage(String run, String role, String pageId, String code) {
        System.out.printf("[LIFECYCLE-IT] role=%s run=%s page=%s code=%s%n", role, run, pageId, code);
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Required integration-test environment variable is not set: " + name);
        return value.trim();
    }

    private static String optionalEnv(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }
}
