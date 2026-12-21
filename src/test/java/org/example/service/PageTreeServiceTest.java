package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.ConfluenceGateway;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PageTreeServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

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
    void rejectsNonNumericRootId() {
        assertThrows(IllegalArgumentException.class, () -> new PageTreeService(new FakeGateway()).getTree("abc", 1));
    }

    private static final class FakeGateway implements ConfluenceGateway {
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
}
