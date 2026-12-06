package org.example.confirmation;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;

/**
 * {@link UserConfirmationProvider} implementation over {@link ElicitationTransport}.
 *
 * <p>Order of operations: capability check → elicitation call → result
 * mapping. The provider never throws: a missing capability becomes
 * {@code CONFIRMATION_UNAVAILABLE} (the transport is not called), an SDK
 * request timeout ({@link ElicitationTimeoutException}) becomes
 * {@code CONFIRMATION_TIMEOUT}, and any other transport exception becomes
 * {@code CONFIRMATION_FAILED}.
 *
 * <p>Timeout recognition is by exception type only: the transport seam
 * normalizes the SDK's timeout into {@link ElicitationTimeoutException}, and
 * this provider maps that type to {@code CONFIRMATION_TIMEOUT}. No exception
 * message is ever inspected.
 *
 * <p>Concurrency (design section 7.3): a single shared
 * {@link Semaphore} limits the number of simultaneously pending
 * confirmations. The provider uses a non-blocking {@code tryAcquire()};
 * when no permit is available it immediately returns
 * {@code CONFIRMATION_UNAVAILABLE} without queueing. The permit is released
 * in {@code finally}, so it is returned on success, failure and timeout.
 * The semaphore is created once at server startup and passed to every
 * provider instance; a provider never creates its own.
 */
public final class ElicitationConfirmationProvider implements UserConfirmationProvider {

    private static final Map<String, Object> DECISION_PROPERTY = Map.of(
            "type", "string",
            "enum", List.of("confirm", "decline"),
            "title", "Подтвердить операцию?");

    private static final Map<String, Object> DECISION_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of("decision", DECISION_PROPERTY),
            "required", List.of("decision"));

    private final ElicitationTransport transport;
    private final Semaphore semaphore;

    public ElicitationConfirmationProvider(ElicitationTransport transport, Semaphore semaphore) {
        if (transport == null) {
            throw new IllegalArgumentException("Transport must not be null");
        }
        if (semaphore == null) {
            throw new IllegalArgumentException("Semaphore must not be null");
        }
        this.transport = transport;
        this.semaphore = semaphore;
    }

    @Override
    public ConfirmationResult confirm(ConfirmationRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Request must not be null");
        }
        if (!transport.supportsFormElicitation()) {
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);
        }
        if (!semaphore.tryAcquire()) {
            // Limit exhausted: immediate fail-closed rejection, no queueing.
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);
        }
        try {
            McpSchema.ElicitResult result = transport.createElicitation(buildElicitation(request));
            return mapResult(result);
        } catch (ElicitationTimeoutException e) {
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_TIMEOUT);
        } catch (Exception e) {
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_FAILED);
        } finally {
            semaphore.release();
        }
    }

    private McpSchema.ElicitFormRequest buildElicitation(ConfirmationRequest request) {
        return new McpSchema.ElicitFormRequest(buildMessage(request), DECISION_SCHEMA, null);
    }

    /**
     * Human-readable description of the operation (design section 5.3):
     * page ID and title, space, from→to status, actual page version,
     * reason, publication target and consequences.
     */
    private String buildMessage(ConfirmationRequest request) {
        StringBuilder message = new StringBuilder();
        message.append("Подтверждение операции: ").append(request.operationType()).append('\n');
        message.append("Страница: ").append(request.pageTitle())
                .append(" (ID: ").append(request.pageId())
                .append(", пространство: ").append(request.spaceKey()).append(")\n");
        message.append("Статус: ")
                .append(orDash(request.fromStatus()))
                .append(" → ")
                .append(orDash(request.toStatus())).append('\n');
        if (request.pageVersion() != null) {
            message.append("Версия страницы: ").append(request.pageVersion()).append('\n');
        }
        if (request.reason() != null && !request.reason().isBlank()) {
            message.append("Причина: ").append(request.reason()).append('\n');
        }
        if (request.publicationTarget() != null) {
            message.append("Цель публикации: пространство ")
                    .append(request.publicationTarget().spaceKey())
                    .append(", родительская страница ")
                    .append(request.publicationTarget().parentPageId()).append('\n');
        }
        if (!request.consequences().isEmpty()) {
            message.append("Последствия:\n");
            for (String consequence : request.consequences()) {
                message.append("  - ").append(consequence).append('\n');
            }
        }
        return message.toString();
    }

    private static String orDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    /**
     * Maps a received elicitation result to the canonical outcome
     * (design section 5.2). Only {@code ACCEPT + decision=confirm} yields
     * {@code CONFIRMED}; every other outcome carries an empty content map.
     */
    private ConfirmationResult mapResult(McpSchema.ElicitResult result) {
        if (result == null || result.action() == null) {
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_INCOMPLETE);
        }
        String rawAction = result.action().name().toLowerCase(Locale.ROOT);
        Map<String, Object> rawContent = result.content();
        switch (result.action()) {
            case ACCEPT -> {
                Object decision = rawContent == null ? null : rawContent.get("decision");
                if ("confirm".equals(decision)) {
                    return ConfirmationResult.of(ConfirmationOutcome.CONFIRMED, rawAction, rawContent);
                }
                if ("decline".equals(decision)) {
                    return ConfirmationResult.of(ConfirmationOutcome.DECLINED_BY_USER, rawAction, rawContent);
                }
                return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_INCOMPLETE, rawAction, rawContent);
            }
            case DECLINE -> {
                return ConfirmationResult.of(ConfirmationOutcome.DECLINED_BY_USER, rawAction, rawContent);
            }
            case CANCEL -> {
                return ConfirmationResult.of(ConfirmationOutcome.CANCELLED_BY_USER, rawAction, rawContent);
            }
        }
        throw new IllegalStateException("Unreachable: unknown elicitation action " + result.action());
    }
}
