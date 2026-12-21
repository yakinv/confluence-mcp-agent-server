package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceClient;
import org.example.ConfluenceApiException;
import org.example.model.CreatePageResult;

import java.io.IOException;

/** Business rules for page operations, kept separate from MCP transport handlers. */
public final class PageService {
    private final ConfluenceClient client;
    private final ObjectMapper mapper;
    public PageService(ConfluenceClient client) {
        this(client, new ObjectMapper());
    }

    PageService(ConfluenceClient client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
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
        String webui = created.path("_links").path("webui").asText("");
        String url = webui.isBlank() ? null : client.absoluteConfluenceUrl(webui);

        return new CreatePageResult(
                true, false, id, returnedTitle, returnedSpaceKey, version, url,
                "Page created successfully.");
    }

    /** Updates an existing page using its current version + 1, as required by Confluence. */
    public org.example.model.UpdatePageResult updatePage(
            String pageId,
            String title,
            String content,
            boolean dryRun) throws IOException, InterruptedException {
        if (pageId == null || !pageId.matches("\\d+")) {
            throw new IllegalArgumentException("page_id must contain digits only");
        }
        if (title != null && (title.isBlank() || title.length() > 255)) {
            throw new IllegalArgumentException("title must be non-empty and not exceed 255 characters when provided");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must be a non-empty string in Confluence Storage Format");
        }

        JsonNode current = parseJson(client.getPage(pageId), "current page");
        String currentTitle = current.path("title").asText("");
        String spaceKey = current.path("space").path("key").asText("");
        int currentVersion = requiredPageVersion(current);
        if (currentTitle.isBlank() || spaceKey.isBlank()) {
            throw new IOException("Confluence response is missing the page title or space key");
        }
        String updatedTitle = title == null ? currentTitle : title.trim();
        if (currentVersion == Integer.MAX_VALUE) {
            throw new IOException("Confluence page version is at the maximum supported integer value");
        }
        int nextVersion = currentVersion + 1;
        String webui = current.path("_links").path("webui").asText("");
        String url = webui.isBlank() ? null : client.absoluteConfluenceUrl(webui);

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
        JsonNode updated = parseJson(response, "updated page response");
        JsonNode returnedVersionNode = updated.path("version").path("number");
        if (!returnedVersionNode.isInt()) {
            throw new UpdatePageException("UPDATE_RESPONSE_INVALID",
                    "Confluence acknowledged the update but did not return an integer version.number; "
                            + "the actual state of page " + pageId + " is unknown.",
                    pageId);
        }
        int returnedVersion = returnedVersionNode.intValue();
        String returnedTitle = updated.path("title").asText(updatedTitle);
        String returnedSpace = updated.path("space").path("key").asText(spaceKey);
        String returnedWebui = updated.path("_links").path("webui").asText(webui);
        String returnedUrl = returnedWebui.isBlank() ? url : client.absoluteConfluenceUrl(returnedWebui);
        return new org.example.model.UpdatePageResult(true, false, pageId, returnedTitle,
                returnedSpace, returnedVersion, returnedUrl, "Page updated successfully.");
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
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IOException("Could not parse " + description + " returned by Confluence", e);
        }
    }
}
