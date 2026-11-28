package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.model.ContentPropertyRecord;
import org.example.service.ContentPropertyService;
import org.example.service.DocumentCreationService;
import org.example.service.PageService;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test for the update_page MCP tool against a real Confluence.
 *
 * <p>Creates one managed document through the real create_document handler (setup only,
 * creation semantics are covered by {@link ConfluenceCreateDocumentIT}), then updates it
 * through the real update_page handler and verifies: page version increment with
 * ai-document.currentPageVersion synchronization; get_document_metadata consistency with
 * unchanged status and history; fail-closed rejection when currentPageVersion is stale
 * (no damage to page, metadata or history); and the METADATA_SYNC_FAILED partial-failure
 * diagnostic within the existing contract — exactly one page PUT, no blind retries and no
 * automatic recovery. The test leaves the created page in Confluence for manual inspection.</p>
 */
@EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
class ConfluenceUpdateDocumentIT {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void updatesManagedDocumentThroughMcpHandlers() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        assertNotEquals(optionalEnv("CONFLUENCE_TEMPLATES_ROOT_ID"), catalogRootId,
                "The integration test must use a dedicated template catalog root, not the application one");
        assertNotEquals(optionalEnv("CONFLUENCE_DRAFTS_PARENT_ID"), draftsParentId,
                "The integration test must use a dedicated drafts parent page, not the application one");

        ConfluenceClient client = new ConfluenceClient();
        TemplateService templates = new TemplateService(client);
        DocumentCreationService documents = new DocumentCreationService(client, draftsParentId);
        PageService pages = new PageService(client, draftsParentId);
        ContentPropertyService properties = new ContentPropertyService(client);

        McpServerFeatures.SyncToolSpecification createTool = ConfluenceMcpServer.createCreateDocumentTool(documents);
        McpServerFeatures.SyncToolSpecification updateTool = ConfluenceMcpServer.createUpdatePageTool(pages);
        McpServerFeatures.SyncToolSpecification metadataTool = ConfluenceMcpServer.createGetDocumentMetadataTool(documents);

        // --- Setup: pick an active template from the test catalog (same rules as create_document) ---
        JsonNode template = selectActiveTemplate(client, templates, catalogRootId);
        String templateId = template.path("id").asText();
        int templateVersion = MAPPER.readTree(client.getPage(templateId)).path("version").path("number").asInt(-1);
        assertTrue(templateVersion >= 1, "The selected template must expose its page version");

        // --- Create the managed document through the real create_document handler (setup only) ---
        String suffix = UUID.randomUUID().toString();
        String title = "Managed document update IT " + suffix;
        String initialContent = "<h1>Managed document update IT</h1><p>Initial content marker: " + suffix + "-initial</p>";

        JsonNode created = readSuccessfulToolResponse(
                callTool(createTool, "create_document", Map.of(
                        "title", title,
                        "content", initialContent,
                        "template_page_id", templateId,
                        "template_page_version", templateVersion)),
                "create_document");

        String pageId = created.path("page_id").asText("");
        assertTrue(pageId.matches("\\d+"), "create_document must return a numeric page_id");
        int v0 = MAPPER.readTree(client.getPage(pageId)).path("version").path("number").asInt(-1);
        assertTrue(v0 >= 1, "The created document must expose its initial page version");

        JsonNode docAfterCreate = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY).value();
        assertEquals(1, docAfterCreate.path("schemaVersion").asInt());
        assertEquals("draft", docAfterCreate.path("status").asText());
        assertEquals(v0, docAfterCreate.path("currentPageVersion").asInt());
        JsonNode initialEvents = properties.get(pageId, DocumentCreationService.HISTORY_PROPERTY).value().path("events");
        assertTrue(initialEvents.isArray() && initialEvents.size() == 1, "The created document must start with exactly one status event");
        String initialEventId = initialEvents.get(0).path("eventId").asText("");
        assertFalse(initialEventId.isBlank(), "The creation event must carry a stable eventId");

        // --- Scenario: update content through the real update_page handler ---
        String updatedContent = "<p>Updated content marker: " + suffix + "-updated</p>";
        JsonNode updated = readSuccessfulToolResponse(
                callTool(updateTool, "update_page", Map.of("page_id", pageId, "content", updatedContent)),
                "update_page");

        assertTrue(updated.path("updated").asBoolean(), "update_page must report a real update: " + updated);
        assertFalse(updated.path("dry_run").asBoolean(true), "update_page must report a real update: " + updated);
        assertEquals(pageId, updated.path("page_id").asText(), "update_page must echo the page id: " + updated);
        int v1 = updated.path("version").asInt(-1);
        assertEquals(v0 + 1, v1, "update_page must increment the page version by exactly one");

        JsonNode afterUpdate = MAPPER.readTree(client.getPage(pageId));
        assertEquals(v1, afterUpdate.path("version").path("number").asInt());
        String bodyAfterUpdate = afterUpdate.path("body").path("storage").path("value").asText();
        assertTrue(bodyAfterUpdate.contains(suffix + "-updated"), "The page must contain the updated content");
        assertFalse(bodyAfterUpdate.contains(suffix + "-initial"), "The previous content must be replaced, not appended");

        JsonNode docAfterUpdate = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY).value();
        assertEquals(v1, docAfterUpdate.path("currentPageVersion").asInt(),
                "ai-document.currentPageVersion must track the new page version after update_page");
        assertEquals("draft", docAfterUpdate.path("status").asText());
        assertValidInstant(docAfterUpdate.path("updatedAt"));

        // --- Scenario: get_document_metadata confirms consistency; status and history are unchanged ---
        JsonNode metadata = readSuccessfulToolResponse(
                callTool(metadataTool, "get_document_metadata", Map.of("page_id", pageId)),
                "get_document_metadata");

        assertTrue(metadata.path("is_managed_document").asBoolean());
        assertTrue(metadata.path("version_consistent").asBoolean(),
                "After a successful update_page the document must be version-consistent");
        assertEquals("draft", metadata.path("status").asText());
        assertFalse(metadata.has("diagnostics"), "A consistent managed document must not carry diagnostics");
        assertTrue(metadata.path("history_consistent").asBoolean(false),
                "After a successful update_page the status history must be reported as consistent");

        // --- Scenario: stale currentPageVersion → fail-closed rejection without damage ---
        int staleCpv = Math.max(1, v1 - 1);
        ContentPropertyRecord corruptedRecord = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY);
        ObjectNode corrupted = (ObjectNode) corruptedRecord.value().deepCopy();
        corrupted.put("currentPageVersion", staleCpv);
        properties.update(pageId, corruptedRecord, corrupted);

        String staleAttemptContent = "<p>Stale attempt marker: " + suffix + "-stale</p>";
        McpSchema.CallToolResult staleAttempt = callTool(updateTool, "update_page", Map.of("page_id", pageId, "content", staleAttemptContent));
        assertTrue(staleAttempt.isError(), "update_page must refuse a managed document with a stale currentPageVersion");
        String staleText = firstText(staleAttempt);
        assertTrue(staleText.contains("mismatch"), "The rejection must explain the version mismatch: " + staleText);

        // No damage: page content and version unchanged, metadata not overwritten by the failed attempt.
        JsonNode afterStale = MAPPER.readTree(client.getPage(pageId));
        assertEquals(v1, afterStale.path("version").path("number").asInt(), "The rejected update must not change the page version");
        String bodyAfterStale = afterStale.path("body").path("storage").path("value").asText();
        assertTrue(bodyAfterStale.contains(suffix + "-updated"), "The previously applied content must remain intact");
        assertFalse(bodyAfterStale.contains(suffix + "-stale"), "The rejected content must never reach the page");

        JsonNode docAfterStale = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY).value();
        assertEquals(staleCpv, docAfterStale.path("currentPageVersion").asInt(),
                "A failed update_page must not silently rewrite currentPageVersion");
        assertEquals("draft", docAfterStale.path("status").asText());
        assertHistoryUnchanged(properties, pageId, initialEventId);

        // Manual reconciliation per the diagnostic contract → consistent again.
        reconcileCurrentPageVersion(properties, pageId, v1);
        JsonNode metadataReconciled = readSuccessfulToolResponse(
                callTool(metadataTool, "get_document_metadata", Map.of("page_id", pageId)),
                "get_document_metadata");
        assertTrue(metadataReconciled.path("version_consistent").asBoolean(),
                "After manual reconciliation the document must be version-consistent again");

        // --- Scenario: partial failure (metadata sync fails) within the existing diagnostic contract ---
        FaultyMetadataSyncClient faultyClient = new FaultyMetadataSyncClient();
        McpServerFeatures.SyncToolSpecification faultyUpdateTool = ConfluenceMcpServer.createUpdatePageTool(
                new PageService(faultyClient, draftsParentId));

        String partialContent = "<p>Partial failure marker: " + suffix + "-partial</p>";
        McpSchema.CallToolResult partialAttempt = callTool(faultyUpdateTool, "update_page", Map.of("page_id", pageId, "content", partialContent));
        assertTrue(partialAttempt.isError(), "A failed metadata sync must surface as an error result");

        JsonNode diagnostic = MAPPER.readTree(firstText(partialAttempt));
        assertEquals("METADATA_SYNC_FAILED", diagnostic.path("error_code").asText());
        assertEquals(pageId, diagnostic.path("page_id").asText());
        assertFalse(diagnostic.path("retryable").asBoolean(true), "The existing contract marks this outcome as non-retryable");
        int v2 = v1 + 1;
        assertEquals(v2, diagnostic.path("details").path("returned_version").asInt(-1),
                "The diagnostic must report the version returned by Confluence in details.returned_version: " + diagnostic);
        assertTrue(diagnostic.has("details"), "Diagnostic extras must be nested under details{}: " + diagnostic);

        // The page update itself succeeded (partial state) — exactly one PUT, no blind retry.
        JsonNode afterPartial = MAPPER.readTree(client.getPage(pageId));
        assertEquals(v2, afterPartial.path("version").path("number").asInt(), "The page update must have reached Confluence");
        assertTrue(afterPartial.path("body").path("storage").path("value").asText().contains(suffix + "-partial"));
        assertEquals(1, faultyClient.pagePutCount.get(), "A failed metadata sync must not trigger a blind page retry");

        // No automatic recovery: ai-document still points at the previous version.
        JsonNode docAfterPartial = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY).value();
        assertEquals(v1, docAfterPartial.path("currentPageVersion").asInt(),
                "Metadata must not be auto-recovered after a sync failure");
        assertEquals(1, faultyClient.metadataSyncAttempts.get(), "The metadata sync must not be retried blindly");

        // get_document_metadata reports the inconsistency per the existing contract.
        JsonNode metadataInconsistent = readSuccessfulToolResponse(
                callTool(metadataTool, "get_document_metadata", Map.of("page_id", pageId)),
                "get_document_metadata");
        assertTrue(metadataInconsistent.path("is_managed_document").asBoolean());
        assertFalse(metadataInconsistent.path("version_consistent").asBoolean(true),
                "After a partial failure the document must be reported as version-inconsistent");

        // Manual reconciliation per the diagnostic contract → consistent again.
        reconcileCurrentPageVersion(properties, pageId, v2);
        JsonNode metadataFinal = readSuccessfulToolResponse(
                callTool(metadataTool, "get_document_metadata", Map.of("page_id", pageId)),
                "get_document_metadata");
        assertTrue(metadataFinal.path("version_consistent").asBoolean(),
                "After manual reconciliation the document must be version-consistent again");

        System.out.println("[integration] Managed document update IT left page " + pageId + " (title: " + title + ") in space " + spaceKey + " for manual inspection.");
    }

    /** Restores ai-document.currentPageVersion to the actual page version — the manual recovery path from the diagnostic contract. */
    private static void reconcileCurrentPageVersion(ContentPropertyService properties, String pageId, int actualVersion) throws Exception {
        ContentPropertyRecord record = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY);
        ObjectNode value = (ObjectNode) record.value().deepCopy();
        value.put("currentPageVersion", actualVersion);
        value.put("updatedAt", Instant.now().toString());
        properties.update(pageId, record, value);
    }

    private static void assertHistoryUnchanged(ContentPropertyService properties, String pageId, String initialEventId) throws Exception {
        JsonNode events = properties.get(pageId, DocumentCreationService.HISTORY_PROPERTY).value().path("events");
        assertTrue(events.isArray() && events.size() == 1, "A failed update_page must not change the status history");
        assertEquals(initialEventId, events.get(0).path("eventId").asText(), "A failed update_page must not touch the creation event");
    }

    private static void assertValidInstant(JsonNode node) {
        String raw = node.asText("");
        assertFalse(raw.isBlank(), "updatedAt must be present after a managed update");
        assertDoesNotThrow(() -> Instant.parse(raw), "updatedAt must stay ISO-8601: " + raw);
    }

    private static JsonNode selectActiveTemplate(ConfluenceClient client, TemplateService templates, String catalogRootId) throws Exception {
        JsonNode results = MAPPER.readTree(templates.listTemplates(catalogRootId, 0, 100)).path("results");
        assertTrue(results.isArray() && !results.isEmpty(), "The configured test template catalog must contain at least one active template");
        String requestedType = optionalEnv("CONFLUENCE_TEST_TEMPLATE_TYPE");
        for (JsonNode candidate : results) {
            JsonNode property = MAPPER.readTree(client.getContentProperty(candidate.path("id").asText(), DocumentCreationService.TEMPLATE_PROPERTY));
            String type = property.path("value").path("templateType").asText("");
            if (requestedType == null || requestedType.equals(type)) {
                return candidate;
            }
        }
        fail("No active template in the test catalog has templateType=" + requestedType);
        return null; // unreachable: fail() always throws
    }

    private static McpSchema.CallToolResult callTool(McpServerFeatures.SyncToolSpecification spec, String name, Map<String, Object> args) {
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder(name).arguments(args).build();
        return spec.callHandler().apply(null, request);
    }

    private static JsonNode readSuccessfulToolResponse(McpSchema.CallToolResult result, String toolName) throws Exception {
        assertFalse(result.isError(), toolName + " must succeed: " + firstText(result));
        return MAPPER.readTree(firstText(result));
    }

    private static String firstText(McpSchema.CallToolResult result) {
        if (result.content() == null || result.content().isEmpty()) {
            return "";
        }
        Object content = result.content().get(0);
        if (content instanceof McpSchema.TextContent text) {
            return text.text();
        }
        return String.valueOf(content);
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        assertNotNull(value, "Environment variable is not set: " + name);
        assertFalse(value.isBlank(), "Environment variable must not be blank: " + name);
        return value.trim();
    }

    private static String optionalEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    /**
     * A real Confluence client where only the ai-document metadata sync fails, so the
     * METADATA_SYNC_FAILED partial-failure path can be verified deterministically against a live server.
     */
    private static final class FaultyMetadataSyncClient extends ConfluenceClient {
        final AtomicInteger pagePutCount = new AtomicInteger();
        final AtomicInteger metadataSyncAttempts = new AtomicInteger();

        @Override
        public String updatePage(String pageId, String jsonPayload) throws IOException, InterruptedException {
            pagePutCount.incrementAndGet();
            return super.updatePage(pageId, jsonPayload);
        }

        @Override
        public String updateContentProperty(String pageId, String propertyKey, String payload) throws IOException, InterruptedException {
            if (DocumentCreationService.DOCUMENT_PROPERTY.equals(propertyKey)) {
                metadataSyncAttempts.incrementAndGet();
                throw new ConfluenceApiException(500);
            }
            return super.updateContentProperty(pageId, propertyKey, payload);
        }
    }
}
