package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.UpdateDocumentStatusResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link DocumentStatusService} (design 13.1 tests 3, 4, 5):
 * re-read after CONFIRMED, write sequence, and rejection paths before the dialog.
 * All tests use a fake gateway and a fake confirmation provider — no Confluence,
 * no MCP client, no real Elicitation.
 */
class DocumentStatusServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // --- 13.1 test 3: Re-read after CONFIRMED ---

    @Test
    void stateChangedAfterConfirmationReturnsStateChangedAndZeroWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.changeStateAfterConfirmation = true;
        gw.changedDocumentValue = "{\"schemaVersion\":1,\"status\":\"approved\",\"currentPageVersion\":5,\"documentType\":\"function-description\"}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", "looks good", provider);

        assertFalse(result.success());
        assertEquals("STATE_CHANGED_AFTER_CONFIRMATION", result.code());
        assertEquals("CONFIRMED", result.confirmation_outcome(), "outcome must be preserved");
        assertEquals(1, provider.callCount, "provider was called once");
        assertEquals(0, gw.docUpdateCount, "no ai-document writes");
        assertEquals(0, gw.historyUpdateCount, "no history writes");
        assertEquals(0, gw.historyCreateCount, "no history create");
    }

    @Test
    void stateUnchangedAfterConfirmationPerformsFullCycle() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", "looks good", provider);

        assertTrue(result.success());
        assertEquals("OK", result.code());
        assertEquals("review", result.from_status());
        assertEquals("approved", result.to_status());
        assertEquals("CONFIRMED", result.confirmation_outcome(), "outcome must be preserved on success");
        assertEquals(1, provider.callCount);
        assertEquals(2, gw.docUpdateCount, "step 5 + step 7");
        assertEquals(1, gw.historyCreateCount, "history created");
        assertEquals(List.of("update_ai_document", "create_history", "update_ai_document"), gw.operations);
    }

    // --- B1: Original page version check after CONFIRMED ---

    @Test
    void pageVersionChangedAfterConfirmationReturnsStateChangedAndZeroWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.changeStateAfterConfirmation = true;
        // Page version changes from 5 to 6, but currentPageVersion stays 5
        gw.changedPageJson = "{\"id\":\"456\",\"title\":\"Doc\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":6}}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", "looks good", provider);

        assertFalse(result.success());
        assertEquals("STATE_CHANGED_AFTER_CONFIRMATION", result.code());
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount, "no ai-document writes");
        assertEquals(0, gw.historyUpdateCount, "no history writes");
        assertEquals(0, gw.historyCreateCount, "no history create");
    }

    @Test
    void pageVersionAndCurrentPageVersionChangedAfterConfirmationReturnsStateChanged() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.changeStateAfterConfirmation = true;
        // Both page version and currentPageVersion change from 5 to 6, status stays review
        gw.changedPageJson = "{\"id\":\"456\",\"title\":\"Doc\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":6}}";
        gw.changedDocumentValue = "{\"schemaVersion\":1,\"status\":\"review\",\"currentPageVersion\":6,\"documentType\":\"function-description\"}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", "looks good", provider);

        assertFalse(result.success());
        assertEquals("STATE_CHANGED_AFTER_CONFIRMATION", result.code());
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount, "no ai-document writes");
        assertEquals(0, gw.historyUpdateCount, "no history writes");
        assertEquals(0, gw.historyCreateCount, "no history create");
    }

    // --- 13.1 test 4: Write sequence ---

    @Test
    void confirmedPathPerformsWritesInOrder() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        service(gw).updateDocumentStatus("456", "approved", null, provider);

        assertEquals(List.of("update_ai_document", "create_history", "update_ai_document"), gw.operations);
    }

    @Test
    void reviewToApprovedFixesApprovedPageVersionAndApprovedAt() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        service(gw).updateDocumentStatus("456", "approved", null, provider);

        JsonNode step5 = gw.docUpdates.get(0);
        assertEquals(5, step5.path("approvedPageVersion").asInt());
        assertTrue(step5.has("approvedAt"));
        assertEquals("approved", step5.path("status").asText());
        assertTrue(step5.has("pendingStatusEvent"));
    }

    @Test
    void conflictOnDocumentUpdateReturnsConflict409() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.failDocUpdate1With409 = true;
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CONFLICT_409", result.code());
        assertNotNull(result.event_id());
        assertTrue(result.retryable(), "no writes completed — safe to retry");
        assertEquals("CONFIRMED", result.confirmation_outcome(), "outcome must be preserved");
        assertEquals(List.of(), result.completed_steps(), "no steps completed");
        assertEquals(0, gw.historyUpdateCount);
        assertEquals(0, gw.historyCreateCount);
    }

    @Test
    void conflictOnHistoryUpdateReturnsConflict409() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.historyExists = true;
        gw.failHistoryUpdateWith409 = true;
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CONFLICT_409", result.code());
        assertNotNull(result.event_id());
        assertFalse(result.retryable(), "ai-document already updated with pending marker — retry would be rejected");
        assertEquals("CONFIRMED", result.confirmation_outcome(), "outcome must be preserved");
        assertEquals(List.of("update_ai_document"), result.completed_steps());
    }

    @Test
    void conflictOnClearPendingReturnsConflict409() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.failDocUpdate2With409 = true;
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CONFLICT_409", result.code());
        assertNotNull(result.event_id());
        assertFalse(result.retryable(), "metadata and history already changed — retry would be rejected");
        assertEquals("CONFIRMED", result.confirmation_outcome(), "outcome must be preserved");
        assertEquals(List.of("update_ai_document", "append_history_event"), result.completed_steps());
    }

    @Test
    void failureOnHistoryUpdateReturnsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.historyExists = true;
        gw.failHistoryUpdateWithError = true;
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertNotNull(result.event_id());
        assertEquals("CONFIRMED", result.confirmation_outcome(), "outcome must be preserved");
        assertEquals(List.of("update_ai_document"), result.completed_steps());
        assertFalse(result.retryable());
    }

    // --- B2: Pending marker ownership check ---

    @Test
    void foreignPendingMarkerIsNotRemovedAndResultIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.replacePendingAfterHistoryWrite = true;
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", "looks good", provider);

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertNotNull(result.event_id());
        assertEquals("CONFIRMED", result.confirmation_outcome(), "outcome must be preserved");
        assertEquals(List.of("update_ai_document", "append_history_event"), result.completed_steps());
        assertFalse(result.retryable());
        // The foreign marker must NOT have been removed
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingStatusEvent"), "foreign pending marker must be preserved");
        assertEquals("foreign-event-id", finalDoc.path("pendingStatusEvent").path("eventId").asText());
    }

    // --- 13.1 test 5: Rejection paths before dialog ---

    @Test
    void forbiddenTransitionRejectsBeforeDialog() throws Exception {
        FakeGateway gw = new FakeGateway();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("INVALID_TRANSITION", result.code());
        assertEquals(0, provider.callCount, "provider must not be called");
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void missingReasonRejectsBeforeDialog() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "draft", null, provider);

        assertFalse(result.success());
        assertEquals("REASON_REQUIRED", result.code());
        assertEquals(0, provider.callCount, "provider must not be called");
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void pendingOperationRejectsBeforeDialog() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":1,\"status\":\"draft\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\","
                + "\"pendingStatusEvent\":{\"eventId\":\"123e4567-e89b-12d3-a456-426614174000\","
                + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":\"draft\",\"toStatus\":\"review\","
                + "\"actorType\":\"ai\",\"pageVersion\":5}}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals("PENDING_OPERATION_EXISTS", result.code());
        assertEquals(0, provider.callCount, "provider must not be called");
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void versionMismatchRejectsBeforeDialog() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":1,\"status\":\"draft\",\"currentPageVersion\":4,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals("VERSION_MISMATCH", result.code());
        assertEquals(0, provider.callCount, "provider must not be called");
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void declinedConfirmationStopsWithoutWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.DECLINED_BY_USER);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("DECLINED_BY_USER", result.code());
        assertEquals("DECLINED_BY_USER", result.confirmation_outcome(), "actual outcome must be preserved");
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount, "no writes after decline");
        assertEquals(0, gw.historyUpdateCount);
        assertEquals(0, gw.historyCreateCount);
    }

    @Test
    void cancelledConfirmationStopsWithoutWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CANCELLED_BY_USER);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CANCELLED_BY_USER", result.code());
        assertEquals("CANCELLED_BY_USER", result.confirmation_outcome(), "actual outcome must be preserved");
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount, "no writes after cancel");
    }

    // --- Additional 1: Fail-closed for all non-CONFIRMED outcomes ---

    @Test
    void confirmationTimeoutStopsWithoutWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMATION_TIMEOUT);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CONFIRMATION_TIMEOUT", result.code());
        assertEquals("CONFIRMATION_TIMEOUT", result.confirmation_outcome(), "actual outcome must be preserved");
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.historyUpdateCount);
        assertEquals(0, gw.historyCreateCount);
    }

    @Test
    void confirmationUnavailableStopsWithoutWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CONFIRMATION_UNAVAILABLE", result.code());
        assertEquals("CONFIRMATION_UNAVAILABLE", result.confirmation_outcome(), "actual outcome must be preserved");
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.historyUpdateCount);
        assertEquals(0, gw.historyCreateCount);
    }

    @Test
    void confirmationFailedStopsWithoutWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMATION_FAILED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CONFIRMATION_FAILED", result.code());
        assertEquals("CONFIRMATION_FAILED", result.confirmation_outcome(), "actual outcome must be preserved");
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.historyUpdateCount);
        assertEquals(0, gw.historyCreateCount);
    }

    @Test
    void confirmationIncompleteStopsWithoutWrites() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMATION_INCOMPLETE);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("CONFIRMATION_INCOMPLETE", result.code());
        assertEquals("CONFIRMATION_INCOMPLETE", result.confirmation_outcome(), "actual outcome must be preserved");
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.historyUpdateCount);
        assertEquals(0, gw.historyCreateCount);
    }

    @Test
    void draftToReviewDoesNotCallProvider() throws Exception {
        FakeGateway gw = new FakeGateway();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertTrue(result.success());
        assertEquals("OK", result.code());
        assertNull(result.confirmation_outcome(), "no confirmation requested — outcome must be null");
        assertEquals(0, provider.callCount, "draft→review needs no confirmation");
        assertEquals(2, gw.docUpdateCount);
    }

    @Test
    void documentNotManagedReturnsDocumentNotManaged() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentNotFound = true;
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals("DOCUMENT_NOT_MANAGED", result.code());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    // --- Additional 2: Corrupted metadata validation ---

    @Test
    void missingDocumentTypeReturnsInvalidMetadata() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":1,\"status\":\"review\",\"currentPageVersion\":5}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("INVALID_DOCUMENT_METADATA", result.code());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void missingTemplatePageIdReturnsInvalidMetadata() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":1,\"status\":\"review\",\"currentPageVersion\":5,\"documentType\":\"function-description\"}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("INVALID_DOCUMENT_METADATA", result.code());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void missingCreatedAtReturnsInvalidMetadata() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":1,\"status\":\"review\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("INVALID_DOCUMENT_METADATA", result.code());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void invalidSchemaVersionReturnsInvalidMetadata() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":2,\"status\":\"review\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, provider);

        assertFalse(result.success());
        assertEquals("INVALID_DOCUMENT_METADATA", result.code());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void archivedStatusReturnsInvalidMetadata() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":1,\"status\":\"archived\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals("INVALID_DOCUMENT_METADATA", result.code());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    // --- Issue 3: Page version overflow ---

    @Test
    void pageVersionOverflowReturnsError() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.pageJson = "{\"id\":\"456\",\"title\":\"Doc\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":99999999999}}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void pageVersionZeroReturnsError() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.pageJson = "{\"id\":\"456\",\"title\":\"Doc\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":0}}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void pageVersionNegativeReturnsError() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.pageJson = "{\"id\":\"456\",\"title\":\"Doc\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":-1}}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void pageVersionFloatingPointReturnsError() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.pageJson = "{\"id\":\"456\",\"title\":\"Doc\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":5.5}}";
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "review", null, provider);

        assertFalse(result.success());
        assertEquals(0, provider.callCount);
        assertEquals(0, gw.docUpdateCount);
    }

    @Test
    void malformedHistoryEventsTypeReturnsPartialFailureWithoutOverwritingHistory() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.historyExists = true;
        gw.historyValue = "{\"schemaVersion\":1,\"events\":{\"unexpected\":true}}";

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(List.of("update_ai_document"), result.completed_steps());
        assertEquals("{\"schemaVersion\":1,\"events\":{\"unexpected\":true}}", gw.historyValue);
        assertEquals(0, gw.historyUpdateCount);
    }

    @Test
    void historyWithLastStatusDifferentFromCurrentDocumentIsNotExtended() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.historyExists = true;
        gw.historyValue = validHistory("draft");

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(0, gw.historyUpdateCount);
        assertTrue(gw.historyValue.contains("draft"));
    }

    @Test
    void duplicateHistoryEventIdsAreRejectedBeforeAppend() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.historyExists = true;
        String event = "{\"eventId\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":null,"
                + "\"toStatus\":\"review\",\"actorType\":\"ai\",\"pageVersion\":5}";
        gw.historyValue = "{\"schemaVersion\":1,\"events\":[" + event + "," + event + "]}";

        UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                "456", "approved", null, new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(0, gw.historyUpdateCount);
    }

    @Test
    void approvalConfirmationRequestExplainsVersionAndEditLockConsequences() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        service(gw).updateDocumentStatus("456", "approved", null, provider);

        assertNotNull(provider.lastRequest);
        assertEquals(5, provider.lastRequest.pageVersion());
        assertTrue(provider.lastRequest.consequences().stream().anyMatch(c -> c.contains("версия страницы 5")));
        assertTrue(provider.lastRequest.consequences().stream().anyMatch(c -> c.contains("нельзя будет редактировать")));
    }

    @Test
    void interruptionDuringHistoryCreateReturnsPartialFailureAndRestoresInterruptFlag() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = reviewDoc();
        gw.interruptHistoryCreate = true;
        try {
            UpdateDocumentStatusResult result = service(gw).updateDocumentStatus(
                    "456", "approved", null, new FakeProvider(ConfirmationOutcome.CONFIRMED));
            assertEquals("PARTIAL_FAILURE", result.code());
            assertEquals(List.of("update_ai_document"), result.completed_steps());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted(); // do not leak the interrupt flag to the JUnit worker
        }
    }

    private static String validHistory(String toStatus) {
        return "{\"schemaVersion\":1,\"events\":[{\"eventId\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":null,"
                + "\"toStatus\":\"" + toStatus + "\",\"actorType\":\"ai\",\"pageVersion\":5}]}";
    }

    // --- helpers ---

    private static String reviewDoc() {
        return "{\"schemaVersion\":1,\"status\":\"review\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
    }

    private static DocumentStatusService service(FakeGateway gw) {
        return new DocumentStatusService(gw);
    }

    private static final class FakeProvider implements UserConfirmationProvider {
        final ConfirmationOutcome outcome;
        int callCount = 0;
        ConfirmationRequest lastRequest;

        FakeProvider(ConfirmationOutcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public ConfirmationResult confirm(ConfirmationRequest request) {
            callCount++;
            lastRequest = request;
            if (outcome == ConfirmationOutcome.CONFIRMED) {
                return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
            }
            return ConfirmationResult.of(outcome);
        }
    }

    private static final class FakeGateway implements ConfluenceGateway {
        String pageJson = "{\"id\":\"456\",\"title\":\"Doc\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":5}}";
        String documentValue = "{\"schemaVersion\":1,\"status\":\"draft\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
        int documentVersion = 1;
        boolean historyExists = false;
        String historyValue = "{\"schemaVersion\":1,\"events\":[]}";
        int historyVersion = 1;

        boolean documentNotFound = false;
        boolean failDocUpdate1With409 = false;
        boolean failDocUpdate2With409 = false;
        boolean failHistoryUpdateWith409 = false;
        boolean failHistoryUpdateWithError = false;

        boolean changeStateAfterConfirmation = false;
        String changedDocumentValue = null;
        String changedPageJson = null;
        boolean replacePendingAfterHistoryWrite = false;
        boolean interruptHistoryCreate = false;

        int getPageCount = 0;
        int docReadCount = 0;
        int docUpdateCount = 0;
        int historyUpdateCount = 0;
        int historyCreateCount = 0;
        final List<String> operations = new ArrayList<>();
        final List<JsonNode> docUpdates = new ArrayList<>();
        final List<JsonNode> historyUpdates = new ArrayList<>();

        @Override
        public String getPage(String pageId) throws IOException, InterruptedException {
            getPageCount++;
            if (changeStateAfterConfirmation && getPageCount >= 2 && changedPageJson != null) {
                return changedPageJson;
            }
            return pageJson;
        }

        @Override
        public String getContentProperty(String pageId, String key) throws IOException, InterruptedException {
            if ("ai-document".equals(key)) {
                docReadCount++;
                if (documentNotFound) {
                    throw new ConfluenceApiException(404);
                }
                String value = documentValue;
                if (changeStateAfterConfirmation && docReadCount >= 2 && changedDocumentValue != null) {
                    value = changedDocumentValue;
                }
                return propertyJson("201", key, documentVersion, value);
            }
            if ("ai-document-status-history".equals(key)) {
                if (!historyExists) {
                    throw new ConfluenceApiException(404);
                }
                return propertyJson("301", key, historyVersion, historyValue);
            }
            throw new IOException("Unexpected property " + key);
        }

        @Override
        public String createContentProperty(String pageId, String payload) throws IOException, InterruptedException {
            if (interruptHistoryCreate) {
                interruptHistoryCreate = false;
                throw new InterruptedException("simulated interruption during history creation");
            }
            JsonNode p = MAPPER.readTree(payload);
            String key = p.path("key").asText();
            if ("ai-document-status-history".equals(key)) {
                historyCreateCount++;
                historyExists = true;
                historyValue = p.path("value").toString();
                historyVersion = 1;
                operations.add("create_history");
                replacePendingIfRequested();
                return propertyJson("301", key, 1, historyValue);
            }
            throw new IOException("Unexpected create " + key);
        }

        @Override
        public String updateContentProperty(String pageId, String key, String payload) throws IOException, InterruptedException {
            JsonNode p = MAPPER.readTree(payload);
            if ("ai-document".equals(key)) {
                docUpdateCount++;
                if (docUpdateCount == 1 && failDocUpdate1With409) {
                    throw new ConfluenceApiException(409);
                }
                if (docUpdateCount == 2 && failDocUpdate2With409) {
                    throw new ConfluenceApiException(409);
                }
                documentValue = p.path("value").toString();
                documentVersion++;
                docUpdates.add(p.path("value").deepCopy());
                operations.add("update_ai_document");
                return propertyJson("201", key, documentVersion, documentValue);
            }
            if ("ai-document-status-history".equals(key)) {
                historyUpdateCount++;
                if (failHistoryUpdateWith409) {
                    throw new ConfluenceApiException(409);
                }
                if (failHistoryUpdateWithError) {
                    throw new IOException("Simulated history write failure");
                }
                historyValue = p.path("value").toString();
                historyVersion++;
                historyUpdates.add(p.path("value").deepCopy());
                operations.add("update_history");
                replacePendingIfRequested();
                return propertyJson("301", key, historyVersion, historyValue);
            }
            throw new IOException("Unexpected update " + key);
        }

        @Override
        public String createPage(String payload) {
            throw new UnsupportedOperationException("Not used in status transitions");
        }

        @Override
        public String updatePage(String pageId, String jsonPayload) {
            throw new UnsupportedOperationException("Not used in status transitions");
        }

        @Override
        public String listChildPages(String parentPageId, int start, int limit) {
            throw new UnsupportedOperationException("Not used in status transitions");
        }

        @Override
        public String listAttachments(String pageId, int start, int limit) {
            throw new UnsupportedOperationException("Not used in status transitions");
        }

        @Override
        public String absoluteConfluenceUrl(String url) {
            return url;
        }

        private void replacePendingIfRequested() {
            if (!replacePendingAfterHistoryWrite) return;
            try {
                com.fasterxml.jackson.databind.node.ObjectNode doc =
                        (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(documentValue);
                if (doc.has("pendingStatusEvent") && doc.get("pendingStatusEvent").isObject()) {
                    ((com.fasterxml.jackson.databind.node.ObjectNode) doc.get("pendingStatusEvent"))
                            .put("eventId", "foreign-event-id");
                    documentValue = doc.toString();
                }
            } catch (Exception ignored) { }
        }

        private static String propertyJson(String id, String key, int version, String value) {
            return "{\"id\":\"" + id + "\",\"key\":\"" + key
                    + "\",\"version\":{\"number\":" + version + "},\"value\":" + value + "}";
        }
    }
}
