package org.example.config;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies fail-fast validation of the publication targets configuration:
 * absent/blank environment yields an empty list, valid arrays are parsed,
 * and null, non-array, empty, malformed, wrong-typed, blank and duplicate
 * entries are rejected.
 *
 * <p>The environment is injected as a lookup function, so no real environment
 * variable is ever set or read.
 */
class PublishTargetsConfigTest {

    private static final String VAR = "CONFLUENCE_PUBLISH_TARGETS";

    private static PublishTargetsConfig config(Map<String, String> env) {
        return PublishTargetsConfig.fromEnvironment(env::get);
    }

    private static Map<String, String> env(String value) {
        Map<String, String> env = new HashMap<>();
        env.put(VAR, value);
        return env;
    }

    // --- absent / blank environment ---

    @Test
    void absentVariableYieldsEmptyTargets() {
        PublishTargetsConfig config = config(new HashMap<>());
        assertTrue(config.targets().isEmpty());
    }

    @Test
    void blankVariableYieldsEmptyTargets() {
        PublishTargetsConfig config = config(env("   "));
        assertTrue(config.targets().isEmpty());
    }

    // --- valid configurations ---

    @Test
    void singleTargetIsParsed() {
        PublishTargetsConfig config = config(env(
                "[{\"spaceKey\":\"MCPTEST\",\"parentPageId\":\"123456\"}]"));

        assertEquals(1, config.targets().size());
        assertEquals("MCPTEST", config.targets().get(0).spaceKey());
        assertEquals("123456", config.targets().get(0).parentPageId());
    }

    @Test
    void multipleTargetsAreParsedInOrder() {
        PublishTargetsConfig config = config(env(
                "[{\"spaceKey\":\"A\",\"parentPageId\":\"1\"},"
                        + "{\"spaceKey\":\"B\",\"parentPageId\":\"2\"}]"));

        assertEquals(2, config.targets().size());
        assertEquals("A", config.targets().get(0).spaceKey());
        assertEquals("1", config.targets().get(0).parentPageId());
        assertEquals("B", config.targets().get(1).spaceKey());
        assertEquals("2", config.targets().get(1).parentPageId());
    }

    @Test
    void sameSpaceDifferentParentsAreAllowed() {
        PublishTargetsConfig config = config(env(
                "[{\"spaceKey\":\"A\",\"parentPageId\":\"1\"},"
                        + "{\"spaceKey\":\"A\",\"parentPageId\":\"2\"}]"));

        assertEquals(2, config.targets().size());
    }

    // --- rejected: null / non-array / empty ---

    @Test
    void nullJsonIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> config(env("null")));
        assertTrue(e.getMessage().contains(VAR));
    }

    @Test
    void nonArrayJsonIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("{\"spaceKey\":\"A\",\"parentPageId\":\"1\"}")));
        assertTrue(e.getMessage().contains(VAR));
    }

    @Test
    void emptyArrayIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> config(env("[]")));
        assertTrue(e.getMessage().contains(VAR));
    }

    @Test
    void invalidJsonIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> config(env("[{")));
        assertTrue(e.getMessage().contains(VAR));
    }

    @Test
    void trailingJsonValueAfterArrayIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"spaceKey\":\"A\",\"parentPageId\":\"1\"}] [2]")));
        assertTrue(e.getMessage().contains(VAR));
    }

    @Test
    void trailingObjectAfterArrayIsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"spaceKey\":\"A\",\"parentPageId\":\"1\"}] {\"x\":1}")));
    }

    @Test
    void trailingWhitespaceAfterArrayIsAllowed() {
        PublishTargetsConfig config = config(env(
                "[{\"spaceKey\":\"A\",\"parentPageId\":\"1\"}]   "));
        assertEquals(1, config.targets().size());
    }

    // --- rejected: malformed entries ---

    @Test
    void nonObjectEntryIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> config(env("[\"A\"]")));
        assertTrue(e.getMessage().contains(VAR));
    }

    @Test
    void missingSpaceKeyIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"parentPageId\":\"1\"}]")));
        assertTrue(e.getMessage().contains("spaceKey"));
    }

    @Test
    void missingParentPageIdIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"spaceKey\":\"A\"}]")));
        assertTrue(e.getMessage().contains("parentPageId"));
    }

    @Test
    void nonStringSpaceKeyIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"spaceKey\":123,\"parentPageId\":\"1\"}]")));
        assertTrue(e.getMessage().contains("spaceKey"));
    }

    @Test
    void nonStringParentPageIdIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"spaceKey\":\"A\",\"parentPageId\":123}]")));
        assertTrue(e.getMessage().contains("parentPageId"));
    }

    @Test
    void blankSpaceKeyIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"spaceKey\":\"  \",\"parentPageId\":\"1\"}]")));
        assertTrue(e.getMessage().contains("spaceKey"));
    }

    @Test
    void blankParentPageIdIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env("[{\"spaceKey\":\"A\",\"parentPageId\":\"  \"}]")));
        assertTrue(e.getMessage().contains("parentPageId"));
    }

    @Test
    void fieldValuesAreTrimmedBeforeUse() {
        PublishTargetsConfig config = config(env(
                "[{\"spaceKey\":\"  MCPTEST  \",\"parentPageId\":\" 123456 \"}]"));

        assertEquals("MCPTEST", config.targets().get(0).spaceKey());
        assertEquals("123456", config.targets().get(0).parentPageId());
    }

    // --- rejected: duplicates ---

    @Test
    void duplicatePairIsRejected() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> config(env(
                        "[{\"spaceKey\":\"A\",\"parentPageId\":\"1\"},"
                                + "{\"spaceKey\":\"A\",\"parentPageId\":\"1\"}]")));
        assertTrue(e.getMessage().contains("duplicate"));
    }

    // --- record-level invariants ---

    @Test
    void recordRejectsNullTargets() {
        assertThrows(IllegalArgumentException.class,
                () -> new PublishTargetsConfig(null));
    }

    @Test
    void recordDefensivelyCopiesTargets() {
        List<PublishTarget> mutable = new java.util.ArrayList<>(List.of(
                new PublishTarget("A", "1")));
        PublishTargetsConfig config = new PublishTargetsConfig(mutable);
        mutable.add(new PublishTarget("B", "2"));
        assertEquals(1, config.targets().size(),
                "the record must not expose the caller's mutable list");
    }
}
