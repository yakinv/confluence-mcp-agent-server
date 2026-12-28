package org.example;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.service.TemplateService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the read-only MCP tool factories through their call handlers:
 * argument parsing, delegation to the gateway and error handling.
 */
class ReadToolsTest {

    private static McpSchema.CallToolResult invoke(McpServerFeatures.SyncToolSpecification spec,
                                                   String toolName, Map<String, Object> args) {
        McpSchema.CallToolRequest request =
                McpSchema.CallToolRequest.builder(toolName).arguments(args).build();
        return spec.callHandler().apply(null, request);
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    @Test
    void singleAndBatchReadsRequireJsonObjects() {
        var client = new TestConfluenceClient();
        for (String response : List.of("", "   ", "null", "[]", "false", "42", "\"private\"")) {
            client.stubPage("123", response);
            assertTrue(invoke(PageReadTools.createGetPageTool(client),
                    "get_page", Map.of("page_id", "123")).isError(), response);
            assertTrue(invoke(PageStructureTools.createGetPagesTool(client, ForkJoinPool.commonPool()),
                    "get_pages", Map.of("page_ids", List.of("123"))).isError(), response);
        }
    }

    @Test
    void singleAndBatchReadsRejectDuplicateFieldsWithoutExposingResponse() {
        var client = new TestConfluenceClient();
        client.stubPage("123", """
                {"id":"123","version":{"number":4,"number":5},"title":"private title"}
                """);
        var single = invoke(PageReadTools.createGetPageTool(client), "get_page", Map.of("page_id", "123"));
        var batch = invoke(PageStructureTools.createGetPagesTool(client, ForkJoinPool.commonPool()),
                "get_pages", Map.of("page_ids", List.of("123")));
        for (var result : List.of(single, batch)) {
            assertTrue(result.isError());
            assertFalse(text(result).contains("private title"));
        }
    }

    @Test
    void repeatedKeysInDifferentObjectsAreAllowed() {
        var client = new TestConfluenceClient();
        String response = "{\"results\":[{\"id\":\"123\"},{\"id\":\"456\"}]}";
        client.stub("searchPages", response);
        var result = invoke(PageReadTools.createSearchPagesTool(client), "search_pages", Map.of("query", "test"));
        assertFalse(result.isError());
        assertEquals(response, text(result));
    }

    // --- search_pages ---

    @Test
    void searchPagesDelegatesQueryAndSpaceKey() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stub("searchPages", "{\"results\":[]}");

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createSearchPagesTool(client), "search_pages",
                        Map.of("query", "roadmap", "space_key", "DEV"));

        assertFalse(result.isError());
        assertEquals(List.of("roadmap", "DEV"), client.calls.get("searchPages"));
        assertEquals("{\"results\":[]}", text(result));
    }

    @Test
    void searchPagesUsesDefaultSpaceKeyWhenAbsent() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stub("searchPages", "{\"results\":[]}");

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createSearchPagesTool(client), "search_pages",
                        Map.of("query", "roadmap"));

        assertFalse(result.isError());
        assertEquals(Arrays.asList("roadmap", null), client.calls.get("searchPages"));
    }

    @Test
    void searchPagesRejectsMissingQuery() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createSearchPagesTool(client), "search_pages", Map.of());

        assertTrue(result.isError());
        assertTrue(text(result).contains("query"));
    }

    @Test
    void searchFailureDoesNotReturnExceptionTextContainingUserDataOrSecrets() {
        ConfluenceClient client = new ConfluenceClient() {
            @Override public String searchPages(String query, String spaceKey) throws IOException {
                throw new IOException("query=confidential-title Authorization=Bearer secret-value");
            }
        };

        McpSchema.CallToolResult result = invoke(PageReadTools.createSearchPagesTool(client),
                "search_pages", Map.of("query", "confidential-title"));

        assertTrue(result.isError());
        assertFalse(text(result).contains("confidential-title"));
        assertFalse(text(result).contains("secret-value"));
        assertTrue(text(result).contains("IOException"));
    }

    @Test
    void httpErrorDoesNotExposeResponseBodyOrCauseThroughMcp() {
        String secretResponse = "private page body; query=restricted-search; Bearer very-secret-token";
        ConfluenceClient client = new ConfluenceClient() {
            @Override public String searchPages(String query, String spaceKey) throws IOException {
                throw new ConfluenceApiException(500, secretResponse);
            }
        };

        McpSchema.CallToolResult result = invoke(PageReadTools.createSearchPagesTool(client),
                "search_pages", Map.of("query", "restricted-search"));
        String diagnostic = text(result);

        assertTrue(result.isError());
        assertTrue(diagnostic.contains("HTTP 500"));
        assertTrue(diagnostic.contains("server error"));
        assertFalse(diagnostic.contains("private page body"));
        assertFalse(diagnostic.contains("restricted-search"));
        assertFalse(diagnostic.contains("very-secret-token"));
    }

    // --- list_pages ---

    @Test
    void listPagesDelegatesPagination() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stub("listPages", "{\"results\":[]}");

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createListPagesTool(client), "list_pages",
                        Map.of("space_key", "DEV", "start", 5, "limit", 10));

        assertFalse(result.isError());
        assertEquals(List.of("DEV", 5, 10), client.calls.get("listPages"));
    }

    @Test
    void listPagesUsesDefaultPagination() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stub("listPages", "{}");

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createListPagesTool(client), "list_pages",
                        Map.of("space_key", "DEV"));

        assertFalse(result.isError());
        assertEquals(List.of("DEV", 0, 25), client.calls.get("listPages"));
    }

    @Test
    void listPagesRejectsMissingSpaceKey() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createListPagesTool(client), "list_pages", Map.of());

        assertTrue(result.isError());
        assertTrue(text(result).contains("space_key"));
    }

    @Test
    void listPagesRejectsNonIntegerLimit() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createListPagesTool(client), "list_pages",
                        Map.of("space_key", "DEV", "limit", "ten"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("limit"));
    }

    // --- get_page ---

    @Test
    void getPageDelegatesPageId() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stub("getPage", "{\"id\":\"123\"}");

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createGetPageTool(client), "get_page", Map.of("page_id", "123"));

        assertFalse(result.isError());
        assertEquals("123", client.calls.get("getPage"));
    }

    @Test
    void getPageRejectsMissingId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createGetPageTool(client), "get_page", Map.of());

        assertTrue(result.isError());
        assertTrue(text(result).contains("page_id"));
    }

    // --- list_page_versions ---

    @Test
    void listPageVersionsDelegatesArguments() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stub("listPageVersions", "{\"results\":[]}");

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createListPageVersionsTool(client), "list_page_versions",
                        Map.of("page_id", "123", "start", 2, "limit", 7));

        assertFalse(result.isError());
        assertEquals(List.of("123", 2, 7), client.calls.get("listPageVersions"));
    }

    @Test
    void listPageVersionsRejectsMissingPageId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createListPageVersionsTool(client), "list_page_versions", Map.of());

        assertTrue(result.isError());
    }

    // --- get_page_version ---

    @Test
    void getPageVersionDelegatesArguments() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stub("getPageVersion", "{\"id\":\"123\"}");

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createGetPageVersionTool(client), "get_page_version",
                        Map.of("page_id", "123", "version", 4));

        assertFalse(result.isError());
        assertEquals(List.of("123", 4), client.calls.get("getPageVersion"));
    }

    @Test
    void getPageVersionRejectsNonPositiveVersion() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageReadTools.createGetPageVersionTool(client), "get_page_version",
                        Map.of("page_id", "123", "version", 0));

        assertTrue(result.isError());
        assertTrue(text(result).contains("version"));
    }

    // --- get_page_template ---

    @Test
    void getPageTemplateReturnsPageInsideHierarchy() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("777", "{\"type\":\"page\",\"id\":\"777\",\"ancestors\":[{\"id\":\"100\"}]}");

        McpSchema.CallToolResult result =
                invoke(TemplateTools.createGetPageTemplateTool(new TemplateService(client), () -> "100"),
                        "get_page_template", Map.of("page_id", "777"));

        assertFalse(result.isError());
        assertEquals("777", client.calls.get("getPage"));
        assertEquals(1, client.pageReads.get());
        assertEquals("{\"type\":\"page\",\"id\":\"777\",\"ancestors\":[{\"id\":\"100\"}]}", text(result));
    }

    @Test
    void getPageTemplateRejectsWrongIdentityOrType() {
        var client = new TestConfluenceClient();
        var tool = TemplateTools.createGetPageTemplateTool(new TemplateService(client), () -> "100");
        for (String fields : List.of("\"type\":\"page\",\"id\":\"778\"", "\"type\":\"page\"",
                "\"type\":\"blogpost\",\"id\":\"777\"")) {
            client.stubPage("777", "{" + fields + ",\"ancestors\":[{\"id\":\"100\"}]}");
            assertTrue(invoke(tool, "get_page_template", Map.of("page_id", "777")).isError());
        }
    }

    @Test
    void getPageTemplateRejectsPageOutsideHierarchy() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("777", "{\"type\":\"page\",\"id\":\"777\",\"ancestors\":[{\"id\":\"999\"}]}");

        McpSchema.CallToolResult result =
                invoke(TemplateTools.createGetPageTemplateTool(new TemplateService(client), () -> "100"),
                        "get_page_template", Map.of("page_id", "777"));

        assertTrue(result.isError());
    }

    @Test
    void getPageTemplateRejectsMissingPageId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(TemplateTools.createGetPageTemplateTool(new TemplateService(client), () -> "100"),
                        "get_page_template", Map.of());

        assertTrue(result.isError());
    }

    // --- get_page_tree ---

    @Test
    void getPageTreeDelegatesRootAndDepth() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("100", "{\"type\":\"page\",\"id\":\"100\",\"title\":\"Root\",\"version\":{\"number\":1}}");
        client.stub("listChildPages", "{\"results\":[]}");

        McpSchema.CallToolResult result =
                invoke(PageStructureTools.createGetPageTreeTool(client), "get_page_tree",
                        Map.of("root_page_id", "100", "max_depth", 2));

        assertFalse(result.isError());
        assertEquals(List.of("100", 0, 100), client.calls.get("listChildPages"));
        assertTrue(text(result).contains("\"root_page_id\":\"100\""));
    }

    @Test
    void getPageTreeRejectsMissingRootId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageStructureTools.createGetPageTreeTool(client), "get_page_tree", Map.of());

        assertTrue(result.isError());
        assertTrue(text(result).contains("root_page_id"));
    }

    // --- get_outgoing_links ---

    @Test
    void getOutgoingLinksDelegatesPageId() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("123", "{\"type\":\"page\",\"id\":\"123\",\"space\":{\"key\":\"DEV\"},"
                + "\"body\":{\"storage\":{\"value\":\"<p>text</p>\"}}}");

        McpSchema.CallToolResult result =
                invoke(PageStructureTools.createGetOutgoingLinksTool(client), "get_outgoing_links",
                        Map.of("page_id", "123"));

        assertFalse(result.isError());
        assertEquals("123", client.calls.get("getPage"));
        assertTrue(text(result).contains("\"page_id\":\"123\""));
    }

    @Test
    void getOutgoingLinksRejectsMissingPageId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageStructureTools.createGetOutgoingLinksTool(client), "get_outgoing_links", Map.of());

        assertTrue(result.isError());
        assertTrue(text(result).contains("page_id"));
    }

    // --- get_pages ---

    @Test
    void getPagesDelegatesEachPageId() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("1", "{\"id\":\"1\"}");
        client.stubPage("2", "{\"id\":\"2\"}");

        McpSchema.CallToolResult result =
                invoke(PageStructureTools.createGetPagesTool(client, ForkJoinPool.commonPool()), "get_pages",
                        Map.of("page_ids", List.of("1", "2")));

        assertFalse(result.isError());
        assertTrue(text(result).contains("\"id\":\"1\""));
        assertTrue(text(result).contains("\"id\":\"2\""));
    }

    @Test
    void getPagesRejectsEmptyList() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageStructureTools.createGetPagesTool(client, ForkJoinPool.commonPool()), "get_pages",
                        Map.of("page_ids", List.of()));

        assertTrue(result.isError());
        assertTrue(text(result).contains("page_ids"));
    }

    @Test
    void getPagesRejectsNonNumericId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(PageStructureTools.createGetPagesTool(client, ForkJoinPool.commonPool()), "get_pages",
                        Map.of("page_ids", List.of("abc")));

        assertTrue(result.isError());
    }
}
