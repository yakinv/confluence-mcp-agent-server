package org.example.confirmation;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies how SDK 2.2.0 deserializes the various {@code elicitation}
 * capability shapes from JSON. This is the wire-level ground truth that
 * {@link ExchangeElicitationTransport#supportsFormElicitation()} must reason
 * about: an empty object {@code {}} deserializes to {@code form == null &&
 * url == null}, which per the MCP 2025-11-25 spec is equivalent to
 * form-only support.
 */
class ElicitationCapabilityDeserializationTest {

    private McpSchema.ClientCapabilities caps(String json) throws Exception {
        return McpJsonDefaults.getMapper().readValue(json, McpSchema.ClientCapabilities.class);
    }

    @Test
    void emptyElicitationObjectHasNullFormAndUrl() throws Exception {
        McpSchema.ClientCapabilities c = caps("{\"elicitation\":{}}");

        assertNotNull(c.elicitation(), "elicitation must be non-null for {}");
        assertNull(c.elicitation().form(), "form must be null for {}");
        assertNull(c.elicitation().url(), "url must be null for {}");
    }

    @Test
    void explicitFormHasNonNullForm() throws Exception {
        McpSchema.ClientCapabilities c = caps("{\"elicitation\":{\"form\":{}}}");

        assertNotNull(c.elicitation().form(), "form must be non-null");
        assertNull(c.elicitation().url(), "url must be null");
    }

    @Test
    void urlOnlyHasNullFormAndNonNullUrl() throws Exception {
        McpSchema.ClientCapabilities c = caps("{\"elicitation\":{\"url\":{}}}");

        assertNull(c.elicitation().form(), "form must be null");
        assertNotNull(c.elicitation().url(), "url must be non-null");
    }

    @Test
    void absentElicitationIsNull() throws Exception {
        McpSchema.ClientCapabilities c = caps("{\"roots\":{}}");

        assertNull(c.elicitation(), "elicitation must be null when absent");
    }
}
