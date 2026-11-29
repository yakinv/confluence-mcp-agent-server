package org.example.confirmation;

/**
 * The target location for publishing a document: the space and the parent
 * page the document will be moved to.
 *
 * <p>The pair is validated as a whole against the server's publish-target
 * allowlist (design section 11.1); neither component may be absent.
 *
 * @param spaceKey     target space key
 * @param parentPageId target parent page ID (numeric)
 */
public record PublicationTarget(
        String spaceKey,
        String parentPageId
) {
    public PublicationTarget {
        if (spaceKey == null || spaceKey.isBlank()) {
            throw new IllegalArgumentException("Target space key must not be blank");
        }
        if (parentPageId == null || parentPageId.isBlank()) {
            throw new IllegalArgumentException("Target parent page ID must not be blank");
        }
    }
}
