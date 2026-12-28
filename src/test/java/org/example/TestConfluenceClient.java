package org.example;

import org.example.config.ConfluenceConfig;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test double for the MCP tool layer. Records every gateway call and returns
 * canned JSON responses, so tool factories can be exercised without a live
 * Confluence or network access.
 */
public final class TestConfluenceClient extends ConfluenceClient {

    final AtomicInteger pageReads = new AtomicInteger();

    /** Call log: key is the gateway method, value is the arguments it received. */
    public final Map<String, Object> calls = new ConcurrentHashMap<>();

    private final Map<String, String> canned = new ConcurrentHashMap<>();

    /** Page-specific responses, keyed by page id, taking precedence over the generic stub. */
    private final Map<String, String> pages = new ConcurrentHashMap<>();

    public TestConfluenceClient() {
        this("http://localhost");
    }

    public TestConfluenceClient(String baseUrl) {
        super(new ConfluenceConfig(baseUrl, "test-token",
                Duration.ofSeconds(1), Duration.ofSeconds(1), 10));
    }

    /** Registers the JSON returned by the next call to the named gateway method. */
    public void stub(String method, String json) {
        canned.put(method, json);
    }

    /** Registers the JSON returned when {@code getPage(pageId)} is called. */
    public void stubPage(String pageId, String json) {
        pages.put(pageId, json);
    }

    private String canned(String method) {
        String value = canned.get(method);
        if (value == null) {
            throw new IllegalStateException("No canned response registered for " + method);
        }
        return value;
    }

    @Override
    public String searchPages(String query, String spaceKey) {
        // spaceKey may be null (default documentation space); List.of rejects nulls.
        calls.put("searchPages", Arrays.asList(query, spaceKey));
        return canned("searchPages");
    }

    @Override
    public String listPages(String spaceKey, int start, int limit) {
        calls.put("listPages", List.of(spaceKey, start, limit));
        return canned("listPages");
    }

    @Override
    public String getPage(String pageId) {
        pageReads.incrementAndGet();
        calls.put("getPage", pageId);
        String page = pages.get(pageId);
        if (page != null) {
            return page;
        }
        return canned("getPage");
    }

    @Override
    public String listPageVersions(String pageId, int start, int limit) {
        calls.put("listPageVersions", List.of(pageId, start, limit));
        return canned("listPageVersions");
    }

    @Override
    public String getPageVersion(String pageId, int version) {
        calls.put("getPageVersion", List.of(pageId, version));
        return canned("getPageVersion");
    }

    @Override
    public String listChildPages(String parentPageId, int start, int limit) {
        calls.put("listChildPages", List.of(parentPageId, start, limit));
        return canned("listChildPages");
    }

    @Override
    public String createPage(String jsonPayload) {
        calls.put("createPage", jsonPayload);
        return canned("createPage");
    }

    @Override
    public String updatePage(String pageId, String jsonPayload) {
        calls.put("updatePage", List.of(pageId, jsonPayload));
        return canned("updatePage");
    }

    @Override
    public String deletePage(String pageId) {
        calls.put("deletePage", pageId);
        return canned("deletePage");
    }

    @Override
    public String absoluteConfluenceUrl(String webui) {
        return "http://localhost" + webui;
    }
}
