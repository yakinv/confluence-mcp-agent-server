package org.example.confirmation;

import io.modelcontextprotocol.spec.McpSchema;

/**
 * Narrow boundary between the confirmation provider and the MCP SDK.
 *
 * <p>This is the only seam that knows about elicitation transport. The
 * production implementation is {@link ExchangeElicitationTransport}; tests
 * substitute a fake. {@link ElicitationConfirmationProvider} depends only on
 * this interface and never touches {@code McpSyncServerExchange} directly.
 */
interface ElicitationTransport {

    /**
     * @return true when the client declared the form elicitation capability
     *         (capabilities.elicitation.form is present)
     */
    boolean supportsFormElicitation();

    /**
     * Sends the elicitation request to the client and waits for the result.
     *
     * @param request form elicitation request
     * @return the client's elicitation result
     * @throws ElicitationTimeoutException the SDK request timeout expired while
     *         waiting for the client's response; the provider maps it to
     *         {@code CONFIRMATION_TIMEOUT}
     * @throws Exception any other transport-level failure (abort, closed session,
     *                   protocol error); the provider maps it to
     *                   {@code CONFIRMATION_FAILED}
     */
    McpSchema.ElicitResult createElicitation(McpSchema.ElicitFormRequest request) throws Exception;
}
