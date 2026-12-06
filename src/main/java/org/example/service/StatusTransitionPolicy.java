package org.example.service;

import java.util.Map;
import java.util.Set;

/**
 * Centralized policy for managed-document status transitions (design section 6).
 *
 * <p>This is the single source of truth for which transitions are allowed via
 * {@code update_document_status}, which of them require a trusted user
 * confirmation, whether a reason is mandatory, and the actor type recorded in
 * the history. The MCP handler and {@link DocumentStatusService} both consult
 * this policy and never re-encode the rules themselves.
 *
 * <p>{@code published} is unreachable through {@code update_document_status};
 * it is only set by the separate {@code publish_document} operation.
 * {@code approved}, {@code published} and {@code rejected} are terminal or
 * locked: none of them can be left back to {@code draft}.
 */
public final class StatusTransitionPolicy {

    /** The five lifecycle statuses (specification section 4.1). */
    public static final Set<String> KNOWN_STATUSES =
            Set.of("draft", "review", "approved", "published", "rejected");

    /** Whether a transition may be performed at all through update_document_status. */
    public enum Decision {
        /** The transition is allowed and needs no user confirmation. */
        ALLOWED,
        /** The transition is allowed but requires a trusted user confirmation. */
        REQUIRES_CONFIRMATION,
        /** The transition is not permitted through update_document_status. */
        FORBIDDEN
    }

    /** The rule for a single from→to transition. */
    public record Rule(
            Decision decision,
            boolean reasonRequired,
            String actorType
    ) {
        public boolean isAllowed() {
            return decision != Decision.FORBIDDEN;
        }

        public boolean requiresConfirmation() {
            return decision == Decision.REQUIRES_CONFIRMATION;
        }
    }

    private static final Rule NO_CONFIRMATION_AI =
            new Rule(Decision.ALLOWED, false, "ai");
    private static final Rule CONFIRM_REASON_USER =
            new Rule(Decision.REQUIRES_CONFIRMATION, true, "user-confirmed");
    private static final Rule CONFIRM_OPTIONAL_USER =
            new Rule(Decision.REQUIRES_CONFIRMATION, false, "user-confirmed");
    private static final Rule FORBIDDEN =
            new Rule(Decision.FORBIDDEN, false, null);

    // The complete set of transitions reachable through update_document_status
    // (design section 6). Everything not listed here is FORBIDDEN, including
    // every transition into or out of `published`.
    private static final Map<String, Rule> TRANSITIONS = Map.of(
            "draft->review", NO_CONFIRMATION_AI,
            "review->draft", CONFIRM_REASON_USER,
            "review->approved", CONFIRM_OPTIONAL_USER,
            "draft->rejected", CONFIRM_REASON_USER,
            "review->rejected", CONFIRM_REASON_USER
    );

    private StatusTransitionPolicy() {
    }

    /**
     * Evaluates a from→to transition.
     *
     * <p>Unknown or null statuses always yield {@link Decision#FORBIDDEN}; the
     * caller must not treat that as a valid source status.
     *
     * @param fromStatus current document status
     * @param toStatus   requested target status
     * @return the rule for the transition; never null
     */
    public static Rule evaluate(String fromStatus, String toStatus) {
        if (fromStatus == null || toStatus == null
                || !KNOWN_STATUSES.contains(fromStatus)
                || !KNOWN_STATUSES.contains(toStatus)) {
            return FORBIDDEN;
        }
        return TRANSITIONS.getOrDefault(fromStatus + "->" + toStatus, FORBIDDEN);
    }
}
