package org.example;

import tools.jackson.databind.json.JsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Asserts that every MCP tool declares explicit annotations
 * (readOnlyHint, destructiveHint, idempotentHint, openWorldHint)
 * with values matching the handler's actual behaviour, so hosts
 * can classify read-only and mutating operations.
 */
class ToolAnnotationsTest {

    private static McpSchema.ToolAnnotations annotations(McpServerFeatures.SyncToolSpecification spec) {
        McpSchema.ToolAnnotations annotations = spec.tool().annotations();
        assertNotNull(annotations, spec.tool().name() + " must declare tool annotations");
        assertNotNull(annotations.readOnlyHint(), spec.tool().name() + " readOnlyHint");
        assertNotNull(annotations.destructiveHint(), spec.tool().name() + " destructiveHint");
        assertNotNull(annotations.idempotentHint(), spec.tool().name() + " idempotentHint");
        assertNotNull(annotations.openWorldHint(), spec.tool().name() + " openWorldHint");
        return annotations;
    }

    private static void assertReadOnly(McpServerFeatures.SyncToolSpecification spec) {
        McpSchema.ToolAnnotations a = annotations(spec);
        assertTrue(a.readOnlyHint(), spec.tool().name() + " must be read-only");
        assertFalse(a.destructiveHint(), spec.tool().name() + " must not be destructive");
        assertTrue(a.idempotentHint(), spec.tool().name() + " must be idempotent");
        assertTrue(a.openWorldHint(), spec.tool().name() + " must be open-world");
    }

    private static void assertMutating(McpServerFeatures.SyncToolSpecification spec,
                                       boolean destructive, boolean idempotent) {
        McpSchema.ToolAnnotations a = annotations(spec);
        assertFalse(a.readOnlyHint(), spec.tool().name() + " must not be read-only");
        assertEquals(destructive, a.destructiveHint(), spec.tool().name() + " destructiveHint");
        assertEquals(idempotent, a.idempotentHint(), spec.tool().name() + " idempotentHint");
        assertTrue(a.openWorldHint(), spec.tool().name() + " must be open-world");
    }

    @Test
    void readOnlyToolsDeclareReadOnlyAnnotations() {
        TestConfluenceClient client = new TestConfluenceClient();

        List<McpServerFeatures.SyncToolSpecification> readOnlyTools = List.of(
                ConfluenceMcpServer.createSearchPagesTool(client),
                ConfluenceMcpServer.createListPagesTool(client),
                ConfluenceMcpServer.createGetPageTool(client),
                ConfluenceMcpServer.createListPageVersionsTool(client),
                ConfluenceMcpServer.createGetPageVersionTool(client),
                ConfluenceMcpServer.createGetPageTemplateTool(client, null, () -> "100"),
                ConfluenceMcpServer.createListTemplatesTool(() -> "100", null),
                ConfluenceMcpServer.createGetPageTreeTool(client),
                ConfluenceMcpServer.createGetOutgoingLinksTool(client),
                ConfluenceMcpServer.createGetPagesTool(client));

        readOnlyTools.forEach(ToolAnnotationsTest::assertReadOnly);
    }

    @Test
    void mutatingToolsDeclareMutatingAnnotations() {
        assertMutating(ConfluenceMcpServer.createExportTemplateTool(null), true, true);
        assertMutating(ConfluenceMcpServer.createImportTemplateTool(null, null), true, false);
        assertMutating(ConfluenceMcpServer.createCreatePageTool(null), false, false);
        assertMutating(ConfluenceMcpServer.createCreatePageFromTemplateTool(null), false, false);
        assertMutating(ConfluenceMcpServer.createUpdatePageTool(null), true, false);
    }

    @Test
    void annotationsArePresentInSerializedToolJson() throws Exception {
        McpSchema.Tool tool =
                ConfluenceMcpServer.createSearchPagesTool(new TestConfluenceClient()).tool();

        String json = JsonMapper.builder().build().writeValueAsString(tool);

        assertTrue(json.contains("\"readOnlyHint\":true"), json);
        assertTrue(json.contains("\"destructiveHint\":false"), json);
        assertTrue(json.contains("\"idempotentHint\":true"), json);
        assertTrue(json.contains("\"openWorldHint\":true"), json);
    }
}
