package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.config.PublishTarget;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.PublishDocumentResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link PublicationService} (design phase 3.2).
 *
 * <p>All tests use a fake gateway and a fake confirmation provider — no
 * Confluence, no MCP client, no real Elicitation, no sleeps.
 */
class PublicationServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PAGE_ID = "456";
    private static final String TARGET_ID = "789";
    private static final String SPACE = "SPC";
    private static final String ORIGINAL_PARENT = "222";

    // --- Предварительные проверки ---

    @Test
    void unmanagedDocumentIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentNotFound = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("DOCUMENT_NOT_MANAGED", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void corruptedMetadataIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = "{\"schemaVersion\":1,\"status\":\"approved\",\"currentPageVersion\":5}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("INVALID_DOCUMENT_METADATA", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void corruptedHistoryIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.historyExists = true;
        gw.historyValue = "{\"schemaVersion\":1,\"events\":{\"unexpected\":true}}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("INVALID_STATUS_HISTORY", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void statusNotApprovedIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = docWithStatus("review");

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("INVALID_STATUS", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void pendingStatusEventIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = approvedDoc()
                .replace("\"updatedAt\":\"2026-01-01T00:00:00Z\"",
                        "\"updatedAt\":\"2026-01-01T00:00:00Z\","
                                + "\"pendingStatusEvent\":{\"eventId\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                                + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":\"review\","
                                + "\"toStatus\":\"approved\",\"actorType\":\"user-confirmed\",\"pageVersion\":5}");

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PENDING_OPERATION_EXISTS", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void pendingPublicationIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.documentValue = approvedDoc()
                .replace("\"updatedAt\":\"2026-01-01T00:00:00Z\"",
                        "\"updatedAt\":\"2026-01-01T00:00:00Z\","
                                + "\"pendingPublication\":{\"operationId\":\"other-op\"}");

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PENDING_OPERATION_EXISTS", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void missingPublishTargetsIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        PublicationService svc = new PublicationService(gw, List.of());

        PublishDocumentResult result = svc.publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PUBLISH_TARGETS_NOT_CONFIGURED", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void targetNotInAllowlistIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        PublicationService svc = new PublicationService(gw,
                List.of(new PublishTarget(SPACE, "999")));

        PublishDocumentResult result = svc.publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PUBLISH_TARGET_NOT_ALLOWED", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void targetPageNotFoundIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.targetNotFound = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("TARGET_PAGE_NOT_FOUND", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void targetNotAPageIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.targetType = "blogpost";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("TARGET_NOT_A_PAGE", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void targetInDifferentSpaceIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.targetSpace = "OTHER";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("TARGET_SPACE_MISMATCH", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void movingUnderItselfIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        PublicationService svc = new PublicationService(gw,
                List.of(new PublishTarget(SPACE, PAGE_ID)));

        PublishDocumentResult result = svc.publishDocument(PAGE_ID, SPACE, PAGE_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("INVALID_HIERARCHY", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void movingUnderADescendantIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        // The target is a direct child of the page → a descendant.
        gw.children.put(PAGE_ID, new ArrayList<>(List.of(TARGET_ID)));

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("INVALID_HIERARCHY", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    // --- Elicitation ---

    @Test
    void confirmedPublishesSuccessfully() throws Exception {
        FakeGateway gw = new FakeGateway();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.CONFIRMED);

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID, provider);

        assertTrue(result.success());
        assertEquals("OK", result.code());
        assertEquals("approved", result.from_status());
        assertEquals("published", result.to_status());
        assertEquals(6, result.page_version(), "version must be original + 1");
        assertNotNull(result.operation_id());
        assertNotNull(result.event_id());
        assertEquals("CONFIRMED", result.confirmation_outcome());
        assertEquals(1, provider.callCount);
        assertEquals(1, gw.updatePageCount, "exactly one PUT");
        assertEquals(5, gw.docUpdateCount, "set pending + 2 stage updates + update status + clear pending");
        assertEquals(1, gw.historyUpdateCount, "history appended");
        // The final document must be published and free of the pending marker.
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertEquals("published", finalDoc.path("status").asText());
        assertTrue(finalDoc.has("publishedAt"));
        assertFalse(finalDoc.has("pendingPublication"), "pending marker must be cleared");
    }

    @Test
    void declinedConfirmationStopsWithoutWrites() throws Exception {
        assertNonConfirmedStops(ConfirmationOutcome.DECLINED_BY_USER);
    }

    @Test
    void cancelledConfirmationStopsWithoutWrites() throws Exception {
        assertNonConfirmedStops(ConfirmationOutcome.CANCELLED_BY_USER);
    }

    @Test
    void timeoutConfirmationStopsWithoutWrites() throws Exception {
        assertNonConfirmedStops(ConfirmationOutcome.CONFIRMATION_TIMEOUT);
    }

    @Test
    void unavailableConfirmationStopsWithoutWrites() throws Exception {
        assertNonConfirmedStops(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);
    }

    @Test
    void incompleteConfirmationStopsWithoutWrites() throws Exception {
        assertNonConfirmedStops(ConfirmationOutcome.CONFIRMATION_INCOMPLETE);
    }

    @Test
    void failedConfirmationStopsWithoutWrites() throws Exception {
        assertNonConfirmedStops(ConfirmationOutcome.CONFIRMATION_FAILED);
    }

    private void assertNonConfirmedStops(ConfirmationOutcome outcome) throws Exception {
        FakeGateway gw = new FakeGateway();
        FakeProvider provider = new FakeProvider(outcome);

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID, provider);

        assertFalse(result.success());
        assertEquals(outcome.name(), result.code());
        assertEquals(outcome.name(), result.confirmation_outcome());
        assertEquals(1, provider.callCount);
        assertEquals(0, gw.docUpdateCount, "no writes after a non-confirmed outcome");
        assertEquals(0, gw.updatePageCount);
        assertEquals(0, gw.historyUpdateCount);
        assertEquals(0, gw.historyCreateCount);
    }

    // --- Конкурентность ---

    @Test
    void pageVersionChangedDuringElicitationStops() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.changeStateAfterConfirmation = true;
        gw.changedPageVersion = 6;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("STATE_CHANGED_AFTER_CONFIRMATION", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void statusChangedDuringElicitationStops() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.changeStateAfterConfirmation = true;
        gw.changedDocumentValue = docWithStatus("review");

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("STATE_CHANGED_AFTER_CONFIRMATION", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void foreignPendingMarkerDuringElicitationStops() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.changeStateAfterConfirmation = true;
        gw.changedDocumentValue = approvedDoc()
                .replace("\"updatedAt\":\"2026-01-01T00:00:00Z\"",
                        "\"updatedAt\":\"2026-01-01T00:00:00Z\","
                                + "\"pendingPublication\":{\"operationId\":\"other-op\"}");

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("STATE_CHANGED_AFTER_CONFIRMATION", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    @Test
    void casPendingConflictStopsWithoutPut() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failDocUpdate1With409 = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("CONFLICT_409", result.code());
        assertNotNull(result.operation_id());
        assertNotNull(result.event_id());
        assertTrue(result.retryable(), "no writes completed — safe to retry");
        assertEquals(0, gw.updatePageCount, "no PUT after a CAS conflict");
    }

    @Test
    void clearDoesNotRemoveForeignMarker() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        // The foreign marker must NOT have been removed.
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "foreign marker must be preserved");
        assertEquals("foreign-op", finalDoc.path("pendingPublication").path("operationId").asText());
    }

    @Test
    void missingOperationIdIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "{\"eventId\":\"evt-1\"}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
    }

    @Test
    void missingEventIdIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "{\"operationId\":\"op-1\"}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
    }

    @Test
    void nullOperationIdIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "{\"operationId\":null,\"eventId\":\"evt-1\"}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
    }

    @Test
    void nullEventIdIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "{\"operationId\":\"op-1\",\"eventId\":null}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
    }

    @Test
    void emptyOperationIdIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "{\"operationId\":\"\",\"eventId\":\"evt-1\"}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
    }

    @Test
    void emptyEventIdIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "{\"operationId\":\"op-1\",\"eventId\":\"\"}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
    }

    @Test
    void mismatchedEventIdIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "{\"operationId\":\"op-1\",\"eventId\":\"different-evt\"}";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
        assertEquals("different-evt", finalDoc.path("pendingPublication").path("eventId").asText());
    }

    @Test
    void pendingPublicationNotObjectIsRejected() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.replacePendingAfterStatusWrite = true;
        gw.customMarkerJson = "\"just-a-string\"";

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "marker must be preserved");
    }

    // --- Перемещение и проверка ---

    @Test
    void putPayloadPreservesIdentityAndMovesToTarget() throws Exception {
        FakeGateway gw = new FakeGateway();

        service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID, new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertEquals(1, gw.updatePagePayloads.size());
        JsonNode payload = gw.updatePagePayloads.get(0);
        assertEquals(PAGE_ID, payload.path("id").asText());
        assertEquals("page", payload.path("type").asText());
        assertEquals("Doc", payload.path("title").asText());
        assertEquals(SPACE, payload.path("space").path("key").asText());
        assertEquals("<p>body</p>", payload.path("body").path("storage").path("value").asText());
        assertEquals("storage", payload.path("body").path("storage").path("representation").asText());
        assertEquals(TARGET_ID, payload.path("ancestors").get(0).path("id").asText());
        assertEquals(6, payload.path("version").path("number").asInt());
    }

    @Test
    void successfulMoveUpdatesHierarchy() throws Exception {
        FakeGateway gw = new FakeGateway();

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertTrue(result.success());
        assertFalse(gw.children.get(ORIGINAL_PARENT).contains(PAGE_ID),
                "original parent must no longer contain the page");
        assertTrue(gw.children.get(TARGET_ID).contains(PAGE_ID),
                "target parent must contain the page");
    }

    @Test
    void pageFoundOnLastPaginationPage() throws Exception {
        FakeGateway gw = new FakeGateway();
        // The target parent already has 149 children; after the move the page
        // becomes the 150th, i.e. on the second (last) page of 100.
        List<String> many = new ArrayList<>();
        for (int i = 1; i <= 149; i++) {
            many.add("child-" + i);
        }
        gw.children.put(TARGET_ID, many);

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertTrue(result.success(), "the page must be found on the last page of results");
    }

    @Test
    void paginationErrorIsNotTreatedAsAbsence() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failChildCheckAfterMove = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertTrue(result.error_message().contains("target parent"),
                "the failure must be a verification error, not 'page not found'");
        assertEquals(1, gw.updatePageCount, "the PUT was performed");
    }

    @Test
    void changedTitleAfterMoveFailsVerification() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.changeTitleAfterMove = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(2, gw.docUpdateCount, "set pending + stage update to move_attempted");
        assertEquals(0, gw.historyUpdateCount, "no history write after a failed verification");
    }

    @Test
    void bothContentPropertiesArePreserved() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.historyExists = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertTrue(result.success());
        // ai-document is present and valid; history was appended (still valid).
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertEquals("published", finalDoc.path("status").asText());
        JsonNode finalHistory = MAPPER.readTree(gw.historyValue);
        assertEquals(4, finalHistory.path("events").size(), "one new event appended to the 3 existing");
        assertEquals("published", finalHistory.path("events").get(3).path("toStatus").asText());
    }

    @Test
    void attachmentsArePreserved() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.attachments.add(attachment("900", "file.pdf", 2));
        gw.attachments.add(attachment("901", "notes.txt", 1));

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertTrue(result.success());
    }

    @Test
    void attachmentReadErrorStopsPublication() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failAttachments = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("ATTACHMENTS_READ_FAILED", result.code());
        assertEquals(0, gw.docUpdateCount);
        assertEquals(0, gw.updatePageCount);
    }

    // --- Частичные отказы ---

    @Test
    void putTimeoutIsPartialFailureAndPreservesMarker() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failUpdatePageWithError = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(1, gw.updatePageCount, "no automatic retry");
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "pending marker must be preserved");
        assertEquals(List.of("set_pending_publication"), result.completed_steps());
    }

    @Test
    void put5xxIsPartialFailureAndPreservesMarker() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failUpdatePage = true;
        gw.updatePageStatus = 503;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(1, gw.updatePageCount, "no automatic retry");
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "pending marker must be preserved");
    }

    @Test
    void getPageAfterPutErrorIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failGetPageAfterMove = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(1, gw.updatePageCount);
        assertEquals(1, gw.docUpdateCount, "only the set-pending write happened before the move");
        assertEquals(0, gw.historyUpdateCount, "no history write after a failed verification");
    }

    @Test
    void parentCheckErrorAfterMoveIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failChildCheckAfterMove = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(1, gw.updatePageCount);
    }

    @Test
    void contentPropertyCheckErrorAfterMoveIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failDocReadAfterMove = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(1, gw.updatePageCount);
        assertEquals(1, gw.docUpdateCount, "only the set-pending write happened before the move");
        assertEquals(0, gw.historyUpdateCount, "no history write after a failed verification");
    }

    @Test
    void attachmentCheckErrorAfterMoveIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failAttachmentsAfterMove = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(1, gw.updatePageCount);
        assertEquals(2, gw.docUpdateCount, "set pending + stage update to move_attempted");
        assertEquals(0, gw.historyUpdateCount, "no history write after a failed verification");
    }

    @Test
    void casStatusUpdateErrorIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failDocUpdate2WithError = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(List.of("set_pending_publication", "move_page", "verify_publication"),
                result.completed_steps());
        assertEquals(0, gw.historyUpdateCount, "no history write after the status update failed");
        assertEquals(4, gw.docUpdateCount, "set pending + 2 stage updates + update status");
    }

    @Test
    void casHistoryAppendErrorIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.historyExists = true;
        gw.failHistoryUpdateWithError = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(List.of("set_pending_publication", "move_page", "verify_publication",
                "update_status_published"), result.completed_steps());
    }

    @Test
    void casClearPendingErrorIsPartialFailure() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failDocUpdate3WithError = true;

        PublishDocumentResult result = service(gw).publishDocument(PAGE_ID, SPACE, TARGET_ID,
                new FakeProvider(ConfirmationOutcome.CONFIRMED));

        assertFalse(result.success());
        assertEquals("PARTIAL_FAILURE", result.code());
        assertEquals(List.of("set_pending_publication", "move_page", "verify_publication",
                "update_status_published", "append_history_event"), result.completed_steps());
        assertEquals(5, gw.docUpdateCount, "set pending + 2 stage updates + update status + clear pending");
        JsonNode finalDoc = MAPPER.readTree(gw.documentValue);
        assertTrue(finalDoc.has("pendingPublication"), "pending marker must remain on a failed clear");
    }

    // --- helpers ---

    private static PublicationService service(FakeGateway gw) {
        return new PublicationService(gw, List.of(new PublishTarget(SPACE, TARGET_ID)));
    }

    private static String approvedDoc() {
        return "{\"schemaVersion\":1,\"status\":\"approved\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\","
                + "\"approvedPageVersion\":5,\"approvedAt\":\"2026-01-01T00:00:00Z\"}";
    }

    private static String docWithStatus(String status) {
        if ("approved".equals(status)) {
            return approvedDoc();
        }
        return "{\"schemaVersion\":1,\"status\":\"" + status + "\",\"currentPageVersion\":5,"
                + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\"}";
    }

    private static String approvedHistory() {
        return "{\"schemaVersion\":1,\"events\":["
                + "{\"eventId\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":null,"
                + "\"toStatus\":\"draft\",\"actorType\":\"ai\",\"pageVersion\":1},"
                + "{\"eventId\":\"bbbbbbbb-cccc-dddd-eeee-ffffffffffff\","
                + "\"timestamp\":\"2026-01-02T00:00:00Z\",\"fromStatus\":\"draft\","
                + "\"toStatus\":\"review\",\"actorType\":\"ai\",\"pageVersion\":3},"
                + "{\"eventId\":\"cccccccc-dddd-eeee-ffff-000000000000\","
                + "\"timestamp\":\"2026-01-03T00:00:00Z\",\"fromStatus\":\"review\","
                + "\"toStatus\":\"approved\",\"actorType\":\"user-confirmed\",\"pageVersion\":5}]}";
    }

    private static String attachment(String id, String title, int version) {
        return "{\"id\":\"" + id + "\",\"title\":\"" + title + "\","
                + "\"version\":{\"number\":" + version + "},\"container\":{\"id\":\"" + PAGE_ID + "\"}}";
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
                return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept",
                        Map.of("decision", "confirm"));
            }
            return ConfirmationResult.of(outcome);
        }
    }

    private static final class FakeGateway implements ConfluenceGateway {
        // Document page
        String pageTitle = "Doc";
        String spaceKey = SPACE;
        int pageVersion = 5;
        String bodyValue = "<p>body</p>";
        String bodyRepresentation = "storage";
        List<String> ancestors = new ArrayList<>(List.of("111", ORIGINAL_PARENT));

        // Target parent page
        String targetSpace = SPACE;
        String targetType = "page";
        boolean targetNotFound = false;

        // Hierarchy: parent -> children
        final Map<String, List<String>> children = new HashMap<>();

        // ai-document
        String documentValue = approvedDoc();
        int documentVersion = 1;
        boolean documentNotFound = false;

        // history
        boolean historyExists = true;
        String historyValue = approvedHistory();
        int historyVersion = 1;

        // attachments
        final List<String> attachments = new ArrayList<>();
        boolean failAttachments = false;

        // confirmation-time state change
        boolean changeStateAfterConfirmation = false;
        String changedDocumentValue = null;
        int changedPageVersion = -1;

        // post-move mutations / failures
        boolean changeTitleAfterMove = false;
        boolean failGetPageAfterMove = false;
        boolean failChildCheckAfterMove = false;
        boolean failDocReadAfterMove = false;
        boolean failAttachmentsAfterMove = false;
        boolean replacePendingAfterStatusWrite = false;
        String customMarkerJson = null;

        // CAS / PUT failure injection
        boolean failDocUpdate1With409 = false;
        boolean failDocUpdate2WithError = false;
        boolean failDocUpdate3WithError = false;
        boolean failHistoryUpdateWithError = false;
        boolean failUpdatePage = false;
        int updatePageStatus = 500;
        boolean failUpdatePageWithError = false;

        // counters
        int getPageCount = 0;
        int docReadCount = 0;
        int docUpdateCount = 0;
        int historyUpdateCount = 0;
        int historyCreateCount = 0;
        int updatePageCount = 0;
        final List<JsonNode> updatePagePayloads = new ArrayList<>();

        FakeGateway() {
            children.put(ORIGINAL_PARENT, new ArrayList<>(List.of(PAGE_ID)));
            children.put(TARGET_ID, new ArrayList<>());
        }

        @Override
        public String getPage(String pageId) throws IOException, InterruptedException {
            getPageCount++;
            if (failGetPageAfterMove && updatePageCount > 0) {
                throw new ConfluenceApiException(500);
            }
            if (PAGE_ID.equals(pageId)) {
                int version = pageVersion;
                if (changeStateAfterConfirmation && getPageCount >= 2 && changedPageVersion > 0) {
                    version = changedPageVersion;
                }
                String title = pageTitle;
                if (changeTitleAfterMove && updatePageCount > 0) {
                    title = "Changed Title";
                }
                ObjectNode page = MAPPER.createObjectNode();
                page.put("id", PAGE_ID);
                page.put("type", "page");
                page.put("title", title);
                page.putObject("space").put("key", spaceKey);
                page.putObject("version").put("number", version);
                page.putObject("body").putObject("storage")
                        .put("value", bodyValue).put("representation", bodyRepresentation);
                ArrayNode anc = page.putArray("ancestors");
                for (String a : ancestors) {
                    anc.addObject().put("id", a);
                }
                return page.toString();
            }
            if (TARGET_ID.equals(pageId)) {
                if (targetNotFound) {
                    throw new ConfluenceApiException(404);
                }
                ObjectNode page = MAPPER.createObjectNode();
                page.put("id", TARGET_ID);
                page.put("type", targetType);
                page.put("title", "Target");
                page.putObject("space").put("key", targetSpace);
                page.putObject("version").put("number", 1);
                return page.toString();
            }
            throw new ConfluenceApiException(404);
        }

        @Override
        public String getContentProperty(String pageId, String key) throws IOException, InterruptedException {
            if ("ai-document".equals(key)) {
                docReadCount++;
                if (documentNotFound) {
                    throw new ConfluenceApiException(404);
                }
                if (failDocReadAfterMove && updatePageCount > 0) {
                    throw new ConfluenceApiException(500);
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
            JsonNode p = MAPPER.readTree(payload);
            String key = p.path("key").asText();
            if ("ai-document-status-history".equals(key)) {
                historyCreateCount++;
                historyExists = true;
                historyValue = p.path("value").toString();
                historyVersion = 1;
                return propertyJson("301", key, 1, historyValue);
            }
            throw new IOException("Unexpected create " + key);
        }

        @Override
        public String updateContentProperty(String pageId, String key, String payload)
                throws IOException, InterruptedException {
            JsonNode p = MAPPER.readTree(payload);
            if ("ai-document".equals(key)) {
                docUpdateCount++;
                if (docUpdateCount == 1 && failDocUpdate1With409) {
                    throw new ConfluenceApiException(409);
                }
                if (docUpdateCount == 4 && failDocUpdate2WithError) {
                    throw new IOException("Simulated status update failure");
                }
                if (docUpdateCount == 5 && failDocUpdate3WithError) {
                    throw new IOException("Simulated clear-pending failure");
                }
                documentValue = p.path("value").toString();
                documentVersion++;
                if (replacePendingAfterStatusWrite && docUpdateCount == 4) {
                    ObjectNode doc = (ObjectNode) MAPPER.readTree(documentValue);
                    if (customMarkerJson != null) {
                        doc.set("pendingPublication", MAPPER.readTree(customMarkerJson));
                    } else {
                        ObjectNode pending = doc.putObject("pendingPublication");
                        pending.put("operationId", "foreign-op");
                    }
                    documentValue = doc.toString();
                }
                return propertyJson("201", key, documentVersion, documentValue);
            }
            if ("ai-document-status-history".equals(key)) {
                historyUpdateCount++;
                if (failHistoryUpdateWithError) {
                    throw new IOException("Simulated history write failure");
                }
                historyValue = p.path("value").toString();
                historyVersion++;
                return propertyJson("301", key, historyVersion, historyValue);
            }
            throw new IOException("Unexpected update " + key);
        }

        @Override
        public String createPage(String payload) {
            throw new UnsupportedOperationException("Not used in publication");
        }

        @Override
        public String updatePage(String pageId, String jsonPayload) throws IOException, InterruptedException {
            updatePageCount++;
            updatePagePayloads.add(MAPPER.readTree(jsonPayload));
            if (failUpdatePageWithError) {
                throw new IOException("Simulated PUT timeout");
            }
            if (failUpdatePage) {
                throw new ConfluenceApiException(updatePageStatus);
            }
            // Simulate the move: remove the page from every parent, add it to the target.
            String targetParent = MAPPER.readTree(jsonPayload)
                    .path("ancestors").get(0).path("id").asText();
            for (List<String> kids : children.values()) {
                kids.remove(pageId);
            }
            children.computeIfAbsent(targetParent, k -> new ArrayList<>()).add(pageId);
            pageVersion++;
            return getPage(pageId);
        }

        @Override
        public String listChildPages(String parentPageId, int start, int limit)
                throws IOException, InterruptedException {
            if (failChildCheckAfterMove && updatePageCount > 0) {
                throw new ConfluenceApiException(500);
            }
            List<String> kids = children.getOrDefault(parentPageId, List.of());
            int from = Math.min(start, kids.size());
            int to = Math.min(start + limit, kids.size());
            List<String> page = kids.subList(from, to);
            ArrayNode results = MAPPER.createArrayNode();
            for (String id : page) {
                results.addObject().put("id", id);
            }
            ObjectNode resp = MAPPER.createObjectNode();
            resp.set("results", results);
            resp.put("size", page.size());
            resp.put("limit", limit);
            resp.put("start", start);
            return resp.toString();
        }

        @Override
        public String listAttachments(String pageId, int start, int limit)
                throws IOException, InterruptedException {
            if (failAttachments) {
                throw new ConfluenceApiException(500);
            }
            if (failAttachmentsAfterMove && updatePageCount > 0) {
                throw new ConfluenceApiException(500);
            }
            int from = Math.min(start, attachments.size());
            int to = Math.min(start + limit, attachments.size());
            List<String> page = attachments.subList(from, to);
            ArrayNode results = MAPPER.createArrayNode();
            for (String att : page) {
                results.add(MAPPER.readTree(att));
            }
            ObjectNode resp = MAPPER.createObjectNode();
            resp.set("results", results);
            resp.put("size", page.size());
            resp.put("limit", limit);
            resp.put("start", start);
            return resp.toString();
        }

        @Override
        public String absoluteConfluenceUrl(String url) {
            return url;
        }

        private static String propertyJson(String id, String key, int version, String value) {
            return "{\"id\":\"" + id + "\",\"key\":\"" + key
                    + "\",\"version\":{\"number\":" + version + "},\"value\":" + value + "}";
        }
    }
}
