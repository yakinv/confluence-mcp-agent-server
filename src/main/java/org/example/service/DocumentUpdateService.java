package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.ContentPropertyRecord;
import org.example.model.DocumentUpdateResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Creates temporary update copies and applies approved content to the permanent published page. */
public final class DocumentUpdateService {
    private static final String DOCUMENT_PROPERTY = DocumentCreationService.DOCUMENT_PROPERTY;
    private static final String HISTORY_PROPERTY = DocumentCreationService.HISTORY_PROPERTY;
    private static final String UPDATE_PROPERTY = "ai-document-update";
    private static final int MAX_TITLE_LENGTH = 255;

    private final ConfluenceGateway client;
    private final ContentPropertyService properties;
    private final ObjectMapper mapper;
    private final String draftsParentId;

    public DocumentUpdateService(ConfluenceGateway client) {
        this(client, System.getenv("CONFLUENCE_DRAFTS_PARENT_ID"), new ObjectMapper());
    }

    public DocumentUpdateService(ConfluenceGateway client, String draftsParentId) {
        this(client, draftsParentId, new ObjectMapper());
    }

    DocumentUpdateService(ConfluenceGateway client, String draftsParentId, ObjectMapper mapper) {
        this.client = client;
        this.properties = new ContentPropertyService(client);
        this.mapper = mapper;
        this.draftsParentId = draftsParentId == null || draftsParentId.isBlank() ? null : draftsParentId.trim();
    }

    /** Creates a draft working copy from the current published page. */
    public DocumentUpdateResult createDocumentUpdate(String sourcePageId, String changeSummary)
            throws IOException, InterruptedException {
        if (!isPageId(sourcePageId)) return result(false, "INVALID_ARGUMENT", sourcePageId, null, null,
                null, null, false, false, "source_page_id must contain digits only", false, Map.of());
        if (changeSummary == null || changeSummary.isBlank() || changeSummary.length() > 4000) {
            return result(false, "INVALID_ARGUMENT", sourcePageId, null, null, null, null, false, false,
                    "change_summary must contain 1-4000 characters", false, Map.of());
        }
        if (draftsParentId == null || !isPageId(draftsParentId)) {
            return result(false, "DRAFTS_PARENT_NOT_CONFIGURED", sourcePageId, null, null, null, null,
                    false, false, "CONFLUENCE_DRAFTS_PARENT_ID is not configured", false, Map.of());
        }

        JsonNode source = readPage(sourcePageId, false, 0);
        if (!"page".equals(source.path("type").asText())) return fail("INVALID_SOURCE_PAGE", sourcePageId, null, "Source must be a Confluence page");
        String spaceKey = source.path("space").path("key").asText("");
        String title = source.path("title").asText("");
        String body = source.path("body").path("storage").path("value").asText(null);
        int sourceVersion = pageVersion(source);
        if (spaceKey.isBlank() || title.isBlank() || body == null) return fail("INVALID_SOURCE_PAGE", sourcePageId, null,
                "Source page response is missing title, space or body.storage");

        ContentPropertyRecord sourceDoc = properties.get(sourcePageId, DOCUMENT_PROPERTY);
        DocumentMetadataValidator.validate(sourceDoc.value());
        if (!"published".equals(sourceDoc.value().path("status").asText())) return fail("INVALID_STATUS", sourcePageId, null,
                "Only a published document can be updated");
        if (hasPending(sourceDoc.value())) return fail("PENDING_OPERATION_EXISTS", sourcePageId, null,
                "The source document has an unfinished operation");

        // Reconcile version-only changes (for example a manual parent move) without
        // accepting untracked title/body edits on the published page.
        int metadataVersion = sourceDoc.value().path("currentPageVersion").asInt(0);
        if (metadataVersion != sourceVersion) {
            JsonNode lastManagedContent = readPage(sourcePageId, true, metadataVersion);
            if (pageVersion(lastManagedContent) != metadataVersion)
                return fail("HISTORICAL_VERSION_MISMATCH", sourcePageId, null,
                        "Confluence did not return the exact historical version recorded in ai-document");
            String managedTitle = lastManagedContent.path("title").asText("");
            String managedBody = lastManagedContent.path("body").path("storage").path("value").asText(null);
            if (!title.equals(managedTitle) || !java.util.Objects.equals(body, managedBody)) {
                return fail("SOURCE_CONTENT_CHANGED", sourcePageId, null,
                        "The published page content differs from the last version recorded in ai-document; review the direct Confluence edit before creating an update copy");
            }
            ObjectNode reconciled = (ObjectNode) sourceDoc.value().deepCopy();
            reconciled.put("currentPageVersion", sourceVersion);
            reconciled.put("updatedAt", Instant.now().toString());
            sourceDoc = properties.update(sourcePageId, sourceDoc, reconciled);
            JsonNode reread = readPage(sourcePageId, false, 0);
            if (pageVersion(reread) != sourceVersion
                    || !title.equals(reread.path("title").asText("") )
                    || !java.util.Objects.equals(body, reread.path("body").path("storage").path("value").asText(null))) {
                return fail("SOURCE_VERSION_CONFLICT", sourcePageId, null,
                        "The source page changed while reconciling its version after a Confluence-only operation");
            }
        }
        ContentPropertyRecord sourceHistory = properties.get(sourcePageId, HISTORY_PROPERTY);
        StatusHistoryValidator.validate(sourceHistory.value(), "published");

        JsonNode draftsParent = readPage(draftsParentId, false, 0);
        if (!"page".equals(draftsParent.path("type").asText())
                || !spaceKey.equals(draftsParent.path("space").path("key").asText())) {
            return fail("INVALID_DRAFTS_PARENT", sourcePageId, null,
                    "Configured drafts parent must be a page in the same Confluence space as the source");
        }

        String updateId = UUID.randomUUID().toString();
        // Confluence requires page titles to be unique within a space. The working
        // copy therefore gets a temporary, deterministic-for-this-operation title.
        // If the user leaves it untouched, publication restores sourceTitle; if the
        // user edits it, the edited title is applied to the permanent page.
        String initialWorkingTitle = workingCopyTitle(title, updateId);
        ObjectNode pagePayload = mapper.createObjectNode();
        pagePayload.put("type", "page");
        pagePayload.put("title", initialWorkingTitle);
        pagePayload.putObject("space").put("key", spaceKey);
        pagePayload.putObject("body").putObject("storage").put("value", body).put("representation", "storage");
        pagePayload.putArray("ancestors").addObject().put("id", draftsParentId);

        JsonNode created = mapper.readTree(client.createPage(mapper.writeValueAsString(pagePayload)));
        String workingId = created.path("id").asText("");
        if (!isPageId(workingId)) return result(false, "WORKING_COPY_CREATION_UNCERTAIN", sourcePageId, null,
                sourceVersion, updateId, null, false, false,
                "Confluence did not return a valid working-copy page ID; inspect the drafts parent before retrying",
                false, Map.of("drafts_parent_page_id", draftsParentId));
        int workingVersion = pageVersion(created);
        if (workingVersion < 1) return result(false, "WORKING_COPY_PARTIAL_FAILURE", sourcePageId, workingId,
                null, updateId, null, false, false, "Working copy was created but its version is unavailable", false, Map.of());

        String now = Instant.now().toString();
        String eventId = UUID.randomUUID().toString();
        ObjectNode initialEvent = statusEvent(eventId, now, null, "draft", "ai", workingVersion, null);
        ObjectNode workingDoc = mapper.createObjectNode();
        workingDoc.put("schemaVersion", 1);
        workingDoc.put("documentType", sourceDoc.value().path("documentType").asText());
        workingDoc.put("status", "draft");
        workingDoc.put("templatePageId", sourceDoc.value().path("templatePageId").asText());
        workingDoc.put("templatePageVersion", sourceDoc.value().path("templatePageVersion").asInt());
        workingDoc.put("currentPageVersion", workingVersion);
        workingDoc.put("createdAt", now);
        workingDoc.put("updatedAt", now);
        workingDoc.set("pendingStatusEvent", initialEvent);
        String failedStep = "create_ai_document_property";
        try {
            properties.create(workingId, DOCUMENT_PROPERTY, workingDoc);
            ObjectNode historyValue = mapper.createObjectNode();
            historyValue.put("schemaVersion", 1);
            historyValue.putArray("events").add(initialEvent.deepCopy());
            failedStep = "create_status_history";
            properties.create(workingId, HISTORY_PROPERTY, historyValue);

            ObjectNode updateValue = mapper.createObjectNode();
            updateValue.put("schemaVersion", 1);
            updateValue.put("updateId", updateId);
            updateValue.put("sourcePageId", sourcePageId);
            updateValue.put("sourcePageVersion", sourceVersion);
            updateValue.put("sourceTitle", title);
            updateValue.put("workingCopyInitialTitle", initialWorkingTitle);
            updateValue.put("sourceContentSha256", sha256(body));
            updateValue.put("changeSummary", changeSummary.trim());
            updateValue.put("createdAt", now);
            failedStep = "create_update_metadata";
            properties.create(workingId, UPDATE_PROPERTY, updateValue);

            // The normal status workflow expects the initial pending event to be recorded in history.
            ContentPropertyRecord currentDoc = properties.get(workingId, DOCUMENT_PROPERTY);
            ObjectNode cleared = (ObjectNode) currentDoc.value().deepCopy();
            cleared.remove("pendingStatusEvent");
            failedStep = "clear_initial_status_event";
            properties.update(workingId, currentDoc, cleared);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return result(false, "WORKING_COPY_PARTIAL_FAILURE", sourcePageId, workingId, workingVersion,
                    updateId, null, false, false,
                    "The working page exists but its metadata initialization did not complete; retain it for inspection",
                    false, Map.of("failed_step", failedStep, "error_type", e.getClass().getSimpleName(),
                            "working_copy_retained", true));
        }

        return result(true, "OK", sourcePageId, workingId, workingVersion, updateId, null,
                false, false, null, false, Map.of("source_page_version", sourceVersion,
                        "change_summary", changeSummary.trim(), "drafts_parent_page_id", draftsParentId));
    }

    /** Applies an approved working copy to its original page, verifies it, then trashes the copy. */
    public DocumentUpdateResult publishDocumentUpdate(String workingPageId, UserConfirmationProvider provider)
            throws IOException, InterruptedException {
        if (!isPageId(workingPageId)) return result(false, "INVALID_ARGUMENT", null, workingPageId,
                null, null, null, false, false, "working_page_id must contain digits only", false, Map.of());
        if (provider == null) throw new IllegalArgumentException("Confirmation provider is required");

        WorkingState working;
        try {
            working = loadWorking(workingPageId);
        } catch (UpdateNotReady e) {
            return result(false, e.code, e.sourceId, workingPageId, null, e.updateId, null,
                    false, false, e.getMessage(), false, Map.of());
        }
        if (!"approved".equals(working.status)) return result(false, "INVALID_STATUS", working.sourceId,
                workingPageId, working.pageVersion, working.updateId, null, false, false,
                "Working copy must be approved before it can be applied", false, Map.of());
        if (hasPending(working.doc.value())) return result(false, "PENDING_OPERATION_EXISTS", working.sourceId,
                workingPageId, working.pageVersion, working.updateId, null, false, false,
                "Working copy has an unfinished operation", false, Map.of());

        SourceState source;
        try {
            source = loadSource(working.sourceId);
        } catch (UpdateNotReady e) {
            return result(false, e.code, working.sourceId, workingPageId, null, working.updateId, null,
                    false, false, e.getMessage(), false, Map.of());
        }
        String conflict = checkBaseline(working, source);
        if (conflict != null) return result(false, "SOURCE_CONTENT_CHANGED", source.id, workingPageId,
                source.version, working.updateId, null, false, false, conflict, false,
                Map.of("baseline_page_version", working.sourceVersion, "actual_page_version", source.version));
        if (source.version == Integer.MAX_VALUE) return result(false, "PAGE_VERSION_OVERFLOW", source.id,
                workingPageId, source.version, working.updateId, null, false, false,
                "Source page version cannot be incremented", false, Map.of());

        if (!working.spaceKey.equals(source.spaceKey)) return result(false, "SOURCE_SPACE_CHANGED", source.id,
                workingPageId, source.version, working.updateId, null, false, false,
                "The source page is no longer in the same Confluence space as its working copy", false, Map.of());
        WorkingState confirmedWorking = working;
        ConfirmationRequest request = new ConfirmationRequest(
                "publish_document_update", source.id, source.title, source.spaceKey, "published", "published",
                working.changeSummary, source.version, null,
                List.of("Заголовок и содержимое опубликованной страницы будут заменены утверждённой рабочей копией.",
                        "ID, URL, пространство и текущий родитель основной страницы сохраняются.",
                        "Если технический заголовок рабочей копии не менялся, исходный заголовок будет сохранён; изменённый заголовок будет применён.",
                        "После проверки успешного обновления рабочая копия будет перемещена в корзину Confluence."),
                List.of());
        ConfirmationResult confirmation = provider.confirm(request);
        if (!confirmation.isConfirmed()) return result(false, confirmation.outcome().name(), source.id,
                workingPageId, source.version, working.updateId, confirmation.outcome().name(), false, false,
                "Applying the update was not confirmed; no Confluence content was changed", false, Map.of());

        // Re-read after confirmation. A parent-only move is allowed because the old content snapshot is compared.
        try {
            working = loadWorking(workingPageId);
            source = loadSource(working.sourceId);
        } catch (UpdateNotReady e) {
            return result(false, "STATE_CHANGED_AFTER_CONFIRMATION", working.sourceId, workingPageId,
                    null, working.updateId, "CONFIRMED", false, false, e.getMessage(), false, Map.of());
        }
        conflict = checkBaseline(working, source);
        boolean workingChanged = !confirmedWorking.updateId.equals(working.updateId)
                || !confirmedWorking.sourceId.equals(working.sourceId)
                || confirmedWorking.sourceVersion != working.sourceVersion
                || confirmedWorking.pageVersion != working.pageVersion
                || !confirmedWorking.title.equals(working.title)
                || !java.util.Objects.equals(confirmedWorking.body, working.body)
                || !confirmedWorking.changeSummary.equals(working.changeSummary);
        if (conflict != null || workingChanged || !"approved".equals(working.status)
                || hasPending(working.doc.value()) || !working.spaceKey.equals(source.spaceKey)) {
            return result(false, "STATE_CHANGED_AFTER_CONFIRMATION", source.id, workingPageId, source.version,
                    working.updateId, "CONFIRMED", false, false,
                    conflict != null ? conflict : (workingChanged
                            ? "Working-copy identity or content changed after confirmation"
                            : "Working-copy or source state changed after confirmation"), false, Map.of());
        }
        if (hasPending(source.doc.value())) return result(false, "PENDING_OPERATION_EXISTS", source.id,
                workingPageId, source.version, working.updateId, "CONFIRMED", false, false,
                "Source page acquired another pending operation", false, Map.of());

        String operationId = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String now = Instant.now().toString();
        ObjectNode pendingDoc = (ObjectNode) source.doc.value().deepCopy();
        ObjectNode pending = pendingDoc.putObject("pendingUpdate");
        pending.put("operationId", operationId);
        pending.put("eventId", eventId);
        pending.put("workingPageId", workingPageId);
        pending.put("updateId", working.updateId);
        pending.put("sourcePageVersion", source.version);
        pending.put("stage", "prepared");
        pending.put("startedAt", now);
        boolean reserved = false;
        try {
            properties.update(source.id, source.doc, pendingDoc);
            reserved = true;
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 409) return result(false, "CONFLICT_409", source.id,
                    workingPageId, source.version, working.updateId, "CONFIRMED", false, false,
                    "The source metadata changed before the update reservation; no page PUT was attempted", false, Map.of());
            // Resolve an indeterminate Content Property response by checking operation ownership.
            try {
                ContentPropertyRecord reread = properties.get(source.id, DOCUMENT_PROPERTY);
                reserved = owns(reread.value().get("pendingUpdate"), operationId, eventId);
                if (!reserved) return result(false, "UPDATE_RESERVATION_FAILED", source.id, workingPageId,
                        source.version, working.updateId, "CONFIRMED", false, false,
                        "The update reservation was not found after the failed write; no page PUT was attempted", false, Map.of());
            } catch (Exception verificationError) {
                if (verificationError instanceof InterruptedException) Thread.currentThread().interrupt();
                return result(false, "PARTIAL_FAILURE", source.id, workingPageId, source.version,
                        working.updateId, "CONFIRMED", false, false,
                        "The update reservation outcome is unknown; no page PUT was attempted and the working copy was retained",
                        false, Map.of("operation_id", operationId, "event_id", eventId, "failed_step", "reserve_source"));
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            try {
                ContentPropertyRecord reread = properties.get(source.id, DOCUMENT_PROPERTY);
                reserved = owns(reread.value().get("pendingUpdate"), operationId, eventId);
                if (!reserved) return result(false, "UPDATE_RESERVATION_FAILED", source.id, workingPageId,
                        source.version, working.updateId, "CONFIRMED", false, false,
                        "The update reservation was not found after the failed write; no page PUT was attempted", false, Map.of());
            } catch (Exception verificationError) {
                if (verificationError instanceof InterruptedException) Thread.currentThread().interrupt();
                return result(false, "PARTIAL_FAILURE", source.id, workingPageId, source.version,
                        working.updateId, "CONFIRMED", false, false,
                        "The update reservation outcome is unknown; no page PUT was attempted and the working copy was retained",
                        false, Map.of("operation_id", operationId, "event_id", eventId, "failed_step", "reserve_source"));
            }
        }
        if (!reserved) return result(false, "UPDATE_RESERVATION_FAILED", source.id, workingPageId,
                source.version, working.updateId, "CONFIRMED", false, false,
                "Could not reserve source page; no page PUT was attempted", false, Map.of());

        String publishedTitle = working.title.equals(working.initialWorkingTitle)
                ? working.sourceTitle : working.title;
        int nextVersion = source.version + 1;
        ObjectNode pagePayload = mapper.createObjectNode();
        pagePayload.put("id", source.id);
        pagePayload.put("type", "page");
        pagePayload.put("title", publishedTitle);
        pagePayload.putObject("space").put("key", source.spaceKey);
        pagePayload.putObject("body").putObject("storage").put("value", working.body)
                .put("representation", "storage");
        pagePayload.putObject("version").put("number", nextVersion);
        // Intentionally omit ancestors: a user-managed parent move must be preserved.
        try {
            client.updatePage(source.id, mapper.writeValueAsString(pagePayload));
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            if (e instanceof ConfluenceApiException api && api.statusCode() == 409) {
                boolean cleared = clearOwnedPending(source.id, operationId, eventId);
                return result(false, cleared ? "SOURCE_VERSION_CONFLICT" : "PARTIAL_FAILURE", source.id,
                        workingPageId, source.version, working.updateId, "CONFIRMED", false, false,
                        cleared ? "The source page changed during the update request; no retry was attempted"
                                : "The source page changed and the pending marker could not be safely cleared",
                        false, Map.of("operation_id", operationId, "event_id", eventId, "failed_step", "update_source_page"));
            }
            return result(false, "PARTIAL_FAILURE", source.id, workingPageId, source.version,
                    working.updateId, "CONFIRMED", false, false,
                    "The page update outcome may be uncertain. Pending marker and working copy were preserved; do not retry blindly.",
                    false, Map.of("operation_id", operationId, "event_id", eventId, "failed_step", "update_source_page"));
        }

        JsonNode verified = readPage(source.id, false, 0);
        if (pageVersion(verified) != nextVersion || !publishedTitle.equals(verified.path("title").asText())
                || !working.body.equals(verified.path("body").path("storage").path("value").asText(null))) {
            return result(false, "PARTIAL_FAILURE", source.id, workingPageId, pageVersion(verified),
                    working.updateId, "CONFIRMED", false, false,
                    "Source page update could not be independently verified; pending marker and working copy were preserved",
                    false, Map.of("operation_id", operationId, "event_id", eventId, "failed_step", "verify_source_page"));
        }

        try {
            ObjectNode event = statusEvent(eventId, now, "published", "published", "user-confirmed", nextVersion,
                    working.changeSummary);
            event.put("eventType", "content_update");
            event.put("updateId", working.updateId);
            event.put("workingPageId", workingPageId);
            event.put("previousPageVersion", source.version);
            appendHistory(source.id, event);

            ContentPropertyRecord currentDoc = properties.get(source.id, DOCUMENT_PROPERTY);
            JsonNode currentPending = currentDoc.value().get("pendingUpdate");
            if (!owns(currentPending, operationId, eventId)) return result(false, "PARTIAL_FAILURE", source.id,
                    workingPageId, nextVersion, working.updateId, "CONFIRMED", true, false,
                    "The source page was updated, but its pending marker ownership changed; working copy retained",
                    false, Map.of("operation_id", operationId, "event_id", eventId));
            ObjectNode finalDoc = (ObjectNode) currentDoc.value().deepCopy();
            finalDoc.put("currentPageVersion", nextVersion);
            finalDoc.put("approvedPageVersion", nextVersion);
            finalDoc.put("approvedAt", now);
            finalDoc.put("updatedAt", now);
            finalDoc.remove("pendingUpdate");
            properties.update(source.id, currentDoc, finalDoc);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return result(false, "PARTIAL_FAILURE", source.id, workingPageId, nextVersion, working.updateId,
                    "CONFIRMED", true, false,
                    "The source page content was updated and verified, but audit metadata finalization failed; pending marker and working copy were preserved",
                    false, Map.of("operation_id", operationId, "event_id", eventId,
                            "failed_step", "finalize_source_metadata", "error_type", e.getClass().getSimpleName()));
        }

        try {
            client.deletePage(workingPageId);
            try {
                client.getPage(workingPageId);
                return result(false, "APPLIED_CLEANUP_FAILED", source.id, workingPageId, nextVersion,
                        working.updateId, "CONFIRMED", true, false,
                        "The main page was updated, but the working copy is still readable after DELETE; it was retained for inspection",
                        false, Map.of("operation_id", operationId, "event_id", eventId,
                                "working_copy_retained", true, "cleanup_error", "DELETE_NOT_VERIFIED"));
            } catch (ConfluenceApiException e) {
                if (e.statusCode() != 404) throw e;
            }
            return result(true, "OK", source.id, workingPageId, nextVersion, working.updateId,
                    "CONFIRMED", true, true, null, false,
                    Map.of("operation_id", operationId, "event_id", eventId,
                            "working_copy_disposition", "trashed", "delete_verified_by_get_404", true,
                            "parent_preserved", true));
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return result(false, "APPLIED_CLEANUP_FAILED", source.id, workingPageId, nextVersion,
                    working.updateId, "CONFIRMED", true, false,
                    "The main page was updated and verified, but moving the working copy to the Confluence trash could not be independently verified",
                    false, Map.of("operation_id", operationId, "event_id", eventId,
                            "working_copy_retained_or_disposition_unknown", true, "cleanup_error", e.getClass().getSimpleName()));
        }
    }

    private WorkingState loadWorking(String pageId) throws IOException, InterruptedException {
        JsonNode page = readPage(pageId, false, 0);
        if (!"page".equals(page.path("type").asText()))
            throw new UpdateNotReady("INVALID_WORKING_PAGE", "Working copy must be a Confluence page");
        int version = pageVersion(page);
        ContentPropertyRecord doc = properties.get(pageId, DOCUMENT_PROPERTY);
        DocumentMetadataValidator.validate(doc.value());
        ContentPropertyRecord workingHistory = properties.get(pageId, HISTORY_PROPERTY);
        StatusHistoryValidator.validate(workingHistory.value(), doc.value().path("status").asText());
        ContentPropertyRecord update = properties.get(pageId, UPDATE_PROPERTY);
        JsonNode value = update.value();
        if (value.path("schemaVersion").asInt() != 1 || !isPageId(value.path("sourcePageId").asText())
                || !isUuid(value.path("updateId").asText()) || value.path("sourcePageVersion").asInt(0) < 1
                || value.path("sourceTitle").asText("").isBlank()
                || !value.path("sourceContentSha256").asText("").matches("[0-9a-f]{64}")
                || value.path("changeSummary").asText("").isBlank()) {
            throw new UpdateNotReady("INVALID_UPDATE_METADATA", "Working-copy ai-document-update metadata is invalid");
        }
        if (version != doc.value().path("currentPageVersion").asInt(-1)) {
            throw new UpdateNotReady("VERSION_MISMATCH", "Working-copy page version does not match its ai-document metadata");
        }
        if (page.path("title").asText("").isBlank() || page.path("title").asText().length() > MAX_TITLE_LENGTH
                || page.path("body").path("storage").path("value").isMissingNode()
                || page.path("body").path("storage").path("value").isNull()) {
            throw new UpdateNotReady("INVALID_WORKING_PAGE", "Working copy has an invalid title or missing body.storage");
        }
        return new WorkingState(pageId, value.path("sourcePageId").asText(), value.path("sourcePageVersion").asInt(),
                value.path("sourceTitle").asText(""), value.path("sourceContentSha256").asText(),
                value.path("changeSummary").asText(""), value.path("updateId").asText(),
                value.path("workingCopyInitialTitle").asText(value.path("sourceTitle").asText("")),
                page.path("title").asText(""),
                page.path("body").path("storage").path("value").asText(null), version,
                page.path("space").path("key").asText(""), doc.value().path("status").asText(), doc);
    }

    private SourceState loadSource(String pageId) throws IOException, InterruptedException {
        JsonNode page = readPage(pageId, false, 0);
        if (!"page".equals(page.path("type").asText())) throw new UpdateNotReady("INVALID_SOURCE_PAGE", "Source is not a page");
        ContentPropertyRecord doc = properties.get(pageId, DOCUMENT_PROPERTY);
        DocumentMetadataValidator.validate(doc.value());
        if (!"published".equals(doc.value().path("status").asText())) throw new UpdateNotReady("INVALID_STATUS", "Source document is no longer published");
        ContentPropertyRecord history = properties.get(pageId, HISTORY_PROPERTY);
        StatusHistoryValidator.validate(history.value(), "published");
        return new SourceState(pageId, page.path("title").asText(""), page.path("space").path("key").asText(""),
                pageVersion(page), page.path("body").path("storage").path("value").asText(null), doc);
    }

    private String checkBaseline(WorkingState working, SourceState source) throws IOException, InterruptedException {
        if (hasPending(source.doc.value())) return "Source page has an unfinished operation";
        JsonNode historical = readPage(source.id, true, working.sourceVersion);
        if (pageVersion(historical) != working.sourceVersion)
            return "Confluence did not return the exact historical source version captured by the working copy";
        String historicalTitle = historical.path("title").asText("");
        String historicalBody = historical.path("body").path("storage").path("value").asText(null);
        if (!working.sourceTitle.equals(historicalTitle)
                || !working.sourceHash.equals(sha256(historicalBody == null ? "" : historicalBody))) {
            return "The captured historical version no longer matches the update baseline; the working copy cannot be trusted";
        }
        if (!historicalTitle.equals(source.title) || !java.util.Objects.equals(historicalBody, source.body)) {
            return "The published page title or content changed after the working copy was created; prepare a new update from the latest page";
        }
        return null;
    }

    private boolean clearOwnedPending(String pageId, String operationId, String eventId) {
        try {
            ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
            if (!owns(current.value().get("pendingUpdate"), operationId, eventId)) return false;
            ObjectNode cleared = (ObjectNode) current.value().deepCopy();
            cleared.remove("pendingUpdate");
            properties.update(pageId, current, cleared);
            return true;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    private void appendHistory(String pageId, ObjectNode event) throws IOException, InterruptedException {
        ContentPropertyRecord history = properties.get(pageId, HISTORY_PROPERTY);
        StatusHistoryValidator.validate(history.value(), "published");
        ObjectNode value = (ObjectNode) history.value().deepCopy();
        ArrayNode events = (ArrayNode) value.get("events");
        for (JsonNode existing : events) if (event.path("eventId").asText().equals(existing.path("eventId").asText())) return;
        events.add(event);
        properties.update(pageId, history, value);
    }

    private JsonNode readPage(String id, boolean historical, int version) throws IOException, InterruptedException {
        try {
            return mapper.readTree(historical ? client.getPageVersion(id, version) : client.getPage(id));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) throw new UpdateNotReady("PAGE_NOT_FOUND", "The requested Confluence page or version is unavailable");
            throw e;
        }
    }

    private int pageVersion(JsonNode page) throws IOException {
        JsonNode node = page.path("version").path("number");
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 1) throw new IOException("Confluence page response has an invalid version number");
        return node.intValue();
    }

    private static ObjectNode statusEvent(String id, String time, String from, String to, String actor,
                                          int version, String reason) {
        ObjectNode event = new ObjectMapper().createObjectNode();
        event.put("eventId", id); event.put("timestamp", time);
        if (from == null) event.putNull("fromStatus"); else event.put("fromStatus", from);
        event.put("toStatus", to); event.put("actorType", actor); event.put("pageVersion", version);
        if (reason != null) event.put("reason", reason);
        return event;
    }

    private static boolean hasPending(JsonNode doc) {
        return present(doc, "pendingStatusEvent") || present(doc, "pendingPublication") || present(doc, "pendingUpdate");
    }
    private static boolean present(JsonNode node, String field) { return node.has(field) && !node.get(field).isNull(); }
    private static boolean owns(JsonNode pending, String operation, String event) {
        return pending != null && pending.isObject() && operation.equals(pending.path("operationId").asText())
                && event.equals(pending.path("eventId").asText());
    }
    private static String sha256(String value) throws IOException {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IOException("Could not calculate content fingerprint", e); }
    }
    private static String workingCopyTitle(String sourceTitle, String updateId) {
        String marker = " [update " + updateId.substring(0, 8) + "]";
        int maxBaseLength = MAX_TITLE_LENGTH - marker.length();
        String base = sourceTitle.length() <= maxBaseLength
                ? sourceTitle : sourceTitle.substring(0, maxBaseLength);
        return base + marker;
    }

    private static boolean isPageId(String value) { return value != null && value.matches("\\d+"); }
    private static boolean isUuid(String value) { try { return UUID.fromString(value).toString().equals(value); } catch (Exception e) { return false; } }

    private static DocumentUpdateResult fail(String code, String source, String working, String message) {
        return result(false, code, source, working, null, null, null, false, false, message, false, Map.of());
    }
    private static DocumentUpdateResult result(boolean success, String code, String source, String working,
            Integer version, String update, String confirmation, boolean applied, boolean deleted,
            String message, boolean retryable, Map<String, Object> details) {
        return new DocumentUpdateResult(success, code, source, working, version, update, confirmation,
                applied, deleted, message, retryable, details);
    }

    private record WorkingState(String pageId, String sourceId, int sourceVersion, String sourceTitle,
            String sourceHash, String changeSummary, String updateId, String initialWorkingTitle,
            String title, String body,
            int pageVersion, String spaceKey, String status, ContentPropertyRecord doc) { }
    private record SourceState(String id, String title, String spaceKey, int version, String body,
            ContentPropertyRecord doc) { }
    private static final class UpdateNotReady extends IOException {
        private static final long serialVersionUID = 1L;
        final String code;
        final String sourceId;
        final String updateId;
        UpdateNotReady(String code, String message) { this(code, message, null, null); }
        UpdateNotReady(String code, String message, String sourceId, String updateId) { super(message); this.code=code; this.sourceId=sourceId; this.updateId=updateId; }
    }
}
