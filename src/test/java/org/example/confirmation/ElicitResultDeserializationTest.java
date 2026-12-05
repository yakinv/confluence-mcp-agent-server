package org.example.confirmation;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies that the SDK deserializes the lowercase action values
 * ({@code accept}/{@code decline}/{@code cancel}) returned by real clients
 * into the {@code ElicitResult.Action} enum. Case-insensitivity is asserted,
 * not assumed.
 */
class ElicitResultDeserializationTest {

    private McpSchema.ElicitResult deserialize(String json) throws Exception {
        return McpJsonDefaults.getMapper().readValue(json, McpSchema.ElicitResult.class);
    }

    @Test
    void lowercaseAcceptDeserializesToAccept() throws Exception {
        McpSchema.ElicitResult result =
                deserialize("{\"action\":\"accept\",\"content\":{\"decision\":\"confirm\"}}");

        assertEquals(McpSchema.ElicitResult.Action.ACCEPT, result.action());
        assertEquals("confirm", result.content().get("decision"));
    }

    @Test
    void lowercaseDeclineDeserializesToDecline() throws Exception {
        McpSchema.ElicitResult result = deserialize("{\"action\":\"decline\"}");

        assertEquals(McpSchema.ElicitResult.Action.DECLINE, result.action());
    }

    @Test
    void lowercaseCancelDeserializesToCancel() throws Exception {
        McpSchema.ElicitResult result = deserialize("{\"action\":\"cancel\"}");

        assertEquals(McpSchema.ElicitResult.Action.CANCEL, result.action());
    }
}
