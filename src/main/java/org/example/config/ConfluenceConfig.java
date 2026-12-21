package org.example.config;

import java.net.URI;
import java.time.Duration;

/** Immutable runtime configuration for the Confluence HTTP client. */
public record ConfluenceConfig(
        String baseUrl,
        String token,
        Duration connectTimeout,
        Duration requestTimeout,
        int searchLimit,
        String documentationSpaceKey) {

    private static final int DEFAULT_CONNECT_TIMEOUT_SECONDS = 10;
    private static final int DEFAULT_REQUEST_TIMEOUT_SECONDS = 30;
    private static final int DEFAULT_SEARCH_LIMIT = 10;
    private static final int MAX_SEARCH_LIMIT = 100;

    /** Backward-compatible constructor for tests and programmatic clients. */
    public ConfluenceConfig(String baseUrl, String token, Duration connectTimeout,
                            Duration requestTimeout, int searchLimit) {
        this(baseUrl, token, connectTimeout, requestTimeout, searchLimit, "DOCS");
    }

    public ConfluenceConfig {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("Confluence base URL must not be blank");
        }
        baseUrl = normalizeBaseUrl(baseUrl);

        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Confluence token must not be blank");
        }
        if (token.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Confluence token must not contain whitespace");
        }
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("Connect timeout must be positive");
        }
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("Request timeout must be positive");
        }
        if (searchLimit < 1 || searchLimit > MAX_SEARCH_LIMIT) {
            throw new IllegalArgumentException("Search limit must be between 1 and " + MAX_SEARCH_LIMIT);
        }
        if (documentationSpaceKey == null || documentationSpaceKey.isBlank()
                || documentationSpaceKey.trim().equals("*")) {
            throw new IllegalArgumentException("Documentation space key must be a non-empty space key, not '*'");
        }
        documentationSpaceKey = documentationSpaceKey.trim();
        if (!documentationSpaceKey.matches("[A-Za-z0-9_-]{1,255}")) {
            throw new IllegalArgumentException("Documentation space key must contain 1-255 letters, digits, underscores or hyphens");
        }
    }

    public static ConfluenceConfig fromEnvironment() {
        return new ConfluenceConfig(
                requiredEnv("CONFLUENCE_BASE_URL"),
                requiredEnv("CONFLUENCE_TOKEN"),
                Duration.ofSeconds(optionalPositiveInt(
                        "CONFLUENCE_CONNECT_TIMEOUT_SECONDS", DEFAULT_CONNECT_TIMEOUT_SECONDS)),
                Duration.ofSeconds(optionalPositiveInt(
                        "CONFLUENCE_REQUEST_TIMEOUT_SECONDS", DEFAULT_REQUEST_TIMEOUT_SECONDS)),
                optionalIntInRange("CONFLUENCE_SEARCH_LIMIT", DEFAULT_SEARCH_LIMIT, 1, MAX_SEARCH_LIMIT),
                requiredEnv("CONFLUENCE_DOCUMENTATION_SPACE_KEY"));
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable is not set: " + name);
        }
        return value.trim();
    }

    private static int optionalPositiveInt(String name, int defaultValue) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 1) {
                throw new IllegalArgumentException(name + " must be greater than zero");
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be an integer", e);
        }
    }

    private static int optionalIntInRange(String name, int defaultValue, int min, int max) {
        int value = optionalPositiveInt(name, defaultValue);
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
        }
        return value;
    }

    private static String normalizeBaseUrl(String raw) {
        String value = raw.trim().replaceAll("/+$", "");
        final URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("CONFLUENCE_BASE_URL must be a valid absolute URL", e);
        }

        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException(
                    "CONFLUENCE_BASE_URL must be an absolute HTTP(S) URL without credentials, query, or fragment");
        }
        return value;
    }
}
