package org.example;

import java.io.IOException;
import java.net.URI;
import java.util.List;

public interface ConfluenceGateway {

    String getPage(String pageId)
            throws IOException, InterruptedException;

    /** Lists a page of historical version metadata for a Confluence page. */
    default String listPageVersions(String pageId, int start, int limit) throws IOException, InterruptedException {
        throw new UnsupportedOperationException("Page version listing is not supported by this gateway");
    }

    /** Reads an exact historical page version (Confluence status=historical). */
    default String getPageVersion(String pageId, int version) throws IOException, InterruptedException {
        throw new UnsupportedOperationException("Historical page reads are not supported by this gateway");
    }

    /** Moves a current page to the Confluence trash. */
    default String deletePage(String pageId) throws IOException, InterruptedException {
        throw new UnsupportedOperationException("Page deletion is not supported by this gateway");
    }

    String createPage(String payload)
            throws IOException, InterruptedException;

    /**
     * Sends the caller's versioned payload and returns the raw PUT response.
     * The calling service checks the destination, version and response for its operation.
     */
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

    /**
     * Resolves a batch of page ids to pages in a single CQL query
     * ({@code id in (...) AND type = page}).
     *
     * <p>Used to resolve id-based internal links without one request per target.
     * Returns the standard Confluence search response; ids absent from the results
     * are unavailable, deleted, or not pages.
     */
    default String searchPagesByIds(List<String> pageIds)
            throws IOException, InterruptedException {
        throw new UnsupportedOperationException("Batch id search is not supported by this gateway");
    }

    /**
     * Resolves a batch of exact (title, space) references to pages in one CQL query.
     * The two lists are parallel: item {@code i} in {@code titles} is paired with
     * item {@code i} in {@code spaceKeys}. Implementations must not turn them into
     * a Cartesian product.
     */
    default String searchPagesByTitles(List<String> titles, List<String> spaceKeys)
            throws IOException, InterruptedException {
        throw new UnsupportedOperationException("Batch title search is not supported by this gateway");
    }

    String absoluteConfluenceUrl(String url);

    /**
     * Classifies an HTML link without following it. Absolute URLs must match the
     * configured scheme, host and effective port. Network paths inherit the scheme.
     * Site-relative paths must include the configured context path. Resolve literal
     * and percent-encoded dot segments within this context and omit trailing slashes.
     *
     * @return the normalized application-relative path with a leading slash, or
     *         {@code null} for a foreign or rejected link
     */
    default String internalConfluencePath(URI link) {
        throw new UnsupportedOperationException("Link classification is not supported by this gateway");
    }
}
