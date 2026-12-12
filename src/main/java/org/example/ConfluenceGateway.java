package org.example;

import java.io.IOException;

public interface ConfluenceGateway {

    String getPage(String pageId)
            throws IOException, InterruptedException;

    String getContentProperty(String pageId, String key)
            throws IOException, InterruptedException;

    String createContentProperty(String pageId, String payload)
            throws IOException, InterruptedException;

    String updateContentProperty(String pageId, String key, String payload)
            throws IOException, InterruptedException;

    String createPage(String payload)
            throws IOException, InterruptedException;

    /** Updates an existing Confluence page from a JSON payload. */
    String updatePage(String pageId, String jsonPayload)
            throws IOException, InterruptedException;

    /**
     * Lists one page of direct child pages of the given parent page.
     *
     * <p>Returns a single page of results; automatic traversal of all pages
     * is the responsibility of the caller.
     */
    String listChildPages(String parentPageId, int start, int limit)
            throws IOException, InterruptedException;

    /**
     * Lists one page of attachments of the given page.
     *
     * <p>Returns a single page of results; automatic traversal of all pages
     * is the responsibility of the caller.
     */
    String listAttachments(String pageId, int start, int limit)
            throws IOException, InterruptedException;

    String absoluteConfluenceUrl(String url);
}