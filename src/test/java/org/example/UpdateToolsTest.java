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
    void requiresValidExpectedVersionBeforeReadingPage() {
        var client = new TestConfluenceClient();
        var spec = PageWriteTools.createUpdatePageTool(new PageService(client, "900"));
        assertTrue(spec.tool().inputSchema().get("required") instanceof java.util.List<?> required
                && required.contains("expected_version"));
        var missing = invoke(spec, Map.of("page_id", "123", "content", "body", "dry_run", true));
        assertTrue(missing.isError());
        assertTrue(text(missing).contains("expected_version"));
        for (Object invalid : new Object[]{0, -1, 4.5, "4", Integer.MAX_VALUE, 4294967300L}) {
            var error = invoke(spec, Map.of("page_id", "123", "content", "body", "expected_version", invalid));
            assertTrue(error.isError());
            assertTrue(text(error).contains("expected_version"));
        }
        assertTrue(client.calls.isEmpty());
    }

    @Test
    void returnsTemplateDiagnosticForDirectChild() {
        var client = new TestConfluenceClient();
        client.stubPage("123", """
                {"type":"page","id":"123","ancestors":[{"id":"900"}],"version":{"number":4}}
                """);
        var result = invoke(PageWriteTools.createUpdatePageTool(new PageService(client, "900")),
                Map.of("page_id", "123", "content", "body", "expected_version", 4));
        assertTrue(result.isError());
        assertTrue(text(result).contains("TEMPLATE_UPDATE_FORBIDDEN"));
        assertNull(client.calls.get("updatePage"));
    }

    @Test
    void updatePageDryRunValidatesWithoutWriting() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("123", "{\"type\":\"page\",\"id\":\"123\",\"title\":\"Existing\","
                + "\"ancestors\":[],\"space\":{\"key\":\"DEV\"},\"version\":{\"number\":4}}");

        McpSchema.CallToolResult result =
                invoke(PageWriteTools.createUpdatePageTool(new PageService(client, "900")),
                        Map.of("page_id", "123", "expected_version", 4, "content", "<p>New</p>", "dry_run", true));

        assertFalse(result.isError());
        assertTrue(text(result).contains("\"dry_run\":true"), text(result));
        assertNull(client.calls.get("updatePage"), "dry run must not update the page");
    }

    @Test
    void updatePageRejectsMissingPageId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageWriteTools.createUpdatePageTool(new PageService(client, "900")),
                        Map.of("expected_version", 4, "content", "<p>New</p>"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("page_id"));
    }

    @Test
    void updatePageRejectsMissingContent() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageWriteTools.createUpdatePageTool(new PageService(client, "900")),
                        Map.of("page_id", "123", "expected_version", 4));

        assertTrue(result.isError());
        assertTrue(text(result).contains("content"));
    }
}
