package org.example.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link StatusTransitionPolicy} (design 13.1 test 1):
 * the full 5×5 status matrix — allowedness, reason requirement,
 * confirmation requirement and actor type.
 */
class StatusTransitionPolicyTest {

    private static final String[] STATUSES = {"draft", "review", "approved", "published", "rejected"};

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            // Allowed transitions (design section 6).
            "draft,review,ALLOWED,false,ai",
            "review,draft,REQUIRES_CONFIRMATION,true,user-confirmed",
            "review,approved,REQUIRES_CONFIRMATION,false,user-confirmed",
            "draft,rejected,REQUIRES_CONFIRMATION,true,user-confirmed",
            "review,rejected,REQUIRES_CONFIRMATION,true,user-confirmed",
            // Forbidden: same status.
            "draft,draft,FORBIDDEN,false,",
            "review,review,FORBIDDEN,false,",
            "approved,approved,FORBIDDEN,false,",
            "published,published,FORBIDDEN,false,",
            "rejected,rejected,FORBIDDEN,false,",
            // Forbidden: into approved from draft, into draft from approved/rejected.
            "draft,approved,FORBIDDEN,false,",
            "approved,draft,FORBIDDEN,false,",
            "rejected,draft,FORBIDDEN,false,",
            // Forbidden: anything into or out of published.
            "draft,published,FORBIDDEN,false,",
            "review,published,FORBIDDEN,false,",
            "approved,published,FORBIDDEN,false,",
            "published,draft,FORBIDDEN,false,",
            "published,review,FORBIDDEN,false,",
            "published,approved,FORBIDDEN,false,",
            "published,rejected,FORBIDDEN,false,",
            // Forbidden: out of approved and rejected (terminal/locked).
            "approved,review,FORBIDDEN,false,",
            "approved,rejected,FORBIDDEN,false,",
            "rejected,review,FORBIDDEN,false,",
            "rejected,approved,FORBIDDEN,false,",
            "rejected,rejected,FORBIDDEN,false,"
    })
    void evaluatesEveryTransition(String from, String to, String expectedDecision,
                                  boolean expectedReasonRequired, String expectedActorType) {
        StatusTransitionPolicy.Rule rule = StatusTransitionPolicy.evaluate(from, to);

        assertEquals(valueOfDecision(expectedDecision), rule.decision(),
                from + " -> " + to);
        assertEquals(expectedReasonRequired, rule.reasonRequired(), from + " -> " + to);
        assertEquals(expectedActorType, rule.actorType(), from + " -> " + to);
        assertEquals(rule.decision() != StatusTransitionPolicy.Decision.FORBIDDEN, rule.isAllowed(),
                from + " -> " + to);
        assertEquals(rule.decision() == StatusTransitionPolicy.Decision.REQUIRES_CONFIRMATION,
                rule.requiresConfirmation(), from + " -> " + to);
    }

    @Test
    void publishedIsUnreachableThroughUpdateDocumentStatus() {
        for (String from : STATUSES) {
            StatusTransitionPolicy.Rule rule = StatusTransitionPolicy.evaluate(from, "published");
            assertEquals(StatusTransitionPolicy.Decision.FORBIDDEN, rule.decision(),
                    from + " -> published must be forbidden");
        }
    }

    @Test
    void unknownAndNullStatusesAreForbidden() {
        assertEquals(StatusTransitionPolicy.Decision.FORBIDDEN,
                StatusTransitionPolicy.evaluate(null, "review").decision());
        assertEquals(StatusTransitionPolicy.Decision.FORBIDDEN,
                StatusTransitionPolicy.evaluate("draft", null).decision());
        assertEquals(StatusTransitionPolicy.Decision.FORBIDDEN,
                StatusTransitionPolicy.evaluate("bogus", "review").decision());
        assertEquals(StatusTransitionPolicy.Decision.FORBIDDEN,
                StatusTransitionPolicy.evaluate("draft", "bogus").decision());
    }

    @Test
    void knownStatusesAreExactlyTheFiveLifecycleStatuses() {
        assertEquals(5, StatusTransitionPolicy.KNOWN_STATUSES.size());
        for (String status : STATUSES) {
            assertTrue(StatusTransitionPolicy.KNOWN_STATUSES.contains(status));
        }
    }

    private static StatusTransitionPolicy.Decision valueOfDecision(String name) {
        return StatusTransitionPolicy.Decision.valueOf(name);
    }
}
