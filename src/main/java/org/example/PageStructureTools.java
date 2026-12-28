package org.example;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import org.example.service.OutgoingLinksService;
import org.example.service.PageTreeService;
import tools.jackson.databind.json.JsonMapper;

import static org.example.ToolArguments.getOptionalInteger;
import static org.example.ToolArguments.getRequiredString;
import static org.example.ToolResults.failure;
import static org.example.ToolResults.success;

/** Page traversal, batch reads and outgoing link discovery. */
final class PageStructureTools {
    private PageStructureTools() {}

    static List<SyncToolSpecification> tools(ConfluenceClient client, ExecutorService pageReader) {
        return List.of(
                createGetPageTreeTool(client),
                createGetPagesTool(client, pageReader),
                createGetOutgoingLinksTool(client));
    }

    static SyncToolSpecification createGetPageTreeTool(ConfluenceClient client) {
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "root_page_id", Map.of("type", "string", "description", "ID корневой страницы дерева"),
                        "max_depth", Map.of("type", "integer", "minimum", 0, "maximum", 20,
                                "description", "Максимальная глубина относительно корня; по умолчанию 5")),
                "required", List.of("root_page_id"));
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("get_page_tree", schema)
                        .description("Возвращает дерево от root_page_id без содержимого страниц. "
                                + "Для корня сервер запрашивает body.storage, для потомков читает списки дочерних страниц без запроса их содержимого. "
                                + "Узлы содержат ID, заголовок, ID родителя, глубину, дочерние узлы и при наличии версию и URL. "
                                + "max_depth от 0 до 20, по умолчанию 5. При 0 возвращается только корень. "
                                + "truncated=true означает, что обход прерван из-за лимита в 1000 узлов или 1000 REST-запросов.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Get page tree")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> args = request.arguments();
                        String rootId = getRequiredString(args, "root_page_id");
                        int maxDepth = getOptionalInteger(args, "max_depth", 5);
                        if (maxDepth < 0 || maxDepth > 20) throw new IllegalArgumentException("max_depth must be between 0 and 20");
                        return success(new PageTreeService(client).getTree(rootId, maxDepth));
                    } catch (Exception e) { return failure(e); }
                }).build();
    }

    static SyncToolSpecification createGetOutgoingLinksTool(ConfluenceClient client) {
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "page_id", Map.of("type", "string", "description", "Числовой ID страницы Confluence")),
                "required", List.of("page_id"));
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("get_outgoing_links", schema)
                        .description("Возвращает исходящие связи страницы: список ссылок на другие страницы Confluence, найденных в body.storage. "
                                + "Различает типы связей: page_link (обычная ссылка), include_page (макрос Include Page), excerpt_include (макрос Excerpt Include). "
                                + "Для HTML-ссылок проверяются схема, хост, порт и контекстный путь Confluence. Внешние ссылки, вложения и якоря не учитываются. "
                                + "Ссылки разрешаются пакетно по ID или по точным парам заголовка и пространства; "
                                + "для каждой связи возвращаются тип, число упоминаний и цель (id, заголовок, пространство, URL); неразрешённые помечаются resolved=false с пояснением. "
                                + "Порядок ссылок сохраняется; при превышении лимита возвращается truncated=true. Ничего не изменяет.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Get outgoing links")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        String pageId = getRequiredString(request.arguments(), "page_id");
                        return success(new OutgoingLinksService(client).getOutgoingLinks(pageId));
                    } catch (Exception e) { return failure(e); }
                }).build();
    }

    static SyncToolSpecification createGetPagesTool(ConfluenceClient client, ExecutorService pageReader) {
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of("page_ids", Map.of("type", "array", "minItems", 1, "maxItems", 50,
                        "items", Map.of("type", "string"), "description", "Массив ID страниц Confluence (1–50)")),
                "required", List.of("page_ids"));
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("get_pages", schema)
                        .description("Пакетно читает содержимое выбранных страниц Confluence. Возвращает массив полных ответов страниц, включая body.storage, версии и пространство. Ничего не изменяет.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Get pages")
                            .readOnlyHint(true)
                            .destructiveHint(false)
                            .idempotentHint(true)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Object raw = request.arguments().get("page_ids");
                        if (!(raw instanceof List<?> ids) || ids.isEmpty() || ids.size() > 50)
                            throw new IllegalArgumentException("page_ids must contain between 1 and 50 page IDs");
                        List<String> pageIds = ids.stream().map(value -> {
                            if (!(value instanceof String id) || !id.matches("\\d+"))
                                throw new IllegalArgumentException("Every page_ids item must be a numeric string");
                            return id;
                        }).distinct().toList();
                        List<Future<String>> futures = pageReader.invokeAll(
                                pageIds.stream().<Callable<String>>map(id -> () -> client.getPage(id)).toList());
                        JsonMapper mapper = JsonMapper.builder().build();
                        var pages = mapper.createArrayNode();
                        for (Future<String> future : futures) pages.add(ConfluenceJson.read(future.get()));
                        return success(mapper.writeValueAsString(pages));
                    } catch (Exception e) { return failure(e); }
                }).build();
    }
}
