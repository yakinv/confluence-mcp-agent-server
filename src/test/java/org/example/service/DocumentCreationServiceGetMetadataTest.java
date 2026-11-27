
package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceClient;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DocumentCreationServiceGetMetadataTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String PAGE_ID = "456";
    private static final String DOCUMENT_PROPERTY = "ai-document";

    @Test
    void getDocumentMetadataReturnsCompleteMetadataForManagedDocument()
            throws Exception {
        FakeClient client = new FakeClient();
        client.addPage(PAGE_ID, 7);
        client.addProperty(PAGE_ID, DOCUMENT_PROPERTY, validMetadata());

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

    private static class FakeClient extends ConfluenceClient {

        private final Map<String, String> properties = new HashMap<>();

        private int pageErrorStatus;
        private int propertyErrorStatus;
        private boolean propertyIOException;

        FakeClient() {
            super();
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
    }
}
