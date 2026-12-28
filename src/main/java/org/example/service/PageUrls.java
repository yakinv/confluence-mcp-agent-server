package org.example.service;

import org.example.ConfluenceGateway;
import tools.jackson.databind.JsonNode;

/** Optional webui metadata must never invalidate a successful page operation. */
final class PageUrls {
    private PageUrls() {}

    static String optional(ConfluenceGateway client, JsonNode page, String fallback) {
        JsonNode link = page.path("_links").path("webui");
        if (link.isMissingNode()) return fallback;
        if (!link.isString() || link.stringValue().isBlank()) return null;
        try {
            return client.absoluteConfluenceUrl(link.stringValue());
        } catch (IllegalArgumentException invalidLink) {
            // URI parser errors may include private link contents.
            return null;
        }
    }
}
