package org.example.confirmation;

/**
 * Canonical outcomes of a user confirmation request (design rev. 4, sections 5.2 and 7.1).
 *
 * <p>Only {@link #CONFIRMED} authorizes the calling operation to proceed with
 * changes. Every other outcome means the operation must stop without any writes.
 */
public enum ConfirmationOutcome {
    /**
     * The user explicitly confirmed the operation
     * (Elicitation action ACCEPT with decision="confirm").
     */
    CONFIRMED,
    /**
     * The user declined the operation
     * (Elicitation action DECLINE, or action ACCEPT with decision="decline").
     */
    DECLINED_BY_USER,
    /** The user canceled or dismissed the dialog, including AFK mode (CANCEL). */
    CANCELLED_BY_USER,
    /** ACCEPT without a valid decision value (missing, empty or unknown). */
    CONFIRMATION_INCOMPLETE,
    /** The client did not declare form-elicitation capability; SDK was not invoked. */
    CONFIRMATION_UNAVAILABLE,
    /** Elicitation failed (transport error, client abort, tab closed). */
    CONFIRMATION_FAILED,
    /** Waiting for the user's answer exceeded the configured limit. */
    CONFIRMATION_TIMEOUT
}
