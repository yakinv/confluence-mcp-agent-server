package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.ContentPropertyRecord;

import java.io.IOException;
import java.util.List;

/** Explicitly discards a managed draft after trusted user confirmation. */
public final class DraftDiscardService {
    private static final String DOCUMENT = "ai-document";
    private static final String HISTORY = "ai-document-status-history";
    private static final String UPDATE = "ai-document-update";

    private final ConfluenceGateway client;
    private final ContentPropertyService properties;
    private final ObjectMapper mapper;

    public DraftDiscardService(ConfluenceGateway client) {
        this(client, new ObjectMapper());
    }

    DraftDiscardService(ConfluenceGateway client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
        this.properties = new ContentPropertyService(client, mapper);
    }

    public Result discard(String pageId, UserConfirmationProvider provider)
            throws IOException, InterruptedException {
        if (pageId == null || !pageId.matches("\\d+"))
            return result(false, "INVALID_ARGUMENT", pageId, null, null, "page_id must contain digits only");
        if (provider == null) throw new IllegalArgumentException("Confirmation provider is required");

        Snapshot initial;
        try {
            initial = load(pageId);
        } catch (DiscardException e) {
            return result(false, e.code, pageId, null, null, e.getMessage());
        }
        if (!"draft".equals(initial.status))
            return result(false, "INVALID_STATUS", pageId, initial.status, initial.version,
                    "Only a managed document in draft status can be discarded");
        if (hasPending(initial.doc.value()))
            return result(false, "PENDING_OPERATION_EXISTS", pageId, initial.status, initial.version,
                    "The draft has an unfinished operation and cannot be discarded");

        boolean workingCopy;
        try {
            properties.get(pageId, UPDATE);
            workingCopy = true;
        } catch (ConfluenceApiException e) {
            if (e.statusCode() != 404) throw e;
            workingCopy = false;
        }

        ConfirmationRequest request = new ConfirmationRequest(
                "discard_document_draft", pageId, initial.title, initial.spaceKey,
                "draft", null, workingCopy
                    ? "Отмена рабочей копии обновления опубликованного документа"
                    : "Отмена нового черновика",
                initial.version, null,
                workingCopy
                    ? List.of("Рабочая копия будет перемещена в корзину Confluence.",
                              "Исходная опубликованная страница останется без изменений.")
                    : List.of("Черновик будет перемещён в корзину Confluence.",
                              "Операцию нельзя будет отменить средствами этого MCP-инструмента."),
                List.of());
        ConfirmationResult confirmation = provider.confirm(request);
        if (!confirmation.isConfirmed())
            return result(false, confirmation.outcome().name(), pageId, "draft", initial.version,
                    "Discard was not confirmed; the page was not changed");

        Snapshot fresh;
        try {
            fresh = load(pageId);
        } catch (DiscardException e) {
            return result(false, "STATE_CHANGED_AFTER_CONFIRMATION", pageId, null, null, e.getMessage());
        }
        if (!"draft".equals(fresh.status) || fresh.version != initial.version
                || fresh.doc.version() != initial.doc.version()
                || fresh.history.version() != initial.history.version()
                || hasPending(fresh.doc.value()))
            return result(false, "STATE_CHANGED_AFTER_CONFIRMATION", pageId, fresh.status, fresh.version,
                    "Draft metadata or page version changed after confirmation; no deletion was attempted");

        String deleteError = null;
        try {
            client.deletePage(pageId);
        } catch (IOException e) {
            // DELETE may have succeeded even if the response was lost. Resolve the
            // outcome with a read; never issue a second DELETE automatically.
            if (!(e instanceof ConfluenceApiException api && api.statusCode() == 404)) {
                deleteError = safe(e);
            }
        }
        try {
            client.getPage(pageId);
            return result(false, deleteError == null ? "DELETE_NOT_VERIFIED" : "DELETE_FAILED",
                    pageId, "draft", initial.version,
                    "The page is still readable after DELETE" + (deleteError == null
                            ? "; inspect it before retrying" : ": " + deleteError));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404)
                return result(true, "OK", pageId, "draft", initial.version, null);
            return result(false, "DELETE_VERIFICATION_FAILED", pageId, "draft", initial.version,
                    "Could not verify deletion: " + safe(e));
        } catch (IOException e) {
            return result(false, "DELETE_VERIFICATION_FAILED", pageId, "draft", initial.version,
                    "Could not verify deletion: " + safe(e));
        }
    }

    private Snapshot load(String pageId) throws IOException, InterruptedException {
        JsonNode page;
        try { page = mapper.readTree(client.getPage(pageId)); }
        catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403)
                throw new DiscardException("PAGE_NOT_FOUND", "The page is unavailable");
            throw e;
        }
        if (!"page".equals(page.path("type").asText()))
            throw new DiscardException("NOT_A_PAGE", "The target is not a Confluence page");
        JsonNode versionNode = page.path("version").path("number");
        if (!versionNode.isIntegralNumber() || !versionNode.canConvertToInt() || versionNode.intValue() < 1)
            throw new IOException("Confluence page has an invalid version number");
        ContentPropertyRecord doc;
        try { doc = properties.get(pageId, DOCUMENT); }
        catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) throw new DiscardException("DOCUMENT_NOT_MANAGED", "The page has no ai-document property");
            throw e;
        }
        try { DocumentMetadataValidator.validate(doc.value()); }
        catch (IOException e) { throw new DiscardException("INVALID_DOCUMENT_METADATA", e.getMessage()); }
        String status = doc.value().path("status").asText();
        ContentPropertyRecord history = properties.get(pageId, HISTORY);
        try { StatusHistoryValidator.validate(history.value(), status); }
        catch (IOException e) { throw new DiscardException("INVALID_STATUS_HISTORY", e.getMessage()); }
        return new Snapshot(page.path("title").asText("Untitled"), page.path("space").path("key").asText("unknown"),
                versionNode.intValue(), status, doc, history);
    }

    private static boolean hasPending(JsonNode n) {
        return present(n, "pendingStatusEvent") || present(n, "pendingPublication") || present(n, "pendingUpdate");
    }
    private static boolean present(JsonNode n, String key) { return n.has(key) && !n.get(key).isNull(); }
    private static String safe(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
    private static Result result(boolean success, String code, String page, String status, Integer version, String message) {
        return new Result(success, code, page, status, version, message);
    }
    public record Result(boolean success, String code, String pageId, String status, Integer pageVersion, String message) { }
    private record Snapshot(String title, String spaceKey, int version, String status,
                            ContentPropertyRecord doc, ContentPropertyRecord history) { }
    private static final class DiscardException extends IOException {
        private static final long serialVersionUID = 1L;
        final String code;
        DiscardException(String code, String message) { super(message); this.code = code; }
    }
}
