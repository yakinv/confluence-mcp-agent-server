package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.config.PublishTarget;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.PublicationTarget;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.ContentPropertyRecord;
import org.example.model.PublishDocumentResult;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Publishes a managed document by moving its page within a single space
 * ({@code publish_document}).
 *
 * <p>Protocol (design phase 3.2):
 * <ol>
 *   <li>resolve the single server-configured target and derive its space key;</li>
 *   <li>read the page and {@code ai-document}; check the preconditions
 *       (managed, valid metadata, status {@code draft}, no pending
 *       operation, valid history);</li>
 *   <li>verify the target page (exists, is a page, same space, not the page
 *       itself, not a descendant) using the real hierarchy via
 *       {@code /child/page} pagination, not {@code ancestors};</li>
 *   <li>verify the original parent actually contains the page and capture the
 *       initial attachments;</li>
 *   <li>request a trusted user confirmation; any non-CONFIRMED outcome stops
 *       the operation without writes;</li>
 *   <li>only after CONFIRMED, re-read and re-check version/status/pending; a
 *       mismatch yields {@code STATE_CHANGED_AFTER_CONFIRMATION};</li>
 *   <li>CAS-set the {@code pendingPublication} marker; on CAS failure no PUT
 *       is performed;</li>
 *   <li>perform a single PUT to move the page; no automatic retry on timeout,
 *       5xx or an ambiguous outcome;</li>
 *   <li>verify the new location, the metadata and the attachments; a failed
 *       verification is reported as {@code PARTIAL_FAILURE} with the marker
 *       preserved;</li>
 *   <li>CAS-update {@code ai-document} to {@code published}, CAS-append the
 *       history event (idempotent by {@code eventId}), CAS-clear the
 *       {@code pendingPublication} marker (ownership verified).</li>
 * </ol>
 *
 * <p>The operation is reported successful only after all five final steps
 * (move, verification, status, history, pending cleanup) have completed.
 */
public final class PublicationService {

    public static final String DOCUMENT_PROPERTY = "ai-document";
    public static final String HISTORY_PROPERTY = "ai-document-status-history";

    private static final String OPERATION_TYPE = "publish_document";
    private static final int PAGE_SIZE = 100;
    /** 5: upper bound on pagination pages per traversal (1000 × 100 = 100 000 results). */
    private static final int MAX_PAGES = 1000;

    private static final String STEP_SET_PENDING = "set_pending_publication";
    private static final String STEP_MOVE_PAGE = "move_page";
    private static final String STEP_VERIFY = "verify_publication";
    private static final String STEP_UPDATE_STATUS = "update_status_published";
    private static final String STEP_APPEND_HISTORY = "append_history_event";
    private static final String STEP_CLEAR_PENDING = "clear_pending_publication";

    private final ConfluenceGateway client;
    private final ContentPropertyService properties;
    private final ObjectMapper mapper;
    private final List<PublishTarget> publishTargets;
    private final String configuredParentPageId;

    public PublicationService(ConfluenceGateway client, List<PublishTarget> publishTargets) {
        this(client, publishTargets, null, new ObjectMapper());
    }

    /** Creates a publisher whose sole destination is resolved from this Confluence page. */
    public PublicationService(ConfluenceGateway client, String configuredParentPageId) {
        this(client, List.of(), configuredParentPageId, new ObjectMapper());
    }

    PublicationService(ConfluenceGateway client, List<PublishTarget> publishTargets, ObjectMapper mapper) {
        this(client, publishTargets, null, mapper);
    }

    private PublicationService(ConfluenceGateway client, List<PublishTarget> publishTargets,
                               String configuredParentPageId, ObjectMapper mapper) {
        this.client = client;
        this.properties = new ContentPropertyService(client, mapper);
        this.mapper = mapper;
        this.publishTargets = publishTargets == null ? List.of() : List.copyOf(publishTargets);
        this.configuredParentPageId = configuredParentPageId == null || configuredParentPageId.isBlank()
                ? null : configuredParentPageId.trim();
    }

    /** Publishes to the single configured parent; the target space is derived from that page. */
    public PublishDocumentResult publishDocument(String pageId, UserConfirmationProvider provider)
            throws IOException, InterruptedException {
        if (configuredParentPageId == null) {
            return fail("PUBLISH_TARGET_NOT_CONFIGURED", pageId, null, null, null, null,
                    "Set CONFLUENCE_PUBLISH_PARENT_ID to the target parent page ID", false,
                    null, null, null, null, List.of());
        }
        try {
            JsonNode target = mapper.readTree(client.getPage(configuredParentPageId));
            if (target == null || !target.isObject()) {
                return fail("TARGET_PAGE_READ_FAILED", pageId, null, configuredParentPageId, null, null,
                        "Confluence returned an invalid target page response", false,
                        null, null, null, null, List.of());
            }
            if (!"page".equals(target.path("type").asText())) {
                return fail("TARGET_NOT_A_PAGE", pageId, null, configuredParentPageId, null, null,
                        "The configured publication target is not a Confluence page", false,
                        null, null, null, null, List.of());
            }
            String spaceKey = target.path("space").path("key").asText("");
            if (spaceKey.isBlank()) {
                return fail("TARGET_SPACE_UNAVAILABLE", pageId, null, configuredParentPageId, null, null,
                        "The configured target page does not expose its space key", false,
                        null, null, null, null, List.of());
            }
            return publishDocumentInternal(pageId, spaceKey, configuredParentPageId, provider);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) {
                return fail("TARGET_PAGE_NOT_FOUND", pageId, null, configuredParentPageId, null, null,
                        "The configured publication target page is unavailable", false,
                        null, null, null, null, List.of());
            }
            throw e;
        }
    }

    private PublishDocumentResult publishDocumentInternal(String pageId, String spaceKey,
            String parentPageId, UserConfirmationProvider provider) throws IOException, InterruptedException {
        if (provider == null) throw new IllegalArgumentException("Confirmation provider must not be null");
        return publishDocumentCore(pageId, spaceKey, parentPageId, provider, true);
    }

    /**
     * Publishes the given managed document by moving it to the requested
     * target within the same space.
     *
     * @param pageId       Confluence page ID of the document
     * @param spaceKey     target space key (legacy test/compatibility entry point)
     * @param parentPageId target parent page ID (legacy test/compatibility entry point)
     * @param provider     confirmation provider bound to the current exchange
     * @return a typed result with the outcome code and diagnostics; never null
     */
    public PublishDocumentResult publishDocument(
            String pageId, String spaceKey, String parentPageId, UserConfirmationProvider provider)
            throws IOException, InterruptedException {
        if (provider == null) throw new IllegalArgumentException("Confirmation provider must not be null");
        return publishDocumentCore(pageId, spaceKey, parentPageId, provider, false);
    }

    private PublishDocumentResult publishDocumentCore(
            String pageId, String spaceKey, String parentPageId, UserConfirmationProvider provider,
            boolean configuredTarget)
            throws IOException, InterruptedException {
        if (provider == null) {
            throw new IllegalArgumentException("Confirmation provider must not be null");
        }
        if (pageId == null || pageId.isBlank()) {
            return fail("INVALID_ARGUMENT", pageId, spaceKey, parentPageId, null, null,
                    "page_id must not be blank", false, null, null, null, null, List.of());
        }
        if (spaceKey == null || spaceKey.isBlank()) {
            return fail("INVALID_ARGUMENT", pageId, spaceKey, parentPageId, null, null,
                    "space_key must not be blank", false, null, null, null, null, List.of());
        }
        if (parentPageId == null || parentPageId.isBlank()) {
            return fail("INVALID_ARGUMENT", pageId, spaceKey, parentPageId, null, null,
                    "parent_page_id must not be blank", false, null, null, null, null, List.of());
        }

        // 1. The configured mode has exactly one server-owned target. The legacy
        // overload remains for unit-test compatibility; production uses configured mode.
        if (configuredTarget) {
            if (!parentPageId.equals(configuredParentPageId)) {
                return fail("PUBLISH_TARGET_NOT_ALLOWED", pageId, spaceKey, parentPageId, null, null,
                        "The target does not match the configured publication parent", false,
                        null, null, null, null, List.of());
            }
        } else {
            if (publishTargets.isEmpty()) {
                return fail("PUBLISH_TARGETS_NOT_CONFIGURED", pageId, spaceKey, parentPageId, null, null,
                        "No publication targets are configured", false, null, null, null, null, List.of());
            }
            boolean allowed = publishTargets.stream()
                    .anyMatch(t -> t.spaceKey().equals(spaceKey) && t.parentPageId().equals(parentPageId));
            if (!allowed) {
                return fail("PUBLISH_TARGET_NOT_ALLOWED", pageId, spaceKey, parentPageId, null, null,
                        "The requested publication target is not allowed", false, null, null, null, null, List.of());
            }
        }

        // 2. Load and validate the document.
        DocumentState state;
        try {
            state = loadDocumentState(pageId);
        } catch (PreconditionException e) {
            return fail(e.code(), pageId, spaceKey, parentPageId, null, null, e.getMessage(), false,
                    null, null, null, null, List.of());
        }
        if (!"draft".equals(state.status())) {
            return fail("INVALID_STATUS", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    "The document status must be 'draft' to publish, but it is '" + state.status() + "'",
                    false, null, null, null, null, List.of());
        }
        if (state.hasPending()) {
            return fail("PENDING_OPERATION_EXISTS", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    "An unfinished pending operation exists on the document", false,
                    null, null, null, null, List.of());
        }
        // 2.2: explicit spaceKey match check (independent of target-space check)
        if (!spaceKey.equals(state.spaceKey())) {
            return fail("SPACE_KEY_MISMATCH", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    "The requested space_key does not match the document's actual space", false,
                    null, null, null, null, List.of());
        }
        // 7: page version overflow guard
        if (state.pageVersion() == Integer.MAX_VALUE) {
            return fail("PAGE_VERSION_OVERFLOW", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    "The page version cannot be incremented further", false,
                    null, null, null, null, List.of());
        }
        try {
            validateHistory(pageId, state.status());
        } catch (ConfluenceApiException e) {
            if (e.statusCode() != 404) {
                throw e;
            }
            // No history property: acceptable (an empty history is valid).
        } catch (IOException e) {
            return fail("INVALID_STATUS_HISTORY", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    "The status history is invalid: " + e.getMessage(), false,
                    null, null, null, null, List.of());
        }

        // 3. Validate the target page and hierarchy.
        try {
            checkTarget(pageId, state.spaceKey(), parentPageId);
        } catch (PreconditionException e) {
            return fail(e.code(), pageId, spaceKey, parentPageId, state.pageVersion(), state.status(), e.getMessage(), false,
                    null, null, null, null, List.of());
        } catch (IOException e) {
            return fail("HIERARCHY_CHECK_FAILED", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    e.getMessage(), false, null, null, null, null, List.of());
        }

        // 4. Verify the original parent actually contains the page.
        if (state.originalParentId() != null) {
            ChildCheck cc = isDirectChild(state.originalParentId(), pageId);
            if (cc == ChildCheck.ERROR) {
                return fail("HIERARCHY_CHECK_FAILED", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                        "Could not verify the original parent hierarchy", false,
                        null, null, null, null, List.of());
            }
            if (cc == ChildCheck.NOT_FOUND) {
                return fail("HIERARCHY_CONTRADICTION", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                        "The original parent does not contain the page; the hierarchy data is contradictory",
                        false, null, null, null, null, List.of());
            }
        }

        // 5. Capture the initial attachments.
        List<AttachmentSnapshot> attachmentsBefore;
        try {
            attachmentsBefore = captureAttachments(pageId);
        } catch (IOException e) {
            return fail("ATTACHMENTS_READ_FAILED", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    "Could not read the page attachments: " + e.getMessage(), false,
                    null, null, null, null, List.of());
        }

        // 6. Request confirmation.
        ConfirmationResult confirmation = provider.confirm(buildRequest(state, spaceKey, parentPageId));
        String confirmationOutcome = confirmation.outcome().name();
        if (!confirmation.isConfirmed()) {
            return fail(confirmationOutcome, pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    "confirmation outcome: " + confirmationOutcome, false,
                    null, null, confirmationOutcome, null, List.of());
        }

        // 7. Re-read and re-check after CONFIRMED.
        DocumentState fresh;
        try {
            fresh = loadDocumentState(pageId);
        } catch (PreconditionException e) {
            return fail("STATE_CHANGED_AFTER_CONFIRMATION", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    e.getMessage(), false, null, null, confirmationOutcome, null, List.of());
        }
        if (!stillConsistent(fresh, state.pageVersion())) {
            return fail("STATE_CHANGED_AFTER_CONFIRMATION", pageId, spaceKey, parentPageId, fresh.pageVersion(), fresh.status(),
                    "The document state changed after confirmation", false,
                    null, null, confirmationOutcome, null, List.of());
        }
        state = fresh;

        // 2.1: Re-check the full hierarchy after CONFIRMED, before any write.
        try {
            recheckHierarchyAfterConfirmation(pageId, state, parentPageId);
        } catch (PreconditionException e) {
            return fail(e.code(), pageId, spaceKey, parentPageId, state.pageVersion(), state.status(), e.getMessage(), false,
                    null, null, confirmationOutcome, null, List.of());
        } catch (IOException e) {
            return fail("HIERARCHY_CHECK_FAILED", pageId, spaceKey, parentPageId, state.pageVersion(), state.status(),
                    safeMessage(e), false, null, null, confirmationOutcome, null, List.of());
        }

        // 8. CAS: set the pendingPublication marker.
        String operationId = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String startedAt = Instant.now().toString();
        ObjectNode pending = buildPendingMarker(operationId, eventId, state, spaceKey, parentPageId,
                startedAt, "pending");

        List<String> completedSteps = new ArrayList<>();
        try {
            ObjectNode newDoc = (ObjectNode) state.documentProperty().value().deepCopy();
            newDoc.set("pendingPublication", pending);
            properties.update(pageId, state.documentProperty(), newDoc);
            completedSteps.add(STEP_SET_PENDING);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 409) {
                return conflict(pageId, spaceKey, parentPageId, state.pageVersion(), operationId, eventId,
                        confirmationOutcome, completedSteps);
            }
            // 4: indeterminate — re-read to check if the marker was written
            return resolveIndeterminatePendingWrite(pageId, state, operationId, eventId,
                    confirmationOutcome, completedSteps, safeMessage(e));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // 4: indeterminate — re-read to check if the marker was written
            return resolveIndeterminatePendingWrite(pageId, state, operationId, eventId,
                    confirmationOutcome, completedSteps, safeMessage(e));
        }

        // 9. PUT: move the page (single attempt, no automatic retry).
        try {
            movePage(pageId, state, parentPageId);
            completedSteps.add(STEP_MOVE_PAGE);
            // 10: update stage to "move_attempted"
            updateStage(pageId, state, operationId, eventId, "move_attempted");
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // 10: if the move succeeded but the stage update failed, do not hide the error
            if (completedSteps.contains(STEP_MOVE_PAGE)) {
                return partial(pageId, spaceKey, parentPageId, state.pageVersion(), operationId, eventId,
                        confirmationOutcome, completedSteps,
                        "The page move succeeded but the stage update failed: " + safeMessage(e));
            }
            return partial(pageId, spaceKey, parentPageId, state.pageVersion(), operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "The page move failed or its outcome is unknown: " + safeMessage(e)
                            + "; the pendingPublication marker is preserved and no automatic retry is performed");
        }

        // 10. Verify the new location, metadata and attachments.
        String verificationError;
        try {
            verificationError = verifyAfterMove(pageId, state, parentPageId, attachmentsBefore);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            verificationError = "Verification after the move failed: " + safeMessage(e);
        }
        if (verificationError != null) {
            return partial(pageId, spaceKey, parentPageId, state.pageVersion(), operationId, eventId,
                    confirmationOutcome, completedSteps, verificationError);
        }
        completedSteps.add(STEP_VERIFY);
        // 10: update stage to "verification_complete"
        try {
            updateStage(pageId, state, operationId, eventId, "verification_complete");
        } catch (ConfluenceApiException e) {
            // 10: stage update failed — do not hide the error
            return partial(pageId, spaceKey, parentPageId, state.pageVersion(), operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "The verification succeeded but the stage update failed: " + safeMessage(e));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return partial(pageId, spaceKey, parentPageId, state.pageVersion(), operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "The verification succeeded but the stage update failed: " + safeMessage(e));
        }

        int newPageVersion = state.pageVersion() + 1;
        String now = Instant.now().toString();

        // 11a. CAS: update ai-document to published (ownership verified, 2.3).
        try {
            ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
            if (!ownsPendingMarker(current.value(), operationId, eventId)) {
                return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                        confirmationOutcome, completedSteps,
                        "pendingPublication does not belong to this operation; foreign marker preserved");
            }
            ObjectNode newDoc = (ObjectNode) current.value().deepCopy();
            newDoc.put("status", "published");
            newDoc.put("publishedAt", now);
            newDoc.put("updatedAt", now);
            newDoc.put("currentPageVersion", newPageVersion);
            newDoc.remove("approvedPageVersion");
            newDoc.remove("approvedAt");
            JsonNode pendingNode = newDoc.get("pendingPublication");
            if (pendingNode instanceof ObjectNode po) {
                po.put("stage", "finalizing");
            }
            properties.update(pageId, current, newDoc);
            completedSteps.add(STEP_UPDATE_STATUS);
        } catch (ConfluenceApiException e) {
            // 2.4: after a successful move, any error (including 409) is PARTIAL_FAILURE
            return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "Could not update the document status to published: " + safeMessage(e));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "Could not update the document status to published: " + safeMessage(e));
        }

        // 11b. CAS: append the history event (idempotent by eventId).
        ObjectNode event = buildHistoryEvent(eventId, now, newPageVersion);
        try {
            appendHistoryEvent(pageId, event, eventId, "draft");
            completedSteps.add(STEP_APPEND_HISTORY);
        } catch (ConfluenceApiException e) {
            // 2.4: after a successful move, any error (including 409) is PARTIAL_FAILURE
            return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "Could not append the status history event: " + safeMessage(e));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "Could not append the status history event: " + safeMessage(e));
        }

        // 11c. CAS: clear the pendingPublication marker (ownership verified, 2.3).
        try {
            ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
            if (!ownsPendingMarker(current.value(), operationId, eventId)) {
                return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                        confirmationOutcome, completedSteps,
                        "pendingPublication does not belong to this operation; foreign marker preserved");
            }
            ObjectNode cleared = (ObjectNode) current.value().deepCopy();
            cleared.remove("pendingPublication");
            properties.update(pageId, current, cleared);
            completedSteps.add(STEP_CLEAR_PENDING);
        } catch (ConfluenceApiException e) {
            // 2.4: after a successful move, any error (including 409) is PARTIAL_FAILURE
            return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "Could not clear the pendingPublication marker: " + safeMessage(e));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return partial(pageId, spaceKey, parentPageId, newPageVersion, operationId, eventId,
                    confirmationOutcome, completedSteps,
                    "Could not clear the pendingPublication marker: " + safeMessage(e));
        }

        return new PublishDocumentResult(true, "OK", pageId, spaceKey, parentPageId,
                newPageVersion, "draft", "published", operationId, eventId,
                confirmationOutcome, completedSteps, null, false, null);
    }

    /** Reads the page and its {@code ai-document} property into a validated state. */
    private DocumentState loadDocumentState(String pageId) throws IOException, InterruptedException {
        JsonNode page;
        try {
            page = mapper.readTree(client.getPage(pageId));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) {
                throw new PreconditionException("PAGE_NOT_FOUND", "The page is unavailable");
            }
            throw e;
        }
        if (page == null || !page.isObject()) {
            throw new IOException("Confluence returned an invalid page response");
        }
        if (!"page".equals(page.path("type").asText())) {
            throw new PreconditionException("NOT_A_PAGE", "The page is not a Confluence page");
        }
        int pageVersion = requiredPageVersion(page);
        String title = page.path("title").asText("");
        String spaceKey = page.path("space").path("key").asText("");
        String bodyValue = page.path("body").path("storage").path("value").asText("");
        String bodyRepresentation = page.path("body").path("storage").path("representation").asText("storage");
        String originalParentId = extractOriginalParent(page);

        ContentPropertyRecord doc;
        try {
            doc = properties.get(pageId, DOCUMENT_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                throw new PreconditionException("DOCUMENT_NOT_MANAGED", "The page has no ai-document property");
            }
            throw e;
        }
        JsonNode value = doc.value();
        try {
            DocumentMetadataValidator.validate(value);
        } catch (IOException e) {
            throw new PreconditionException("INVALID_DOCUMENT_METADATA",
                    "The ai-document property is invalid: " + e.getMessage());
        }
        String status = value.get("status").asText();
        boolean hasPending = (value.has("pendingStatusEvent") && !value.get("pendingStatusEvent").isNull())
                || (value.has("pendingPublication") && !value.get("pendingPublication").isNull())
                || (value.has("pendingUpdate") && !value.get("pendingUpdate").isNull());
        return new DocumentState(pageId, title, spaceKey, pageVersion, bodyValue, bodyRepresentation,
                originalParentId, doc, status, hasPending);
    }

    /** Re-checks the preconditions against a freshly read state after CONFIRMED. */
    private boolean stillConsistent(DocumentState fresh, int originalPageVersion) {
        if (!"draft".equals(fresh.status())) {
            return false;
        }
        if (fresh.hasPending()) {
            return false;
        }
        if (fresh.pageVersion() != originalPageVersion) {
            return false;
        }
        return true;
    }

    /** Validates the target page and the move hierarchy (fail-closed). */
    private void checkTarget(String pageId, String documentSpaceKey, String parentPageId)
            throws IOException, InterruptedException {
        if (pageId.equals(parentPageId)) {
            throw new PreconditionException("INVALID_HIERARCHY",
                    "The target parent is the page itself; a page cannot be moved under itself");
        }
        JsonNode target;
        try {
            target = mapper.readTree(client.getPage(parentPageId));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) {
                throw new PreconditionException("TARGET_PAGE_NOT_FOUND", "The target parent page is unavailable");
            }
            throw e;
        }
        if (target == null || !target.isObject()) {
            throw new IOException("Confluence returned an invalid target page response");
        }
        if (!"page".equals(target.path("type").asText())) {
            throw new PreconditionException("TARGET_NOT_A_PAGE", "The target parent is not a Confluence page");
        }
        String targetSpace = target.path("space").path("key").asText("");
        if (targetSpace.isBlank() || !targetSpace.equals(documentSpaceKey)) {
            throw new PreconditionException("TARGET_SPACE_MISMATCH",
                    "The target parent is in a different space than the document");
        }
        DescendantCheck dc = isDescendant(pageId, parentPageId);
        if (dc == DescendantCheck.ERROR) {
            throw new IOException("Could not verify that the target is not a descendant of the page");
        }
        if (dc == DescendantCheck.IS_DESCENDANT) {
            throw new PreconditionException("INVALID_HIERARCHY",
                    "The target parent is a descendant of the page; the move would create a cycle");
        }
    }

    /**
     * Re-checks the full hierarchy after CONFIRMED and before any write.
     * Distinguishes state changes (PreconditionException) from read errors (IOException).
     */
    private void recheckHierarchyAfterConfirmation(String pageId, DocumentState state, String parentPageId)
            throws IOException, InterruptedException {
        // Re-read the source page: it must still exist and be a page.
        JsonNode page;
        try {
            page = mapper.readTree(client.getPage(pageId));
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404 || e.statusCode() == 403) {
                throw new PreconditionException("PAGE_NOT_FOUND", "The page is unavailable after confirmation");
            }
            throw e;
        }
        if (page == null || !page.isObject()) {
            throw new IOException("Confluence returned an invalid page response after confirmation");
        }
        if (!"page".equals(page.path("type").asText())) {
            throw new PreconditionException("NOT_A_PAGE", "The page is not a Confluence page after confirmation");
        }
        // 2.2: spaceKey must still match
        String actualSpace = page.path("space").path("key").asText("");
        if (!state.spaceKey().equals(actualSpace)) {
            throw new PreconditionException("SPACE_KEY_MISMATCH",
                    "The document's space changed after confirmation");
        }
        // Re-check the target page and hierarchy.
        checkTarget(pageId, state.spaceKey(), parentPageId);
        // Re-check the original parent.
        if (state.originalParentId() != null) {
            ChildCheck cc = isDirectChild(state.originalParentId(), pageId);
            if (cc == ChildCheck.ERROR) {
                throw new IOException("Could not verify the original parent hierarchy after confirmation");
            }
            if (cc == ChildCheck.NOT_FOUND) {
                throw new PreconditionException("HIERARCHY_CONTRADICTION",
                        "The original parent does not contain the page after confirmation");
            }
        }
    }

    /**
     * Traverses the full subtree of {@code ancestorPageId} via {@code /child/page}
     * pagination and reports whether {@code candidatePageId} is among its
     * descendants. Any read error yields {@link DescendantCheck#ERROR}.
     */
    private DescendantCheck isDescendant(String ancestorPageId, String candidatePageId)
            throws InterruptedException {
        Deque<String> queue = new ArrayDeque<>();
        queue.add(ancestorPageId);
        Set<String> visited = new HashSet<>();
        int totalPages = 0;
        while (!queue.isEmpty()) {
            String current = queue.poll();
            if (!visited.add(current)) {
                continue;
            }
            int start = 0;
            while (true) {
                // 5: overflow guard
                if (start > Integer.MAX_VALUE - PAGE_SIZE) {
                    return DescendantCheck.ERROR;
                }
                // 5: page limit guard
                if (totalPages >= MAX_PAGES) {
                    return DescendantCheck.ERROR;
                }
                JsonNode page;
                try {
                    page = mapper.readTree(client.listChildPages(current, start, PAGE_SIZE));
                } catch (Exception e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    return DescendantCheck.ERROR;
                }
                JsonNode results = page == null ? null : page.get("results");
                if (results == null || !results.isArray()) {
                    return DescendantCheck.ERROR;
                }
                Set<String> pageIds = new HashSet<>();
                for (JsonNode child : results) {
                    String id = child.path("id").asText("");
                    if (id.isBlank()) {
                        return DescendantCheck.ERROR;
                    }
                    // 5: duplicate detection within a page
                    if (!pageIds.add(id)) {
                        return DescendantCheck.ERROR;
                    }
                    if (candidatePageId.equals(id)) {
                        return DescendantCheck.IS_DESCENDANT;
                    }
                    queue.add(id);
                }
                totalPages++;
                if (results.size() < PAGE_SIZE) {
                    break;
                }
                start += PAGE_SIZE;
            }
        }
        return DescendantCheck.NOT_DESCENDANT;
    }

    /**
     * Checks whether {@code pageId} is a direct child of {@code parentPageId}
     * using full pagination. Absence may only be asserted after a complete,
     * successful traversal; any error yields {@link ChildCheck#ERROR}.
     */
    private ChildCheck isDirectChild(String parentPageId, String pageId) throws InterruptedException {
        int start = 0;
        int totalPages = 0;
        while (true) {
            // 5: overflow guard
            if (start > Integer.MAX_VALUE - PAGE_SIZE) {
                return ChildCheck.ERROR;
            }
            // 5: page limit guard
            if (totalPages >= MAX_PAGES) {
                return ChildCheck.ERROR;
            }
            JsonNode page;
            try {
                page = mapper.readTree(client.listChildPages(parentPageId, start, PAGE_SIZE));
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                return ChildCheck.ERROR;
            }
            JsonNode results = page == null ? null : page.get("results");
            if (results == null || !results.isArray()) {
                return ChildCheck.ERROR;
            }
            Set<String> pageIds = new HashSet<>();
            for (JsonNode child : results) {
                String id = child.path("id").asText("");
                if (id.isBlank()) {
                    return ChildCheck.ERROR;
                }
                // 5: duplicate detection within a page
                if (!pageIds.add(id)) {
                    return ChildCheck.ERROR;
                }
                if (pageId.equals(id)) {
                    return ChildCheck.FOUND;
                }
            }
            totalPages++;
            if (results.size() < PAGE_SIZE) {
                return ChildCheck.NOT_FOUND;
            }
            start += PAGE_SIZE;
        }
    }

    /**
     * 6: Captures the full attachment list with validation of required fields
     * and uniqueness of IDs. Any invalid record or duplicate ID yields IOException.
     */
    private List<AttachmentSnapshot> captureAttachments(String pageId) throws IOException, InterruptedException {
        List<AttachmentSnapshot> snapshots = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        int start = 0;
        int totalPages = 0;
        while (true) {
            // 5: overflow guard
            if (start > Integer.MAX_VALUE - PAGE_SIZE) {
                throw new IOException("Attachment pagination overflow");
            }
            // 5: page limit guard
            if (totalPages >= MAX_PAGES) {
                throw new IOException("Attachment pagination limit exceeded");
            }
            JsonNode page;
            try {
                page = mapper.readTree(client.listAttachments(pageId, start, PAGE_SIZE));
            } catch (ConfluenceApiException e) {
                throw new IOException("Could not read attachments: " + safeMessage(e), e);
            }
            JsonNode results = page == null ? null : page.get("results");
            if (results == null || !results.isArray()) {
                throw new IOException("Confluence returned an invalid attachment list response");
            }
            for (JsonNode att : results) {
                String id = att.path("id").asText("");
                String title = att.path("title").asText("");
                JsonNode versionNode = att.path("version").path("number");
                String containerId = att.path("container").path("id").asText("");
                // 6: validate required fields
                if (id.isBlank()) {
                    throw new IOException("Attachment record is missing a valid ID");
                }
                if (title.isBlank()) {
                    throw new IOException("Attachment record is missing a valid title");
                }
                if (!versionNode.isIntegralNumber() || versionNode.asInt() < 1) {
                    throw new IOException("Attachment record is missing a valid version number");
                }
                if (containerId.isBlank()) {
                    throw new IOException("Attachment record is missing a valid container ID");
                }
                // 6: check uniqueness
                if (!seenIds.add(id)) {
                    throw new IOException("Duplicate attachment ID detected: " + id);
                }
                snapshots.add(new AttachmentSnapshot(id, title, versionNode.asInt(), containerId));
            }
            totalPages++;
            if (results.size() < PAGE_SIZE) {
                break;
            }
            start += PAGE_SIZE;
        }
        return snapshots;
    }

    /** Performs the single PUT that moves the page to the target parent. */
    private void movePage(String pageId, DocumentState state, String parentPageId)
            throws IOException, InterruptedException {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("id", pageId);
        payload.put("type", "page");
        payload.put("title", state.title());
        payload.putObject("space").put("key", state.spaceKey());
        ObjectNode storage = payload.putObject("body").putObject("storage");
        storage.put("value", state.bodyValue());
        storage.put("representation", state.bodyRepresentation());
        payload.putArray("ancestors").addObject().put("id", parentPageId);
        payload.putObject("version").put("number", state.pageVersion() + 1);
        client.updatePage(pageId, mapper.writeValueAsString(payload));
    }

    /**
     * Verifies the move: the page identity, version, body, the new parent,
     * the absence from the original parent, the metadata and the attachments.
     *
     * @return null on success, or a human-readable error description on failure
     */
    private String verifyAfterMove(String pageId, DocumentState state, String parentPageId,
                                   List<AttachmentSnapshot> attachmentsBefore)
            throws IOException, InterruptedException {
        int expectedVersion = state.pageVersion() + 1;

        JsonNode page;
        try {
            page = mapper.readTree(client.getPage(pageId));
        } catch (ConfluenceApiException e) {
            return "Could not re-read the page after the move: " + e.getMessage();
        }
        if (page == null || !page.isObject()) {
            return "Confluence returned an invalid page response after the move";
        }
        if (!pageId.equals(page.path("id").asText())) {
            return "The page ID changed after the move";
        }
        if (!state.title().equals(page.path("title").asText())) {
            return "The page title changed after the move";
        }
        if (!state.spaceKey().equals(page.path("space").path("key").asText())) {
            return "The page space changed after the move";
        }
        JsonNode versionNode = page.path("version").path("number");
        if (!versionNode.isIntegralNumber() || versionNode.asInt() != expectedVersion) {
            return "The page version after the move is not the expected " + expectedVersion;
        }
        if (!state.bodyValue().equals(page.path("body").path("storage").path("value").asText())) {
            return "The page body changed after the move";
        }

        // Hierarchy: the target parent must contain the page.
        ChildCheck targetContains = isDirectChild(parentPageId, pageId);
        if (targetContains == ChildCheck.ERROR) {
            return "Could not verify that the target parent contains the page";
        }
        if (targetContains == ChildCheck.NOT_FOUND) {
            return "The target parent does not contain the page after the move";
        }
        // The original parent must no longer contain the page.
        if (state.originalParentId() != null && !state.originalParentId().equals(parentPageId)) {
            ChildCheck originalContains = isDirectChild(state.originalParentId(), pageId);
            if (originalContains == ChildCheck.ERROR) {
                return "Could not verify that the original parent no longer contains the page";
            }
            if (originalContains == ChildCheck.FOUND) {
                return "The original parent still contains the page after the move";
            }
        }

        // 3: Metadata — both content properties must be preserved and valid.
        ContentPropertyRecord doc;
        try {
            doc = properties.get(pageId, DOCUMENT_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                return "The ai-document property is missing after the move";
            }
            return "Could not read the ai-document property after the move: " + safeMessage(e);
        }
        // 3: check preservation of property ID and key
        if (!state.documentProperty().id().equals(doc.id())) {
            return "The ai-document property ID changed after the move";
        }
        if (!state.documentProperty().key().equals(doc.key())) {
            return "The ai-document property key changed after the move";
        }
        try {
            DocumentMetadataValidator.validate(doc.value());
        } catch (IOException e) {
            return "The ai-document property is invalid after the move: " + e.getMessage();
        }
        if (!"draft".equals(doc.value().path("status").asText())) {
            return "The document status changed after the move";
        }

        try {
            validateHistory(pageId, "draft");
        } catch (ConfluenceApiException e) {
            if (e.statusCode() != 404) {
                return "Could not read the status history after the move: " + e.getMessage();
            }
        } catch (IOException e) {
            return "The status history is invalid after the move: " + e.getMessage();
        }

        // Attachments: the full list must be preserved.
        List<AttachmentSnapshot> attachmentsAfter;
        try {
            attachmentsAfter = captureAttachments(pageId);
        } catch (IOException e) {
            return "Could not read the attachments after the move: " + e.getMessage();
        }
        if (!attachmentsMatch(attachmentsBefore, attachmentsAfter)) {
            return "The attachments changed after the move";
        }
        return null;
    }

    /** Reads and validates the status history; a missing property (404) is acceptable. */
    private void validateHistory(String pageId, String currentStatus) throws IOException, InterruptedException {
        ContentPropertyRecord history;
        try {
            history = properties.get(pageId, HISTORY_PROPERTY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                return;
            }
            throw e;
        }
        StatusHistoryValidator.validate(history.value(), currentStatus);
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

    private ConfirmationRequest buildRequest(DocumentState state, String spaceKey, String parentPageId) {
        String title = state.title().isBlank() ? state.pageId() : state.title();
        String space = state.spaceKey().isBlank() ? spaceKey : state.spaceKey();
        List<String> consequences = List.of(
                "Документ будет опубликован: страница будет перемещена в пространство "
                        + spaceKey + " под родительскую страницу " + parentPageId + ".",
                "Текущий статус документа: draft.",
                "После публикации статус станет published.");
        return new ConfirmationRequest(
                OPERATION_TYPE,
                state.pageId(),
                title,
                space,
                "draft",
                "published",
                null,
                state.pageVersion(),
                new PublicationTarget(spaceKey, parentPageId),
                consequences,
                List.of());
    }

    private ObjectNode buildPendingMarker(String operationId, String eventId, DocumentState state,
                                          String spaceKey, String parentPageId,
                                          String startedAt, String stage) {
        ObjectNode pending = mapper.createObjectNode();
        pending.put("operationId", operationId);
        pending.put("eventId", eventId);
        pending.put("originalStatus", "draft");
        pending.put("originalPageVersion", state.pageVersion());
        if (state.originalParentId() != null) {
            pending.put("originalParentId", state.originalParentId());
        } else {
            pending.putNull("originalParentId");
        }
        pending.put("targetParentId", parentPageId);
        pending.put("spaceKey", spaceKey);
        pending.put("startedAt", startedAt);
        pending.put("stage", stage);
        return pending;
    }

    private ObjectNode buildHistoryEvent(String eventId, String now, int pageVersion) {
        ObjectNode event = mapper.createObjectNode();
        event.put("eventId", eventId);
        event.put("timestamp", now);
        event.put("fromStatus", "draft");
        event.put("toStatus", "published");
        event.put("actorType", "user-confirmed");
        event.put("pageVersion", pageVersion);
        return event;
    }

    /**
     * 10: Updates the stage of the pendingPublication marker using CAS with ownership verification.
     */
    private void updateStage(String pageId, DocumentState state, String operationId, String eventId, String newStage)
            throws ConfluenceApiException, IOException, InterruptedException {
        ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
        if (!ownsPendingMarker(current.value(), operationId, eventId)) {
            throw new ConfluenceApiException(409);
        }
        ObjectNode newDoc = (ObjectNode) current.value().deepCopy();
        JsonNode pendingNode = newDoc.get("pendingPublication");
        if (pendingNode instanceof ObjectNode po) {
            po.put("stage", newStage);
        }
        properties.update(pageId, current, newDoc);
    }

    /**
     * 4: Resolves an indeterminate pending-marker write by re-reading the ai-document
     * property and checking whether the marker was actually written.
     */
    private PublishDocumentResult resolveIndeterminatePendingWrite(
            String pageId, DocumentState state, String operationId, String eventId,
            String confirmationOutcome, List<String> completedSteps, String originalError) {
        try {
            ContentPropertyRecord current = properties.get(pageId, DOCUMENT_PROPERTY);
            JsonNode pendingNode = current.value().get("pendingPublication");
            if (pendingNode != null && pendingNode.isObject()
                    && operationId.equals(pendingNode.path("operationId").asText())) {
                // The marker was written — the move was not started, but the marker requires resolution.
                return fail("PENDING_MARKER_WRITTEN_BUT_UNCONFIRMED", pageId, state.spaceKey(),
                        null, state.pageVersion(), state.status(),
                        "The pending marker was written but the move was not started; manual resolution required",
                        false, operationId, eventId, confirmationOutcome, null, completedSteps);
            }
            // The marker was not written.
            return fail("PENDING_MARKER_WRITE_FAILED", pageId, state.spaceKey(),
                    null, state.pageVersion(), state.status(),
                    "Could not set the pendingPublication marker: " + originalError, false,
                    operationId, eventId, confirmationOutcome, null, completedSteps);
        } catch (Exception reReadEx) {
            // Indeterminate state.
            return fail("PENDING_MARKER_STATE_UNKNOWN", pageId, state.spaceKey(),
                    null, state.pageVersion(), state.status(),
                    "The state of the pending marker is unknown; manual verification required", false,
                    operationId, eventId, confirmationOutcome, null, completedSteps);
        }
    }

    /**
     * 2.3: Verifies that the pendingPublication marker belongs to this operation.
     * Checks operationId and, if present, eventId.
     */
    private static boolean ownsPendingMarker(JsonNode doc, String operationId, String eventId) {
        JsonNode pending = doc.get("pendingPublication");
        if (pending == null || !pending.isObject()) {
            return false;
        }
        JsonNode pendingOpId = pending.get("operationId");
        if (pendingOpId == null || !pendingOpId.isTextual() || pendingOpId.asText().isEmpty()
                || !operationId.equals(pendingOpId.asText())) {
            return false;
        }
        JsonNode pendingEventId = pending.get("eventId");
        if (pendingEventId == null || !pendingEventId.isTextual() || pendingEventId.asText().isEmpty()
                || !eventId.equals(pendingEventId.asText())) {
            return false;
        }
        return true;
    }

    /**
     * 6: Compares attachment lists by mapping ID -> (title, version, containerId).
     * Both lists must have the same set of IDs with matching attributes.
     */
    private static boolean attachmentsMatch(List<AttachmentSnapshot> before, List<AttachmentSnapshot> after) {
        if (before.size() != after.size()) {
            return false;
        }
        Map<String, AttachmentSnapshot> beforeMap = new HashMap<>();
        for (AttachmentSnapshot a : before) {
            beforeMap.put(a.id(), a);
        }
        for (AttachmentSnapshot a : after) {
            AttachmentSnapshot b = beforeMap.get(a.id());
            if (b == null) {
                return false;
            }
            if (!b.title().equals(a.title())
                    || b.version() != a.version()
                    || !b.containerId().equals(a.containerId())) {
                return false;
            }
        }
        return true;
    }

    private static String extractOriginalParent(JsonNode page) {
        JsonNode ancestors = page.get("ancestors");
        if (ancestors == null || !ancestors.isArray() || ancestors.isEmpty()) {
            return null;
        }
        JsonNode last = ancestors.get(ancestors.size() - 1);
        String id = last.path("id").asText("");
        return id.isBlank() ? null : id;
    }

    private static String safeMessage(Exception e) {
        return e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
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

    private PublishDocumentResult fail(String code, String pageId, String spaceKey, String parentPageId,
                                       Integer version, String fromStatus, String message, boolean retryable,
                                       String operationId, String eventId, String confirmationOutcome,
                                       Object details, List<String> completedSteps) {
        return new PublishDocumentResult(false, code, pageId, spaceKey, parentPageId, version,
                fromStatus, "published", operationId, eventId, confirmationOutcome,
                completedSteps, message, retryable, details);
    }

    private PublishDocumentResult conflict(String pageId, String spaceKey, String parentPageId,
                                           Integer version, String operationId, String eventId,
                                           String confirmationOutcome, List<String> completedSteps) {
        boolean retryable = completedSteps.isEmpty();
        return new PublishDocumentResult(false, "CONFLICT_409", pageId, spaceKey, parentPageId, version,
                "draft", "published", operationId, eventId, confirmationOutcome, completedSteps,
                "Concurrent modification detected; the operation was stopped without automatic retry",
                retryable, null);
    }

    private PublishDocumentResult partial(String pageId, String spaceKey, String parentPageId,
                                          Integer version, String operationId, String eventId,
                                          String confirmationOutcome, List<String> completedSteps,
                                          String message) {
        return new PublishDocumentResult(false, "PARTIAL_FAILURE", pageId, spaceKey, parentPageId, version,
                "draft", "published", operationId, eventId, confirmationOutcome, completedSteps,
                message + "; manual resolution required", false, null);
    }

    /** The validated page + ai-document state used throughout the protocol. */
    private record DocumentState(
            String pageId,
            String title,
            String spaceKey,
            int pageVersion,
            String bodyValue,
            String bodyRepresentation,
            String originalParentId,
            ContentPropertyRecord documentProperty,
            String status,
            boolean hasPending
    ) {
    }

    /** A snapshot of a single attachment used to verify preservation after the move. */
    private record AttachmentSnapshot(String id, String title, int version, String containerId) {
    }

    /** A pre-write failure carrying a machine-readable outcome code. */
    private static final class PreconditionException extends IOException {
        private final String code;

        PreconditionException(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    private enum ChildCheck {
        FOUND, NOT_FOUND, ERROR
    }

    private enum DescendantCheck {
        IS_DESCENDANT, NOT_DESCENDANT, ERROR
    }
}
