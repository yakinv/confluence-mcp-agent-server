package org.example;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import org.example.service.DocumentCreationService;
import org.example.service.PageService;
import org.example.service.UpdatePageException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.example.ToolArguments.getOptionalBoolean;
import static org.example.ToolArguments.getOptionalInteger;
import static org.example.ToolArguments.getOptionalString;
import static org.example.ToolArguments.getRequiredString;
import static org.example.ToolResults.failure;
import static org.example.ToolResults.success;

/** Ordinary page creation, template-based creation and versioned updates. */
final class PageWriteTools {
    private PageWriteTools() {}

    static List<SyncToolSpecification> tools(ConfluenceClient client) {
        PageService pages = new PageService(client);
        return List.of(
                createCreatePageTool(pages),
                createCreatePageFromTemplateTool(new DocumentCreationService(client)),
                createUpdatePageTool(pages));
    }

    static SyncToolSpecification createCreatePageTool(
            PageService pageService) {
        JsonMapper mapper = JsonMapper.builder().build();
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "title", Map.of("type", "string", "description", "Заголовок новой страницы Confluence"),
                        "content", Map.of("type", "string", "description", "Содержимое в Confluence Storage Format (XHTML), не Markdown"),
                        "parent_page_id", Map.of("type", "string", "pattern", "^[0-9]+$", "description", "ID родительской страницы Confluence"),
                        "dry_run", Map.of("type", "boolean", "description", "Если true, проверяет родительскую страницу и аргументы, но не создаёт страницу")
                ),
                "required", List.of("title", "content", "parent_page_id")
        );

        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("create_page", schema)
                        .description("Создаёт обычную страницу Confluence без шаблона под указанной родительской страницей parent_page_id. Пространство определяется по родительской странице. content должен быть в Confluence Storage Format, а не Markdown. Для проверки без записи используйте dry_run=true.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Create Confluence page")
                            .readOnlyHint(false)
                            .destructiveHint(false)
                            .idempotentHint(false)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> args = request.arguments();
                        String title = getRequiredString(args, "title");
                        String content = getRequiredString(args, "content");
                        String parentPageId = getRequiredString(args, "parent_page_id");
                        if (args.containsKey("parent_id") || args.containsKey("space_key")) {
                            throw new IllegalArgumentException("Use parent_page_id; parent_id and space_key are not supported");
                        }
                        boolean dryRun = getOptionalBoolean(args, "dry_run", false);

                        var result = pageService.createPage(parentPageId, title, content, dryRun);
                        return success(mapper.writeValueAsString(result));
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    static SyncToolSpecification createCreatePageFromTemplateTool(
            DocumentCreationService documentCreationService) {
        JsonMapper mapper = JsonMapper.builder().build();
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "parent_page_id", Map.of("type", "string", "pattern", "^[0-9]+$", "description", "ID родительской страницы Confluence"),
                        "title", Map.of("type", "string", "description", "Заголовок новой страницы"),
                        "template_page_id", Map.of("type", "string", "description", "ID шаблона из list_templates"),
                        "template_page_version", Map.of("type", "integer", "minimum", 1, "description", "Версия шаблона, инструкции которой использовались при подготовке содержимого"),
                        "content", Map.of("type", "string", "description", "Подготовленное ИИ содержимое в Confluence Storage Format (XHTML), не Markdown"),
                        "dry_run", Map.of("type", "boolean", "description", "Проверяет шаблон и родительскую страницу без создания страницы")
                ),
                "required", List.of("parent_page_id", "title", "template_page_id", "template_page_version", "content")
        );
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("create_page_from_template", schema)
                        .description("Создаёт обычную страницу Confluence на основе выбранного шаблона и размещает её под parent_page_id. Сервер проверяет принадлежность шаблона к настроенной иерархии и его версию. Статусы и метаданные жизненного цикла не создаются. Для предварительной проверки используйте dry_run=true.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Create page from template")
                            .readOnlyHint(false)
                            .destructiveHint(false)
                            .idempotentHint(false)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> args = request.arguments();
                        String parentPageId = getRequiredString(args, "parent_page_id");
                        String title = getRequiredString(args, "title");
                        String templatePageId = getRequiredString(args, "template_page_id");
                        int templateVersion = getOptionalInteger(args, "template_page_version", -1);
                        String content = getRequiredString(args, "content");
                        if (args.containsKey("parent_id") || args.containsKey("space_key")
                                || args.containsKey("document_type") || args.containsKey("request_id")) {
                            throw new IllegalArgumentException(
                                    "Use parent_page_id; parent_id, space_key, document_type and request_id are not supported");
                        }
                        boolean dryRun = getOptionalBoolean(args, "dry_run", false);
                        var result = documentCreationService.createPageFromTemplate(
                                parentPageId, title, templatePageId, templateVersion, content, dryRun);
                        return success(mapper.writeValueAsString(result));
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }

    static SyncToolSpecification createUpdatePageTool(PageService pageService) {
        JsonMapper mapper = JsonMapper.builder().build();
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", Map.of(
                        "page_id", Map.of("type", "string", "description", "Числовой ID существующей страницы Confluence"),
                        "expected_version", Map.of("type", "integer", "minimum", 1, "maximum", Integer.MAX_VALUE - 1,
                                "description", "Исходная version.number страницы, по которой подготовлены изменения"),
                        "content", Map.of("type", "string", "description", "Новое содержимое в Confluence Storage Format (XHTML), не Markdown"),
                        "title", Map.of("type", "string", "description", "Необязательный новый заголовок; если не задан, текущий сохраняется"),
                        "dry_run", Map.of("type", "boolean", "description", "Если true, проверяет страницу и версию, но не сохраняет изменения")
                ),
                "required", List.of("page_id", "expected_version", "content")
        );
        return SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("update_page", schema)
                        .description("Обновляет обычную страницу при совпадении expected_version с текущей версией. Корень каталога шаблонов и его потомки запрещены. При VERSION_CONFLICT перечитайте страницу и заново согласуйте изменения. "
                                + "При UPDATE_RESPONSE_INVALID запись могла пройти. Проверьте версию и содержимое через get_page до повторной попытки. dry_run=true выполняет предварительные проверки без записи.")
                        .annotations(McpSchema.ToolAnnotations.builder()
                            .title("Update Confluence page")
                            .readOnlyHint(false)
                            .destructiveHint(true)
                            .idempotentHint(false)
                            .openWorldHint(true)
                            .build())
                        .build())
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> args = request.arguments();
                        String pageId = getRequiredString(args, "page_id");
                        String content = getRequiredString(args, "content");
                        String title = getOptionalString(args, "title");
                        boolean dryRun = getOptionalBoolean(args, "dry_run", false);
                        int expectedVersion = getOptionalInteger(args, "expected_version", -1);
                        var result = pageService.updatePage(pageId, expectedVersion, title, content, dryRun);
                        return success(mapper.writeValueAsString(result));
                    } catch (UpdatePageException e) {
                        ObjectNode diagnostic = mapper.createObjectNode();
                        diagnostic.put("error_code", e.errorCode());
                        diagnostic.put("message", e.getMessage() == null ? "" : e.getMessage());
                        if (e.pageId() != null) {
                            diagnostic.put("page_id", e.pageId());
                        }
                        diagnostic.put("retryable", false);
                        if (!e.details().isEmpty()) {
                            ObjectNode details = diagnostic.putObject("details");
                            for (Map.Entry<String, Object> entry : e.details().entrySet()) {
                                details.set(entry.getKey(), mapper.valueToTree(entry.getValue()));
                            }
                        }
                        return McpSchema.CallToolResult.builder()
                                .content(List.of(McpSchema.TextContent.builder(diagnostic.toString()).build()))
                                .isError(true)
                                .build();
                    } catch (Exception e) {
                        return failure(e);
                    }
                })
                .build();
    }
}
