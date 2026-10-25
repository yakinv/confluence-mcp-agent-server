package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceClient;
import org.example.model.CreatePageResult;

import java.io.IOException;
import java.util.regex.Pattern;

/** Business rules for page operations, kept separate from MCP transport handlers. */
public final class PageService {
    private static final Pattern SPACE_KEY = Pattern.compile("[A-Za-z0-9_-]{1,255}");
    private final ConfluenceClient client;
    private final ObjectMapper mapper;

    public PageService(ConfluenceClient client) {
        this(client, new ObjectMapper());
    }

    PageService(ConfluenceClient client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
    }

    /**
     * Validates the request, optionally checks a parent page, then creates a page unless dryRun is true.
     * Content must already be in Confluence Storage Format (XHTML-like markup).
     */
    public CreatePageResult createPage(
            String title,
            String spaceKey,
            String content,
            String parentId,
            boolean dryRun) throws IOException, InterruptedException {
        validate(title, spaceKey, content, parentId);

        if (parentId != null && !parentId.isBlank()) {
            JsonNode parent = parseJson(client.getPage(parentId), "parent page");
            String parentSpaceKey = parent.path("space").path("key").asText("");
            if (parentSpaceKey.isBlank()) {
                throw new IllegalArgumentException(
                        "Could not determine the parent page's space; refusing to create the page");
            }
            if (!spaceKey.equals(parentSpaceKey)) {
                throw new IllegalArgumentException(
                        "parent_id must refer to a page in the requested space_key");
            }
        }

        if (dryRun) {
            return new CreatePageResult(
                    false, null, title, spaceKey, null, null,
                    "Validation successful. No page was created.");
        }

        ObjectNode payload = mapper.createObjectNode();
        payload.put("type", "page");
        payload.put("title", title.trim());
        payload.putObject("space").put("key", spaceKey);
        ObjectNode storage = payload.putObject("body").putObject("storage");
        storage.put("value", content);
        storage.put("representation", "storage");

        if (parentId != null && !parentId.isBlank()) {
            ArrayNode ancestors = payload.putArray("ancestors");
            ancestors.addObject().put("id", parentId);
        }

        String response = client.createPage(mapper.writeValueAsString(payload));
        JsonNode created = parseJson(response, "created page response");
        String id = created.path("id").asText("");
        if (id.isBlank()) {
            throw new IOException("Confluence returned a successful response without a page ID");
        }

        String returnedTitle = created.path("title").asText(title.trim());
        String returnedSpaceKey = created.path("space").path("key").asText(spaceKey);
        JsonNode versionNode = created.path("version").path("number");
        Integer version = versionNode.isInt() ? versionNode.intValue() : null;
        String webui = created.path("_links").path("webui").asText("");
        String url = webui.isBlank() ? null : client.absoluteConfluenceUrl(webui);

        return new CreatePageResult(
                true, id, returnedTitle, returnedSpaceKey, version, url,
                "Page created successfully.");
    }

    private static void validate(String title, String spaceKey, String content, String parentId) {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title must be a non-empty string");
        }
        if (title.length() > 255) {
            throw new IllegalArgumentException("title must not exceed 255 characters");
        }
        if (spaceKey == null || !SPACE_KEY.matcher(spaceKey).matches()) {
            throw new IllegalArgumentException("space_key must contain 1-255 letters, digits, underscores or hyphens");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must be a non-empty string in Confluence Storage Format");
        }
        if (parentId != null && !parentId.isBlank() && !parentId.matches("\\d+")) {
            throw new IllegalArgumentException("parent_id must contain digits only");
        }
    }

    private JsonNode parseJson(String json, String description) throws IOException {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IOException("Could not parse " + description + " returned by Confluence", e);
        }
    }
}
