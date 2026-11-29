package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.model.ContentPropertyRecord;
import org.example.model.CreateDocumentResult;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Creates Confluence pages that participate in the managed AI-document lifecycle. */
public final class DocumentCreationService {
    public static final String DOCUMENT_PROPERTY = "ai-document";
    public static final String HISTORY_PROPERTY = "ai-document-status-history";
    public static final String TEMPLATE_PROPERTY = "ai-document-template";
    private static final Pattern TEMPLATE_TYPE = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    // Канонический формат UUID 8-4-4-4-12: UUID.fromString() принимает и сокращённые группы (например "1-1-1-1-1")
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Set<String> KNOWN_STATUSES = Set.of("draft", "review", "approved", "published", "rejected");

    private final ConfluenceGateway client;
    private final ContentPropertyService properties;
    private final ObjectMapper mapper;
    private final String draftsParentId;

    public DocumentCreationService(ConfluenceGateway client) {
        this(client, System.getenv("CONFLUENCE_DRAFTS_PARENT_ID"), new ObjectMapper());
    }

    public DocumentCreationService(ConfluenceGateway client, String draftsParentId) {
        this(client, draftsParentId, new ObjectMapper());
    }

    DocumentCreationService(
            ConfluenceGateway client,
            String draftsParentId,
            ObjectMapper mapper) {
        this.client = client;
        this.properties = new ContentPropertyService(client);
        this.mapper = mapper;
        this.draftsParentId = draftsParentId == null || draftsParentId.isBlank()
                ? null : draftsParentId.trim();
    }

    public CreateDocumentResult createDocument(
            String title,
            String templatePageId,
            int expectedTemplatePageVersion,
            String content,
            boolean dryRun) throws IOException, InterruptedException {
        validateArguments(title, templatePageId, expectedTemplatePageVersion, content);

        TemplateLoad template = loadTemplate(title, templatePageId, expectedTemplatePageVersion);
        if (template.error() != null) {
            return template.error();
        }

        ParentLoad parent = resolveDraftsParent(title, templatePageId, template.version());
        if (parent.error() != null) {
            return parent.error();
        }

        if (dryRun) {
            return new CreateDocumentResult(false, true, null, title.trim(), parent.spaceKey(),
                    null, "draft", templatePageId, template.version(), null,
                    false, false, null,
                    "Validation successful. No page or metadata was created.", false,
                    details("drafts_parent_id", parent.parentId(), "document_type", template.documentType()));
        }

        CreateDocumentResult verification = verifyTemplateUnchanged(
                title, parent.spaceKey(), templatePageId, expectedTemplatePageVersion,
                template.version(), template.documentType());
        if (verification != null) {
            return verification;
        }

        PageCreation created = createManagedPage(title, parent.spaceKey(), parent.parentId(), content,
                templatePageId, template.version());
        if (created.error() != null) {
            return created.error();
        }

        String now = Instant.now().toString();
        String eventId = UUID.randomUUID().toString();
        ObjectNode event = buildInitialEvent(now, eventId, created.pageVersion());
        ObjectNode documentValue = buildDocumentMetadata(
                event, template.documentType(), templatePageId, template.version(), created.pageVersion(), now);

        CreateDocumentResult writeFailure = writeInitialProperties(
                created.pageId(), title, parent.spaceKey(), created.pageVersion(),
                templatePageId, template.version(), created.pageUrl(), event, documentValue, eventId);
        if (writeFailure != null) {
            return writeFailure;
        }

        return new CreateDocumentResult(true, true, created.pageId(), title.trim(), parent.spaceKey(),
                created.pageVersion(), "draft", templatePageId, template.version(), created.pageUrl(),
                true, true, null, "Managed AI document created successfully.", false,
                details("document_type", template.documentType(), "initial_event_id", eventId));
    }

    /** Результат фазы: либо готовый ответ-ошибка, либо версия шаблона и тип документа. */
    private record TemplateLoad(CreateDocumentResult error, int version, String documentType) {
        static TemplateLoad ok(int version, String documentType) {
            return new TemplateLoad(null, version, documentType);
        }

        static TemplateLoad fail(CreateDocumentResult error) {
            return new TemplateLoad(error, 0, null);
        }
    }

    /** Результат фазы: либо готовый ответ-ошибка, либо родительская страница черновиков и пространство. */
    private record ParentLoad(CreateDocumentResult error, String parentId, String spaceKey) {
        static ParentLoad ok(String parentId, String spaceKey) {
            return new ParentLoad(null, parentId, spaceKey);
        }

        static ParentLoad fail(CreateDocumentResult error) {
            return new ParentLoad(error, null, null);
        }
    }

    /** Результат фазы: либо готовый ответ (partial/error), либо идентификатор и версия созданной страницы. */
    private record PageCreation(CreateDocumentResult error, String pageId, Integer pageVersion, String pageUrl) {
        static PageCreation ok(String pageId, Integer pageVersion, String pageUrl) {
            return new PageCreation(null, pageId, pageVersion, pageUrl);
        }

        static PageCreation fail(CreateDocumentResult error) {
            return new PageCreation(error, null, null, null);
        }
    }

    private TemplateLoad loadTemplate(String title, String templatePageId, int expectedTemplatePageVersion)
            throws IOException, InterruptedException {
        final JsonNode templatePage;
        try {
            templatePage = readPage(templatePageId, "template");
        } catch (IOException e) {
            return TemplateLoad.fail(error("TEMPLATE_UNAVAILABLE", "The selected template page is unavailable or could not be read.",
                    isRetryable(e), title, null, templatePageId, null, null));
        }
        if (!"page".equals(templatePage.path("type").asText())) {
            return TemplateLoad.fail(error("TEMPLATE_UNAVAILABLE", "The selected template is not a Confluence page.",
                    false, title, null, templatePageId, null, null));
        }
        int actualTemplateVersion = requiredPageVersion(templatePage, "template");
        if (actualTemplateVersion != expectedTemplatePageVersion) {
            return TemplateLoad.fail(error("TEMPLATE_VERSION_CHANGED",
                    "The template changed after its instructions were read. Read it again and prepare the document again.",
                    false, title, null, templatePageId, actualTemplateVersion,
                    details("expected_version", expectedTemplatePageVersion,
                            "actual_version", actualTemplateVersion)));
        }

        ContentPropertyRecord templateMetadata;
        try {
            templateMetadata = properties.get(templatePageId, TEMPLATE_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                return TemplateLoad.fail(error("INVALID_TEMPLATE_METADATA", "The selected page has no ai-document-template metadata.",
                        false, title, null, templatePageId, actualTemplateVersion, null));
            }
            if (e.statusCode() == 403) {
                return TemplateLoad.fail(error("TEMPLATE_UNAVAILABLE", "The selected template is unavailable.",
                        false, title, null, templatePageId, actualTemplateVersion, null));
            }
            throw e;
        }
        JsonNode templateValue = templateMetadata.value();
        if (!isValidTemplateMetadata(templateValue)) {
            return TemplateLoad.fail(error("INVALID_TEMPLATE_METADATA", "Template metadata is invalid or uses an unsupported schema version.",
                    false, title, null, templatePageId, actualTemplateVersion, null));
        }
        if (!templateValue.path("active").asBoolean()) {
            return TemplateLoad.fail(error("TEMPLATE_INACTIVE", "The selected template is inactive.",
                    false, title, null, templatePageId, actualTemplateVersion, null));
        }
        String documentType = templateValue.path("templateType").asText();
        return TemplateLoad.ok(actualTemplateVersion, documentType);
    }

    private ParentLoad resolveDraftsParent(String title, String templatePageId, int actualTemplateVersion)
            throws InterruptedException {
        final String parentId;
        final JsonNode parent;
        try {
            parentId = requireDraftsParentId();
            parent = readPage(parentId, "configured drafts parent");
        } catch (RuntimeException | IOException e) {
            return ParentLoad.fail(error("DRAFTS_PARENT_UNAVAILABLE", safeMessage(e), isRetryable(e),
                    title, null, templatePageId, actualTemplateVersion, null));
        }
        String actualParentId = parent.path("id").asText("");
        String spaceKey = parent.path("space").path("key").asText("");
        if (!"page".equals(parent.path("type").asText())
                || !parentId.equals(actualParentId) || spaceKey.isBlank()) {
            return ParentLoad.fail(error("DRAFTS_PARENT_UNAVAILABLE", "Could not verify the configured drafts parent page and its space.",
                    false, title, null, templatePageId, actualTemplateVersion, null));
        }
        return ParentLoad.ok(parentId, spaceKey);
    }

    // Re-read both the page version and metadata immediately before creation. Content
    // Properties can change independently of the Confluence page version.
    private CreateDocumentResult verifyTemplateUnchanged(
            String title, String spaceKey, String templatePageId, int expectedTemplatePageVersion,
            int actualTemplateVersion, String documentType) throws IOException, InterruptedException {
        final JsonNode latestTemplatePage;
        try {
            latestTemplatePage = readPage(templatePageId, "template");
        } catch (IOException e) {
            return error("TEMPLATE_UNAVAILABLE", "The selected template became unavailable immediately before creation.",
                    isRetryable(e), title, spaceKey, templatePageId, actualTemplateVersion, null);
        }
        int latestTemplateVersion = requiredPageVersion(latestTemplatePage, "template");
        if (latestTemplateVersion != expectedTemplatePageVersion) {
            return error("TEMPLATE_VERSION_CHANGED",
                    "The template changed immediately before creation. Read it again and prepare the document again.",
                    false, title, spaceKey, templatePageId, latestTemplateVersion,
                    details("expected_version", expectedTemplatePageVersion,
                            "actual_version", latestTemplateVersion));
        }
        ContentPropertyRecord latestMetadata;
        try {
            latestMetadata = properties.get(templatePageId, TEMPLATE_PROPERTY);
        } catch (ConfluenceApiException e) {
            return error("TEMPLATE_UNAVAILABLE", "The selected template metadata became unavailable.",
                    false, title, spaceKey, templatePageId, latestTemplateVersion, null);
        }
        JsonNode latestValue = latestMetadata.value();
        if (!isValidTemplateMetadata(latestValue)) {
            return error("INVALID_TEMPLATE_METADATA", "Template metadata is invalid or uses an unsupported schema version.",
                    false, title, spaceKey, templatePageId, latestTemplateVersion, null);
        }
        if (!latestValue.path("active").asBoolean()) {
            return error("TEMPLATE_INACTIVE", "The selected template was deactivated before creation.",
                    false, title, spaceKey, templatePageId, latestTemplateVersion, null);
        }
        if (!documentType.equals(latestValue.path("templateType").asText())) {
            return error("TEMPLATE_VERSION_CHANGED", "The template metadata changed after preparation. Read the template again and prepare the document again.",
                    false, title, spaceKey, templatePageId, latestTemplateVersion,
                    details("expected_template_type", documentType,
                            "actual_template_type", latestValue.path("templateType").asText()));
        }
        return null;
    }

    private PageCreation createManagedPage(
            String title, String spaceKey, String parentId, String content,
            String templatePageId, int actualTemplateVersion) {
        String pageId = null;
        String pageUrl = null;
        Integer pageVersion = null;
        try {
            ObjectNode pagePayload = mapper.createObjectNode();
            pagePayload.put("type", "page");
            pagePayload.put("title", title.trim());
            pagePayload.putObject("space").put("key", spaceKey);
            ObjectNode storage = pagePayload.putObject("body").putObject("storage");
            storage.put("value", content);
            storage.put("representation", "storage");
            pagePayload.putArray("ancestors").addObject().put("id", parentId);

            JsonNode created = mapper.readTree(client.createPage(mapper.writeValueAsString(pagePayload)));
            pageId = created.path("id").asText("");
            if (!pageId.matches("\\d+")) {
                throw new IOException("Confluence created a page but returned no valid page ID");
            }
            pageVersion = created.path("version").path("number").isInt()
                    ? created.path("version").path("number").intValue() : null;
            if (pageVersion == null || pageVersion < 1) {
                return PageCreation.fail(partial(pageId, title, spaceKey, null, templatePageId,
                        actualTemplateVersion, null, false, false,
                        "PAGE_VERSION_UNAVAILABLE", new IOException(
                                "The page was created, but Confluence did not return its version"),
                        "extract_page_version", null));
            }
            String webui = created.path("_links").path("webui").asText("");
            pageUrl = webui.isBlank() ? null : client.absoluteConfluenceUrl(webui);
        } catch (Exception e) {
            if (pageId != null && pageId.matches("\\d+")) {
                return PageCreation.fail(partial(pageId, title, spaceKey, pageVersion, templatePageId,
                        actualTemplateVersion, pageUrl, false, false,
                        "PAGE_RESPONSE_PROCESSING_FAILED", e,
                        "process_creation_response", null));
            }
            if (e instanceof ConfluenceApiException api && api.statusCode() < 500) {
                // Детерминированный HTTP-отказ: страница не была создана.
                return PageCreation.fail(error("PAGE_CREATION_FAILED", safeMessage(e), false,
                        title, spaceKey, templatePageId, actualTemplateVersion,
                        details("creation_outcome_may_be_uncertain", false)));
            }
            // Таймаут или сетевая ошибка: страница могла быть создана.
            return PageCreation.fail(error("PAGE_CREATION_OUTCOME_UNKNOWN",
                    safeMessage(e) + " The page may or may not exist; absence from Confluence search is not proof it was not created (search indexing is asynchronous).",
                    false,
                    title, spaceKey, templatePageId, actualTemplateVersion,
                    details("creation_outcome_may_be_uncertain", true,
                            "failed_step", "create_page",
                            "drafts_parent_page_id", parentId,
                            "manual_check", "Wait at least the configured CONFLUENCE_REQUEST_TIMEOUT_SECONDS plus a margin, then list the child pages of drafts parent '"
                                    + parentId + "' with get_page and check candidates with get_document_metadata for an exact title match '" + title.trim()
                                    + "'. A retry is allowed only if no candidate exists; never retry when a candidate or ambiguity remains.")));
        }
        return PageCreation.ok(pageId, pageVersion, pageUrl);
    }

    private ObjectNode buildInitialEvent(String now, String eventId, int pageVersion) {
        ObjectNode event = mapper.createObjectNode();
        event.put("eventId", eventId);
        event.put("timestamp", now);
        event.putNull("fromStatus");
        event.put("toStatus", "draft");
        event.put("actorType", "ai");
        event.put("pageVersion", pageVersion);
        return event;
    }

    private ObjectNode buildDocumentMetadata(
            ObjectNode event, String documentType, String templatePageId, int actualTemplateVersion,
            Integer pageVersion, String now) {
        ObjectNode documentValue = mapper.createObjectNode();
        documentValue.put("schemaVersion", 1);
        documentValue.put("documentType", documentType);
        documentValue.put("status", "draft");
        documentValue.put("templatePageId", templatePageId);
        documentValue.put("templatePageVersion", actualTemplateVersion);
        documentValue.put("currentPageVersion", pageVersion);
        documentValue.put("createdAt", now);
        documentValue.put("updatedAt", now);
        documentValue.set("pendingStatusEvent", event.deepCopy());
        return documentValue;
    }

    private CreateDocumentResult writeInitialProperties(
            String pageId, String title, String spaceKey, Integer pageVersion,
            String templatePageId, int actualTemplateVersion, String pageUrl,
            ObjectNode event, ObjectNode documentValue, String eventId) {
        boolean metadataCreated = false;
        boolean historyCreated = false;
        try {
            properties.create(pageId, DOCUMENT_PROPERTY, documentValue);
            metadataCreated = true;
        } catch (Exception e) {
            return partial(pageId, title, spaceKey, pageVersion, templatePageId,
                    actualTemplateVersion, pageUrl, false, false,
                    "DOCUMENT_METADATA_CREATION_FAILED", e,
                    "create_ai_document_property", null);
        }

        try {
            ObjectNode historyValue = mapper.createObjectNode();
            historyValue.put("schemaVersion", 1);
            ArrayNode events = historyValue.putArray("events");
            events.add(event.deepCopy());
            properties.create(pageId, HISTORY_PROPERTY, historyValue);
            historyCreated = true;
        } catch (Exception e) {
            return partial(pageId, title, spaceKey, pageVersion, templatePageId,
                    actualTemplateVersion, pageUrl, metadataCreated, false,
                    "DOCUMENT_HISTORY_CREATION_FAILED", e,
                    "create_history_property", eventId);
        }

        try {
            ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
            ObjectNode completed = (ObjectNode) current.value();
            completed.remove("pendingStatusEvent");
            properties.update(pageId, current, completed);
        } catch (Exception e) {
            return partial(pageId, title, spaceKey, pageVersion, templatePageId,
                    actualTemplateVersion, pageUrl, metadataCreated, historyCreated,
                    "DOCUMENT_PENDING_EVENT_CLEANUP_FAILED", e,
                    "clear_pending_status_event", eventId);
        }
        return null;
    }

    private CreateDocumentResult partial(String pageId, String title, String spaceKey,
                                         Integer pageVersion, String templateId, Integer templateVersion,
                                         String url, boolean metadataCreated, boolean historyCreated,
                                         String code, Exception cause, String failedStep, String eventId) {
        ObjectNode details = this.details("recovery_required", true, "failed_step", failedStep);
        if (eventId != null && !eventId.isBlank()) {
            details.put("event_id", eventId);
        }
        return new CreateDocumentResult(false, true, pageId, title.trim(), spaceKey,
                pageVersion, "draft", templateId, templateVersion, url,
                metadataCreated, historyCreated, code, safeMessage(cause), false,
                details);
    }

    private JsonNode readPage(String pageId, String description) throws IOException, InterruptedException {
        try {
            JsonNode page = mapper.readTree(client.getPage(pageId));
            if (page == null || !page.isObject() || !page.path("id").asText("").equals(pageId)) {
                throw new IOException("Confluence returned an invalid " + description + " page response");
            }
            return page;
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) {
                throw new IOException("The " + description + " page is unavailable", e);
            }
            throw e;
        }
    }

    private boolean isValidTemplateMetadata(JsonNode value) {
        if (value == null || !value.isObject()) return false;
        JsonNode schema = value.get("schemaVersion");
        JsonNode type = value.get("templateType");
        JsonNode description = value.get("description");
        JsonNode active = value.get("active");
        // Только JSON-целое (не строка и не дробное, включая 1.0), помещающееся в 32-битный int:
        // без canConvertToInt() переполненное значение могло усекаться intValue() до 1
        boolean validSchema = schema != null
                && schema.isIntegralNumber()
                && !schema.isFloatingPointNumber()
                && schema.canConvertToInt()
                && schema.intValue() == 1;
        return validSchema
                && type != null && type.isTextual() && TEMPLATE_TYPE.matcher(type.textValue()).matches()
                && description != null && description.isTextual() && !description.textValue().isBlank()
                && active != null && active.isBoolean();
    }

    private static int requiredPageVersion(JsonNode page, String description) throws IOException {
        JsonNode version = page.path("version").path("number");
        if (version == null || version.isMissingNode() || version.isNull()) {
            throw new IOException("Confluence response is missing the " + description + " page version");
        }
        // Только JSON-целое: строки, дробные и плавающие числа (включая 1.0) отклоняются,
        // иначе asInt() усек бы их до целого и пропустил некорректную версию
        if (!version.isIntegralNumber() || version.isFloatingPointNumber()) {
            throw new IOException("Confluence response contains an invalid " + description
                    + " page version: expected a JSON integer, got " + version.asText());
        }
        // Защита от переполнения: значение вне диапазона int не должно усекаться intValue()/asInt()
        if (!version.canConvertToInt()) {
            throw new IOException("Confluence response contains an out-of-range " + description
                    + " page version: " + version.asText());
        }
        int number = version.intValue();
        if (number < 1) {
            throw new IOException("The " + description + " page version must be positive, got " + number);
        }
        return number;
    }

    private String requireDraftsParentId() {
        if (draftsParentId == null) {
            throw new IllegalStateException("Environment variable CONFLUENCE_DRAFTS_PARENT_ID must be set");
        }
        if (!draftsParentId.matches("\\d+")) {
            throw new IllegalStateException("CONFLUENCE_DRAFTS_PARENT_ID must contain digits only");
        }
        return draftsParentId;
    }

    private static void validateArguments(String title, String templatePageId, int templateVersion, String content) {
        if (title == null || title.isBlank() || title.length() > 255) {
            throw new IllegalArgumentException("title must be non-empty and not exceed 255 characters");
        }
        if (templatePageId == null || !templatePageId.matches("\\d+")) {
            throw new IllegalArgumentException("template_page_id must contain digits only");
        }
        if (templateVersion < 1) throw new IllegalArgumentException("template_page_version must be positive");
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must be a non-empty string in Confluence Storage Format");
        }
    }

    private static boolean isRetryable(Exception e) {
        Throwable current = e;
        while (current != null) {
            if (current instanceof ConfluenceApiException api) {
                return api.statusCode() == 429 || api.statusCode() >= 500;
            }
            current = current.getCause();
        }
        return e instanceof IOException;
    }

    private static String safeMessage(Exception e) {
        return e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static ObjectNode details(Object... pairs) {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode node = mapper.createObjectNode();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            String key = (String) pairs[i];
            Object value = pairs[i + 1];
            if (value == null) node.putNull(key);
            else if (value instanceof Integer number) node.put(key, number);
            else if (value instanceof Boolean flag) node.put(key, flag);
            else node.put(key, value.toString());
        }
        return node;
    }

    private static CreateDocumentResult error(String code, String message, boolean retryable,
                                              String title, String spaceKey,
                                              String templateId, Integer templateVersion, Object details) {
        return new CreateDocumentResult(false, false, null, title == null ? null : title.trim(),
                spaceKey, null, null, templateId, templateVersion, null,
                false, false, code, message, retryable, details);
    }
    
    /**
     * Получает метаданные документа по ID страницы
     */
    public JsonNode getDocumentMetadata(String pageId) throws IOException, InterruptedException {
        try {
            // Сначала читаем саму страницу для проверки доступности (для HTTP 404 на странице)
            String pageJson;
            try {
                pageJson = client.getPage(pageId);
            } catch (ConfluenceApiException e) {
                if (e.statusCode() == 404) {
                    // HTTP 404 при чтении страницы означает, что страница не существует
                    // Это должна быть ошибка, а не результат is_managed_document: false
                    throw e;
                }
                // Для других HTTP ошибок (включая 401, 403, 429, 500 и т.д.) пробрасываем дальше
                throw e;
            }
            
            JsonNode page = mapper.readTree(pageJson);
            int actualPageVersion = requiredPageVersion(page, "page");
            
            // Затем читаем свойство ai-document
            ContentPropertyRecord documentProperty;
            try {
                documentProperty = properties.get(pageId, DOCUMENT_PROPERTY);
            } catch (ConfluenceApiException e) {
                if (e.statusCode() == 404) {
                    // HTTP 404 при чтении свойства ai-document означает отсутствие метаданных
                    // Это значит страница существует, но не является управляемым документом
                    ObjectNode result = mapper.createObjectNode();
                    result.put("page_id", pageId);
                    result.put("is_managed_document", false);
                    return result;
                }
                // Для других HTTP ошибок (включая 401, 403, 429, 500 и т.д.) пробрасываем дальше
                throw e;
            } catch (IOException e) {
                // Если возникла ошибка при чтении свойства (например, некорректный JSON), 
                // это должна быть ошибка, а не результат is_managed_document: false
                throw e;
            }
            
            // Валидация метаданных документа - если валидация проваливается, должно бросаться IOException
            validateDocumentMetadata(documentProperty.value());

            // Проверка согласованности ai-document и ai-document-status-history (§6/§7):
            // незавершённый переход (pending-событие вне истории) — структурированная
            // диагностика в ответе, а не исключение; остальные несогласованности — IOException.
            HistoryConsistencyCheck history = checkHistoryConsistency(pageId, documentProperty.value());
            
            // Создаем объект с информацией о состоянии документа согласно контракту v1
            ObjectNode result = mapper.createObjectNode();
            result.put("page_id", pageId);
            result.set("document_metadata", documentProperty.value());
            
            // Незавершённые операции уже валидированы в validateDocumentMetadata; при наличии возвращаем их в ответе
            JsonNode pendingStatusEvent = documentProperty.value().get("pendingStatusEvent");
            JsonNode pendingPublication = documentProperty.value().get("pendingPublication");
            
            if (pendingStatusEvent != null) {
                result.set("pending_status_event", pendingStatusEvent);
            }
            
            if (pendingPublication != null) {
                result.set("pending_publication", pendingPublication);
            }
            
            // Проверяем согласованность версий
            JsonNode currentPageVersion = documentProperty.value().get("currentPageVersion");
            boolean versionConsistent = false;
            if (currentPageVersion != null && currentPageVersion.isInt()) {
                int metadataPageVersion = currentPageVersion.intValue();
                versionConsistent = metadataPageVersion == actualPageVersion;
            }
            
            result.put("version_consistent", versionConsistent);
            
            // Проверяем статус документа
            JsonNode status = documentProperty.value().get("status");
            if (status != null && !status.isNull()) {
                result.put("status", status.asText());
            } else {
                result.putNull("status");
            }
            
            // Обязательно возвращаем is_managed_document=true для управляемых документов
            result.put("is_managed_document", true);

            // §7: согласованность истории — только при наличии оснований (история существует,
            // непуста и все проверки пройдены); незавершённый переход — диагностика, а не исключение.
            if (history.consistent() != null) {
                result.put("history_consistent", history.consistent());
            }
            if (history.diagnostic() != null) {
                ArrayNode diagnostics = result.putArray("diagnostics");
                diagnostics.add(history.diagnostic());
            }

            return result;
        } catch (ConfluenceApiException e) {
            // Все ConfluenceApiException пробрасываются без преобразования, независимо от HTTP-кода
            throw e;
        } catch (IOException e) {
            // Для других IOException пробрасываем дальше
            throw e;
        }
    }

    /**
     * Вспомогательный метод для тестирования - возвращает клиент для доступа к createdProperties
     */
    public ConfluenceGateway getClient() {
        return client;
    }

    /**
     * Требует, чтобы узел был целым JSON-числом (не строкой и не дробным),
     * помещающимся в диапазон int; возвращает его значение.
     */
    private static int requireIntInRange(JsonNode node, String field) throws IOException {
        // Дробные типы (double/float/decimal) отклоняются даже при целом значении, например 1.0
        if (!node.isIntegralNumber() || node.isFloatingPointNumber()) {
            throw new IOException("Invalid document metadata: " + field + " must be an integer");
        }
        if (!node.canConvertToInt()) {
            throw new IOException("Invalid document metadata: " + field
                    + " does not fit in a 32-bit signed integer");
        }
        return node.intValue();
    }

    /**
     * Валидирует метаданные документа согласно контракту v1
     */
    private void validateDocumentMetadata(JsonNode metadata) throws IOException {
        if (metadata == null || !metadata.isObject()) {
            throw new IOException("Invalid document metadata: must be a JSON object");
        }
        
        // Проверка schemaVersion - должно быть JSON-целым числом, значение строго равно 1
        JsonNode schemaVersion = metadata.get("schemaVersion");
        if (schemaVersion == null) {
            throw new IOException("Invalid document metadata: schemaVersion is missing");
        }
        
        // Строгая проверка типа - schemaVersion должен быть целочисленным значением, а не строкой
        // Проверяем, что значение является числом без строки и помещается в int (защита от переполнения)
        int schemaVersionValue = requireIntInRange(schemaVersion, "schemaVersion");
        if (schemaVersionValue != 1) {
            throw new IOException("Invalid document metadata: unsupported schemaVersion value: " + schemaVersion.asText());
        }
        
        // Проверка обязательных полей
        JsonNode documentType = metadata.get("documentType");
        if (documentType == null || !documentType.isTextual() || documentType.asText().isEmpty()) {
            throw new IOException("Invalid document metadata: documentType is missing, not a string or empty");
        }
        
        // Проверка формата documentType по шаблону [a-z0-9]+(?:-[a-z0-9]+)*
        if (!TEMPLATE_TYPE.matcher(documentType.asText()).matches()) {
            throw new IOException("Invalid document metadata: documentType must match pattern [a-z0-9]+(?:-[a-z0-9]+)*");
        }
        
        JsonNode status = metadata.get("status");
        if (status == null) {
            throw new IOException("Invalid document metadata: status is missing");
        }
        
        // Проверка типа поля status
        if (!status.isTextual()) {
            throw new IOException("Invalid document metadata: status must be a string");
        }
        
        // Спецификация требует, чтобы archived был запрещён
        if ("archived".equals(status.asText())) {
            throw new IOException("Invalid document metadata: status 'archived' is not supported");
        }
        
        // Проверка допустимых значений статуса (по спецификации) - исключаем archived
        if (!KNOWN_STATUSES.contains(status.asText())) {
            throw new IOException("Invalid document metadata: status '" + status.asText() + "' is not supported");
        }

        // Условная валидация полей одобрения/публикации (§2.1): обязательны при status=approved/published,
        // для остальных статусов необязательны. Явный JSON null — некорректное значение (как у других
        // обязательных полей), а не отсутствие поля.
        if ("approved".equals(status.asText()) || "published".equals(status.asText())) {
            JsonNode approvedPageVersion = metadata.get("approvedPageVersion");
            if (approvedPageVersion == null) {
                throw new IOException("Invalid document metadata: approvedPageVersion is missing");
            }

            // Строгая проверка типа - только JSON-целое, помещающееся в диапазон int
            int approvedPageVersionValue = requireIntInRange(approvedPageVersion, "approvedPageVersion");
            if (approvedPageVersionValue < 1) {
                throw new IOException("Invalid document metadata: approvedPageVersion must be positive");
            }

            JsonNode approvedAt = metadata.get("approvedAt");
            if (approvedAt == null || !approvedAt.isTextual()) {
                throw new IOException("Invalid document metadata: approvedAt is missing or not a string");
            }

            try {
                Instant.parse(approvedAt.asText());
            } catch (Exception e) {
                throw new IOException("Invalid document metadata: approvedAt is not a valid ISO-8601 date", e);
            }

            if ("published".equals(status.asText())) {
                JsonNode publishedAt = metadata.get("publishedAt");
                if (publishedAt == null || !publishedAt.isTextual()) {
                    throw new IOException("Invalid document metadata: publishedAt is missing or not a string");
                }

                try {
                    Instant.parse(publishedAt.asText());
                } catch (Exception e) {
                    throw new IOException("Invalid document metadata: publishedAt is not a valid ISO-8601 date", e);
                }
            }
        }

        JsonNode templatePageId = metadata.get("templatePageId");
        if (templatePageId == null || !templatePageId.isTextual() || templatePageId.asText().isEmpty()) {
            throw new IOException("Invalid document metadata: templatePageId is missing, not a string or empty");
        }
        
        // Проверка что templatePageId содержит только цифры
        if (!templatePageId.asText().matches("\\d+")) {
            throw new IOException("Invalid document metadata: templatePageId must contain only digits");
        }
        
        // Проверка templatePageVersion - должно быть JSON-целым числом, значение больше нуля
        JsonNode templatePageVersion = metadata.get("templatePageVersion");
        if (templatePageVersion == null) {
            throw new IOException("Invalid document metadata: templatePageVersion is missing");
        }
        
        // Строгая проверка типа - templatePageVersion должен быть целочисленным значением, а не строкой
        // и помещаться в диапазон int (защита от переполнения)
        int templatePageVersionValue = requireIntInRange(templatePageVersion, "templatePageVersion");
        if (templatePageVersionValue < 1) {
            throw new IOException("Invalid document metadata: templatePageVersion must be positive");
        }
        
        // Проверка currentPageVersion - должно быть JSON-целым числом, значение больше нуля
        JsonNode currentPageVersion = metadata.get("currentPageVersion");
        if (currentPageVersion == null) {
            throw new IOException("Invalid document metadata: currentPageVersion is missing");
        }
        
        // Строгая проверка типа - currentPageVersion должен быть целочисленным значением, а не строкой
        // и помещаться в диапазон int (защита от переполнения)
        int currentPageVersionValue = requireIntInRange(currentPageVersion, "currentPageVersion");
        if (currentPageVersionValue < 1) {
            throw new IOException("Invalid document metadata: currentPageVersion must be positive");
        }
        
        // Проверка дат
        JsonNode createdAt = metadata.get("createdAt");
        if (createdAt == null || !createdAt.isTextual()) {
            throw new IOException("Invalid document metadata: createdAt is missing or not a string");
        }
        
        JsonNode updatedAt = metadata.get("updatedAt");
        if (updatedAt == null || !updatedAt.isTextual()) {
            throw new IOException("Invalid document metadata: updatedAt is missing or not a string");
        }
        
        // Проверка корректности дат через Instant.parse
        try {
            Instant.parse(createdAt.asText());
        } catch (Exception e) {
            throw new IOException("Invalid document metadata: createdAt is not a valid ISO-8601 date", e);
        }
        
        try {
            Instant.parse(updatedAt.asText());
        } catch (Exception e) {
            throw new IOException("Invalid document metadata: updatedAt is not a valid ISO-8601 date", e);
        }

        // Временные поля незавершённых операций (§2.1): валидируются только при наличии.
        // Явный JSON null не является допустимым значением — после завершения операции поле должно быть удалено
        JsonNode pendingStatusEvent = metadata.get("pendingStatusEvent");
        if (pendingStatusEvent != null) {
            validatePendingStatusEvent(pendingStatusEvent);
        }

        JsonNode pendingPublication = metadata.get("pendingPublication");
        if (pendingPublication != null) {
            validatePendingPublication(pendingPublication);
        }
    }

    /**
     * Результат проверки согласованности истории (§6/§7):
     * consistent=true — история существует, непуста и все проверки пройдены;
     * consistent=false + diagnostic — незавершённый переход: pendingStatusEvent есть,
     * но его eventId отсутствует в истории (отчитывается диагностикой, а не исключением);
     * consistent=null — история отсутствует или пуста при отсутствии pending-события:
     * оснований для вывода о согласованности нет, поле history_consistent опускается.
     */
    private record HistoryConsistencyCheck(Boolean consistent, JsonNode diagnostic) {
        static final HistoryConsistencyCheck CONSISTENT = new HistoryConsistencyCheck(Boolean.TRUE, null);
        static final HistoryConsistencyCheck UNVERIFIED = new HistoryConsistencyCheck(null, null);

        static HistoryConsistencyCheck incomplete(JsonNode diagnostic) {
            return new HistoryConsistencyCheck(Boolean.FALSE, diagnostic);
        }
    }

    private HistoryConsistencyCheck checkHistoryConsistency(String pageId, JsonNode metadata)
            throws IOException, InterruptedException {
        JsonNode events = readHistoryEvents(pageId);

        if (events != null && !events.isEmpty()) {
            // §6.1/§7: запись события «без дубликата» — повторный eventId в истории
            // является диагностической ошибкой согласованности.
            Set<String> seenEventIds = new HashSet<>();
            for (JsonNode event : events) {
                JsonNode eventId = event.path("eventId");
                if (!eventId.isTextual()) {
                    continue; // записи без корректного eventId проверяются другими правилами
                }
                if (!seenEventIds.add(eventId.textValue())) {
                    throw new IOException("Invalid document metadata: status history contains duplicate eventId '"
                            + eventId.textValue() + "'");
                }
            }

            JsonNode lastEvent = events.get(events.size() - 1);
            if (!lastEvent.isObject()) {
                throw new IOException("Invalid document metadata: last status history event must be a JSON object");
            }
            JsonNode toStatus = lastEvent.get("toStatus");
            if (toStatus == null || !toStatus.isTextual()) {
                throw new IOException(
                        "Invalid document metadata: last status history event is missing a valid 'toStatus' string");
            }
            String currentStatus = metadata.path("status").asText();
            if (!currentStatus.equals(toStatus.textValue())) {
                throw new IOException("Invalid document metadata: last status history event toStatus '"
                        + toStatus.textValue() + "' does not match current status '" + currentStatus + "'");
            }

            JsonNode pending = metadata.get("pendingStatusEvent");
            if (pending == null) {
                return HistoryConsistencyCheck.CONSISTENT;
            }
            String eventId = pending.path("eventId").textValue();
            for (JsonNode event : events) {
                if (event.isObject() && eventId.equals(event.path("eventId").asText())) {
                    // Событие записано в историю — согласованность подтверждена; само наличие
                    // pending-поля описывается полем pending_status_event ответа (§7).
                    return HistoryConsistencyCheck.CONSISTENT;
                }
            }
            // §6.1/§7: переход не завершён на этапе записи события в историю —
            // структурированная диагностика вместо исключения, восстановление только вручную.
            return HistoryConsistencyCheck.incomplete(pendingEventDiagnostic(eventId));
        }

        JsonNode pending = metadata.get("pendingStatusEvent");
        if (pending == null) {
            // История отсутствует или пуста и незавершённого перехода нет:
            // оснований для history_consistent=true нет — поле опускается.
            return HistoryConsistencyCheck.UNVERIFIED;
        }
        return HistoryConsistencyCheck.incomplete(pendingEventDiagnostic(pending.path("eventId").textValue()));
    }

    /**
     * Диагностика незавершённого перехода статуса (§6.1/§7): eventId из pendingStatusEvent
     * отсутствует в ai-document-status-history — восстановление выполняется вручную,
     * повторная запись события возможна только после проверки наличия eventId, без дубликата.
     */
    private ObjectNode pendingEventDiagnostic(String eventId) {
        ObjectNode diagnostic = mapper.createObjectNode();
        diagnostic.put("code", "PENDING_EVENT_NOT_IN_HISTORY");
        diagnostic.put("event_id", eventId);
        diagnostic.put("recovery_required", true);
        diagnostic.put("message", "pendingStatusEvent.eventId '" + eventId
                + "' is not present in ai-document-status-history: the status transition was left incomplete. "
                + "No automatic recovery is performed; resolution must be done manually.");
        diagnostic.put("manual_check", "Inspect the actual page state and both content properties (ai-document, "
                + "ai-document-status-history). Re-writing the history event with this eventId is allowed only after "
                + "confirming it is absent - never create a duplicate or blindly repeat the transition.");
        return diagnostic;
    }

    /**
     * Читает ai-document-status-history и возвращает массив 'events'; null, если
     * свойства нет (HTTP 404). Сломанная структура контейнера (§6) — IOException.
     */
    private JsonNode readHistoryEvents(String pageId) throws IOException, InterruptedException {
        ContentPropertyRecord record;
        try {
            record = properties.get(pageId, HISTORY_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                return null; // свойства истории нет — история отсутствует
            }
            throw e;
        }

        JsonNode events = record.value().get("events");
        if (events == null || !events.isArray()) {
            throw new IOException("Invalid document metadata: status history is missing the 'events' array");
        }
        return events;
    }

    /**
     * Валидирует незавершённое событие статуса по схеме события из §6 спецификации:
     * eventId (UUID), timestamp (ISO 8601 UTC), fromStatus (строка или null), toStatus,
     * actorType ("ai" | "user-confirmed"), pageVersion (целое); actorId и reason — необязательные строки.
     */
    private void validatePendingStatusEvent(JsonNode event) throws IOException {
        if (!event.isObject()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent must be a JSON object");
        }

        JsonNode eventId = event.get("eventId");
        if (eventId == null || !eventId.isTextual() || !isUuid(eventId.textValue())) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.eventId must be a UUID string");
        }

        JsonNode timestamp = event.get("timestamp");
        if (timestamp == null || !timestamp.isTextual()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.timestamp must be an ISO-8601 date string");
        }
        try {
            Instant.parse(timestamp.textValue());
        } catch (Exception e) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.timestamp is not a valid ISO-8601 date", e);
        }

        JsonNode fromStatus = event.get("fromStatus");
        if (fromStatus != null && !fromStatus.isNull()
                && (!fromStatus.isTextual() || !KNOWN_STATUSES.contains(fromStatus.textValue()))) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.fromStatus must be a known status or null");
        }

        JsonNode toStatus = event.get("toStatus");
        if (toStatus == null || !toStatus.isTextual() || !KNOWN_STATUSES.contains(toStatus.textValue())) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.toStatus must be a known status");
        }

        JsonNode actorType = event.get("actorType");
        if (actorType == null || !actorType.isTextual()
                || (!"ai".equals(actorType.textValue()) && !"user-confirmed".equals(actorType.textValue()))) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.actorType must be 'ai' or 'user-confirmed'");
        }

        JsonNode pageVersion = event.get("pageVersion");
        if (pageVersion == null) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.pageVersion is missing");
        }
        int versionValue = requireIntInRange(pageVersion, "pendingStatusEvent.pageVersion");
        if (versionValue < 1) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.pageVersion must be positive");
        }

        // actorId и reason — необязательные (§6); при наличии проверяем только тип
        JsonNode actorId = event.get("actorId");
        if (actorId != null && !actorId.isNull() && !actorId.isTextual()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.actorId must be a string when present");
        }

        JsonNode reason = event.get("reason");
        if (reason != null && !reason.isNull() && !reason.isTextual()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.reason must be a string when present");
        }
    }

    /**
     * Валидирует незавершённую операцию публикации по §8 спецификации.
     * Спецификация называет только operationId; имена остальных полей (исходное/целевое расположение,
     * этап операции, время начала) не утверждены, поэтому проверяется наличие непустого строкового operationId.
     */
    private void validatePendingPublication(JsonNode publication) throws IOException {
        if (!publication.isObject()) {
            throw new IOException("Invalid document metadata: pendingPublication must be a JSON object");
        }

        JsonNode operationId = publication.get("operationId");
        if (operationId == null || !operationId.isTextual() || operationId.textValue().isBlank()) {
            throw new IOException("Invalid document metadata: pendingPublication.operationId must be a non-empty string");
        }
    }

    private static boolean isUuid(String value) {
        return CANONICAL_UUID.matcher(value).matches();
    }
}
