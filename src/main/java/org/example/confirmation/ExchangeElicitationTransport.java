package org.example.confirmation;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * Production {@link ElicitationTransport} backed by {@link McpSyncServerExchange}.
 *
 * <p>The only class in the confirmation package that calls the SDK exchange
 * directly. Capability check follows design section 7.1: the client must
 * declare {@code elicitation.form}.
 *
 * <p>Timeout normalization: in mcp-core 2.2.0 an expired request timeout is
 * surfaced by {@code McpSyncServerExchange.createElicitation} as a
 * {@code reactor.core.Exceptions.ReactiveException} (a {@code RuntimeException},
 * package-private) whose cause is {@link java.util.concurrent.TimeoutException}.
 * This adapter recognizes that by type in the cause chain (never by message
 * text) and rethrows it as {@link ElicitationTimeoutException}, so the
 * confirmation provider can map it to {@code CONFIRMATION_TIMEOUT}.
 */
public final class ExchangeElicitationTransport implements ElicitationTransport {

    private final McpSyncServerExchange exchange;

    public ExchangeElicitationTransport(McpSyncServerExchange exchange) {
        if (exchange == null) {
            throw new IllegalArgumentException("Exchange must not be null");
        }
        this.exchange = exchange;
    }

    @Override
    public boolean supportsFormElicitation() {
        McpSchema.ClientCapabilities capabilities = exchange.getClientCapabilities();
        return capabilities != null
                && capabilities.elicitation() != null
                && capabilities.elicitation().form() != null;
    }

    @Override
    public McpSchema.ElicitResult createElicitation(McpSchema.ElicitFormRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Elicitation request must not be null");
        }
        try {
            return exchange.createElicitation(request);
        } catch (RuntimeException e) {
            if (isSdkTimeout(e)) {
                throw new ElicitationTimeoutException(e);
            }
            throw e;
        }
    }

    /**
     * The SDK signals a request timeout as a {@code RuntimeException} whose cause
     * chain contains a {@link java.util.concurrent.TimeoutException}. Recognition is
     * by type only; the exception message is never inspected.
     */
    private static boolean isSdkTimeout(Throwable t) {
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
