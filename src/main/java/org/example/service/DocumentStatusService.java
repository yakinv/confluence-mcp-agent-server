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
import org.example.model.UpdateDocumentStatusResult;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Performs managed-document status transitions ({@code update_document_status}).
 *
 * <p>Implements the protocol of design sections 10.1–10.4:
 * <ol>
 *   <li>read the page and {@code ai-document}; check the preconditions (10.2);</li>
 *   <li>for transitions that require a trusted confirmation, request it via the
 *       supplied {@link UserConfirmationProvider}; any non-CONFIRMED outcome stops
 *       the operation without writes;</li>
 *   <li>only after CONFIRMED, re-read the page and {@code ai-document} and re-check
 *       version/status/pending; a mismatch yields {@code STATE_CHANGED_AFTER_CONFIRMATION};</li>
 *   <li>write the transition with the existing Content Property CAS mechanism:
 *       update {@code ai-document} (new status, {@code updatedAt}, and for
 *       review→approved {@code approvedPageVersion}/{@code approvedAt}), set
 *       {@code pendingStatusEvent}; append the history event (idempotent by
 *       {@code eventId}); clear {@code pendingStatusEvent}.</li>
 * </ol>
 *
 * <p>HTTP 409 on any write is reported as {@code CONFLICT_409} without automatic
 * retry and without unconditional overwrite. A failure after the metadata write but
 * before the history/clear steps is reported as {@code PARTIAL_FAILURE} with the
 * {@code eventId} and the list of completed steps; the document stays blocked by the
 * pending marker and is resolved manually (specification section 7).
 *
 * <p>The transition rules themselves live in {@link StatusTransitionPolicy}; this
 * service only orchestrates the read/confirm/write protocol around it.
 */
public final class DocumentStatusService {

    public static final String DOCUMENT_PROPERTY = "ai-document";
    public static final String HISTORY_PROPERTY = "ai-document-status-history";

    private static final String OPERATION_TYPE = "update_document_status";

    private final ConfluenceGateway client;
    private final ContentPropertyService properties;
    private final ObjectMapper mapper;

    public DocumentStatusService(ConfluenceGateway client) {
        this(client, new ObjectMapper());
    }

    DocumentStatusService(ConfluenceGateway client, ObjectMapper mapper) {
        this.client = client;
        this.properties = new ContentPropertyService(client, mapper);
        this.mapper = mapper;
    }

    /**
     * Executes a status transition on the given managed document.
     *
     * @param pageId      Confluence page ID of the document
     * @param targetStatus requested target status (draft/review/approved/rejected)
     * @param reason       reason for the transition, or null
     * @param provider     confirmation provider bound to the current exchange
     * @return a typed result with the outcome code and diagnostics; never null
     */
    public UpdateDocumentStatusResult updateDocumentStatus(
            String pageId, String targetStatus, String reason, UserConfirmationProvider provider)
            throws IOException, InterruptedException {
        if (provider == null) {
            throw new IllegalArgumentException("Confirmation provider must not be null");
        }
        if (pageId == null || pageId.isBlank()) {
            return fail("INVALID_TRANSITION", pageId, null, targetStatus, null,
                    "page_id must not be blank", false);
        }

        // 1. Validate the target status (published is unreachable here).
        if (targetStatus == null || !StatusTransitionPolicy.KNOWN_STATUSES.contains(targetStatus)) {
            return fail("INVALID_TRANSITION", pageId, null, targetStatus, null,
                    "target_status must be one of: draft, review, approved, rejected", false);
        }
        if ("published".equals(targetStatus)) {
            return fail("INVALID_TRANSITION", pageId, null, targetStatus, null,
                    "published is unreachable via update_document_status; use publish_document", false);
        }

        // 2. Read the page and ai-document.
        DocumentState state;
        try {
            state = loadState(pageId);
        } catch (DocumentNotReadyException e) {
            return fail(e.code(), pageId, null, targetStatus, null, e.getMessage(), false);
        }

        String currentStatus = state.currentStatus();
        StatusTransitionPolicy.Rule rule = StatusTransitionPolicy.evaluate(currentStatus, targetStatus);

        // 3. Check the preconditions (design 10.2).
        if (!rule.isAllowed()) {
            return fail("INVALID_TRANSITION", pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    "transition " + currentStatus + " -> " + targetStatus + " is not permitted", false);
        }
        if (rule.reasonRequired() && (reason == null || reason.isBlank())) {
            return fail("REASON_REQUIRED", pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    "reason is required for transition " + currentStatus + " -> " + targetStatus, false);
        }
        if (state.hasPending()) {
            return fail("PENDING_OPERATION_EXISTS", pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    "an unfinished pending operation exists on the document", false);
        }
        if (state.actualPageVersion() != state.currentPageVersion()) {
            return fail("VERSION_MISMATCH", pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    "actual page version " + state.actualPageVersion()
                            + " does not match currentPageVersion " + state.currentPageVersion(), false);
        }

        // 4. Request confirmation only for transitions that require it.
        String confirmationOutcome = null;
        if (rule.requiresConfirmation()) {
            int originalPageVersion = state.actualPageVersion();
            ConfirmationResult result = provider.confirm(buildRequest(state, targetStatus, reason));
            confirmationOutcome = result.outcome().name();
            if (!result.isConfirmed()) {
                return fail(result.outcome().name(), pageId, currentStatus, targetStatus,
                        state.actualPageVersion(),
                        "confirmation outcome: " + result.outcome().name(), false,
                        confirmationOutcome);
            }

            // 5. Re-read and re-check after CONFIRMED (design 10.3 step 3).
            DocumentState fresh;
            try {
                fresh = loadState(pageId);
            } catch (DocumentNotReadyException e) {
                return fail("STATE_CHANGED_AFTER_CONFIRMATION", pageId, currentStatus, targetStatus,
                        state.actualPageVersion(), e.getMessage(), false, confirmationOutcome);
            }
            if (!stillConsistent(fresh, currentStatus, targetStatus, originalPageVersion)) {
                return fail("STATE_CHANGED_AFTER_CONFIRMATION", pageId, currentStatus, targetStatus,
                        fresh.actualPageVersion(), "document state changed after confirmation", false,
                        confirmationOutcome);
            }
            state = fresh;
        }

        // 6. Build the history event.
        String now = Instant.now().toString();
        String eventId = UUID.randomUUID().toString();
        ObjectNode event = buildEvent(eventId, now, currentStatus, targetStatus,
                rule.actorType(), state.actualPageVersion(), reason);

        // 7. CAS writes (design 10.3 steps 5–7).
        List<String> completedSteps = new ArrayList<>();

        // Step 5: update ai-document (new status + updatedAt + pendingStatusEvent).
        ObjectNode newDoc = (ObjectNode) state.documentProperty().value().deepCopy();
        newDoc.put("status", targetStatus);
        newDoc.put("updatedAt", now);
        if ("review".equals(currentStatus) && "approved".equals(targetStatus)) {
            newDoc.put("approvedPageVersion", state.actualPageVersion());
            newDoc.put("approvedAt", now);
        }
        newDoc.set("pendingStatusEvent", event.deepCopy());
        try {
            properties.update(pageId, state.documentProperty(), newDoc);
            completedSteps.add("update_ai_document");
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 409) {
                return conflict(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                        eventId, completedSteps, confirmationOutcome);
            }
            return partial(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    eventId, completedSteps, confirmationOutcome, e);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return partial(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    eventId, completedSteps, confirmationOutcome, e);
        }

        // Step 6: append the history event (create the property if absent).
        try {
            appendHistoryEvent(pageId, event, eventId, currentStatus);
            completedSteps.add("append_history_event");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (e instanceof ConfluenceApiException api && api.statusCode() == 409) {
                return conflict(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                        eventId, completedSteps, confirmationOutcome);
            }
            return partial(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    eventId, completedSteps, confirmationOutcome, e);
        }

        // Step 7: clear pendingStatusEvent (verify ownership before removing).
        try {
            ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
            JsonNode pending = current.value().get("pendingStatusEvent");
            if (pending == null || !pending.isObject()
                    || !eventId.equals(pending.path("eventId").asText())) {
                return partial(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                        eventId, completedSteps, confirmationOutcome,
                        new IOException("pendingStatusEvent does not belong to this operation; "
                                + "foreign marker preserved"));
            }
            ObjectNode cleared = (ObjectNode) current.value().deepCopy();
            cleared.remove("pendingStatusEvent");
            properties.update(pageId, current, cleared);
            completedSteps.add("clear_pending_status_event");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (e instanceof ConfluenceApiException api && api.statusCode() == 409) {
                return conflict(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                        eventId, completedSteps, confirmationOutcome);
            }
            return partial(pageId, currentStatus, targetStatus, state.actualPageVersion(),
                    eventId, completedSteps, confirmationOutcome, e);
        }

        return new UpdateDocumentStatusResult(
                true, "OK", pageId, currentStatus, targetStatus, state.actualPageVersion(),
                eventId, confirmationOutcome, completedSteps, null, false, null);
    }

    /** Reads the page and its {@code ai-document} property into a validated state. */
    private DocumentState loadState(String pageId) throws IOException, InterruptedException {
        JsonNode page;
        try {
            page = mapper.readTree(client.getPage(pageId));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) {
                throw new DocumentNotReadyException("PAGE_NOT_FOUND", "The page is unavailable");
            }
            throw e;
        }
        if (page == null || !page.isObject()) {
            throw new IOException("Confluence returned an invalid page response");
        }
        int actualPageVersion;
        try {
            actualPageVersion = requiredPageVersion(page);
        } catch (IOException e) {
            throw new DocumentNotReadyException("INVALID_PAGE_VERSION", e.getMessage());
        }
        String pageTitle = page.path("title").asText("");
        String spaceKey = page.path("space").path("key").asText("");

        ContentPropertyRecord doc;
        try {
            doc = properties.get(pageId, DOCUMENT_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                throw new DocumentNotReadyException("DOCUMENT_NOT_MANAGED",
                        "The page has no ai-document property");
            }
            throw e;
        }

        JsonNode value = doc.value();
        try {
            DocumentMetadataValidator.validate(value);
        } catch (IOException e) {
            throw new DocumentNotReadyException("INVALID_DOCUMENT_METADATA",
                    "The ai-document property does not match the expected contract: " + e.getMessage());
        }

        String currentStatus = value.get("status").asText();
        int currentPageVersion = value.get("currentPageVersion").asInt();
        boolean hasPending = (value.has("pendingStatusEvent") && !value.get("pendingStatusEvent").isNull())
                || (value.has("pendingPublication") && !value.get("pendingPublication").isNull())
                || (value.has("pendingUpdate") && !value.get("pendingUpdate").isNull());

        return new DocumentState(pageId, pageTitle, spaceKey, actualPageVersion,
                doc, currentStatus, currentPageVersion, hasPending);
    }

    /** Re-checks the preconditions against a freshly read state after CONFIRMED. */
    private boolean stillConsistent(DocumentState fresh, String expectedFromStatus, String targetStatus,
                                    int originalPageVersion) {
        if (!expectedFromStatus.equals(fresh.currentStatus())) {
            return false;
        }
        if (fresh.hasPending()) {
            return false;
        }
        if (fresh.actualPageVersion() != originalPageVersion) {
            return false;
        }
        if (fresh.actualPageVersion() != fresh.currentPageVersion()) {
            return false;
        }
        return StatusTransitionPolicy.evaluate(fresh.currentStatus(), targetStatus).isAllowed();
    }

    /** Appends the event to the history property, creating it if absent (idempotent by eventId). */
    private void appendHistoryEvent(String pageId, ObjectNode event, String eventId, String currentStatus)
            throws IOException, InterruptedException {
        ContentPropertyRecord history;
        try {
            history = properties.get(pageId, HISTORY_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                ObjectNode historyValue = mapper.createObjectNode();
                historyValue.put("schemaVersion", 1);
                ArrayNode events = historyValue.putArray("events");
                events.add(event.deepCopy());
                properties.create(pageId, HISTORY_PROPERTY, historyValue);
                return;
            }
            throw e;
        }

        StatusHistoryValidator.validate(history.value(), currentStatus);
        JsonNode existing = history.value().get("events");
        for (JsonNode existingEvent : existing) {
            if (eventId.equals(existingEvent.path("eventId").asText())) {
                if (!event.equals(existingEvent)) {
                    throw new IOException("Status history already contains eventId " + eventId
                            + " with different event content");
                }
                return; // identical event already recorded — idempotent
            }
        }

        ObjectNode newHistory = (ObjectNode) history.value().deepCopy();
        ArrayNode events = (ArrayNode) newHistory.get("events");
        events.add(event.deepCopy());
        properties.update(pageId, history, newHistory);
    }

    private ConfirmationRequest buildRequest(DocumentState state, String targetStatus, String reason) {
        String title = state.pageTitle().isBlank() ? state.pageId() : state.pageTitle();
        String space = state.spaceKey().isBlank() ? "unknown" : state.spaceKey();
        List<String> consequences = switch (targetStatus) {
            case "approved" -> List.of(
                    "Будет утверждена именно версия страницы " + state.actualPageVersion() + ".",
                    "После утверждения документ нельзя будет редактировать через update_page.");
            case "rejected" -> List.of(
                    "Документ получит окончательный статус rejected.",
                    "Переходы из rejected в другие статусы не поддерживаются.");
            case "draft" -> List.of(
                    "Документ вернётся в draft и снова станет доступен для редактирования.");
            default -> List.of();
        };
        return new ConfirmationRequest(
                OPERATION_TYPE,
                state.pageId(),
                title,
                space,
                state.currentStatus(),
                targetStatus,
                reason,
                state.actualPageVersion(),
                null,
                consequences,
                List.of());
    }

    private ObjectNode buildEvent(String eventId, String now, String fromStatus, String toStatus,
                                  String actorType, int pageVersion, String reason) {
        ObjectNode event = mapper.createObjectNode();
        event.put("eventId", eventId);
        event.put("timestamp", now);
        if (fromStatus == null) {
            event.putNull("fromStatus");
        } else {
            event.put("fromStatus", fromStatus);
        }
        event.put("toStatus", toStatus);
        event.put("actorType", actorType);
        event.put("pageVersion", pageVersion);
        if (reason != null && !reason.isBlank()) {
            event.put("reason", reason);
        }
        return event;
    }

    private static int requiredPageVersion(JsonNode page) throws IOException {
        JsonNode version = page.path("version").path("number");
        if (version == null || !version.isIntegralNumber() || version.isFloatingPointNumber()) {
            throw new IOException("Confluence response is missing a valid integral page version");
        }
        if (!version.canConvertToInt()) {
            throw new IOException("Confluence returned a page version outside the 32-bit signed integer range");
        }
        int value = version.intValue();
        if (value < 1) {
            throw new IOException("Confluence returned a non-positive page version");
        }
        return value;
    }

    private UpdateDocumentStatusResult fail(String code, String pageId, String from, String to,
                                            Integer version, String message, boolean retryable) {
        return fail(code, pageId, from, to, version, message, retryable, null);
    }

    private UpdateDocumentStatusResult fail(String code, String pageId, String from, String to,
                                            Integer version, String message, boolean retryable,
                                            String confirmationOutcome) {
        return new UpdateDocumentStatusResult(false, code, pageId, from, to, version, null,
                confirmationOutcome, List.of(), message, retryable, null);
    }

    /**
     * Reports a CAS conflict (HTTP 409). The {@code retryable} flag reflects whether
     * a full retry of {@code update_document_status} is safe:
     * <ul>
     *   <li>{@code completedSteps} is empty — no write was committed, the document is
     *       unchanged, a retry is safe → {@code retryable=true};</li>
     *   <li>{@code completedSteps} is non-empty — at least one write was committed and the
     *       document carries a pending marker; a retry would be rejected with
     *       {@code PENDING_OPERATION_EXISTS} → {@code retryable=false}.</li>
     * </ul>
     */
    private UpdateDocumentStatusResult conflict(String pageId, String from, String to, Integer version,
                                                String eventId, List<String> completedSteps,
                                                String confirmationOutcome) {
        boolean retryable = completedSteps.isEmpty();
        return new UpdateDocumentStatusResult(false, "CONFLICT_409", pageId, from, to, version, eventId,
                confirmationOutcome, completedSteps,
                "Concurrent modification detected; the operation was stopped without automatic retry",
                retryable, null);
    }

    private UpdateDocumentStatusResult partial(String pageId, String from, String to, Integer version,
                                               String eventId, List<String> completedSteps,
                                               String confirmationOutcome, Exception cause) {
        return new UpdateDocumentStatusResult(false, "PARTIAL_FAILURE", pageId, from, to, version, eventId,
                confirmationOutcome, completedSteps,
                "Partial failure" + (cause == null ? "" : ": " + cause.getMessage())
                        + "; manual resolution required",
                false, null);
    }

    /** The validated page + ai-document state used throughout the protocol. */
    private record DocumentState(
            String pageId,
            String pageTitle,
            String spaceKey,
            int actualPageVersion,
            ContentPropertyRecord documentProperty,
            String currentStatus,
            int currentPageVersion,
            boolean hasPending
    ) {
    }

    /** A pre-write failure carrying a machine-readable outcome code. */
    private static final class DocumentNotReadyException extends IOException {
        private final String code;

        DocumentNotReadyException(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }
}
