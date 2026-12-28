package org.example.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.example.ConfluenceClient;
import org.example.ConfluenceJson;
import org.example.config.TemplateRootId;
import org.example.ConfluenceApiException;
import org.example.model.CreatePageResult;

import java.io.IOException;
import java.util.Map;

/** Business rules for page operations, kept separate from MCP transport handlers. */
public final class PageService {
    private final ConfluenceClient client;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final String configuredTemplatesRootId;

    public PageService(ConfluenceClient client) {
        this(client, TemplateRootId.configuredValue());
    }

    public PageService(ConfluenceClient client, String templatesRootId) {
        this.client = client;
        this.configuredTemplatesRootId = templatesRootId;
    }

    /** Creates a child page under the explicitly selected Confluence parent. */
    public CreatePageResult createPage(
            String parentId,
            String title,
            String content,
            boolean dryRun) throws IOException, InterruptedException {
        validate(title, content);
        if (parentId == null || !parentId.matches("\\d+")) {
            throw new IllegalArgumentException("parent_page_id must contain digits only");
        }

        JsonNode parent = parseJson(client.getPage(parentId), "parent page");
        String actualParentId = parent.path("id").asText("");
        if (!"page".equals(parent.path("type").asText()) || !parentId.equals(actualParentId)) {
            throw new IllegalArgumentException("Confluence did not return the requested parent page");
        }
        String parentSpaceKey = parent.path("space").path("key").asText("");
        if (parentSpaceKey.isBlank()) {
            throw new IllegalArgumentException(
                    "Could not determine the selected parent page's space; refusing to create the page");
        }
        if (dryRun) {
            return new CreatePageResult(
                    false, true, null, title.trim(), parentSpaceKey, null, null,
                    "Validation successful. No page was created.");
        }

        ObjectNode payload = mapper.createObjectNode();
        payload.put("type", "page");
        payload.put("title", title.trim());
        payload.putObject("space").put("key", parentSpaceKey);
        ObjectNode storage = payload.putObject("body").putObject("storage");
        storage.put("value", content);
        storage.put("representation", "storage");

        ArrayNode ancestors = payload.putArray("ancestors");
        ancestors.addObject().put("id", parentId);

        String response = client.createPage(mapper.writeValueAsString(payload));
        JsonNode created = parseJson(response, "created page response");
        String id = created.path("id").asText("");
        if (id.isBlank()) {
            throw new IOException("Confluence returned a successful response without a page ID");
        }

        String returnedTitle = created.path("title").asText(title.trim());
        String returnedSpaceKey = created.path("space").path("key").asText(parentSpaceKey);
        JsonNode versionNode = created.path("version").path("number");
        Integer version = versionNode.isInt() ? versionNode.intValue() : null;
        String url = PageUrls.optional(client, created, null);

        return new CreatePageResult(
                true, false, id, returnedTitle, returnedSpaceKey, version, url,
                "Page created successfully.");
    }

    /**
     * Updates an ordinary page using the version on which the edit was based.
     * Both preview and write reject the template root, its descendants and unverifiable
     * ancestry. A preview never reserves the next version.
     *
     * <p>A version mismatch before PUT or HTTP 409 yields {@code VERSION_CONFLICT}.
     * A successful PUT must return the requested ID and exactly the next integer version.
     * Duplicate JSON fields invalidate the response. An invalid optional URL in GET
     * does not block preview or PUT. A missing webui in PUT falls back to the GET
     * URL, while an invalid webui in PUT yields a verified update with a null URL.
     * For {@code UPDATE_RESPONSE_INVALID} or {@code UPDATE_OUTCOME_UNKNOWN}, re-read
     * the original page before considering another write.
     *
     * @param pageId numeric ID of the original page
     * @param expectedVersion original version, from 1 through 2147483646
     * @param title replacement title, or {@code null} to preserve the current title
     * @param content full replacement body in Confluence Storage Format
     * @param dryRun whether to stop before PUT
     * @return the preview or verified update result
     * @throws UpdatePageException for a protected target, conflict or unverified write
     * @throws IOException if a required read or HTTP operation fails
     * @throws InterruptedException if the initial read is interrupted
     */
    public org.example.model.UpdatePageResult updatePage(
            String pageId,
            int expectedVersion,
            String title,
            String content,
            boolean dryRun) throws IOException, InterruptedException {
        if (pageId == null || !pageId.matches("\\d+")) {
            throw new IllegalArgumentException("page_id must contain digits only");
        }
        if (expectedVersion < 1 || expectedVersion == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("expected_version must be an integer between 1 and 2147483646");
        }
        if (title != null && (title.isBlank() || title.length() > 255)) {
            throw new IllegalArgumentException("title must be non-empty and not exceed 255 characters when provided");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must be a non-empty string in Confluence Storage Format");
        }

        String templatesRootId = TemplateRootId.require(configuredTemplatesRootId);
        JsonNode current = parseJson(client.getPage(pageId), "current page");
        requireOrdinaryPage(pageId, current, templatesRootId);
        String currentTitle = current.path("title").asText("");
        String spaceKey = current.path("space").path("key").asText("");
        int currentVersion = requiredPageVersion(current);
        if (currentTitle.isBlank() || spaceKey.isBlank()) {
            throw new IOException("Confluence response is missing the page title or space key");
        }
        String updatedTitle = title == null ? currentTitle : title.trim();
        if (currentVersion != expectedVersion) {
            throw new UpdatePageException("VERSION_CONFLICT",
                    "Page version differs from expected_version. Re-read the page and review the changes again.",
                    pageId, Map.of("expected_version", expectedVersion, "current_version", currentVersion));
        }
        int nextVersion = expectedVersion + 1;
        String url = PageUrls.optional(client, current, null);

        if (dryRun) {
            return new org.example.model.UpdatePageResult(false, true, pageId, updatedTitle,
                    spaceKey, nextVersion, url, "Validation successful. No page was updated.");
        }

        ObjectNode payload = mapper.createObjectNode();
        payload.put("id", pageId);
        payload.put("type", "page");
        payload.put("title", updatedTitle);
        payload.putObject("space").put("key", spaceKey);
        ObjectNode storage = payload.putObject("body").putObject("storage");
        storage.put("value", content);
        storage.put("representation", "storage");
        payload.putObject("version").put("number", nextVersion);

        String response;
        try {
            response = client.updatePage(pageId, mapper.writeValueAsString(payload));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 409) {
                throw new UpdatePageException("VERSION_CONFLICT",
                        "Confluence rejected the update with HTTP 409 Conflict: page " + pageId
                                + " was changed after it was read. Re-read the page before retrying.",
                        pageId);
            }
            if (e.statusCode() >= 500) {
                throw new UpdatePageException("UPDATE_OUTCOME_UNKNOWN",
                        e.getMessage() + " The update may or may not have been applied; verify the current state of page "
                                + pageId + " before any retry.",
                        pageId);
            }
            throw e;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new UpdatePageException("UPDATE_OUTCOME_UNKNOWN",
                    safeMessage(e) + " The update may or may not have been applied; verify the current state of page "
                            + pageId + " before any retry.",
                    pageId);
        }
        JsonNode updated = verifiedUpdateResponse(response, pageId, nextVersion);
        String returnedTitle = updated.path("title").asText(updatedTitle);
        String returnedSpace = updated.path("space").path("key").asText(spaceKey);
        String returnedUrl = PageUrls.optional(client, updated, url);
        return new org.example.model.UpdatePageResult(true, false, pageId, returnedTitle,
                returnedSpace, nextVersion, returnedUrl, "Page updated successfully.");
    }

    private JsonNode verifiedUpdateResponse(String response, String pageId, int nextVersion) {
        JsonNode updated;
        try {
            updated = parseJson(response, "updated page response");
        } catch (IOException e) {
            throw invalidUpdateResponse(pageId, nextVersion, "body");
        }
        if (updated == null || !updated.isObject()) {
            throw invalidUpdateResponse(pageId, nextVersion, "body");
        }
        JsonNode id = updated.path("id");
        if (!(id.isString() || id.isIntegralNumber()) || !pageId.equals(id.asText())) {
            throw invalidUpdateResponse(pageId, nextVersion, "id");
        }
        JsonNode version = updated.path("version").path("number");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != nextVersion) {
            throw invalidUpdateResponse(pageId, nextVersion, "version.number");
        }
        return updated;
    }

    private static UpdatePageException invalidUpdateResponse(String pageId, int nextVersion, String field) {
        return new UpdatePageException("UPDATE_RESPONSE_INVALID",
                "Unexpected " + field + " in the PUT response. The update may have been applied. "
                        + "Re-read page " + pageId + " and verify its version and content before any retry.",
                pageId, Map.of("invalid_field", field, "expected_new_version", nextVersion));
    }

    private static void requireOrdinaryPage(String pageId, JsonNode page, String templatesRootId) throws IOException {
        if (!"page".equals(page.path("type").asText()) || !pageId.equals(page.path("id").asText())) {
            throw new IOException("Confluence did not return the requested page");
        }
        if (templatesRootId.equals(pageId)) {
            throw new UpdatePageException("TEMPLATE_UPDATE_FORBIDDEN",
                    "update_page cannot modify the template catalog root.", pageId);
        }
        JsonNode ancestors = page.path("ancestors");
        if (!ancestors.isArray()) {
            throw new IOException("Cannot verify template membership: missing or invalid ancestors");
        }
        for (JsonNode ancestor : ancestors) {
            String id = ancestor.path("id").asText("");
            if (!id.matches("[1-9]\\d*")) {
                throw new IOException("Cannot verify template membership: invalid ancestor ID");
            }
            if (templatesRootId.equals(id)) {
                throw new UpdatePageException("TEMPLATE_UPDATE_FORBIDDEN",
                        "Use import_template in update mode with confirmation to modify a template.", pageId);
            }
        }
    }

    private static void validate(String title, String content) {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title must be a non-empty string");
        }
        if (title.length() > 255) {
            throw new IllegalArgumentException("title must not exceed 255 characters");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must be a non-empty string in Confluence Storage Format");
        }
    }


    private static int requiredPageVersion(JsonNode page) throws IOException {
        JsonNode version = page.path("version").path("number");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 1) {
            throw new IOException("Confluence response is missing a valid positive integral page version");
        }
        return version.intValue();
    }

    private static String safeMessage(Throwable t) {
        return t.getMessage() == null || t.getMessage().isBlank() ? t.getClass().getSimpleName() : t.getMessage();
    }

    private JsonNode parseJson(String json, String description) throws IOException {
        try {
            return ConfluenceJson.read(json);
        } catch (IOException e) {
            throw new IOException("Could not parse " + description + " returned by Confluence", e);
        }
    }
}
