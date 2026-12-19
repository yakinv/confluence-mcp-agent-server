> **Исторический аудит.** Отдельная синхронизация `currentPageVersion` удалена 19.12.2026. Актуальная модель не хранит версию страницы в метаданных MCP; см. [`../DOCUMENT_LIFECYCLE.md`](../DOCUMENT_LIFECYCLE.md).

# Draft version synchronization

## Purpose

`sync_document_draft(page_id)` reconciles `ai-document.currentPageVersion` with the current Confluence page version after a user edits a managed draft directly in the Confluence UI.

## Scope

- Allowed only when `ai-document.status == draft`.
- Applies to both ordinary managed drafts and temporary working copies created by `create_document_update`.
- Does not change page content, status, status history, parent, or any other Confluence page field.
- Refuses documents with `pendingStatusEvent`, `pendingPublication`, or `pendingUpdate`.
- Uses Content Property compare-and-set; HTTP 409 is returned as `CONFLICT_409`, without automatic retry.
- A lower actual page version is rejected as `VERSION_REGRESSION`.
- Re-reads the page after the metadata CAS. If the page advanced during synchronization, returns `PAGE_CHANGED_DURING_SYNC`; a subsequent explicit call may reconcile the newer version.

## Working-copy guard

If `ai-document-update` exists, the page is treated as a working copy and receives additional checks:

1. Validate the update metadata contract and source page ID/version/fingerprint.
2. Validate that the source remains a managed, published document with valid status history and no pending operation.
3. Validate that source and working copy remain in the same Confluence space.
4. Fetch the exact historical source version and verify it matches the stored source title and SHA-256 body fingerprint.
5. Verify the current source title and body still match that baseline. A parent-only move is allowed; source content changes are rejected as `SOURCE_CONTENT_CHANGED`.

An ordinary managed draft without `ai-document-update` does not have a source-baseline check; direct content edits are the expected workflow for that document type.

## Agent workflow

When `get_document_metadata` or `update_document_status` reports `version_consistent=false` / `VERSION_MISMATCH` for a document in `draft`, call `sync_document_draft` before attempting further edits or the `draft -> review` transition. Do not call it for `review`, `approved`, `published`, or rejected documents. If synchronization refuses due to source change, pending operation, malformed metadata, or conflict, stop and report the returned code; do not repair Content Properties manually.

## Tests

`DraftVersionSyncServiceTest` covers ordinary draft synchronization, refusal when a working copy's published source changed, and refusal outside `draft`. The test suite must be run with the project's Maven test command before deployment; no Maven executable was available in the archive-editing environment, so this implementation has not been compiled or executed here.
