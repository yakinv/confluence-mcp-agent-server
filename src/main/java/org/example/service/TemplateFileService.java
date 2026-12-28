package org.example.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;
import org.example.ConfluenceApiException;
import org.example.confirmation.ConfirmationField;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.Supplier;

/** Imports and exports Confluence page templates using a local, sandboxed JSON directory. */
public final class TemplateFileService {
    public static final String FORMAT = "confluence-template";
    public static final int FORMAT_VERSION = 1;
    private static final String VERSION_CONFLICT_MESSAGE =
            "The template changed before the update could be saved. Re-read the template and confirm the operation again.";

    /** Safe, user-facing concurrency error with no remote response details. */
    public static final class TemplateVersionConflictException extends IOException {
        public TemplateVersionConflictException() { super(VERSION_CONFLICT_MESSAGE); }
    }

    private final ConfluenceGateway gateway;
    private final JsonMapper mapper;
    private final Supplier<String> templatesRootPageIdSupplier;
    private final Supplier<String> filesDirectorySupplier;
    private volatile String templatesRootPageId;
    private volatile Path filesRoot;

    public TemplateFileService(ConfluenceGateway gateway, String templatesRootPageId, String filesDirectory) {
        this(gateway, () -> templatesRootPageId, () -> filesDirectory, JsonMapper.builder().build());
    }

    public TemplateFileService(ConfluenceGateway gateway, Supplier<String> templatesRootPageId,
                               Supplier<String> filesDirectory) {
        this(gateway, templatesRootPageId, filesDirectory, JsonMapper.builder().build());
    }

    TemplateFileService(ConfluenceGateway gateway, Supplier<String> templatesRootPageId,
                        Supplier<String> filesDirectory, JsonMapper mapper) {
        this.gateway = gateway;
        this.templatesRootPageIdSupplier = templatesRootPageId;
        this.filesDirectorySupplier = filesDirectory;
        this.mapper = mapper;
    }

    /**
     * Resolves the configured template root and files directory lazily on
     * first use, so the server can start without them; a missing
     * configuration surfaces on the first import/export call.
     */
    private synchronized void ensureInitialized() throws IOException {
        if (filesRoot == null) {
            String rootPageId = templatesRootPageIdSupplier.get();
            if (rootPageId == null || rootPageId.isBlank()) {
                throw new IllegalStateException("Environment variable is not set: CONFLUENCE_TEMPLATES_ROOT_ID");
            }
            if (rootPageId == null || !rootPageId.matches("\\d+")) {
                throw new IllegalArgumentException("CONFLUENCE_TEMPLATES_ROOT_ID must contain digits only");
            }
            templatesRootPageId = rootPageId;
            String filesDirectory = filesDirectorySupplier.get();
            if (filesDirectory == null || filesDirectory.isBlank()) {
                throw new IllegalStateException("Environment variable is not set: CONFLUENCE_TEMPLATE_FILES_DIR");
            }
            Path directory = Path.of(filesDirectory);
            Files.createDirectories(directory);
            filesRoot = directory.toRealPath();
        }
    }

    public String exportTemplate(String pageId, String relativeFilePath) throws IOException, InterruptedException {
        ensureInitialized();
        Path target = resolveWritePath(relativeFilePath);
        JsonNode page = readPage(pageId);
        requireWithinTemplateTree(page);
        String title = requiredText(page, "title");
        String storage = page.path("body").path("storage").path("value").asText(null);
        if (storage == null) throw new IOException("Confluence page response does not contain body.storage.value");

        ObjectNode document = mapper.createObjectNode();
        document.put("format", FORMAT);
        document.put("version", FORMAT_VERSION);
        document.put("title", title);
        document.putObject("body").put("storage", storage);

        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), ".template-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), document);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return mapper.writeValueAsString(mapper.createObjectNode()
                .put("success", true).put("page_id", pageId).put("file_path", relativeFilePath));
    }

    public String importTemplate(String mode, String relativeFilePath, String parentPageId,
                                 String pageId, UserConfirmationProvider confirmationProvider)
            throws IOException, InterruptedException {
        ensureInitialized();
        if (!"create".equals(mode) && !"update".equals(mode)) {
            throw new IllegalArgumentException("mode must be 'create' or 'update'");
        }
        JsonNode document = mapper.readTree(resolveReadPath(relativeFilePath).toFile());
        validateDocument(document);
        String title = document.path("title").asText().trim();
        String storage = document.path("body").path("storage").asText();

        if ("create".equals(mode)) {
            if (pageId != null) throw new IllegalArgumentException("page_id is not used in create mode");
            if (parentPageId == null || !parentPageId.matches("\\d+")) {
                throw new IllegalArgumentException("parent_page_id is required in create mode");
            }
            JsonNode parent = readPage(parentPageId);
            requireWithinTemplateTreeOrRoot(parent);
            String spaceKey = requiredText(parent.path("space"), "key");
            ObjectNode payload = pagePayload(title, storage, spaceKey, parentPageId);
            JsonNode created = mapper.readTree(gateway.createPage(mapper.writeValueAsString(payload)));
            String createdId = requiredText(created, "id");
            JsonNode verified = readPage(createdId);
            verifyImportedContent(verified, title, storage);
            if (!verified.path("ancestors").isArray() || verified.path("ancestors").isEmpty()
                    || !parentPageId.equals(verified.path("ancestors").get(verified.path("ancestors").size() - 1).path("id").asText())) {
                throw new IOException("Imported template was created, but its parent could not be verified");
            }
            return mapper.writeValueAsString(mapper.createObjectNode()
                    .put("success", true).put("mode", "create")
                    .put("page_id", createdId)
                    .put("title", title));
        }

        if (parentPageId != null) throw new IllegalArgumentException("parent_page_id is not used in update mode");
        if (pageId == null || !pageId.matches("\\d+")) {
            throw new IllegalArgumentException("page_id is required in update mode");
        }
        JsonNode current = readPage(pageId);
        requireWithinTemplateTree(current);
        String spaceKey = requiredText(current.path("space"), "key");
        JsonNode versionNode = current.path("version").path("number");
        if (!versionNode.isIntegralNumber() || !versionNode.canConvertToInt()) {
            throw new IOException("Confluence page has no valid current version");
        }
        int currentVersion = versionNode.intValue();
        if (currentVersion < 1) throw new IOException("Confluence page has no valid current version");
        if (currentVersion == Integer.MAX_VALUE) throw new IOException("Confluence page version is at the maximum supported integer value");
        int nextVersion = currentVersion + 1;
        ObjectNode payload = pagePayload(title, storage, spaceKey, null);
        payload.remove("space");
        payload.putObject("version").put("number", nextVersion);
        ConfirmationRequest request = new ConfirmationRequest(
                "replace_template_from_file", pageId, requiredText(current, "title"), spaceKey,
                "Replace the existing Confluence template with the contents of the local JSON file.",
                currentVersion,
                List.of("The current template title and body.storage will be replaced.",
                        "The page ID and its current parent/location will be preserved."),
                List.of(new ConfirmationField("decision", "Confirm template replacement", "string", true,
                        List.of("confirm", "decline"))));
        ConfirmationResult decision = confirmationProvider == null
                ? ConfirmationResult.of(org.example.confirmation.ConfirmationOutcome.CONFIRMATION_UNAVAILABLE)
                : confirmationProvider.confirm(request);
        if (!decision.isConfirmed()) {
            return mapper.writeValueAsString(mapper.createObjectNode()
                    .put("success", false).put("mode", "update")
                    .put("outcome", decision.outcome().name())
                    .put("message", "Template was not changed."));
        }
        JsonNode latest = readPage(pageId);
        requireWithinTemplateTree(latest);
        int latestVersion = requiredVersion(latest);
        if (latestVersion != currentVersion) {
            throw new TemplateVersionConflictException();
        }
        try {
            // Confluence requires the submitted version to equal its current version + 1.
            // This is an atomic optimistic lock: a concurrent update after the re-read is rejected with HTTP 409.
            gateway.updatePage(pageId, mapper.writeValueAsString(payload));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 409) {
                throw new TemplateVersionConflictException();
            }
            throw e;
        }
        JsonNode updated = readPage(pageId);
        verifyImportedContent(updated, title, storage);
        int updatedVersion = updated.path("version").path("number").asInt(0);
        if (updatedVersion != nextVersion) throw new IOException("Updated template version could not be verified");
        return mapper.writeValueAsString(mapper.createObjectNode()
                .put("success", true).put("mode", "update")
                .put("page_id", pageId).put("title", title)
                .put("version", updatedVersion));
    }

    private static int requiredVersion(JsonNode page) throws IOException {
        JsonNode version = page.path("version").path("number");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 1) {
            throw new IOException("Confluence page has no valid current version");
        }
        return version.intValue();
    }

    private JsonNode readPage(String pageId) throws IOException, InterruptedException {
        JsonNode page = mapper.readTree(gateway.getPage(pageId));
        if (page == null || !page.isObject() || !pageId.equals(page.path("id").asText())) {
            throw new IOException("Invalid Confluence page response for page " + pageId);
        }
        if (!"page".equals(page.path("type").asText())) throw new IOException("Target is not a Confluence page");
        return page;
    }

    private void verifyImportedContent(JsonNode page, String expectedTitle, String expectedStorage) throws IOException {
        String actualTitle = page.path("title").asText("");
        String actualStorage = page.path("body").path("storage").path("value").asText(null);
        if (!expectedTitle.equals(actualTitle) || !expectedStorage.equals(actualStorage)) {
            throw new IOException("Confluence did not persist the imported template title and body.storage exactly");
        }
    }

    private void requireWithinTemplateTree(JsonNode page) throws IOException {
        if (!hasRootAncestor(page)) throw new IOException("Page is not inside the configured Confluence templates hierarchy");
    }

    private void requireWithinTemplateTreeOrRoot(JsonNode page) throws IOException {
        if (!templatesRootPageId.equals(page.path("id").asText()) && !hasRootAncestor(page)) {
            throw new IOException("Parent page is not inside the configured Confluence templates hierarchy");
        }
    }

    private boolean hasRootAncestor(JsonNode page) {
        JsonNode ancestors = page.path("ancestors");
        if (!ancestors.isArray()) return false;
        for (JsonNode ancestor : ancestors) if (templatesRootPageId.equals(ancestor.path("id").asText())) return true;
        return false;
    }

    private Path resolveReadPath(String relative) throws IOException {
        Path candidate = resolveRelative(relative);
        rejectSymbolicLinks(candidate);
        Path real = candidate.toRealPath();
        if (!real.startsWith(filesRoot) || !Files.isRegularFile(real)) throw new IOException("Template file must be a regular file inside CONFLUENCE_TEMPLATE_FILES_DIR");
        return real;
    }

    private Path resolveWritePath(String relative) throws IOException {
        Path candidate = resolveRelative(relative);
        Path parent = candidate.getParent();
        rejectSymbolicLinks(parent);
        Files.createDirectories(parent);
        Path realParent = parent.toRealPath();
        if (!realParent.startsWith(filesRoot)) throw new IOException("Template file path escapes CONFLUENCE_TEMPLATE_FILES_DIR");
        if (Files.isSymbolicLink(candidate)) throw new IOException("Symbolic links are not allowed in template file paths");
        if (Files.exists(candidate) && !candidate.toRealPath().startsWith(filesRoot)) throw new IOException("Template file path escapes CONFLUENCE_TEMPLATE_FILES_DIR");
        return realParent.resolve(candidate.getFileName());
    }


    private void rejectSymbolicLinks(Path candidate) throws IOException {
        Path cursor = filesRoot;
        Path relative = filesRoot.relativize(candidate);
        for (Path segment : relative) {
            cursor = cursor.resolve(segment);
            if (Files.exists(cursor, java.nio.file.LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(cursor)) {
                throw new IOException("Symbolic links are not allowed in template file paths");
            }
        }
    }

    private Path resolveRelative(String relative) throws IOException {
        if (relative == null || relative.isBlank()) throw new IllegalArgumentException("file_path must not be blank");
        Path supplied = Path.of(relative);
        if (supplied.isAbsolute()) throw new IOException("file_path must be relative to CONFLUENCE_TEMPLATE_FILES_DIR");
        Path candidate = filesRoot.resolve(supplied).normalize();
        if (!candidate.startsWith(filesRoot)) throw new IOException("file_path escapes CONFLUENCE_TEMPLATE_FILES_DIR");
        if (!".json".equalsIgnoreCase(extension(candidate.getFileName().toString()))) throw new IOException("Template files must use the .json extension");
        return candidate;
    }

    private void validateDocument(JsonNode doc) throws IOException {
        JsonNode version = doc == null ? null : doc.path("version");
        JsonNode title = doc == null ? null : doc.path("title");
        JsonNode storage = doc == null ? null : doc.path("body").path("storage");
        if (doc == null || !doc.isObject() || !FORMAT.equals(doc.path("format").asText())
                || version == null || !version.isIntegralNumber() || !version.canConvertToInt()
                || version.intValue() != FORMAT_VERSION
                || title == null || !title.isTextual() || title.textValue().isBlank() || title.textValue().length() > 255
                || storage == null || !storage.isTextual() || storage.textValue().isBlank()) {
            throw new IOException("Invalid template JSON. Expected format=confluence-template, version=1, title and body.storage.");
        }
    }

    private ObjectNode pagePayload(String title, String storage, String spaceKey, String parentId) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("type", "page").put("title", title);
        payload.putObject("space").put("key", spaceKey);
        payload.putObject("body").putObject("storage").put("value", storage).put("representation", "storage");
        if (parentId != null) payload.putArray("ancestors").addObject().put("id", parentId);
        return payload;
    }

    private static String requiredText(JsonNode node, String field) throws IOException {
        String value = node.path(field).asText("");
        if (value.isBlank()) throw new IOException("Confluence response is missing " + field);
        return value;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot);
    }
}
