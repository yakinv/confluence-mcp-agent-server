package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceClient;
import org.example.ConfluenceApiException;
import org.example.model.ContentPropertyRecord;
import org.example.model.CreatePageResult;

import java.time.Instant;

import java.io.IOException;
import java.util.Map;
import java.util.regex.Pattern;

/** Business rules for page operations, kept separate from MCP transport handlers. */
public final class PageService {
    private static final Pattern SPACE_KEY = Pattern.compile("[A-Za-z0-9_-]{1,255}");
    private final ConfluenceClient client;
    private final ObjectMapper mapper;
    private final String draftsParentId;
    private final ContentPropertyService properties;

    /** Uses the server-controlled parent configured by CONFLUENCE_DRAFTS_PARENT_ID. */
    public PageService(ConfluenceClient client) {
        this(client, System.getenv("CONFLUENCE_DRAFTS_PARENT_ID"), new ObjectMapper());
    }

    /** Constructor intended for tests and explicit server-side configuration; never sourced from MCP arguments. */
    public PageService(ConfluenceClient client, String draftsParentId) {
        this(client, draftsParentId, new ObjectMapper());
    }

    PageService(ConfluenceClient client, String draftsParentId, ObjectMapper mapper) {
        this.client = client;
        this.properties = new ContentPropertyService(client);
        this.draftsParentId = draftsParentId == null || draftsParentId.isBlank()
                ? null : draftsParentId.trim();
        this.mapper = mapper;
    }

    /**
     * Validates the request and the server-configured drafts parent, then creates a child page unless dryRun is true.
     * Content must already be in Confluence Storage Format (XHTML-like markup).
     */
    public CreatePageResult createPage(
            String title,
            String spaceKey,
            String content,
            boolean dryRun) throws IOException, InterruptedException {
        validate(title, spaceKey, content);
        String parentId = requireDraftsParentId();

        // The parent is controlled by server configuration, never by MCP request arguments.
        JsonNode parent = parseJson(client.getPage(parentId), "configured drafts parent page");
        String configuredParentId = parent.path("id").asText(parentId);
        if (!parentId.equals(configuredParentId)) {
            throw new IllegalArgumentException("Configured drafts parent ID does not match the returned page ID");
        }
        String parentSpaceKey = parent.path("space").path("key").asText("");
        if (parentSpaceKey.isBlank()) {
            throw new IllegalArgumentException(
                    "Could not determine the configured drafts parent's space; refusing to create the page");
        }
        if (!spaceKey.equals(parentSpaceKey)) {
            throw new IllegalArgumentException(
                    "space_key must match the space containing CONFLUENCE_DRAFTS_PARENT_ID");
        }

        if (dryRun) {
            return new CreatePageResult(
                    false, true, null, title, spaceKey, null, null,
                    "Validation successful. No page was created.");
        }

        ObjectNode payload = mapper.createObjectNode();
        payload.put("type", "page");
        payload.put("title", title.trim());
        payload.putObject("space").put("key", spaceKey);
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
        String returnedSpaceKey = created.path("space").path("key").asText(spaceKey);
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
        ContentPropertyRecord managedDocument = readManagedDocumentProperty(pageId);
        if (managedDocument != null) {
            JsonNode metadata = managedDocument.value();
            try {
                DocumentMetadataValidator.validate(metadata);
            } catch (IOException e) {
                throw new IllegalStateException(
                        "Managed document has invalid ai-document metadata; refusing to update: " + e.getMessage(), e);
            }
            String status = metadata.path("status").asText("");
            if (!"draft".equals(status)) {
                throw new IllegalStateException("Managed documents can be updated only in draft status; current status: " + status);
            }
            if (metadata.hasNonNull("pendingStatusEvent") || metadata.hasNonNull("pendingPublication")
                    || metadata.hasNonNull("pendingUpdate")) {
                throw new IllegalStateException("Managed document has a pending operation; recover it before updating");
            }
            int metadataVersion = metadata.path("currentPageVersion").asInt(0);
            if (metadataVersion < 1 || metadataVersion != currentVersion) {
                throw new IllegalStateException("Managed document version mismatch: metadata currentPageVersion="
                        + metadataVersion + ", actual page version=" + currentVersion
                        + ". Refusing update until the discrepancy is resolved.");
            }
        }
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
                                + " was changed after it was read. Re-read the page and its metadata before retrying.",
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
        if (managedDocument != null) {
            try {
                ObjectNode updatedMetadata = (ObjectNode) managedDocument.value();
                updatedMetadata.put("currentPageVersion", returnedVersion);
                updatedMetadata.put("updatedAt", Instant.now().toString());
                properties.update(pageId, managedDocument, updatedMetadata);
            } catch (Exception e) {
                throw new UpdatePageException("METADATA_SYNC_FAILED",
                        "Page " + pageId + " was updated to version " + returnedVersion
                                + ", but ai-document metadata could not be synchronized. Do not retry the page update; "
                                + "reconcile currentPageVersion and updatedAt before further edits.",
                        pageId, Map.of("returned_version", returnedVersion));
            }
        }
        return new org.example.model.UpdatePageResult(true, false, pageId, returnedTitle,
                returnedSpace, returnedVersion, returnedUrl, "Page updated successfully.");
    }


    /** Returns null for an ordinary page; malformed or inaccessible metadata fails closed. */
    private ContentPropertyRecord readManagedDocumentProperty(String pageId)
            throws IOException, InterruptedException {
        try {
            ContentPropertyRecord record = properties.get(pageId, "ai-document");
            if (record.value() == null || !record.value().isObject()) {
                throw new IOException("ai-document metadata is not a JSON object");
            }
            return record;
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) return null;
            throw e;
        }
    }

    private String requireDraftsParentId() {
        if (draftsParentId == null) {
            throw new IllegalStateException(
                    "Environment variable CONFLUENCE_DRAFTS_PARENT_ID must be set to create draft pages");
        }
        if (!draftsParentId.matches("\\d+")) {
            throw new IllegalStateException(
                    "CONFLUENCE_DRAFTS_PARENT_ID must contain digits only");
        }
        return draftsParentId;
    }

    private static void validate(String title, String spaceKey, String content) {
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
