package org.example;

import java.io.IOException;

/** An HTTP error returned by Confluence; response details are available only to same-package diagnostics. */
public final class ConfluenceApiException extends IOException {
    private final int statusCode;
    private final String responseBody;

    public ConfluenceApiException(int statusCode) {
        this(statusCode, null);
    }

    public ConfluenceApiException(int statusCode, String responseBody) {
        super(buildMessage(statusCode));
        this.statusCode = statusCode;
        this.responseBody = responseBody;
    }

    public int statusCode() {
        return statusCode;
    }

    /** Package-private: available to same-package integration tests, never included in MCP messages. */
    String responseBodyForDiagnostics() {
        return responseBody;
    }

    private static String buildMessage(int statusCode) {
        String category = switch (statusCode) {
            case 400 -> "Invalid request";
            case 401 -> "Authentication failed; check the configured Confluence token";
            case 403 -> "Permission denied; the Confluence user may not have access to this resource";
            case 404 -> "Confluence resource not found";
            case 409 -> "Version conflict; re-read the page before trying again";
            case 429 -> "Rate limit exceeded; retry later";
            default -> statusCode >= 500
                    ? "Confluence server error"
                    : "Unexpected Confluence API response";
        };
        return category + " (HTTP " + statusCode + ")";
    }
}
