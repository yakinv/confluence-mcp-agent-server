package org.example;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.service.PageService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the update_page tool factory: argument parsing and the dry-run
 * path. Error diagnostics are covered by UpdatePageToolDiagnosticsTest.
 */
class UpdateToolsTest {

    private static McpSchema.CallToolResult invoke(McpServerFeatures.SyncToolSpecification spec,
                                                   Map<String, Object> args) {
        McpSchema.CallToolRequest request =
                McpSchema.CallToolRequest.builder("update_page").arguments(args).build();
        return spec.callHandler().apply(null, request);
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    @Test
    void updatePageDryRunValidatesWithoutWriting() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("123", "{\"type\":\"page\",\"id\":\"123\",\"title\":\"Existing\","
                + "\"space\":{\"key\":\"DEV\"},\"version\":{\"number\":4}}");

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createUpdatePageTool(new PageService(client)),
                        Map.of("page_id", "123", "content", "<p>New</p>", "dry_run", true));

        assertFalse(result.isError());
        assertTrue(text(result).contains("\"dry_run\":true"), text(result));
        assertNull(client.calls.get("updatePage"), "dry run must not update the page");
    }

    @Test
    void updatePageRejectsMissingPageId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createUpdatePageTool(new PageService(client)),
                        Map.of("content", "<p>New</p>"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("page_id"));
    }

    @Test
    void updatePageRejectsMissingContent() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createUpdatePageTool(new PageService(client)),
                        Map.of("page_id", "123"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("content"));
    }
}
