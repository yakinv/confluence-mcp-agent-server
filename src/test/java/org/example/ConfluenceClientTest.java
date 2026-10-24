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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ConfluenceClientTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastAuthorization = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastPath.set(exchange.getRequestURI().toString());
            lastAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "diagnostic secret that must not leak".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(404, body.length);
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
