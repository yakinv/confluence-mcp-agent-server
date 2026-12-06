package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.service.ContentPropertyService;
import org.example.service.DocumentCreationService;
import org.example.service.DocumentStatusService;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test for the update_document_status MCP tool against a real Confluence.
 *
 * <p>Creates one managed document through the real create_document handler (setup only),
 * then performs a draft→review transition through the real update_document_status handler
 * and verifies: ai-document.status is updated, pendingStatusEvent is cleared, a new event
 * is appended to the history, and get_document_metadata reports the new status with
 * consistent history. The test leaves the created page in Confluence for manual inspection.</p>
 *
 * <p>The confirmation path (review→approved, review→draft, etc.) is not exercised here
 * because it requires a live MCP client for Elicitation; it is covered by unit tests
 * with a fake confirmation provider.</p>
 */
@EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
class ConfluenceUpdateDocumentStatusIT {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void draftToReviewUpdatesStatusAndHistory() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        ConfluenceClient client = new ConfluenceClient();
        TemplateService templates = new TemplateService(client);
        DocumentCreationService documents = new DocumentCreationService(client, draftsParentId);
        ContentPropertyService properties = new ContentPropertyService(client);
        DocumentStatusService statusService = new DocumentStatusService(client);

        McpServerFeatures.SyncToolSpecification createTool = ConfluenceMcpServer.createCreateDocumentTool(documents);
        McpServerFeatures.SyncToolSpecification statusTool =
                ConfluenceMcpServer.createUpdateDocumentStatusTool(statusService, new Semaphore(1));
        McpServerFeatures.SyncToolSpecification metadataTool = ConfluenceMcpServer.createGetDocumentMetadataTool(documents);

        // --- Setup: create a managed document ---
        JsonNode template = selectActiveTemplate(client, templates, catalogRootId);
        String templateId = template.path("id").asText();
        int templateVersion = MAPPER.readTree(client.getPage(templateId)).path("version").path("number").asInt(-1);
        assertTrue(templateVersion >= 1, "The selected template must expose its page version");

        String suffix = UUID.randomUUID().toString();
        String title = "Managed document status IT " + suffix;
        String initialContent = "<h1>Managed document status IT</h1><p>Initial content: " + suffix + "</p>";

        JsonNode created = readSuccessfulToolResponse(
                callTool(createTool, "create_document", Map.of(
                        "title", title,
                        "content", initialContent,
                        "template_page_id", templateId,
                        "template_page_version", templateVersion)),
                "create_document");

        String pageId = created.path("page_id").asText("");
        assertTrue(pageId.matches("\\d+"), "create_document must return a numeric page_id");

        // --- Scenario: draft→review transition (no confirmation needed) ---
        JsonNode result = readSuccessfulToolResponse(
                callTool(statusTool, "update_document_status", Map.of(
                        "page_id", pageId,
                        "target_status", "review")),
                "update_document_status");

        assertTrue(result.path("success").asBoolean(), "draft→review must succeed: " + result);
        assertEquals("OK", result.path("code").asText());
        assertEquals("draft", result.path("from_status").asText());
        assertEquals("review", result.path("to_status").asText());
        String eventId = result.path("event_id").asText("");
        assertFalse(eventId.isBlank(), "The result must carry a stable event_id");

        // Verify ai-document state
        JsonNode doc = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY).value();
        assertEquals("review", doc.path("status").asText(), "ai-document.status must be review");
        assertFalse(doc.has("pendingStatusEvent"), "pendingStatusEvent must be cleared after a successful transition");

        // Verify history: creation event + transition event
        JsonNode events = properties.get(pageId, DocumentCreationService.HISTORY_PROPERTY).value().path("events");
        assertTrue(events.isArray() && events.size() == 2, "History must have exactly 2 events (creation + transition)");
        JsonNode transitionEvent = events.get(1);
        assertEquals("draft", transitionEvent.path("fromStatus").asText());
        assertEquals("review", transitionEvent.path("toStatus").asText());
        assertEquals("ai", transitionEvent.path("actorType").asText(), "draft→review is an AI actor transition");
        assertEquals(eventId, transitionEvent.path("eventId").asText(), "The history event must carry the same eventId as the result");

        // Verify get_document_metadata reports the new status with consistent history
        JsonNode metadata = readSuccessfulToolResponse(
                callTool(metadataTool, "get_document_metadata", Map.of("page_id", pageId)),
                "get_document_metadata");
        assertTrue(metadata.path("is_managed_document").asBoolean());
        assertEquals("review", metadata.path("status").asText());
        assertTrue(metadata.path("version_consistent").asBoolean(),
                "After a successful transition the document must be version-consistent");
        assertTrue(metadata.path("history_consistent").asBoolean(false),
                "After a successful transition the status history must be reported as consistent");

        System.out.println("[integration] Managed document status IT left page " + pageId
                + " (title: " + title + ") in space " + spaceKey + " for manual inspection.");
    }

    // --- helpers (same pattern as ConfluenceUpdateDocumentIT) ---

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
        return null;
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
}
