package org.example;

import org.example.config.ConfluenceConfig;
import org.example.config.TemplateRootId;
import tools.jackson.databind.JsonNode;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards ordinary and template-based integration-test creation. Before each POST,
 * checks the payload against the test parent and space, then re-reads the parent
 * to verify its type, ID and current space. A failed check prevents the POST.
 */
final class IntegrationTestClient extends ConfluenceClient {
    final String parentId;
    final String spaceKey;

    static String templatesRootId() {
        String setting = "CONFLUENCE_TEST_TEMPLATES_ROOT_ID";
        return TemplateRootId.require(System.getenv(setting), setting);
    }

    static IntegrationTestClient fromEnvironment() {
        return new IntegrationTestClient(ConfluenceConfig.fromEnvironment(),
                System.getenv("CONFLUENCE_TEST_PARENT_PAGE_ID"), System.getenv("CONFLUENCE_TEST_SPACE_KEY"));
    }

    IntegrationTestClient(ConfluenceConfig config, String parentId, String spaceKey) {
        super(config);
        if (parentId == null || !parentId.trim().matches("[1-9][0-9]*")) {
            throw new IllegalStateException("Set CONFLUENCE_TEST_PARENT_PAGE_ID to a positive page ID");
        }
        if (spaceKey == null || spaceKey.isBlank()) {
            throw new IllegalStateException("Set CONFLUENCE_TEST_SPACE_KEY to run the integration test");
        }
        this.parentId = parentId.trim();
        this.spaceKey = spaceKey.trim();
    }

    @Override
    public String createPage(String jsonPayload) throws IOException, InterruptedException {
        JsonNode payload = ConfluenceJson.read(jsonPayload);
        JsonNode ancestors = payload.path("ancestors");
        assertTrue(ancestors.isArray() && ancestors.size() == 1, "Expected exactly one test parent");
        assertEquals(parentId, ancestors.path(0).path("id").asText(""), "CONFLUENCE_TEST_PARENT_PAGE_ID");
        assertEquals(spaceKey, payload.path("space").path("key").stringValue(""),
                "Creation request must target CONFLUENCE_TEST_SPACE_KEY");

        // The parent may have moved since the service prepared the payload.
        JsonNode parent = ConfluenceJson.read(getPage(parentId));
        assertEquals("page", parent.path("type").asText(""), "Test parent must be a page");
        assertEquals(parentId, parent.path("id").asText(""), "Unexpected parent returned by Confluence");
        assertEquals(spaceKey, parent.path("space").path("key").stringValue(""),
                "Parent " + parentId + " must belong to CONFLUENCE_TEST_SPACE_KEY");
        return super.createPage(jsonPayload);
    }
}
