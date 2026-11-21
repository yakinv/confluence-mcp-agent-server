package org.example.model;

/** Result of managed-document creation, including recoverable partial outcomes. */
public record CreateDocumentResult(
        boolean success,
        boolean valid,
        String page_id,
        String title,
        String space_key,
        Integer page_version,
        String document_status,
        String template_page_id,
        Integer template_page_version,
        String url,
        boolean metadata_created,
        boolean history_created,
        String error_code,
        String error_message,
        boolean retryable,
        Object details) {
}
