package org.example;

import com.sun.net.httpserver.HttpServer;
import org.example.config.ConfluenceConfig;
import org.example.service.PageService;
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

    @BeforeEach
    void startServer() throws IOException {
        putCount.set(0);
        putBody.set(null);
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
                byte[] bytes = """
                        {"id":"123","title":"Changed title","space":{"key":"DEV"},"version":{"number":5},"_links":{"webui":"/display/DEV/Changed+title"}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } else {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
            }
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
    void rejectsInvalidPageIdAndEmptyContentBeforeHttp() {
        assertThrows(IllegalArgumentException.class, () -> service().updatePage("../123", null, "<p>x</p>", false));
        assertThrows(IllegalArgumentException.class, () -> service().updatePage("123", null, " ", false));
        assertEquals(0, putCount.get());
    }

    private PageService service() {
        var config = new ConfluenceConfig(baseUrl, "test-token", Duration.ofSeconds(2), Duration.ofSeconds(2), 10);
        return new PageService(new ConfluenceClient(config));
    }
}
