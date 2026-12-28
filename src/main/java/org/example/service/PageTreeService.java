package org.example.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;
import org.example.ConfluenceJson;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * Builds a metadata-only tree. The root uses {@link ConfluenceGateway#getPage(String)},
 * which requests the storage body in the REST client. Descendants come from child
 * listings. No page body is copied into the tree.
 */
public final class PageTreeService {
    private static final int PAGE_SIZE = 100;
    static final int MAX_NODES = 1_000;
    static final int MAX_REST_REQUESTS = 1_000;
    private final ConfluenceGateway client;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public PageTreeService(ConfluenceGateway client) { this.client = client; }

    /**
     * Counts the root as one node and one REST request at depth zero. Reaching the
     * requested depth alone does not set {@code truncated}. A short batch with
     * {@code _links.next} still requires another request at the next offset.
     */
    public String getTree(String rootPageId, int maxDepth) throws IOException, InterruptedException {
        if (rootPageId == null || !rootPageId.matches("\\d+"))
            throw new IllegalArgumentException("root_page_id must contain digits only");
        if (maxDepth < 0 || maxDepth > 20) throw new IllegalArgumentException("max_depth must be between 0 and 20");
        JsonNode rootPage = ConfluenceJson.read(client.getPage(rootPageId));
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
        String url = PageUrls.optional(client, page, null);
        if (url != null) node.put("url", url);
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
                JsonNode response = ConfluenceJson.read(client.listChildPages(id, start, PAGE_SIZE));
                JsonNode results = response.path("results");
                if (!results.isArray()) throw new IOException("Expected child page results array");
                checkPaginationField(response, "start", start);
                checkPaginationField(response, "size", results.size());
                JsonNode links = response.path("_links");
                if (!links.isMissingNode() && !links.isNull() && !links.isObject()) {
                    throw new IOException("Invalid child page links");
                }
                JsonNode next = links.path("next");
                boolean hasNext = !next.isMissingNode() && !next.isNull();
                if (hasNext && (!next.isString() || next.stringValue().isBlank() || results.isEmpty())) {
                    throw new IOException("Invalid child page continuation");
                }
                if (results.isEmpty()) break;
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
                // Use next only as a signal. Keep requests on the configured child endpoint.
                if (!hasNext && size < PAGE_SIZE) break;
            }
        }
        return node;
    }

    private static void checkPaginationField(JsonNode response, String name, int expected) throws IOException {
        JsonNode value = response.path(name);
        if (!value.isMissingNode() && (!value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() != expected)) {
            throw new IOException("Inconsistent child page " + name);
        }
    }

    private static final class Traversal {
        int nodes;
        int requests;
        boolean truncated;
        boolean nodeLimitReached;
        boolean requestLimitReached;
    }
}
