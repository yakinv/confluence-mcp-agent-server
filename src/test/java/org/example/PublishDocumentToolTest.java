package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.example.config.PublishTarget;
import org.example.confirmation.ConfirmationOutcome;
import org.example.confirmation.ConfirmationRequest;
import org.example.confirmation.ConfirmationResult;
import org.example.confirmation.UserConfirmationProvider;
import org.example.service.PublicationService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the MCP layer of the {@code publish_document} tool.
 *
 * <p>A real {@link PublicationService} is driven by a fake gateway and a fake
 * confirmation provider (injected through the provider factory) — no Confluence,
 * no MCP client, no real Elicitation.
 */
class PublishDocumentToolTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PAGE_ID = "456";
    private static final String TARGET_ID = "789";
    private static final String SPACE = "SPC";
    private static final String ORIGINAL_PARENT = "222";

    // --- 1 & 2: registration and schema ---

    @Test
    void registersToolWithCorrectNameAndSchema() {
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(new FakeGateway()), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMED));

        McpSchema.Tool tool = spec.tool();
        assertEquals("publish_document", tool.name());
        assertNotNull(tool.description());

        Map<String, Object> schema = tool.inputSchema();
        assertEquals("object", schema.get("type"));

        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        assertEquals("string", ((Map<String, Object>) properties.get("page_id")).get("type"));
        assertEquals("string", ((Map<String, Object>) properties.get("space_key")).get("type"));
        assertEquals("string", ((Map<String, Object>) properties.get("target_parent_page_id")).get("type"));

        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) schema.get("required");
        assertTrue(required.containsAll(List.of("page_id", "space_key", "target_parent_page_id")));
    }

    // --- 3: correct arguments reach the service ---

    @Test
    void handlerPassesArgumentsToService() throws Exception {
        FakeGateway gw = new FakeGateway();
        FakeProvider provider = new FakeProvider(ConfirmationOutcome.DECLINED_BY_USER);
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(gw), exchange -> provider);

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", PAGE_ID, "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        // The service reached the confirmation step, so it was invoked with the args.
        assertEquals(1, provider.callCount);
        assertEquals(PAGE_ID, provider.lastRequest.pageId());
        assertEquals(SPACE, provider.lastRequest.spaceKey());
        assertEquals(TARGET_ID, provider.lastRequest.publicationTarget().parentPageId());
        assertEquals(SPACE, provider.lastRequest.publicationTarget().spaceKey());
    }

    // --- 4 & 5: argument validation ---

    @Test
    void missingPageIdIsAValidationError() {
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(new FakeGateway()), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMED));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        assertTrue(result.isError());
        String text = text(result);
        assertTrue(text.contains("Confluence MCP error"));
        assertTrue(text.contains("page_id"));
    }

    @Test
    void blankPageIdIsAValidationError() {
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(new FakeGateway()), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMED));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", "   ", "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        assertTrue(result.isError());
        assertTrue(text(result).contains("page_id"));
    }

    @Test
    void wrongTypedPageIdIsAValidationError() {
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(new FakeGateway()), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMED));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", 456, "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        assertTrue(result.isError());
        assertTrue(text(result).contains("page_id"));
    }

    // --- 6: successful publication serializes as success ---

    @Test
    void successfulPublicationIsSerializedAsSuccess() throws Exception {
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(new FakeGateway()), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMED));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", PAGE_ID, "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        assertFalse(result.isError());
        JsonNode body = MAPPER.readTree(text(result));
        assertTrue(body.path("success").asBoolean());
        assertEquals("OK", body.path("code").asText());
        assertEquals(PAGE_ID, body.path("page_id").asText());
        assertEquals("published", body.path("to_status").asText());
        assertTrue(body.path("operation_id").asText().length() > 0);
        assertTrue(body.path("completed_steps").isArray());
    }

    // --- 7: user decline is not presented as success ---

    @Test
    void userDeclineIsNotPresentedAsSuccess() throws Exception {
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(new FakeGateway()), exchange -> new FakeProvider(ConfirmationOutcome.DECLINED_BY_USER));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", PAGE_ID, "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        // The tool call itself did not throw; the business outcome is in the body.
        JsonNode body = MAPPER.readTree(text(result));
        assertFalse(body.path("success").asBoolean());
        assertEquals("DECLINED_BY_USER", body.path("code").asText());
        assertEquals("DECLINED_BY_USER", body.path("confirmation_outcome").asText());
    }

    // --- 8: confirmation unavailability is surfaced to the client ---

    @Test
    void confirmationUnavailableIsSurfacedToClient() throws Exception {
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(new FakeGateway()), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", PAGE_ID, "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        JsonNode body = MAPPER.readTree(text(result));
        assertFalse(body.path("success").asBoolean());
        assertEquals("CONFIRMATION_UNAVAILABLE", body.path("code").asText());
        assertEquals("CONFIRMATION_UNAVAILABLE", body.path("confirmation_outcome").asText());
    }

    // --- 9: PARTIAL_FAILURE preserves diagnostics and is not success ---

    @Test
    void partialFailurePreservesDiagnosticsAndIsNotSuccess() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failUpdatePage = true;
        gw.updatePageStatus = 503;
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(gw), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMED));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", PAGE_ID, "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        JsonNode body = MAPPER.readTree(text(result));
        assertFalse(body.path("success").asBoolean());
        assertEquals("PARTIAL_FAILURE", body.path("code").asText());
        assertTrue(body.path("operation_id").asText().length() > 0);
        assertTrue(body.path("event_id").asText().length() > 0);
        JsonNode steps = body.path("completed_steps");
        assertTrue(steps.isArray());
        assertTrue(steps.toString().contains("set_pending_publication"));
        assertFalse(steps.toString().contains("move_page"));
        assertTrue(body.path("error_message").asText().contains("manual resolution required"));
    }

    // --- 10: a service exception follows the MCP error model ---

    @Test
    void serviceExceptionIsReportedAsMcpError() throws Exception {
        FakeGateway gw = new FakeGateway();
        gw.failGetPageWithIOException = true;
        McpServerFeatures.SyncToolSpecification spec = ConfluenceMcpServer.createPublishDocumentTool(
                service(gw), exchange -> new FakeProvider(ConfirmationOutcome.CONFIRMED));

        McpSchema.CallToolResult result = invoke(spec, Map.of(
                "page_id", PAGE_ID, "space_key", SPACE, "target_parent_page_id", TARGET_ID));

        assertTrue(result.isError());
        assertTrue(text(result).contains("Confluence MCP error"));
    }

    // --- helpers ---

    private static PublicationService service(FakeGateway gw) {
        return new PublicationService(gw, List.of(new PublishTarget(SPACE, TARGET_ID)));
    }

    private static McpSchema.CallToolResult invoke(McpServerFeatures.SyncToolSpecification spec, Map<String, Object> args) {
        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder("publish_document")
                .arguments(args)
                .build();
        return spec.callHandler().apply(null, request);
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    private static final class FakeProvider implements UserConfirmationProvider {
        final ConfirmationOutcome outcome;
        int callCount = 0;
        ConfirmationRequest lastRequest;

        FakeProvider(ConfirmationOutcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public ConfirmationResult confirm(ConfirmationRequest request) {
            callCount++;
            lastRequest = request;
            if (outcome == ConfirmationOutcome.CONFIRMED) {
                return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, "accept",
                        Map.of("decision", "confirm"));
            }
            return ConfirmationResult.of(outcome);
        }
    }

    /**
     * A compact fake gateway that supports the full publication flow (success,
     * decline, partial failure) without any Confluence.
     */
    private static final class FakeGateway implements ConfluenceGateway {
        private final Map<String, List<String>> children = new HashMap<>();
        private String documentValue = approvedDoc();
        private int documentVersion = 1;
        private String historyValue = approvedHistory();
        private int historyVersion = 1;
        private int pageVersion = 5;

        boolean failUpdatePage = false;
        int updatePageStatus = 500;
        boolean failGetPageWithIOException = false;

        FakeGateway() {
            children.put(ORIGINAL_PARENT, new ArrayList<>(List.of(PAGE_ID)));
            children.put(TARGET_ID, new ArrayList<>());
            children.put(PAGE_ID, new ArrayList<>());
        }

        @Override
        public String getPage(String pageId) throws IOException, InterruptedException {
            if (failGetPageWithIOException) {
                throw new IOException("Simulated transport failure");
            }
            if (PAGE_ID.equals(pageId)) {
                ObjectNode page = MAPPER.createObjectNode();
                page.put("id", PAGE_ID);
                page.put("type", "page");
                page.put("title", "Doc");
                page.putObject("space").put("key", SPACE);
                page.putObject("version").put("number", pageVersion);
                page.putObject("body").putObject("storage")
                        .put("value", "<p>body</p>").put("representation", "storage");
                ArrayNode anc = page.putArray("ancestors");
                anc.addObject().put("id", "111");
                anc.addObject().put("id", ORIGINAL_PARENT);
                return page.toString();
            }
            if (TARGET_ID.equals(pageId)) {
                ObjectNode page = MAPPER.createObjectNode();
                page.put("id", TARGET_ID);
                page.put("type", "page");
                page.put("title", "Target");
                page.putObject("space").put("key", SPACE);
                page.putObject("version").put("number", 1);
                return page.toString();
            }
            throw new ConfluenceApiException(404);
        }

        @Override
        public String getContentProperty(String pageId, String key) throws IOException, InterruptedException {
            if ("ai-document".equals(key)) {
                return propertyJson("201", key, documentVersion, documentValue);
            }
            if ("ai-document-status-history".equals(key)) {
                return propertyJson("301", key, historyVersion, historyValue);
            }
            throw new IOException("Unexpected property " + key);
        }

        @Override
        public String createContentProperty(String pageId, String payload) throws IOException, InterruptedException {
            throw new IOException("Not used in these tests");
        }

        @Override
        public String updateContentProperty(String pageId, String key, String payload)
                throws IOException, InterruptedException {
            JsonNode p = MAPPER.readTree(payload);
            if ("ai-document".equals(key)) {
                documentValue = p.path("value").toString();
                documentVersion++;
                return propertyJson("201", key, documentVersion, documentValue);
            }
            if ("ai-document-status-history".equals(key)) {
                historyValue = p.path("value").toString();
                historyVersion++;
                return propertyJson("301", key, historyVersion, historyValue);
            }
            throw new IOException("Unexpected update " + key);
        }

        @Override
        public String createPage(String payload) {
            throw new UnsupportedOperationException("Not used in publication");
        }

        @Override
        public String updatePage(String pageId, String jsonPayload) throws IOException, InterruptedException {
            if (failUpdatePage) {
                throw new ConfluenceApiException(updatePageStatus);
            }
            String targetParent = MAPPER.readTree(jsonPayload)
                    .path("ancestors").get(0).path("id").asText();
            for (List<String> kids : children.values()) {
                kids.remove(pageId);
            }
            children.computeIfAbsent(targetParent, k -> new ArrayList<>()).add(pageId);
            pageVersion++;
            return getPage(pageId);
        }

        @Override
        public String listChildPages(String parentPageId, int start, int limit)
                throws IOException, InterruptedException {
            List<String> kids = children.getOrDefault(parentPageId, List.of());
            int from = Math.min(start, kids.size());
            int to = Math.min(start + limit, kids.size());
            ArrayNode results = MAPPER.createArrayNode();
            for (String id : kids.subList(from, to)) {
                results.addObject().put("id", id);
            }
            ObjectNode resp = MAPPER.createObjectNode();
            resp.set("results", results);
            return resp.toString();
        }

        @Override
        public String listAttachments(String pageId, int start, int limit)
                throws IOException, InterruptedException {
            ObjectNode resp = MAPPER.createObjectNode();
            resp.set("results", MAPPER.createArrayNode());
            return resp.toString();
        }

        @Override
        public String absoluteConfluenceUrl(String url) {
            return url;
        }

        private static String propertyJson(String id, String key, int version, String value) {
            return "{\"id\":\"" + id + "\",\"key\":\"" + key
                    + "\",\"version\":{\"number\":" + version + "},\"value\":" + value + "}";
        }

        private static String approvedDoc() {
            return "{\"schemaVersion\":1,\"status\":\"approved\",\"currentPageVersion\":5,"
                    + "\"documentType\":\"function-description\",\"templatePageId\":\"123\","
                    + "\"templatePageVersion\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                    + "\"updatedAt\":\"2026-01-01T00:00:00Z\","
                    + "\"approvedPageVersion\":5,\"approvedAt\":\"2026-01-01T00:00:00Z\"}";
        }

        private static String approvedHistory() {
            return "{\"schemaVersion\":1,\"events\":["
                    + "{\"eventId\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                    + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"fromStatus\":null,"
                    + "\"toStatus\":\"draft\",\"actorType\":\"ai\",\"pageVersion\":1},"
                    + "{\"eventId\":\"bbbbbbbb-cccc-dddd-eeee-ffffffffffff\","
                    + "\"timestamp\":\"2026-01-02T00:00:00Z\",\"fromStatus\":\"draft\","
                    + "\"toStatus\":\"review\",\"actorType\":\"ai\",\"pageVersion\":3},"
                    + "{\"eventId\":\"cccccccc-dddd-eeee-ffff-000000000000\","
                    + "\"timestamp\":\"2026-01-03T00:00:00Z\",\"fromStatus\":\"review\","
                    + "\"toStatus\":\"approved\",\"actorType\":\"user-confirmed\",\"pageVersion\":5}]}";
        }
    }
}
