> **Исторический аудит.** Описывает прежнюю реализацию обновления опубликованного документа со статусами и временными маркерами. Эти решения superseded 19.12.2026; актуальная реализация описана в [`../DOCUMENT_LIFECYCLE.md`](../DOCUMENT_LIFECYCLE.md).

# Реализация обновления опубликованного документа

- **Дата:** 2026-12-13
- **Основа:** архив `confluence-mcp-server.zip`, предоставленный в текущем разговоре.
- **Состояние:** исходники и unit-тесты добавлены; полный Maven/JUnit suite и live Confluence REST-проверка не выполнены в среде разработки.

## Принятая модель

Один логический документ сохраняет одну постоянную страницу Confluence. Для изменения создаётся временная рабочая копия. Она проходит стандартные статусы `draft → review → approved`. Переход в `approved` является подтверждением проверки содержимого; применение к действующей странице требует второго, отдельного Elicitation.

V1 переносит только `title` и `body.storage`. Вложения, метки, пространство и иерархия основной страницы не меняются. Рабочая копия создаётся под `CONFLUENCE_DRAFTS_PARENT_ID` в том же пространстве.

## Реализованные компоненты

- `ConfluenceGateway.getPageVersion(pageId, version)` — историческое чтение; default-реализация fail-closed для совместимости тестовых gateway.
- `ConfluenceClient.getPageVersion` — `GET /rest/api/content/{id}?status=historical&version={n}&expand=body.storage,version,space`.
- `ConfluenceGateway.deletePage` / `ConfluenceClient.deletePage` — обычный `DELETE /rest/api/content/{id}`; ожидаемое поведение — перемещение в корзину, не purge.
- `DocumentUpdateService` — создание копии, baseline-check, Elicitation, CAS pending marker, обновление, проверка, аудит и очистка.
- `DocumentUpdateResult` — структурированный результат операций.
- MCP-инструменты `create_document_update` и `publish_document_update`.
- `pendingUpdate` валидируется в `DocumentMetadataValidator` и блокирует конфликтующие операции в `DocumentStatusService`, `PublicationService` и `PageService`.
- `get_document_metadata` возвращает `pending_update`, если операция не завершена.

## Контракт рабочей копии

`ai-document-update`:

- `schemaVersion=1`
- `updateId`
- `sourcePageId`
- `sourcePageVersion`
- `sourceTitle`
- `sourceContentSha256`
- `changeSummary`
- `createdAt`

Рабочая копия также имеет обычные `ai-document` и `ai-document-status-history`, чтобы существующий status workflow применялся без обхода проверок.

## Проверки baseline и перемещения

При создании рабочей копии сравнивается текущий заголовок и `body.storage` с исторической версией, указанной в `ai-document.currentPageVersion`. Если номер версии изменился, но содержимое совпадает, сервер синхронизирует только `currentPageVersion` через CAS. Если содержимое отличается, копия не создаётся: `SOURCE_CONTENT_CHANGED`.

При применении обновления сервер сравнивает текущую страницу с исторической версией, записанной в `ai-document-update.sourcePageVersion`. Разница только в родителе и номере версии допустима. Разница в заголовке или `body.storage` блокирует применение.

PUT основной страницы содержит `id`, `type`, `title`, `space`, `body.storage` и `version.number=current+1`. Поле `ancestors` намеренно отсутствует. Поэтому код не просит Confluence менять родителя. Если версия меняется после последнего чтения, HTTP 409 останавливает операцию; PUT вслепую не повторяется.

## Порядок применения

1. Проверить, что рабочая копия управляемая, имеет `ai-document-update`, статус `approved`, согласованную версию и валидную историю.
2. Проверить, что источник остаётся управляемой опубликованной страницей без pending-операций.
3. Проверить baseline исторической версии против текущего заголовка и `body.storage`.
4. Получить отдельное подтверждение `publish_document_update`.
5. Повторно прочитать рабочую копию и источник; убедиться, что identity/content копии не изменились после подтверждения. Parent-only move источника допустим.
6. CAS-установить `pendingUpdate` на источнике с `operationId` и `eventId`.
7. Выполнить один PUT без `ancestors`.
8. Повторно прочитать страницу и проверить версию, заголовок и `body.storage`.
9. Добавить событие `content_update` в `ai-document-status-history`, обновить `currentPageVersion`, `approvedPageVersion`, `approvedAt`, `updatedAt`, удалить принадлежащий операции `pendingUpdate` через CAS.
10. Выполнить DELETE рабочей копии и проверить, что GET возвращает 404.

## Ошибки и ограничения восстановления

- `SOURCE_CONTENT_CHANGED`: содержимое источника отличается от baseline; рабочая копия остаётся.
- `SOURCE_VERSION_CONFLICT`: Confluence вернул 409 на PUT; pending marker удаляется только после проверки ownership.
- `PARTIAL_FAILURE`: результат PUT неоднозначен, проверка/аудит/финализация не завершились; pending marker и рабочая копия сохраняются.
- `APPLIED_CLEANUP_FAILED`: основная страница обновлена и проверена, но DELETE рабочей копии не подтверждён. Это не означает, что применение содержимого не состоялось.

Автоматического retry PUT или recovery-инструмента нет. При сохранённом `pendingUpdate` требуется ручной разбор. Внешнее прямое редактирование Confluence не блокируется сервером; optimistic page version защищает от перезаписи при конкурентном изменении, произошедшем после последнего чтения.

## Тестирование в этой среде

- Все `src/main/java` исходники скомпилированы `javac --release 21` против имеющегося в архиве fat JAR.
- 9 сценариев `DocumentUpdateServiceTest` выполнены локальным тестовым harness: создание рабочей копии; reconciliation после version-only change; отказ при внешнем изменении; применение после перемещения родителя до и во время подтверждения; отказ при изменении копии во время подтверждения; decline без записей; cleanup failure.
- 37 тестов `ConfluenceClientTest` выполнены локальным тестовым harness, включая новые проверки исторического GET и DELETE endpoint.
- Это не официальный запуск JUnit/Surefire. В контейнере отсутствуют Maven и Maven Wrapper; попытка установить Maven не завершилась в доступное время. Следовательно, нельзя считать доказанным прохождение полного набора тестов или интеграционного профиля.
- Поведение исторического GET, PUT без `ancestors` и DELETE на реальном Confluence DC 8.2.3 не проверено. Это обязательные сценарии последующей интеграционной проверки до production-использования.

## Live integration test for working-copy creation

A real-Confluence integration test is available as
`src/test/java/org/example/ConfluenceCreateDocumentUpdateIT.java`.
It invokes `DocumentUpdateService.createDocumentUpdate` against an explicitly
configured, already-published managed document and verifies the resulting page,
all three content properties, status history, and the unchanged source page.

The test is included in the existing Maven `integration` profile and is gated by
`CONFLUENCE_INTEGRATION_TEST=true`. Configure these additional variables in the
shell that launches Maven:

- `CONFLUENCE_TEST_UPDATE_SOURCE_PAGE_ID`: ID of a managed document whose status
  is `published` and whose metadata/history are consistent.
- `CONFLUENCE_TEST_DRAFTS_PARENT_ID`: page ID of a drafts parent in the same space.

The test uses the normal `CONFLUENCE_BASE_URL` and `CONFLUENCE_TOKEN` settings.
It performs exactly one create call and never retries automatically. A successful
working copy is retained for inspection; a partially initialized copy is also
retained to preserve diagnostic evidence. The source page is read-only throughout.

Run it from PowerShell after setting the variables:

```powershell
$env:CONFLUENCE_INTEGRATION_TEST = "true"
$env:CONFLUENCE_TEST_UPDATE_SOURCE_PAGE_ID = "<published-page-id>"
$env:CONFLUENCE_TEST_DRAFTS_PARENT_ID = "<drafts-parent-page-id>"
mvn -Pintegration -Dit.test=ConfluenceCreateDocumentUpdateIT verify
```

Confluence HTTP failures continue to use a sanitized exception message for normal
application/MCP callers. The raw response body is retained only in a package-private
diagnostic accessor and printed by this integration test (truncated to 4,000
characters), alongside the HTTP status. The Authorization header is never logged.


## Confluence title uniqueness correction

Confluence rejects creating a second page with the same title in one space. The working copy therefore uses a unique `[update <8-char-id>]` suffix and stores that initial technical title in `ai-document-update.workingCopyInitialTitle`. On publication, an unchanged technical title is mapped back to the original `sourceTitle`; a user-edited working-copy title is applied as-is. The live integration test asserts this metadata and title distinction.
