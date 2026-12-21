package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** Read-only recursive page-tree traversal. */
public final class PageTreeService {
    private static final int PAGE_SIZE = 100;
    private final ConfluenceGateway client;
    private final ObjectMapper mapper = new ObjectMapper();

    public PageTreeService(ConfluenceGateway client) { this.client = client; }

    public String getTree(String rootPageId, int maxDepth) throws IOException, InterruptedException {
        if (rootPageId == null || !rootPageId.matches("\\d+"))
            throw new IllegalArgumentException("root_page_id must contain digits only");
        if (maxDepth < 0 || maxDepth > 20) throw new IllegalArgumentException("max_depth must be between 0 and 20");
        JsonNode rootPage = mapper.readTree(client.getPage(rootPageId));
        ObjectNode result = mapper.createObjectNode();
        result.put("root_page_id", rootPageId);
        result.put("max_depth", maxDepth);
        result.set("tree", buildNode(rootPage, null, 0, maxDepth, new HashSet<>()));
        return mapper.writeValueAsString(result);
    }

    private ObjectNode buildNode(JsonNode page, String parentId, int depth, int maxDepth, Set<String> visited)
            throws IOException, InterruptedException {
        String id = page.path("id").asText("");
        if (id.isBlank() || !visited.add(id)) throw new IOException("Invalid or cyclic page tree at page " + id);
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
            int start = 0;
            while (true) {
                JsonNode response = mapper.readTree(client.listChildPages(id, start, PAGE_SIZE));
                JsonNode results = response.path("results");
                if (!results.isArray() || results.isEmpty()) break;
                for (JsonNode child : results) children.add(buildNode(child, id, depth + 1, maxDepth, visited));
                int size = results.size();
                start += size;
                if (size < PAGE_SIZE) break;
            }
        }
        return node;
    }
}
