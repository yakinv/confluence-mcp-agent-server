package org.example.model;

import java.util.List;

/**
 * Result of a managed-document status transition ({@code update_document_status}).
 *
 * <p>{@code code} is {@code "OK"} on success and one of the machine-readable
 * outcome codes (design section 10.4) otherwise. {@code event_id} and
 * {@code completed_steps} are populated for partial/conflict outcomes so the
 * caller can diagnose an incomplete transition; {@code confirmation_outcome}
 * carries the canonical elicitation outcome when a confirmation was requested.
 */
public record UpdateDocumentStatusResult(
        boolean success,
        String code,
        String page_id,
        String from_status,
        String to_status,
        Integer page_version,
        String event_id,
        String confirmation_outcome,
        List<String> completed_steps,
        String error_message,
        boolean retryable,
        Object details) {

    public UpdateDocumentStatusResult {
        completed_steps = completed_steps == null ? List.of() : List.copyOf(completed_steps);
    }
}
