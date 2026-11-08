package org.example;

import com.sun.net.httpserver.HttpServer;
import org.example.config.ConfluenceConfig;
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

class ConfluenceClientTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastAuthorization = new AtomicReference<>();
    private final AtomicInteger responseStatus = new AtomicInteger(404);
    private final AtomicReference<String> responseBody = new AtomicReference<>(
            "diagnostic secret that must not leak");

    @BeforeEach
    void startServer() throws IOException {
        lastPath.set(null);
        lastAuthorization.set(null);
        responseStatus.set(404);
        responseBody.set("diagnostic secret that must not leak");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastPath.set(exchange.getRequestURI().toString());
            lastAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus.get(), body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void rejectsInvalidPageIdBeforeHttpCall() {
        ConfluenceClient client = client();
        assertThrows(IllegalArgumentException.class, () -> client.getPage("abc"));
        assertThrows(IllegalArgumentException.class, () -> client.getPage("12/3"));
    }

    @Test
    void mapsHttpStatusToSafeApiException() {
        ConfluenceApiException error = assertThrows(
                ConfluenceApiException.class,
                () -> client().getPage("123"));

        assertEquals(404, error.statusCode());
        assertTrue(error.getMessage().contains("HTTP 404"));
        assertFalse(error.getMessage().contains("diagnostic secret"));
        assertEquals("Bearer test-token", lastAuthorization.get());
    }

    @Test
    void searchEncodesQueryAndUsesConfiguredLimit() {
        ConfluenceClient client = clientWithSearchLimit(25);
        assertThrows(ConfluenceApiException.class, () -> client.searchPages("deploy guide"));

        assertNotNull(lastPath.get());
        assertTrue(lastPath.get().startsWith("/rest/api/content/search?cql="));
        assertTrue(lastPath.get().contains("limit=25"));
    }

    @Test
    void listsPagesWithSpaceAndPaginationParameters() {
        assertThrows(ConfluenceApiException.class, () -> client().listPages("DEV", 25, 10));
        assertNotNull(lastPath.get());
        assertTrue(lastPath.get().startsWith("/rest/api/content?"));
        assertTrue(lastPath.get().contains("spaceKey=DEV"));
        assertTrue(lastPath.get().contains("type=page"));
        assertTrue(lastPath.get().contains("start=25"));
        assertTrue(lastPath.get().contains("limit=10"));
        assertTrue(lastPath.get().contains("expand=space,version,_links"));
    }

    @Test
    void listsPagesFromSuccessfulResponse() throws IOException, InterruptedException {
        String json = """
                {"results":[{"id":"123","type":"page","title":"Deployment guide",
                  "space":{"key":"DOCS","name":"Documentation"},
                  "version":{"number":3},"_links":{"webui":"/display/DOCS/Deployment+guide"}}],
                 "start":0,"limit":10,"size":1,"_links":{"self":"/rest/api/content?spaceKey=DOCS"}}
                """;
        responseStatus.set(200);
        responseBody.set(json);

        String result = client().listPages("DOCS", 0, 10);

        assertEquals(json, result);
        assertNotNull(lastPath.get());
        assertTrue(lastPath.get().startsWith("/rest/api/content?"));
        assertTrue(lastPath.get().contains("spaceKey=DOCS"));
        assertEquals("Bearer test-token", lastAuthorization.get());
    }

    @Test
    void rejectsInvalidListPagesArgumentsBeforeHttpCall() {
        ConfluenceClient client = client();
        assertThrows(IllegalArgumentException.class, () -> client.listPages("bad key", 0, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listPages("DEV", -1, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listPages("DEV", 0, 101));
        assertNull(lastPath.get());
    }

    @Test
    void listsTemplatesFromCatalogRootWithPagination() {
        assertThrows(ConfluenceApiException.class,
                () -> client().listTemplates("98765", 25, 10));

        assertEquals(
                "/rest/api/content/98765/child/page?start=25&limit=10&expand=space,version,_links",
                lastPath.get());
        assertEquals("Bearer test-token", lastAuthorization.get());
    }

    @Test
    void readsContentPropertyUsingDedicatedEndpoint() throws Exception {
        String json = """
            {
              "id": "2129933",
              "key": "ai-document-template",
              "value": {
                "schemaVersion": 1,
                "templateType": "technical-specification",
                "description": "Technical specification template",
                "active": true
              }
            }
            """;

        responseStatus.set(200);
        responseBody.set(json);

        String result = client().getContentProperty(
                "917507", "ai-document-template");

        assertEquals(json, result);
        assertEquals(
                "/rest/api/content/917507/property/ai-document-template",
                lastPath.get());
        assertEquals("Bearer test-token", lastAuthorization.get());
    }

    @Test
    void mapsContentPropertyNotFoundToApiException() {
        ConfluenceApiException error = assertThrows(
                ConfluenceApiException.class,
                () -> client().getContentProperty(
                        "917507", "ai-document-template"));

        assertEquals(404, error.statusCode());
        assertEquals(
                "/rest/api/content/917507/property/ai-document-template",
                lastPath.get());
    }

    @Test
    void rejectsInvalidContentPropertyArgumentsBeforeHttpCall() {
        ConfluenceClient client = client();

        assertThrows(
                IllegalArgumentException.class,
                () -> client.getContentProperty("abc", "ai-document-template"));

        assertThrows(
                IllegalArgumentException.class,
                () -> client.getContentProperty("123", "bad/key"));

        assertThrows(
                IllegalArgumentException.class,
                () -> client.getContentProperty("123", " "));

        assertNull(lastPath.get());
    }

    @Test
    void returnsTemplateListFromSuccessfulResponse() throws IOException, InterruptedException {
        String json = """
                {"results":[{"id":"123","type":"page","title":"Technical specification",
                  "space":{"key":"DOCS"},"version":{"number":4}}],
                 "start":0,"limit":25,"size":1}
                """;
        responseStatus.set(200);
        responseBody.set(json);

        assertEquals(json, client().listTemplates("98765", 0, 25));
        assertTrue(lastPath.get().startsWith("/rest/api/content/98765/child/page?"));
    }

    @Test
    void rejectsInvalidTemplateCatalogArgumentsBeforeHttpCall() {
        ConfluenceClient client = client();
        assertThrows(IllegalArgumentException.class, () -> client.listTemplates("abc", 0, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listTemplates("123", -1, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listTemplates("123", 0, 101));
        assertNull(lastPath.get());
    }

    @Test
    void rejectsEmptySearchQuery() {
        assertThrows(IllegalArgumentException.class, () -> client().searchPages("  "));
    }

    private ConfluenceClient client() {
        return clientWithSearchLimit(10);
    }

    private ConfluenceClient clientWithSearchLimit(int limit) {
        return new ConfluenceClient(new ConfluenceConfig(
                baseUrl,
                "test-token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                limit));
    }
}
