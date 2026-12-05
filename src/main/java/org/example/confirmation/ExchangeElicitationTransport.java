package org.example.confirmation;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * Production {@link ElicitationTransport} backed by {@link McpSyncServerExchange}.
 *
 * <p>The only class in the confirmation package that calls the SDK exchange
 * directly. Capability check follows design section 7.1: the client must
 * declare {@code elicitation.form}.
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
        return exchange.createElicitation(request);
    }
}
