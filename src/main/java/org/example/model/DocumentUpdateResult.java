package org.example.model;

import java.util.Map;

/** Result of creating or applying a temporary working copy for a published document. */
public record DocumentUpdateResult(
        boolean success,
        String code,
        String source_page_id,
        String working_page_id,
        Integer page_version,
        String update_id,
        String confirmation_outcome,
        boolean applied,
        boolean working_copy_deleted,
        String error_message,
        boolean retryable,
        Map<String, Object> details) {
    public DocumentUpdateResult {
        details = details == null ? Map.of() : Map.copyOf(details);
    }
}
