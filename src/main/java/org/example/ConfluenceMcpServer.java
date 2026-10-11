package org.example;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.List;
import java.util.Map;

public class ConfluenceMcpServer {

    private static final String DEFAULT_TEMPLATE_PAGE_ID = "917507";

    public static void main(String[] args) throws Exception {
        ConfluenceClient confluenceClient = new ConfluenceClient();

        StdioServerTransportProvider transportProvider =
                new StdioServerTransportProvider(
                        McpJsonDefaults.getMapper());

        McpSyncServer server = McpServer.sync(transportProvider)
                .serverInfo("confluence-mcp-server", "1.0.0")
                .capabilities(
                        McpSchema.ServerCapabilities.builder()
                                .tools(true)
                                .build())
                .build();

        server.addTool(createSearchPagesTool(confluenceClient));
        server.addTool(createGetPageTool(confluenceClient));
        server.addTool(createGetPageTemplateTool(confluenceClient));

        // В STDIO нельзя писать служебные сообщения в stdout:
        // stdout используется для обмена сообщениями MCP.
        System.err.println("Confluence MCP server started.");
        System.err.println("Registered tools: search_pages, get_page, get_page_template.");

        // Сервер остаётся активным, пока MCP-клиент держит STDIO открытым.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.close();
            } catch (Exception e) {
                System.err.println("Error closing MCP server: " + e.getMessage());
            }
        }));
    }

    private static McpServerFeatures.SyncToolSpecification createSearchPagesTool(
            ConfluenceClient client) {

        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of(
                                "type", "string",
                                "description", "Текст для поиска страниц Confluence"
                        )
                ),
                "required", List.of("query")
        );

        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("search_pages", schema)
                        .description("Ищет страницы Confluence по тексту. Возвращает JSON с найденными страницами.")
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        String query = getRequiredString(
                                request.arguments(), "query");

                        String result = client.searchPages(query);
                        return success(result);
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    private static McpServerFeatures.SyncToolSpecification createGetPageTool(
            ConfluenceClient client) {

        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "page_id", Map.of(
                                "type", "string",
                                "description", "Числовой ID страницы Confluence"
                        )
                ),
                "required", List.of("page_id")
        );

        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("get_page", schema)
                        .description("Читает страницу Confluence по ID, включая body.storage, версию и пространство.")
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        String pageId = getRequiredString(
                                request.arguments(), "page_id");

                        String result = client.getPage(pageId);
                        return success(result);
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    private static McpServerFeatures.SyncToolSpecification createGetPageTemplateTool(
            ConfluenceClient client) {

        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of()
        );

        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("get_page_template", schema)
                        .description("Читает шаблон для ИИ из Confluence. ID шаблона задаётся переменной CONFLUENCE_TEMPLATE_PAGE_ID; по умолчанию 917507.")
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        String templatePageId = System.getenv(
                                "CONFLUENCE_TEMPLATE_PAGE_ID");

                        if (templatePageId == null
                                || templatePageId.isBlank()) {
                            templatePageId = DEFAULT_TEMPLATE_PAGE_ID;
                        }

                        String result = client.getPage(templatePageId);
                        return success(result);
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    private static String getRequiredString(
            Map<String, Object> arguments,
            String name) {

        Object value = arguments.get(name);

        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(
                    "Argument '" + name + "' must be a non-empty string");
        }

        return text;
    }

    private static McpSchema.CallToolResult success(String text) {
        return McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent(text)))
                .isError(false)
                .build();
    }

    private static McpSchema.CallToolResult failure(Exception e) {
        String message = e.getMessage();

        if (message == null || message.isBlank()) {
            message = e.getClass().getSimpleName();
        }

        return McpSchema.CallToolResult.builder()
                .content(List.of(
                        new McpSchema.TextContent(
                                "Confluence MCP error: " + message)))
                .isError(true)
                .build();
    }
}