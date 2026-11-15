
package org.example;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ListTemplatesToolTest {

    @Test
    void registersToolWithCorrectNameAndSchema() {
        var specification = ConfluenceMcpServer.createListTemplatesTool(
                () -> "2129921",
                (rootId, start, limit) -> "{}"
        );

        McpSchema.Tool tool = specification.tool();

        assertEquals("list_templates", tool.name());

        assertTrue(tool.description().contains("get_page_template"));

        Map<String, Object> schema = tool.inputSchema();

        assertEquals("object", schema.get("type"));

        @SuppressWarnings("unchecked")
        Map<String, Object> properties =
                (Map<String, Object>) schema.get("properties");

        @SuppressWarnings("unchecked")
        Map<String, Object> start =
                (Map<String, Object>) properties.get("start");

        @SuppressWarnings("unchecked")
        Map<String, Object> limit =
                (Map<String, Object>) properties.get("limit");

        assertEquals("integer", start.get("type"));
        assertEquals(0, start.get("minimum"));

        assertEquals("integer", limit.get("type"));
        assertEquals(1, limit.get("minimum"));
        assertEquals(100, limit.get("maximum"));

        assertTrue(((java.util.List<?>) schema.get("required")).isEmpty());
    }

    @Test
    void handlerPassesRootIdAndPaginationArguments() {
        AtomicReference<String> receivedRootId = new AtomicReference<>();
        AtomicInteger receivedStart = new AtomicInteger(-1);
        AtomicInteger receivedLimit = new AtomicInteger(-1);

        String expectedJson = """
                {
                  "results": [
                    {
                      "id": "2129923",
                      "title": "Test template"
                    }
                  ],
                  "start": 5,
                  "limit": 10,
                  "size": 1
                }
                """;

        var specification = ConfluenceMcpServer.createListTemplatesTool(
                () -> "  2129921  ",
                (rootId, start, limit) -> {
                    receivedRootId.set(rootId);
                    receivedStart.set(start);
                    receivedLimit.set(limit);
                    return expectedJson;
                }
        );

        McpSchema.CallToolRequest request =
                McpSchema.CallToolRequest.builder("list_templates")
                        .arguments(Map.of(
                                "start", 5,
                                "limit", 10
                        ))
                        .build();

        McpSchema.CallToolResult result =
                specification.callHandler().apply(null, request);

        assertFalse(result.isError());

        assertEquals("2129921", receivedRootId.get());
        assertEquals(5, receivedStart.get());
        assertEquals(10, receivedLimit.get());

        assertEquals(
                expectedJson,
                ((McpSchema.TextContent) result.content().get(0)).text()
        );
    }

    @Test
    void handlerUsesDefaultPaginationArguments() {
        AtomicInteger receivedStart = new AtomicInteger(-1);
        AtomicInteger receivedLimit = new AtomicInteger(-1);

        var specification = ConfluenceMcpServer.createListTemplatesTool(
                () -> "2129921",
                (rootId, start, limit) -> {
                    receivedStart.set(start);
                    receivedLimit.set(limit);
                    return "{}";
                }
        );

        McpSchema.CallToolRequest request =
                McpSchema.CallToolRequest.builder("list_templates")
                        .arguments(Map.of())
                        .build();

        McpSchema.CallToolResult result =
                specification.callHandler().apply(null, request);

        assertFalse(result.isError());
        assertEquals(0, receivedStart.get());
        assertEquals(25, receivedLimit.get());
    }

    @Test
    void handlerReturnsErrorWhenRootIdIsMissing() {
        var specification = ConfluenceMcpServer.createListTemplatesTool(
                () -> null,
                (rootId, start, limit) -> {
                    fail("TemplateLister must not be called");
                    return "{}";
                }
        );

        McpSchema.CallToolRequest request =
                McpSchema.CallToolRequest.builder("list_templates")
                        .arguments(Map.of())
                        .build();

        McpSchema.CallToolResult result =
                specification.callHandler().apply(null, request);

        assertTrue(result.isError());
    }
}
