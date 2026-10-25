package org.example.model;

/** Normalized outcome of a Confluence page update or dry run. */
public record UpdatePageResult(
        boolean updated,
        boolean dryRun,
        String pageId,
        String title,
        String spaceKey,
        Integer version,
        String url,
        String message) {
}
