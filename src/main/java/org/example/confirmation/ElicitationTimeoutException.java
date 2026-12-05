package org.example.confirmation;

/**
 * Thrown by {@link ElicitationTransport#createElicitation} when the MCP SDK's
 * request timeout expires while waiting for the client's elicitation response.
 *
 * <p>In mcp-core 2.2.0 the SDK does <b>not</b> surface the timeout as a
 * {@link java.util.concurrent.TimeoutException} directly. Because that class is a
 * checked exception, {@code reactor.core.Exceptions.propagate()} wraps it in a
 * package-private {@code reactor.core.Exceptions.ReactiveException} (a
 * {@code RuntimeException}) whose cause is the {@code TimeoutException}.
 * {@link ExchangeElicitationTransport} normalizes that into this single typed
 * signal so {@link ElicitationConfirmationProvider} can map it to
 * {@code CONFIRMATION_TIMEOUT} without inspecting exception text.
 *
 * <p>This is a {@link RuntimeException} and is intentionally distinct from
 * {@code McpError} and {@code McpTransportException}, which represent client
 * JSON-RPC errors and transport failures respectively.
 */
public class ElicitationTimeoutException extends RuntimeException {

    public ElicitationTimeoutException(Throwable cause) {
        super(cause);
    }
}
