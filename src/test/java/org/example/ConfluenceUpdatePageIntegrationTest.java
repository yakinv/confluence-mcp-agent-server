package org.example;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.example.service.PageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in integration test. Creates and updates a real page in the configured test space. */
class ConfluenceUpdatePageIntegrationTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void createsUpdatesReadsBackAndCleansPage() throws Exception {
        IntegrationTestClient client = IntegrationTestClient.fromEnvironment();
        PageService service = new PageService(client, IntegrationTestClient.templatesRootId());
        String suffix = Long.toString(System.currentTimeMillis());
        String title = "MCP update integration test " + suffix;
        String initialContent = "<p>Initial integration content " + suffix + "</p>";
        String updatedContent = "<p>Updated integration content " + suffix + "</p>";
        String pageId = null;
        boolean verified = false;
        try {
            var created = service.createPage(client.parentId, title, initialContent, false);
            assertTrue(created.created()); assertNotNull(created.id());
            pageId = created.id();
            assertEquals(client.spaceKey, created.spaceKey());
            assertNotNull(created.version(), "Confluence should return the initial page version");
            var updated = service.updatePage(pageId, created.version(), null, updatedContent, false);
            assertTrue(updated.updated()); assertEquals(pageId, updated.pageId());
            assertEquals(created.version() + 1, updated.version());
            JsonNode page = mapper.readTree(client.getPage(pageId));
            assertEquals(pageId, page.path("id").asText());
            assertEquals(updated.version().intValue(), page.path("version").path("number").asInt());
            assertEquals(title, page.path("title").asText());
            assertTrue(page.path("body").path("storage").path("value").asText().contains(updatedContent));
            verified = true;
        } finally {
            cleanup(client, pageId, verified);
        }
    }

    private static void cleanup(ConfluenceClient client, String pageId, boolean verified) throws Exception {
        if (pageId == null) return;
        if (!verified) {
            System.err.println("ConfluenceUpdatePageIntegrationTest retained page for diagnosis: page_id=" + pageId);
            return;
        }
        client.deletePage(pageId);
        try { client.getPage(pageId); fail("Expected successful test page to be deleted"); }
        catch (ConfluenceApiException e) { assertEquals(404, e.statusCode()); }
    }
}
