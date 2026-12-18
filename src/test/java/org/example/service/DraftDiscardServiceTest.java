package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceGateway;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DraftDiscardServiceTest {
    private static final ObjectMapper M = new ObjectMapper();

    @Test
    void declineLeavesDraftUntouched() throws Exception {
        FakeGateway gateway = new FakeGateway();
        DraftDiscardService.Result result = new DraftDiscardService(gateway).discard("123",
                request -> ConfirmationResult.of(ConfirmationOutcome.DECLINED_BY_USER));
        assertFalse(result.success());
        assertEquals("DECLINED_BY_USER", result.code());
        assertTrue(gateway.pages.has("123"));
        assertEquals(0, gateway.deleteCalls);
    }

    @Test
    void confirmedDiscardDeletesAndVerifiesDraft() throws Exception {
        FakeGateway gateway = new FakeGateway();
        final ConfirmationRequest[] seen = new ConfirmationRequest[1];
        UserConfirmationProvider provider = request -> {
            seen[0] = request;
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
        };
        DraftDiscardService.Result result = new DraftDiscardService(gateway).discard("123", provider);
        assertTrue(result.success(), result.message());
        assertEquals("OK", result.code());
        assertEquals(1, gateway.deleteCalls);
        assertFalse(gateway.pages.has("123"));
        assertEquals("discard_document_draft", seen[0].operationType());
        assertEquals("draft", seen[0].fromStatus());
        assertNull(seen[0].toStatus(), "Discard is deletion, not a third lifecycle status");
    }

    @Test
    void pendingOperationPreventsConfirmationAndDeletion() throws Exception {
        FakeGateway gateway = new FakeGateway();
        ObjectNode doc = (ObjectNode) gateway.properties.path("123").path("ai-document").path("value");
        ObjectNode pending = doc.putObject("pendingUpdate");
        pending.put("operationId", UUID.randomUUID().toString());
        pending.put("eventId", UUID.randomUUID().toString());
        pending.put("updateId", UUID.randomUUID().toString());
        pending.put("sourcePageVersion", 1);
        pending.put("workingPageId", "456");
        pending.put("startedAt", Instant.now().toString());
        final int[] prompts = {0};
        DraftDiscardService.Result result = new DraftDiscardService(gateway).discard("123", request -> {
            prompts[0]++;
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
        });
        assertFalse(result.success());
        assertEquals("PENDING_OPERATION_EXISTS", result.code());
        assertEquals(0, prompts[0]);
        assertEquals(0, gateway.deleteCalls);
    }

    private static final class FakeGateway implements ConfluenceGateway {
        final ObjectNode pages = M.createObjectNode();
        final ObjectNode properties = M.createObjectNode();
        int deleteCalls;

        FakeGateway() throws Exception {
            ObjectNode page = pages.putObject("123");
            page.put("id", "123"); page.put("type", "page"); page.put("title", "Draft");
            page.putObject("space").put("key", "SPC"); page.putObject("version").put("number", 1);
            page.putObject("body").putObject("storage").put("value", "<p>draft</p>");

            ObjectNode doc = M.createObjectNode();
            doc.put("schemaVersion", 1); doc.put("documentType", "feature-description"); doc.put("status", "draft");
            doc.put("templatePageId", "10"); doc.put("templatePageVersion", 1); doc.put("currentPageVersion", 1);
            doc.put("createdAt", Instant.now().toString()); doc.put("updatedAt", Instant.now().toString());
            putProperty("123", "ai-document", doc);
            ObjectNode history = M.createObjectNode(); history.put("schemaVersion", 1);
            history.putArray("events").addObject().put("eventId", UUID.randomUUID().toString())
                    .put("timestamp", Instant.now().toString()).putNull("fromStatus").put("toStatus", "draft")
                    .put("actorType", "ai").put("pageVersion", 1);
            putProperty("123", "ai-document-status-history", history);
        }

        void putProperty(String pageId, String key, ObjectNode value) {
            ObjectNode p = properties.with(pageId).putObject(key);
            p.put("id", key.equals("ai-document") ? "1" : "2"); p.put("key", key);
            p.putObject("version").put("number", 1); p.set("value", value.deepCopy());
        }

        @Override public String getPage(String pageId) throws IOException {
            JsonNode p = pages.get(pageId);
            if (p == null) throw new ConfluenceApiException(404);
            try { return M.writeValueAsString(p); } catch (Exception e) { throw new IOException(e); }
        }
        @Override public String getContentProperty(String pageId, String key) throws IOException {
            JsonNode p = properties.path(pageId).get(key);
            if (p == null) throw new ConfluenceApiException(404);
            try { return M.writeValueAsString(p); } catch (Exception e) { throw new IOException(e); }
        }
        @Override public String deletePage(String pageId) { deleteCalls++; pages.remove(pageId); return ""; }
        @Override public String createContentProperty(String pageId, String payload) { throw new UnsupportedOperationException(); }
        @Override public String updateContentProperty(String pageId, String key, String payload) { throw new UnsupportedOperationException(); }
        @Override public String createPage(String payload) { throw new UnsupportedOperationException(); }
        @Override public String updatePage(String pageId, String payload) { throw new UnsupportedOperationException(); }
        @Override public String listChildPages(String pageId, int start, int limit) { throw new UnsupportedOperationException(); }
        @Override public String listAttachments(String pageId, int start, int limit) { throw new UnsupportedOperationException(); }
        @Override public String absoluteConfluenceUrl(String url) { return url; }
    }
}
