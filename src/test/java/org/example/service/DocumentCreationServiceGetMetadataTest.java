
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

        metadata.set(
                "pendingStatusEvent",
                MAPPER.createObjectNode()
                        .put("status", "draft")
        );

        metadata.set(
                "pendingPublication",
                MAPPER.createObjectNode()
                        .put("targetSpaceKey", "DOCS")
        );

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

        private final Map<String, Integer> pages = new HashMap<>();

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

            int version = pages.getOrDefault(pageId, 1);

            ObjectNode page = MAPPER.createObjectNode();
            page.put("id", pageId);
            page.put("type", "page");
            page.putObject("version").put("number", version);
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
