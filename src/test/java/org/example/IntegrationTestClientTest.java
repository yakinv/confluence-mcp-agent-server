package org.example;

import com.sun.net.httpserver.HttpServer;
import org.example.config.ConfluenceConfig;
import org.example.service.DocumentCreationService;
import org.example.service.PageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationTestClientTest {
    private static final String PARENT = """
            {"id":"123","type":"page","space":{"key":"TEST"}}
            """;
    private static final String PAYLOAD = """
            {"ancestors":[{"id":"123"}],"space":{"key":"TEST"}}
            """;
    private final AtomicInteger posts = new AtomicInteger();
    private final AtomicInteger reads = new AtomicInteger();
    private volatile String parent = PARENT;
    private HttpServer server;
    private ConfluenceConfig config;
    private IntegrationTestClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rest/api/content", exchange -> {
            String response;
            if ("POST".equals(exchange.getRequestMethod())) {
                posts.incrementAndGet();
                response = """
                        {"id":"456","version":{"number":1},"space":{"key":"TEST"}}
                        """;
            } else if (exchange.getRequestURI().getPath().endsWith("/321")) {
                response = """
                        {"id":"321","type":"page","ancestors":[{"id":"900"}],"version":{"number":1}}
                        """;
            } else {
                reads.incrementAndGet();
                response = parent;
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        config = new ConfluenceConfig("http://127.0.0.1:" + server.getAddress().getPort(),
                "test-token", Duration.ofSeconds(2), Duration.ofSeconds(2), 10);
        client = new IntegrationTestClient(config, "123", "TEST");
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void requiresExplicitTestSettings() {
        assertThrows(IllegalStateException.class, () -> new IntegrationTestClient(config, "123", null));
        assertThrows(IllegalStateException.class, () -> new IntegrationTestClient(config, "123", " "));
        assertThrows(IllegalStateException.class, () -> new IntegrationTestClient(config, "bad", "TEST"));
    }

    @Test
    void bothCreationPathsRejectAnotherSpaceBeforePost() {
        parent = PARENT.replace("TEST", "OTHER");
        var plain = new PageService(client);
        var template = new DocumentCreationService(client, "900");
        assertThrows(AssertionError.class, () -> plain.createPage("123", "Title", "Body", false));
        assertThrows(AssertionError.class, () ->
                template.createPageFromTemplate("123", "Title", "321", 1, "Body", false));
        assertEquals(0, posts.get());
    }

    @Test
    void rechecksParentEvenWhenPayloadMatchesTestSettings() {
        for (String invalid : new String[]{PARENT.replace("TEST", "OTHER"), PARENT.replace("123", "999"),
                PARENT.replace("page", "blogpost"), "{\"id\":\"123\",\"type\":\"page\"}"}) {
            parent = invalid;
            assertThrows(AssertionError.class, () -> client.createPage(PAYLOAD));
        }
        assertThrows(AssertionError.class, () -> client.createPage(PAYLOAD.replace("123", "999")));
        assertEquals(4, reads.get());
        assertEquals(0, posts.get());
    }

    @Test
    void permitsBothCreationPathsUnderVerifiedParent() throws Exception {
        assertTrue(new PageService(client).createPage("123", "Title", "Body", false).created());
        assertTrue(new DocumentCreationService(client, "900")
                .createPageFromTemplate("123", "Title", "321", 1, "Body", false).success());
        assertEquals(4, reads.get());
        assertEquals(2, posts.get());
    }
}
