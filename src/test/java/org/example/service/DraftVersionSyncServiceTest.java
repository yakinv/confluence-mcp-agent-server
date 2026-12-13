package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DraftVersionSyncServiceTest {
    private static final ObjectMapper M = new ObjectMapper();

    @Test
    void synchronizesOrdinaryDraftAfterManualConfluenceEdit() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.addPage("10", "Draft", "<p>manual edit</p>", 2, "SPC");
        gw.addProperty("10", "ai-document", "{\"schemaVersion\":1,\"status\":\"draft\",\"currentPageVersion\":1,\"documentType\":\"spec\",\"templatePageId\":\"20\",\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}");
        gw.addProperty("10", "ai-document-status-history", "{\"schemaVersion\":1,\"events\":[{\"eventId\":\"e1000000-0000-4000-8000-000000000001\",\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":null,\"toStatus\":\"draft\",\"actorType\":\"ai\",\"pageVersion\":1}]}");

        var result = new DraftVersionSyncService(gw).sync("10");

        assertTrue(result.success(), result.error_message());
        assertEquals("OK", result.code());
        assertEquals(2, gw.value("10", "ai-document").path("currentPageVersion").asInt());
        assertEquals(1, gw.propertyWrites);
    }

    @Test
    void refusesToSynchronizeWhenPublishedSourceOfWorkingCopyChanged() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.addPage("10", "Working copy", "<p>edited draft</p>", 2, "SPC");
        gw.addPage("30", "Published source changed", "<p>new source</p>", 6, "SPC");
        gw.addHistorical("30", 5, "Published source", "<p>original</p>", "SPC");
        gw.addProperty("10", "ai-document", "{\"schemaVersion\":1,\"status\":\"draft\",\"currentPageVersion\":1,\"documentType\":\"spec\",\"templatePageId\":\"20\",\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}");
        gw.addProperty("10", "ai-document-status-history", "{\"schemaVersion\":1,\"events\":[{\"eventId\":\"e1000000-0000-4000-8000-000000000001\",\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":null,\"toStatus\":\"draft\",\"actorType\":\"ai\",\"pageVersion\":1}]}");
        gw.addProperty("10", "ai-document-update", "{\"schemaVersion\":1,\"updateId\":\"e1000000-0000-4000-8000-000000000002\",\"sourcePageId\":\"30\",\"sourcePageVersion\":5,\"sourceTitle\":\"Published source\",\"sourceContentSha256\":\"" + sha256("<p>original</p>") + "\",\"changeSummary\":\"change\"}");
        gw.addProperty("30", "ai-document", "{\"schemaVersion\":1,\"status\":\"published\",\"currentPageVersion\":5,\"approvedPageVersion\":5,\"approvedAt\":\"2026-01-01T00:00:00Z\",\"publishedAt\":\"2026-01-01T00:00:00Z\",\"documentType\":\"spec\",\"templatePageId\":\"20\",\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}");
        gw.addProperty("30", "ai-document-status-history", "{\"schemaVersion\":1,\"events\":[{\"eventId\":\"e1000000-0000-4000-8000-000000000003\",\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":\"approved\",\"toStatus\":\"published\",\"actorType\":\"ai\",\"pageVersion\":5}]}");

        var result = new DraftVersionSyncService(gw).sync("10");
        assertFalse(result.success());
        assertEquals("SOURCE_CONTENT_CHANGED", result.code());
        assertEquals(0, gw.propertyWrites);
        assertEquals(1, gw.value("10", "ai-document").path("currentPageVersion").asInt());
    }

    @Test
    void refusesToSynchronizeReviewDocument() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.addPage("10", "In review", "<p>content</p>", 2, "SPC");
        gw.addProperty("10", "ai-document", "{\"schemaVersion\":1,\"status\":\"review\",\"currentPageVersion\":1,\"documentType\":\"spec\",\"templatePageId\":\"20\",\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}");
        var result = new DraftVersionSyncService(gw).sync("10");
        assertFalse(result.success());
        assertEquals("INVALID_STATUS", result.code());
        assertEquals(0, gw.propertyWrites);
    }

    private static String sha256(String s) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(digest);
    }

    private static final class FakeGateway implements ConfluenceGateway {
        final Map<String, JsonNode> pages = new HashMap<>();
        final Map<String, JsonNode> historical = new HashMap<>();
        final Map<String, JsonNode> values = new HashMap<>();
        final Map<String, Integer> versions = new HashMap<>();
        int propertyWrites;
        void addPage(String id, String title, String body, int version, String space) {
            ObjectNode p = M.createObjectNode(); p.put("id", id); p.put("type", "page"); p.put("title", title);
            p.putObject("space").put("key", space); p.putObject("body").putObject("storage").put("value", body);
            p.putObject("version").put("number", version); pages.put(id, p);
        }
        void addHistorical(String id, int version, String title, String body, String space) {
            ObjectNode p = M.createObjectNode(); p.put("id", id); p.put("type", "page"); p.put("title", title);
            p.putObject("space").put("key", space); p.putObject("body").putObject("storage").put("value", body);
            p.putObject("version").put("number", version); historical.put(id + ":" + version, p);
        }
        void addProperty(String id, String key, String json) throws Exception {
            values.put(id + ":" + key, M.readTree(json)); versions.put(id + ":" + key, 1);
        }
        JsonNode value(String id, String key) { return values.get(id + ":" + key); }
        @Override public String getPage(String id) throws IOException { return json(pages.get(id)); }
        @Override public String getPageVersion(String id, int v) throws IOException { return json(historical.get(id + ":" + v)); }
        @Override public String getContentProperty(String id, String key) throws IOException {
            String k = id + ":" + key; if (!values.containsKey(k)) throw new ConfluenceApiException(404);
            return prop(k, id, key);
        }
        @Override public String updateContentProperty(String id, String key, String payload) throws IOException {
            String k = id + ":" + key; JsonNode p = M.readTree(payload);
            if (p.path("version").path("number").asInt() != versions.get(k) + 1) throw new ConfluenceApiException(409);
            values.put(k, p.path("value").deepCopy()); versions.put(k, versions.get(k) + 1); propertyWrites++;
            return prop(k, id, key);
        }
        private String prop(String k, String id, String key) throws IOException {
            ObjectNode p = M.createObjectNode(); p.put("id", id.equals("10") ? "101" : "301"); p.put("key", key);
            p.set("value", values.get(k)); p.putObject("version").put("number", versions.get(k)); return M.writeValueAsString(p);
        }
        private String json(JsonNode n) throws IOException { if (n == null) throw new IOException("not found"); return M.writeValueAsString(n); }
        @Override public String createContentProperty(String id, String payload) { throw new UnsupportedOperationException(); }
        @Override public String createPage(String payload) { throw new UnsupportedOperationException(); }
        @Override public String updatePage(String id, String payload) { throw new UnsupportedOperationException(); }
        @Override public String listChildPages(String id, int start, int limit) { throw new UnsupportedOperationException(); }
        @Override public String listAttachments(String id, int start, int limit) { throw new UnsupportedOperationException(); }
        @Override public String absoluteConfluenceUrl(String url) { return url; }
    }
}
