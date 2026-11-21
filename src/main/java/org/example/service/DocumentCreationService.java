package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceClient;
import org.example.model.ContentPropertyRecord;
import org.example.model.CreateDocumentResult;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/** Creates Confluence pages that participate in the managed AI-document lifecycle. */
public final class DocumentCreationService {
    public static final String DOCUMENT_PROPERTY = "ai-document";
    public static final String HISTORY_PROPERTY = "ai-document-status-history";
    public static final String TEMPLATE_PROPERTY = "ai-document-template";
    private static final Pattern TEMPLATE_TYPE = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

    private final ConfluenceClient client;
    private final ContentPropertyService properties;
    private final ObjectMapper mapper;
    private final String draftsParentId;

    public DocumentCreationService(ConfluenceClient client) {
        this(client, System.getenv("CONFLUENCE_DRAFTS_PARENT_ID"), new ObjectMapper());
    }

    public DocumentCreationService(ConfluenceClient client, String draftsParentId) {
        this(client, draftsParentId, new ObjectMapper());
    }

    DocumentCreationService(ConfluenceClient client, String draftsParentId, ObjectMapper mapper) {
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

        final JsonNode templatePage;
        try {
            templatePage = readPage(templatePageId, "template");
        } catch (IOException e) {
            return error("TEMPLATE_UNAVAILABLE", "The selected template page is unavailable or could not be read.",
                    isRetryable(e), null, title, null, templatePageId, null, null);
        }
        if (!"page".equals(templatePage.path("type").asText())) {
            return error("TEMPLATE_UNAVAILABLE", "The selected template is not a Confluence page.",
                    false, null, title, null, templatePageId, null, null);
        }
        int actualTemplateVersion = requiredPageVersion(templatePage, "template");
        if (actualTemplateVersion != expectedTemplatePageVersion) {
            return error("TEMPLATE_VERSION_CHANGED",
                    "The template changed after its instructions were read. Read it again and prepare the document again.",
                    false, null, title, null, templatePageId, actualTemplateVersion,
                    details("expected_version", expectedTemplatePageVersion,
                            "actual_version", actualTemplateVersion));
        }

        ContentPropertyRecord templateMetadata;
        try {
            templateMetadata = properties.get(templatePageId, TEMPLATE_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                return error("INVALID_TEMPLATE_METADATA", "The selected page has no ai-document-template metadata.",
                        false, null, title, null, templatePageId, actualTemplateVersion, null);
            }
            if (e.statusCode() == 403) {
                return error("TEMPLATE_UNAVAILABLE", "The selected template is unavailable.",
                        false, null, title, null, templatePageId, actualTemplateVersion, null);
            }
            throw e;
        }
        JsonNode templateValue = templateMetadata.value();
        if (!isValidTemplateMetadata(templateValue)) {
            return error("INVALID_TEMPLATE_METADATA", "Template metadata is invalid or uses an unsupported schema version.",
                    false, null, title, null, templatePageId, actualTemplateVersion, null);
        }
        if (!templateValue.path("active").asBoolean()) {
            return error("TEMPLATE_INACTIVE", "The selected template is inactive.",
                    false, null, title, null, templatePageId, actualTemplateVersion, null);
        }
        String documentType = templateValue.path("templateType").asText();

        final String parentId;
        final JsonNode parent;
        try {
            parentId = requireDraftsParentId();
            parent = readPage(parentId, "configured drafts parent");
        } catch (RuntimeException | IOException e) {
            return error("DRAFTS_PARENT_UNAVAILABLE", safeMessage(e), isRetryable(e),
                    null, title, null, templatePageId, actualTemplateVersion, null);
        }
        String actualParentId = parent.path("id").asText("");
        String spaceKey = parent.path("space").path("key").asText("");
        if (!"page".equals(parent.path("type").asText())
                || !parentId.equals(actualParentId) || spaceKey.isBlank()) {
            return error("DRAFTS_PARENT_UNAVAILABLE", "Could not verify the configured drafts parent page and its space.",
                    false, null, title, null, templatePageId, actualTemplateVersion, null);
        }

        if (dryRun) {
            return new CreateDocumentResult(false, true, null, title.trim(), spaceKey,
                    null, "draft", templatePageId, actualTemplateVersion, null,
                    false, false, null,
                    "Validation successful. No page or metadata was created.", false,
                    details("drafts_parent_id", parentId, "document_type", documentType));
        }

        // Re-read both the page version and metadata immediately before creation. Content
        // Properties can change independently of the Confluence page version.
        final JsonNode latestTemplatePage;
        try {
            latestTemplatePage = readPage(templatePageId, "template");
        } catch (IOException e) {
            return error("TEMPLATE_UNAVAILABLE", "The selected template became unavailable immediately before creation.",
                    isRetryable(e), null, title, spaceKey, templatePageId, actualTemplateVersion, null);
        }
        int latestTemplateVersion = requiredPageVersion(latestTemplatePage, "template");
        if (latestTemplateVersion != expectedTemplatePageVersion) {
            return error("TEMPLATE_VERSION_CHANGED",
                    "The template changed immediately before creation. Read it again and prepare the document again.",
                    false, null, title, spaceKey, templatePageId, latestTemplateVersion,
                    details("expected_version", expectedTemplatePageVersion,
                            "actual_version", latestTemplateVersion));
        }
        ContentPropertyRecord latestMetadata;
        try {
            latestMetadata = properties.get(templatePageId, TEMPLATE_PROPERTY);
        } catch (ConfluenceApiException e) {
            return error("TEMPLATE_UNAVAILABLE", "The selected template metadata became unavailable.",
                    false, null, title, spaceKey, templatePageId, latestTemplateVersion, null);
        }
        JsonNode latestValue = latestMetadata.value();
        if (!isValidTemplateMetadata(latestValue)) {
            return error("INVALID_TEMPLATE_METADATA", "Template metadata is invalid or uses an unsupported schema version.",
                    false, null, title, spaceKey, templatePageId, latestTemplateVersion, null);
        }
        if (!latestValue.path("active").asBoolean()) {
            return error("TEMPLATE_INACTIVE", "The selected template was deactivated before creation.",
                    false, null, title, spaceKey, templatePageId, latestTemplateVersion, null);
        }
        if (!documentType.equals(latestValue.path("templateType").asText())) {
            return error("TEMPLATE_VERSION_CHANGED", "The template metadata changed after preparation. Read the template again and prepare the document again.",
                    false, null, title, spaceKey, templatePageId, latestTemplateVersion,
                    details("expected_template_type", documentType,
                            "actual_template_type", latestValue.path("templateType").asText()));
        }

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
                return partial(pageId, title, spaceKey, null, templatePageId,
                        actualTemplateVersion, null, false, false,
                        "PAGE_VERSION_UNAVAILABLE", new IOException(
                                "The page was created, but Confluence did not return its version"));
            }
            String webui = created.path("_links").path("webui").asText("");
            pageUrl = webui.isBlank() ? null : client.absoluteConfluenceUrl(webui);
        } catch (Exception e) {
            if (pageId != null && pageId.matches("\\d+")) {
                return partial(pageId, title, spaceKey, pageVersion, templatePageId,
                        actualTemplateVersion, pageUrl, false, false,
                        "PAGE_RESPONSE_PROCESSING_FAILED", e);
            }
            return error("PAGE_CREATION_FAILED", safeMessage(e), false, null,
                    title, spaceKey, templatePageId, actualTemplateVersion,
                    details("creation_outcome_may_be_uncertain", e instanceof IOException));
        }

        String now = Instant.now().toString();
        String eventId = UUID.randomUUID().toString();
        ObjectNode event = mapper.createObjectNode();
        event.put("eventId", eventId);
        event.put("timestamp", now);
        event.putNull("fromStatus");
        event.put("toStatus", "draft");
        event.put("actorType", "ai");
        event.put("pageVersion", pageVersion);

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

        boolean metadataCreated = false;
        boolean historyCreated = false;
        try {
            properties.create(pageId, DOCUMENT_PROPERTY, documentValue);
            metadataCreated = true;
        } catch (Exception e) {
            return partial(pageId, title, spaceKey, pageVersion, templatePageId,
                    actualTemplateVersion, pageUrl, false, false,
                    "DOCUMENT_METADATA_CREATION_FAILED", e);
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
                    "DOCUMENT_HISTORY_CREATION_FAILED", e);
        }

        try {
            ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
            ObjectNode completed = (ObjectNode) current.value();
            completed.remove("pendingStatusEvent");
            properties.update(pageId, current, completed);
        } catch (Exception e) {
            return partial(pageId, title, spaceKey, pageVersion, templatePageId,
                    actualTemplateVersion, pageUrl, metadataCreated, historyCreated,
                    "DOCUMENT_PENDING_EVENT_CLEANUP_FAILED", e);
        }

        return new CreateDocumentResult(true, true, pageId, title.trim(), spaceKey,
                pageVersion, "draft", templatePageId, actualTemplateVersion, pageUrl,
                true, true, null, "Managed AI document created successfully.", false,
                details("document_type", documentType, "initial_event_id", eventId));
    }

    private CreateDocumentResult partial(String pageId, String title, String spaceKey,
                                         Integer pageVersion, String templateId, Integer templateVersion,
                                         String url, boolean metadataCreated, boolean historyCreated,
                                         String code, Exception cause) {
        return new CreateDocumentResult(false, true, pageId, title.trim(), spaceKey,
                pageVersion, "draft", templateId, templateVersion, url,
                metadataCreated, historyCreated, code, safeMessage(cause), false,
                details("recovery_required", true));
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
        return schema != null && schema.isIntegralNumber() && schema.intValue() == 1
                && type != null && type.isTextual() && TEMPLATE_TYPE.matcher(type.textValue()).matches()
                && description != null && description.isTextual() && !description.textValue().isBlank()
                && active != null && active.isBoolean();
    }

    private static int requiredPageVersion(JsonNode page, String description) throws IOException {
        int version = page.path("version").path("number").asInt(0);
        if (version < 1) throw new IOException("Confluence response is missing the " + description + " page version");
        return version;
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
                                              String pageId, String title, String spaceKey,
                                              String templateId, Integer templateVersion, Object details) {
        return new CreateDocumentResult(false, false, pageId, title == null ? null : title.trim(),
                spaceKey, null, null, templateId, templateVersion, null,
                false, false, code, message, retryable, details);
    }
}
