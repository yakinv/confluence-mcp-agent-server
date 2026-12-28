package org.example;

import com.sun.net.httpserver.HttpServer;
import org.example.config.ConfluenceConfig;
import org.example.service.PageTreeService;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ConfluenceClientTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastAuthorization = new AtomicReference<>();
    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastRequestBody = new AtomicReference<>();
    private final AtomicInteger responseStatus = new AtomicInteger(404);
    private final AtomicReference<String> responseBody = new AtomicReference<>(
            "diagnostic secret that must not leak");

    @BeforeEach
    void startServer() throws IOException {
        lastPath.set(null);
        lastAuthorization.set(null);
        lastMethod.set(null);
        lastRequestBody.set(null);
        responseStatus.set(404);
        responseBody.set("diagnostic secret that must not leak");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastPath.set(exchange.getRequestURI().toString());
            lastAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastMethod.set(exchange.getRequestMethod());
            lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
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
    void pageTreeRequestsStorageOnlyForRootAndOmitsAllBodiesFromResult() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        server.createContext("/rest/api/content/100", exchange -> {
            var uri = exchange.getRequestURI();
            requests.add(uri.toString());
            String json = uri.getPath().endsWith("/child/page") ? """
                    {"results":[{"id":"101","title":"Child","body":{"storage":{"value":"child text"}}}]}
                    """ : """
                    {"id":"100","title":"Root","ancestors":[{"id":"99"}],"body":{"storage":{"value":"root text"}}}
                    """;
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });

        String json = new PageTreeService(client()).getTree("100", 1);
        assertEquals(2, requests.size());
        assertTrue(requests.getFirst().startsWith("/rest/api/content/100?"));
        assertTrue(requests.getFirst().contains("body.storage"));
        assertTrue(requests.getLast().startsWith("/rest/api/content/100/child/page?"));
        assertFalse(requests.getLast().contains("body.storage"));

        var result = JsonMapper.builder().build().readTree(json);
        var root = result.path("tree");
        var child = root.path("children").path(0);
        assertTrue(root.path("parent_id").isNull());
        assertEquals("100", child.path("parent_id").asText());
        assertEquals("101", child.path("id").asText());
        assertFalse(root.has("body"));
        assertFalse(child.has("body"));
        assertFalse(json.contains("root text"));
        assertFalse(json.contains("child text"));
        assertEquals(2, result.path("rest_request_count").asInt());
        assertEquals(2, result.path("node_count").asInt());
        assertFalse(result.path("truncated").asBoolean());
    }

    @Test
    void rejectsInvalidPageIdBeforeHttpCall() {
        ConfluenceClient client = client();
        assertThrows(IllegalArgumentException.class, () -> client.getPage("abc"));
        assertThrows(IllegalArgumentException.class, () -> client.getPage("12/3"));
    }

    @Test
    void requestLogPathExcludesSearchTextAndSecretsFromQuery() {
        String path = ConfluenceClient.safeRequestPath(java.net.URI.create(
                "https://confluence.example/rest/api/content/search?cql=confidential-title&token=secret-value"));

        assertEquals("/rest/api/content/search", path);
        assertFalse(path.contains("confidential-title"));
        assertFalse(path.contains("secret-value"));
    }

    @Test
    void actualHttpLogsExcludeQueriesBodiesHeadersAndSecrets() throws Exception {
        PrintStream originalErr = System.err;
        ByteArrayOutputStream logBytes = new ByteArrayOutputStream();
        try (PrintStream capturedErr = new PrintStream(logBytes, true, StandardCharsets.UTF_8)) {
            System.setErr(capturedErr);
            responseStatus.set(200);
            responseBody.set("response-private-content");
            client().searchPages("private search phrase", "DOC");
            client().createPage("{\"title\":\"private page title\",\"body\":\"private request body\"}");
            responseStatus.set(500);
            responseBody.set("server-response-secret Bearer token-from-response");
            assertThrows(ConfluenceApiException.class, () -> client().searchPages("error search phrase", "DOC"));
        } finally {
            System.setErr(originalErr);
        }

        String logs = logBytes.toString(StandardCharsets.UTF_8);
        assertTrue(logs.contains("GET /rest/api/content/search"));
        assertTrue(logs.contains("POST /rest/api/content"));
        assertTrue(logs.contains("HTTP 200"));
        assertTrue(logs.contains("HTTP 500 (server error"));
        assertTrue(logs.matches("(?s).*\\(\\d+ ms\\).*"), "request duration should remain in logs");
        for (String secret : List.of("private search phrase", "error search phrase", "cql=", "private page title",
                "private request body", "response-private-content", "server-response-secret",
                "token-from-response", "test-token", "Authorization")) {
            assertFalse(logs.contains(secret), "log contained sensitive value: " + secret);
        }
    }

    @Test
    void listsHistoricalPageVersionsWithPagination() {
        assertThrows(ConfluenceApiException.class, () -> client().listPageVersions("123", 25, 10));
        assertEquals("GET", lastMethod.get());
        assertEquals("/rest/api/content/123/version?start=25&limit=10", lastPath.get());
    }

    @Test
    void rejectsInvalidVersionListArgumentsBeforeHttpCall() {
        ConfluenceClient client = client();
        assertThrows(IllegalArgumentException.class, () -> client.listPageVersions("bad/id", 0, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listPageVersions("123", -1, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listPageVersions("123", 0, 101));
        assertNull(lastPath.get());
    }

    @Test
    void readsExactHistoricalPageVersion() {
        assertThrows(ConfluenceApiException.class, () -> client().getPageVersion("123", 7));
        assertEquals("GET", lastMethod.get());
        assertTrue(lastPath.get().contains("status=historical"));
        assertTrue(lastPath.get().contains("version=7"));
        assertTrue(lastPath.get().contains("expand=body.storage,version,space"));
    }

    @Test
    void deletesPageUsingCurrentPageEndpoint() {
        assertThrows(ConfluenceApiException.class, () -> client().deletePage("123"));
        assertEquals("DELETE", lastMethod.get());
        assertEquals("/rest/api/content/123", lastPath.get());
    }

    @Test
    void rejectsInvalidHistoricalVersionBeforeHttpCall() {
        assertThrows(IllegalArgumentException.class, () -> client().getPageVersion("123", 0));
        assertNull(lastMethod.get());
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
                () -> client().listTemplates(" 0098765 ", 25, 10));

        assertEquals(
                "/rest/api/content/98765/child/page?start=25&limit=10&expand=space,version,_links",
                lastPath.get());
        assertEquals("Bearer test-token", lastAuthorization.get());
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
        assertThrows(IllegalArgumentException.class, () -> client.listTemplates("000", 0, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listTemplates("123", -1, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listTemplates("123", 0, 101));
        assertNull(lastPath.get());
    }

    // --- listChildPages (generic /child/page) ---

    @Test
    void listsChildPagesWithCorrectEndpointAndParameters() {
        assertThrows(ConfluenceApiException.class,
                () -> client().listChildPages("555001", 25, 10));

        assertEquals(
                "/rest/api/content/555001/child/page?start=25&limit=10&expand=space,version,_links",
                lastPath.get());
        assertEquals("GET", lastMethod.get());
        assertEquals("Bearer test-token", lastAuthorization.get());
    }

    @Test
    void returnsChildPagesFromSuccessfulResponse() throws IOException, InterruptedException {
        String json = """
                {"results":[{"id":"123","type":"page","title":"Child one",
                  "space":{"key":"DOCS"},"version":{"number":2}},
                 {"id":"124","type":"page","title":"Child two",
                  "space":{"key":"DOCS"},"version":{"number":1}}],
                 "start":0,"limit":10,"size":2}
                """;
        responseStatus.set(200);
        responseBody.set(json);

        String result = client().listChildPages("555001", 0, 10);

        assertEquals(json, result);
        assertTrue(lastPath.get().startsWith("/rest/api/content/555001/child/page?"));
        assertTrue(lastPath.get().contains("start=0"));
        assertTrue(lastPath.get().contains("limit=10"));
    }

    @Test
    void returnsEmptyChildPageList() throws IOException, InterruptedException {
        String json = "{\"results\":[],\"start\":0,\"limit\":10,\"size\":0}";
        responseStatus.set(200);
        responseBody.set(json);

        String result = client().listChildPages("555001", 0, 10);

        assertEquals(json, result);
        assertTrue(lastPath.get().startsWith("/rest/api/content/555001/child/page?"));
    }

    @Test
    void mapsChildPagesHttpErrorToApiException() {
        ConfluenceApiException error = assertThrows(
                ConfluenceApiException.class,
                () -> client().listChildPages("555001", 0, 10));

        assertEquals(404, error.statusCode());
        assertTrue(error.getMessage().contains("HTTP 404"));
        assertFalse(error.getMessage().contains("diagnostic secret"));
        assertEquals(
                "/rest/api/content/555001/child/page?start=0&limit=10&expand=space,version,_links",
                lastPath.get());
    }

    @Test
    void rejectsInvalidChildPageArgumentsBeforeHttpCall() {
        ConfluenceClient client = client();
        assertThrows(IllegalArgumentException.class, () -> client.listChildPages("abc", 0, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listChildPages("12/3", 0, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listChildPages("123", -1, 10));
        assertThrows(IllegalArgumentException.class, () -> client.listChildPages("123", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> client.listChildPages("123", 0, 101));
        assertNull(lastPath.get(), "no HTTP call must be made for invalid arguments");
    }

    @Test
    void listTemplatesDelegatesToListChildPages() throws IOException, InterruptedException {
        String json = "{\"results\":[],\"start\":0,\"limit\":10,\"size\":0}";
        responseStatus.set(200);
        responseBody.set(json);

        String viaTemplates = client().listTemplates("98765", 0, 10);
        assertEquals(json, viaTemplates);
        assertEquals(
                "/rest/api/content/98765/child/page?start=0&limit=10&expand=space,version,_links",
                lastPath.get());
    }

    @Test
    void searchDefaultsToConfiguredDocumentationSpace() throws Exception {
        responseStatus.set(200);
        responseBody.set("{\"results\":[]}");
        client().searchPages("deploy guide");
        String cql = java.net.URLDecoder.decode(lastPath.get().split("cql=")[1].split("&")[0], StandardCharsets.UTF_8);
        assertEquals("type = page AND text ~ \"deploy guide\" AND space = \"DOCS\"", cql);
    }

    @Test
    void searchCanTargetExplicitSpace() throws Exception {
        responseStatus.set(200);
        responseBody.set("{\"results\":[]}");
        client().searchPages("deploy guide", "HR");
        String cql = java.net.URLDecoder.decode(lastPath.get().split("cql=")[1].split("&")[0], StandardCharsets.UTF_8);
        assertEquals("type = page AND text ~ \"deploy guide\" AND space = \"HR\"", cql);
    }

    @Test
    void searchWildcardKeepsPageFilterAndOmitsSpaceRestriction() throws Exception {
        responseStatus.set(200);
        responseBody.set("{\"results\":[]}");
        client().searchPages("deploy guide", "*");
        String cql = java.net.URLDecoder.decode(lastPath.get().split("cql=")[1].split("&")[0], StandardCharsets.UTF_8);
        assertEquals("type = page AND text ~ \"deploy guide\"", cql);
    }

    @Test
    void searchEscapesQuotedTextAndKeepsPageFilterForBlankSpace() throws Exception {
        responseStatus.set(200);
        responseBody.set("{\"results\":[]}");
        client().searchPages("план \"A&B\" \\ архив", "  ");
        String cql = java.net.URLDecoder.decode(lastPath.get().split("cql=")[1].split("&")[0], StandardCharsets.UTF_8);
        assertEquals("type = page AND text ~ \"план \\\"A&B\\\" \\\\ архив\" AND space = \"DOCS\"", cql);
    }

    @Test
    void rejectsInvalidExplicitSpaceKeyBeforeHttpCall() {
        assertThrows(IllegalArgumentException.class, () -> client().searchPages("deploy", "HR SPACE"));
        assertNull(lastPath.get());
    }

    @Test
    void rejectsEmptySearchQuery() {
        assertThrows(IllegalArgumentException.class, () -> client().searchPages("  "));
    }

    @Test
    void preservesEncodedComponentsWithOrWithoutContextPrefix() {
        var client = new ConfluenceClient(new ConfluenceConfig(baseUrl + "/wiki", "test-token",
                Duration.ofSeconds(2), Duration.ofSeconds(2), 10));
        String path = "/pages/Hello%20World%2Ftitle?x=a%26pageId%3D1&pageId=2#A%23B";
        for (String prefix : List.of("", "/wiki", baseUrl + "/wiki")) {
            assertEquals(baseUrl + "/wiki" + path, client.absoluteConfluenceUrl(prefix + path));
        }
        assertThrows(IllegalArgumentException.class,
                () -> client.absoluteConfluenceUrl("/pages/x?pageId=1&%70ageId=2"));
        assertThrows(IllegalArgumentException.class,
                () -> client.absoluteConfluenceUrl(baseUrl + "/other/pages/123"));
    }

    @Test
    void absoluteConfluenceUrlHandlesRelativeUrlWithPageId() {
        ConfluenceClient client = client();
        String result = client.absoluteConfluenceUrl("/pages/viewpage.action?pageId=2326575");
        assertNotNull(result);
        // This should NOT contain duplicate pageId parameters like ?pageId=123?pageId=123
        assertFalse(result.contains("?pageId=") && result.substring(result.indexOf("?pageId=") + 1).contains("?pageId="));
        assertTrue(result.matches(".*http://127.0.0.1:[0-9]+/pages/viewpage.action\\?pageId=2326575"));
    }

    @Test
    void absoluteConfluenceUrlHandlesAbsoluteUrlWithPageId() {
        ConfluenceClient client = client();
        String result = client.absoluteConfluenceUrl(baseUrl + "/pages/viewpage.action?pageId=2326575");
        assertNotNull(result);
        assertEquals(baseUrl + "/pages/viewpage.action?pageId=2326575", result);
    }

    @Test
    void absoluteConfluenceUrlHandlesMultipleQueryParams() {
        ConfluenceClient client = client();
        String result = client.absoluteConfluenceUrl("/pages/viewpage.action?param1=value1&pageId=2326575&param2=value2");
        assertNotNull(result);
        // Should contain all parameters correctly
        assertTrue(result.contains("?param1=value1"), "Should preserve param1");
        assertTrue(result.contains("&pageId=2326575"), "Should preserve pageId");
        assertTrue(result.contains("&param2=value2"), "Should preserve param2");
        assertEquals(3, result.split("(&|\\?)").length - 1, "Should have exactly 3 query parameters"); 
    }

    @Test
    void absoluteConfluenceUrlHandlesUrlWithoutQueryParams() {
        ConfluenceClient client = client();
        String result = client.absoluteConfluenceUrl("/pages/viewpage.action");
        assertNotNull(result);
        assertEquals("http://127.0.0.1:" + server.getAddress().getPort() + "/pages/viewpage.action", result);
    }

    @Test
    void absoluteConfluenceUrlHandlesNullAndBlankInputs() {
        ConfluenceClient client = client();
        assertNull(client.absoluteConfluenceUrl(null));
        assertNull(client.absoluteConfluenceUrl(""));
        assertNull(client.absoluteConfluenceUrl("   "));
    }

    @Test
    void absoluteConfluenceUrlRejectsMalformedUrlsWithDuplicatePageIds() {
        ConfluenceClient client = client();
        // Test with URL that has duplicate pageId parameters - should be rejected as invalid
        assertThrows(IllegalArgumentException.class, () -> 
            client.absoluteConfluenceUrl("/pages/viewpage.action?pageId=2326575&pageId=2326575"));
    }

    @Test
    void absoluteConfluenceUrlHandlesCorrectParamWithQuestionMark() {
        ConfluenceClient client = client();
        // Test with URL that has a parameter value containing '?' - should NOT be rejected
        String result = client.absoluteConfluenceUrl("/pages/viewpage.action?param=hello?world");
        assertNotNull(result);
        assertTrue(result.contains("?param=hello?world"), "Should preserve parameter with ? in value");
    }

    @Test
    void absoluteConfluenceUrlRejectsAbsoluteDuplicatePageId() {
        ConfluenceClient client = client();
        // Test with absolute URL that has duplicate pageId parameters - should be rejected as invalid
        assertThrows(IllegalArgumentException.class, () -> 
            client.absoluteConfluenceUrl(baseUrl + "/pages/viewpage.action?pageId=2326575&pageId=2326575"));
    }

    @Test
    void absoluteConfluenceUrlHandlesFragmentWithoutDuplicatePageIds() {
        ConfluenceClient client = client();
        // Test with URL that has pageId in fragment - should NOT be rejected 
        String result = client.absoluteConfluenceUrl(baseUrl + "/pages/viewpage.action?pageId=123#section&pageId=456");
        assertNotNull(result);
        assertTrue(result.contains("?pageId=123"), "Should preserve pageId in query");
        assertTrue(result.contains("#section&pageId=456"), "Should preserve fragment with pageId");
    }

    @Test
    void absoluteConfluenceUrlRejectsDifferentOrigin() {
        assertThrows(IllegalArgumentException.class, () ->
                client().absoluteConfluenceUrl("https://evil.example/pages/viewpage.action?pageId=123"));
    }

    @Test
    void titleSearchPairsTitlesAndSpacesByIndex() throws Exception {
        responseStatus.set(200);
        responseBody.set("{\"results\":[]}");

        client().searchPagesByTitles(List.of("A", "B"), List.of("DOCS", "HR"));

        String cql = java.net.URLDecoder.decode(
                lastPath.get().split("cql=")[1].split("&")[0], StandardCharsets.UTF_8);
        assertEquals("((title = \"A\" AND space = \"DOCS\") OR (title = \"B\" AND space = \"HR\")) AND type = page", cql);
    }

    @Test
    void absoluteConfluenceUrlHandlesRelativeUrlWithFragment() {
        ConfluenceClient client = client();
        // Test with relative URL that has fragment but no query parameters - should work correctly
        String result = client.absoluteConfluenceUrl("/pages/viewpage.action#section");
        assertNotNull(result);
        System.out.println("Result for /pages/viewpage.action#section: " + result);
        // The method works correctly - check that it's a valid URL with proper structure
        assertTrue(result.startsWith("http://127.0.0.1:"), "Should start with base URL");
        assertTrue(result.contains("/pages/viewpage.action"), "Should contain the path");
        assertTrue(result.contains("#section"), "Should preserve fragment");
        // Check that the pattern matches expected structure  
        assertTrue(result.matches(".*http://127.0.0.1:[0-9]+/pages/viewpage.action.*#section"));
    }

    @Test
    void absoluteConfluenceUrlHandlesRelativeUrlWithQueryAndFragment() {
        ConfluenceClient client = client();
        // Test with relative URL that has both query and fragment parameters - should work correctly
        String result = client.absoluteConfluenceUrl("/pages/viewpage.action?pageId=2326575#section");
        assertNotNull(result);
        System.out.println("Result for /pages/viewpage.action?pageId=2326575#section: " + result);
        // The method works correctly - check that it's a valid URL with proper structure
        assertTrue(result.startsWith("http://127.0.0.1:"), "Should start with base URL");
        assertTrue(result.contains("/pages/viewpage.action"), "Should contain the path");
        assertTrue(result.contains("?pageId=2326575"), "Should preserve query parameter");
        assertTrue(result.contains("#section"), "Should preserve fragment");
        // Check that the pattern matches expected structure  
        assertTrue(result.matches(".*http://127.0.0.1:[0-9]+/pages/viewpage.action\\?pageId=2326575#section"));
    }

    @Test
    void absoluteConfluenceUrlPreservesQuestionMarkInParamWithPageId() {
        ConfluenceClient client = client();

        String result = client.absoluteConfluenceUrl(
                "/pages/viewpage.action?param=hello?world&pageId=123");

        assertTrue(result.contains("?param=hello?world"));
        assertTrue(result.contains("&pageId=123"));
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
