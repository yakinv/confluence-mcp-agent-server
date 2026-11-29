package org.example.confirmation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfirmationModelsTest {

    // --- ConfirmationOutcome ---

    @Test
    void outcomeHasExactlySevenValues() {
        assertArrayEquals(new ConfirmationOutcome[]{
                ConfirmationOutcome.CONFIRMED,
                ConfirmationOutcome.DECLINED_BY_USER,
                ConfirmationOutcome.CANCELLED_BY_USER,
                ConfirmationOutcome.CONFIRMATION_INCOMPLETE,
                ConfirmationOutcome.CONFIRMATION_UNAVAILABLE,
                ConfirmationOutcome.CONFIRMATION_FAILED,
                ConfirmationOutcome.CONFIRMATION_TIMEOUT
        }, ConfirmationOutcome.values());
    }

    // --- ConfirmationField ---

    @Test
    void fieldCopiesOptionsDefensively() {
        List<String> options = new ArrayList<>(List.of("confirm", "decline"));
        ConfirmationField field = new ConfirmationField("decision", "Подтвердить?", "string", true, options);

        options.add("tampered");
        assertEquals(List.of("confirm", "decline"), field.options());
        assertThrows(UnsupportedOperationException.class, () -> field.options().add("x"));
    }

    @Test
    void fieldAllowsNullOptions() {
        ConfirmationField field = new ConfirmationField("agree", "Согласен?", "boolean", true, null);
        assertNull(field.options());
    }

    @Test
    void fieldRejectsBlankNameLabelOrType() {
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationField("", "l", "string", true, null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationField("n", " ", "string", true, null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationField("n", "l", null, true, null));
    }

    // --- ConfirmationRequest ---

    private ConfirmationRequest request(List<String> consequences, List<ConfirmationField> fields) {
        return new ConfirmationRequest(
                "update_document_status", "123", "Тестовая страница", "SPACE",
                "review", "approved", "reason", 5, null, consequences, fields);
    }

    @Test
    void requestCopiesCollectionsDefensively() {
        List<String> consequences = new ArrayList<>(List.of("версия будет зафиксирована"));
        List<ConfirmationField> fields = new ArrayList<>(List.of(
                new ConfirmationField("decision", "Подтвердить?", "string", true, List.of("confirm", "decline"))));

        ConfirmationRequest request = request(consequences, fields);

        consequences.add("tampered");
        fields.add(new ConfirmationField("x", "x", "string", false, null));
        assertEquals(1, request.consequences().size());
        assertEquals(1, request.fields().size());
        assertThrows(UnsupportedOperationException.class, () -> request.consequences().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> request.fields().add(null));
    }

    @Test
    void requestDefaultsNullCollectionsToEmpty() {
        ConfirmationRequest request = request(null, null);
        assertEquals(List.of(), request.consequences());
        assertEquals(List.of(), request.fields());
    }

    @Test
    void requestAllowsNullReasonAndVersion() {
        ConfirmationRequest request = new ConfirmationRequest(
                "publish_document", "123", "Страница", "SPACE",
                "approved", "published", null, null, null, null, null);
        assertNull(request.reason());
        assertNull(request.pageVersion());
        assertNull(request.publicationTarget());
    }

    @Test
    void requestRejectsBlankRequiredValuesAndBadVersion() {
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationRequest(
                " ", "123", "t", "s", "a", "b", null, 1, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationRequest(
                "op", " ", "t", "s", "a", "b", null, 1, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationRequest(
                "op", "123", " ", "s", "a", "b", null, 1, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationRequest(
                "op", "123", "t", " ", "a", "b", null, 1, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationRequest(
                "op", "123", "t", "s", "a", "b", null, 0, null, null, null));
    }

    // --- PublicationTarget ---

    @Test
    void publicationTargetHoldsSpaceAndParentPage() {
        PublicationTarget target = new PublicationTarget("PUB", "456");
        assertEquals("PUB", target.spaceKey());
        assertEquals("456", target.parentPageId());
    }

    @Test
    void publicationTargetRejectsBlankComponents() {
        assertThrows(IllegalArgumentException.class, () -> new PublicationTarget(" ", "456"));
        assertThrows(IllegalArgumentException.class, () -> new PublicationTarget("PUB", " "));
        assertThrows(IllegalArgumentException.class, () -> new PublicationTarget(null, "456"));
        assertThrows(IllegalArgumentException.class, () -> new PublicationTarget("PUB", null));
    }

    @Test
    void requestCarriesPublicationTarget() {
        PublicationTarget target = new PublicationTarget("PUB", "456");
        ConfirmationRequest request = new ConfirmationRequest(
                "publish_document", "123", "Страница", "SPACE",
                "approved", "published", null, 5, target, null, null);
        assertEquals(target, request.publicationTarget());
    }

    // --- ConfirmationResult ---

    @Test
    void ofOutcomeWorksForSixNonConfirmedOutcomes() {
        for (ConfirmationOutcome outcome : ConfirmationOutcome.values()) {
            if (outcome == ConfirmationOutcome.CONFIRMED) {
                continue;
            }
            ConfirmationResult result = ConfirmationResult.of(outcome);
            assertEquals(outcome, result.outcome());
            assertFalse(result.isConfirmed());
            assertEquals(Map.of(), result.content(), "content must be empty for " + outcome);
            assertNull(result.rawAction());
            assertNull(result.rawContent());
        }
    }

    @Test
    void ofOutcomeRejectsConfirmedWithoutPayload() {
        assertThrows(IllegalArgumentException.class,
                () -> ConfirmationResult.of(ConfirmationOutcome.CONFIRMED));
    }

    // --- CONFIRMED invariant: negative tests ---

    @Test
    void confirmedRejectsNullRawAction() {
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, Map.of("decision", "confirm"), null, null));
    }

    @Test
    void confirmedRejectsWrongRawAction() {
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, Map.of("decision", "confirm"), "decline", null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, Map.of("decision", "confirm"), "cancel", null));
    }

    @Test
    void confirmedRejectsNullContent() {
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, null, "accept", null));
    }

    @Test
    void confirmedRejectsEmptyContent() {
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, Map.of(), "accept", null));
    }

    @Test
    void confirmedRejectsWrongDecision() {
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, Map.of("decision", "decline"), "accept", null));
        assertThrows(IllegalArgumentException.class, () -> new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, Map.of("decision", "other"), "accept", null));
    }

    @Test
    void confirmedRejectsViaFactoryWithoutAccept() {
        assertThrows(IllegalArgumentException.class, () -> ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "decline", Map.of("decision", "confirm")));
    }

    @Test
    void confirmedRejectsViaFactoryWithoutConfirmDecision() {
        assertThrows(IllegalArgumentException.class, () -> ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "decline")));
    }

    @Test
    void confirmedAcceptsValidPayload() {
        ConfirmationResult result = ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));
        assertTrue(result.isConfirmed());
        assertEquals(Map.of("decision", "confirm"), result.content());
        assertEquals("accept", result.rawAction());
    }

    @Test
    void confirmedAcceptsValidPayloadViaConstructor() {
        ConfirmationResult result = new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, Map.of("decision", "confirm"), "accept", Map.of("decision", "confirm"));
        assertTrue(result.isConfirmed());
        assertEquals(Map.of("decision", "confirm"), result.content());
    }

    @Test
    void ofOutcomeWithRawPayloadKeepsDiagnostics() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("decision", "confirm");

        ConfirmationResult confirmed = ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", raw);
        assertTrue(confirmed.isConfirmed());
        assertEquals(Map.of("decision", "confirm"), confirmed.content());
        assertEquals("accept", confirmed.rawAction());
        assertEquals(Map.of("decision", "confirm"), confirmed.rawContent());

        ConfirmationResult declined = ConfirmationResult.of(
                ConfirmationOutcome.DECLINED_BY_USER, "decline", raw);
        assertEquals(Map.of(), declined.content(), "content must be empty for DECLINED_BY_USER");
        assertEquals("decline", declined.rawAction());
        assertEquals(Map.of("decision", "confirm"), declined.rawContent());
    }

    @Test
    void resultCopiesMapsDefensively() {
        Map<String, Object> content = new HashMap<>();
        content.put("decision", "confirm");
        Map<String, Object> raw = new HashMap<>(content);

        ConfirmationResult result = new ConfirmationResult(
                ConfirmationOutcome.CONFIRMED, content, "accept", raw);

        content.put("tampered", true);
        raw.put("tampered", true);
        assertEquals(Map.of("decision", "confirm"), result.content());
        assertEquals(Map.of("decision", "confirm"), result.rawContent());
        assertThrows(UnsupportedOperationException.class, () -> result.content().put("x", 1));
        assertThrows(UnsupportedOperationException.class, () -> result.rawContent().put("x", 1));
    }

    @Test
    void resultRejectsNullOutcome() {
        assertThrows(IllegalArgumentException.class, () -> ConfirmationResult.of(null));
        assertThrows(IllegalArgumentException.class,
                () -> new ConfirmationResult(null, Map.of(), null, null));
    }

    @Test
    void resultAllowsNullRawContent() {
        ConfirmationResult result = ConfirmationResult.of(
                ConfirmationOutcome.CANCELLED_BY_USER, "cancel", null);
        assertNull(result.rawContent());
        assertEquals(Map.of(), result.content());
    }

    // --- UserConfirmationProvider contract ---

    @Test
    void providerContractIsImplementedByStub() {
        UserConfirmationProvider provider = request -> ConfirmationResult.of(
                ConfirmationOutcome.CONFIRMED, "accept", Map.of("decision", "confirm"));

        ConfirmationResult result = provider.confirm(new ConfirmationRequest(
                "update_document_status", "123", "t", "s", "review", "approved", null, 1, null, null, null));
        assertTrue(result.isConfirmed());
    }
}
