package org.example.model;

/** Result of creating an ordinary Confluence page from a validated template. */
public record CreateDocumentResult(
        boolean success,
        boolean valid,
        String page_id,
        String title,
        String space_key,
        Integer page_version,
        String url,
        String error_code,
        String error_message,
        boolean retryable,
        Object details) {
}
