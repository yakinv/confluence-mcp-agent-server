package org.example;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.config.ConfluenceConfig;
import org.example.service.PageService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UpdatePageToolDiagnosticsTest {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    void versionConflictReturnsDiagnosticJsonWithErrorFlag() throws Exception {
        McpServerFeatures.SyncToolSpecification spec = PageWriteTools.createUpdatePageTool(
                new PageService(new FailingClient(new ConfluenceApiException(409)), "900"));

        McpSchema.CallToolResult result = invoke(spec, Map.of("page_id", "123", "expected_version", 4, "content", "<p>x</p>"));

        assertTrue(result.isError());
        JsonNode diagnostic = MAPPER.readTree(((McpSchema.TextContent) result.content().get(0)).text());
        assertEquals("VERSION_CONFLICT", diagnostic.path("error_code").asText());
        assertEquals("123", diagnostic.path("page_id").asText());
        assertFalse(diagnostic.path("retryable").asBoolean(true));
        assertTrue(diagnostic.path("message").asText().contains("409"));
    }

    @Test
    void networkFailureOnPutReturnsUpdateOutcomeUnknownDiagnostic() throws Exception {
        McpServerFeatures.SyncToolSpecification spec = PageWriteTools.createUpdatePageTool(
                new PageService(new FailingClient(new IOException("connection reset")), "900"));

        McpSchema.CallToolResult result = invoke(spec, Map.of("page_id", "123", "expected_version", 4, "content", "<p>x</p>"));

        assertTrue(result.isError());
        JsonNode diagnostic = MAPPER.readTree(((McpSchema.TextContent) result.content().get(0)).text());
        assertEquals("UPDATE_OUTCOME_UNKNOWN", diagnostic.path("error_code").asText());
        assertEquals("123", diagnostic.path("page_id").asText());
        assertFalse(diagnostic.path("retryable").asBoolean(true));
    }

    @Test
    void invalidPutResponseReportsRequestedPageAndDisallowsAutomaticRetry() {
        var client = new TestConfluenceClient();
        client.stubPage("123", """
                {"id":"123","type":"page","ancestors":[],"title":"Title","space":{"key":"DEV"},"version":{"number":4}}
                """);
        client.stub("updatePage", """
                {"id":"999","version":{"number":5},"title":"Unrelated page"}
                """);
        var spec = PageWriteTools.createUpdatePageTool(new PageService(client, "900"));
        var result = invoke(spec, Map.of("page_id", "123", "expected_version", 4, "content", "body"));

        assertTrue(result.isError());
        String text = ((McpSchema.TextContent) result.content().get(0)).text();
        JsonNode diagnostic = MAPPER.readTree(text);
        assertEquals("UPDATE_RESPONSE_INVALID", diagnostic.path("error_code").asText());
        assertEquals("123", diagnostic.path("page_id").asText());
        assertFalse(diagnostic.path("retryable").asBoolean(true));
        assertEquals("id", diagnostic.path("details").path("invalid_field").asText());
        assertEquals(5, diagnostic.path("details").path("expected_new_version").asInt());
        assertFalse(text.contains("Unrelated page"));
    }

    @Test
    void genericValidationFailureKeepsPlainErrorText() {
        McpServerFeatures.SyncToolSpecification spec = PageWriteTools.createUpdatePageTool(
                new PageService(new FailingClient(new IOException("unused")), "900"));

        McpSchema.CallToolResult result = invoke(spec, Map.of("page_id", "abc", "expected_version", 4, "content", "<p>x</p>"));

        assertTrue(result.isError());
        String text = ((McpSchema.TextContent) result.content().get(0)).text();
        assertTrue(text.contains("Confluence MCP error"));
    }

    private static McpSchema.CallToolResult invoke(McpServerFeatures.SyncToolSpecification spec, Map<String, Object> args) {
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder("update_page")
                .arguments(args)
                .build();
        return spec.callHandler().apply(null, request);
    }

    private static final class FailingClient extends ConfluenceClient {
        private final IOException putFailure;

        private FailingClient(IOException putFailure) {
            super(new ConfluenceConfig("http://localhost", "test-token",
                    Duration.ofSeconds(1), Duration.ofSeconds(1), 10));
            this.putFailure = putFailure;
        }

        @Override
        public String getPage(String pageId) throws IOException {
            return "{\"id\":\"123\",\"type\":\"page\",\"ancestors\":[],\"title\":\"Existing title\",\"space\":{\"key\":\"DEV\"},\"version\":{\"number\":4}}";
        }

        @Override
        public String updatePage(String pageId, String jsonPayload) throws IOException {
            throw putFailure;
        }
    }
}
