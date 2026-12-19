package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.ConfluenceApiException;
import org.example.ConfluenceClient;

import java.io.IOException;
import java.util.regex.Pattern;

public final class TemplateService {

    private static final String PROPERTY_KEY = "ai-document-template";
    private static final Pattern TEMPLATE_TYPE = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

    private final ConfluenceClient client;
    private final ObjectMapper mapper;

    public TemplateService(ConfluenceClient client) {
        this(client, new ObjectMapper());
    }

    TemplateService(ConfluenceClient client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
    }

    /**
     * Returns direct child pages of the catalog root that have
     * valid and active template metadata.
     *
     * Pagination applies to the source child pages, not to the
     * number of active templates returned.
     */
    public String listTemplates(
            String catalogRootPageId,
            int start,
            int limit
    ) throws IOException, InterruptedException {

        String response = client.listTemplates(catalogRootPageId, start, limit);
        JsonNode root = mapper.readTree(response);

        if (!(root instanceof ObjectNode result)) {
            throw new IOException("Invalid Confluence template list response");
        }

        JsonNode resultsNode = result.get("results");

        if (!(resultsNode instanceof ArrayNode sourcePages)) {
            throw new IOException("Template list response does not contain a results array");
        }

        ArrayNode activeTemplates = mapper.createArrayNode();

        for (JsonNode page : sourcePages) {
            if (!page.isObject()) {
                throw new IOException("Invalid page entry in template catalog response");
            }

            JsonNode idNode = page.get("id");

            if (idNode == null || !idNode.isTextual()
                    || idNode.textValue().isBlank()) {
                throw new IOException("Template catalog page does not contain a valid page ID");
            }

            if (isActiveTemplate(idNode.textValue())) {
                activeTemplates.add(page);
            }
        }

        result.set("results", activeTemplates);
        return mapper.writeValueAsString(result);
    }

    /**
     * Checks whether a page has valid active template metadata.
     * HTTP 404 means that the page is not an active template.
     * Other API errors are propagated.
     */
    public boolean isActiveTemplate(String pageId)
            throws IOException, InterruptedException {

        final String propertyResponse;

        try {
            propertyResponse = client.getContentProperty(pageId, PROPERTY_KEY);
        } catch (ConfluenceApiException e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw e;
        }

        JsonNode property = mapper.readTree(propertyResponse);

        if (property == null || !property.isObject()) {
            return false;
        }

        JsonNode value = property.get("value");

        if (value == null || !value.isObject()) {
            return false;
        }

        JsonNode schemaVersion = value.get("schemaVersion");
        JsonNode templateType = value.get("templateType");
        JsonNode description = value.get("description");
        JsonNode active = value.get("active");

        return schemaVersion != null
                && schemaVersion.isIntegralNumber()
                && schemaVersion.canConvertToInt()
                && schemaVersion.intValue() == 1
                && templateType != null
                && templateType.isTextual()
                && TEMPLATE_TYPE.matcher(templateType.textValue()).matches()
                && description != null
                && description.isTextual()
                && !description.textValue().isBlank()
                && active != null
                && active.isBoolean()
                && active.booleanValue();
    }
}