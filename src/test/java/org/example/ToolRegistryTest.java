package org.example;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import static org.junit.jupiter.api.Assertions.*;

class ToolRegistryTest {
    @Test
    void registrationIsLazyAndNamesAreUnique() {
        var client = new TestConfluenceClient();
        var confirmations = new Semaphore(1);
        try (var reader = Executors.newSingleThreadExecutor()) {
            var tools = ToolRegistry.tools(client, confirmations, reader);
            assertEquals(15, tools.size());
            assertEquals(tools.size(), tools.stream().map(spec -> spec.tool().name()).distinct().count());
            tools.forEach(spec -> assertNotNull(spec.callHandler(), spec.tool().name()));
            assertTrue(client.calls.isEmpty());
            assertEquals(1, confirmations.availablePermits());
        }
    }

    @Test
    void registeredHandlersPreserveResultsAndValidationAcrossGroups() {
        var client = new TestConfluenceClient();
        client.stub("searchPages", "{\"results\":[]}");
        client.stubPage("123", "{\"type\":\"page\",\"id\":\"123\",\"space\":{\"key\":\"DOC\"}}");
        try (var reader = Executors.newSingleThreadExecutor()) {
            var tools = ToolRegistry.tools(client, new Semaphore(1), reader);
            var search = call(tools, "search_pages", Map.of("query", "roadmap", "space_key", "*"));
            assertFalse(search.isError());
            assertEquals(List.of("roadmap", "*"), client.calls.get("searchPages"));

            var template = call(tools, "get_page_template", Map.of());
            assertTrue(template.isError());
            assertTrue(text(template).contains("page_id"));

            var preview = call(tools, "create_page", Map.of(
                    "parent_page_id", "123", "title", "Preview", "content", "body", "dry_run", true));
            assertFalse(preview.isError());
            assertNull(client.calls.get("createPage"));

            var batch = call(tools, "get_pages", Map.of("page_ids", List.of("123")));
            assertFalse(batch.isError());
            assertTrue(text(batch).contains("\"id\":\"123\""));
            assertFalse(reader.isShutdown());
        }
    }

    private static McpSchema.CallToolResult call(List<SyncToolSpecification> tools, String name,
                                                Map<String, Object> arguments) {
        var spec = tools.stream().filter(tool -> name.equals(tool.tool().name())).findFirst().orElseThrow();
        return spec.callHandler().apply(null, McpSchema.CallToolRequest.builder(name).arguments(arguments).build());
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }
}
