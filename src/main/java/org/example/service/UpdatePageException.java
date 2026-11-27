package org.example.service;

import java.util.Map;

/** A failed update_page with a known diagnostic code and structured details for MCP diagnostics. */
public final class UpdatePageException extends RuntimeException {
    private final String errorCode;
    private final String pageId;
    private final Map<String, Object> details;

    public UpdatePageException(String errorCode, String message, String pageId) {
        this(errorCode, message, pageId, Map.of());
    }

    public UpdatePageException(String errorCode, String message, String pageId, Map<String, Object> details) {
        super(message);
        this.errorCode = errorCode;
        this.pageId = pageId;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public String errorCode() { return errorCode; }
    public String pageId() { return pageId; }
    public Map<String, Object> details() { return details; }
}
