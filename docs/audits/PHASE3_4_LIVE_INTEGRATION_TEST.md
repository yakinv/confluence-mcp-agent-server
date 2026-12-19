> **Исторический тестовый отчёт.** Публикационный workflow, описанный в этом отчёте, удалён 19.12.2026. Не использовать как описание текущего MCP API.

# Phase 3.4 — Live integration test: `ConfluencePublishDocumentIT`

## 1. Дата и версия Confluence

- **Дата запуска:** 2026-12-13, 10:11 (локальное время, +03:00)
- **Confluence:** Data Center 8.2.3 — версия указана по описанию окружения и **не подтверждена независимо**: эндпоинты `/rest/api/application-info` и `/rest/api/info` вернули 404 (см. раздел 8 «Ограничения»).
- **Базовый URL:** `http://localhost:8090`
- **Пользователь API:** `mcp-service` (по заголовку `X-AUSERNAME`)

## 2. Предварительные проверки

### 2.1 Переменные окружения

Все обязательные переменные установлены в конфигурации запуска IDEA (`.idea/workspace.xml`) и переданы в процесс Maven:

| Переменная | Значение |
|---|---|
| `CONFLUENCE_INTEGRATION_TEST` | `true` |
| `CONFLUENCE_BASE_URL` | `http://localhost:8090` |
| `CONFLUENCE_TOKEN` | установлен (в отчёт не выводится) |
| `CONFLUENCE_TEST_SPACE_KEY` | `MCPTEST` |
| `CONFLUENCE_TEST_TEMPLATES_ROOT_ID` | `2129921` |
| `CONFLUENCE_TEST_DRAFTS_PARENT_ID` | `1540126` |
| `CONFLUENCE_TEMPLATES_ROOT_ID` (production) | `1933313` |
| `CONFLUENCE_DRAFTS_PARENT_ID` (production) | `917505` |
| `CONFLUENCE_TEST_TEMPLATE_TYPE` | `test-document` |

### 2.2 Изоляция тестовых корней

Проверено через REST API до запуска записей:

| Корень | ID | Заголовок | Пространство |
|---|---|---|---|
| Тестовый каталог шаблонов | `2129921` | AI Document Templates | `MCPTEST` |
| Тестовый родитель черновиков | `1540126` | AI Drafts — Integration Tests | `MCPTEST` |
| Production-каталог шаблонов | `1933313` | Шаблоны документов для ИИ | `SPC` |
| Production-родитель черновиков | `917505` | Страницы ИИ | `SPC` |

- Оба тестовых корня существуют, являются страницами и принадлежат тестовому пространству `MCPTEST`.
- Ни один тестовый корень не совпадает ни с одним production-корнем (разные ID, разные пространства).
- Тест дополнительно выполняет `requireIsolatedTestRoots` (fails-closed): при отсутствии production-корней или совпадении — падает до любых записей. Проверка прошла.

## 3. Команда и итоговая статистика

Команда: `mvn -B -Pintegration verify` (без параллельного запуска, без повторов).

**Итог: BUILD SUCCESS, Total time 15.280 s**

- Unit-тесты (surefire): **417 run, 0 Failures, 0 Errors, 0 Skipped**
- Интеграционные (failsafe): **11 run, 0 Failures, 0 Errors, 0 Skipped**
- `ConfluencePublishDocumentIT`: **4 run, 0 Failures, 0 Errors, 0 Skipped, 3.215 s**

Прочие интеграционные тесты, выполненные в том же прогоне: `ConfluenceCreateDocumentIT`, `ConfluenceCreatePageIntegrationTest`, `ConfluenceUpdateDocumentIT`, `ConfluenceUpdateDocumentStatusIT`, `ConfluenceUpdatePageIntegrationTest`, `DocumentPreparationIntegrationTest`, `ListTemplatesToolIntegrationTest` — все пройдены.

## 4. Результаты четырёх сценариев

| # | Сценарий | Результат | Код |
|---|---|---|---|
| 1 | `publishesApprovedDocumentToAllowedTarget` | **PASS** (1.531 s) | `OK` |
| 2 | `rejectsUnknownTargetPageWithoutWrites` | **PASS** (0.693 s) | `TARGET_PAGE_NOT_FOUND` |
| 3 | `rejectsDeclinedConfirmationWithoutWrites` | **PASS** (0.983 s) | `DECLINED_BY_USER` |
| 4 | `rejectsTargetNotInAllowlist` | **PASS** (0.003 s) | `PUBLISH_TARGET_NOT_ALLOWED` |

## 5. ID созданных объектов

Все объекты созданы в тестовом пространстве `MCPTEST` и намеренно сохранены для ручного осмотра (тест не удаляет объекты, чьё владение он не может доказать).

| Сценарий | UUID запуска | Документ | Целевой родитель |
|---|---|---|---|
| 1 (happy path) | `72e5e597-cfeb-488a-8a5e-7470c99d3f97` | `3964946` | `3964945` |
| 2 (unknown target) | `728812f9-5966-4c52-bf74-8036ca5105f9` | `3964963` | — (целевой ID `9999999999`, отсутствие подтверждено намеренным 404 при подготовке сценария) |
| 3 (declined) | `c6a11996-0893-40a6-90dd-b70f3a927534` | `3964934` | `3964944` |
| 4 (not in allowlist) | — (объекты не создаются) | — | — |

Исходный родитель во всех сценариях — тестовый черновик-родитель `1540126`.

## 6. Подтверждённые изменения и проверки

### Сценарий 1 — успешная публикация (документ `3964946`)

Все пункты подтверждены и ассертами теста, и независимой проверкой REST API после запуска:

- **Результат публикации:** `success=true`, `code=OK`, `from_status=approved`, `to_status=published`; среди завершённых шагов есть `clear_pending_publication`.
- **Новый родитель:** `3964946` — прямой ребёнок `3964945` (полная пагинация `/child/page`); `ancestors` = `3964945`.
- **Отсутствие у старого родителя:** `3964946` не найден в `/child/page` родителя `1540126`.
- **Статус:** `status=published`, `publishedAt=2026-12-13T07:11:41.313031700Z` (валидный ISO-8601).
- **Версия страницы:** увеличена ровно на 1 (страница: `version.number=2`; `currentPageVersion=2` в свойстве).
- **История статусов** (свойство `ai-document-status-history`, 4 события):
  1. `— → draft`, actor `ai`, eventId `7c0bdd15-2708-4b2f-a58e-0f97e8605e28`
  2. `draft → review`, actor `ai`, eventId `583a273c-d9f5-4297-921e-a142a1917e61`
  3. `review → approved`, actor `user-confirmed`, eventId `b2cd1bee-8375-4fc8-910d-3da00d9df027`
  4. `approved → published`, actor `user-confirmed`, eventId `4ee8df80-0101-45cc-9bca-987dc02584fe` — совпадает с `result.event_id()` (ассерт теста).
- **`pendingPublication`:** отсутствует в свойстве `ai-document` после публикации.
- **Content Properties сохранены:**
  - `ai-document`: property id `3964947`, key `ai-document` — ID и key не изменились до/после перемещения;
  - `ai-document-status-history`: property id `3964948`, key `ai-document-status-history` — ID и key не изменились.
- **Вложения:** до и после перемещения список пуст (`0` записей) — см. ограничение в разделе 8.
- **`get_document_metadata`:** `is_managed_document=true`, `status=published`, `version_consistent=true`, `history_consistent=true`.

### Сценарий 2 — неизвестная целевая страница (документ `3964963`)

- `success=false`, `code=TARGET_PAGE_NOT_FOUND`.
- Целевой ID `9999999999` выбран тестом заранее: до использования его отсутствие подтверждено **намеренным** запросом `GET /rest/api/content/9999999999` → 404 (это часть подготовки сценария, а не сбой; 404 здесь — ожидаемый и требуемый исход, т.к. только он доказывает отсутствие страницы).
- Записей нет: статус остался `approved`, `pendingPublication` отсутствует, документ остался прямым ребёнком `1540126` (подтверждено `ancestors` и `/child/page`).

### Сценарий 3 — отказ в подтверждении (документ `3964934`, цель `3964944`)

- `success=false`, `code=DECLINED_BY_USER`, `confirmation_outcome=DECLINED_BY_USER`.
- Записей нет: статус `approved`, `pendingPublication` отсутствует, документ остался под `1540126` и не появился под `3964944`.

### Сценарий 4 — цель вне allowlist

- `success=false`, `code=PUBLISH_TARGET_NOT_ALLOWED`; отказ до любого обращения к Confluence, объекты не создавались.

## 7. Ошибки и неоднозначные результаты

Ошибок нет. Неоднозначных результатов (тайм-ауты, 5xx, повторные публикации) не было. Все **рабочие** HTTP-запросы в логах теста завершены 200; единственный 404 — это намеренная проверка отсутствия целевой страницы `9999999999` при подготовке сценария 2 (см. раздел 5), ожидаемый исход, а не ошибка. Повторных запусков не выполнялось.

## 8. Ограничения эксперимента

1. **Вложения:** проверка сохранности вложений выполнена на **пустом** списке (0 вложений до и после). Это не доказывает сохранность непустого набора вложений при перемещении.
2. **Версия Confluence:** подтверждена только по описанию окружения (DC 8.2.3); API-эндпоинты версии (`/rest/api/application-info`, `/rest/api/info`) вернули 404.
3. **Созданные объекты сохранены** в Confluence для ручного осмотра (ID в разделе 5) — тест намеренно их не удаляет.
4. Тест управляет бизнес-сервисами напрямую с контролируемым `UserConfirmationProvider`; живой MCP-клиент и реальный Elicitation в прогон не включались.
5. В рамках запуска не выполнялся commit и не изменялись production- и тестовый код.
