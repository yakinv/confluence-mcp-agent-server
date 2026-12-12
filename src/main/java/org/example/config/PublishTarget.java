package org.example.config;

/**
 * A single allowed publication target: the space key and the parent page
 * under which a document may be published.
 *
 * <p>Both fields must be non-blank. This is a configuration value, not a
 * live Confluence reference: no REST existence checks are performed here.
 */
public record PublishTarget(String spaceKey, String parentPageId) {

    public PublishTarget {
        if (spaceKey == null || spaceKey.isBlank()) {
            throw new IllegalArgumentException("publish target spaceKey must not be blank");
        }
        if (parentPageId == null || parentPageId.isBlank()) {
            throw new IllegalArgumentException("publish target parentPageId must not be blank");
        }
    }
}
