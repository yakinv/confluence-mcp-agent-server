package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.config.ConfluenceConfig;
import org.example.config.PublishTarget;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.ContentPropertyRecord;
import org.example.model.CreateDocumentResult;
import org.example.model.DocumentUpdateResult;
import org.example.model.PublishDocumentResult;
import org.example.model.UpdateDocumentStatusResult;
import org.example.service.ContentPropertyService;
import org.example.service.DocumentCreationService;
import org.example.service.DocumentMetadataValidator;
import org.example.service.DocumentStatusService;
import org.example.service.DocumentUpdateService;
import org.example.service.PublicationService;
import org.example.service.StatusHistoryValidator;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Live end-to-end test: create -> review -> approve -> publish -> create revision copy.
 * Created pages are moved to trash only after every assertion succeeds; on failure
 * they are retained for diagnosis and their IDs are printed.
 */
class ConfluenceCreateDocumentUpdateIT {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String UPDATE_PROPERTY = "ai-document-update";

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void createsPublishesAndCreatesVerifiedWorkingCopy() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");
        String publishParentId = requiredEnv("CONFLUENCE_TEST_PUBLISH_PARENT_ID");
        String requestedType = optionalEnv("CONFLUENCE_TEST_TEMPLATE_TYPE");

        assertTrue(catalogRootId.matches("\\d+") && draftsParentId.matches("\\d+")
                && publishParentId.matches("\\d+"), "Test page IDs must be numeric");
        assertNotEquals(optionalEnv("CONFLUENCE_TEMPLATES_ROOT_ID"), catalogRootId,
                "Test template catalog must be isolated from the application catalog");
        assertNotEquals(optionalEnv("CONFLUENCE_DRAFTS_PARENT_ID"), draftsParentId,
                "Test drafts parent must be isolated from the application drafts parent");

        ConfluenceClient client = new ConfluenceClient(ConfluenceConfig.fromEnvironment());
        TemplateService templates = new TemplateService(client);
        ContentPropertyService properties = new ContentPropertyService(client);
        DocumentCreationService creation = new DocumentCreationService(client, draftsParentId);
        DocumentStatusService statuses = new DocumentStatusService(client);
        PublicationService publication = new PublicationService(
                client, List.of(new PublishTarget(spaceKey, publishParentId)));
        DocumentUpdateService updates = new DocumentUpdateService(client, draftsParentId);
        UserConfirmationProvider confirmer = confirmingProvider();

        assertPageInSpace(client, catalogRootId, spaceKey, "template catalog root");
        assertPageInSpace(client, draftsParentId, spaceKey, "test drafts parent");
        assertPageInSpace(client, publishParentId, spaceKey, "test publish parent");

        String templateId = selectActiveTemplate(client, templates, catalogRootId, requestedType);
        JsonNode templatePage = MAPPER.readTree(client.getPage(templateId));
        int templateVersion = templatePage.path("version").path("number").asInt(0);
        assertTrue(templateVersion > 0, "Selected template must have a positive version");

        String runId = UUID.randomUUID().toString();
        String title = "Published update integration test " + runId;
        String body = "<h1>Published update integration test</h1><p>Run: " + runId + "</p>";
        String sourceId = null;
        String workingId = null;
        boolean verified = false;

        try {
            // Create a new managed document. Capture page_id even for partial failures.
            CreateDocumentResult created = creation.createDocument(
                    title, templateId, templateVersion, body, false);
            sourceId = created.page_id();
            logCreated(runId, "source", sourceId, created.error_code(), created.error_message());
            assertTrue(created.success(), "create_document failed: " + created.error_code()
                    + " / " + created.error_message() + "; page_id=" + sourceId);
            assertNotNull(sourceId);
            assertTrue(sourceId.matches("\\d+"));

            UpdateDocumentStatusResult review =
                    statuses.updateDocumentStatus(sourceId, "review", null, confirmer);
            assertTrue(review.success(), "draft -> review failed: " + review.code()
                    + " / " + review.error_message());
            UpdateDocumentStatusResult approved =
                    statuses.updateDocumentStatus(sourceId, "approved", null, confirmer);
            assertTrue(approved.success(), "review -> approved failed: " + approved.code()
                    + " / " + approved.error_message());

            PublishDocumentResult published =
                    publication.publishDocument(sourceId, spaceKey, publishParentId, confirmer);
            assertTrue(published.success(), "publish_document failed: " + published.code()
                    + " / " + published.error_message() + "; details=" + published.details());
            assertEquals("OK", published.code());
            assertEquals(sourceId, published.page_id());
            assertEquals("published", published.to_status());
            assertEquals(publishParentId, published.target_parent_page_id());

            // Snapshot the permanent published source before creating its working copy.
            JsonNode sourceBefore = MAPPER.readTree(client.getPage(sourceId));
            assertEquals("page", sourceBefore.path("type").asText());
            assertEquals(spaceKey, sourceBefore.path("space").path("key").asText());
            assertEquals(title, sourceBefore.path("title").asText());
            assertEquals(publishParentId, directParentId(sourceBefore));
            String sourceBody = sourceBefore.path("body").path("storage").path("value").asText(null);
            assertNotNull(sourceBody);
            int sourceVersion = sourceBefore.path("version").path("number").asInt(0);
            assertTrue(sourceVersion > 0);

            ContentPropertyRecord sourceDocBefore =
                    properties.get(sourceId, DocumentCreationService.DOCUMENT_PROPERTY);
            ContentPropertyRecord sourceHistoryBefore =
                    properties.get(sourceId, DocumentCreationService.HISTORY_PROPERTY);
            DocumentMetadataValidator.validate(sourceDocBefore.value());
            StatusHistoryValidator.validate(sourceHistoryBefore.value(), "published");
            assertEquals("published", sourceDocBefore.value().path("status").asText());
            assertEquals(sourceVersion, sourceDocBefore.value().path("currentPageVersion").asInt());
            assertFalse(sourceDocBefore.value().has("pendingStatusEvent"));
            assertFalse(sourceDocBefore.value().has("pendingPublication"));
            assertFalse(sourceDocBefore.value().has("pendingUpdate"));

            // A single invocation only: never auto-retry a potentially partial REST operation.
            String summary = "Integration test revision " + runId;
            final DocumentUpdateResult update;
            try {
                update = updates.createDocumentUpdate(sourceId, summary);
            } catch (ConfluenceApiException e) {
                // The production exception deliberately hides Confluence's response body
                // from MCP callers. This live IT is in org.example, so it can emit the
                // server diagnostic locally without exposing it through an MCP response.
                String responseBody = e.responseBodyForDiagnostics();
                System.err.printf("[LIVE-IT] create_document_update REST failure: HTTP %d; "
                                + "Confluence response body: %s%n",
                        e.statusCode(), responseBody == null ? "<empty>" : responseBody);
                throw e;
            }
            workingId = update.working_page_id();
            logCreated(runId, "working-copy", workingId, update.code(), update.error_message());
            assertTrue(update.success(), "create_document_update failed: " + update.code()
                    + " / " + update.error_message() + "; working_page_id=" + workingId
                    + "; details=" + update.details());
            assertEquals("OK", update.code());
            assertEquals(sourceId, update.source_page_id());
            assertNotNull(workingId);
            assertTrue(workingId.matches("\\d+"));
            assertEquals(sourceVersion, update.details().get("source_page_version"));

            JsonNode workingPage = MAPPER.readTree(client.getPage(workingId));
            assertEquals("page", workingPage.path("type").asText());
            assertNotEquals(title, workingPage.path("title").asText(),
                    "The working copy needs a unique title within the source space");
            assertEquals(spaceKey, workingPage.path("space").path("key").asText());
            assertEquals(sourceBody, workingPage.path("body").path("storage").path("value").asText());
            assertEquals(draftsParentId, directParentId(workingPage));
            int workingVersion = workingPage.path("version").path("number").asInt(0);
            assertTrue(workingVersion > 0);
            assertEquals(workingVersion, update.page_version());

            JsonNode workingDoc = properties.get(
                    workingId, DocumentCreationService.DOCUMENT_PROPERTY).value();
            DocumentMetadataValidator.validate(workingDoc);
            assertEquals("draft", workingDoc.path("status").asText());
            assertEquals(workingVersion, workingDoc.path("currentPageVersion").asInt());
            assertFalse(workingDoc.has("pendingStatusEvent"));
            assertFalse(workingDoc.has("pendingPublication"));
            assertFalse(workingDoc.has("pendingUpdate"));

            JsonNode workingHistory = properties.get(
                    workingId, DocumentCreationService.HISTORY_PROPERTY).value();
            StatusHistoryValidator.validate(workingHistory, "draft");
            assertEquals(1, workingHistory.path("events").size());
            assertEquals("draft", workingHistory.path("events").get(0).path("toStatus").asText());
            assertEquals(workingVersion, workingHistory.path("events").get(0).path("pageVersion").asInt());
            Instant.parse(workingHistory.path("events").get(0).path("timestamp").asText());

            JsonNode updateMetadata = properties.get(workingId, UPDATE_PROPERTY).value();
            assertEquals(1, updateMetadata.path("schemaVersion").asInt());
            assertEquals(update.update_id(), updateMetadata.path("updateId").asText());
            assertEquals(sourceId, updateMetadata.path("sourcePageId").asText());
            assertEquals(sourceVersion, updateMetadata.path("sourcePageVersion").asInt());
            assertEquals(title, updateMetadata.path("sourceTitle").asText());
            assertEquals(workingPage.path("title").asText(),
                    updateMetadata.path("workingCopyInitialTitle").asText());
            assertEquals(summary, updateMetadata.path("changeSummary").asText());
            assertTrue(updateMetadata.path("sourceContentSha256").asText().matches("[0-9a-f]{64}"));
            Instant.parse(updateMetadata.path("createdAt").asText());

            // Verify that the source page, metadata and status history were not changed.
            JsonNode sourceAfter = MAPPER.readTree(client.getPage(sourceId));
            ContentPropertyRecord sourceDocAfter =
                    properties.get(sourceId, DocumentCreationService.DOCUMENT_PROPERTY);
            ContentPropertyRecord sourceHistoryAfter =
                    properties.get(sourceId, DocumentCreationService.HISTORY_PROPERTY);
            assertEquals(sourceVersion, sourceAfter.path("version").path("number").asInt());
            assertEquals(title, sourceAfter.path("title").asText());
            assertEquals(sourceBody, sourceAfter.path("body").path("storage").path("value").asText());
            assertEquals(publishParentId, directParentId(sourceAfter));
            assertEquals(sourceDocBefore.value(), sourceDocAfter.value(),
                    "Source ai-document metadata must remain unchanged");
            assertEquals(sourceHistoryBefore.value(), sourceHistoryAfter.value(),
                    "Source status history must remain unchanged");
            assertFalse(sourceDocAfter.value().has("pendingUpdate"));

            verified = true;
            System.out.printf("[LIVE-IT] WORKFLOW VERIFIED run=%s source=%s workingCopy=%s "
                    + "sourceVersion=%d workingVersion=%d%n",
                    runId, sourceId, workingId, sourceVersion, workingVersion);
        } finally {
            if (verified) {
                // User-approved policy: cleanup only after the entire test has passed.
                Exception cleanupFailure = null;
                try {
                    deleteAndVerify(client, workingId, "working copy", runId);
                } catch (Exception e) {
                    cleanupFailure = e;
                }
                try {
                    deleteAndVerify(client, sourceId, "source document", runId);
                } catch (Exception e) {
                    if (cleanupFailure == null) cleanupFailure = e;
                    else cleanupFailure.addSuppressed(e);
                }
                if (cleanupFailure != null) throw cleanupFailure;
            } else {
                System.err.printf("[LIVE-IT] FAILURE: retaining test pages for diagnosis. "
                        + "run=%s sourcePageId=%s workingPageId=%s%n", runId, sourceId, workingId);
            }
        }
    }

    private static String selectActiveTemplate(ConfluenceClient client, TemplateService templates,
                                               String rootId, String requestedType) throws Exception {
        JsonNode catalog = MAPPER.readTree(templates.listTemplates(rootId, 0, 100));
        JsonNode results = catalog.path("results");
        assertTrue(results.isArray(), "Template catalog response must contain results");
        for (JsonNode candidate : results) {
            String id = candidate.path("id").asText("");
            if (id.isBlank() || !templates.isActiveTemplate(id)) continue;
            JsonNode property = MAPPER.readTree(client.getContentProperty(
                    id, DocumentCreationService.TEMPLATE_PROPERTY));
            String type = property.path("value").path("templateType").asText("");
            if (requestedType == null || requestedType.equals(type)) return id;
        }
        fail(requestedType == null ? "No active template in test catalog " + rootId
                : "No active template with templateType=" + requestedType + " in test catalog " + rootId);
        return null;
    }

    private static UserConfirmationProvider confirmingProvider() {
        return request -> ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
    }

    private static void assertPageInSpace(ConfluenceClient client, String pageId,
                                          String spaceKey, String role) throws Exception {
        JsonNode page = MAPPER.readTree(client.getPage(pageId));
        assertEquals("page", page.path("type").asText(), role + " must be a page");
        assertEquals(spaceKey, page.path("space").path("key").asText(), role + " must be in test space");
    }

    private static String directParentId(JsonNode page) {
        JsonNode ancestors = page.path("ancestors");
        assertTrue(ancestors.isArray() && !ancestors.isEmpty(), "Page must expose its ancestors");
        return ancestors.get(ancestors.size() - 1).path("id").asText();
    }

    private static void deleteAndVerify(ConfluenceClient client, String pageId,
                                        String role, String runId) throws Exception {
        if (pageId == null || !pageId.matches("\\d+")) return;
        System.out.printf("[LIVE-IT] Cleanup %s page=%s run=%s%n", role, pageId, runId);
        client.deletePage(pageId);
        try {
            client.getPage(pageId);
            fail("DELETE completed but " + role + " remains readable: " + pageId);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() != 404) throw e;
        }
    }

    private static void logCreated(String runId, String role, String pageId, String code, String message) {
        System.out.printf("[LIVE-IT] %s run=%s pageId=%s code=%s message=%s%n",
                role, runId, pageId, code, message);
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Required integration-test environment variable is not set: " + name);
        }
        return value.trim();
    }

    private static String optionalEnv(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }
}
