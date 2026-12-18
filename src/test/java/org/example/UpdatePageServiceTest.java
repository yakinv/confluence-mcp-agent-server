package org.example;

import com.sun.net.httpserver.HttpServer;
import org.example.config.ConfluenceConfig;
import org.example.service.PageService;
import org.example.service.UpdatePageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class UpdatePageServiceTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger putCount = new AtomicInteger();
    private final AtomicReference<String> putBody = new AtomicReference<>();
    private volatile String currentPage;
    private volatile String documentProperty;
    private final AtomicInteger propertyPutCount = new AtomicInteger();
    private volatile int putStatusCode = 200;
    private volatile String putResponseBody;
    private volatile boolean failPropertyPut;
    private volatile boolean transitionToPublishedDuringPagePut;

    private static final String DEFAULT_PUT_RESPONSE = """
            {"id":"123","title":"Changed title","space":{"key":"DEV"},"version":{"number":5},"_links":{"webui":"/display/DEV/Changed+title"}}
            """;

    @BeforeEach
    void startServer() throws IOException {
        putCount.set(0);
        putBody.set(null);
        documentProperty = null;
        propertyPutCount.set(0);
        putStatusCode = 200;
        putResponseBody = null;
        failPropertyPut = false;
        currentPage = """
                {"id":"123","title":"Existing title","space":{"key":"DEV"},"version":{"number":4},"_links":{"webui":"/display/DEV/Existing+title"},"body":{"storage":{"value":"<p>Old</p>"}}}
                """;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rest/api/content/123", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                byte[] bytes = currentPage.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } else if ("PUT".equals(exchange.getRequestMethod())) {
                putCount.incrementAndGet();
                putBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (transitionToPublishedDuringPagePut) {
                    transitionToPublishedDuringPagePut = false;
                    documentProperty = propertyWithMetadata("published", 4, "\"publishedAt\":\"2026-01-01T00:00:00Z\"" ).replace("\"number\":2", "\"number\":3");
                }
                byte[] bytes = (putResponseBody == null ? DEFAULT_PUT_RESPONSE : putResponseBody)
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(putStatusCode, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } else {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
            }
        });
        server.createContext("/rest/api/content/123/property/ai-document", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                if (documentProperty == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    byte[] bytes = documentProperty.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var out = exchange.getResponseBody()) { out.write(bytes); }
                }
            } else if ("PUT".equals(exchange.getRequestMethod())) {
                propertyPutCount.incrementAndGet();
                String updatePayload = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (failPropertyPut) {
                    byte[] errorBody = "Internal error".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(500, errorBody.length);
                    try (var out = exchange.getResponseBody()) { out.write(errorBody); }
                    exchange.close();
                    return;
                }
                if (documentProperty != null) {
                    try {
                        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                        int currentPropertyVersion = mapper.readTree(documentProperty).path("version").path("number").asInt();
                        int requestedPropertyVersion = mapper.readTree(updatePayload).path("version").path("number").asInt();
                        if (requestedPropertyVersion != currentPropertyVersion + 1) {
                            byte[] conflict = "Version conflict".getBytes(StandardCharsets.UTF_8);
                            exchange.sendResponseHeaders(409, conflict.length);
                            try (var out = exchange.getResponseBody()) { out.write(conflict); }
                            exchange.close();
                            return;
                        }
                    } catch (Exception parseError) {
                        throw new IOException("Invalid property update fixture", parseError);
                    }
                }
                documentProperty = updatePayload;
                byte[] bytes = documentProperty.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() { if (server != null) server.stop(0); }

    @Test
    void updatesContentAndIncrementsCurrentVersion() throws Exception {
        var result = service().updatePage("123", "Changed title", "<p>New body</p>", false);
        assertTrue(result.updated());
        assertFalse(result.dryRun());
        assertEquals("123", result.pageId());
        assertEquals("Changed title", result.title());
        assertEquals(5, result.version());
        assertEquals(1, putCount.get());
        assertTrue(putBody.get().contains("\"number\":5"));
        assertTrue(putBody.get().contains("<p>New body</p>"));
        assertTrue(putBody.get().contains("\"key\":\"DEV\""));
    }

    @Test
    void dryRunReadsPageButDoesNotPut() throws Exception {
        var result = service().updatePage("123", null, "<p>Preview</p>", true);
        assertFalse(result.updated());
        assertTrue(result.dryRun());
        assertEquals("Existing title", result.title());
        assertEquals(5, result.version());
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsFloatingPointPageVersionBeforePut() {
        currentPage = currentPage.replace("\"number\":4", "\"number\":4.5");
        assertThrows(IOException.class,
                () -> service().updatePage("123", null, "<p>Blocked</p>", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsPageVersionOutsideIntRangeBeforePut() {
        currentPage = currentPage.replace("\"number\":4", "\"number\":4294967300");
        assertThrows(IOException.class,
                () -> service().updatePage("123", null, "<p>Blocked</p>", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsInvalidPageIdAndEmptyContentBeforeHttp() {
        assertThrows(IllegalArgumentException.class, () -> service().updatePage("../123", null, "<p>x</p>", false));
        assertThrows(IllegalArgumentException.class, () -> service().updatePage("123", null, " ", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void managedDraftUpdatesPageAndSynchronizesMetadata() throws Exception {
        documentProperty = propertyWithMetadata("draft", 4, null);
        var result = service().updatePage("123", null, "<p>Managed update</p>", false);
        assertEquals(5, result.version());
        assertEquals(1, propertyPutCount.get());
        assertTrue(documentProperty.contains("\"currentPageVersion\":5"));
        assertTrue(documentProperty.contains("updatedAt"));
    }

    @Test
    void managedNonDraftCannotBeUpdated() throws Exception {
        documentProperty = propertyWithMetadata("published", 4, "\"publishedAt\":\"2026-01-01T00:00:00Z\"" );
        assertThrows(IllegalStateException.class,
                () -> service().updatePage("123", null, "<p>Blocked</p>", false));
        assertEquals(0, putCount.get());
        assertEquals(0, propertyPutCount.get());
    }

    @Test
    void managedDocumentWithStaleVersionCannotBeUpdated() throws Exception {
        documentProperty = propertyWithMetadata("draft", 3, null);
        assertThrows(IllegalStateException.class,
                () -> service().updatePage("123", null, "<p>Blocked</p>", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void managedDocumentWithPendingOperationCannotBeUpdated() throws Exception {
        documentProperty = propertyWithMetadata("draft", 4,
                "\"pendingStatusEvent\":{\"eventId\":\"3f2c1a4e-8b6d-4e5f-9a7c-1d2e3f4a5b6c\","
                        + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":null,"
                        + "\"toStatus\":\"draft\",\"actorType\":\"ai\",\"pageVersion\":4}");
        assertThrows(IllegalStateException.class,
                () -> service().updatePage("123", null, "<p>Blocked</p>", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void versionConflictOnPutYieldsVersionConflictDiagnostic() {
        putStatusCode = 409;
        UpdatePageException e = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", null, "<p>x</p>", false));
        assertEquals("VERSION_CONFLICT", e.errorCode());
        assertEquals("123", e.pageId());
        assertTrue(e.getMessage().contains("409"));
    }

    @Test
    void serverErrorOnPutYieldsUpdateOutcomeUnknown() {
        putStatusCode = 500;
        UpdatePageException e = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", null, "<p>x</p>", false));
        assertEquals("UPDATE_OUTCOME_UNKNOWN", e.errorCode());
        assertEquals("123", e.pageId());
    }

    @Test
    void missingVersionInPutResponseYieldsInvalidResponse() {
        putResponseBody = "{\"id\":\"123\",\"title\":\"Changed title\"}";
        UpdatePageException e = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", null, "<p>x</p>", false));
        assertEquals("UPDATE_RESPONSE_INVALID", e.errorCode());
        assertEquals("123", e.pageId());
    }

    @Test
    void metadataSyncFailureYieldsMetadataSyncFailedWithoutRetryingPut() {
        documentProperty = propertyWithMetadata("draft", 4, null);
        failPropertyPut = true;
        UpdatePageException e = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", null, "<p>Managed update</p>", false));
        assertEquals("METADATA_SYNC_FAILED", e.errorCode());
        assertEquals("123", e.pageId());
        assertEquals(5, e.details().get("returned_version"));
        assertTrue(e.getMessage().contains("Do not retry the page update"));
        assertEquals(1, putCount.get());
    }

    @Test
    void concurrentStatusTransitionDuringPagePutProducesPartialMetadataSyncFailure() throws Exception {
        documentProperty = propertyWithMetadata("draft", 4, null);
        transitionToPublishedDuringPagePut = true;

        UpdatePageException error = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", null, "<p>Concurrent update</p>", false));

        assertEquals("METADATA_SYNC_FAILED", error.errorCode());
        assertEquals(1, putCount.get(), "page body PUT already happened");
        assertEquals(1, propertyPutCount.get(), "stale metadata CAS was attempted once");
        var stored = new com.fasterxml.jackson.databind.ObjectMapper().readTree(documentProperty);
        assertEquals("published", stored.path("value").path("status").asText(),
                "the concurrent status transition must not be overwritten");
        assertEquals(4, stored.path("value").path("currentPageVersion").asInt(),
                "metadata remains at the pre-update page version and requires manual reconciliation");
    }

    @Test
    void malformedManagedMetadataIsRejectedBeforePagePut() throws Exception {
        documentProperty = """
                {"id":"900","key":"ai-document","version":{"number":2},"value":{"schemaVersion":1,"status":"draft","currentPageVersion":4,"updatedAt":"2026-01-01T00:00:00Z"}}
                """;
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service().updatePage("123", null, "<p>Blocked</p>", false));
        assertTrue(error.getMessage().contains("invalid ai-document metadata"));
        assertEquals(0, putCount.get());
        assertEquals(0, propertyPutCount.get());
    }

    private static String propertyWithMetadata(String status, int currentVersion, String extraField) {
        String metadata = "\"schemaVersion\":1,\"documentType\":\"function-description\","
                + "\"status\":\"" + status + "\",\"templatePageId\":\"123\","
                + "\"templatePageVersion\":1,\"currentPageVersion\":" + currentVersion + ","
                + "\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"updatedAt\":\"2026-01-01T00:00:00Z\"";
        if (extraField != null) metadata += "," + extraField;
        return "{\"id\":\"900\",\"key\":\"ai-document\","
                + "\"version\":{\"number\":2},\"value\":{" + metadata + "}}";
    }

    private PageService service() {
        var config = new ConfluenceConfig(baseUrl, "test-token", Duration.ofSeconds(2), Duration.ofSeconds(2), 10);
        return new PageService(new ConfluenceClient(config));
    }
}
