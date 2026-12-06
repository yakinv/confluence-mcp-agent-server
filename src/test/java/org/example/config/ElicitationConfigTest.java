package org.example.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies fail-fast validation of the Elicitation configuration
 * (Phase 1.5): defaults, valid user values, and rejection of zero, negative,
 * non-numeric, overflowing and out-of-range values.
 *
 * <p>The environment is injected as a lookup function, so no real environment
 * variable is ever set or read.
 */
class ElicitationConfigTest {

    private static final String TIMEOUT = "CONFLUENCE_ELICITATION_TIMEOUT_SECONDS";
    private static final String MAX_CONCURRENT = "CONFLUENCE_ELICITATION_MAX_CONCURRENT";

    private static ElicitationConfig config(Map<String, String> env) {
        return ElicitationConfig.fromEnvironment(env::get);
    }

    // --- defaults ---

    @Test
    void defaultsWhenEnvironmentIsAbsent() {
        ElicitationConfig config = config(new HashMap<>());

        assertEquals(Duration.ofSeconds(120), config.requestTimeout());
        assertEquals(3, config.maxConcurrent());
    }

    @Test
    void defaultsWhenValuesAreBlank() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, "   ");
        env.put(MAX_CONCURRENT, "");

        ElicitationConfig config = config(env);

        assertEquals(Duration.ofSeconds(120), config.requestTimeout());
        assertEquals(3, config.maxConcurrent());
    }

    // --- valid user values ---

    @Test
    void validUserValuesAreApplied() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, "30");
        env.put(MAX_CONCURRENT, "5");

        ElicitationConfig config = config(env);

        assertEquals(Duration.ofSeconds(30), config.requestTimeout());
        assertEquals(5, config.maxConcurrent());
    }

    @Test
    void boundaryValuesAreAccepted() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, String.valueOf(ElicitationConfig.MIN_TIMEOUT_SECONDS));
        env.put(MAX_CONCURRENT, String.valueOf(ElicitationConfig.MIN_MAX_CONCURRENT));
        assertEquals(Duration.ofSeconds(1), config(env).requestTimeout());
        assertEquals(1, config(env).maxConcurrent());

        env.put(TIMEOUT, String.valueOf(ElicitationConfig.MAX_TIMEOUT_SECONDS));
        env.put(MAX_CONCURRENT, String.valueOf(ElicitationConfig.MAX_MAX_CONCURRENT));
        assertEquals(Duration.ofSeconds(3600), config(env).requestTimeout());
        assertEquals(100, config(env).maxConcurrent());
    }

    // --- invalid timeout values ---

    @Test
    void zeroTimeoutIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, "0");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config(env));
        assertTrue(e.getMessage().contains(TIMEOUT));
    }

    @Test
    void negativeTimeoutIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, "-5");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config(env));
        assertTrue(e.getMessage().contains(TIMEOUT));
    }

    @Test
    void nonNumericTimeoutIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, "abc");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config(env));
        assertTrue(e.getMessage().contains(TIMEOUT));
    }

    @Test
    void overflowingTimeoutIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, "99999999999999999999");

        assertThrows(IllegalArgumentException.class, () -> config(env));
    }

    @Test
    void timeoutAboveMaxIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(TIMEOUT, String.valueOf(ElicitationConfig.MAX_TIMEOUT_SECONDS + 1));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config(env));
        assertTrue(e.getMessage().contains(TIMEOUT));
    }

    // --- invalid maxConcurrent values ---

    @Test
    void zeroMaxConcurrentIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(MAX_CONCURRENT, "0");

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> config(env));
        assertTrue(e.getMessage().contains(MAX_CONCURRENT));
    }

    @Test
    void negativeMaxConcurrentIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(MAX_CONCURRENT, "-1");

        assertThrows(IllegalArgumentException.class, () -> config(env));
    }

    @Test
    void nonNumericMaxConcurrentIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(MAX_CONCURRENT, "three");

        assertThrows(IllegalArgumentException.class, () -> config(env));
    }

    @Test
    void maxConcurrentAboveMaxIsRejected() {
        Map<String, String> env = new HashMap<>();
        env.put(MAX_CONCURRENT, String.valueOf(ElicitationConfig.MAX_MAX_CONCURRENT + 1));

        assertThrows(IllegalArgumentException.class, () -> config(env));
    }

    // --- record-level invariants ---

    @Test
    void recordRejectsNonPositiveTimeout() {
        assertThrows(IllegalArgumentException.class,
                () -> new ElicitationConfig(Duration.ZERO, 3));
        assertThrows(IllegalArgumentException.class,
                () -> new ElicitationConfig(Duration.ofSeconds(-1), 3));
        assertThrows(IllegalArgumentException.class,
                () -> new ElicitationConfig(null, 3));
    }

    @Test
    void recordRejectsOutOfRangeMaxConcurrent() {
        assertThrows(IllegalArgumentException.class,
                () -> new ElicitationConfig(Duration.ofSeconds(120), 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ElicitationConfig(Duration.ofSeconds(120), 101));
    }
}
