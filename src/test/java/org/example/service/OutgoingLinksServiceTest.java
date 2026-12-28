package org.example.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;
import org.example.TestConfluenceClient;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OutgoingLinksServiceTest {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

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
    void excludesForeignDeploymentsBeforeLookingUpEvenAnExistingLocalId() throws Exception {
        FakeGateway g = new FakeGateway("https://wiki.example/wiki");
        g.page("200", "Local", "SPC");
        g.sourceBody("100", """
                <a href="https://other.example/wiki/pages/viewpage.action?pageId=200"/>
                <a href="//other.example/wiki/pages/200"/>
                <a href="https://wiki.example.other.example/wiki/pages/200"/>
                <a href="https://wiki.example@other.example/wiki/pages/200"/>
                <a href="https://user@wiki.example/wiki/pages/200"/>
                <a href="http://wiki.example/wiki/pages/200"/>
                <a href="https://wiki.example:8443/wiki/pages/200"/>
                <a href="https://wiki.example/wiki2/pages/200"/>
                <a href="/elsewhere/pages/200"/>
                <a href="/pages/200"/>
                """);
        JsonNode result = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(0, result.path("links").size());
        assertEquals(0, g.idBatchCalls);
    }

    @Test
    void countsOnlyLocalLinksAcrossSupportedUrlForms() throws Exception {
        FakeGateway g = new FakeGateway("https://wiki.example/wiki/");
        g.page("200", "Local", "SPC");
        g.sourceBody("100", """
                <a href="https://WIKI.example:443/wiki/pages/viewpage.action?x=1&amp;pageId=200#intro"/>
                <a href="//wiki.example/wiki/pages/200/Title"/>
                <a href="/wiki/pages/200"/>
                <a href="pages/viewpage.action?pageId=200&amp;x=1"/>
                <a href="/wiki/spaces/SPC/pages/200/Title"/>
                <a href="https://elsewhere.example/wiki/pages/200"/>
                """);
        JsonNode links = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100")).path("links");
        assertEquals(1, links.size());
        assertEquals("200", links.get(0).path("target").path("id").asText());
        assertEquals(5, links.get(0).path("count").asInt());
        assertEquals(1, g.idBatchCalls);
    }

    @Test
    void normalizesLocalPathsBeforeResolvingAndCountingLinks() throws Exception {
        FakeGateway g = new FakeGateway("https://wiki.example/wiki");
        g.page("200", "Local", "SPC");
        g.sourceBody("100", """
                <a href="./pages/viewpage.action?pageId=200"/>
                <a href="/wiki/pages/200/Title/"/>
                <a href="https://wiki.example/wiki/archive/../pages/200/Title/#intro"/>
                <a href="//wiki.example/wiki/spaces/SPC/./pages/200/Title/"/>
                <a href="/wiki/pages/301/../200"/>
                """);

        JsonNode links = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100")).path("links");
        assertEquals(1, links.size());
        assertEquals("200", links.get(0).path("target").path("id").asText());
        assertEquals(5, links.get(0).path("count").asInt());
        assertEquals(1, g.idBatchCalls);
    }

    @Test
    void rejectsRemovedIdsAndPathsEscapingTheApplication() throws Exception {
        FakeGateway g = new FakeGateway("https://wiki.example/wiki");
        g.sourceBody("100", """
                <a href="/wiki/pages/200/.."/>
                <a href="/wiki/pages/200/%2e%2E"/>
                <a href="../pages/200"/>
                <a href="/wiki/../wiki/pages/200"/>
                <a href="/wiki/%2E./wiki/pages/200"/>
                <a href="https://other.example/wiki/./pages/200"/>
                <a href="//other.example/wiki/archive/../pages/200"/>
                """);
        JsonNode result = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(0, result.path("links").size());
        assertEquals(0, g.idBatchCalls);
    }

    @Test
    void decodesQueryComponentsOnceAfterSplittingParameters() throws Exception {
        FakeGateway g = new FakeGateway();
        g.page("200", "Local", "SPC");
        g.sourceBody("100", """
                <a href="/pages/viewpage.action?%70ageId=%32%30%30"/>
                <a href="/pages/viewpage.action?next=x%26pageId%3D999&amp;pageId=200"/>
                <a href="/pages/viewpage.action?%2570ageId=200"/>
                <a href="/pages/viewpage.action?next=x%26pageId%3D200"/>
                """);
        JsonNode links = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100")).path("links");
        assertEquals(1, links.size());
        assertEquals("200", links.get(0).path("target").path("id").asText());
        assertEquals(2, links.get(0).path("count").asInt());
    }

    @Test
    void rejectsEncodedDuplicatePageIdsEvenWithEqualOrMissingValues() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", """
                <a href="/pages/viewpage.action?pageId=200&amp;%70ageId=201"/>
                <a href="/pages/viewpage.action?%70ageId=200&amp;pageId=200"/>
                <a href="/pages/viewpage.action?pageId=200&amp;page%49d"/>
                <a href="/pages/viewpage.action?%70ageId=&amp;pageId=200"/>
                """);
        JsonNode result = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(0, result.path("links").size());
        assertEquals(0, g.idBatchCalls);
    }

    @Test
    void ignoresMalformedLinksAndPageMarkersInQueryOrFragment() throws Exception {
        FakeGateway g = new FakeGateway();
        g.sourceBody("100", """
                <a href="/redirect?next=/pages/viewpage.action?pageId=200"/>
                <a href="#/pages/200"/>
                <a href="mailto:test@example.org?subject=/pages/200"/>
                <a href="https://bad host/pages/200"/>
                <a href="///pages/200"/>
                <a href="/pages/200abc"/>
                <a href="/pages/viewpage.action?pageId=200x"/>
                <a href="/pages/viewpage.action?pageId=200&amp;pageId=201"/>
                """);
        JsonNode result = MAPPER.readTree(new OutgoingLinksService(g).getOutgoingLinks("100"));
        assertEquals(0, result.path("links").size());
        assertEquals(0, g.idBatchCalls);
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
        private final TestConfluenceClient client;

        FakeGateway() {
            this("https://confluence.example");
        }

        FakeGateway(String baseUrl) {
            client = new TestConfluenceClient(baseUrl);
        }

        @Override
        public String internalConfluencePath(URI link) {
            return client.internalConfluencePath(link);
        }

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
                String encoded = MAPPER.writeValueAsString(sourceBodies.get(id));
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
            for (int i = 0; i < titles.size(); i++) {
                List<ObjectNode> pages = pagesByTitleSpace.get(titles.get(i) + "|" + spaces.get(i));
                if (pages != null) {
                    for (ObjectNode p : pages) {
                        results.add(p);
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
