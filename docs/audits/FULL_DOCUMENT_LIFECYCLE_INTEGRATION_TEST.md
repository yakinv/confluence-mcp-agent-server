> **Исторический тестовый отчёт.** Описывает прежний статусный/публикационный lifecycle. Соответствующие инструменты и тесты удалены при упрощении модели 19.12.2026.

# Full document lifecycle integration test

## Purpose

`ConfluenceDocumentLifecycleIT` is a single end-to-end test against a real Confluence Data Center instance. It uses real Confluence REST calls and deterministic `UserConfirmationProvider` implementations instead of opening a VeAI/MCP Elicitation dialog.

The test is deliberately opt-in. It is not executed by the ordinary unit-test build and requires `CONFLUENCE_INTEGRATION_TEST=true`.

## Covered workflow

1. Create a managed document in `draft` under the isolated test drafts parent.
2. Simulate a manual Confluence UI content edit and run `sync_document_draft`; verify the page body is preserved and metadata version is reconciled.
3. Decline publication; verify that neither page version nor status/parent changes.
4. Confirm publication; verify `published` status and movement under the test publication parent.
5. Create a working copy and verify its content, status, metadata, history and parent.
6. Move the published source to another parent in the isolated test hierarchy without changing its content. This advances its Confluence version but must not invalidate the working-copy baseline.
7. Simulate manual edits to the working copy, including both title and body, and synchronize its version.
8. Decline applying the update; verify that both pages remain unchanged.
9. Confirm applying the update; verify that the source page keeps its ID, URL and moved parent, receives the working-copy title/body, and the working copy returns HTTP 404 after DELETE.
10. Create another working copy, change the published source content after the snapshot, and verify that applying the stale copy returns `SOURCE_CONTENT_CHANGED` without overwriting the source.
11. Decline and then confirm discarding that working copy; verify that the published source remains unchanged.
12. Create a separate new draft, decline and then confirm discarding it; verify that the draft returns HTTP 404.

## Required environment

The test uses the same Confluence connection settings as the application:

- `CONFLUENCE_BASE_URL`
- `CONFLUENCE_TOKEN`

It also requires an isolated test hierarchy in one Confluence space:

- `CONFLUENCE_TEST_SPACE_KEY`
- `CONFLUENCE_TEST_TEMPLATES_ROOT_ID`
- `CONFLUENCE_TEST_DRAFTS_PARENT_ID`
- `CONFLUENCE_TEST_PUBLISH_PARENT_ID`
- optionally `CONFLUENCE_TEST_TEMPLATE_TYPE`

The test template catalog and drafts parent must differ from the production values in `CONFLUENCE_TEMPLATES_ROOT_ID` and `CONFLUENCE_DRAFTS_PARENT_ID`. The configured template must be active. All three test hierarchy pages must belong to `CONFLUENCE_TEST_SPACE_KEY`.

## Run only this test (PowerShell)

```powershell
$env:CONFLUENCE_INTEGRATION_TEST = "true"
mvn -Pintegration -Dit.test=ConfluenceDocumentLifecycleIT verify
```

The test is destructive only within the explicitly configured test hierarchy: it creates pages, moves a test page between test parents, updates content, and moves test pages to the Confluence trash. Do not point the test variables at production pages or production hierarchy roots.

## Cleanup and diagnostics

- If every assertion succeeds, all pages created by the test are moved to the Confluence trash and each deletion is verified by a subsequent GET returning HTTP 404.
- If any assertion or REST operation fails, the test does not automatically clean up. It prints every known page ID so the test pages can be inspected.
- The test never retries an indeterminate page update or delete operation automatically.
