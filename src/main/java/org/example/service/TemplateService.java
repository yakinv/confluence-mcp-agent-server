package org.example.service;

import tools.jackson.databind.JsonNode;
import org.example.ConfluenceClient;
import org.example.ConfluenceJson;
import org.example.config.TemplateRootId;

import java.io.IOException;
import java.util.Optional;

public final class TemplateService {

    private final ConfluenceClient client;

    public TemplateService(ConfluenceClient client) {
        this.client = client;
    }

    /** Returns direct child pages of the configured template root. The hierarchy is the sole template marker. */
    public String listTemplates(String catalogRootPageId, int start, int limit)
            throws IOException, InterruptedException {
        return client.listTemplates(catalogRootPageId, start, limit);
    }

    /** A template is any page below the configured root; no Content Property is required. */
    public boolean isTemplatePage(String pageId, String catalogRootPageId)
            throws IOException, InterruptedException {
        return findTemplate(pageId, catalogRootPageId).isPresent();
    }

    /** Return the exact response whose identity, type and ancestry were checked. */
    public Optional<String> findTemplate(String pageId, String catalogRootPageId)
            throws IOException, InterruptedException {
        String rootId = TemplateRootId.require(catalogRootPageId);
        String response = client.getPage(pageId);
        JsonNode page = ConfluenceJson.read(response);
        JsonNode id = page.path("id");
        if (!(id.isString() || id.isIntegralNumber()) || !pageId.equals(id.asText())) {
            throw new IOException("Unexpected template page ID");
        }
        if (!"page".equals(page.path("type").asText()) || rootId.equals(pageId)) return Optional.empty();
        JsonNode ancestors = page.path("ancestors");
        if (!ancestors.isArray()) return Optional.empty();
        for (JsonNode ancestor : ancestors) {
            if (rootId.equals(ancestor.path("id").asText())) return Optional.of(response);
        }
        return Optional.empty();
    }

}
