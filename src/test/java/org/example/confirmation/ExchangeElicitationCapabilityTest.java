package org.example.confirmation;

import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpServerSession;
import io.modelcontextprotocol.spec.McpServerTransport;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@link ExchangeElicitationTransport#supportsFormElicitation()}
 * against a real {@link McpSyncServerExchange} (no transport mocking of the
 * capability check) for every capability shape the MCP 2025-11-25 spec
 * allows:
 *
 * <ul>
 *   <li>{@code capabilities == null} → no support</li>
 *   <li>{@code elicitation == null} → no support</li>
 *   <li>{@code elicitation == {}} (form=null, url=null) → form support (spec:
 *       empty object ≡ form-only)</li>
 *   <li>{@code elicitation.form == {}} → form support</li>
 *   <li>{@code elicitation.url == {}} without form → no form support</li>
 * </ul>
 *
 * <p>Also verifies that when form support is absent the confirmation provider
 * returns {@code CONFIRMATION_UNAVAILABLE} without invoking
 * {@code createElicitation} (a never-answering transport would hang if it
 * were called).
 */
class ExchangeElicitationCapabilityTest {

    private static final Duration SHORT_TIMEOUT = Duration.ofMillis(300);

    /** Transport whose {@code sendMessage} never completes: the client never answers. */
    private static final class NeverRespondingTransport implements McpServerTransport {
        @Override
        public Mono<Void> closeGracefully() {
            return Mono.empty();
        }

        @Override
        public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
            return Mono.never();
        }

        @Override
        public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
            throw new UnsupportedOperationException();
        }
    }

    private static McpSyncServerExchange exchange(McpSchema.ClientCapabilities capabilities) {
        McpServerSession session = new McpServerSession(
                "test-session", SHORT_TIMEOUT, new NeverRespondingTransport(),
                null, Map.of(), Map.of());
        McpSchema.Implementation clientInfo =
                new McpSchema.Implementation("test-client", null, "1.0", null, null, null);
        McpAsyncServerExchange async = new McpAsyncServerExchange(
                "test-session", session, capabilities, clientInfo, null);
        return new McpSyncServerExchange(async);
    }

    private static ExchangeElicitationTransport transport(McpSchema.ClientCapabilities capabilities) {
        return new ExchangeElicitationTransport(exchange(capabilities));
    }

    @Test
    void nullCapabilitiesMeansNoSupport() {
        assertFalse(transport(null).supportsFormElicitation());
    }

    @Test
    void absentElicitationMeansNoSupport() {
        // No elicitation key at all.
        McpSchema.ClientCapabilities caps =
                McpSchema.ClientCapabilities.builder().build();
        assertFalse(transport(caps).supportsFormElicitation());
    }

    @Test
    void emptyElicitationObjectMeansFormSupport() {
        // elicitation: {} → form=null, url=null. Per spec, equivalent to form-only.
        McpSchema.ClientCapabilities caps =
                McpSchema.ClientCapabilities.builder().elicitation(false, false).build();
        assertNull(caps.elicitation().form(), "precondition: form is null");
        assertNull(caps.elicitation().url(), "precondition: url is null");
        assertTrue(transport(caps).supportsFormElicitation());
    }

    @Test
    void explicitFormMeansFormSupport() {
        // elicitation: { form: {} } → form=non-null, url=null.
        McpSchema.ClientCapabilities caps =
                McpSchema.ClientCapabilities.builder().elicitation(true, false).build();
        assertNotNull(caps.elicitation().form(), "precondition: form is non-null");
        assertTrue(transport(caps).supportsFormElicitation());
    }

    @Test
    void urlOnlyMeansNoFormSupport() {
        // elicitation: { url: {} } → form=null, url=non-null. URL-only does NOT imply form.
        McpSchema.ClientCapabilities caps =
                McpSchema.ClientCapabilities.builder().elicitation(false, true).build();
        assertNull(caps.elicitation().form(), "precondition: form is null");
        assertNotNull(caps.elicitation().url(), "precondition: url is non-null");
        assertFalse(transport(caps).supportsFormElicitation());
    }

    @Test
    void formAndUrlMeansFormSupport() {
        // elicitation: { form: {}, url: {} } → form=non-null, url=non-null.
        McpSchema.ClientCapabilities caps =
                McpSchema.ClientCapabilities.builder().elicitation(true, true).build();
        assertNotNull(caps.elicitation().form(), "precondition: form is non-null");
        assertTrue(transport(caps).supportsFormElicitation());
    }

    @Test
    void providerReturnsUnavailableWithoutCallingTransportWhenNoFormSupport() {
        // URL-only capability: form support is absent. The provider must return
        // CONFIRMATION_UNAVAILABLE immediately, without invoking createElicitation
        // (a never-answering transport would hang if it were called).
        McpSchema.ClientCapabilities caps =
                McpSchema.ClientCapabilities.builder().elicitation(false, true).build();
        ExchangeElicitationTransport transport = transport(caps);
        ElicitationConfirmationProvider provider =
                new ElicitationConfirmationProvider(transport, new java.util.concurrent.Semaphore(3));

        ConfirmationRequest request = new ConfirmationRequest(
                "update_document_status", "123", "Тестовая страница", "SPACE",
                "review", "approved", "Причина перехода", 5,
                new PublicationTarget("TARGET", "456"),
                java.util.List.of("версия будет зафиксирована"),
                java.util.List.of(new ConfirmationField("decision", "Подтвердить операцию?", "string", true,
                        java.util.List.of("confirm", "decline"))));

        ConfirmationResult result = provider.confirm(request);

        assertEquals(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE, result.outcome());
        assertFalse(result.isConfirmed());
    }
}
