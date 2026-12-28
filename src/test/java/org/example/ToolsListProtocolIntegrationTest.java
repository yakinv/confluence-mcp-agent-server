package org.example;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Semaphore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end protocol check of the {@code tools/list} response.
 *
 * <p>Two independent assertions:
 * <ol>
 *   <li>Every registered tool serializes through the production mapper
 *       ({@link McpJsonDefaults#getMapper()}) with all four annotation hints present
 *       as JSON booleans (not strings, not null).</li>
 *   <li>The real server process (the production fat JAR, started with its own
 *       {@code StdioServerTransportProvider}) returns, over a genuine MCP client
 *       connection, a {@code tools/list} result in which all 15 tools carry all four
 *       annotation hints as booleans.</li>
 * </ol>
 *
 * <p>The test only calls {@code tools/list}; it never invokes tool handlers and does
 * not require access to Confluence (configuration is resolved lazily on first tool use).
 */
class ToolsListProtocolIntegrationTest {

    private static final List<String> EXPECTED_TOOLS = List.of(
            "search_pages",
            "list_pages",
            "get_page",
            "list_page_versions",
            "get_page_version",
            "get_page_template",
            "list_templates",
            "export_template",
            "import_template",
            "create_page",
            "create_page_from_template",
            "update_page",
            "get_page_tree",
            "get_pages",
            "get_outgoing_links");

    private static final String[] HINTS = {
            "readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint"
    };

    /**
     * Serialize every registered tool with the production mapper and assert the
     * four annotation hints are present as JSON booleans.
     */
    @Test
    void productionMapperSerializesAllFourHintsAsBooleans() throws Exception {
        TestConfluenceClient client = new TestConfluenceClient();
        McpJsonMapper productionMapper = McpJsonDefaults.getMapper();
        JsonMapper reader = JsonMapper.builder().build();

        var tools = ToolRegistry.tools(client, new Semaphore(1), ForkJoinPool.commonPool());

        assertEquals(EXPECTED_TOOLS, tools.stream().map(spec -> spec.tool().name()).toList());

        for (McpServerFeatures.SyncToolSpecification spec : tools) {
            String name = spec.tool().name();
            JsonNode root = reader.readTree(productionMapper.writeValueAsString(spec.tool()));
            JsonNode annotations = root.get("annotations");
            assertNotNull(annotations, name + ": 'annotations' object must be present");
            for (String hint : HINTS) {
                JsonNode node = annotations.get(hint);
                assertNotNull(node, name + ": annotation '" + hint + "' must be present");
                assertTrue(node.isBoolean(),
                        name + ": annotation '" + hint + "' must be a JSON boolean, was: "
                                + node.getNodeType());
            }
        }
    }

    /**
     * Start the real server (production fat JAR) and, through a genuine MCP
     * client, verify the {@code tools/list} response carries all four boolean hints on
     * every one of the 15 tools.
     */
    @Test
    void realServerToolsListCarriesAllFourBooleanHints() throws Exception {
        File fatJar = new File("target/confluence-mcp-agent-server-1.0-SNAPSHOT-jar-with-dependencies.jar");
        assertTrue(fatJar.isFile(),
                "production fat JAR not found at " + fatJar.getAbsolutePath()
                        + " — build it first with: mvn package");

        String java = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
        ServerParameters params = ServerParameters.builder(java)
                .args("-jar", fatJar.getAbsolutePath())
                .build();

        StdioClientTransport transport = new StdioClientTransport(params, McpJsonDefaults.getMapper());
        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(30))
                .build();

        try {
            client.initialize();
            McpSchema.ListToolsResult result = client.listTools();
            List<McpSchema.Tool> tools = result.tools();

            assertEquals(EXPECTED_TOOLS, tools.stream().map(McpSchema.Tool::name).toList());

            for (McpSchema.Tool tool : tools) {
                String expected = tool.name();
                if ("get_page_tree".equals(expected)) {
                    assertTrue(tool.description().contains("без содержимого страниц"));
                    assertTrue(tool.description().contains("Для корня сервер запрашивает body.storage"));
                }
                McpSchema.ToolAnnotations a = tool.annotations();
                assertNotNull(a, expected + ": annotations must be present in the protocol response");
                assertNotNull(a.readOnlyHint(), expected + ": readOnlyHint must be a Boolean");
                assertNotNull(a.destructiveHint(), expected + ": destructiveHint must be a Boolean");
                assertNotNull(a.idempotentHint(), expected + ": idempotentHint must be a Boolean");
                assertNotNull(a.openWorldHint(), expected + ": openWorldHint must be a Boolean");
            }
        } finally {
            client.close();
        }
    }
}
