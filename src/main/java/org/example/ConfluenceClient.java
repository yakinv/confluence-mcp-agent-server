package org.example;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.example.config.ConfluenceConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Small HTTP client for the Confluence Data Center REST API. */
public class ConfluenceClient implements ConfluenceGateway {

    private static final Logger log = LoggerFactory.getLogger(ConfluenceClient.class);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final Supplier<ConfluenceConfig> configSupplier;
    private volatile ConfluenceConfig config;
    private volatile String authorization;
    private volatile HttpClient httpClient;

    public ConfluenceClient() {
        this.configSupplier = ConfluenceConfig::fromEnvironment;
    }

    ConfluenceClient(ConfluenceConfig config) {
        this.configSupplier = () -> config;
    }

    /**
     * Resolves the environment configuration lazily on first use, so the
     * server can start and register its tools without a configured
     * Confluence; a missing configuration surfaces on the first request.
     */
    private synchronized void resolve() {
        if (config == null) {
            config = configSupplier.get();
            authorization = "Bearer " + config.token();
            httpClient = HttpClient.newBuilder()
                    .connectTimeout(config.connectTimeout())
                    .build();
        }
    }

    public String getPage(String pageId) throws IOException, InterruptedException {
        resolve();
        validatePageId(pageId);
        URI uri = URI.create(config.baseUrl()
                + "/rest/api/content/" + pageId
                + "?expand=body.storage,version,space,ancestors,_links");
        return sendRequest("GET", uri, null);
    }

    /** Lists historical versions of a page using Confluence's version endpoint. */
    @Override
    public String listPageVersions(String pageId, int start, int limit) throws IOException, InterruptedException {
        resolve();
        validatePageId(pageId);
        if (start < 0) {
            throw new IllegalArgumentException("start must be zero or greater");
        }
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }
        URI uri = URI.create(config.baseUrl() + "/rest/api/content/" + pageId
                + "/version?start=" + start + "&limit=" + limit);
        return sendRequest("GET", uri, null);
    }

    /** Reads a specific historical page version without relying on the current page representation. */
    @Override
    public String getPageVersion(String pageId, int version) throws IOException, InterruptedException {
        resolve();
        validatePageId(pageId);
        if (version < 1) {
            throw new IllegalArgumentException("version must be positive");
        }
        URI uri = URI.create(config.baseUrl() + "/rest/api/content/" + pageId
                + "?status=historical&version=" + version
                + "&expand=body.storage,version,space");
        return sendRequest("GET", uri, null);
    }

    /** Moves a current page to the Confluence trash (does not purge it permanently). */
    @Override
    public String deletePage(String pageId) throws IOException, InterruptedException {
        resolve();
        validatePageId(pageId);
        URI uri = URI.create(config.baseUrl() + "/rest/api/content/" + pageId);
        return sendRequest("DELETE", uri, null);
    }

    /** Creates a Confluence page from a JSON payload in Storage Format. */
    public String createPage(String jsonPayload) throws IOException, InterruptedException {
        resolve();
        if (jsonPayload == null || jsonPayload.isBlank()) {
            throw new IllegalArgumentException("Page payload must not be empty");
        }
        URI uri = URI.create(config.baseUrl() + "/rest/api/content");
        return sendRequest("POST", uri, jsonPayload);
    }

    /** Updates an existing Confluence page from a JSON payload. */
    public String updatePage(String pageId, String jsonPayload) throws IOException, InterruptedException {
        resolve();
        validatePageId(pageId);
        if (jsonPayload == null || jsonPayload.isBlank()) {
            throw new IllegalArgumentException("Page payload must not be empty");
        }
        URI uri = URI.create(config.baseUrl() + "/rest/api/content/" + pageId);
        return sendRequest("PUT", uri, jsonPayload);
    }

    /** Converts a Confluence webui link into an absolute URL, preserving configured context paths. */
    public String absoluteConfluenceUrl(String webui) {
        resolve();
        if (webui == null || webui.isBlank()) {
            return null;
        }
        
        URI link = URI.create(webui);
        
        // Check for malformed URLs with duplicate pageId parameters in query only
        String queryPart = link.getQuery();
        if (queryPart != null && !queryPart.isEmpty()) {
            if (hasDuplicatePageIds(queryPart)) {
                throw new IllegalArgumentException("Invalid Confluence page link: malformed URL with duplicate 'pageId' parameters");
            }
        }
        
        if (link.isAbsolute()) {
            URI base = URI.create(config.baseUrl());
            if (!sameOrigin(base, link)) {
                throw new IllegalArgumentException("Invalid Confluence page link: URL origin differs from CONFLUENCE_BASE_URL");
            }
            return link.toString();
        }
        URI base = URI.create(config.baseUrl());
        String basePath = base.getPath() == null ? "" : base.getPath().replaceAll("/+$", "");
        // Extract just the path part without query parameters and fragment
        String rawPath;
        int queryIndex = webui.indexOf('?');
        int fragmentIndex = webui.indexOf('#');
        
        // Find the earliest index of either query or fragment (or -1 if not found)
        int endIndex = Math.min(
            queryIndex >= 0 ? queryIndex : Integer.MAX_VALUE,
            fragmentIndex >= 0 ? fragmentIndex : Integer.MAX_VALUE
        );
        
        if (endIndex != Integer.MAX_VALUE) {
            rawPath = webui.substring(0, endIndex);
        } else {
            rawPath = webui;
        }
        
        String path = rawPath.startsWith("/") ? rawPath : "/" + rawPath;
        if (!basePath.isEmpty() && !path.equals(basePath) && !path.startsWith(basePath + "/")) {
            path = basePath + path;
        }
        // If there's a query part, pass it through but ensure proper handling of malformed URLs
        try {
            String fragment = link.getFragment();
            return new URI(base.getScheme(), null, base.getHost(), base.getPort(),
                    path, queryPart, fragment).toString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid Confluence page link", e);
        }
    }

    private static boolean sameOrigin(URI left, URI right) {
        return left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost().equalsIgnoreCase(right.getHost())
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /**
     * Checks if the query parameters contain duplicate 'pageId' parameters.
     * This method avoids false positives by properly parsing parameters rather than 
     * just checking for multiple '?' characters in a string.
     * 
     * The key distinction is:
     * - /pages/viewpage.action?param=hello?world  # Should be accepted (question mark in value)
     * - /pages/viewpage.action?pageId=2326575&pageId=2326575  # Should be rejected (duplicate pageId keys)
     */
    private boolean hasDuplicatePageIds(String query) {
        if (query == null || query.isEmpty()) {
            return false;
        }
        
        // Split the query into individual parameters
        String[] params = query.split("&");
        int pageIdCount = 0;
        
        for (String param : params) {
            // Handle parameter with '=' sign in value (e.g., "param=value?with?question") 
            // or without "=" sign like just "pageId"
            
            // If there is no '=', check if it's a standalone pageId parameter
            if (!param.contains("=")) {
                if ("pageId".equalsIgnoreCase(param.trim())) {
                    pageIdCount++;
                }
            } else {
                // Split by first '=' to separate key from value 
                int equalsIndex = param.indexOf('=');
                String key = param.substring(0, equalsIndex).trim();
                if ("pageId".equalsIgnoreCase(key)) {
                    pageIdCount++;
                }
            }
        }
        
        return pageIdCount > 1;
    }

    /** Lists pages in a space, with explicit pagination. */
    public String listPages(String spaceKey, int start, int limit) throws IOException, InterruptedException {
        resolve();
        if (spaceKey == null || !spaceKey.matches("[A-Za-z0-9_-]{1,255}")) {
            throw new IllegalArgumentException("space_key must contain 1-255 letters, digits, underscores or hyphens");
        }
        if (start < 0) {
            throw new IllegalArgumentException("start must be zero or greater");
        }
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }

        String encodedSpaceKey = URLEncoder.encode(spaceKey, StandardCharsets.UTF_8);
        URI uri = URI.create(config.baseUrl()
                + "/rest/api/content?spaceKey=" + encodedSpaceKey
                + "&type=page&start=" + start
                + "&limit=" + limit
                + "&expand=space,version,_links");
        return sendRequest("GET", uri, null);
    }

    /** Lists direct child pages of the configured template catalog root. */
    public String listTemplates(String catalogRootPageId, int start, int limit)
            throws IOException, InterruptedException {
        resolve();
        return listChildPages(catalogRootPageId, start, limit);
    }

    /**
     * Lists one page of direct child pages of the given parent page.
     *
     * <p>Returns a single page of results; automatic traversal of all pages
     * is the responsibility of the caller. The {@code ancestors} field is not
     * used as a source of truth for parent verification.
     */
    public String listChildPages(String parentPageId, int start, int limit)
            throws IOException, InterruptedException {
        resolve();
        validatePageId(parentPageId);

        if (start < 0) {
            throw new IllegalArgumentException("start must be zero or greater");
        }
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }

        URI uri = URI.create(config.baseUrl()
                + "/rest/api/content/" + parentPageId
                + "/child/page?start=" + start
                + "&limit=" + limit
                + "&expand=space,version,_links");

        return sendRequest("GET", uri, null);
    }

    /**
     * Lists one page of attachments of the given page.
     *
     * <p>Returns a single page of results; automatic traversal of all pages
     * is the responsibility of the caller.
     */
    public String listAttachments(String pageId, int start, int limit)
            throws IOException, InterruptedException {
        resolve();
        validatePageId(pageId);

        if (start < 0) {
            throw new IllegalArgumentException("start must be zero or greater");
        }
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }

        URI uri = URI.create(config.baseUrl()
                + "/rest/api/content/" + pageId
                + "/child/attachment?start=" + start
                + "&limit=" + limit
                + "&expand=version,container");

        return sendRequest("GET", uri, null);
    }

    /** Searches in the configured documentation space by default. Use '*' for a global search. */
    public String searchPages(String query) throws IOException, InterruptedException {
        resolve();
        return searchPages(query, null);
    }

    /** Searches in an explicit space, the configured default (null), or globally ('*'). */
    public String searchPages(String query, String spaceKey) throws IOException, InterruptedException {
        resolve();
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Search query must not be empty");
        }

        String escapedQuery = query
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");
        StringBuilder cql = new StringBuilder("text ~ \"").append(escapedQuery).append("\"");
        if (spaceKey == null || spaceKey.isBlank()) {
            cql.append(" AND space = \"").append(config.documentationSpaceKey()).append("\"");
        } else if (!"*".equals(spaceKey.trim())) {
            String normalizedSpaceKey = spaceKey.trim();
            if (!normalizedSpaceKey.matches("[A-Za-z0-9_-]{1,255}")) {
                throw new IllegalArgumentException("Space key must contain 1-255 letters, digits, underscores or hyphens");
            }
            cql.append(" AND space = \"").append(normalizedSpaceKey).append("\"");
        }
        String encodedCql = URLEncoder.encode(cql.toString(), StandardCharsets.UTF_8);
        URI uri = URI.create(config.baseUrl()
                + "/rest/api/content/search?cql=" + encodedCql
                + "&limit=" + config.searchLimit());
        return sendRequest("GET", uri, null);
    }

    /**
     * Resolves a batch of page ids to pages in a single CQL query
     * ({@code id in (...) AND type = page}).
     *
     * <p>Each id matches at most one page, so the result set is bounded by the
     * number of ids. Ids absent from the results are unavailable, deleted, or not pages.
     */
    @Override
    public String searchPagesByIds(List<String> pageIds) throws IOException, InterruptedException {
        resolve();
        if (pageIds == null || pageIds.isEmpty()) {
            throw new IllegalArgumentException("pageIds must not be empty");
        }
        for (String id : pageIds) {
            validatePageId(id);
        }
        String inList = pageIds.stream()
                .map(id -> "\"" + id + "\"")
                .collect(Collectors.joining(", "));
        return searchByCql("id in (" + inList + ") AND type = page");
    }

    /**
     * Resolves a batch of (title, space) references to pages in a single CQL query
     * ({@code title in (...) AND space in (...) AND type = page}).
     *
     * <p>The query returns the cross product of the given titles and spaces; callers
     * must match results back to their exact (title, space) pair and treat more than
     * one match for a pair as ambiguous.
     */
    @Override
    public String searchPagesByTitles(List<String> titles, List<String> spaceKeys) throws IOException, InterruptedException {
        resolve();
        if (titles == null || titles.isEmpty()) {
            throw new IllegalArgumentException("titles must not be empty");
        }
        if (spaceKeys == null || spaceKeys.size() != titles.size()) {
            throw new IllegalArgumentException("titles and spaceKeys must contain the same number of items");
        }
        String predicates = java.util.stream.IntStream.range(0, titles.size())
                .mapToObj(index -> {
                    String title = titles.get(index);
                    String space = spaceKeys.get(index);
                    if (title == null || title.isBlank()) throw new IllegalArgumentException("title must not be blank");
                    if (space == null || !space.matches("[A-Za-z0-9_-]{1,255}")) {
                        throw new IllegalArgumentException("spaceKey must contain 1-255 letters, digits, underscores or hyphens");
                    }
                    return "(title = \"" + escapeCql(title) + "\" AND space = \"" + space + "\")";
                })
                .collect(Collectors.joining(" OR "));
        return searchByCql("(" + predicates + ") AND type = page");
    }

    /** Runs a CQL search with the shared expand set and a result cap of 200. */
    private String searchByCql(String cql) throws IOException, InterruptedException {
        String encodedCql = URLEncoder.encode(cql, StandardCharsets.UTF_8);
        URI uri = URI.create(config.baseUrl()
                + "/rest/api/content/search?cql=" + encodedCql
                + "&limit=200&expand=space,_links");
        return sendRequest("GET", uri, null);
    }

    /** Escapes a value for use inside a CQL string literal (backslash, then double quote). */
    private static String escapeCql(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** Sends an HTTP request and applies shared timeout, headers, and error handling. */
    String sendRequest(String method, URI uri, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(config.requestTimeout())
                .header("Authorization", authorization)
                .header("Accept", "application/json");

        HttpRequest.BodyPublisher publisher;
        if (body == null) {
            publisher = HttpRequest.BodyPublishers.noBody();
        } else {
            builder.header("Content-Type", "application/json; charset=utf-8");
            publisher = HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
        }

        HttpRequest request = builder.method(method, publisher).build();
        final HttpResponse<String> response;
        long startNanos = System.nanoTime();
        try {
            response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } catch (IOException e) {
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;
            log.warn("Confluence API request failed: {} {} -> transport failure ({}, {} ms)",
                    method, safeRequestPath(uri), e.getClass().getSimpleName(), elapsedMs);
            throw e;
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            log.warn("Confluence API request failed: {} {} -> HTTP {} ({}, {} ms)",
                    method, safeRequestPath(uri), status, httpErrorCategory(status), elapsedMs);
            // Discard the response body: it may contain internal diagnostics or sensitive content.
            throw new ConfluenceApiException(status);
        }
        log.info("Confluence API request ok: {} {} -> HTTP {} ({} ms)",
                method, safeRequestPath(uri), status, elapsedMs);
        return response.body();
    }

    static String safeRequestPath(URI uri) {
        String path = uri == null ? null : uri.getRawPath();
        return path == null || path.isBlank() ? "/" : path;
    }

    private static String httpErrorCategory(int status) {
        if (status == 429) return "rate limited";
        if (status >= 500) return "server error";
        if (status >= 400) return "client error";
        return "unexpected response";
    }

    private static void validatePageId(String pageId) {
        if (pageId == null || !pageId.matches("\\d+")) {
            throw new IllegalArgumentException("pageId must contain digits only");
        }
    }
}
