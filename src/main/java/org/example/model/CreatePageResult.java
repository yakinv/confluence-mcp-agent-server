package org.example.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Normalized result returned after a page is created or a dry run is validated. */
public record CreatePageResult(
        boolean created,
        @JsonProperty("dry_run") boolean dryRun,
        @JsonProperty("page_id") String id,
        String title,
        @JsonProperty("space_key") String spaceKey,
        Integer version,
        String url,
        String message) {
}
