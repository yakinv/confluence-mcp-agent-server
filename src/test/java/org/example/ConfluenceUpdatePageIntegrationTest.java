package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.config.ConfluenceConfig;
import org.example.service.PageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in integration test. Creates and updates a real page in the configured test space. */
class ConfluenceUpdatePageIntegrationTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void createsUpdatesAndReadsBackPageWithIncrementedVersion() throws Exception {
        String spaceKey = requiredEnv("CONFLUENCE_TEST_SPACE_KEY");
        ConfluenceClient client = new ConfluenceClient(ConfluenceConfig.fromEnvironment());
        PageService service = new PageService(client, requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID"));
        String suffix = Long.toString(System.currentTimeMillis());
        String title = "MCP update integration test " + suffix;
        String initialContent = "<p>Initial integration content " + suffix + "</p>";
        String updatedContent = "<p>Updated integration content " + suffix + "</p>";

        var created = service.createPage(title, spaceKey, initialContent, false);
        assertTrue(created.created());
        assertNotNull(created.id());
        assertNotNull(created.version(), "Confluence should return the initial page version");

        var updated = service.updatePage(created.id(), null, updatedContent, false);
        assertTrue(updated.updated());
        assertEquals(created.id(), updated.pageId());
        assertEquals(created.version() + 1, updated.version());

        JsonNode page = mapper.readTree(client.getPage(created.id()));
        assertEquals(created.id(), page.path("id").asText());
        assertEquals(updated.version().intValue(), page.path("version").path("number").asInt());
        assertEquals(title, page.path("title").asText());
        assertTrue(page.path("body").path("storage").path("value").asText().contains(updatedContent));
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " to run the integration test");
        }
        return value.trim();
    }
}
