package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.config.ConfluenceConfig;
import org.example.service.ContentPropertyService;
import org.example.service.DocumentCreationService;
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
 * Real-Confluence end-to-end test of the create_document and
 * get_document_metadata MCP tool handlers. Created pages are intentionally
 * retained for manual inspection.
 */
class ConfluenceCreateDocumentIT {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void createsManagedDocumentThroughMcpAndVerifiesInitialMetadataAndHistory() throws Exception {
        String expectedSpaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        // Fail closed if test-specific roots are accidentally configured to use
        // the application's normal roots.
        assertNotEquals(optionalEnv("CONFLUENCE_TEMPLATES_ROOT_ID"), catalogRootId,
                "The integration test must use a separate test template catalog root");
        assertNotEquals(optionalEnv("CONFLUENCE_DRAFTS_PARENT_ID"), draftsParentId,
                "The integration test must use a separate test drafts parent");

        ConfluenceClient client = new ConfluenceClient(ConfluenceConfig.fromEnvironment());
        TemplateService templateService = new TemplateService(client);
        ContentPropertyService properties = new ContentPropertyService(client);
        DocumentCreationService creationService = new DocumentCreationService(client, draftsParentId);

        JsonNode catalogRoot = MAPPER.readTree(client.getPage(catalogRootId));
        assertEquals(expectedSpaceKey, catalogRoot.path("space").path("key").asText(),
                "The template catalog root must belong to the configured test space");
        JsonNode draftsRoot = MAPPER.readTree(client.getPage(draftsParentId));
        assertEquals(expectedSpaceKey, draftsRoot.path("space").path("key").asText(),
                "The drafts root must belong to the configured test space");

        JsonNode catalog = MAPPER.readTree(templateService.listTemplates(catalogRootId, 0, 100));
        JsonNode results = catalog.path("results");
        assertTrue(results.isArray(), "Template catalog response must contain a results array");
        assertFalse(results.isEmpty(), "No active templates were found in the configured test catalog");

        String requestedType = optionalEnv("CONFLUENCE_TEST_TEMPLATE_TYPE");
        List<JsonNode> candidates = new ArrayList<>();
        for (JsonNode candidate : results) {
            String id = candidate.path("id").asText("");
            assertFalse(id.isBlank(), "Template catalog entry must contain a page ID");
            assertTrue(templateService.isActiveTemplate(id),
                    "Template catalog returned a page that is not active: " + id);
            JsonNode property = MAPPER.readTree(client.getContentProperty(id,
                    DocumentCreationService.TEMPLATE_PROPERTY));
            String type = property.path("value").path("templateType").asText("");
            if (requestedType == null || requestedType.equals(type)) {
                candidates.add(candidate);
            }
        }
        assertFalse(candidates.isEmpty(), requestedType == null
                ? "No active templates are available"
                : "No active template has templateType=" + requestedType);

        JsonNode selected = candidates.get(0);
        String templateId = selected.path("id").asText();
        JsonNode templatePage = MAPPER.readTree(client.getPage(templateId));
        int templateVersion = templatePage.path("version").path("number").asInt(0);
        assertTrue(templateVersion > 0, "Template page must expose its current version");
        assertEquals(expectedSpaceKey, templatePage.path("space").path("key").asText(),
                "Selected template must belong to the configured test space");

        JsonNode templateMetadata = MAPPER.readTree(client.getContentProperty(templateId,
                DocumentCreationService.TEMPLATE_PROPERTY)).path("value");
        String documentType = templateMetadata.path("templateType").asText();
        assertFalse(documentType.isBlank(), "Template metadata must define templateType");

        String suffix = UUID.randomUUID().toString();
        String title = "Managed document integration test " + suffix;
        String content = "<h1>Managed document integration test</h1>"
                + "<p>Template type: " + escapeXml(documentType) + "</p>"
                + "<p>Created by ConfluenceCreateDocumentIT: " + suffix + "</p>";

        McpServerFeatures.SyncToolSpecification createTool =
                ConfluenceMcpServer.createCreateDocumentTool(creationService);
        McpSchema.CallToolResult dryRunResult = callTool(createTool, "create_document", Map.of(
                "title", title + " dry run",
                "template_page_id", templateId,
                "template_page_version", templateVersion,
                "content", content,
                "dry_run", true));
        JsonNode dryRun = readSuccessfulToolResponse(dryRunResult, "create_document dry_run");
        assertTrue(dryRun.path("valid").asBoolean());
        assertFalse(dryRun.path("success").asBoolean());
        assertTrue(dryRun.path("page_id").isNull());
        assertFalse(dryRun.path("metadata_created").asBoolean());
        assertFalse(dryRun.path("history_created").asBoolean());

        int staleVersion = templateVersion == 1 ? templateVersion + 1 : templateVersion - 1;
        McpSchema.CallToolResult staleResult = callTool(createTool, "create_document", Map.of(
                "title", title + " stale version",
                "template_page_id", templateId,
                "template_page_version", staleVersion,
                "content", content));
        JsonNode stale = readSuccessfulToolResponse(staleResult, "create_document stale template version");
        assertFalse(stale.path("success").asBoolean());
        assertEquals("TEMPLATE_VERSION_CHANGED", stale.path("error_code").asText());
        assertTrue(stale.path("page_id").isNull());

        // This is the only operation in this test that creates a Confluence page.
        McpSchema.CallToolResult createResult = callTool(createTool, "create_document", Map.of(
                "title", title,
                "template_page_id", templateId,
                "template_page_version", templateVersion,
                "content", content));
        JsonNode created = readSuccessfulToolResponse(createResult, "create_document");
        assertTrue(created.path("success").asBoolean(),
                "Document creation failed: " + created.path("error_code").asText()
                        + " / " + created.path("error_message").asText());
        assertTrue(created.path("valid").asBoolean());

        String pageId = created.path("page_id").asText("");
        assertTrue(pageId.matches("\\d+"), "create_document must return a numeric page_id");
        assertEquals(expectedSpaceKey, created.path("space_key").asText());
        assertEquals("draft", created.path("document_status").asText());
        assertEquals(templateId, created.path("template_page_id").asText());
        assertEquals(templateVersion, created.path("template_page_version").asInt());
        assertTrue(created.path("metadata_created").asBoolean());
        assertTrue(created.path("history_created").asBoolean());

        JsonNode createdPage = MAPPER.readTree(client.getPage(pageId));
        assertEquals(pageId, createdPage.path("id").asText());
        assertEquals(title, createdPage.path("title").asText());
        assertEquals(expectedSpaceKey, createdPage.path("space").path("key").asText());
        assertTrue(hasAncestor(createdPage, draftsParentId),
                "Managed document must be created under CONFLUENCE_TEST_DRAFTS_PARENT_ID");
        int actualPageVersion = createdPage.path("version").path("number").asInt(0);
        assertTrue(actualPageVersion > 0, "Created page must expose its Confluence version");
        assertEquals(actualPageVersion, created.path("page_version").asInt());
        assertTrue(createdPage.path("body").path("storage").path("value").asText().contains(suffix));

        JsonNode document = properties.get(pageId, DocumentCreationService.DOCUMENT_PROPERTY).value();
        assertTrue(document.path("schemaVersion").isIntegralNumber());
        assertEquals(1, document.path("schemaVersion").asInt());
        assertTrue(document.path("documentType").isTextual());
        assertEquals(documentType, document.path("documentType").asText());
        assertTrue(document.path("status").isTextual());
        assertEquals("draft", document.path("status").asText());
        assertTrue(document.path("templatePageId").isTextual());
        assertEquals(templateId, document.path("templatePageId").asText());
        assertTrue(document.path("templatePageVersion").isIntegralNumber());
        assertEquals(templateVersion, document.path("templatePageVersion").asInt());
        assertTrue(document.path("currentPageVersion").isIntegralNumber());
        assertEquals(actualPageVersion, document.path("currentPageVersion").asInt());
        assertTrue(document.path("createdAt").isTextual());
        Instant.parse(document.path("createdAt").asText());
        assertTrue(document.path("updatedAt").isTextual());
        Instant.parse(document.path("updatedAt").asText());
        assertFalse(document.has("pendingStatusEvent"),
                "Successful creation must clear pendingStatusEvent");
        assertFalse(document.has("pendingPublication"));
        assertFalse(document.has("approvedPageVersion"));
        assertFalse(document.has("approvedAt"));
        assertFalse(document.has("publishedAt"));
        assertFalse(document.has("supersedesPageId"));

        // Verify the actual MCP read tool, not only the underlying service/property.
        McpServerFeatures.SyncToolSpecification metadataTool =
                ConfluenceMcpServer.createGetDocumentMetadataTool(creationService);
        McpSchema.CallToolResult metadataResult = callTool(metadataTool, "get_document_metadata",
                Map.of("page_id", pageId));
        JsonNode metadata = readSuccessfulToolResponse(metadataResult, "get_document_metadata");
        assertTrue(metadata.path("is_managed_document").asBoolean());
        assertTrue(metadata.path("version_consistent").asBoolean());
        assertEquals("draft", metadata.path("status").asText());
        assertTrue(metadata.path("history_consistent").asBoolean());
        assertFalse(metadata.has("diagnostics"),
                "A newly created document must not have history diagnostics");
        assertEquals(pageId, metadata.path("page_id").asText());
        assertEquals(document, metadata.path("document_metadata"));

        JsonNode history = properties.get(pageId, DocumentCreationService.HISTORY_PROPERTY).value();
        assertTrue(history.path("schemaVersion").isIntegralNumber());
        assertEquals(1, history.path("schemaVersion").asInt());
        JsonNode events = history.path("events");
        assertTrue(events.isArray());
        assertEquals(1, events.size());
        JsonNode initialEvent = events.get(0);
        assertTrue(initialEvent.path("eventId").isTextual());
        String eventId = initialEvent.path("eventId").asText();
        assertEquals(UUID.fromString(eventId).toString(), eventId,
                "Initial history eventId must be a canonical UUID");
        assertTrue(initialEvent.path("timestamp").isTextual());
        Instant.parse(initialEvent.path("timestamp").asText());
        assertTrue(initialEvent.path("fromStatus").isNull());
        assertTrue(initialEvent.path("toStatus").isTextual());
        assertEquals("draft", initialEvent.path("toStatus").asText());
        assertTrue(initialEvent.path("actorType").isTextual());
        assertEquals("ai", initialEvent.path("actorType").asText());
        assertTrue(initialEvent.path("pageVersion").isIntegralNumber());
        assertEquals(actualPageVersion, initialEvent.path("pageVersion").asInt());
        assertEquals(eventId, created.path("details").path("initial_event_id").asText());
    }

    private static McpSchema.CallToolResult callTool(
            McpServerFeatures.SyncToolSpecification tool,
            String name,
            Map<String, Object> arguments) {
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder(name)
                .arguments(arguments)
                .build();
        return tool.callHandler().apply(null, request);
    }

    private static JsonNode readSuccessfulToolResponse(McpSchema.CallToolResult result, String toolName)
            throws Exception {
        assertFalse(result.isError(), toolName + " returned an MCP error: " + result.content());
        assertFalse(result.content().isEmpty(), toolName + " returned empty content");
        assertInstanceOf(McpSchema.TextContent.class, result.content().get(0));
        String response = ((McpSchema.TextContent) result.content().get(0)).text();
        return MAPPER.readTree(response);
    }

    private static boolean hasAncestor(JsonNode page, String parentId) {
        JsonNode ancestors = page.path("ancestors");
        if (!ancestors.isArray()) {
            return false;
        }
        for (JsonNode ancestor : ancestors) {
            if (parentId.equals(ancestor.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " to run this integration test");
        }
        return value.trim();
    }

    private static String optionalEnv(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String escapeXml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
