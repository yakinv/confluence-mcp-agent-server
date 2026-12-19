package org.example.confirmation;

import java.util.List;

/** A request to confirm one specific operation on one specific Confluence page version. */
public record ConfirmationRequest(
        String operationType,
        String pageId,
        String pageTitle,
        String spaceKey,
        String reason,
        Integer pageVersion,
        List<String> consequences,
        List<ConfirmationField> fields) {

    public ConfirmationRequest {
        if (operationType == null || operationType.isBlank())
            throw new IllegalArgumentException("Operation type must not be blank");
        if (pageId == null || pageId.isBlank())
            throw new IllegalArgumentException("Page ID must not be blank");
        if (pageTitle == null || pageTitle.isBlank())
            throw new IllegalArgumentException("Page title must not be blank");
        if (spaceKey == null || spaceKey.isBlank())
            throw new IllegalArgumentException("Space key must not be blank");
        if (pageVersion != null && pageVersion < 1)
            throw new IllegalArgumentException("Page version must be positive");
        consequences = consequences == null ? List.of() : List.copyOf(consequences);
        fields = fields == null ? List.of() : List.copyOf(fields);
    }
}
