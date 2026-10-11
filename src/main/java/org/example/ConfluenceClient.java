package org.example;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

public class ConfluenceClient {

    private final HttpClient httpClient;
    private final String baseUrl;
    private final String authorization;

    public ConfluenceClient() {
        this.baseUrl = requiredEnv("CONFLUENCE_BASE_URL")
                .replaceAll("/+$", "");

        String token = requiredEnv("CONFLUENCE_TOKEN");
        this.authorization = "Bearer " + token;

        this.httpClient = HttpClient.newHttpClient();
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);

        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Environment variable is not set: " + name);
        }

        return value;
    }

    public String getPage(String pageId)
            throws IOException, InterruptedException {

        if (pageId == null || !pageId.matches("\\d+")) {
            throw new IllegalArgumentException(
                    "pageId must contain digits only");
        }

        String url = baseUrl
                + "/rest/api/content/"
                + pageId
                + "?expand=body.storage,version,space";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Authorization", authorization)
                .header("Accept", "application/json")
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString(
                        StandardCharsets.UTF_8));

        if (response.statusCode() < 200
                || response.statusCode() >= 300) {
            throw new IOException(
                    "Confluence API returned HTTP "
                            + response.statusCode()
                            + ": " + response.body());
        }

        return response.body();
    }

    public String searchPages(String query)
            throws IOException, InterruptedException {

        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException(
                    "Search query must not be empty");
        }

        String escapedQuery = query
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");

        String cql = "text ~ \"" + escapedQuery + "\"";

        String encodedCql = URLEncoder.encode(
                cql, StandardCharsets.UTF_8);

        String url = baseUrl
                + "/rest/api/content/search?cql="
                + encodedCql
                + "&limit=10";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Authorization", authorization)
                .header("Accept", "application/json")
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString(
                        StandardCharsets.UTF_8));

        if (response.statusCode() < 200
                || response.statusCode() >= 300) {
            throw new IOException(
                    "Confluence API returned HTTP "
                            + response.statusCode()
                            + ": " + response.body());
        }

        return response.body();
    }
}