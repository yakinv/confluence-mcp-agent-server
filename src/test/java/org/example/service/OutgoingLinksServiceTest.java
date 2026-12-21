package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OutgoingLinksServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void resolvesIdAndTitleLinksInDocumentOrder() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p>"
                + "<ac:link><ri:page ri:content-id=\"200\" /></ac:link>"
                + "<ac:link><ri:page ri:content-title=\"Target\" /></ac:link>"
                + "<a href=\"/pages/viewpage.action?pageId=300\">Legacy</a>"
                + "</p>");
        g.page("200", "ById", "SPC");
        g.page("300", "Legacy", "SPC");
        g.titlePage("Target", "SPC", "500");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals("100", r.path("page_id").asText());
        assertEquals("SPC", r.path("space_key").asText());
        assertFalse(r.path("truncated").asBoolean());

        JsonNode links = r.path("links");
        assertEquals(3, links.size());
        assertEquals("page_link", links.get(0).path("type").asText());
        assertEquals("200", links.get(0).path("target").path("id").asText());
        assertTrue(links.get(0).path("resolved").asBoolean());
        assertEquals("500", links.get(1).path("target").path("id").asText());
        assertEquals("300", links.get(2).path("target").path("id").asText());
        assertEquals(3, r.path("summary").path("resolved").asInt());
        assertEquals(0, r.path("summary").path("unresolved").asInt());
    }

    @Test
    void classifiesIncludeAndExcerptMacros() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p>"
                + "<ac:link><ri:page ri:content-title=\"Plain\" /></ac:link>"
                + "<ac:structured-macro ac:name=\"include\"><ac:parameter ac:name=\"\">"
                + "<ac:link><ri:page ri:content-title=\"Included\" ri:space-key=\"DOC\"/></ac:link>"
                + "</ac:parameter></ac:structured-macro>"
                + "<ac:structured-macro ac:name=\"excerpt-include\"><ac:parameter ac:name=\"\">"
                + "<ac:link><ri:page ri:content-title=\"Excerpted\"/></ac:link>"
                + "</ac:parameter></ac:structured-macro>"
                + "</p>");
        g.titlePage("Plain", "SPC", "501");
        g.titlePage("Included", "DOC", "502");
        g.titlePage("Excerpted", "SPC", "503");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        JsonNode links = r.path("links");
        assertEquals(3, links.size());
        assertEquals("page_link", links.get(0).path("type").asText());
        assertEquals("include_page", links.get(1).path("type").asText());
        assertEquals("excerpt_include", links.get(2).path("type").asText());
        assertEquals("DOC", links.get(1).path("target").path("space_key").asText());
        assertTrue(links.get(1).path("resolved").asBoolean());
    }

    @Test
    void excludesExternalLinksAttachmentsAndAnchors() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p>"
                + "<a href=\"https://example.com/x\">ext</a>"
                + "<ac:image><ri:attachment ri:filename=\"welcome.png\" /></ac:image>"
                + "<ac:link><ri:anchor ri:anchor-name=\"sec\"/></ac:link>"
                + "<ac:link><ri:page ri:content-title=\"Real\" /></ac:link>"
                + "</p>");
        g.titlePage("Real", "SPC", "500");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(1, r.path("links").size());
        assertEquals("Real", r.path("links").get(0).path("target").path("title").asText());
    }

    @Test
    void deduplicatesRepeatedLinksWithCount() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p>"
                + "<ac:link><ri:page ri:content-id=\"200\" /></ac:link>"
                + "<a href=\"/pages/viewpage.action?pageId=200\">dup</a>"
                + "</p>");
        g.page("200", "ById", "SPC");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(1, r.path("links").size());
        assertEquals(2, r.path("links").get(0).path("count").asInt());
    }

    @Test
    void keepsSameTargetByDifferentTypesSeparate() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p>"
                + "<ac:link><ri:page ri:content-title=\"Shared\" /></ac:link>"
                + "<ac:structured-macro ac:name=\"include\"><ac:parameter ac:name=\"\">"
                + "<ac:link><ri:page ri:content-title=\"Shared\"/></ac:link>"
                + "</ac:parameter></ac:structured-macro>"
                + "</p>");
        g.titlePage("Shared", "SPC", "500");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(2, r.path("links").size());
        assertEquals("page_link", r.path("links").get(0).path("type").asText());
        assertEquals("include_page", r.path("links").get(1).path("type").asText());
    }

    @Test
    void reportsAmbiguousTitleAsUnresolved() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<ac:link><ri:page ri:content-title=\"Amb\" /></ac:link>");
        g.titlePage("Amb", "SPC", "501");
        g.titlePage("Amb", "SPC", "502");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        JsonNode link = r.path("links").get(0);
        assertFalse(link.path("resolved").asBoolean());
        assertTrue(link.path("note").asText().contains("ambiguous"));
        assertEquals(1, r.path("summary").path("unresolved").asInt());
    }

    @Test
    void reportsMissingTitleAsUnresolved() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<ac:link><ri:page ri:content-title=\"Ghost\" /></ac:link>");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        JsonNode link = r.path("links").get(0);
        assertFalse(link.path("resolved").asBoolean());
        assertTrue(link.path("note").asText().contains("no page"));
    }

    @Test
    void reportsUnavailableIdAsUnresolved() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<ac:link><ri:page ri:content-id=\"999\" /></ac:link>");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        JsonNode link = r.path("links").get(0);
        assertFalse(link.path("resolved").asBoolean());
        assertTrue(link.path("note").asText().contains("unavailable"));
    }

    @Test
    void resolvesCrossSpaceTitleLink() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<ac:link><ri:page ri:content-title=\"Other\" ri:space-key=\"DOC\" /></ac:link>");
        g.titlePage("Other", "DOC", "600");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        JsonNode link = r.path("links").get(0);
        assertTrue(link.path("resolved").asBoolean());
        assertEquals("DOC", link.path("target").path("space_key").asText());
    }

    @Test
    void decodesHtmlEntitiesInTitle() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<ac:link><ri:page ri:content-title=\"R&amp;D Team\" /></ac:link>");
        g.titlePage("R&D Team", "SPC", "500");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertTrue(r.path("links").get(0).path("resolved").asBoolean());
    }

    @Test
    void skipsSelfLink() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p>"
                + "<ac:link><ri:page ri:content-id=\"100\" /></ac:link>"
                + "<ac:link><ri:page ri:content-id=\"200\" /></ac:link>"
                + "</p>");
        g.page("200", "ById", "SPC");

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(1, r.path("links").size());
        assertEquals("200", r.path("links").get(0).path("target").path("id").asText());
    }

    @Test
    void truncatesBeyondCap() throws Exception {
        FakeGateway g = new FakeGateway();
        StringBuilder body = new StringBuilder("<p>");
        for (int i = 1; i <= 205; i++) {
            body.append("<ac:link><ri:page ri:content-id=\"").append(1000 + i).append("\" /></ac:link>");
        }
        body.append("</p>");
        g.sourceBody("100", body.toString());
        for (int i = 1; i <= 205; i++) {
            g.page(String.valueOf(1000 + i), "P" + i, "SPC");
        }

        JsonNode r = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertTrue(r.path("truncated").asBoolean());
        assertEquals(200, r.path("links").size());
    }

    @Test
    void usesSingleBatchPerKind() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p>"
                + "<ac:link><ri:page ri:content-id=\"200\" /></ac:link>"
                + "<ac:link><ri:page ri:content-id=\"201\" /></ac:link>"
                + "<ac:link><ri:page ri:content-title=\"A\" /></ac:link>"
                + "<ac:link><ri:page ri:content-title=\"B\" /></ac:link>"
                + "</p>");
        g.page("200", "A", "SPC");
        g.page("201", "B", "SPC");
        g.titlePage("A", "SPC", "500");
        g.titlePage("B", "SPC", "501");

        new OutgoingLinksService(g).getOutgoingLinks("100");
        assertEquals(1, g.idBatchCalls, "expected a single id batch query");
        assertEquals(1, g.titleBatchCalls, "expected a single title batch query");
    }

    @Test
    void rejectsNonNumericPageId() {
        assertThrows(IllegalArgumentException.class,
                () -> new OutgoingLinksService(new FakeGateway()).getOutgoingLinks("abc"));
    }

    @Test
    void rejectsMalformedXmlBody() {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", "<p><ac:link><ri:page ri:content-title=\"X\" /></ac:link>");
        assertThrows(IllegalArgumentException.class,
                () -> new OutgoingLinksService(g).getOutgoingLinks("100"));
    }

    private static final class FakeGateway implements ConfluenceGateway {
        final Map<String, String> sourceBodies = new HashMap<>();
        final Map<String, ObjectNode> pagesById = new LinkedHashMap<>();
        final Map<String, List<ObjectNode>> pagesByTitleSpace = new LinkedHashMap<>();
        int idBatchCalls = 0;
        int titleBatchCalls = 0;

        void sourceBody(String id, String body) {
            sourceBodies.put(id, body);
        }

        void page(String id, String title, String space) {
            ObjectNode p = MAPPER.createObjectNode();
            p.put("id", id);
            p.put("title", title);
            p.putObject("space").put("key", space);
            p.putObject("_links").put("webui", "/pages/" + id);
            pagesById.put(id, p);
        }

        void titlePage(String title, String space, String id) {
            ObjectNode p = MAPPER.createObjectNode();
            p.put("id", id);
            p.put("title", title);
            p.putObject("space").put("key", space);
            p.putObject("_links").put("webui", "/pages/" + id);
            pagesByTitleSpace.computeIfAbsent(title + "|" + space, k -> new ArrayList<>()).add(p);
        }

        @Override
        public String getPage(String id) {
            if (sourceBodies.containsKey(id)) {
                String encoded;
                try {
                    encoded = MAPPER.writeValueAsString(sourceBodies.get(id));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                return "{\"id\":\"" + id + "\",\"title\":\"Source\",\"space\":{\"key\":\"SPC\"},"
                        + "\"body\":{\"storage\":{\"value\":" + encoded + "}}}";
            }
            return "{\"id\":\"" + id + "\",\"title\":\"Page " + id + "\","
                    + "\"space\":{\"key\":\"SPC\"},\"_links\":{\"webui\":\"/pages/" + id + "\"}}";
        }

        @Override
        public String searchPagesByIds(List<String> ids) {
            idBatchCalls++;
            ArrayNode results = MAPPER.createArrayNode();
            for (String id : ids) {
                ObjectNode p = pagesById.get(id);
                if (p != null) {
                    results.add(p);
                }
            }
            return "{\"size\":" + results.size() + ",\"results\":" + results + "}";
        }

        @Override
        public String searchPagesByTitles(List<String> titles, List<String> spaces) {
            titleBatchCalls++;
            ArrayNode results = MAPPER.createArrayNode();
            for (String t : titles) {
                for (String s : spaces) {
                    List<ObjectNode> pages = pagesByTitleSpace.get(t + "|" + s);
                    if (pages != null) {
                        for (ObjectNode p : pages) {
                            results.add(p);
                        }
                    }
                }
            }
            return "{\"size\":" + results.size() + ",\"results\":" + results + "}";
        }

        @Override
        public String createPage(String payload) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String updatePage(String id, String payload) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String listAttachments(String id, int start, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String listChildPages(String parent, int start, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String absoluteConfluenceUrl(String path) {
            return "https://confluence.example" + path;
        }
    }
}
