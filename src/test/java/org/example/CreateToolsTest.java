package org.example;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.service.DocumentCreationService;
import org.example.service.PageService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the page creation tool factories: argument parsing,
 * rejection of server-controlled arguments and delegation to the services.
 */
class CreateToolsTest {

    private static McpSchema.CallToolResult invoke(McpServerFeatures.SyncToolSpecification spec,
                                                   String toolName, Map<String, Object> args) {
        McpSchema.CallToolRequest request =
                McpSchema.CallToolRequest.builder(toolName).arguments(args).build();
        return spec.callHandler().apply(null, request);
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    // --- create_page ---

    @Test
    void createPageDryRunValidatesWithoutWriting() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("555001", "{\"type\":\"page\",\"id\":\"555001\",\"space\":{\"key\":\"DEV\"}}");

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageTool(new PageService(client)),
                        "create_page",
                        Map.of("title", "Draft", "content", "<p>Body</p>",
                                "parent_page_id", "555001", "dry_run", true));

        assertFalse(result.isError());
        assertTrue(text(result).contains("\"dry_run\":true"), text(result));
        assertNull(client.calls.get("createPage"), "dry run must not create a page");
    }

    @Test
    void createPageRejectsMissingTitle() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageTool(new PageService(client)),
                        "create_page",
                        Map.of("content", "<p>Body</p>", "parent_page_id", "555001"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("title"));
    }

    @Test
    void createPageRejectsMissingContent() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageTool(new PageService(client)),
                        "create_page",
                        Map.of("title", "Draft", "parent_page_id", "555001"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("content"));
    }

    @Test
    void createPageRejectsMissingParentPageId() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageTool(new PageService(client)),
                        "create_page",
                        Map.of("title", "Draft", "content", "<p>Body</p>"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("parent_page_id"));
    }

    @Test
    void createPageRejectsServerControlledArguments() {
        TestConfluenceClient client = new TestConfluenceClient();

        McpSchema.CallToolResult withParent =
                invoke(ConfluenceMcpServer.createCreatePageTool(new PageService(client)),
                        "create_page",
                        Map.of("title", "Draft", "content", "<p>Body</p>",
                                "parent_page_id", "555001", "parent_id", "9"));

        McpSchema.CallToolResult withSpace =
                invoke(ConfluenceMcpServer.createCreatePageTool(new PageService(client)),
                        "create_page",
                        Map.of("title", "Draft", "content", "<p>Body</p>",
                                "parent_page_id", "555001", "space_key", "DEV"));

        assertTrue(withParent.isError());
        assertTrue(withSpace.isError());
    }

    // --- create_page_from_template ---

    @Test
    void createPageFromTemplateDryRunValidatesTemplateAndParent() {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("10", "{\"type\":\"page\",\"id\":\"10\",\"version\":{\"number\":3},\"ancestors\":[{\"id\":\"99\"}]}");
        client.stubPage("20", "{\"type\":\"page\",\"id\":\"20\",\"space\":{\"key\":\"DEV\"}}");
        DocumentCreationService service = new DocumentCreationService(client, "99");

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageFromTemplateTool(service), "create_page_from_template",
                        Map.of("parent_page_id", "20", "title", "New spec", "template_page_id", "10",
                                "template_page_version", 3, "content", "<p>Content</p>", "dry_run", true));

        assertFalse(result.isError());
        assertTrue(text(result).contains("\"valid\":true"), text(result));
        assertNull(client.calls.get("createPage"), "dry run must not create a page");
    }

    @Test
    void createPageFromTemplateRejectsMissingTitle() {
        TestConfluenceClient client = new TestConfluenceClient();
        DocumentCreationService service = new DocumentCreationService(client, "99");

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageFromTemplateTool(service), "create_page_from_template",
                        Map.of("parent_page_id", "20", "template_page_id", "10",
                                "template_page_version", 3, "content", "<p>Content</p>"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("title"));
    }

    @Test
    void createPageFromTemplateRejectsMissingTemplatePageId() {
        TestConfluenceClient client = new TestConfluenceClient();
        DocumentCreationService service = new DocumentCreationService(client, "99");

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageFromTemplateTool(service), "create_page_from_template",
                        Map.of("parent_page_id", "20", "title", "New spec",
                                "template_page_version", 3, "content", "<p>Content</p>"));

        assertTrue(result.isError());
        assertTrue(text(result).contains("template_page_id"));
    }

    @Test
    void createPageFromTemplateRejectsMissingContent() {
        TestConfluenceClient client = new TestConfluenceClient();
        DocumentCreationService service = new DocumentCreationService(client, "99");

        McpSchema.CallToolResult result =
                invoke(ConfluenceMcpServer.createCreatePageFromTemplateTool(service), "create_page_from_template",
                        Map.of("parent_page_id", "20", "title", "New spec",
                                "template_page_id", "10", "template_page_version", 3));

        assertTrue(result.isError());
        assertTrue(text(result).contains("content"));
    }

    @Test
    void createPageFromTemplateRejectsServerControlledArguments() {
        TestConfluenceClient client = new TestConfluenceClient();
        DocumentCreationService service = new DocumentCreationService(client, "99");

        McpSchema.CallToolResult withParent =
                invoke(ConfluenceMcpServer.createCreatePageFromTemplateTool(service), "create_page_from_template",
                        Map.of("parent_page_id", "20", "title", "New spec", "template_page_id", "10",
                                "template_page_version", 3, "content", "<p>Content</p>", "parent_id", "9"));

        McpSchema.CallToolResult withSpace =
                invoke(ConfluenceMcpServer.createCreatePageFromTemplateTool(service), "create_page_from_template",
                        Map.of("parent_page_id", "20", "title", "New spec", "template_page_id", "10",
                                "template_page_version", 3, "content", "<p>Content</p>", "space_key", "DEV"));

        assertTrue(withParent.isError());
        assertTrue(withSpace.isError());
    }
}
