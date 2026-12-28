package org.example;

import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.util.List;
import org.example.service.TemplateFileService;

/** Shared text results and sanitized MCP errors. */
final class ToolResults {
    private ToolResults() {}

    /** Validate raw REST output without reformatting the original response. */
    static McpSchema.CallToolResult confluenceJson(String text) throws IOException {
        ConfluenceJson.read(text);
        return success(text);
    }

    static McpSchema.CallToolResult success(String text) {
        return McpSchema.CallToolResult.builder()
                .content(List.of(McpSchema.TextContent.builder(text).build()))
                .isError(false)
                .build();
    }

    static McpSchema.CallToolResult failure(Exception e) {
        String message;
        if (e instanceof ConfluenceApiException) {
            message = ((ConfluenceApiException) e).safeMessage();
        } else if (e instanceof TemplateFileService.TemplateVersionConflictException) {
            message = e.getMessage();
        } else if (e instanceof IllegalArgumentException
                && !(e instanceof java.nio.file.InvalidPathException)) {
            // Validation errors are generated from fixed messages and argument names.
            message = e.getMessage();
        } else {
            // I/O and parser messages may quote request values or remote content.
            message = "Request failed (" + e.getClass().getSimpleName()
                    + "). Check the tool arguments and server logs.";
        }

        return McpSchema.CallToolResult.builder()
                .content(List.of(
                        McpSchema.TextContent.builder("Confluence MCP error: " + message)
                                .build()))
                .isError(true)
                .build();
    }
}
