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

    String absoluteConfluenceUrl(String url);
}