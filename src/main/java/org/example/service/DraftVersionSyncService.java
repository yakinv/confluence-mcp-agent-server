package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.model.ContentPropertyRecord;
import org.example.model.DraftVersionSyncResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/** Safely reconciles Confluence-only edits on managed drafts with ai-document metadata. */
public final class DraftVersionSyncService {
    private static final String DOCUMENT = "ai-document";
    private static final String HISTORY = "ai-document-status-history";
    private static final String UPDATE = "ai-document-update";

    private final ConfluenceGateway client;
    private final ContentPropertyService properties;
    private final ObjectMapper mapper;

    public DraftVersionSyncService(ConfluenceGateway client) {
        this(client, new ObjectMapper());
    }

    DraftVersionSyncService(ConfluenceGateway client, ObjectMapper mapper) {
        this.client = client;
        this.properties = new ContentPropertyService(client, mapper);
        this.mapper = mapper;
    }

    public DraftVersionSyncResult sync(String pageId) throws IOException, InterruptedException {
        if (pageId == null || !pageId.matches("\\d+")) return fail("INVALID_ARGUMENT", pageId, null, null, null,
                "page_id must contain digits only");
        JsonNode page = readPage(pageId);
        if (!"page".equals(page.path("type").asText("page"))) return fail("INVALID_PAGE", pageId, null, null, null,
                "The target must be a Confluence page");
        int actual = pageVersion(page);
        ContentPropertyRecord doc;
        try {
            doc = properties.get(pageId, DOCUMENT);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) return fail("DOCUMENT_NOT_MANAGED", pageId, null, null, actual,
                    "The page has no ai-document property");
            throw e;
        }
        DocumentMetadataValidator.validate(doc.value());
        String status = doc.value().path("status").asText();
        int previous = doc.value().path("currentPageVersion").asInt(-1);
        if (!"draft".equals(status)) return fail("INVALID_STATUS", pageId, status, previous, actual,
                "Only documents in draft status can be synchronized");
        if (hasPending(doc.value())) return fail("PENDING_OPERATION_EXISTS", pageId, status, previous, actual,
                "An unfinished operation exists on the document");
        ContentPropertyRecord history = properties.get(pageId, HISTORY);
        StatusHistoryValidator.validate(history.value(), status);

        // A working copy is safe to sync only while its published source still matches
        // the immutable baseline captured when the copy was created.
        try {
            ContentPropertyRecord update = properties.get(pageId, UPDATE);
            try {
                validateWorkingCopyBaseline(update.value(), page);
            } catch (IOException e) {
                String message = e.getMessage() == null ? "Working-copy source validation failed" : e.getMessage();
                String code = message.startsWith("SOURCE_CONTENT_CHANGED") ? "SOURCE_CONTENT_CHANGED"
                        : message.startsWith("SOURCE_SPACE_CHANGED") ? "SOURCE_SPACE_CHANGED"
                        : message.startsWith("SOURCE_BASELINE_INVALID") ? "SOURCE_BASELINE_INVALID"
                        : "WORKING_COPY_VALIDATION_FAILED";
                return fail(code, pageId, status, previous, actual, message);
            }
        } catch (ConfluenceApiException e) {
            if (e.statusCode() != 404) throw e; // Ordinary managed draft: no update metadata.
        }

        if (previous == actual) return new DraftVersionSyncResult(true, "ALREADY_SYNCHRONIZED", pageId,
                status, previous, actual, null);
        if (actual < previous) return fail("VERSION_REGRESSION", pageId, status, previous, actual,
                "The actual Confluence page version is older than ai-document.currentPageVersion");

        ObjectNode reconciled = (ObjectNode) doc.value().deepCopy();
        reconciled.put("currentPageVersion", actual);
        reconciled.put("updatedAt", Instant.now().toString());
        try {
            properties.update(pageId, doc, reconciled); // CAS; no retry on conflict.
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 409) return fail("CONFLICT_409", pageId, status, previous, actual,
                    "ai-document changed concurrently; synchronization was not retried");
            throw e;
        }

        // Verify that the page did not advance while the metadata CAS was in flight.
        JsonNode after = readPage(pageId);
        int afterVersion = pageVersion(after);
        if (afterVersion != actual) return fail("PAGE_CHANGED_DURING_SYNC", pageId, status, actual, afterVersion,
                "The page changed while synchronization was running; run synchronization again after reviewing the latest edit");
        return new DraftVersionSyncResult(true, "OK", pageId, status, previous, actual, null);
    }

    private void validateWorkingCopyBaseline(JsonNode update, JsonNode workingPage)
            throws IOException, InterruptedException {
        String sourceId = update.path("sourcePageId").asText("");
        int sourceVersion = update.path("sourcePageVersion").asInt(-1);
        String sourceTitle = update.path("sourceTitle").asText("");
        String sourceHash = update.path("sourceContentSha256").asText("");
        String updateId = update.path("updateId").asText("");
        if (update.path("schemaVersion").asInt() != 1 || !sourceId.matches("\\d+") || sourceVersion < 1
                || sourceTitle.isBlank() || !sourceHash.matches("[0-9a-f]{64}")
                || !updateId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || update.path("changeSummary").asText("").isBlank()) {
            throw new IOException("Working-copy ai-document-update baseline metadata is invalid");
        }
        JsonNode source = readPage(sourceId);
        ContentPropertyRecord sourceDoc = properties.get(sourceId, DOCUMENT);
        DocumentMetadataValidator.validate(sourceDoc.value());
        if (!"published".equals(sourceDoc.value().path("status").asText()) || hasPending(sourceDoc.value()))
            throw new IOException("SOURCE_CONTENT_CHANGED: source is no longer a stable published document");
        ContentPropertyRecord sourceHistory = properties.get(sourceId, HISTORY);
        StatusHistoryValidator.validate(sourceHistory.value(), "published");
        if (!workingPage.path("space").path("key").asText().equals(source.path("space").path("key").asText()))
            throw new IOException("SOURCE_SPACE_CHANGED: working copy and source are no longer in the same space");
        JsonNode historical = mapper.readTree(client.getPageVersion(sourceId, sourceVersion));
        if (pageVersion(historical) != sourceVersion
                || !sourceTitle.equals(historical.path("title").asText("") )
                || !sourceHash.equals(sha256(historical.path("body").path("storage").path("value").asText(""))))
            throw new IOException("SOURCE_BASELINE_INVALID: captured historical source baseline does not match metadata");
        if (!sourceTitle.equals(source.path("title").asText("") )
                || !sourceHash.equals(sha256(source.path("body").path("storage").path("value").asText(""))))
            throw new IOException("SOURCE_CONTENT_CHANGED: published source content changed after working-copy creation");
    }

    private JsonNode readPage(String id) throws IOException, InterruptedException {
        try { return mapper.readTree(client.getPage(id)); }
        catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) throw new IOException("PAGE_NOT_FOUND: page is unavailable", e);
            throw e;
        }
    }
    private int pageVersion(JsonNode page) throws IOException {
        JsonNode n = page.path("version").path("number");
        if (!n.isIntegralNumber() || !n.canConvertToInt() || n.intValue() < 1)
            throw new IOException("Confluence page response has an invalid version number");
        return n.intValue();
    }
    private static boolean hasPending(JsonNode n) {
        return present(n, "pendingStatusEvent") || present(n, "pendingPublication") || present(n, "pendingUpdate");
    }
    private static boolean present(JsonNode n, String key) { return n.has(key) && !n.get(key).isNull(); }
    private static String sha256(String s) throws IOException {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IOException("Could not calculate SHA-256", e); }
    }
    private static DraftVersionSyncResult fail(String code, String id, String status, Integer oldV, Integer newV, String message) {
        return new DraftVersionSyncResult(false, code, id, status, oldV, newV, message);
    }
}
