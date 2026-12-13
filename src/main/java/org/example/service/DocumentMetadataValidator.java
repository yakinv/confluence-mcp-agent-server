package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shared validator for the {@code ai-document} Content Property contract (v1).
 *
 * <p>Both {@link DocumentCreationService} and {@link DocumentStatusService} use this
 * class so that the validation rules are defined in exactly one place.
 */
public final class DocumentMetadataValidator {

    static final Pattern TEMPLATE_TYPE = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    static final Set<String> KNOWN_STATUSES = Set.of("draft", "review", "approved", "published", "rejected");
    private static final Pattern CANONICAL_UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private DocumentMetadataValidator() { }

    /**
     * Validates the full {@code ai-document} v1 contract.
     *
     * @throws IOException if any required field is missing, has the wrong type,
     *                     or carries an invalid value
     */
    public static void validate(JsonNode metadata) throws IOException {
        if (metadata == null || !metadata.isObject()) {
            throw new IOException("Invalid document metadata: must be a JSON object");
        }

        int schemaVersionValue = requireIntInRange(metadata.get("schemaVersion"), "schemaVersion");
        if (schemaVersionValue != 1) {
            throw new IOException("Invalid document metadata: unsupported schemaVersion value: "
                    + metadata.get("schemaVersion").asText());
        }

        JsonNode documentType = metadata.get("documentType");
        if (documentType == null || !documentType.isTextual() || documentType.asText().isEmpty()) {
            throw new IOException("Invalid document metadata: documentType is missing, not a string or empty");
        }
        if (!TEMPLATE_TYPE.matcher(documentType.asText()).matches()) {
            throw new IOException("Invalid document metadata: documentType must match pattern [a-z0-9]+(?:-[a-z0-9]+)*");
        }

        JsonNode status = metadata.get("status");
        if (status == null) {
            throw new IOException("Invalid document metadata: status is missing");
        }
        if (!status.isTextual()) {
            throw new IOException("Invalid document metadata: status must be a string");
        }
        if ("archived".equals(status.asText())) {
            throw new IOException("Invalid document metadata: status 'archived' is not supported");
        }
        if (!KNOWN_STATUSES.contains(status.asText())) {
            throw new IOException("Invalid document metadata: status '" + status.asText() + "' is not supported");
        }

        if ("approved".equals(status.asText()) || "published".equals(status.asText())) {
            int approvedPageVersionValue = requireIntInRange(metadata.get("approvedPageVersion"), "approvedPageVersion");
            if (approvedPageVersionValue < 1) {
                throw new IOException("Invalid document metadata: approvedPageVersion must be positive");
            }
            JsonNode approvedAt = metadata.get("approvedAt");
            if (approvedAt == null || !approvedAt.isTextual()) {
                throw new IOException("Invalid document metadata: approvedAt is missing or not a string");
            }
            requireValidInstant(approvedAt.asText(), "approvedAt");

            if ("published".equals(status.asText())) {
                JsonNode publishedAt = metadata.get("publishedAt");
                if (publishedAt == null || !publishedAt.isTextual()) {
                    throw new IOException("Invalid document metadata: publishedAt is missing or not a string");
                }
                requireValidInstant(publishedAt.asText(), "publishedAt");
            }
        }

        JsonNode templatePageId = metadata.get("templatePageId");
        if (templatePageId == null || !templatePageId.isTextual() || templatePageId.asText().isEmpty()) {
            throw new IOException("Invalid document metadata: templatePageId is missing, not a string or empty");
        }
        if (!templatePageId.asText().matches("\\d+")) {
            throw new IOException("Invalid document metadata: templatePageId must contain only digits");
        }

        int templatePageVersionValue = requireIntInRange(metadata.get("templatePageVersion"), "templatePageVersion");
        if (templatePageVersionValue < 1) {
            throw new IOException("Invalid document metadata: templatePageVersion must be positive");
        }

        int currentPageVersionValue = requireIntInRange(metadata.get("currentPageVersion"), "currentPageVersion");
        if (currentPageVersionValue < 1) {
            throw new IOException("Invalid document metadata: currentPageVersion must be positive");
        }

        JsonNode createdAt = metadata.get("createdAt");
        if (createdAt == null || !createdAt.isTextual()) {
            throw new IOException("Invalid document metadata: createdAt is missing or not a string");
        }
        requireValidInstant(createdAt.asText(), "createdAt");

        JsonNode updatedAt = metadata.get("updatedAt");
        if (updatedAt == null || !updatedAt.isTextual()) {
            throw new IOException("Invalid document metadata: updatedAt is missing or not a string");
        }
        requireValidInstant(updatedAt.asText(), "updatedAt");

        JsonNode pendingStatusEvent = metadata.get("pendingStatusEvent");
        if (pendingStatusEvent != null) {
            validatePendingStatusEvent(pendingStatusEvent);
        }

        JsonNode pendingPublication = metadata.get("pendingPublication");
        if (pendingPublication != null) {
            validatePendingPublication(pendingPublication);
        }

        JsonNode pendingUpdate = metadata.get("pendingUpdate");
        if (pendingUpdate != null) {
            validatePendingUpdate(pendingUpdate);
        }
    }

    private static int requireIntInRange(JsonNode node, String field) throws IOException {
        if (node == null) {
            throw new IOException("Invalid document metadata: " + field + " is missing");
        }
        if (!node.isIntegralNumber() || node.isFloatingPointNumber()) {
            throw new IOException("Invalid document metadata: " + field + " must be an integer");
        }
        if (!node.canConvertToInt()) {
            throw new IOException("Invalid document metadata: " + field
                    + " does not fit in a 32-bit signed integer");
        }
        return node.intValue();
    }

    private static void requireValidInstant(String value, String field) throws IOException {
        try {
            Instant.parse(value);
        } catch (Exception e) {
            throw new IOException("Invalid document metadata: " + field + " is not a valid ISO-8601 date", e);
        }
    }

    private static void validatePendingStatusEvent(JsonNode event) throws IOException {
        if (!event.isObject()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent must be a JSON object");
        }

        JsonNode eventId = event.get("eventId");
        if (eventId == null || !eventId.isTextual() || !CANONICAL_UUID.matcher(eventId.textValue()).matches()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.eventId must be a UUID string");
        }

        JsonNode timestamp = event.get("timestamp");
        if (timestamp == null || !timestamp.isTextual()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.timestamp must be an ISO-8601 date string");
        }
        requireValidInstant(timestamp.textValue(), "pendingStatusEvent.timestamp");

        JsonNode fromStatus = event.get("fromStatus");
        if (fromStatus != null && !fromStatus.isNull()
                && (!fromStatus.isTextual() || !KNOWN_STATUSES.contains(fromStatus.textValue()))) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.fromStatus must be a known status or null");
        }

        JsonNode toStatus = event.get("toStatus");
        if (toStatus == null || !toStatus.isTextual() || !KNOWN_STATUSES.contains(toStatus.textValue())) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.toStatus must be a known status");
        }

        JsonNode actorType = event.get("actorType");
        if (actorType == null || !actorType.isTextual()
                || (!"ai".equals(actorType.textValue()) && !"user-confirmed".equals(actorType.textValue()))) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.actorType must be 'ai' or 'user-confirmed'");
        }

        int versionValue = requireIntInRange(event.get("pageVersion"), "pendingStatusEvent.pageVersion");
        if (versionValue < 1) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.pageVersion must be positive");
        }

        JsonNode actorId = event.get("actorId");
        if (actorId != null && !actorId.isNull() && !actorId.isTextual()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.actorId must be a string when present");
        }

        JsonNode reason = event.get("reason");
        if (reason != null && !reason.isNull() && !reason.isTextual()) {
            throw new IOException("Invalid document metadata: pendingStatusEvent.reason must be a string when present");
        }
    }


    private static void validatePendingUpdate(JsonNode update) throws IOException {
        if (!update.isObject()) throw new IOException("Invalid document metadata: pendingUpdate must be a JSON object");
        JsonNode operationId = update.get("operationId");
        JsonNode eventId = update.get("eventId");
        if (operationId == null || !operationId.isTextual() || operationId.asText().isBlank())
            throw new IOException("Invalid document metadata: pendingUpdate.operationId must be non-empty text");
        if (eventId == null || !eventId.isTextual() || !CANONICAL_UUID.matcher(eventId.asText()).matches())
            throw new IOException("Invalid document metadata: pendingUpdate.eventId must be a UUID string");
        JsonNode updateId = update.get("updateId");
        if (updateId == null || !updateId.isTextual() || !CANONICAL_UUID.matcher(updateId.asText()).matches())
            throw new IOException("Invalid document metadata: pendingUpdate.updateId must be a UUID string");
        JsonNode sourceVersion = update.get("sourcePageVersion");
        if (sourceVersion == null || !sourceVersion.isIntegralNumber() || !sourceVersion.canConvertToInt()
                || sourceVersion.intValue() < 1)
            throw new IOException("Invalid document metadata: pendingUpdate.sourcePageVersion must be a positive integer");
        JsonNode workingPageId = update.get("workingPageId");
        if (workingPageId == null || !workingPageId.isTextual() || !workingPageId.asText().matches("\\d+"))
            throw new IOException("Invalid document metadata: pendingUpdate.workingPageId must contain digits only");
        JsonNode startedAt = update.get("startedAt");
        if (startedAt == null || !startedAt.isTextual())
            throw new IOException("Invalid document metadata: pendingUpdate.startedAt must be an ISO-8601 string");
        requireValidInstant(startedAt.asText(), "pendingUpdate.startedAt");
    }

    private static void validatePendingPublication(JsonNode publication) throws IOException {
        if (!publication.isObject()) {
            throw new IOException("Invalid document metadata: pendingPublication must be a JSON object");
        }

        JsonNode operationId = publication.get("operationId");
        if (operationId == null || !operationId.isTextual() || operationId.textValue().isBlank()) {
            throw new IOException("Invalid document metadata: pendingPublication.operationId must be a non-empty string");
        }
    }
}
