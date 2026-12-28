package org.example.config;

import java.util.regex.Pattern;

/** Canonicalizes the template catalog root without imposing a machine integer limit. */
public final class TemplateRootId {
    public static final String VARIABLE = "CONFLUENCE_TEMPLATES_ROOT_ID";
    private static final Pattern POSITIVE_ID = Pattern.compile("0*([1-9][0-9]*)");

    private TemplateRootId() {}

    /** Read the setting without requiring it during MCP tool registration. */
    public static String configuredValue() {
        return System.getenv(VARIABLE);
    }

    /** Returns the canonical ID, or null until the calling operation requires a valid root. */
    public static String normalizeOrNull(String value) {
        if (value == null) return null;
        var match = POSITIVE_ID.matcher(value.strip());
        return match.matches() ? match.group(1) : null;
    }

    public static String require(String value) {
        return require(value, VARIABLE);
    }

    public static String require(String value, String setting) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable is not set: " + setting);
        }
        String id = normalizeOrNull(value);
        if (id == null) {
            throw new IllegalArgumentException(setting + " must be a positive numeric page ID");
        }
        return id;
    }
}
