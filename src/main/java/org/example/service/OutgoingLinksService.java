package org.example.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only extraction of outgoing page links from a page's {@code body.storage}.
 *
 * <p>The Storage Format is parsed as XML (JDK DOM, no namespace declarations), so
 * nested elements, CDATA and macros are handled structurally rather than with
 * regular expressions. Three kinds of outgoing page references are distinguished:
 * <ul>
 *   <li>{@code page_link} — a plain {@code <ac:link><ri:page .../>} (or a legacy
 *       {@code <a href>} pointing at a page);</li>
 *   <li>{@code include_page} — the Include Page macro ({@code ac:name="include"});</li>
 *   <li>{@code excerpt_include} — the Excerpt Include macro ({@code ac:name="excerpt-include"}).</li>
 * </ul>
 *
 * <p>External links, attachments ({@code ri:attachment}), anchors ({@code ri:anchor})
 * and other objects are excluded automatically because only {@code ri:page} references
 * and internal page URLs are matched.
 *
 * <p>Resolution is batched: all id-based references are resolved with a single
 * {@code id in (...) AND type = page} CQL query and all title-based references with a
 * single {@code title in (...) AND space in (...) AND type = page} query, so the number
 * of REST calls is independent of the number of links. The {@code type = page} filter
 * guarantees that only pages (not blog posts or other content) are resolved. Unavailable,
 * deleted, ambiguous or self-referencing targets are reported as unresolved rather than
 * guessed.
 */
public final class OutgoingLinksService {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** Safety cap on the number of distinct links reported per page. */
    private static final int MAX_LINKS = 200;

    private static final String TYPE_PAGE_LINK = "page_link";
    private static final String TYPE_INCLUDE = "include_page";
    private static final String TYPE_EXCERPT = "excerpt_include";

    private final ConfluenceGateway client;

    public OutgoingLinksService(ConfluenceGateway client) {
        this.client = client;
    }

    public String getOutgoingLinks(String pageId) throws IOException, InterruptedException {
        if (pageId == null || !pageId.matches("\\d+")) {
            throw new IllegalArgumentException("page_id must contain digits only");
        }

        JsonNode source = MAPPER.readTree(client.getPage(pageId));
        String body = source.path("body").path("storage").path("value").asText("");
        String sourceSpace = source.path("space").path("key").asText("");

        List<LinkRef> refs = extractLinks(body, sourceSpace, pageId);

        // Deduplicate preserving document order while keeping occurrence count and link type.
        Map<String, LinkEntry> byKey = new LinkedHashMap<>();
        for (LinkRef ref : refs) {
            String key = ref.type() + "|" + refKey(ref);
            LinkEntry entry = byKey.get(key);
            if (entry == null) {
                byKey.put(key, new LinkEntry(ref, 1));
            } else {
                entry.count++;
            }
        }

        boolean truncated = byKey.size() > MAX_LINKS;
        List<LinkEntry> entries = new ArrayList<>(byKey.values());
        if (truncated) {
            entries = new ArrayList<>(entries.subList(0, MAX_LINKS));
        }

        Map<String, JsonNode> byId = resolveByIds(entries);
        Map<String, List<JsonNode>> byTitleSpace = resolveByTitles(entries);

        ObjectNode result = MAPPER.createObjectNode();
        result.put("page_id", pageId);
        if (!sourceSpace.isBlank()) {
            result.put("space_key", sourceSpace);
        }
        result.put("truncated", truncated);
        ArrayNode links = result.putArray("links");
        int resolved = 0;
        int unresolved = 0;
        for (LinkEntry entry : entries) {
            ObjectNode node = toNode(entry, byId, byTitleSpace, pageId);
            links.add(node);
            if (node.path("resolved").asBoolean(false)) {
                resolved++;
            } else {
                unresolved++;
            }
        }
        ObjectNode summary = result.putObject("summary");
        summary.put("total", entries.size());
        summary.put("resolved", resolved);
        summary.put("unresolved", unresolved);
        return MAPPER.writeValueAsString(result);
    }

    /** Extracts outgoing page references in document order, skipping self links. */
    private List<LinkRef> extractLinks(String body, String sourceSpace, String selfId) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        Document doc = parse(body);
        List<LinkRef> refs = new ArrayList<>();
        walk(doc.getDocumentElement(), refs, sourceSpace, selfId);
        return refs;
    }

    private static Document parse(String body) {
        // Storage Format is a fragment (several top-level elements), so wrap it in a
        // synthetic root to obtain a well-formed document for the DOM parser.
        String wrapped = "<root>" + body + "</root>";
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new InputSource(new ByteArrayInputStream(wrapped.getBytes(StandardCharsets.UTF_8))));
        } catch (Exception e) {
            throw new IllegalArgumentException("page body is not well-formed XML: " + e.getMessage(), e);
        }
    }

    private void walk(Node node, List<LinkRef> out, String sourceSpace, String selfId) {
        if (node.getNodeType() != Node.ELEMENT_NODE) {
            return;
        }
        Element el = (Element) node;
        String tag = el.getTagName();
        if ("ri:page".equals(tag)) {
            LinkRef ref = linkFromRiPage(el, sourceSpace, selfId);
            if (ref != null) {
                out.add(ref);
            }
        } else if ("a".equals(tag)) {
            LinkRef ref = linkFromAnchor(el, selfId);
            if (ref != null) {
                out.add(ref);
            }
        }
        NodeList children = el.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            walk(children.item(i), out, sourceSpace, selfId);
        }
    }

    private LinkRef linkFromRiPage(Element el, String sourceSpace, String selfId) {
        String type = contextOf(el);
        String id = el.getAttribute("ri:content-id");
        if (id != null && !id.isBlank()) {
            if (id.equals(selfId)) {
                return null;
            }
            return new LinkRef(type, id, null, null);
        }
        String title = el.getAttribute("ri:content-title");
        if (title == null || title.isBlank()) {
            return null;
        }
        String space = el.getAttribute("ri:space-key");
        if (space == null || space.isBlank()) {
            space = sourceSpace;
        }
        return new LinkRef(type, null, title, space);
    }

    /** Classifies a {@code ri:page} by its nearest enclosing Include/Excerpt-Include macro. */
    private static String contextOf(Element el) {
        Node p = el.getParentNode();
        while (p != null) {
            if (p.getNodeType() == Node.ELEMENT_NODE) {
                Element parent = (Element) p;
                if ("ac:structured-macro".equals(parent.getTagName())) {
                    String name = parent.getAttribute("ac:name");
                    if ("include".equals(name)) {
                        return TYPE_INCLUDE;
                    }
                    if ("excerpt-include".equals(name)) {
                        return TYPE_EXCERPT;
                    }
                }
            }
            p = p.getParentNode();
        }
        return TYPE_PAGE_LINK;
    }

    /** Extracts a page id from a legacy internal {@code <a href>}, or {@code null} for external links. */
    private static LinkRef linkFromAnchor(Element el, String selfId) {
        String href = el.getAttribute("href");
        if (href == null || href.isBlank()) {
            return null;
        }
        String id = extractPageIdFromHref(href);
        if (id == null || id.equals(selfId)) {
            return null;
        }
        return new LinkRef(TYPE_PAGE_LINK, id, null, null);
    }

    private static String extractPageIdFromHref(String href) {
        String marker = "viewpage.action?pageId=";
        int idx = href.indexOf(marker);
        if (idx >= 0) {
            String digits = leadingDigits(href.substring(idx + marker.length()));
            if (!digits.isEmpty()) {
                return digits;
            }
        }
        int pagesIdx = href.indexOf("/pages/");
        if (pagesIdx >= 0) {
            String digits = leadingDigits(href.substring(pagesIdx + "/pages/".length()));
            if (!digits.isEmpty()) {
                return digits;
            }
        }
        return null;
    }

    private static String leadingDigits(String s) {
        int i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i))) {
            i++;
        }
        return s.substring(0, i);
    }

    /** Resolves all id-based references in a single CQL query. */
    private Map<String, JsonNode> resolveByIds(List<LinkEntry> entries) throws IOException, InterruptedException {
        Set<String> ids = new LinkedHashSet<>();
        for (LinkEntry entry : entries) {
            if (entry.ref.id() != null) {
                ids.add(entry.ref.id());
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        JsonNode search = MAPPER.readTree(client.searchPagesByIds(new ArrayList<>(ids)));
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        for (JsonNode page : search.path("results")) {
            String id = page.path("id").asText("");
            if (!id.isBlank()) {
                byId.put(id, page);
            }
        }
        return byId;
    }

    /** Resolves all title-based references in a single CQL query, keyed by (title, space). */
    private Map<String, List<JsonNode>> resolveByTitles(List<LinkEntry> entries) throws IOException, InterruptedException {
        Set<String> pairs = new LinkedHashSet<>();
        List<String> titles = new ArrayList<>();
        List<String> spaces = new ArrayList<>();
        for (LinkEntry entry : entries) {
            if (entry.ref.title() != null) {
                if (entry.ref.spaceKey() != null && !entry.ref.spaceKey().isBlank()) {
                    String pair = entry.ref.title() + "\u0000" + entry.ref.spaceKey();
                    if (pairs.add(pair)) {
                        titles.add(entry.ref.title());
                        spaces.add(entry.ref.spaceKey());
                    }
                }
            }
        }
        if (titles.isEmpty()) {
            return Map.of();
        }
        JsonNode search = MAPPER.readTree(client.searchPagesByTitles(new ArrayList<>(titles), new ArrayList<>(spaces)));
        Map<String, List<JsonNode>> byTitleSpace = new LinkedHashMap<>();
        for (JsonNode page : search.path("results")) {
            String title = page.path("title").asText("");
            String space = page.path("space").path("key").asText("");
            byTitleSpace.computeIfAbsent(title + "|" + space, k -> new ArrayList<>()).add(page);
        }
        return byTitleSpace;
    }

    private ObjectNode toNode(LinkEntry entry, Map<String, JsonNode> byId,
                              Map<String, List<JsonNode>> byTitleSpace, String selfId) {
        LinkRef ref = entry.ref;
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", ref.type());
        node.put("count", entry.count);

        if (ref.id() != null) {
            JsonNode page = byId.get(ref.id());
            if (page != null) {
                node.put("resolved", true);
                node.set("target", targetNode(page));
            } else {
                node.put("resolved", false);
                node.set("ref", refNode(ref));
                node.put("note", "page with this id is unavailable, deleted, or not a page");
            }
            return node;
        }

        if (ref.spaceKey() == null || ref.spaceKey().isBlank()) {
            node.put("resolved", false);
            node.set("ref", refNode(ref));
            node.put("note", "no space available to resolve the title-based link");
            return node;
        }

        List<JsonNode> matches = byTitleSpace.getOrDefault(ref.title() + "|" + ref.spaceKey(), List.of());
        if (matches.size() == 1) {
            String id = matches.get(0).path("id").asText("");
            if (id.equals(selfId)) {
                node.put("resolved", false);
                node.set("ref", refNode(ref));
                node.put("note", "resolves to the source page");
            } else {
                node.put("resolved", true);
                node.set("target", targetNode(matches.get(0)));
            }
        } else if (matches.isEmpty()) {
            node.put("resolved", false);
            node.set("ref", refNode(ref));
            node.put("note", "no page with this title was found in the target space");
        } else {
            node.put("resolved", false);
            node.set("ref", refNode(ref));
            node.put("note", matches.size() + " pages share this title in the target space; ambiguous");
        }
        return node;
    }

    private ObjectNode targetNode(JsonNode page) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", page.path("id").asText(""));
        node.put("title", page.path("title").asText(""));
        node.put("space_key", page.path("space").path("key").asText(""));
        String webui = page.path("_links").path("webui").asText("");
        if (!webui.isBlank()) {
            node.put("url", client.absoluteConfluenceUrl(webui));
        }
        return node;
    }

    private static ObjectNode refNode(LinkRef ref) {
        ObjectNode node = MAPPER.createObjectNode();
        if (ref.id() != null) {
            node.put("id", ref.id());
        }
        if (ref.title() != null) {
            node.put("title", ref.title());
        }
        if (ref.spaceKey() != null) {
            node.put("space_key", ref.spaceKey());
        }
        return node;
    }

    private static String refKey(LinkRef ref) {
        if (ref.id() != null) {
            return "id:" + ref.id();
        }
        return "title:" + ref.spaceKey() + "|" + ref.title();
    }

    /** A single outgoing page reference: either a concrete id or a title within a space. */
    private record LinkRef(String type, String id, String title, String spaceKey) {
    }

    /** A deduplicated reference with its occurrence count. */
    private static final class LinkEntry {
        final LinkRef ref;
        int count;

        LinkEntry(LinkRef ref, int count) {
            this.ref = ref;
            this.count = count;
        }
    }
}
