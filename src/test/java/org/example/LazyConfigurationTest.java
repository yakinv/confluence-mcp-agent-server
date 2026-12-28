package org.example;

import org.example.service.DocumentCreationService;
import org.example.service.PageService;
import org.example.service.TemplateService;
import org.example.service.TemplateFileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The server must be able to start and register its tools without a
 * configured Confluence: configuration is resolved lazily on first tool
 * use, and a missing configuration surfaces as an error on the first
 * real request instead of killing the process at startup.
 */
class LazyConfigurationTest {

    @Test
    void confluenceClientCanBeConstructedWithoutResolvingEnvironment() {
        assertDoesNotThrow(() -> new ConfluenceClient());
    }

    @Test
    void templateFileServiceCanBeConstructedWithoutConfiguration() {
        assertDoesNotThrow(() -> new TemplateFileService(new TestConfluenceClient(),
                () -> null, () -> null));
    }

    @Test
    void templateFileServiceFailsOnFirstUseWithoutConfiguration() {
        TemplateFileService service = new TemplateFileService(new TestConfluenceClient(),
                () -> null, () -> null);

        Exception error = assertThrows(Exception.class,
                () -> service.exportTemplate("10", "out.json"));

        assertTrue(error.getMessage().contains("CONFLUENCE_TEMPLATES_ROOT_ID")
                        || error.getMessage().contains("CONFLUENCE_TEMPLATE_FILES_DIR"),
                error.getMessage());
    }

    @Test
    void templateFileServiceResolvesSuppliersOnFirstUse(@TempDir Path dir) throws Exception {
        TestConfluenceClient client = new TestConfluenceClient();
        client.stubPage("10", "{\"type\":\"page\",\"id\":\"10\",\"title\":\"T\","
                + "\"body\":{\"storage\":{\"value\":\"<p>x</p>\"}},\"ancestors\":[{\"id\":\"99\"}]}");
        TemplateFileService service = new TemplateFileService(client,
                () -> "99", () -> dir.toString());

        service.exportTemplate("10", "out.json");

        assertTrue(Files.exists(dir.resolve("out.json")));
    }

    @Test
    void invalidRootBlocksDependentOperationsWithoutHttpOrFileCreation(@TempDir Path temp) {
        var client = new TestConfluenceClient();
        var catalog = new TemplateService(client);
        var pages = new PageService(client, "000");
        var dir = temp.resolve("templates");
        var files = new TemplateFileService(client, "000", dir.toString());

        assertThrows(IllegalArgumentException.class, () -> catalog.listTemplates("000", 0, 25));
        assertThrows(IllegalArgumentException.class, () -> catalog.isTemplatePage("123", "000"));
        assertThrows(IllegalArgumentException.class, () -> pages.updatePage("123", 1, null, "body", false));
        assertThrows(IllegalArgumentException.class, () -> files.exportTemplate("123", "out.json"));
        assertTrue(client.calls.isEmpty());
        assertFalse(Files.exists(dir));
    }

    @Test
    void documentCreationServiceCanBeConstructedWithoutEnvironment() {
        assertDoesNotThrow(() -> new DocumentCreationService(new TestConfluenceClient()));
    }
}
