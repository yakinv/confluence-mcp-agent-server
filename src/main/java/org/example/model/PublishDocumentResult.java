package org.example.model;

import java.util.List;

/**
 * Result of publishing a managed document ({@code publish_document}).
 *
 * <p>{@code code} is {@code "OK"} on success and one of the machine-readable
 * outcome codes otherwise. {@code operation_id} and {@code event_id} identify
 * the publication operation and its status-history event; {@code completed_steps}
 * is populated for partial/conflict outcomes so the caller can diagnose an
 * incomplete publication. {@code confirmation_outcome} carries the canonical
 * elicitation outcome when a confirmation was requested.
 *
 * <p>The result never reports success unless the move, the post-move
 * verification and all three final CAS writes (status, history, pending
 * cleanup) have completed.
 */
public record PublishDocumentResult(
        boolean success,
        String code,
        String page_id,
        String space_key,
        String target_parent_page_id,
        Integer page_version,
        String from_status,
        String to_status,
        String operation_id,
        String event_id,
        String confirmation_outcome,
        List<String> completed_steps,
        String error_message,
        boolean retryable,
        Object details) {

    public PublishDocumentResult {
        completed_steps = completed_steps == null ? List.of() : List.copyOf(completed_steps);
    }
}
