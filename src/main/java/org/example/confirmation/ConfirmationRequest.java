package org.example.confirmation;

import java.util.List;

/**
 * A request to confirm a specific operation on a specific page version.
 *
 * <p>The decision covers only the operation, page and version shown in the
 * dialog (design section 5.4); it is not a general permission for the
 * operation type.
 *
 * @param operationType  operation identifier, e.g. {@code update_document_status}
 * @param pageId         Confluence page ID
 * @param pageTitle      page title
 * @param spaceKey       page space key
 * @param fromStatus     current document status
 * @param toStatus       target document status
 * @param reason            reason for the operation, or null
 * @param pageVersion       actual page version at the moment of the dialog
 * @param publicationTarget target location for publication, or null for
 *                           non-publication operations
 * @param consequences      human-readable consequences of the operation
 * @param fields            form fields shown to the user
 */
public record ConfirmationRequest(
        String operationType,
        String pageId,
        String pageTitle,
        String spaceKey,
        String fromStatus,
        String toStatus,
        String reason,
        Integer pageVersion,
        PublicationTarget publicationTarget,
        List<String> consequences,
        List<ConfirmationField> fields
) {
    public ConfirmationRequest {
        if (operationType == null || operationType.isBlank()) {
            throw new IllegalArgumentException("Operation type must not be blank");
        }
        if (pageId == null || pageId.isBlank()) {
            throw new IllegalArgumentException("Page ID must not be blank");
        }
        if (pageTitle == null || pageTitle.isBlank()) {
            throw new IllegalArgumentException("Page title must not be blank");
        }
        if (spaceKey == null || spaceKey.isBlank()) {
            throw new IllegalArgumentException("Space key must not be blank");
        }
        if (pageVersion != null && pageVersion < 1) {
            throw new IllegalArgumentException("Page version must be positive");
        }
        consequences = consequences == null ? List.of() : List.copyOf(consequences);
        fields = fields == null ? List.of() : List.copyOf(fields);
    }
}
