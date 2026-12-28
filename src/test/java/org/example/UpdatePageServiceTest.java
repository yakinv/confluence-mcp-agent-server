package org.example;

import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.config.ConfluenceConfig;
import org.example.service.PageService;
import org.example.service.UpdatePageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class UpdatePageServiceTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger putCount = new AtomicInteger();
    private final AtomicReference<String> putBody = new AtomicReference<>();
    private volatile String currentPage;
    private volatile int putStatusCode = 200;
    private volatile String putResponseBody;

    private static final String DEFAULT_PUT_RESPONSE = """
            {"id":"123","title":"Changed title","space":{"key":"DEV"},"version":{"number":5},"_links":{"webui":"/display/DEV/Changed+title"}}
            """;

    @BeforeEach
    void startServer() throws IOException {
        putCount.set(0); putBody.set(null); putStatusCode = 200; putResponseBody = null;
        currentPage = """
                {"id":"123","type":"page","ancestors":[],"title":"Existing title","space":{"key":"DEV"},"version":{"number":4},"_links":{"webui":"/display/DEV/Existing+title"},"body":{"storage":{"value":"<p>Old</p>"}}}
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
                byte[] bytes = (putResponseBody == null ? DEFAULT_PUT_RESPONSE : putResponseBody).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(putStatusCode, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } else { exchange.sendResponseHeaders(405, -1); exchange.close(); }
        });
        server.start(); baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach void stopServer() { if (server != null) server.stop(0); }

    @Test
    void updatesOrdinaryPageAndIncrementsCurrentVersion() throws Exception {
        var result = service().updatePage("123", 4, "Changed title", "<p>New body</p>", false);
        assertTrue(result.updated()); assertFalse(result.dryRun());
        assertEquals("123", result.pageId()); assertEquals("Changed title", result.title());
        assertEquals(5, result.version()); assertEquals(1, putCount.get());
        assertTrue(putBody.get().contains("\"number\":5"));
        assertTrue(putBody.get().contains("<p>New body</p>"));
        assertTrue(putBody.get().contains("\"key\":\"DEV\""));
    }

    @Test
    void dryRunReadsPageButDoesNotPut() throws Exception {
        var result = service().updatePage("123", 4, null, "<p>Preview</p>", true);
        assertFalse(result.updated()); assertTrue(result.dryRun());
        assertEquals("Existing title", result.title()); assertEquals(5, result.version());
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsStaleAndFutureVersionsWithoutPutEvenForPreview() {
        for (boolean dryRun : new boolean[]{true, false}) {
            for (int expected : new int[]{3, 5}) {
                var error = assertThrows(UpdatePageException.class,
                        () -> service().updatePage("123", expected, null, "body", dryRun));
                assertEquals("VERSION_CONFLICT", error.errorCode());
                assertEquals(expected, error.details().get("expected_version"));
                assertEquals(4, error.details().get("current_version"));
            }
        }
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsCatalogRootAndNestedTemplatesEvenForPreview() {
        for (boolean dryRun : new boolean[]{true, false}) {
            var root = assertThrows(UpdatePageException.class,
                    () -> service(" 00123 ").updatePage("123", 4, null, "body", dryRun));
            assertEquals("TEMPLATE_UPDATE_FORBIDDEN", root.errorCode());
            currentPage = currentPage.replace("[]", "[{\"id\":\"900\"},{\"id\":\"901\"}]");
            var nested = assertThrows(UpdatePageException.class,
                    () -> service(" 00900 ").updatePage("123", 4, null, "body", dryRun));
            assertEquals("TEMPLATE_UPDATE_FORBIDDEN", nested.errorCode());
        }
        assertEquals(0, putCount.get());
    }

    @Test
    void refusesToWriteWhenHierarchyCannotBeVerified() {
        assertThrows(IllegalStateException.class, () -> service(null).updatePage("123", 4, null, "body", false));
        currentPage = currentPage.replace("[]", "[{}]");
        assertThrows(IOException.class, () -> service().updatePage("123", 4, null, "body", false));
        currentPage = currentPage.replace("\"ancestors\":[{}],", "");
        assertThrows(IOException.class, () -> service().updatePage("123", 4, null, "body", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsFloatingPointPageVersionBeforePut() {
        currentPage = currentPage.replace("\"number\":4", "\"number\":4.5");
        assertThrows(IOException.class, () -> service().updatePage("123", 4, null, "<p>Blocked</p>", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsPageVersionOutsideIntRangeBeforePut() {
        currentPage = currentPage.replace("\"number\":4", "\"number\":4294967300");
        assertThrows(IOException.class, () -> service().updatePage("123", 4, null, "<p>Blocked</p>", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void rejectsInvalidPageIdAndEmptyContentBeforeHttp() {
        assertThrows(IllegalArgumentException.class, () -> service().updatePage("../123", 4, null, "<p>x</p>", false));
        assertThrows(IllegalArgumentException.class, () -> service().updatePage("123", 4, null, " ", false));
        assertEquals(0, putCount.get());
    }

    @Test
    void versionConflictOnPutYieldsVersionConflictDiagnostic() {
        putStatusCode = 409;
        UpdatePageException e = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", 4, null, "<p>x</p>", false));
        assertEquals("VERSION_CONFLICT", e.errorCode()); assertEquals("123", e.pageId());
        assertTrue(e.getMessage().contains("409"));
    }

    @Test
    void serverErrorOnPutYieldsUpdateOutcomeUnknown() {
        putStatusCode = 500;
        UpdatePageException e = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", 4, null, "<p>x</p>", false));
        assertEquals("UPDATE_OUTCOME_UNKNOWN", e.errorCode()); assertEquals("123", e.pageId());
    }

    @Test
    void mcpReturnsNullUrlWithoutEchoingMalformedLink() {
        putResponseBody = DEFAULT_PUT_RESPONSE.replace("/display/DEV/Changed+title", "/pages/Private Link");
        var request = McpSchema.CallToolRequest.builder("update_page")
                .arguments(Map.of("page_id", "123", "expected_version", 4, "content", "body")).build();
        var result = PageWriteTools.createUpdatePageTool(service()).callHandler().apply(null, request);
        assertFalse(result.isError());
        String text = ((McpSchema.TextContent) result.content().getFirst()).text();
        assertFalse(text.contains("Private Link"));
        var response = JsonMapper.builder().build().readTree(text);
        assertTrue(response.path("updated").asBoolean());
        assertTrue(response.path("url").isNull());
        assertEquals(1, putCount.get());
    }

    @Test
    void malformedGetUrlDoesNotBlockPreviewOrWrite() throws Exception {
        currentPage = currentPage.replace("/display/DEV/Existing+title", "/pages/Private Link");
        var preview = service().updatePage("123", 4, null, "body", true);
        assertNull(preview.url());
        assertEquals(0, putCount.get());
        var result = service().updatePage("123", 4, null, "body", false);
        assertTrue(result.updated());
        assertEquals(baseUrl + "/display/DEV/Changed+title", result.url());
        assertEquals(1, putCount.get());
    }

    @Test
    void validPutUrlIsReturned() throws Exception {
        var result = service().updatePage("123", 4, "Changed title", "body", false);
        assertEquals(baseUrl + "/display/DEV/Changed+title", result.url());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/pages/Bad Link", "/pages/%ZZ", "https://other.example/pages/123",
            "//other.example/pages/123", "/pages/viewpage.action?pageId=123&pageId=456"})
    void badPutUrlDoesNotInvalidateVerifiedWrite(String link) throws Exception {
        putResponseBody = DEFAULT_PUT_RESPONSE.replace("/display/DEV/Changed+title", link);
        var result = service().updatePage("123", 4, "Changed title", "body", false);
        assertTrue(result.updated());
        assertEquals("123", result.pageId());
        assertEquals(5, result.version());
        assertNull(result.url());
        assertEquals(1, putCount.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"ancestors\":[{\"id\":\"900\"}],", "\"id\":\"999\",",
            "\"version\":{\"number\":3},", "\"extra\":{\"x\":1,\"x\":2},"})
    void duplicateFieldsInCurrentPageBlockPreviewAndWrite(String duplicate) {
        currentPage = currentPage.replaceFirst("\\{", "{" + duplicate);
        for (boolean dryRun : new boolean[]{true, false}) {
            assertThrows(IOException.class, () -> service().updatePage("123", 4, null, "body", dryRun));
        }
        assertEquals(0, putCount.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"id\":\"999\",\"id\":\"123\",\"version\":{\"number\":5}}",
            "{\"id\":\"123\",\"version\":{\"number\":4,\"number\":5}}",
            "{\"id\":\"123\",\"version\":{\"number\":5},\"_links\":{\"webui\":\"/x\",\"webui\":\"/x\"}}"})
    void duplicateFieldsInPutAreInvalidEvenWhenLastValueMatches(String response) {
        assertInvalidResponse(response, "body");
    }

    @Test
    void acceptsMatchingNumericIdAndExactNextVersion() throws Exception {
        putResponseBody = "{\"id\":123,\"version\":{\"number\":5}}";
        var result = service().updatePage("123", 4, null, "body", false);
        assertTrue(result.updated());
        assertEquals("123", result.pageId());
        assertEquals(5, result.version());
        assertEquals(1, putCount.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-json", "null", "[]", "{\"id\":\"123\""})
    void invalidPutBodyDoesNotConfirmUpdate(String response) {
        assertInvalidResponse(response, "body");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"id\":null,", "\"id\":\"999\",", "\"id\":124,", "\"id\":123.0,"})
    void missingOrIncorrectIdDoesNotConfirmUpdate(String idField) {
        assertInvalidResponse("{" + idField + "\"version\":{\"number\":5}}", "id");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "{\"number\":null}", "{\"number\":4}", "{\"number\":6}",
            "{\"number\":5.0}", "{\"number\":\"5\"}", "{\"number\":4294967301}"})
    void invalidOrUnexpectedVersionDoesNotConfirmUpdate(String version) {
        assertInvalidResponse("{\"id\":\"123\",\"version\":" + version + "}", "version.number");
    }

    @Test
    void missingVersionInPutResponseYieldsInvalidResponse() {
        assertInvalidResponse("{\"id\":\"123\",\"title\":\"Changed title\"}", "version.number");
    }

    private void assertInvalidResponse(String response, String field) {
        putResponseBody = response;
        UpdatePageException e = assertThrows(UpdatePageException.class,
                () -> service().updatePage("123", 4, null, "<p>x</p>", false));
        assertEquals("UPDATE_RESPONSE_INVALID", e.errorCode());
        assertEquals("123", e.pageId());
        assertEquals(field, e.details().get("invalid_field"));
        assertEquals(5, e.details().get("expected_new_version"));
        assertEquals(1, putCount.get());
    }

    private PageService service() {
        return service("900");
    }

    private PageService service(String rootId) {
        var config = new ConfluenceConfig(baseUrl, "test-token", Duration.ofSeconds(2), Duration.ofSeconds(2), 10);
        return new PageService(new ConfluenceClient(config), rootId);
    }
}
