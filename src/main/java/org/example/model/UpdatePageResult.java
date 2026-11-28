package org.example.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Normalized outcome of a Confluence page update or dry run. */
public record UpdatePageResult(
        boolean updated,
        @JsonProperty("dry_run") boolean dryRun,
        @JsonProperty("page_id") String pageId,
        String title,
        @JsonProperty("space_key") String spaceKey,
        Integer version,
        String url,
        String message) {
}
