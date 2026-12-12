package org.example;

import com.sun.net.httpserver.HttpServer;
import org.example.config.ConfluenceConfig;
import org.example.service.TemplateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class TemplateServiceTest {

    private HttpServer server;
    private String baseUrl;

    private final Map<String, PropertyResponse> properties =
            new ConcurrentHashMap<>();

    private static final String PAGE_LIST = """
            {
              "results": [
                {"id": "101", "title": "Active template"},
                {"id": "102", "title": "Page without property"},
                {"id": "103", "title": "Inactive template"}
              ],
              "start": 0,
              "limit": 25,
              "size": 3
            }
            """;

    private static final String VALID_PROPERTY = """
            {
              "id": "5001",
              "key": "ai-document-template",
              "value": {
                "schemaVersion": 1,
                "templateType": "technical-specification",
                "description": "Technical specification template",
                "active": true
              }
            }
            """;

    @BeforeEach
    void startServer() throws IOException {
        properties.clear();

        properties.put("101", new PropertyResponse(200, VALID_PROPERTY));
        properties.put("102", new PropertyResponse(404, ""));
        properties.put("103", new PropertyResponse(200, """
                {
                  "value": {
                    "schemaVersion": 1,
                    "templateType": "old-template",
                    "description": "Inactive template",
                    "active": false
                  }
                }
                """));

        server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();

            if (path.endsWith("/child/page")) {
                send(exchange, 200, PAGE_LIST);
                return;
            }

            String marker = "/property/ai-document-template";
            int markerIndex = path.indexOf(marker);

            if (markerIndex >= 0) {
                String prefix = path.substring(0, markerIndex);
                String pageId = prefix.substring(
                        prefix.lastIndexOf('/') + 1);

                PropertyResponse property = properties.get(pageId);

                if (property == null) {
                    send(exchange, 404, "");
                } else {
                    send(exchange, property.status(), property.body());
                }
                return;
            }

            send(exchange, 404, "");
        });

        server.start();

        baseUrl = "http://127.0.0.1:"
                + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void returnsOnlyActiveTemplates() throws Exception {
        TemplateService service = service();

        String result = service.listTemplates("900", 0, 25);

        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var json = mapper.readTree(result);

        assertEquals(1, json.path("results").size());
        assertEquals("101", json.path("results").get(0).path("id").asText());

        // Pagination metadata describes the original child-page response.
        assertEquals(3, json.path("size").asInt());
        assertEquals(0, json.path("start").asInt());
        assertEquals(25, json.path("limit").asInt());
    }

    @Test
    void treatsMissingPropertyAsNotActiveTemplate() throws Exception {
        assertFalse(service().isActiveTemplate("102"));
    }

    @Test
    void rejectsInactiveTemplate() throws Exception {
        assertFalse(service().isActiveTemplate("103"));
    }

    @Test
    void acceptsValidActiveTemplate() throws Exception {
        assertTrue(service().isActiveTemplate("101"));
    }

    @Test
    void rejectsStringSchemaVersion() throws Exception {
        assertInvalidProperty("""
                {
                  "value": {
                    "schemaVersion": "1",
                    "templateType": "technical-specification",
                    "description": "Description",
                    "active": true
                  }
                }
                """);
    }

    @Test
    void rejectsNonIntegerSchemaVersion() throws Exception {
        assertInvalidProperty("""
                {
                  "value": {
                    "schemaVersion": 1.0,
                    "templateType": "technical-specification",
                    "description": "Description",
                    "active": true
                  }
                }
                """);
    }

    @Test
    void rejectsSchemaVersionOutsideIntRange() throws Exception {
        assertInvalidProperty("""
                {
                  "value": {
                    "schemaVersion": 4294967297,
                    "templateType": "technical-specification",
                    "description": "Description",
                    "active": true
                  }
                }
                """);
    }

    @Test
    void rejectsBlankTemplateType() throws Exception {
        assertInvalidProperty("""
                {
                  "value": {
                    "schemaVersion": 1,
                    "templateType": "   ",
                    "description": "Description",
                    "active": true
                  }
                }
                """);
    }

    @Test
    void rejectsBlankDescription() throws Exception {
        assertInvalidProperty("""
                {
                  "value": {
                    "schemaVersion": 1,
                    "templateType": "technical-specification",
                    "description": "  ",
                    "active": true
                  }
                }
                """);
    }

    @Test
    void rejectsStringActiveFlag() throws Exception {
        assertInvalidProperty("""
                {
                  "value": {
                    "schemaVersion": 1,
                    "templateType": "technical-specification",
                    "description": "Description",
                    "active": "true"
                  }
                }
                """);
    }

    @Test
    void propagatesForbiddenInsteadOfTreatingItAsInactive() {
        properties.put("104", new PropertyResponse(403, "forbidden"));

        assertThrows(
                ConfluenceApiException.class,
                () -> service().isActiveTemplate("104"));
    }

    @Test
    void propagatesServerErrorInsteadOfReturningPartialList() {
        properties.put("101", new PropertyResponse(200, VALID_PROPERTY));
        properties.put("102", new PropertyResponse(500, "internal error"));

        assertThrows(
                ConfluenceApiException.class,
                () -> service().listTemplates("900", 0, 25));
    }

    private void assertInvalidProperty(String body) throws Exception {
        properties.put("101", new PropertyResponse(200, body));

        assertFalse(service().isActiveTemplate("101"));
    }

    private TemplateService service() {
        ConfluenceConfig config = new ConfluenceConfig(
                baseUrl,
                "test-token",
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                10);

        return new TemplateService(new ConfluenceClient(config));
    }

    private static void send(
            com.sun.net.httpserver.HttpExchange exchange,
            int status,
            String body
    ) throws IOException {

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);

        if (status == 404 && bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }

        exchange.getResponseHeaders().add(
                "Content-Type", "application/json; charset=utf-8");

        exchange.sendResponseHeaders(status, bytes.length);

        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private record PropertyResponse(int status, String body) {
    }
}