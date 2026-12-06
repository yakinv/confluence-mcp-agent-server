package org.example.config;

import java.time.Duration;
import java.util.function.Function;

/**
 * Runtime configuration for the MCP Elicitation infrastructure (Phase 1.5).
 *
 * <p>Two settings, both optional environment variables with validated
 * defaults:
 *
 * <ul>
 *   <li>{@code CONFLUENCE_ELICITATION_TIMEOUT_SECONDS} (default 120) — the
 *       global SDK {@code requestTimeout} applied at server build time. It
 *       bounds the wait for the client's answer to the elicitation request.
 *       Elicitation is currently the only outgoing server→client JSON-RPC
 *       request; if more appear, this timeout will cover them as well.</li>
 *   <li>{@code CONFLUENCE_ELICITATION_MAX_CONCURRENT} (default 3) — the
 *       permit count of the single shared {@link java.util.concurrent.Semaphore}
 *       limiting simultaneously pending confirmations.</li>
 * </ul>
 *
 * <p>Validation is fail-fast: an invalid value throws
 * {@link IllegalArgumentException} at startup instead of silently falling
 * back to the default.
 *
 * @param requestTimeout maximum time to wait for the client's elicitation answer
 * @param maxConcurrent  maximum number of simultaneously pending confirmations
 */
public record ElicitationConfig(Duration requestTimeout, int maxConcurrent) {

    public static final int DEFAULT_TIMEOUT_SECONDS = 120;
    public static final int DEFAULT_MAX_CONCURRENT = 3;

    /**
     * Bounds are a guard against misconfiguration, not a business limit:
     * a confirmation dialog waiting less than a second or more than an hour
     * is not a real use case. The maxConcurrent upper bound limits potential
     * thread consumption, but is not a guarantee of matching the
     * boundedElastic pool size (which depends on Reactor configuration and
     * the number of available processors).
     */
    public static final int MIN_TIMEOUT_SECONDS = 1;
    public static final int MAX_TIMEOUT_SECONDS = 3600;
    public static final int MIN_MAX_CONCURRENT = 1;
    public static final int MAX_MAX_CONCURRENT = 100;

    public ElicitationConfig {
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("Elicitation request timeout must be positive");
        }
        if (maxConcurrent < MIN_MAX_CONCURRENT || maxConcurrent > MAX_MAX_CONCURRENT) {
            throw new IllegalArgumentException("Elicitation max concurrent must be between "
                    + MIN_MAX_CONCURRENT + " and " + MAX_MAX_CONCURRENT);
        }
    }

    /** Reads and validates the configuration from the process environment. */
    public static ElicitationConfig fromEnvironment() {
        return fromEnvironment(System::getenv);
    }

    static ElicitationConfig fromEnvironment(Function<String, String> env) {
        return new ElicitationConfig(
                Duration.ofSeconds(parseTimeoutSeconds(env.apply("CONFLUENCE_ELICITATION_TIMEOUT_SECONDS"))),
                parseMaxConcurrent(env.apply("CONFLUENCE_ELICITATION_MAX_CONCURRENT")));
    }

    static int parseTimeoutSeconds(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        int value = parsePositiveInt("CONFLUENCE_ELICITATION_TIMEOUT_SECONDS", raw);
        if (value < MIN_TIMEOUT_SECONDS || value > MAX_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException("CONFLUENCE_ELICITATION_TIMEOUT_SECONDS must be between "
                    + MIN_TIMEOUT_SECONDS + " and " + MAX_TIMEOUT_SECONDS);
        }
        return value;
    }

    static int parseMaxConcurrent(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_MAX_CONCURRENT;
        }
        int value = parsePositiveInt("CONFLUENCE_ELICITATION_MAX_CONCURRENT", raw);
        if (value < MIN_MAX_CONCURRENT || value > MAX_MAX_CONCURRENT) {
            throw new IllegalArgumentException("CONFLUENCE_ELICITATION_MAX_CONCURRENT must be between "
                    + MIN_MAX_CONCURRENT + " and " + MAX_MAX_CONCURRENT);
        }
        return value;
    }

    private static int parsePositiveInt(String name, String raw) {
        int value;
        try {
            value = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be an integer", e);
        }
        if (value < 1) {
            throw new IllegalArgumentException(name + " must be greater than zero");
        }
        return value;
    }
}
