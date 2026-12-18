package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Validates the ai-document-status-history v1 property before it is read or mutated. */
public final class StatusHistoryValidator {

    private static final Set<String> ACTOR_TYPES = Set.of("ai", "user-confirmed");
    // Old values remain readable in append-only audit history; current ai-document
    // metadata itself accepts only draft/published.
    private static final Set<String> HISTORICAL_STATUSES = Set.of(
            "draft", "review", "approved", "published", "rejected");

    private StatusHistoryValidator() { }

    /**
     * Validates the history envelope and every event. If the history is non-empty,
     * its final event must describe the document's current status.
     */
    public static void validate(JsonNode history, String currentStatus) throws IOException {
        if (history == null || !history.isObject()) {
            throw new IOException("Invalid status history: value must be a JSON object");
        }
        JsonNode schemaVersion = history.get("schemaVersion");
        if (schemaVersion == null || !schemaVersion.isIntegralNumber()
                || !schemaVersion.canConvertToInt() || schemaVersion.intValue() != 1) {
            throw new IOException("Invalid status history: schemaVersion must be integer 1");
        }
        JsonNode events = history.get("events");
        if (events == null || !events.isArray()) {
            throw new IOException("Invalid status history: events must be an array");
        }

        Set<String> eventIds = new HashSet<>();
        for (int i = 0; i < events.size(); i++) {
            JsonNode event = events.get(i);
            if (event == null || !event.isObject()) {
                throw new IOException("Invalid status history: event at index " + i + " must be an object");
            }
            String eventId = requiredText(event, "eventId", i);
            try {
                UUID parsed = UUID.fromString(eventId);
                if (!parsed.toString().equals(eventId)) {
                    throw new IllegalArgumentException("non-canonical UUID");
                }
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid status history: eventId at index " + i + " must be a canonical UUID", e);
            }
            if (!eventIds.add(eventId)) {
                throw new IOException("Invalid status history: duplicate eventId '" + eventId + "'");
            }

            String timestamp = requiredText(event, "timestamp", i);
            try {
                Instant.parse(timestamp);
            } catch (RuntimeException e) {
                throw new IOException("Invalid status history: timestamp at index " + i + " is invalid", e);
            }

            JsonNode fromStatus = event.get("fromStatus");
            if (fromStatus != null && !fromStatus.isNull()
                    && (!fromStatus.isTextual() || !HISTORICAL_STATUSES.contains(fromStatus.textValue()))) {
                throw new IOException("Invalid status history: fromStatus at index " + i + " is invalid");
            }
            String toStatus = requiredText(event, "toStatus", i);
            if (!HISTORICAL_STATUSES.contains(toStatus)) {
                throw new IOException("Invalid status history: toStatus at index " + i + " is unknown");
            }
            String actorType = requiredText(event, "actorType", i);
            if (!ACTOR_TYPES.contains(actorType)) {
                throw new IOException("Invalid status history: actorType at index " + i + " is invalid");
            }
            JsonNode pageVersion = event.get("pageVersion");
            if (pageVersion == null || !pageVersion.isIntegralNumber()
                    || !pageVersion.canConvertToInt() || pageVersion.intValue() < 1) {
                throw new IOException("Invalid status history: pageVersion at index " + i + " must be a positive integer");
            }
            JsonNode reason = event.get("reason");
            if (reason != null && !reason.isNull() && !reason.isTextual()) {
                throw new IOException("Invalid status history: reason at index " + i + " must be a string when present");
            }
            JsonNode actorId = event.get("actorId");
            if (actorId != null && !actorId.isNull() && !actorId.isTextual()) {
                throw new IOException("Invalid status history: actorId at index " + i + " must be a string when present");
            }
        }

        if (!events.isEmpty()) {
            String lastStatus = events.get(events.size() - 1).path("toStatus").asText();
            if (!lastStatus.equals(currentStatus)) {
                throw new IOException("Invalid status history: last event toStatus '" + lastStatus
                        + "' does not match current document status '" + currentStatus + "'");
            }
        }
    }

    private static String requiredText(JsonNode event, String field, int index) throws IOException {
        JsonNode value = event.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IOException("Invalid status history: " + field + " at index " + index + " must be non-empty text");
        }
        return value.textValue();
    }
}
