package org.example.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Configuration of the allowed publication targets for {@code publish_document}.
 *
 * <p>Sourced from the optional environment variable
 * {@code CONFLUENCE_PUBLISH_TARGETS}, a JSON array of
 * {@code {"spaceKey": "...", "parentPageId": "..."}} objects:
 *
 * <pre>{@code
 * [
 *   { "spaceKey": "MCPTEST", "parentPageId": "123456" }
 * ]
 * }</pre>
 *
 * <p>Validation is fail-fast: an invalid value throws
 * {@link IllegalArgumentException} at startup instead of silently falling
 * back. When the variable is absent or blank the target list is empty and
 * the server starts normally; a future {@code publish_document} call is then
 * expected to report {@code PUBLISH_TARGETS_NOT_CONFIGURED}.
 *
 * <p>No REST existence checks of the space or the parent page are performed
 * at configuration load time.
 *
 * @param targets the allowed publication targets (never null; empty when unset)
 */
public record PublishTargetsConfig(List<PublishTarget> targets) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public PublishTargetsConfig {
        if (targets == null) {
            throw new IllegalArgumentException("publish targets must not be null");
        }
        targets = List.copyOf(targets);
    }

    /** Reads and validates the configuration from the process environment. */
    public static PublishTargetsConfig fromEnvironment() {
        return fromEnvironment(System::getenv);
    }

    static PublishTargetsConfig fromEnvironment(Function<String, String> env) {
        String raw = env.apply("CONFLUENCE_PUBLISH_TARGETS");
        if (raw == null || raw.isBlank()) {
            return new PublishTargetsConfig(List.of());
        }
        return parse(raw);
    }

    static PublishTargetsConfig parse(String raw) {
        JsonNode root;
        try (JsonParser parser = MAPPER.getFactory().createParser(raw)) {
            root = MAPPER.readTree(parser);
            if (parser.nextToken() != null) {
                throw new IllegalArgumentException(
                        "CONFLUENCE_PUBLISH_TARGETS must contain exactly one JSON value");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "CONFLUENCE_PUBLISH_TARGETS must be valid JSON", e);
        }
        if (root == null || root.isNull()) {
            throw new IllegalArgumentException(
                    "CONFLUENCE_PUBLISH_TARGETS must not be null");
        }
        if (!root.isArray()) {
            throw new IllegalArgumentException(
                    "CONFLUENCE_PUBLISH_TARGETS must be a JSON array of targets");
        }
        if (root.isEmpty()) {
            throw new IllegalArgumentException(
                    "CONFLUENCE_PUBLISH_TARGETS must not be an empty array");
        }

        List<PublishTarget> targets = new ArrayList<>(root.size());
        Set<String> seen = new HashSet<>();
        for (JsonNode entry : root) {
            PublishTarget target = parseEntry(entry);
            if (!seen.add(target.spaceKey() + "\u0000" + target.parentPageId())) {
                throw new IllegalArgumentException(
                        "CONFLUENCE_PUBLISH_TARGETS contains a duplicate pair: "
                                + target.spaceKey() + "/" + target.parentPageId());
            }
            targets.add(target);
        }
        return new PublishTargetsConfig(targets);
    }

    private static PublishTarget parseEntry(JsonNode entry) {
        if (entry == null || !entry.isObject()) {
            throw new IllegalArgumentException(
                    "each CONFLUENCE_PUBLISH_TARGETS entry must be a JSON object");
        }
        String spaceKey = requiredText(entry, "spaceKey");
        String parentPageId = requiredText(entry, "parentPageId");
        return new PublishTarget(spaceKey, parentPageId);
    }

    private static String requiredText(JsonNode entry, String field) {
        JsonNode node = entry.get(field);
        if (node == null || !node.isTextual()) {
            throw new IllegalArgumentException(
                    "CONFLUENCE_PUBLISH_TARGETS entry field '" + field
                            + "' must be a non-empty string");
        }
        String value = node.asText().trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(
                    "CONFLUENCE_PUBLISH_TARGETS entry field '" + field
                            + "' must not be blank");
        }
        return value;
    }
}
