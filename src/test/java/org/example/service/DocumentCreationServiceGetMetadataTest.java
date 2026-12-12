
package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DocumentCreationServiceGetMetadataTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String PAGE_ID = "456";
    private static final String DOCUMENT_PROPERTY = "ai-document";
    private static final String HISTORY_PROPERTY = "ai-document-status-history";

    @Test
    void getDocumentMetadataReturnsCompleteMetadataForManagedDocument()
            throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, validHistory());

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertEquals(PAGE_ID, result.path("page_id").asText());
        assertTrue(result.path("is_managed_document").asBoolean());
        assertTrue(result.path("version_consistent").asBoolean());
        assertEquals("draft", result.path("status").asText());

        assertTrue(result.path("document_metadata").isObject());
        assertEquals(1,
                result.path("document_metadata").path("schemaVersion").asInt());

        assertTrue(result.path("pending_status_event").isObject());
        assertTrue(result.path("pending_publication").isObject());
    }

    @Test
    void getDocumentMetadataReturnsIsManagedDocumentFalseForUnmanagedDocument()
            throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.propertyErrorStatus = 404;

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertEquals(PAGE_ID, result.path("page_id").asText());
        assertFalse(result.path("is_managed_document").asBoolean());
    }

    @Test
    void getDocumentMetadataHandlesHttpErrorWhenReadingPage() {
        FakeClient client = new FakeClient();
        client.pageErrorStatus = 404;

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        ConfluenceApiException exception = assertThrows(
                ConfluenceApiException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertEquals(404, exception.statusCode());
    }

    @Test
    void getDocumentMetadataReturnsIsManagedDocumentFalseForHttp404OnPropertyRead()
            throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.propertyErrorStatus = 404;

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertFalse(result.path("is_managed_document").asBoolean());
    }

    @Test
    void getDocumentMetadataHandlesHttpErrorWhenReadingPropertyWith403() throws IOException {
        assertPropertyHttpError(403);
    }

    @Test
    void getDocumentMetadataHandlesHttpErrorWhenReadingPropertyWith401() throws IOException {
        assertPropertyHttpError(401);
    }

    @Test
    void getDocumentMetadataHandlesHttpErrorWhenReadingPropertyWith429() throws IOException {
        assertPropertyHttpError(429);
    }

    @Test
    void getDocumentMetadataHandlesIOExceptionWhenReadingProperty() throws IOException {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.propertyIOException = true;

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );
    }

    @Test
    void getDocumentMetadataHandlesMissingCurrentPageVersion() throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.remove("currentPageVersion");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertTrue(exception.getMessage().contains("currentPageVersion"));
    }

    @Test
    void getDocumentMetadataRejectsSchemaVersionTwo() throws Exception {
        assertNumericFieldRejected("schemaVersion", 2);
    }

    @Test
    void getDocumentMetadataRejectsStringSchemaVersion() throws Exception {
        assertNumericFieldRejected("schemaVersion", "1");
    }

    @Test
    void getDocumentMetadataRejectsFractionalSchemaVersion() throws Exception {
        assertNumericFieldRejected("schemaVersion", 1.5);
    }

    @Test
    void getDocumentMetadataRejectsIntegralDoubleSchemaVersion() throws Exception {
        // 1.0 — дробный тип, должен отклоняться даже при целом значении
        assertNumericFieldRejected("schemaVersion", 1.0);
    }

    @Test
    void getDocumentMetadataRejectsSchemaVersionAboveIntegerMaxValue() throws Exception {
        // 4294967297 = 2^32 + 1; при усечении через intValue() получается 1.
        assertNumericFieldRejected("schemaVersion", 4294967297L);
    }

    @Test
    void getDocumentMetadataRejectsSchemaVersionBelowIntegerMinValue() throws Exception {
        // -2147483649 = Integer.MIN_VALUE - 1; при усечении intValue() даёт Integer.MAX_VALUE
        assertNumericFieldRejected("schemaVersion", -2147483649L);
    }

    @Test
    void getDocumentMetadataRejectsZeroTemplatePageVersion() throws Exception {
        assertNumericFieldRejected("templatePageVersion", 0);
    }

    @Test
    void getDocumentMetadataRejectsNegativeTemplatePageVersion() throws Exception {
        assertNumericFieldRejected("templatePageVersion", -5);
    }

    @Test
    void getDocumentMetadataRejectsZeroCurrentPageVersion() throws Exception {
        assertNumericFieldRejected("currentPageVersion", 0);
    }

    @Test
    void getDocumentMetadataRejectsNegativeCurrentPageVersion() throws Exception {
        assertNumericFieldRejected("currentPageVersion", -5);
    }

    @Test
    void getDocumentMetadataAcceptsCurrentPageVersionAtIntegerMaxValue()
            throws Exception {
        // Граничное значение диапазона int должно приниматься, а не отклоняться как переполнение
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.put("currentPageVersion", Integer.MAX_VALUE);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, validHistory());

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        assertEquals(
            Integer.MAX_VALUE,
            result.path("document_metadata")
                  .path("currentPageVersion").asInt()
        );
    }

    @Test
    void getDocumentMetadataRejectsMissingPageVersion() {
        // null — в ответе нет блока version вовсе
        assertInvalidPageVersionRejected(null);
    }

    @Test
    void getDocumentMetadataRejectsNullPageVersion() {
        assertInvalidPageVersionRejected("null");
    }

    @Test
    void getDocumentMetadataRejectsStringPageVersion() {
        // Строка "7" не должна неявно конвертироваться в 7
        assertInvalidPageVersionRejected("\"7\"");
    }

    @Test
    void getDocumentMetadataRejectsFractionalPageVersion() {
        // Дробное число: asInt(0) усекло бы его до 7 и пропустило бы версию
        assertInvalidPageVersionRejected("7.5");
    }

    @Test
    void getDocumentMetadataRejectsWholeFloatingPointPageVersion() {
        // 7.0 — плавающий тип, должен отклоняться даже при целом значении
        assertInvalidPageVersionRejected("7.0");
    }

    @Test
    void getDocumentMetadataRejectsZeroPageVersion() {
        assertInvalidPageVersionRejected("0");
    }

    @Test
    void getDocumentMetadataRejectsNegativePageVersion() {
        assertInvalidPageVersionRejected("-3");
    }

    @Test
    void getDocumentMetadataRejectsPageVersionAboveIntegerMaxValue() {
        // 2147483648 = Integer.MAX_VALUE + 1: помещается в long, но не в int; asInt()/intValue() усекли бы его
        assertInvalidPageVersionRejected("2147483648");
    }

    @Test
    void getDocumentMetadataRejectsPageVersionBelowIntegerMinValue() {
        // -2147483649 = Integer.MIN_VALUE - 1: усечение intValue() дало бы положительное значение
        assertInvalidPageVersionRejected("-2147483649");
    }

    @Test
    void getDocumentMetadataRejectsHugeBigIntegerPageVersion() {
        // 2^64 + 1: не помещается даже в long (BigIntegerNode); asInt(0) усекло бы его до 1
        assertInvalidPageVersionRejected("18446744073709551617");
    }

    @Test
    void getDocumentMetadataReportsInconsistentVersionWhenPageVersionDiffers() throws Exception {
        // Страница версии 7, currentPageVersion = 5: инструмент должен вернуть version_consistent=false,
        // а не бросать исключение (несоответствие — диагностический сигнал для агента)
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.put("currentPageVersion", 5);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, validHistory());

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        assertFalse(result.path("version_consistent").asBoolean());
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithoutEventId() throws Exception {
        assertPendingStatusEventRejected("eventId", null);
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithNonUuidEventId() throws Exception {
        assertPendingStatusEventRejected("eventId", "not-a-uuid");
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithShortenedUuidGroups() throws Exception {
        // Сокращённые группы: UUID.fromString() такое принимает, канонический формат 8-4-4-4-12 обязателен
        assertPendingStatusEventRejected("eventId", "1-1-1-1-1");
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithoutTimestamp() throws Exception {
        assertPendingStatusEventRejected("timestamp", null);
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithInvalidTimestamp() throws Exception {
        assertPendingStatusEventRejected("timestamp", "not-a-date");
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithNonStringFromStatus() throws Exception {
        assertPendingStatusEventRejected("fromStatus", 42);
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithoutToStatus() throws Exception {
        assertPendingStatusEventRejected("toStatus", null);
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithUnknownToStatus() throws Exception {
        // "archived" явно запрещён спецификацией как статус документа
        assertPendingStatusEventRejected("toStatus", "archived");
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithoutActorType() throws Exception {
        assertPendingStatusEventRejected("actorType", null);
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithInvalidActorType() throws Exception {
        assertPendingStatusEventRejected("actorType", "user");
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithoutPageVersion() throws Exception {
        assertPendingStatusEventRejected("pageVersion", null);
    }

    @Test
    void getDocumentMetadataRejectsPendingStatusEventWithStringPageVersion() throws Exception {
        // Строка "7" не должна неявно конвертироваться в 7
        assertPendingStatusEventRejected("pageVersion", "7");
    }

    @Test
    void getDocumentMetadataRejectsNonObjectPendingStatusEvent() throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.put("pendingStatusEvent", "draft");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertTrue(exception.getMessage().contains("pendingStatusEvent"));
    }

    @Test
    void getDocumentMetadataRejectsPendingPublicationWithoutOperationId() throws Exception {
        assertPendingPublicationRejected("operationId", null);
    }

    @Test
    void getDocumentMetadataRejectsPendingPublicationWithNonStringOperationId() throws Exception {
        assertPendingPublicationRejected("operationId", 12345);
    }

    // ==================== P1: сверка истории статусов (§6, §7) ====================

    @Test
    void getDocumentMetadataAcceptsConsistentStatusHistory() throws Exception {
        // toStatus последней записи совпадает с текущим status, eventId pending-события в истории — успех
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, validHistory());

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        // §7: история существует, непуста и все проверки пройдены — history_consistent=true
        assertTrue(result.path("history_consistent").asBoolean(false));
        assertFalse(result.has("diagnostics"));
    }

    @Test
    void getDocumentMetadataAcceptsMultiEventHistoryMatchingCurrentStatus() throws Exception {
        // История из двух событий (создание + переход), toStatus последней записи == текущий status 'review'
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.remove("pendingStatusEvent");
        metadata.put("status", "review");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        ObjectNode history = MAPPER.createObjectNode();
        history.put("schemaVersion", 1);
        ArrayNode events = history.putArray("events");
        ObjectNode first = events.addObject();
        first.put("eventId", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        first.put("timestamp", "2026-11-22T10:00:00Z");
        first.putNull("fromStatus");
        first.put("toStatus", "draft");
        first.put("actorType", "ai");
        first.put("pageVersion", 7);
        ObjectNode second = events.addObject();
        second.put("eventId", "11111111-2222-3333-4444-555555555555");
        second.put("timestamp", "2026-11-22T10:00:00Z");
        second.put("fromStatus", "draft");
        second.put("toStatus", "review");
        second.put("actorType", "ai");
        second.put("pageVersion", 7);
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        // §7: история существует, непуста и все проверки пройдены — history_consistent=true
        assertTrue(result.path("history_consistent").asBoolean(false));
        assertFalse(result.has("diagnostics"));
    }

    @Test
    void getDocumentMetadataRejectsHistoryLastToStatusMismatch() throws Exception {
        // toStatus последней записи ('review') отличается от текущего status ('draft') — диагностическая ошибка
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());

        ObjectNode history = validHistory();
        ((ObjectNode) history.path("events").get(0)).put("toStatus", "review");
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(IOException.class, () -> service.getDocumentMetadata(PAGE_ID));
        assertTrue(exception.getMessage().contains("toStatus"));
    }

    @Test
    void getDocumentMetadataReportsPendingEventIdMissingFromHistory() throws Exception {
        // §7: eventId pending-события отсутствует в истории — незавершённый переход,
        // обычный успешный ответ со структурированной диагностикой (§6.1)
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());

        ObjectNode history = validHistory();
        ((ObjectNode) history.path("events").get(0)).put("eventId", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertPendingEventDiagnostic(result);
    }

    @Test
    void getDocumentMetadataAcceptsEmptyHistoryWithoutPendingEvent() throws Exception {
        // Пустой массив 'events' и нет pendingStatusEvent — проверка последней записи не применяется, успех
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.remove("pendingStatusEvent");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        ObjectNode history = MAPPER.createObjectNode();
        history.put("schemaVersion", 1);
        history.putArray("events");
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        // Пустая история — оснований для вывода о согласованности нет, поле опускается (§7)
        assertFalse(result.has("history_consistent"));
    }

    @Test
    void getDocumentMetadataReportsPendingEventWithEmptyHistory() throws Exception {
        // §7: pendingStatusEvent есть, но 'events' пуст — eventId не может быть в истории,
        // незавершённый переход отчитывается диагностикой (§6.1)
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());

        ObjectNode history = MAPPER.createObjectNode();
        history.put("schemaVersion", 1);
        history.putArray("events");
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertPendingEventDiagnostic(result);
    }

    @Test
    void getDocumentMetadataReportsPendingEventWithoutHistoryProperty() throws Exception {
        // §7: свойства ai-document-status-history нет вовсе, но pendingStatusEvent есть —
        // незавершённый переход отчитывается диагностикой (§6.1)
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertPendingEventDiagnostic(result);
    }

    @Test
    void getDocumentMetadataAcceptsMissingHistoryWithoutPendingEvent() throws Exception {
        // Свойства истории нет и pendingStatusEvent отсутствует — P1-проверки не применяются, успех
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.remove("pendingStatusEvent");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        // Истории нет — оснований для вывода о согласованности нет, поле опускается (§7)
        assertFalse(result.has("history_consistent"));
    }

    @Test
    void getDocumentMetadataRejectsHistoryWithoutEventsArray() throws Exception {
        // Контейнер истории без массива 'events' (§6) — диагностическая ошибка
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());

        ObjectNode history = MAPPER.createObjectNode();
        history.put("schemaVersion", 1);
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(IOException.class, () -> service.getDocumentMetadata(PAGE_ID));
        assertTrue(exception.getMessage().contains("events"));
    }

    @Test
    void getDocumentMetadataRejectsHistoryEventWithoutToStatus() throws Exception {
        // Последняя запись истории без toStatus — согласованность не проверяется, диагностическая ошибка
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());

        ObjectNode history = validHistory();
        ((ObjectNode) history.path("events").get(0)).remove("toStatus");
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(IOException.class, () -> service.getDocumentMetadata(PAGE_ID));
        assertTrue(exception.getMessage().contains("toStatus"));
    }

    // ==================== P2: дубликаты eventId в истории (§6.1) ====================

    @Test
    void getDocumentMetadataRejectsDuplicateEventIdInHistory() throws Exception {
        // §6.1: запись события «без дубликата» — два события с одинаковым eventId — диагностическая ошибка
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.remove("pendingStatusEvent");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        ObjectNode history = MAPPER.createObjectNode();
        history.put("schemaVersion", 1);
        ArrayNode events = history.putArray("events");
        for (int i = 0; i < 2; i++) {
            ObjectNode event = events.addObject();
            event.put("eventId", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
            event.put("timestamp", "2026-11-22T10:00:00Z");
            event.putNull("fromStatus");
            event.put("toStatus", "draft");
            event.put("actorType", "ai");
            event.put("pageVersion", 7);
        }
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(IOException.class, () -> service.getDocumentMetadata(PAGE_ID));
        assertTrue(exception.getMessage().contains("duplicate eventId"));
    }

    @Test
    void getDocumentMetadataRejectsNonAdjacentDuplicateEventIdInHistory() throws Exception {
        // Дубликат eventId в событиях [0] и [2] (не соседние) — тоже диагностическая ошибка (§6.1)
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.remove("pendingStatusEvent");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        ObjectNode history = MAPPER.createObjectNode();
        history.put("schemaVersion", 1);
        ArrayNode events = history.putArray("events");
        String[] eventIds = {"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                "11111111-2222-3333-4444-555555555555",
                "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"};
        for (String eventId : eventIds) {
            ObjectNode event = events.addObject();
            event.put("eventId", eventId);
            event.put("timestamp", "2026-11-22T10:00:00Z");
            event.putNull("fromStatus");
            event.put("toStatus", "draft");
            event.put("actorType", "ai");
            event.put("pageVersion", 7);
        }
        client.addProperty(PAGE_ID, HISTORY_PROPERTY, history);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(IOException.class, () -> service.getDocumentMetadata(PAGE_ID));
        assertTrue(exception.getMessage().contains("duplicate eventId"));
    }

    @Test
    void getDocumentMetadataRejectsNonObjectPendingPublication() throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        metadata.put("pendingPublication", "DOCS");
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertTrue(exception.getMessage().contains("pendingPublication"));
    }

    // ==================== P1: условная валидация approved/published (§2.1) ====================

    @Test
    void getDocumentMetadataAcceptsApprovedWithRequiredFields() throws Exception {
        // status=approved с обязательными approvedPageVersion и approvedAt — успех (§2.1)
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, approvedMetadata());

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        assertEquals("approved", result.path("status").asText());
    }

    @Test
    void getDocumentMetadataRejectsApprovedWithoutApprovedPageVersion() throws Exception {
        assertApprovalFieldRejected("approved", "approvedPageVersion", null);
    }

    @Test
    void getDocumentMetadataRejectsApprovedWithoutApprovedAt() throws Exception {
        assertApprovalFieldRejected("approved", "approvedAt", null);
    }

    @Test
    void getDocumentMetadataAcceptsPublishedWithRequiredFields() throws Exception {
        // status=published с обязательными approvedPageVersion, approvedAt и publishedAt — успех (§2.1)
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, publishedMetadata());

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        assertEquals("published", result.path("status").asText());
    }

    @Test
    void getDocumentMetadataRejectsPublishedWithoutApprovedPageVersion() throws Exception {
        assertApprovalFieldRejected("published", "approvedPageVersion", null);
    }

    @Test
    void getDocumentMetadataRejectsPublishedWithoutApprovedAt() throws Exception {
        assertApprovalFieldRejected("published", "approvedAt", null);
    }

    @Test
    void getDocumentMetadataRejectsPublishedWithoutPublishedAt() throws Exception {
        assertApprovalFieldRejected("published", "publishedAt", null);
    }

    @Test
    void getDocumentMetadataAcceptsDraftWithoutApprovalFields() throws Exception {
        // Для draft поля одобрения/публикации необязательны (§2.1) — успех без них
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadataWithStatus("draft"));

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        assertEquals("draft", result.path("status").asText());
    }

    @Test
    void getDocumentMetadataAcceptsReviewWithoutApprovalFields() throws Exception {
        // Для review поля одобрения/публикации необязательны (§2.1) — успех без них
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadataWithStatus("review"));

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        JsonNode result = service.getDocumentMetadata(PAGE_ID);

        assertTrue(result.path("is_managed_document").asBoolean());
        assertEquals("review", result.path("status").asText());
    }

    @Test
    void getDocumentMetadataRejectsApprovedWithStringApprovedPageVersion() throws Exception {
        // Строка "5" не должна неявно конвертироваться в 5 (как у currentPageVersion)
        assertApprovalFieldRejected("approved", "approvedPageVersion", "5");
    }

    @Test
    void getDocumentMetadataRejectsApprovedWithIntegralDoubleApprovedPageVersion() throws Exception {
        // 5.0 — дробный тип, должен отклоняться даже при целом значении
        assertApprovalFieldRejected("approved", "approvedPageVersion", 5.0);
    }

    @Test
    void getDocumentMetadataRejectsApprovedWithZeroApprovedPageVersion() throws Exception {
        assertApprovalFieldRejected("approved", "approvedPageVersion", 0);
    }

    @Test
    void getDocumentMetadataRejectsApprovedWithNegativeApprovedPageVersion() throws Exception {
        assertApprovalFieldRejected("approved", "approvedPageVersion", -3);
    }

    @Test
    void getDocumentMetadataRejectsApprovedWithInvalidApprovedAt() throws Exception {
        assertApprovalFieldRejected("approved", "approvedAt", "not-a-date");
    }

    @Test
    void getDocumentMetadataRejectsPublishedWithInvalidPublishedAt() throws Exception {
        assertApprovalFieldRejected("published", "publishedAt", "2026-13-45T99:99:99Z");
    }

    /**
     * Метаданные с заданным статусом и без pendingStatusEvent: успешные сценарии
     * не зависят от P1-проверок истории, а ошибки валидации метаданных
     * проверяются до сверки с историей.
     */
    private static ObjectNode metadataWithStatus(String status) {
        ObjectNode metadata = validMetadata();
        metadata.put("status", status);
        metadata.remove("pendingStatusEvent");
        return metadata;
    }

    /** Метаданные со статусом approved и обязательными полями (§2.1). */
    private static ObjectNode approvedMetadata() {
        ObjectNode metadata = metadataWithStatus("approved");
        metadata.put("approvedPageVersion", 5);
        metadata.put("approvedAt", "2026-11-23T09:30:00Z");
        return metadata;
    }

    /** Метаданные со статусом published и обязательными полями (§2.1). */
    private static ObjectNode publishedMetadata() {
        ObjectNode metadata = approvedMetadata();
        metadata.put("status", "published");
        metadata.put("publishedAt", "2026-11-24T12:00:00Z");
        return metadata;
    }

    private static void assertApprovalFieldRejected(String status, String field, Object value)
            throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = "published".equals(status) ? publishedMetadata() : approvedMetadata();
        if (value == null) {
            metadata.remove(field);
        } else if (value instanceof String text) {
            metadata.put(field, text);
        } else if (value instanceof Double number) {
            metadata.put(field, number);
        } else if (value instanceof Long number) {
            metadata.put(field, number);
        } else {
            metadata.put(field, (Integer) value);
        }

        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service = new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(IOException.class, () -> service.getDocumentMetadata(PAGE_ID));
        assertTrue(exception.getMessage().contains(field));
    }

    private static void assertPendingStatusEventRejected(String field, Object value) throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        ObjectNode event = (ObjectNode) metadata.get("pendingStatusEvent");
        if (value == null) {
            event.remove(field);
        } else if (value instanceof String text) {
            event.put(field, text);
        } else if (value instanceof Integer number) {
            event.put(field, number);
        }

        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertTrue(exception.getMessage().contains(field));
    }

    private static void assertPendingPublicationRejected(String field, Object value) throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        ObjectNode publication = (ObjectNode) metadata.get("pendingPublication");
        if (value == null) {
            publication.remove(field);
        } else if (value instanceof String text) {
            publication.put(field, text);
        } else if (value instanceof Integer number) {
            publication.put(field, number);
        }

        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertTrue(exception.getMessage().contains(field));
    }

    private static void assertInvalidPageVersionRejected(String versionJson) {
        FakeClient client = new FakeClient();
        client.addRawPage(PAGE_ID, versionJson);

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertTrue(exception.getMessage().contains("page"));
    }

    private static void assertNumericFieldRejected(String field, Object value)
            throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);

        ObjectNode metadata = validMetadata();
        if (value instanceof String text) {
            metadata.put(field, text);
        } else if (value instanceof Double number) {
            metadata.put(field, number);
        } else if (value instanceof Long number) {
            metadata.put(field, number);
        } else {
            metadata.put(field, (Integer) value);
        }

        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, metadata);

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        IOException exception = assertThrows(
                IOException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertTrue(exception.getMessage().contains(field));
    }

    private static void assertPropertyHttpError(int statusCode) throws IOException {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.propertyErrorStatus = statusCode;

        DocumentCreationService service =
                new DocumentCreationService(client, "917505");

        ConfluenceApiException exception = assertThrows(
                ConfluenceApiException.class,
                () -> service.getDocumentMetadata(PAGE_ID)
        );

        assertEquals(statusCode, exception.statusCode());
    }

    /**
     * §7: незавершённый переход — обычный успешный ответ с history_consistent=false и
     * диагностикой PENDING_EVENT_NOT_IN_HISTORY; существующие поля ответа сохраняются.
     */
    private static void assertPendingEventDiagnostic(JsonNode result) {
        assertEquals(PAGE_ID, result.path("page_id").asText());
        assertTrue(result.path("is_managed_document").asBoolean());
        assertFalse(result.path("history_consistent").asBoolean(true));

        JsonNode diagnostic = result.path("diagnostics").path(0);
        assertEquals("PENDING_EVENT_NOT_IN_HISTORY", diagnostic.path("code").asText());
        assertEquals("3f2c1a4e-8b6d-4e5f-9a7c-1d2e3f4a5b6c", diagnostic.path("event_id").asText());
        assertTrue(diagnostic.path("recovery_required").asBoolean());
        assertFalse(diagnostic.path("message").asText().isBlank());
        assertFalse(diagnostic.path("manual_check").asText().isBlank());

        // Существующие поля успешного ответа сохраняются (§7)
        assertEquals("draft", result.path("status").asText());
        assertTrue(result.path("document_metadata").isObject());
        assertTrue(result.path("pending_status_event").path("eventId").isTextual());
    }

    /**
     * Корректная история статусов (§6): контейнер со schemaVersion и массивом events,
     * eventId совпадает с pendingStatusEvent из validMetadata().
     */
    private static ObjectNode validHistory() {
        ObjectNode history = MAPPER.createObjectNode();
        history.put("schemaVersion", 1);

        ArrayNode events = history.putArray("events");
        ObjectNode event = events.addObject();
        event.put("eventId", "3f2c1a4e-8b6d-4e5f-9a7c-1d2e3f4a5b6c");
        event.put("timestamp", "2026-11-22T10:00:00Z");
        event.putNull("fromStatus");
        event.put("toStatus", "draft");
        event.put("actorType", "ai");
        event.put("pageVersion", 7);

        return history;
    }

    private static ObjectNode validMetadata() {
        ObjectNode metadata = MAPPER.createObjectNode();

        metadata.put("schemaVersion", 1);
        metadata.put("documentType", "test-document");
        metadata.put("status", "draft");
        metadata.put("templatePageId", "917507");
        metadata.put("templatePageVersion", 1);
        metadata.put("currentPageVersion", 7);
        metadata.put("createdAt", "2026-11-22T10:00:00Z");
        metadata.put("updatedAt", "2026-11-22T10:00:00Z");

        // Событие соответствует схеме §6 спецификации: eventId (UUID), timestamp (ISO-8601 UTC),
        // fromStatus (null при создании), toStatus, actorType, pageVersion
        ObjectNode pendingEvent = MAPPER.createObjectNode();
        pendingEvent.put("eventId", "3f2c1a4e-8b6d-4e5f-9a7c-1d2e3f4a5b6c");
        pendingEvent.put("timestamp", "2026-11-22T10:00:00Z");
        pendingEvent.putNull("fromStatus");
        pendingEvent.put("toStatus", "draft");
        pendingEvent.put("actorType", "ai");
        pendingEvent.put("pageVersion", 7);
        metadata.set("pendingStatusEvent", pendingEvent);

        // §8 спецификации называет только operationId; имена остальных полей не утверждены
        ObjectNode pendingPublication = MAPPER.createObjectNode();
        pendingPublication.put("operationId", "pub-0123456789abcdef");
        metadata.set("pendingPublication", pendingPublication);

        return metadata;
    }

    private static class FakeClient implements ConfluenceGateway {

        private final Map<String, String> properties = new HashMap<>();

        private int pageErrorStatus;
        private int propertyErrorStatus;
        private boolean propertyIOException;

        FakeClient() {
        }

        void addPage(String pageId, int version) {
            // Page response is generated dynamically by getPage().
            pages.put(pageId, version);
        }

        void addRawPage(String pageId, String versionJson) {
            // Сырое JSON-значение version.number (строка, дробное, огромное целое); null — блока version нет вовсе.
            rawPageVersions.put(pageId, versionJson);
        }

        private final Map<String, Integer> pages = new HashMap<>();

        private final Map<String, String> rawPageVersions = new HashMap<>();

        void addProperty(String pageId, String key, JsonNode value)
                throws IOException {
            ObjectNode response = MAPPER.createObjectNode();
            response.put("id", "12345");
            response.put("key", key);
            response.set("value", value.deepCopy());
            response.putObject("version").put("number", 1);

            properties.put(
                    propertyKey(pageId, key),
                    MAPPER.writeValueAsString(response)
            );
        }

        private static String propertyKey(String pageId, String key) {
            return pageId + ":" + key;
        }

        @Override
        public String getPage(String pageId) throws IOException {
            if (pageErrorStatus != 0) {
                throw new ConfluenceApiException(pageErrorStatus);
            }

            ObjectNode page = MAPPER.createObjectNode();
            page.put("id", pageId);
            page.put("type", "page");
            if (rawPageVersions.containsKey(pageId)) {
                String rawVersion = rawPageVersions.get(pageId);
                if (rawVersion != null) {
                    page.putObject("version")
                            .set("number", MAPPER.readTree(rawVersion));
                }
            } else {
                int version = pages.getOrDefault(pageId, 1);
                page.putObject("version").put("number", version);
            }
            page.putObject("space").put("key", "TEST");

            return page.toString();
        }

        @Override
        public String getContentProperty(String pageId, String propertyKey)
                throws IOException {
            if (propertyIOException) {
                throw new IOException("Simulated property read failure");
            }

            if (propertyErrorStatus != 0) {
                throw new ConfluenceApiException(propertyErrorStatus);
            }

            String response = properties.get(
                    propertyKey(pageId, propertyKey)
            );

            if (response == null) {
                throw new ConfluenceApiException(404);
            }

            return response;
        }

        @Override
        public String createPage(String payload) {
            throw new UnsupportedOperationException("Not used in metadata tests");
        }

        @Override
        public String updatePage(String pageId, String jsonPayload) {
            throw new UnsupportedOperationException("Not used in metadata tests");
        }

        @Override
        public String listChildPages(String parentPageId, int start, int limit) {
            throw new UnsupportedOperationException("Not used in metadata tests");
        }

        @Override
        public String listAttachments(String pageId, int start, int limit) {
            throw new UnsupportedOperationException("Not used in metadata tests");
        }

        @Override
        public String createContentProperty(String pageId, String payload) {
            throw new UnsupportedOperationException("Not used in metadata tests");
        }

        @Override
        public String updateContentProperty(String pageId, String key, String payload) {
            throw new UnsupportedOperationException("Not used in metadata tests");
        }

        @Override
        public String absoluteConfluenceUrl(String url) {
            throw new UnsupportedOperationException("Not used in metadata tests");
        }
    }
}
