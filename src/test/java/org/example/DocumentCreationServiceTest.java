package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.config.ConfluenceConfig;
import org.example.service.DocumentCreationService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DocumentCreationServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void createsManagedDocumentWithMetadataAndInitialHistory() throws Exception {
        FakeClient client = new FakeClient();
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertTrue(result.success());
        assertEquals("456", result.page_id());
        assertEquals("draft", result.document_status());
        assertEquals("function-description", result.details() instanceof JsonNode node
                ? node.path("document_type").asText() : "");
        assertTrue(result.metadata_created());
        assertTrue(result.history_created());
        assertEquals("917505", client.createdParentId);
        assertEquals("SPC", client.createdSpaceKey);
        assertEquals("function-description", client.createdProperties.get("ai-document")
                .path("value").path("documentType").asText());
        assertEquals("draft", client.createdProperties.get("ai-document")
                .path("value").path("status").asText());
        assertTrue(client.createdProperties.get("ai-document").path("value")
                .has("pendingStatusEvent"));
        assertEquals("draft", client.createdProperties.get("ai-document-status-history")
                .path("value").path("events").get(0).path("toStatus").asText());
        assertFalse(client.updatedDocumentValue.has("pendingStatusEvent"));
    }

    @Test
    void dryRunValidatesTemplateAndParentWithoutCreatingAnything() throws Exception {
        FakeClient client = new FakeClient();
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", true);

        assertTrue(result.valid());
        assertFalse(result.success());
        assertEquals("SPC", result.space_key());
        assertEquals(0, client.pageCreateCount);
        assertTrue(client.createdProperties.isEmpty());
    }

    @Test
    void refusesToCreateWhenTemplateVersionHasChanged() throws Exception {
        FakeClient client = new FakeClient();
        client.templateVersionJson = "8";
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("TEMPLATE_VERSION_CHANGED", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void keepsCreatedPageAndReturnsPartialResultWhenMetadataWriteFails() throws Exception {
        FakeClient client = new FakeClient();
        client.failDocumentProperty = true;
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("456", result.page_id());
        assertEquals("DOCUMENT_METADATA_CREATION_FAILED", result.error_code());
        assertFalse(result.metadata_created());
        assertFalse(result.history_created());
        assertFalse(result.retryable());
        JsonNode details = (JsonNode) result.details();
        assertEquals("create_ai_document_property", details.path("failed_step").asText());
        assertTrue(details.path("recovery_required").asBoolean());
        assertEquals(1, client.pageCreateCount);
    }

    @Test
    void returnsDiagnosticFieldsWhenPageCreationOutcomeIsUnknown() throws Exception {
        FakeClient client = new FakeClient();
        client.failCreatePage = true;
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("PAGE_CREATION_OUTCOME_UNKNOWN", result.error_code());
        assertNull(result.page_id());
        assertFalse(result.retryable());
        assertNotNull(result.error_message());
        JsonNode details = (JsonNode) result.details();
        assertEquals("create_page", details.path("failed_step").asText());
        assertTrue(details.path("creation_outcome_may_be_uncertain").asBoolean());
        assertEquals("917505", details.path("drafts_parent_page_id").asText());
        String manualCheck = details.path("manual_check").asText();
        assertTrue(manualCheck.contains("CONFLUENCE_REQUEST_TIMEOUT_SECONDS"));
        assertTrue(manualCheck.contains("get_document_metadata"));
        assertEquals(1, client.pageCreateCount);
    }

    @Test
    void rejectsTemplateWithMissingSchemaVersion() throws Exception {
        FakeClient client = new FakeClient();
        client.templateMetadataValue = "{\"templateType\":\"function-description\","
                + "\"description\":\"Function specification\",\"active\":true}";
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void rejectsTemplateWithStringSchemaVersion() throws Exception {
        FakeClient client = new FakeClient();
        client.templateMetadataValue = templateMetadataWithSchemaVersion("\"1\"");
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void rejectsTemplateWithFractionalSchemaVersion() throws Exception {
        FakeClient client = new FakeClient();
        client.templateMetadataValue = templateMetadataWithSchemaVersion("1.5");
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void rejectsTemplateWithWholeFloatingPointSchemaVersion() throws Exception {
        FakeClient client = new FakeClient();
        client.templateMetadataValue = templateMetadataWithSchemaVersion("1.0");
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void rejectsTemplateWithUnsupportedSchemaVersion() throws Exception {
        FakeClient client = new FakeClient();
        client.templateMetadataValue = templateMetadataWithSchemaVersion("2");
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void rejectsTemplateWithOverflowingSchemaVersion() throws Exception {
        FakeClient client = new FakeClient();
        // 2^32 + 1: помещается в long, но не в int; intValue() усечёт его до 1
        client.templateMetadataValue = templateMetadataWithSchemaVersion("4294967297");
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void rejectsTemplateWithHugeSchemaVersion() throws Exception {
        FakeClient client = new FakeClient();
        // 2^64 + 1: не помещается даже в long (BigInteger); intValue() усечёт его до 1
        client.templateMetadataValue = templateMetadataWithSchemaVersion("18446744073709551617");
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void templateInactiveErrorDoesNotCarryPageId() throws Exception {
        FakeClient client = new FakeClient();
        client.templateMetadataValue = "{\"schemaVersion\":1,"
                + "\"templateType\":\"function-description\","
                + "\"description\":\"Function specification\",\"active\":false}";
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("TEMPLATE_INACTIVE", result.error_code());
        assertNull(result.page_id(), "error-результат не должен содержать page_id");
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void draftsParentUnavailableErrorDoesNotCarryPageId() throws Exception {
        FakeClient client = new FakeClient();
        var result = new DocumentCreationService(client, "not-a-number").createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("DRAFTS_PARENT_UNAVAILABLE", result.error_code());
        assertNull(result.page_id(), "error-результат не должен содержать page_id");
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void invalidTemplateMetadataErrorDoesNotCarryPageId() throws Exception {
        FakeClient client = new FakeClient();
        client.templateMetadataValue = "{\"templateType\":\"function-description\","
                + "\"description\":\"Function specification\",\"active\":true}";
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("INVALID_TEMPLATE_METADATA", result.error_code());
        assertNull(result.page_id(), "error-результат не должен содержать page_id");
        assertEquals(0, client.pageCreateCount);
    }

    @Test
    void acceptsValidPositiveTemplatePageVersion() throws Exception {
        // По умолчанию шаблон возвращает version.number = 7 — корректная положительная версия принимается
        FakeClient client = new FakeClient();
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", true);

        assertTrue(result.valid());
    }

    @Test
    void acceptsTemplatePageVersionAtIntegerMaxValue() throws Exception {
        // Граничное значение диапазона int должно приниматься, а не отклоняться как переполнение
        FakeClient client = new FakeClient();
        client.templateVersionJson = "2147483647";
        var result = service(client).createDocument(
                "Function description", "917507", Integer.MAX_VALUE, "<p>Prepared content</p>", true);

        assertTrue(result.valid());
    }

    @Test
    void rejectsTemplatePageVersionWhenMissing() {
        // null — в ответе нет блока version вовсе
        assertInvalidTemplatePageVersionRejected(null);
    }

    @Test
    void rejectsNullTemplatePageVersion() {
        assertInvalidTemplatePageVersionRejected("null");
    }

    @Test
    void rejectsStringTemplatePageVersion() {
        // Строка "7" не должна неявно конвертироваться в 7
        assertInvalidTemplatePageVersionRejected("\"7\"");
    }

    @Test
    void rejectsFractionalTemplatePageVersion() {
        // Дробное число: asInt(0) усекло бы его до 7 и пропустило бы версию
        assertInvalidTemplatePageVersionRejected("7.5");
    }

    @Test
    void rejectsWholeFloatingPointTemplatePageVersion() {
        // 7.0 — плавающий тип, должен отклоняться даже при целом значении
        assertInvalidTemplatePageVersionRejected("7.0");
    }

    @Test
    void rejectsZeroTemplatePageVersion() {
        assertInvalidTemplatePageVersionRejected("0");
    }

    @Test
    void rejectsNegativeTemplatePageVersion() {
        assertInvalidTemplatePageVersionRejected("-3");
    }

    @Test
    void rejectsTemplatePageVersionAboveIntegerMaxValue() {
        // 2147483648 = Integer.MAX_VALUE + 1: помещается в long, но не в int; asInt()/intValue() усекли бы его
        assertInvalidTemplatePageVersionRejected("2147483648");
    }

    @Test
    void rejectsTemplatePageVersionBelowIntegerMinValue() {
        // -2147483649 = Integer.MIN_VALUE - 1: усечение intValue() дало бы положительное значение
        assertInvalidTemplatePageVersionRejected("-2147483649");
    }

    @Test
    void rejectsHugeBigIntegerTemplatePageVersion() {
        // 2^64 + 1: не помещается даже в long (BigIntegerNode); asInt(0) усекло бы его до 1
        assertInvalidTemplatePageVersionRejected("18446744073709551617");
    }

    private static void assertInvalidTemplatePageVersionRejected(String templateVersionJson) {
        FakeClient client = new FakeClient();
        client.templateVersionJson = templateVersionJson;
        IOException exception = assertThrows(IOException.class, () -> service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false));

        assertTrue(exception.getMessage().contains("template"));
    }

    private static String templateMetadataWithSchemaVersion(String schemaVersion) {
        return "{\"schemaVersion\":" + schemaVersion
                + ",\"templateType\":\"function-description\","
                + "\"description\":\"Function specification\",\"active\":true}";
    }

    @Test
    void leavesPendingEventWhenInitialHistoryWriteFails() throws Exception {
        FakeClient client = new FakeClient();
        client.failHistoryProperty = true;
        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("456", result.page_id());
        assertEquals("DOCUMENT_HISTORY_CREATION_FAILED", result.error_code());
        assertTrue(result.metadata_created());
        assertFalse(result.history_created());
        assertTrue(client.createdProperties.get("ai-document").path("value")
                .has("pendingStatusEvent"));
    }

    @Test
    void initialCleanupPreservesPendingMarkerOwnedByAnotherOperation() throws Exception {
        FakeClient client = new FakeClient();
        client.replacePendingBeforeCleanup = true;

        var result = service(client).createDocument(
                "Function description", "917507", 7, "<p>Prepared content</p>", false);

        assertFalse(result.success());
        assertEquals("DOCUMENT_PENDING_EVENT_CLEANUP_FAILED", result.error_code());
        assertEquals("foreign-event-id", client.createdProperties.get("ai-document")
                .path("value").path("pendingStatusEvent").path("eventId").asText());
        assertNull(client.updatedDocumentValue, "foreign pending marker must not be cleared");
    }

    private static DocumentCreationService service(FakeClient client) {
        return new DocumentCreationService(client, "917505");
    }

    private static final class FakeClient extends ConfluenceClient {
        // Сырое JSON-значение version.number шаблона; null — блок version отсутствует в ответе
        private String templateVersionJson = "7";
        private String templateMetadataValue = "{\"schemaVersion\":1,"
                + "\"templateType\":\"function-description\","
                + "\"description\":\"Function specification\",\"active\":true}";
        private int pageCreateCount;
        private boolean failCreatePage;
        private String createdParentId;
        private String createdSpaceKey;
        private boolean failDocumentProperty;
        private boolean failHistoryProperty;
        private boolean replacePendingBeforeCleanup;
        private final Map<String, JsonNode> createdProperties = new HashMap<>();
        private JsonNode updatedDocumentValue;

        private FakeClient() {
            super(new ConfluenceConfig("http://localhost", "test-token",
                    Duration.ofSeconds(1), Duration.ofSeconds(1), 10));
        }

        @Override
        public String getPage(String pageId) throws java.io.IOException {
            if ("917507".equals(pageId)) {
                if (templateVersionJson == null) {
                    return "{\"id\":\"917507\",\"type\":\"page\"}";
                }
                return "{\"id\":\"917507\",\"type\":\"page\",\"version\":{\"number\":" 
                        + templateVersionJson + "}}";
            }
            if ("917505".equals(pageId)) {
                return "{\"id\":\"917505\",\"type\":\"page\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":2}}";
            }
            throw new java.io.IOException("Unexpected page ID " + pageId);
        }

        @Override
        public String getContentProperty(String pageId, String propertyKey) throws java.io.IOException {
            if ("917507".equals(pageId) && "ai-document-template".equals(propertyKey)) {
                return propertyJson("101", propertyKey, 3, templateMetadataValue);
            }
            JsonNode created = createdProperties.get(propertyKey);
            if ("456".equals(pageId) && "ai-document".equals(propertyKey) && created != null) {
                if (replacePendingBeforeCleanup) {
                    ((com.fasterxml.jackson.databind.node.ObjectNode) created.path("value")
                            .path("pendingStatusEvent")).put("eventId", "foreign-event-id");
                    replacePendingBeforeCleanup = false;
                }
                return propertyJson("201", propertyKey, 1, created.path("value").toString());
            }
            throw new java.io.IOException("Unexpected property read " + pageId + "/" + propertyKey);
        }

        @Override
        public String createPage(String jsonPayload) throws java.io.IOException {
            pageCreateCount++;
            if (failCreatePage) {
                throw new java.io.IOException("Simulated network timeout during page creation");
            }
            JsonNode payload = MAPPER.readTree(jsonPayload);
            createdParentId = payload.path("ancestors").get(0).path("id").asText();
            createdSpaceKey = payload.path("space").path("key").asText();
            return "{\"id\":\"456\",\"title\":\"Function description\",\"space\":{\"key\":\"SPC\"},\"version\":{\"number\":1},\"_links\":{\"webui\":\"/pages/viewpage.action?pageId=456\"}}";
        }

        @Override
        public String createContentProperty(String pageId, String jsonPayload) throws java.io.IOException {
            JsonNode payload = MAPPER.readTree(jsonPayload);
            String key = payload.path("key").asText();
            if (failDocumentProperty && "ai-document".equals(key)) {
                throw new java.io.IOException("Simulated metadata write failure");
            }
            if (failHistoryProperty && "ai-document-status-history".equals(key)) {
                throw new java.io.IOException("Simulated history write failure");
            }
            JsonNode property = MAPPER.createObjectNode()
                    .put("id", "201").put("key", key)
                    .set("value", payload.path("value").deepCopy());
            JsonNode complete = ((com.fasterxml.jackson.databind.node.ObjectNode) property)
                    .set("version", MAPPER.createObjectNode().put("number", 1));
            createdProperties.put(key, complete);
            return complete.toString();
        }

        @Override
        public String updateContentProperty(String pageId, String propertyKey, String jsonPayload)
                throws java.io.IOException {
            JsonNode payload = MAPPER.readTree(jsonPayload);
            updatedDocumentValue = payload.path("value").deepCopy();
            return propertyJson("201", propertyKey, 2, updatedDocumentValue.toString());
        }

        private static String propertyJson(String id, String key, int version, String value) {
            return "{\"id\":\"" + id + "\",\"key\":\"" + key
                    + "\",\"version\":{\"number\":" + version + "},\"value\":" + value + "}";
        }
    }
}
