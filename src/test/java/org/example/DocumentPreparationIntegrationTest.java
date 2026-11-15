package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.config.ConfluenceConfig;
import org.example.service.PageService;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in end-to-end integration test for template discovery and the draft
 * create/update workflow. The deterministic test content stands in for the
 * document that an LLM would prepare from the selected template instructions.
 */
class DocumentPreparationIntegrationTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TEMPLATE_PROPERTY = "ai-document-template";

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void discoversTemplateAndCreatesThenUpdatesDraft() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        String catalogRootId = requiredEnv("CONFLUENCE_TEST_TEMPLATES_ROOT_ID");
        String draftsParentId = requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID");

        ConfluenceClient client = new ConfluenceClient(ConfluenceConfig.fromEnvironment());
        TemplateService templateService = new TemplateService(client);

        JsonNode catalog = MAPPER.readTree(templateService.listTemplates(catalogRootId, 0, 100));
        JsonNode results = catalog.path("results");
        assertTrue(results.isArray(), "Template catalog response must contain a results array");
        assertFalse(results.isEmpty(), "No active templates were found in the configured test catalog");

        String requestedType = optionalEnv("CONFLUENCE_TEST_TEMPLATE_TYPE");
        List<JsonNode> matchingTemplates = new ArrayList<>();
        for (JsonNode candidate : results) {
            String templateId = candidate.path("id").asText("");
            assertFalse(templateId.isBlank(), "Catalog entry must have a page ID");
            assertTrue(templateService.isActiveTemplate(templateId),
                    "TemplateService returned a page that is not active: " + templateId);

            JsonNode property = MAPPER.readTree(client.getContentProperty(templateId, TEMPLATE_PROPERTY));
            String templateType = property.path("value").path("templateType").asText("");
            if (requestedType == null || requestedType.equals(templateType)) {
                matchingTemplates.add(candidate);
            }
        }

        assertFalse(matchingTemplates.isEmpty(), requestedType == null
                ? "No active template is available"
                : "No active template has templateType=" + requestedType);

        // When no type is specified, use the first active template returned by Confluence.
        JsonNode selectedTemplate = matchingTemplates.get(0);
        String templateId = selectedTemplate.path("id").asText();
        String templateTitle = selectedTemplate.path("title").asText("");
        assertFalse(templateTitle.isBlank(), "Selected template must have a title");

        JsonNode templatePage = MAPPER.readTree(client.getPage(templateId));
        String templateInstructions = templatePage.path("body").path("storage").path("value").asText("");
        assertFalse(templateInstructions.isBlank(), "Selected template must contain instructions/content");
        assertEquals(spaceKey, templatePage.path("space").path("key").asText(),
                "The selected template must belong to the test space");

        String suffix = Long.toString(System.currentTimeMillis());
        String draftTitle = "MCP document preparation integration test " + suffix;
        String initialContent = "<h1>Integration test document</h1>"
                + "<p>Prepared using template: " + escapeXml(templateTitle) + "</p>"
                + "<p>Template type: " + escapeXml(requestedType == null ? "selected-active-template" : requestedType)
                + "</p><p>Initial deterministic test content " + suffix + "</p>";
        String updatedContent = initialContent
                + "<h2>Verification</h2><p>Updated deterministic test content " + suffix + "</p>";

        PageService pageService = new PageService(client, draftsParentId);
        var created = pageService.createPage(draftTitle, spaceKey, initialContent, false);
        assertTrue(created.created());
        assertNotNull(created.id());
        assertEquals(spaceKey, created.spaceKey());
        assertNotNull(created.version(), "Confluence should return the initial draft version");

        JsonNode createdPage = MAPPER.readTree(client.getPage(created.id()));
        assertEquals(created.id(), createdPage.path("id").asText());
        assertEquals(draftTitle, createdPage.path("title").asText());
        assertEquals(spaceKey, createdPage.path("space").path("key").asText());
        assertTrue(createdPage.path("body").path("storage").path("value").asText()
                .contains("Prepared using template: " + escapeXml(templateTitle)));

        var updated = pageService.updatePage(created.id(), null, updatedContent, false);
        assertTrue(updated.updated());
        assertEquals(created.id(), updated.pageId());
        assertEquals(created.version() + 1, updated.version());

        JsonNode finalPage = MAPPER.readTree(client.getPage(created.id()));
        assertEquals(updated.version().intValue(), finalPage.path("version").path("number").asInt());
        String finalContent = finalPage.path("body").path("storage").path("value").asText();
        assertTrue(finalContent.contains("Updated deterministic test content " + suffix));
        assertTrue(finalContent.contains("<h2>Verification</h2>"));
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
