package org.example.confirmation;

import java.util.List;

/**
 * A single field of the confirmation form shown to the user.
 *
 * @param name     field name used in the elicitation form schema
 * @param label    human-readable label
 * @param type     field type: {@code string} or {@code boolean}
 * @param required whether the user must provide a value
 * @param options  allowed values for string fields, or null
 */
public record ConfirmationField(
        String name,
        String label,
        String type,
        boolean required,
        List<String> options
) {
    public ConfirmationField {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Field name must not be blank");
        }
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("Field label must not be blank");
        }
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Field type must not be blank");
        }
        options = options == null ? null : List.copyOf(options);
    }
}
