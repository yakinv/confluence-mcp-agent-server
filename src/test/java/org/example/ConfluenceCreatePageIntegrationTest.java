package org.example;

import org.example.service.PageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in integration test. It creates a real page, so it only runs when
 * CONFLUENCE_INTEGRATION_TEST=true is explicitly set and CONFLUENCE_TEST_PARENT_PAGE_ID
 * points to a page in CONFLUENCE_TEST_SPACE_KEY.
 */
class ConfluenceCreatePageIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "CONFLUENCE_INTEGRATION_TEST", matches = "true")
    void createsPageUnderExplicitParentAndReadsItBack() throws Exception {
        IntegrationTestClient client = IntegrationTestClient.fromEnvironment();
        PageService service = new PageService(client);
        String title = "MCP integration test " + System.currentTimeMillis();
        String content = "<p>Created by the Confluence MCP integration test.</p>";
        String pageId = null;
        boolean verified = false;
        try {
            var created = service.createPage(client.parentId, title, content, false);
            assertTrue(created.created()); assertNotNull(created.id());
            pageId = created.id();
            assertEquals(title, created.title()); assertEquals(client.spaceKey, created.spaceKey());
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
}
