package org.example;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Assembles the ordered tool groups and decorates each handler exactly once. */
final class ToolRegistry {
    private ToolRegistry() {}

    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);

    static List<SyncToolSpecification> tools(ConfluenceClient client, Semaphore confirmations,
                                             ExecutorService pageReader) {
        return Stream.of(
                        PageReadTools.tools(client),
                        TemplateTools.tools(client, confirmations),
                        PageWriteTools.tools(client),
                        PageStructureTools.tools(client, pageReader))
                .flatMap(List::stream)
                .map(ToolRegistry::withLogging)
                .toList();
    }

    private static SyncToolSpecification withLogging(SyncToolSpecification spec) {
        String toolName = spec.tool().name();
        BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> original
                = spec.callHandler();

        return SyncToolSpecification.builder()
                .tool(spec.tool())
                .callHandler((exchange, request) -> {
                    long startNanos = System.nanoTime();
                    try {
                        McpSchema.CallToolResult result = original.apply(exchange, request);
                        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;
                        if (Boolean.TRUE.equals(result.isError())) {
                            log.warn("Tool call finished with error: {} ({} ms)", toolName, elapsedMs);
                        } else {
                            log.info("Tool call finished: {} ({} ms)", toolName, elapsedMs);
                        }
                        return result;
                    } catch (Exception e) {
                        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;
                        log.warn("Tool call failed: {} ({} ms): {}", toolName, elapsedMs,
                                e.getClass().getSimpleName());
                        throw e;
                    }
                })
                .build();
    }
}
