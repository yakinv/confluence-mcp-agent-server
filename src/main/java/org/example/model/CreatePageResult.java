package org.example.model;

/** Normalized result returned after a page is created or a dry run is validated. */
public record CreatePageResult(
        boolean created,
        String id,
        String title,
        String spaceKey,
        Integer version,
        String url,
        String message) {
}
