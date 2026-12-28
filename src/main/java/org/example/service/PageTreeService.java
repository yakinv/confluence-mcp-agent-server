package org.example.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** Read-only recursive page-tree traversal. */
public final class PageTreeService {
    private static final int PAGE_SIZE = 100;
    static final int MAX_NODES = 1_000;
    static final int MAX_REST_REQUESTS = 1_000;
    private final ConfluenceGateway client;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public PageTreeService(ConfluenceGateway client) { this.client = client; }

    public String getTree(String rootPageId, int maxDepth) throws IOException, InterruptedException {
        if (rootPageId == null || !rootPageId.matches("\\d+"))
            throw new IllegalArgumentException("root_page_id must contain digits only");
        if (maxDepth < 0 || maxDepth > 20) throw new IllegalArgumentException("max_depth must be between 0 and 20");
        JsonNode rootPage = mapper.readTree(client.getPage(rootPageId));
        Traversal traversal = new Traversal();
        traversal.requests = 1;
        ObjectNode result = mapper.createObjectNode();
        result.put("root_page_id", rootPageId);
        result.put("max_depth", maxDepth);
        result.set("tree", buildNode(rootPage, null, 0, maxDepth, new HashSet<>(), traversal));
        result.put("truncated", traversal.truncated);
        result.put("node_count", traversal.nodes);
        result.put("rest_request_count", traversal.requests);
        result.put("max_nodes", MAX_NODES);
        result.put("max_rest_requests", MAX_REST_REQUESTS);
        return mapper.writeValueAsString(result);
    }

    private ObjectNode buildNode(JsonNode page, String parentId, int depth, int maxDepth, Set<String> visited,
                                 Traversal traversal)
            throws IOException, InterruptedException {
        String id = page.path("id").asText("");
        if (id.isBlank() || !visited.add(id)) throw new IOException("Invalid or cyclic page tree at page " + id);
        traversal.nodes++;
        ObjectNode node = mapper.createObjectNode();
        node.put("id", id);
        node.put("title", page.path("title").asText(""));
        if (parentId != null) node.put("parent_id", parentId); else node.putNull("parent_id");
        if (page.path("version").path("number").canConvertToInt()) node.put("version", page.path("version").path("number").intValue());
        node.put("depth", depth);
        String webui = page.path("_links").path("webui").asText("");
        if (!webui.isBlank()) node.put("url", client.absoluteConfluenceUrl(webui));
        ArrayNode children = node.putArray("children");
        if (depth < maxDepth) {
            if (traversal.requestLimitReached || traversal.requests >= MAX_REST_REQUESTS) {
                traversal.requestLimitReached = true;
                traversal.truncated = true;
                return node;
            }
            int start = 0;
            while (true) {
                if (traversal.requests >= MAX_REST_REQUESTS) {
                    traversal.requestLimitReached = true;
                    traversal.truncated = true;
                    break;
                }
                traversal.requests++;
                JsonNode response = mapper.readTree(client.listChildPages(id, start, PAGE_SIZE));
                JsonNode results = response.path("results");
                if (!results.isArray() || results.isEmpty()) break;
                for (JsonNode child : results) {
                    if (traversal.nodes >= MAX_NODES) {
                        traversal.nodeLimitReached = true;
                        traversal.truncated = true;
                        break;
                    }
                    children.add(buildNode(child, id, depth + 1, maxDepth, visited, traversal));
                    if (traversal.nodeLimitReached) break;
                }
                if (traversal.nodeLimitReached || traversal.requestLimitReached) break;
                int size = results.size();
                start += size;
                if (size < PAGE_SIZE) break;
            }
        }
        return node;
    }

    private static final class Traversal {
        int nodes;
        int requests;
        boolean truncated;
        boolean nodeLimitReached;
        boolean requestLimitReached;
    }
}
