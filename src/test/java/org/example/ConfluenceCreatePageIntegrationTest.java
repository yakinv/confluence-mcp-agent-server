package org.example;

import org.example.config.ConfluenceConfig;
import org.example.service.PageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in integration test. It creates a real page, so it only runs when
 * CONFLUENCE_INTEGRATION_TEST=true is explicitly set and CONFLUENCE_TEST_DRAFTS_PARENT_ID
 * points to a root page in CONFLUENCE_TEST_SPACE_KEY.
 */
class ConfluenceCreatePageIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void createsPageInConfiguredTestSpaceAndReadsItBack() throws Exception {
        ConfluenceClient client = new ConfluenceClient(ConfluenceConfig.fromEnvironment());
        PageService service = new PageService(client, requiredEnv("CONFLUENCE_TEST_DRAFTS_PARENT_ID"));
        String title = "MCP integration test " + System.currentTimeMillis();
        String content = "<p>Created by the Confluence MCP integration test.</p>";
        String pageId = null;
        boolean verified = false;
        try {
            var created = service.createPage(title, content, false);
            assertTrue(created.created()); assertNotNull(created.id());
            pageId = created.id();
            assertEquals(title, created.title()); assertFalse(created.spaceKey().isBlank());
            String pageJson = client.getPage(pageId);
            assertTrue(pageJson.contains(pageId));
            assertTrue(pageJson.contains("Created by the Confluence MCP integration test."));
            verified = true;
        } finally {
            cleanup(client, pageId, verified);
        }
    }

    private static void cleanup(ConfluenceClient client, String pageId, boolean verified) throws Exception {
        if (pageId == null) return;
        if (!verified) {
            System.err.println("ConfluenceCreatePageIntegrationTest retained page for diagnosis: page_id=" + pageId);
            return;
        }
        client.deletePage(pageId);
        try { client.getPage(pageId); fail("Expected successful test page to be deleted"); }
        catch (ConfluenceApiException e) { assertEquals(404, e.statusCode()); }
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " to run the integration test");
        }
        return value.trim();
    }
}
