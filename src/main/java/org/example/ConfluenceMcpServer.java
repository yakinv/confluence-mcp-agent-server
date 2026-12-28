package org.example;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.example.config.ElicitationConfig;
import org.example.config.TemplateRootId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Starts the STDIO server and owns the shared page reader pool. */
public class ConfluenceMcpServer {

    private static final Logger log = LoggerFactory.getLogger(ConfluenceMcpServer.class);
    private static final ExecutorService PAGE_READ_EXECUTOR = Executors.newFixedThreadPool(8, runnable -> {
        Thread thread = new Thread(runnable, "confluence-page-reader");
        thread.setDaemon(true);
        return thread;
    });

    public static void main(String[] args) throws Exception {
        // Конфигурация разрешается лениво при первом вызове инструмента,
        // поэтому сервер стартует и регистрирует инструменты даже без
        // настроенного Confluence; ошибка конфигурации проявляется при
        // первом реальном запросе.
        ConfluenceClient confluenceClient = new ConfluenceClient();
        ElicitationConfig elicitationConfig = ElicitationConfig.fromEnvironment();
        Semaphore elicitationSemaphore = new Semaphore(elicitationConfig.maxConcurrent());

        StdioServerTransportProvider transportProvider =
                new StdioServerTransportProvider(
                        McpJsonDefaults.getMapper());

        McpSyncServer server = McpServer.sync(transportProvider)
                .serverInfo("confluence-mcp-agent-server", "1.0.0")
                .capabilities(
                        McpSchema.ServerCapabilities.builder()
                                .tools(true)
                                .build())
                .requestTimeout(elicitationConfig.requestTimeout())
                .build();

        var tools = ToolRegistry.tools(confluenceClient, elicitationSemaphore, PAGE_READ_EXECUTOR);
        tools.forEach(server::addTool);
        logMissingConfiguration();
        log.info("Confluence MCP server started. Registered tools: {}. "
                + "Configuration is resolved lazily on first tool use. "
                + "Elicitation: requestTimeout={}s, maxConcurrent={}",
                tools.stream().map(spec -> spec.tool().name()).collect(Collectors.joining(", ")),
                elicitationConfig.requestTimeout().toSeconds(), elicitationConfig.maxConcurrent());

        // Сервер остаётся активным, пока MCP-клиент держит STDIO открытым.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.close();
            } catch (Exception e) {
                log.warn("Error closing MCP server: {}", e.getMessage());
            } finally {
                PAGE_READ_EXECUTOR.shutdown();
            }
        }));
    }

    /**
     * Логирует (без падения) отсутствующие обязательные переменные
     * окружения: валидация отложена до первого вызова инструмента, но
     * неверная конфигурация должна быть видна при старте.
     */
    private static void logMissingConfiguration() {
        StringBuilder missing = new StringBuilder();
        for (String name : List.of("CONFLUENCE_BASE_URL", "CONFLUENCE_TOKEN",
                "CONFLUENCE_DOCUMENTATION_SPACE_KEY", TemplateRootId.VARIABLE,
                "CONFLUENCE_TEMPLATE_FILES_DIR")) {
            String value = System.getenv(name);
            if (value == null || value.isBlank()) {
                if (missing.length() > 0) {
                    missing.append(", ");
                }
                missing.append(name);
            }
        }
        if (missing.length() > 0) {
            log.warn("Missing required environment variables (tools will fail until they are set): {}",
                    missing);
        }
    }
}
