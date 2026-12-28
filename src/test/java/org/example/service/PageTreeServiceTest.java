package org.example.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.example.ConfluenceGateway;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PageTreeServiceTest {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    void returnsRecursiveTreeAndParentLinksWithoutReadingChildContent() throws Exception {
        FakeGateway gateway = new FakeGateway();
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 2));

        JsonNode root = result.path("tree");
        assertEquals("1", root.path("id").asText());
        assertEquals("Root", root.path("title").asText());
        assertTrue(root.path("parent_id").isNull());
        assertEquals("2", root.path("children").get(0).path("id").asText());
        assertEquals("1", root.path("children").get(0).path("parent_id").asText());
        assertEquals("3", root.path("children").get(0).path("children").get(0).path("id").asText());
        assertEquals(2, gateway.childCalls);
        assertEquals(1, gateway.pageReads);
    }

    @Test
    void depthZeroReturnsOnlyRoot() throws Exception {
        FakeGateway gateway = new FakeGateway();
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 0));
        assertTrue(result.path("tree").path("children").isEmpty());
        assertEquals(0, gateway.childCalls);
    }

    @Test
    void exactlyOneThousandNodesAreReturnedWithoutFalseTruncation() throws Exception {
        WideGateway gateway = new WideGateway(999, false);
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 1));

        assertFalse(result.path("truncated").asBoolean());
        assertEquals(PageTreeService.MAX_NODES, result.path("node_count").asInt());
        assertEquals(PageTreeService.MAX_NODES, countNodes(result.path("tree")));
        assertEquals(1 + gateway.childCalls, result.path("rest_request_count").asInt());
    }

    @Test
    void treeLargerThanNodeLimitIsTruncatedWithoutExceedingLimit() throws Exception {
        WideGateway gateway = new WideGateway(1_000, false);
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 1));

        assertTrue(result.path("truncated").asBoolean());
        assertEquals(PageTreeService.MAX_NODES, result.path("node_count").asInt());
        assertTrue(result.path("rest_request_count").asInt() <= PageTreeService.MAX_REST_REQUESTS);
        assertEquals(PageTreeService.MAX_NODES, countNodes(result.path("tree")));
    }

    @Test
    void preservesDepthLimitForDeepTree() throws Exception {
        FakeGateway gateway = new FakeGateway();
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 2));

        assertEquals(2, result.path("tree").path("children").get(0)
                .path("children").get(0).path("depth").asInt());
        assertTrue(result.path("tree").path("children").get(0)
                .path("children").get(0).path("children").isEmpty());
        assertFalse(result.path("truncated").asBoolean());
    }

    @Test
    void processesLastAllowedRestResponseAndDoesNotMakeOneThousandAndFirstRequest() throws Exception {
        WideGateway gateway = new WideGateway(1_000, true);
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 2));

        assertTrue(result.path("truncated").asBoolean());
        assertEquals(PageTreeService.MAX_REST_REQUESTS, gateway.pageReads + gateway.childCalls);
        assertEquals(PageTreeService.MAX_REST_REQUESTS, result.path("rest_request_count").asInt());
        assertEquals(PageTreeService.MAX_NODES, result.path("node_count").asInt());
        assertTrue(containsId(result.path("tree"), "5000"),
                "the child in the last allowed REST response must be included");
        assertTrue(containsId(result.path("tree"), "5001"),
                "all children in the last allowed REST response must be included");
    }

    @Test
    void requestLimitInFirstFetchedChildKeepsAllAlreadyFetchedSiblings() throws Exception {
        WideGateway gateway = new WideGateway(1_000, true);
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 3));

        assertTrue(result.path("truncated").asBoolean());
        assertEquals(PageTreeService.MAX_REST_REQUESTS, gateway.pageReads + gateway.childCalls);
        assertEquals(PageTreeService.MAX_REST_REQUESTS, result.path("rest_request_count").asInt());
        assertEquals(PageTreeService.MAX_NODES, result.path("node_count").asInt());
        assertTrue(gateway.lastResponseServed);
        assertEquals(PageTreeService.MAX_REST_REQUESTS, gateway.lastResponseRequestNumber);
        JsonNode firstChild = findNode(result.path("tree"), "5000");
        JsonNode secondChild = findNode(result.path("tree"), "5001");
        assertNotNull(firstChild, "first child from last response must be present");
        assertNotNull(secondChild, "remaining child from last response must be present");
        assertEquals(2, firstChild.path("depth").asInt());
        assertEquals(2, secondChild.path("depth").asInt());
        assertTrue(firstChild.path("children").isEmpty());
        assertTrue(secondChild.path("children").isEmpty());
    }

    private static int countNodes(JsonNode node) {
        int count = 1;
        for (JsonNode child : node.path("children")) count += countNodes(child);
        return count;
    }

    private static boolean containsId(JsonNode node, String id) {
        if (id.equals(node.path("id").asText())) return true;
        for (JsonNode child : node.path("children")) if (containsId(child, id)) return true;
        return false;
    }

    private static JsonNode findNode(JsonNode node, String id) {
        if (id.equals(node.path("id").asText())) return node;
        for (JsonNode child : node.path("children")) {
            JsonNode match = findNode(child, id);
            if (match != null) return match;
        }
        return null;
    }

    @Test
    void rejectsNonNumericRootId() {
        assertThrows(IllegalArgumentException.class, () -> new PageTreeService(new FakeGateway()).getTree("abc", 1));
    }

    @Test
    void continuesShortBatchUsingActualCountAndOriginalEndpoint() throws Exception {
        var gateway = new FakeGateway() {
            @Override public String listChildPages(String parent, int start, int limit) {
                assertEquals("1", parent);
                assertEquals(100, limit);
                return switch (start) {
                    case 0 -> """
                            {"results":[{"id":"2"}],"limit":1,"_links":{"next":"https://other.example/next"}}
                            """;
                    case 1 -> """
                            {"results":[{"id":"3"}],"limit":1}
                            """;
                    default -> throw new AssertionError(start);
                };
            }
        };
        JsonNode result = MAPPER.readTree(new PageTreeService(gateway).getTree("1", 1));
        assertEquals("3", result.at("/tree/children/1/id").asText());
        assertEquals(3, result.path("rest_request_count").asInt());
        assertFalse(result.path("truncated").asBoolean());
    }

    @Test
    void rejectsMalformedChildListingsInsteadOfReportingCompleteTree() {
        for (String json : List.of("{}", "{\"results\":null}", "{\"results\":{}}",
                "{\"results\":[],\"_links\":{\"next\":\"/next\"}}",
                "{\"results\":[],\"size\":1}", "{\"results\":[],\"start\":1}",
                "{\"results\":[],\"_links\":[]}",
                "{\"results\":[{\"id\":\"2\"}],\"_links\":{\"next\":42}}")) {
            var gateway = new FakeGateway() {
                @Override public String listChildPages(String parent, int start, int limit) { return json; }
            };
            assertThrows(IOException.class, () -> new PageTreeService(gateway).getTree("1", 1), json);
        }
    }

    private static class FakeGateway implements ConfluenceGateway {
        int childCalls;
        int pageReads;
        @Override public String getPage(String id) {
            pageReads++;
            return page(id, id.equals("1") ? "Root" : "Child", 1);
        }
        @Override public String listChildPages(String parent, int start, int limit) {
            childCalls++;
            if (start > 0) return "{\"results\":[],\"size\":0}";
            return switch (parent) {
                case "1" -> "{\"size\":1,\"results\":[" + page("2", "A", 2) + "]}";
                case "2" -> "{\"size\":1,\"results\":[" + page("3", "B", 3) + "]}";
                default -> "{\"size\":0,\"results\":[]}";
            };
        }
        private String page(String id, String title, int version) {
            return "{\"id\":\"" + id + "\",\"title\":\"" + title + "\",\"version\":{\"number\":" + version + "},\"_links\":{\"webui\":\"/pages/" + id + "\"}}";
        }
        @Override public String createPage(String payload) { throw new UnsupportedOperationException(); }
        @Override public String updatePage(String id, String payload) { throw new UnsupportedOperationException(); }
        @Override public String listAttachments(String id, int start, int limit) { throw new UnsupportedOperationException(); }
        @Override public String absoluteConfluenceUrl(String path) { return "https://confluence.example" + path; }
    }

    private static final class WideGateway implements ConfluenceGateway {
        private final int childCount;
        private final boolean includeChildInLastRequest;
        int childCalls;
        int pageReads;
        boolean lastResponseServed;
        int lastResponseRequestNumber;

        WideGateway(int childCount, boolean includeChildInLastRequest) {
            this.childCount = childCount;
            this.includeChildInLastRequest = includeChildInLastRequest;
        }

        @Override public String getPage(String id) { pageReads++; return page(id, "Node " + id); }
        @Override public String listChildPages(String parent, int start, int limit) {
            childCalls++;
            if (!"1".equals(parent)) {
                if (includeChildInLastRequest && pageReads + childCalls == PageTreeService.MAX_REST_REQUESTS) {
                    lastResponseServed = true;
                    lastResponseRequestNumber = pageReads + childCalls;
                    return "{\"results\":[" + page("5000", "Last allowed child") + ","
                            + page("5001", "Second last allowed child") + "]}";
                }
                return "{\"results\":[]}";
            }
            int first = Math.min(start, childCount);
            int last = Math.min(first + limit, childCount);
            StringBuilder results = new StringBuilder("{\"results\":[");
            for (int i = first; i < last; i++) {
                if (i > first) results.append(',');
                results.append(page(String.valueOf(i + 2), "Child " + i));
            }
            return results.append("]}").toString();
        }
        private String page(String id, String title) {
            return "{\"id\":\"" + id + "\",\"title\":\"" + title
                    + "\",\"version\":{\"number\":1},\"_links\":{}}";
        }
        @Override public String createPage(String payload) { throw new UnsupportedOperationException(); }
        @Override public String updatePage(String id, String payload) { throw new UnsupportedOperationException(); }
        @Override public String listAttachments(String id, int start, int limit) { throw new UnsupportedOperationException(); }
        @Override public String absoluteConfluenceUrl(String path) { return path; }
    }
}
