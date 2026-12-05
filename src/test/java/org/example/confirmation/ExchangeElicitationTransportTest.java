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
 * Verifies that {@link ExchangeElicitationTransport} normalizes the SDK's
 * request-timeout signal into {@link ElicitationTimeoutException}, and that a
 * non-timeout transport error is left untouched.
 *
 * <p>The SDK is exercised for real: a {@link McpServerSession} with a short
 * {@code requestTimeout} sits on top of a fake {@link McpServerTransport} that
 * either never answers (timeout) or fails the send (transport error). No
 * {@code McpSyncServerExchange} is mocked.
 */
class ExchangeElicitationTransportTest {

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

    /** Transport whose {@code sendMessage} fails with a given error. */
    private static final class FailingTransport implements McpServerTransport {
        private final RuntimeException error;

        FailingTransport(RuntimeException error) {
            this.error = error;
        }

        @Override
        public Mono<Void> closeGracefully() {
            return Mono.empty();
        }

        @Override
        public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
            return Mono.error(error);
        }

        @Override
        public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
            throw new UnsupportedOperationException();
        }
    }

    private static McpSyncServerExchange exchange(McpServerTransport transport) {
        McpServerSession session = new McpServerSession(
                "test-session", SHORT_TIMEOUT, transport,
                null, Map.of(), Map.of());
        McpSchema.ClientCapabilities capabilities =
                McpSchema.ClientCapabilities.builder().elicitation(true, false).build();
        McpSchema.Implementation clientInfo =
                new McpSchema.Implementation("test-client", null, "1.0", null, null, null);
        McpAsyncServerExchange async = new McpAsyncServerExchange(
                "test-session", session, capabilities, clientInfo, null);
        return new McpSyncServerExchange(async);
    }

    private static McpSchema.ElicitFormRequest formRequest() {
        return new McpSchema.ElicitFormRequest(
                "Подтвердите операцию",
                Map.of("type", "object",
                        "properties", Map.of("decision", Map.of("type", "string")),
                        "required", java.util.List.of("decision")),
                null);
    }

    @Test
    void sdkTimeoutIsConvertedToElicitationTimeoutException() {
        ExchangeElicitationTransport transport =
                new ExchangeElicitationTransport(exchange(new NeverRespondingTransport()));

        ElicitationTimeoutException thrown = assertThrows(
                ElicitationTimeoutException.class,
                () -> transport.createElicitation(formRequest()));

        // The original SDK signal is preserved as the cause chain.
        assertTrue(containsTimeoutException(thrown),
                "cause chain must contain java.util.concurrent.TimeoutException");
    }

    @Test
    void nonTimeoutTransportErrorIsNotConverted() {
        RuntimeException transportError = new RuntimeException("transport down");
        ExchangeElicitationTransport transport =
                new ExchangeElicitationTransport(exchange(new FailingTransport(transportError)));

        RuntimeException thrown = assertThrows(
                RuntimeException.class,
                () -> transport.createElicitation(formRequest()));

        assertFalse(thrown instanceof ElicitationTimeoutException,
                "a plain transport error must not be reclassified as a timeout");
        assertFalse(containsTimeoutException(thrown),
                "a plain transport error must not carry a TimeoutException cause");
    }

    @Test
    void nullRequestIsRejected() {
        ExchangeElicitationTransport transport =
                new ExchangeElicitationTransport(exchange(new NeverRespondingTransport()));

        assertThrows(IllegalArgumentException.class,
                () -> transport.createElicitation(null));
    }

    private static boolean containsTimeoutException(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
            if (cur.getCause() == cur) {
                break;
            }
        }
        return false;
    }
}
