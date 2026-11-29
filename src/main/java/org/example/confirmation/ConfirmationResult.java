package org.example.confirmation;

import java.util.Map;

/**
 * The outcome of a user confirmation request.
 *
 * <p>Contract: {@link #content()} is populated only for
 * {@link ConfirmationOutcome#CONFIRMED}; for every other outcome it is an
 * empty map. The raw SDK values ({@link #rawAction()}, {@link #rawContent()})
 * are kept for diagnostics when an elicitation result was received.
 *
 * <p>Invariant: a {@code CONFIRMED} result may only be produced when
 * {@code rawAction == "accept"} and {@code content.decision == "confirm"}.
 * Any other combination is rejected. The six non-CONFIRMED outcomes carry no
 * such requirement.
 *
 * @param outcome      canonical outcome
 * @param content      user-provided form values; only for CONFIRMED
 * @param rawAction    raw elicitation action as received from the SDK, or null
 * @param rawContent   raw elicitation content as received from the SDK, or null
 */
public record ConfirmationResult(
        ConfirmationOutcome outcome,
        Map<String, Object> content,
        String rawAction,
        Map<String, Object> rawContent
) {
    public ConfirmationResult {
        if (outcome == null) {
            throw new IllegalArgumentException("Outcome must not be null");
        }
        if (outcome == ConfirmationOutcome.CONFIRMED) {
            if (!"accept".equals(rawAction)) {
                throw new IllegalArgumentException(
                        "CONFIRMED requires rawAction=\"accept\"");
            }
            Object decision = content == null ? null : content.get("decision");
            if (!"confirm".equals(decision)) {
                throw new IllegalArgumentException(
                        "CONFIRMED requires content.decision=\"confirm\"");
            }
            content = Map.copyOf(content);
        } else {
            content = Map.of();
        }
        rawContent = rawContent == null ? null : Map.copyOf(rawContent);
    }

    /**
     * Creates a result without an elicitation payload.
     *
     * <p>Only valid for the six non-CONFIRMED outcomes. For
     * {@code CONFIRMED} this throws, because a confirmation requires
     * {@code rawAction="accept"} and {@code content.decision="confirm"}.
     *
     * @param outcome canonical outcome; must not be CONFIRMED
     */
    public static ConfirmationResult of(ConfirmationOutcome outcome) {
        return new ConfirmationResult(outcome, null, null, null);
    }

    /**
     * Creates a result from a received elicitation payload.
     *
     * @param outcome    canonical outcome
     * @param rawAction  raw action as received from the SDK
     * @param rawContent raw content as received from the SDK, or null
     */
    public static ConfirmationResult of(ConfirmationOutcome outcome, String rawAction, Map<String, Object> rawContent) {
        return new ConfirmationResult(outcome,
                outcome == ConfirmationOutcome.CONFIRMED ? rawContent : null,
                rawAction,
                rawContent);
    }

    /**
     * @return true only when the user explicitly confirmed the operation;
     *         this is the only outcome that authorizes the calling operation
     *         to proceed with changes
     */
    public boolean isConfirmed() {
        return outcome == ConfirmationOutcome.CONFIRMED;
    }
}
