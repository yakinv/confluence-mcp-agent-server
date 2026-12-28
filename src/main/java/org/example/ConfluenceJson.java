package org.example;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;

/** Require REST response objects and reject duplicate fields at any depth in REST and template JSON. */
public final class ConfluenceJson {
    private static final JsonMapper READER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private ConfluenceJson() {}

    public static JsonNode read(String response) throws IOException {
        try {
            JsonNode root = response == null ? null : READER.readTree(response);
            if (root == null || !root.isObject()) {
                throw new IOException("Expected a JSON object from Confluence");
            }
            return root;
        } catch (JacksonException | IllegalArgumentException e) {
            // Parser messages may quote field names or response content.
            throw new IOException("Invalid or ambiguous Confluence JSON response", e);
        }
    }

    public static JsonNode readTemplate(File file) throws IOException {
        try {
            return READER.readTree(file);
        } catch (JacksonException e) {
            throw new IOException("Invalid or ambiguous template JSON", e);
        }
    }
}
