package org.example.model;

/** Result of reconciling a managed draft's Confluence page version with ai-document metadata. */
public record DraftVersionSyncResult(
        boolean success,
        String code,
        String page_id,
        String status,
        Integer previous_page_version,
        Integer actual_page_version,
        String error_message) { }
