package org.example;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;

import static org.example.ToolArguments.getOptionalInteger;
import static org.example.ToolArguments.getOptionalString;
import static org.example.ToolArguments.getRequiredString;
import static org.example.ToolResults.failure;
import static org.example.ToolResults.confluenceJson;

/** Page search, listing, single-page reads and version history. */
final class PageReadTools {
    private PageReadTools() {}

    static List<SyncToolSpecification> tools(ConfluenceClient client) {
        return List.of(
                createSearchPagesTool(client),
                createListPagesTool(client),
                createGetPageTool(client),
                createListPageVersionsTool(client),
                createGetPageVersionTool(client));
    }

    static SyncToolSpecification createSearchPagesTool(
            ConfluenceClient client) {

        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of(
                                "type", "string",
                                "description", "Текст для поиска страниц Confluence"
                        ),
                        "space_key", Map.of(
                                "type", "string",
                                "description", "Ключ пространства. Не указывайте для рабочего пространства документации; '*' — поиск по всем доступным пространствам"
                        )
                ),
                "required", List.of("query")
        );

        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("search_pages", schema)
                        .description("Ищет по тексту только страницы Confluence (type = page). По умолчанию использует пространство документации. Укажите space_key для другого пространства или \"*\" для всех доступных пространств.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Search Confluence pages")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        String query = getRequiredString(
                                request.arguments(), "query");

                        String spaceKey = getOptionalString(request.arguments(), "space_key");
                        String result = client.searchPages(query, spaceKey);
                        return confluenceJson(result);
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    static SyncToolSpecification createListPagesTool(ConfluenceClient client) {
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "space_key", Map.of("type", "string", "minLength", 1,
                                "description", "Ключ пространства Confluence, страницы которого нужно получить"),
                        "start", Map.of("type", "integer", "minimum", 0,
                                "description", "Смещение для постраничной выдачи; по умолчанию 0"),
                        "limit", Map.of("type", "integer", "minimum", 1, "maximum", 100,
                                "description", "Количество страниц; по умолчанию 25, максимум 100")
                ),
                "required", List.of("space_key")
        );

        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("list_pages", schema)
                        .description("Возвращает страницы указанного пространства Confluence. Передайте space_key; используйте start/limit для следующей страницы результатов.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("List Confluence pages")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> args = request.arguments();
                        String spaceKey = getRequiredString(args, "space_key");
                        int start = getOptionalInteger(args, "start", 0);
                        int limit = getOptionalInteger(args, "limit", 25);
                        return confluenceJson(client.listPages(spaceKey, start, limit));
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    static SyncToolSpecification createGetPageTool(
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

        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("get_page", schema)
                        .description("Читает страницу Confluence по ID, включая body.storage, версию и пространство.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Get Confluence page")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        String pageId = getRequiredString(
                                request.arguments(), "page_id");

                        String result = client.getPage(pageId);
                        return confluenceJson(result);
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    static SyncToolSpecification createListPageVersionsTool(ConfluenceClient client) {
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "page_id", Map.of("type", "string", "description", "Числовой ID страницы Confluence"),
                        "start", Map.of("type", "integer", "minimum", 0, "description", "Смещение; по умолчанию 0"),
                        "limit", Map.of("type", "integer", "minimum", 1, "maximum", 100, "description", "Количество версий; по умолчанию 25, максимум 100")
                ),
                "required", List.of("page_id")
        );
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("list_page_versions", schema)
                        .description("Возвращает историю версий страницы: номер, дату, автора, комментарий и признак minor edit. Используйте start/limit для постраничной выдачи.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("List page versions")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> args = request.arguments();
                        String pageId = getRequiredString(args, "page_id");
                        int start = getOptionalInteger(args, "start", 0);
                        int limit = getOptionalInteger(args, "limit", 25);
                        return confluenceJson(client.listPageVersions(pageId, start, limit));
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    static SyncToolSpecification createGetPageVersionTool(ConfluenceClient client) {
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "page_id", Map.of("type", "string", "description", "Числовой ID страницы Confluence"),
                        "version", Map.of("type", "integer", "minimum", 1, "description", "Номер исторической версии страницы")
                ),
                "required", List.of("page_id", "version")
        );
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("get_page_version", schema)
                        .description("Читает полное содержимое конкретной исторической версии страницы, включая body.storage. Ничего не изменяет.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Get page version")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> args = request.arguments();
                        String pageId = getRequiredString(args, "page_id");
                        int version = getOptionalInteger(args, "version", -1);
                        if (version < 1) throw new IllegalArgumentException("Argument 'version' must be a positive integer");
                        return confluenceJson(client.getPageVersion(pageId, version));
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }
}
