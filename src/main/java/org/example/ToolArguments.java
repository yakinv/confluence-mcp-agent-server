package org.example;

import java.util.Map;

/** Shared MCP argument validation and defaults. */
final class ToolArguments {
    private ToolArguments() {}

    static String getOptionalString(Map<String, Object> arguments, String name) {
        Object value = arguments.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Argument '" + name + "' must be a string");
        }
        return text.isBlank() ? null : text;
    }

    static int getOptionalInteger(Map<String, Object> arguments, String name, int defaultValue) {
        Object value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException("Argument '" + name + "' must be an integer");
        }
        double numericValue = number.doubleValue();
        if (!Double.isFinite(numericValue) || numericValue != Math.rint(numericValue)
                || numericValue < Integer.MIN_VALUE || numericValue > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Argument '" + name + "' must be an integer");
        }
        return (int) numericValue;
    }

    static boolean getOptionalBoolean(Map<String, Object> arguments, String name, boolean defaultValue) {
        Object value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException("Argument '" + name + "' must be a boolean");
        }
        return flag;
    }

    static String getRequiredString(
            Map<String, Object> arguments,
            String name) {

        Object value = arguments.get(name);

        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(
                    "Argument '" + name + "' must be a non-empty string");
        }

        return text;
    }
}
