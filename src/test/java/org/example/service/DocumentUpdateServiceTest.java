package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceGateway;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.model.DocumentUpdateResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DocumentUpdateServiceTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final String SOURCE = "100";
    private static final String DRAFTS = "99";

    @Test
    void validatesPendingUpdateMarkerAndRejectsMalformedOwnershipFields() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.addPage(SOURCE, "Published specification", "<p>v1</p>", 5, "20", "DOC");
        gw.addPublishedMetadata(SOURCE, 5);
        ObjectNode doc = (ObjectNode) gw.property(SOURCE, "ai-document");
        ObjectNode pending = doc.putObject("pendingUpdate");
        pending.put("operationId", UUID.randomUUID().toString());
        pending.put("eventId", UUID.randomUUID().toString());
        pending.put("updateId", UUID.randomUUID().toString());
        pending.put("sourcePageVersion", 5);
        pending.put("workingPageId", "200");
        pending.put("startedAt", Instant.now().toString());
        DocumentMetadataValidator.validate(doc);
        pending.put("eventId", "not-a-uuid");
        assertThrows(IOException.class, () -> DocumentMetadataValidator.validate(doc));
    }

    @Test
    void createsWorkingCopyAndCapturesActualSourceVersionEvenWhenMetadataVersionIsStale() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.addPage(SOURCE, "Published specification", "<p>v1</p>", 5, "20", "DOC");
        gw.addPage(DRAFTS, "Drafts", "<p>drafts</p>", 1, null, "DOC");
        gw.addPublishedMetadata(SOURCE, 4); // A manual Confluence move may have advanced the page version.
        gw.addHistoricalSnapshot(SOURCE, 4);

        DocumentUpdateResult result = service(gw).createDocumentUpdate(SOURCE, "Add a new capability");

        assertTrue(result.success(), result.error_message());
        assertEquals("OK", result.code());
        assertEquals("200", result.working_page_id());
        JsonNode update = gw.property("200", "ai-document-update");
        assertEquals(5, update.path("sourcePageVersion").asInt());
        assertEquals(5, gw.property(SOURCE, "ai-document").path("currentPageVersion").asInt());
        assertEquals("Published specification", update.path("sourceTitle").asText());
        assertEquals(gw.page("200").path("title").asText(), update.path("workingCopyInitialTitle").asText());
        assertNotEquals("Published specification", gw.page("200").path("title").asText(),
                "The working copy must have a unique title in the same Confluence space");
        assertEquals("<p>v1</p>", gw.page("200").path("body").path("storage").path("value").asText());
        assertEquals("draft", gw.property("200", "ai-document").path("status").asText());
    }

    @Test
    void refusesToCreateCopyWhenVersionMismatchIncludesUntrackedContentEdit() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.addPage(SOURCE, "Edited outside workflow", "<p>unapproved</p>", 5, "20", "DOC");
        gw.addPage(DRAFTS, "Drafts", "<p>drafts</p>", 1, null, "DOC");
        gw.addPublishedMetadata(SOURCE, 4);
        ObjectNode historical = gw.pages.get(SOURCE).deepCopy();
        historical.put("title", "Published specification");
        ((ObjectNode) historical.path("body").path("storage")).put("value", "<p>previous</p>");
        ((ObjectNode) historical.path("version")).put("number", 4);
        gw.history.computeIfAbsent(SOURCE, k -> new HashMap<>()).put("4", historical);
        DocumentUpdateResult result = service(gw).createDocumentUpdate(SOURCE, "New requirement");
        assertFalse(result.success());
        assertEquals("SOURCE_CONTENT_CHANGED", result.code());
        assertFalse(gw.pages.containsKey("200"));
        assertEquals(4, gw.property(SOURCE, "ai-document").path("currentPageVersion").asInt());
    }

    @Test
    void appliesApprovedCopyAfterParentOnlyMoveAndPreservesCurrentParent() throws Exception {
        FakeGateway gw = preparedGateway();
        // Simulate an ordinary Confluence move after working-copy creation: version changes, content does not.
        gw.moveParent(SOURCE, "30");
        DocumentUpdateService service = service(gw);
        DocumentUpdateResult result = service.publishDocumentUpdate("200", confirmed());

        assertTrue(result.success(), result.error_message());
        assertEquals("OK", result.code());
        assertTrue(result.applied());
        assertTrue(result.working_copy_deleted());
        assertEquals("30", gw.page(SOURCE).path("ancestors").get(0).path("id").asText());
        assertEquals("Updated specification", gw.page(SOURCE).path("title").asText());
        assertEquals("<p>v2</p>", gw.page(SOURCE).path("body").path("storage").path("value").asText());
        assertEquals(7, gw.page(SOURCE).path("version").path("number").asInt());
        assertEquals(7, gw.property(SOURCE, "ai-document").path("currentPageVersion").asInt());
        assertFalse(gw.property(SOURCE, "ai-document").has("pendingUpdate"));
        assertTrue(gw.trashed.contains("200"));
        assertEquals("content_update", gw.property(SOURCE, "ai-document-status-history")
                .path("events").get(3).path("eventType").asText());
    }


    @Test
    void restoresSourceTitleWhenTechnicalWorkingCopyTitleWasNotEdited() throws Exception {
        FakeGateway gw = preparedGateway();
        String initialWorkingTitle = gw.property("200", "ai-document-update")
                .path("workingCopyInitialTitle").asText();
        gw.pages.get("200").put("title", initialWorkingTitle);

        DocumentUpdateResult result = service(gw).publishDocumentUpdate("200", confirmed());

        assertTrue(result.success(), result.error_message());
        assertEquals("Published specification", gw.page(SOURCE).path("title").asText());
    }

    @Test
    void rejectsSourceContentChangeWithoutWritingOrDeletingWorkingCopy() throws Exception {
        FakeGateway gw = preparedGateway();
        gw.editContent(SOURCE, "Someone else's change", "<p>external</p>");
        DocumentUpdateResult result = service(gw).publishDocumentUpdate("200", confirmed());

        assertFalse(result.success());
        assertEquals("SOURCE_CONTENT_CHANGED", result.code());
        assertEquals("Someone else's change", gw.page(SOURCE).path("title").asText());
        assertFalse(gw.trashed.contains("200"));
        assertEquals(0, gw.updatePageCalls);
        assertFalse(gw.property(SOURCE, "ai-document").has("pendingUpdate"));
    }

    @Test
    void declineDoesNotWriteOrDelete() throws Exception {
        FakeGateway gw = preparedGateway();
        DocumentUpdateResult result = service(gw).publishDocumentUpdate("200", req -> ConfirmationResult.of(ConfirmationOutcome.DECLINED_BY_USER));
        assertFalse(result.success());
        assertEquals("DECLINED_BY_USER", result.code());
        assertEquals("Published specification", gw.page(SOURCE).path("title").asText());
        assertEquals(0, gw.updatePageCalls);
        assertFalse(gw.trashed.contains("200"));
    }

    @Test
    void allowsParentMoveWhileConfirmationDialogIsOpen() throws Exception {
        FakeGateway gw = preparedGateway();
        UserConfirmationProvider provider = request -> {
            gw.moveParent(SOURCE, "31");
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
        };
        DocumentUpdateResult result = service(gw).publishDocumentUpdate("200", provider);
        assertTrue(result.success(), result.error_message());
        assertEquals("31", gw.page(SOURCE).path("ancestors").get(0).path("id").asText());
    }

    @Test
    void rejectsWorkingCopyChangeDuringConfirmation() throws Exception {
        FakeGateway gw = preparedGateway();
        UserConfirmationProvider provider = request -> {
            gw.editContent("200", "Tampered copy", "<p>tampered</p>");
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
        };
        DocumentUpdateResult result = service(gw).publishDocumentUpdate("200", provider);
        assertFalse(result.success());
        assertEquals("STATE_CHANGED_AFTER_CONFIRMATION", result.code());
        assertEquals(0, gw.updatePageCalls);
        assertFalse(gw.trashed.contains("200"));
    }

    @Test
    void cleanupFailureReportsAppliedButRetainsWorkingCopy() throws Exception {
        FakeGateway gw = preparedGateway();
        gw.failDelete = true;
        DocumentUpdateResult result = service(gw).publishDocumentUpdate("200", confirmed());
        assertFalse(result.success());
        assertEquals("APPLIED_CLEANUP_FAILED", result.code());
        assertTrue(result.applied());
        assertFalse(result.working_copy_deleted());
        assertEquals("Updated specification", gw.page(SOURCE).path("title").asText());
    }

    private static DocumentUpdateService service(FakeGateway gw) {
        return new DocumentUpdateService(gw, DRAFTS);
    }

    private static UserConfirmationProvider confirmed() {
        return request -> ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
    }

    private static FakeGateway preparedGateway() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.addPage(SOURCE, "Published specification", "<p>v1</p>", 5, "20", "DOC");
        gw.addPage(DRAFTS, "Drafts", "<p>drafts</p>", 1, null, "DOC");
        gw.addPublishedMetadata(SOURCE, 5);
        DocumentUpdateResult created = service(gw).createDocumentUpdate(SOURCE, "Add a new capability");
        assertTrue(created.success(), created.error_message());
        // Simulate the ordinary status workflow having reviewed and approved the copy.
        ObjectNode doc = (ObjectNode) gw.property("200", "ai-document");
        doc.put("status", "approved"); doc.put("approvedPageVersion", 1); doc.put("approvedAt", Instant.now().toString());
        gw.replaceProperty("200", "ai-document", doc);
        ObjectNode history = (ObjectNode) gw.property("200", "ai-document-status-history");
        ObjectNode event = M.createObjectNode();
        event.put("eventId", UUID.randomUUID().toString()); event.put("timestamp", Instant.now().toString());
        event.put("fromStatus", "draft"); event.put("toStatus", "approved");
        event.put("actorType", "user-confirmed"); event.put("pageVersion", 1);
        history.withArray("events").add(event);
        gw.replaceProperty("200", "ai-document-status-history", history);
        gw.editWorkingCopy("200", "Updated specification", "<p>v2</p>");
        ObjectNode workingDoc = (ObjectNode) gw.property("200", "ai-document");
        workingDoc.put("currentPageVersion", 2);
        workingDoc.put("approvedPageVersion", 2);
        gw.replaceProperty("200", "ai-document", workingDoc);
        ObjectNode approvedHistory = (ObjectNode) gw.property("200", "ai-document-status-history");
        ObjectNode approvedStatusEvent = (ObjectNode) approvedHistory.withArray("events").get(1);
        approvedStatusEvent.put("pageVersion", 2);
        gw.replaceProperty("200", "ai-document-status-history", approvedHistory);
        return gw;
    }

    private static final class FakeGateway implements ConfluenceGateway {
        final Map<String, ObjectNode> pages = new HashMap<>();
        final Map<String, Map<String, ObjectNode>> props = new HashMap<>();
        final Map<String, Map<String, ObjectNode>> history = new HashMap<>();
        final java.util.Set<String> trashed = new java.util.HashSet<>();
        int nextId = 200;
        int updatePageCalls;
        boolean failDelete;

        void addPage(String id, String title, String body, int version, String parent, String space) {
            ObjectNode page = M.createObjectNode(); page.put("id", id); page.put("type", "page"); page.put("title", title);
            page.putObject("space").put("key", space); page.putObject("version").put("number", version);
            page.putObject("body").putObject("storage").put("value", body).put("representation", "storage");
            if (parent != null) page.putArray("ancestors").addObject().put("id", parent);
            pages.put(id, page); snapshot(id);
        }
        void addHistoricalSnapshot(String id, int version) {
            ObjectNode historical = pages.get(id).deepCopy();
            ((ObjectNode) historical.path("version")).put("number", version);
            history.computeIfAbsent(id, k -> new HashMap<>()).put(String.valueOf(version), historical);
        }
        void addPublishedMetadata(String id, int metadataVersion) throws Exception {
            ObjectNode doc = M.createObjectNode(); doc.put("schemaVersion", 1); doc.put("documentType", "feature-description");
            doc.put("status", "published"); doc.put("templatePageId", "10"); doc.put("templatePageVersion", 1);
            doc.put("currentPageVersion", metadataVersion); doc.put("approvedPageVersion", metadataVersion);
            doc.put("approvedAt", Instant.parse("2026-01-01T00:00:00Z").toString());
            doc.put("publishedAt", Instant.parse("2026-01-02T00:00:00Z").toString());
            doc.put("createdAt", Instant.parse("2026-01-01T00:00:00Z").toString());
            doc.put("updatedAt", Instant.parse("2026-01-02T00:00:00Z").toString());
            putProperty(id, "ai-document", doc);
            ObjectNode hist = M.createObjectNode(); hist.put("schemaVersion", 1);
            var events = hist.putArray("events");
            events.add(event("draft", "review", 1)); events.add(event("review", "approved", 2));
            events.add(event("approved", "published", metadataVersion));
            putProperty(id, "ai-document-status-history", hist);
        }
        ObjectNode event(String from, String to, int version) {
            ObjectNode e=M.createObjectNode(); e.put("eventId", UUID.randomUUID().toString()); e.put("timestamp", Instant.now().toString());
            e.put("fromStatus", from); e.put("toStatus", to); e.put("actorType", "user-confirmed"); e.put("pageVersion", version); return e;
        }
        void putProperty(String id, String key, ObjectNode value) {
            ObjectNode p=M.createObjectNode(); p.put("id", String.valueOf(props.values().stream().mapToInt(Map::size).sum()+1));
            p.put("key", key); p.putObject("version").put("number", 1); p.set("value", value.deepCopy());
            props.computeIfAbsent(id,k->new HashMap<>()).put(key,p);
        }
        void replaceProperty(String id,String key,ObjectNode value) { ObjectNode p=props.get(id).get(key); p.set("value",value.deepCopy()); ((ObjectNode)p.path("version")).put("number",p.path("version").path("number").asInt()+1); }
        JsonNode property(String id,String key) { return props.get(id).get(key).path("value"); }
        JsonNode page(String id) { return pages.get(id); }
        void editWorkingCopy(String id,String title,String body) { ObjectNode p=pages.get(id); p.put("title",title); ((ObjectNode)p.path("body").path("storage")).put("value",body); ((ObjectNode)p.path("version")).put("number",2); snapshot(id); }
        void editContent(String id,String title,String body) { ObjectNode p=pages.get(id); p.put("title",title); ((ObjectNode)p.path("body").path("storage")).put("value",body); ((ObjectNode)p.path("version")).put("number",p.path("version").path("number").asInt()+1); snapshot(id); }
        void moveParent(String id,String parent) { ObjectNode p=pages.get(id); p.putArray("ancestors").addObject().put("id",parent); ((ObjectNode)p.path("version")).put("number",p.path("version").path("number").asInt()+1); snapshot(id); }
        void snapshot(String id) { if (pages.containsKey(id)) history.computeIfAbsent(id,k->new HashMap<>()).put(String.valueOf(pages.get(id).path("version").path("number").asInt()), pages.get(id).deepCopy()); }
        @Override public String getPage(String id) throws IOException { if (trashed.contains(id) || !pages.containsKey(id)) throw new org.example.ConfluenceApiException(404); return M.writeValueAsString(pages.get(id)); }
        @Override public String getPageVersion(String id,int version) throws IOException { ObjectNode p=history.getOrDefault(id,Map.of()).get(String.valueOf(version)); if(p==null) throw new IOException("historical version not found for " + id + " v" + version + " keys=" + history.getOrDefault(id,Map.of()).keySet()); return M.writeValueAsString(p); }
        @Override public String createPage(String payload) throws IOException { JsonNode in=M.readTree(payload); String id=String.valueOf(nextId++); addPage(id,in.path("title").asText(),in.path("body").path("storage").path("value").asText(),1,in.path("ancestors").get(0).path("id").asText(),in.path("space").path("key").asText()); return M.writeValueAsString(pages.get(id)); }
        @Override public String updatePage(String id,String payload) throws IOException { updatePageCalls++; JsonNode in=M.readTree(payload); ObjectNode p=pages.get(id); p.put("title",in.path("title").asText()); ((ObjectNode)p.path("body").path("storage")).put("value",in.path("body").path("storage").path("value").asText()); ((ObjectNode)p.path("version")).put("number",in.path("version").path("number").asInt()); snapshot(id); return M.writeValueAsString(p); }
        @Override public String deletePage(String id) throws IOException { if(failDelete) throw new IOException("delete failed"); trashed.add(id); pages.remove(id); return ""; }
        @Override public String getContentProperty(String id,String key) throws IOException { ObjectNode p=props.getOrDefault(id,Map.of()).get(key); if(p==null) throw new IOException("property missing"); return M.writeValueAsString(p); }
        @Override public String createContentProperty(String id,String payload) throws IOException { JsonNode in=M.readTree(payload); putProperty(id,in.path("key").asText(),(ObjectNode)in.path("value")); return M.writeValueAsString(props.get(id).get(in.path("key").asText())); }
        @Override public String updateContentProperty(String id,String key,String payload) throws IOException { JsonNode in=M.readTree(payload); replaceProperty(id,key,(ObjectNode)in.path("value")); return M.writeValueAsString(props.get(id).get(key)); }
        @Override public String listChildPages(String p,int s,int l){return "{\"results\":[]}";}
        @Override public String listAttachments(String p,int s,int l){return "{\"results\":[]}";}
        @Override public String absoluteConfluenceUrl(String u){return u;}
    }
}
