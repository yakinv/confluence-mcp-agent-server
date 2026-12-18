package org.example.confirmation;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import static org.junit.jupiter.api.Assertions.*;

class ElicitationConfirmationProviderTest {

    /**
     * Hand-written fake of the transport seam; counts calls so tests can
     * assert the SDK is not invoked when the capability is missing.
     */
    private static final class FakeTransport implements ElicitationTransport {
        private boolean supported = true;
        private McpSchema.ElicitResult result;
        private RuntimeException exception;
        private int createElicitationCalls;
        private McpSchema.ElicitFormRequest lastRequest;

        @Override
        public boolean supportsFormElicitation() {
            return supported;
        }

        @Override
        public McpSchema.ElicitResult createElicitation(McpSchema.ElicitFormRequest request) {
            createElicitationCalls++;
            lastRequest = request;
            if (exception != null) {
                throw exception;
            }
            return result;
        }
    }

    private static ConfirmationRequest request() {
        return new ConfirmationRequest(
                "publish_document", "123", "Тестовая страница", "SPACE",
                "draft", "published", null, 5,
                new PublicationTarget("TARGET", "456"),
                List.of("версия будет зафиксирована", "редактирование запрещено"),
                List.of(new ConfirmationField("decision", "Подтвердить операцию?", "string", true,
                        List.of("confirm", "decline"))));
    }

    private static McpSchema.ElicitResult result(McpSchema.ElicitResult.Action action,
                                                 Map<String, Object> content) {
        return new McpSchema.ElicitResult(action, content, null);
    }

    /** Builds a provider over a fresh 3-permit semaphore (the shared instance). */
    private static ElicitationConfirmationProvider provider(FakeTransport transport) {
        return new ElicitationConfirmationProvider(transport, new Semaphore(3));
    }

    // --- capability ---

    @Test
    void missingCapabilityReturnsUnavailableWithoutCallingTransport() {
        FakeTransport transport = new FakeTransport();
        transport.supported = false;
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE, result.outcome());
        assertEquals(0, transport.createElicitationCalls);
        assertTrue(result.content().isEmpty());
        assertNull(result.rawAction());
        assertNull(result.rawContent());
        assertFalse(result.isConfirmed());
    }

    // --- outcome mapping ---

    @Test
    void acceptWithConfirmReturnsConfirmedWithContent() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.ACCEPT,
                Map.of("decision", "confirm", "note", "ok"));
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMED, result.outcome());
        assertTrue(result.isConfirmed());
        assertEquals("confirm", result.content().get("decision"));
        assertEquals("ok", result.content().get("note"));
        assertEquals("accept", result.rawAction());
        assertNotNull(result.rawContent());
        assertEquals("confirm", result.rawContent().get("decision"));
    }

    @Test
    void acceptWithDeclineReturnsDeclinedByUser() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.ACCEPT,
                Map.of("decision", "decline"));
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.DECLINED_BY_USER, result.outcome());
        assertEquals("accept", result.rawAction());
        assertTrue(result.content().isEmpty());
        assertFalse(result.isConfirmed());
    }

    @Test
    void declineReturnsDeclinedByUser() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.DECLINE, null);
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.DECLINED_BY_USER, result.outcome());
        assertEquals("decline", result.rawAction());
        assertTrue(result.content().isEmpty());
        assertFalse(result.isConfirmed());
    }

    @Test
    void cancelReturnsCancelledByUser() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.CANCEL, null);
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CANCELLED_BY_USER, result.outcome());
        assertEquals("cancel", result.rawAction());
        assertTrue(result.content().isEmpty());
        assertFalse(result.isConfirmed());
    }

    @Test
    void acceptWithoutDecisionReturnsIncomplete() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.ACCEPT, Map.of());
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMATION_INCOMPLETE, result.outcome());
        assertEquals("accept", result.rawAction());
        assertTrue(result.content().isEmpty());
        assertFalse(result.isConfirmed());
    }

    @Test
    void acceptWithEmptyDecisionReturnsIncomplete() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.ACCEPT,
                Map.of("decision", ""));
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMATION_INCOMPLETE, result.outcome());
        assertTrue(result.content().isEmpty());
    }

    @Test
    void acceptWithUnknownDecisionReturnsIncomplete() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.ACCEPT,
                Map.of("decision", "maybe"));
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMATION_INCOMPLETE, result.outcome());
        assertTrue(result.content().isEmpty());
    }

    @Test
    void acceptWithNonStringDecisionReturnsIncomplete() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.ACCEPT,
                Map.of("decision", 123));
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMATION_INCOMPLETE, result.outcome());
        assertTrue(result.content().isEmpty());
    }

    @Test
    void acceptWithNullContentReturnsIncomplete() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.ACCEPT, null);
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMATION_INCOMPLETE, result.outcome());
        assertTrue(result.content().isEmpty());
    }

    // --- transport failures ---

    @Test
    void timeoutExceptionReturnsTimeoutAndDoesNotEscape() {
        FakeTransport transport = new FakeTransport();
        transport.exception = new ElicitationTimeoutException(
                new java.util.concurrent.TimeoutException("Did not observe any item"));
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = assertDoesNotThrow(() -> provider.confirm(request()));

        assertEquals(ConfirmationOutcome.CONFIRMATION_TIMEOUT, result.outcome());
        assertTrue(result.content().isEmpty());
        assertNull(result.rawAction());
        assertFalse(result.isConfirmed());
    }

    @Test
    void transportExceptionReturnsFailedAndDoesNotEscape() {
        FakeTransport transport = new FakeTransport();
        transport.exception = new RuntimeException("session closed");
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = assertDoesNotThrow(() -> provider.confirm(request()));

        assertEquals(ConfirmationOutcome.CONFIRMATION_FAILED, result.outcome());
        assertTrue(result.content().isEmpty());
        assertNull(result.rawAction());
        assertFalse(result.isConfirmed());
    }

    @Test
    void mcpErrorReturnsFailedNotTimeout() {
        // A client JSON-RPC error (abort / closed tab) must map to FAILED, not TIMEOUT.
        FakeTransport transport = new FakeTransport();
        transport.exception = new io.modelcontextprotocol.spec.McpError(
                new io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError(
                        -32000, "Request aborted", null));
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = assertDoesNotThrow(() -> provider.confirm(request()));

        assertEquals(ConfirmationOutcome.CONFIRMATION_FAILED, result.outcome());
        assertTrue(result.content().isEmpty());
        assertFalse(result.isConfirmed());
    }

    @Test
    void nullResultReturnsIncomplete() {
        FakeTransport transport = new FakeTransport();
        transport.result = null;
        ElicitationConfirmationProvider provider = provider(transport);

        ConfirmationResult result = provider.confirm(request());

        assertEquals(ConfirmationOutcome.CONFIRMATION_INCOMPLETE, result.outcome());
        assertTrue(result.content().isEmpty());
    }

    // --- request building ---

    @Test
    void elicitationRequestCarriesMessageAndDecisionSchema() {
        FakeTransport transport = new FakeTransport();
        transport.result = result(McpSchema.ElicitResult.Action.CANCEL, null);
        ElicitationConfirmationProvider provider = provider(transport);

        provider.confirm(request());

        McpSchema.ElicitFormRequest elicitation = transport.lastRequest;
        assertNotNull(elicitation);
        String message = elicitation.message();
        assertTrue(message.contains("publish_document"));
        assertTrue(message.contains("Тестовая страница"));
        assertTrue(message.contains("123"));
        assertTrue(message.contains("SPACE"));
        assertTrue(message.contains("draft"));
        assertTrue(message.contains("published"));
        assertTrue(message.contains("5"));
        assertFalse(message.contains("Причина:"), "Publication confirmation does not require a separate reason");
        assertTrue(message.contains("TARGET"));
        assertTrue(message.contains("версия будет зафиксирована"));

        Map<String, Object> schema = elicitation.requestedSchema();
        assertEquals("object", schema.get("type"));
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> decision = (Map<String, Object>) properties.get("decision");
        assertEquals("string", decision.get("type"));
        assertEquals(List.of("confirm", "decline"), decision.get("enum"));
        assertEquals(List.of("decision"), schema.get("required"));
    }

    // --- constructor contract ---

    @Test
    void providerRejectsNullTransport() {
        assertThrows(IllegalArgumentException.class,
                () -> new ElicitationConfirmationProvider(null, new Semaphore(1)));
    }

    @Test
    void providerRejectsNullSemaphore() {
        assertThrows(IllegalArgumentException.class,
                () -> new ElicitationConfirmationProvider(new FakeTransport(), null));
    }

    @Test
    void providerRejectsNullRequest() {
        ElicitationConfirmationProvider provider = provider(new FakeTransport());

        assertThrows(IllegalArgumentException.class, () -> provider.confirm(null));
    }
}
