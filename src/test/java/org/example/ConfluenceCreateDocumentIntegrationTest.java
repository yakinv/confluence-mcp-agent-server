package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.config.ConfluenceConfig;
import org.example.service.ContentPropertyService;
import org.example.service.DocumentCreationService;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in integration test. Creates one managed AI document in the configured
 * test drafts tree and leaves it in Confluence for manual inspection.
 */
class ConfluenceCreateDocumentIntegrationTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void validatesAndCreatesManagedDocumentWithInitialHistory() throws Exception {
        String expectedSpaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        ConfluenceClient client = new ConfluenceClient(ConfluenceConfig.fromEnvironment());
        TemplateService templateService = new TemplateService(client);
        ContentPropertyService properties = new ContentPropertyService(client);
        DocumentCreationService creationService = new DocumentCreationService(client, draftsParentId);

        JsonNode catalog = MAPPER.readTree(templateService.listTemplates(catalogRootId, 0, 100));
        JsonNode results = catalog.path("results");
        assertTrue(results.isArray(), "Template catalog response must contain a results array");
        assertFalse(results.isEmpty(), "No active templates were found in the configured test catalog");

        String requestedType = optionalEnv("CONFLUENCE_TEST_TEMPLATE_TYPE");
        List<JsonNode> candidates = new ArrayList<>();
        for (JsonNode candidate : results) {
            String id = candidate.path("id").asText("");
            assertFalse(id.isBlank(), "Template catalog entry must contain a page ID");
            JsonNode property = MAPPER.readTree(client.getContentProperty(id,
                    DocumentCreationService.TEMPLATE_PROPERTY));
            String type = property.path("value").path("templateType").asText("");
            if (requestedType == null || requestedType.equals(type)) {
                candidates.add(candidate);
            }
        }
        assertFalse(candidates.isEmpty(), requestedType == null
                ? "No active template is available"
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

        String suffix = Long.toString(System.currentTimeMillis());
        String title = "Managed document integration test " + suffix;
        String content = "<h1>Managed document integration test</h1>"
                + "<p>Template type: " + escapeXml(documentType) + "</p>"
                + "<p>Created by ConfluenceCreateDocumentIntegrationTest: " + suffix + "</p>";

        // A successful dry run must validate the same prerequisites without creating anything.
        var dryRun = creationService.createDocument(title + " dry run", templateId,
                templateVersion, content, true);
        assertTrue(dryRun.valid(), "Dry run should be valid: " + dryRun.error_message());
        assertFalse(dryRun.success(), "Dry run must not report a created document");
        assertNull(dryRun.page_id(), "Dry run must not create a page");
        assertFalse(dryRun.metadata_created());
        assertFalse(dryRun.history_created());
        assertEquals(expectedSpaceKey, dryRun.space_key());

        // A stale template version must be rejected before any page is created.
        int staleVersion = templateVersion == 1 ? templateVersion + 1 : templateVersion - 1;
        var stale = creationService.createDocument(title + " stale version", templateId,
                staleVersion, content, false);
        assertFalse(stale.success());
        assertEquals("TEMPLATE_VERSION_CHANGED", stale.error_code());
        assertNull(stale.page_id(), "Stale template version must not create a page");

        // This call intentionally creates a real page in the dedicated test drafts tree.
        var created = creationService.createDocument(title, templateId, templateVersion, content, false);
        assertTrue(created.success(), "Document creation failed: " + created.error_code()
                + " / " + created.error_message());
        assertTrue(created.valid());
        assertNotNull(created.page_id());
        assertEquals(expectedSpaceKey, created.space_key());
        assertEquals("draft", created.document_status());
        assertEquals(templateId, created.template_page_id());
        assertEquals(templateVersion, created.template_page_version());
        assertTrue(created.metadata_created());
        assertTrue(created.history_created());

        JsonNode createdPage = MAPPER.readTree(client.getPage(created.page_id()));
        assertEquals(created.page_id(), createdPage.path("id").asText());
        assertEquals(title, createdPage.path("title").asText());
        assertEquals(expectedSpaceKey, createdPage.path("space").path("key").asText());
        boolean hasConfiguredParent = false;
        for (JsonNode ancestor : createdPage.path("ancestors")) {
            if (draftsParentId.equals(ancestor.path("id").asText())) {
                hasConfiguredParent = true;
                break;
            }
        }
        assertTrue(hasConfiguredParent,
                "Managed document must be created under CONFLUENCE_TEST_DRAFTS_PARENT_ID");
        int actualPageVersion = createdPage.path("version").path("number").asInt(0);
        assertTrue(actualPageVersion > 0, "Created page must expose its Confluence version");
        assertEquals(actualPageVersion, created.page_version());
        assertTrue(createdPage.path("body").path("storage").path("value").asText().contains(suffix));

        JsonNode document = properties.get(created.page_id(),
                DocumentCreationService.DOCUMENT_PROPERTY).value();
        assertEquals(1, document.path("schemaVersion").asInt());
        assertEquals(documentType, document.path("documentType").asText());
        assertEquals("draft", document.path("status").asText());
        assertEquals(templateId, document.path("templatePageId").asText());
        assertEquals(templateVersion, document.path("templatePageVersion").asInt());
        assertEquals(actualPageVersion, document.path("currentPageVersion").asInt());
        assertTrue(document.path("createdAt").isTextual());
        assertTrue(document.path("updatedAt").isTextual());
        assertFalse(document.has("pendingStatusEvent"),
                "Successful creation must clear pendingStatusEvent");

        JsonNode history = properties.get(created.page_id(),
                DocumentCreationService.HISTORY_PROPERTY).value();
        assertEquals(1, history.path("schemaVersion").asInt());
        JsonNode events = history.path("events");
        assertTrue(events.isArray());
        assertEquals(1, events.size());
        JsonNode initialEvent = events.get(0);
        assertTrue(initialEvent.path("eventId").isTextual());
        assertTrue(initialEvent.path("timestamp").isTextual());
        assertTrue(initialEvent.path("fromStatus").isNull());
        assertEquals("draft", initialEvent.path("toStatus").asText());
        assertEquals("ai", initialEvent.path("actorType").asText());
        assertEquals(actualPageVersion, initialEvent.path("pageVersion").asInt());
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
