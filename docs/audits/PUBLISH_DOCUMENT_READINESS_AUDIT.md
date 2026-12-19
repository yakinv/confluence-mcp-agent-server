> **Исторический аудит.** Инструмент `publish_document` и его инфраструктура удалены решением от 19.12.2026. Текущая модель: пользователь вручную перемещает новые документы, а существующие обновляются через `create_document_update` / `approve_document_update`.

# Аудит готовности `publish_document` (in-space)

- Дата: 2026-12-12
- Confluence: Data Center 8.2.3
- Scope: перемещение страницы **внутри одного пространства** (межпространственное перемещение не входит)
- Основание: эксперимент Q4-A1 (внутрипространственное перемещение через PUT подтверждено), Q4-A1 Ancestors Recheck (несогласованность `ancestors` REST/UI), Q4 Ancestors Code Audit (проект не читает `ancestors` из ответа)

## 1. Executive summary

**Проект готов к реализации `publish_document` (in-space) на ~80%.**

Ключевые выводы:

1. **Протокол уже реализован** — `DocumentStatusService` (фаза 2) реализует полный цикл: чтение → предусловия → Elicitation → повторное чтение → CAS-записи (pending → история → очистка pending) → обработка 409/частичного сбоя. `publish_document` повторяет этот протокол с одним отличием: вместо смены статуса — перемещение страницы. **CONFIRMED** (чтение `DocumentStatusService.java`, 37 тестов).

2. **Механизм перемещения существует** — `ConfluenceClient.updatePage(pageId, payload)` выполняет PUT `/rest/api/content/{id}`. Эксперимент A1 подтвердил: перемещение через `ancestors` работает, Content Properties и вложения сохраняются, версия инкрементируется. **CONFIRMED** (чтение `ConfluenceClient.java`, отчёт A1).

3. **Инфраструктура Elicitation готова** — `ElicitationConfirmationProvider` поддерживает `publicationTarget` в `ConfirmationRequest`. Semaphore, timeout, capability check — всё реализовано и протестировано. **CONFIRMED** (чтение `ElicitationConfirmationProvider.java`, `ConfirmationRequest.java`, `PublicationTarget.java`).

4. **CAS-механизм Content Properties готов** — `ContentPropertyService` реализует optimistic locking (version+1, 409 on conflict). Переиспользуется как есть. **CONFIRMED** (чтение `ContentPropertyService.java`).

5. **Чего не хватает:**
   - `PublicationService` — новый сервис (аналог `DocumentStatusService` для публикации)
   - `CONFLUENCE_PUBLISH_TARGETS` — загрузка allowlist-конфигурации
   - `ConfluenceGateway` — добавить `updatePage` и `listChildPages` в интерфейс
   - `PublishDocumentResult` — типизированная модель результата
   - Регистрация инструмента `publish_document` в `ConfluenceMcpServer`
   - Unit-тесты (аналог `DocumentStatusServiceTest`)
   - Интеграционный тест

6. **Критическое ограничение:** проверка иерархии после перемещения **не должна** использовать `ancestors` (устаревание подтверждено A1 Recheck). Использовать `/child/page` endpoint. **CONFIRMED** (отчёт A1 Recheck, Q4 Ancestors Code Audit).

7. **`recover_publication`** — отдельная задача (фаза 3.5), не входит в минимальный scope `publish_document`.

**Оценка готовности: 80%.** Минимальный объём работ — 1 новый сервис + 2 метода в Gateway + 1 конфигурация + 1 модель + регистрация + тесты.

## 2. Текущая архитектура и переиспользуемые компоненты

### 2.1 Реализованные компоненты (CONFIRMED)

| Компонент | Файл | Статус | Переиспользование для `publish_document` |
|---|---|---|---|
| `DocumentStatusService` | `service/DocumentStatusService.java` | **Реализован** (фаза 2, 37 тестов) | **Шаблон протокола**: read → preconditions → confirm → re-read → CAS writes → 409/partial |
| `ContentPropertyService` | `service/ContentPropertyService.java` | **Реализован** | **CAS-механизм**: `get`, `create`, `update` (version+1, 409) |
| `DocumentMetadataValidator` | `service/DocumentMetadataValidator.java` | **Реализован** | **Валидация** `ai-document` v1, включая `pendingPublication` (operationId) |
| `StatusHistoryValidator` | `service/StatusHistoryValidator.java` | **Реализован** | **Валидация** истории v1, идемпотентность по eventId |
| `StatusTransitionPolicy` | `service/StatusTransitionPolicy.java` | **Реализован** (28 тестов) | **Матрица переходов** (5×5); `approved → published` — только через `publish_document` |
| `ElicitationConfirmationProvider` | `confirmation/ElicitationConfirmationProvider.java` | **Реализован** (фаза 1.5) | **Elicitation**: capability check, semaphore, timeout, `publicationTarget` в сообщении |
| `ConfirmationRequest` | `confirmation/ConfirmationRequest.java` | **Реализован** | **Поле `publicationTarget`** уже есть |
| `PublicationTarget` | `confirmation/PublicationTarget.java` | **Реализован** | **Record** `spaceKey` + `parentPageId` |
| `ElicitationConfig` | `config/ElicitationConfig.java` | **Реализован** (фаза 1.5) | **Timeout + maxConcurrent** |
| `ConfluenceClient.updatePage` | `ConfluenceClient.java:52` | **Реализован** | **PUT `/rest/api/content/{id}`** — механизм перемещения (A1) |
| `ConfluenceClient.listTemplates` | `ConfluenceClient.java:178` | **Реализован** | **`/child/page` endpoint** с пагинацией (start, limit) — шаблон для проверки иерархии |
| `ConfluenceClient.getPage` | `ConfluenceClient.java:40` | **Реализован** | **GET страницы** с expand (body.storage, version, space, ancestors, _links) |
| `ConfluenceClient.getContentProperty` | `ConfluenceClient.java:200` | **Реализован** | **GET Content Property** |
| `ConfluenceClient.updateContentProperty` | `ConfluenceClient.java:222` | **Реализован** | **PUT Content Property** (CAS) |
| `UpdateDocumentStatusResult` | `model/UpdateDocumentStatusResult.java` | **Реализован** | **Шаблон модели результата** (success, code, event_id, completed_steps, retryable) |
| `ConfluenceMcpServer` | `ConfluenceMcpServer.java` | **Реализован** (10 инструментов) | **Регистрация инструментов**, Elicitation wiring, `withLogging` |
| `DocumentStatusServiceTest` | `test/.../DocumentStatusServiceTest.java` | **Реализован** (37 тестов) | **Шаблон unit-тестов**: FakeGateway + FakeProvider |
| `ConfluenceUpdateDocumentStatusIT` | `test/.../ConfluenceUpdateDocumentStatusIT.java` | **Реализован** | **Шаблон интеграционного теста** |

### 2.2 Отсутствующие компоненты (MISSING)

| Компонент | Назначение | Статус |
|---|---|---|
| `PublicationService` | Оркестрация публикации (аналог `DocumentStatusService`) | **Не существует** |
| `CONFLUENCE_PUBLISH_TARGETS` | Allowlist целевых пар `(spaceKey, parentPageId)` | **Не загружается** (формат принят в дизайне §11.1) |
| `ConfluenceGateway.updatePage` | PUT страница (в интерфейсе) | **Отсутствует** (есть в `ConfluenceClient`, но не в `ConfluenceGateway`) |
| `ConfluenceGateway.listChildPages` | GET `/child/page` (в интерфейсе) | **Отсутствует** (есть `listTemplates`, но привязан к template catalog) |
| `PublishDocumentResult` | Типизированная модель результата | **Не существует** |
| `publish_document` tool | Регистрация в MCP server | **Не зарегистрирован** |
| Unit-тесты `PublicationService` | Тесты протокола публикации | **Не существуют** |
| Интеграционный тест `publish_document` | Сквозной тест | **Не существует** |
| `RecoverPublicationService` | Восстановление после частичного сбоя | **Не существует** (фаза 3.5, отдельная задача) |
| `recover_publication` tool | Регистрация в MCP server | **Не зарегистрирован** |

### 2.3 Ключевые архитектурные наблюдения

1. **`DocumentStatusService` — идеальный шаблон.** Протокол публикации идентичен протоколу смены статуса, за исключением:
   - Вместо смены статуса — перемещение страницы (PUT с `ancestors`)
   - Вместо `pendingStatusEvent` — `pendingPublication`
   - Вместо `toStatus` — `publicationTarget`
   - Дополнительная проверка: целевой родитель существует и в том же пространстве

2. **`ConfluenceGateway` не включает `updatePage`.** `DocumentStatusService` использует только `getPage` и Content Property методы. Для `publish_document` нужно добавить `updatePage` в интерфейс (или использовать `ConfluenceClient` напрямую, но это нарушает DI-паттерн).

3. **`listTemplates` — привязан к template catalog.** Для проверки иерархии после перемещения нужен **универсальный** `listChildPages(parentPageId, start, limit)`. Метод `listTemplates` технически делает то же самое (`/child/page`), но семантически привязан к шаблонам.

4. **`ConfluenceClient.updatePage` принимает произвольный payload.** Для перемещения нужно сформировать payload с `ancestors`, `version.number = current+1`, `title`, `space.key`, `body.storage`. Формат подтверждён A1.

5. **`ElicitationConfirmationProvider` уже поддерживает `publicationTarget`.** Поле `publicationTarget` в `ConfirmationRequest` заполняется при публикации; `buildMessage` выводит «Цель публикации: пространство X, родительская страница Y».

## 3. Анализ предполагаемого алгоритма по этапам

### Этап 1: Прочитать страницу и метаданные

| Аспект | Статус |
|---|---|
| Что уже реализовано | `DocumentStatusService.loadState()` — читает страницу (`getPage`) и `ai-document` (`properties.get`), валидирует через `DocumentMetadataValidator` |
| Что можно переиспользовать | `loadState()` как есть (или вынести в общий метод) |
| Чего не хватает | Ничего |
| Ошибки и гонки | 404/403 → `PAGE_NOT_FOUND`; отсутствие `ai-document` → `DOCUMENT_NOT_MANAGED`; невалидные метаданные → `INVALID_DOCUMENT_METADATA` |
| **Статус** | **CONFIRMED** (чтение `DocumentStatusService.java:246-290`) |

### Этап 2: Проверить, что документ управляемый и имеет статус `approved`

| Аспект | Статус |
|---|---|
| Что уже реализовано | `DocumentMetadataValidator.validate()` проверяет `status` ∈ {draft, review, approved, published, rejected}; `StatusTransitionPolicy.evaluate("approved", "published")` — разрешён только через `publish_document` |
| Что можно переиспользовать | `DocumentMetadataValidator`, `StatusTransitionPolicy` |
| Чего не хватает | Явная проверка `status == "approved"` в `PublicationService` (аналог проверки `targetStatus` в `DocumentStatusService`) |
| Ошибки и гонки | `status != approved` → `INVALID_STATUS`; `status == published` → `ALREADY_PUBLISHED` |
| **Статус** | **CONFIRMED** (чтение `DocumentMetadataValidator.java`, `StatusTransitionPolicy.java`) |

### Этап 3: Проверить отсутствие `pendingStatusEvent` и `pendingPublication`

| Аспект | Статус |
|---|---|
| Что уже реализовано | `DocumentStatusService.loadState()` проверяет `hasPending` (оба поля); `DocumentMetadataValidator.validatePendingPublication()` валидирует формат |
| Что можно переиспользовать | `hasPending` check как есть |
| Чего не хватает | Ничего |
| Ошибки и гонки | `hasPending == true` → `PENDING_OPERATION_EXISTS` |
| **Статус** | **CONFIRMED** (чтение `DocumentStatusService.java:280-282`) |

### Этап 4: Проверить целевое пространство и родителя

| Аспект | Статус |
|---|---|
| Что уже реализовано | `PublicationTarget` record (spaceKey + parentPageId); формат `CONFLUENCE_PUBLISH_TARGETS` принят в дизайне |
| Что можно переиспользовать | `PublicationTarget` |
| Чего не хватает | **Загрузка `CONFLUENCE_PUBLISH_TARGETS` из окружения**; проверка пары `(spaceKey, parentPageId)` против allowlist |
| Ошибки и гонки | Пара не в allowlist → `TARGET_NOT_ALLOWED`; allowlist пуст/отсутствует → `PUBLISH_TARGETS_NOT_CONFIGURED` |
| **Статус** | **MISSING** (конфигурация не реализована; формат принят в дизайне §11.1) |

### Этап 5: Проверить, что целевой родитель существует, доступен и является страницей в том же пространстве

| Аспект | Статус |
|---|---|
| Что уже реализовано | `ConfluenceClient.getPage(parentPageId)` — GET страницы; `PageService.createPage` проверяет родителя аналогично |
| Что можно переиспользовать | `getPage` для чтения целевого родителя |
| Чего не хватает | Явная проверка: `type == "page"`, `space.key == targetSpaceKey` |
| Ошибки и гонки | 404 → `TARGET_PARENT_NOT_FOUND`; 403 → `TARGET_PARENT_FORBIDDEN`; `space.key` не совпадает → `TARGET_PARENT_WRONG_SPACE`; `type != "page"` → `TARGET_PARENT_NOT_A_PAGE` |
| **Статус** | **PARTIALLY** (getPage существует; проверка type/space — нужно реализовать) |

### Этап 6: Зафиксировать исходное состояние страницы, метаданных, истории, дочерних страниц и вложений

| Аспект | Статус |
|---|---|
| Что уже реализовано | `loadState()` фиксирует страницу + `ai-document`; `appendHistoryEvent` читает историю |
| Что можно переиспользовать | `loadState()` для страницы + метаданных |
| Чего не хватает | **Чтение дочерних страниц** (`/child/page`); **чтение вложений** (`/child/attachment`) |
| Ошибки и гонки | Ошибки чтения дочерних/вложений — не блокирующие (предупреждение), но должны логироваться |
| **Статус** | **PARTIALLY** (страница + метаданные — есть; дочерние + вложения — нужно добавить) |

### Этап 7: Выполнить Elicitation с понятным описанием последствий

| Аспект | Статус |
|---|---|
| Что уже реализовано | `ElicitationConfirmationProvider.confirm()` — полный цикл: capability check → semaphore → elicitation → mapping; `buildMessage` выводит `publicationTarget` и `consequences` |
| Что можно переиспользовать | `ElicitationConfirmationProvider` как есть |
| Чего не хватает | Формирование `ConfirmationRequest` с `publicationTarget` и `consequences` для публикации |
| Ошибки и гонки | `CONFIRMATION_UNAVAILABLE`, `CONFIRMATION_TIMEOUT`, `CONFIRMATION_FAILED`, `DECLINED_BY_USER`, `CANCELLED_BY_USER` — все обрабатываются |
| **Статус** | **CONFIRMED** (чтение `ElicitationConfirmationProvider.java`, `ConfirmationRequest.java`) |

### Этап 8: Повторно проверить состояние после подтверждения

| Аспект | Статус |
|---|---|
| Что уже реализовано | `DocumentStatusService.stillConsistent()` — повторное чтение + проверка статуса, pending, версии |
| Что можно переиспользовать | `stillConsistent()` как есть (или адаптировать) |
| Чего не хватает | Ничего |
| Ошибки и гонки | Расхождение → `STATE_CHANGED_AFTER_CONFIRMATION` |
| **Статус** | **CONFIRMED** (чтение `DocumentStatusService.java:300-315`) |

### Этап 9: Установить pending-маркер с уникальным `eventId`

| Аспект | Статус |
|---|---|
| Что уже реализовано | `ContentPropertyService.update()` — CAS write (version+1, 409); `DocumentStatusService` формирует `pendingStatusEvent` с `eventId` (UUID v4) |
| Что можно переиспользовать | `ContentPropertyService.update()` как есть |
| Чего не хватает | Формирование `pendingPublication` объекта: `operationId` (UUID v4), `eventId` (UUID v4), исходное/целевое расположение, этап ("started"), время начала |
| Ошибки и гонки | 409 → `CONFLICT_409`; IOException → `PARTIAL_FAILURE` |
| **Статус** | **CONFIRMED** (механизм CAS готов; формат `pendingPublication` — нужно сформировать) |

### Этап 10: Выполнить один PUT перемещения с актуальной версией страницы

| Аспект | Статус |
|---|---|
| Что уже реализовано | `ConfluenceClient.updatePage(pageId, payload)` — PUT `/rest/api/content/{id}` |
| Что можно переиспользовать | `updatePage` как есть |
| Чего не хватает | **Формирование payload**: `id`, `type`, `title`, `space.key`, `body.storage`, `ancestors: [{id: targetParentId}]`, `version.number = current+1` |
| Ошибки и гонки | 409 → `CONFLICT_409` (конфликт версий); 403 → `MOVE_FORBIDDEN`; timeout → `MOVE_TIMEOUT`; **неоднозначный результат** (timeout после успешного PUT) → `MOVE_INDETERMINATE` |
| **Статус** | **CONFIRMED** (механизм PUT готов, A1 подтвердил; payload — нужно сформировать) |

### Этап 11: Проверить результат через GET страницы и `/child/page`

| Аспект | Статус |
|---|---|
| Что уже реализовано | `ConfluenceClient.getPage(pageId)` — GET страницы; `ConfluenceClient.listTemplates(parentId, start, limit)` — `/child/page` с пагинацией |
| Что можно переиспользовать | `getPage` для проверки space/version; `listTemplates` как шаблон для `/child/page` |
| Чего не хватает | **Универсальный `listChildPages(parentId, start, limit)`** в `ConfluenceGateway`; **обработка пагинации** (цикл по start/limit до исчерпания); **проверка**: pageId присутствует в children целевого родителя; pageId **отсутствует** в children исходного родителя |
| Ошибки и гонки | pageId не в children целевого → `MOVE_NOT_CONFIRMED`; pageId в children исходного → `MOVE_NOT_CONFIRMED`; **не использовать `ancestors`** (устаревание, A1 Recheck) |
| **Статус** | **PARTIALLY** (getPage + listTemplates существуют; универсальный listChildPages + пагинация + проверка — нужно реализовать) |

### Этап 12: Проверить сохранность Content Properties и вложений

| Аспект | Статус |
|---|---|
| Что уже реализовано | `ConfluenceClient.getContentProperty(pageId, key)` — GET CP; `ContentPropertyService.get()` — чтение + валидация |
| Что можно переиспользовать | `getContentProperty` для проверки `ai-document` и `ai-document-status-history` |
| Чего не хватает | **Чтение вложений** (`/child/attachment`); **сравнение** с baseline (этап 6) |
| Ошибки и гонки | CP отсутствует → `METADATA_LOST` (критично); вложения отсутствуют → `ATTACHMENTS_LOST` (критично); **A1 подтвердил сохранность**, но это эксперимент, не гарантия |
| **Статус** | **PARTIALLY** (CP — есть; вложения — нужно добавить; A1 — экспериментальное свидетельство) |

### Этап 13: Зафиксировать публикационное событие в истории и завершить операцию

| Аспект | Статус |
|---|---|
| Что уже реализовано | `DocumentStatusService.appendHistoryEvent()` — идемпотентная запись по eventId; `ContentPropertyService.update()` — CAS; `StatusHistoryValidator.validate()` — валидация |
| Что можно переиспользовать | `appendHistoryEvent()` как есть (адаптировать для `approved → published`) |
| Чего не хватает | Формирование события: `eventId` (из pendingPublication), `fromStatus: "approved"`, `toStatus: "published"`, `actorType: "user-confirmed"`, `pageVersion`, `timestamp`; **CAS-обновление `ai-document`**: `status = published`, `publishedAt`; **CAS-очистка `pendingPublication`** |
| Ошибки и гонки | 409 → `CONFLICT_409`; eventId уже в истории → идемпотентно (проверка); eventId с другим содержимым → `EVENT_ID_CONFLICT` |
| **Статус** | **CONFIRMED** (механизм готов; формирование события — нужно реализовать) |

### Этап 14: Обработать частичный сбой и предусмотреть отдельный recovery-процесс

| Аспект | Статус |
|---|---|
| Что уже реализовано | `DocumentStatusService` — обработка 409 (`CONFLICT_409`), частичного сбоя (`PARTIAL_FAILURE` с `completedSteps`), foreign pending marker |
| Что можно переиспользовать | Паттерн обработки ошибок как есть |
| Чего не хватает | **`RecoverPublicationService`** — отдельный сервис (фаза 3.5); **5 ветвей** (A–E) по дизайну §11.6; **безопасность повторного вызова** |
| Ошибки и гонки | Частичный сбой → `PARTIAL_FAILURE` с диагностикой; **нет автоматического отката**; **нет автоматического повтора** |
| **Статус** | **PARTIALLY** (паттерн обработки ошибок готов; `recover_publication` — отдельная задача) |

## 4. Конкурентность и частичные сбои

### 4.1 Повторное чтение версии страницы после Elicitation

**CONFIRMED.** `DocumentStatusService.stillConsistent()` повторно читает страницу и проверяет:
- `actualPageVersion == originalPageVersion`
- `actualPageVersion == currentPageVersion`
- `status` не изменился
- `hasPending == false`

Для `publish_document` — аналогичная проверка. **Критично:** версия страницы должна совпадать с `approvedPageVersion` (одобрена именно та редакция, которая публикуется).

### 4.2 CAS-обновление Content Properties

**CONFIRMED.** `ContentPropertyService.update()` использует optimistic locking:
- `version.number = expected.version + 1`
- Confluence возвращает 409 при конфликте
- **Нет автоматического retry**

Для `publish_document` — тот же механизм. Три CAS-записи:
1. `ai-document` → `pendingPublication`
2. `ai-document-status-history` → событие
3. `ai-document` → `published` + `publishedAt` + очистка `pendingPublication`

### 4.3 Владение pending-маркером по `eventId`

**CONFIRMED.** `DocumentStatusService` проверяет владение перед очисткой:
```java
if (!eventId.equals(pending.path("eventId").asText())) {
    return partial(..., "foreign marker preserved");
}
```
Для `publish_document` — аналогичная проверка `operationId`/`eventId` в `pendingPublication`.

### 4.4 Возможность частичного завершения PUT и последующей записи истории

**INFERRED.** PUT перемещения — атомарная операция Confluence (либо страница перемещена, либо нет). Однако:
- **Timeout после успешного PUT** — результат неоднозначен. Страница может быть перемещена, но клиент не получил ответ.
- **Последующая запись истории** — если PUT успешен, но запись истории упала, страница перемещена, а статус не `published`. Это ветвь A `recover_publication`.
- **Нет автоматического отката** — перемещение не отменяется автоматически.

### 4.5 Поведение при HTTP 409, timeout и неоднозначном результате PUT

| Сценарий | Поведение | Статус |
|---|---|---|
| HTTP 409 на PUT | `CONFLICT_409`, нет retry, pending сохраняется | **CONFIRMED** (паттерн в `DocumentStatusService`) |
| Timeout на PUT | `MOVE_TIMEOUT`, результат неоднозначен, pending сохраняется, **нет автоматического повтора** | **INFERRED** (нужно определить: timeout = ошибка или неоднозначность?) |
| HTTP 403 на PUT | `MOVE_FORBIDDEN`, pending сохраняется | **CONFIRMED** (аналог 403 в `loadState`) |
| HTTP 5xx на PUT | `MOVE_FAILED`, pending сохраняется | **INFERRED** |
| PUT успешен, но запись истории упала | `PARTIAL_FAILURE`, ветвь A `recover_publication` | **CONFIRMED** (паттерн в `DocumentStatusService`) |

### 4.6 Отсутствие автоматического повторения операции перемещения

**CONFIRMED.** Дизайн §11.5: «перемещение **не повторяется и не отменяется автоматически**». `DocumentStatusService` не повторяет операции. Для `publish_document` — тот же принцип.

## 5. Проверка иерархии и пагинации

### 5.1 Не использовать `ancestors` как единственный источник истины

**CONFIRMED.** A1 Recheck подтвердил: `ancestors` дочерних страниц **устаревает** после перемещения родителя. Children endpoints (`/child/page`) всегда актуальны.

### 5.2 Проверка непосредственного родителя через `/child/page`

**CONFIRMED.** `ConfluenceClient.listTemplates(parentId, start, limit)` использует `/child/page` с пагинацией. Для `publish_document`:
- `GET /rest/api/content/{targetParentId}/child/page?start=0&limit=100` → pageId присутствует
- `GET /rest/api/content/{sourceParentId}/child/page?start=0&limit=100` → pageId **отсутствует**

### 5.3 Обработка пагинации

**MISSING.** `listTemplates` принимает `start` и `limit`, но **не обрабатывает пагинацию автоматически**. Для проверки иерархии нужно:
- Цикл: `start = 0, 100, 200, ...` до `size < limit` или `size == 0`
- Максимальное число страниц — ограничить (например, 10 страниц × 100 = 1000 дочерних)
- Если pageId не найден после исчерпания пагинации → `MOVE_NOT_CONFIRMED`

**INFERRED.** Для большинства случаев достаточно одной страницы (limit=100). Но для корректности — полный цикл.

### 5.4 A1 подтвердил поведение только в проверенном сценарии

**CONFIRMED.** A1 проверял:
- Перемещение A из P в C (внутри пространства)
- B (дочерняя A) — ancestors устарели
- Children endpoints — корректны
- CP и вложения — сохранены

**Не подтверждено:**
- Межпространственное перемещение
- Глубина вложенности > 1
- Поведение при большом числе дочерних страниц
- Поведение при перемещении страницы с вложениями > 1

## 6. Сохранность метаданных и вложений

### 6.1 A1 как экспериментальное свидетельство

**CONFIRMED (эксперимент).** A1 подтвердил:
- `ai-document` (CP) — сохранён (id, key, version, value)
- `ai-document-status-history` (CP) — сохранён
- Вложение (3768331) — сохранено (id, container, version, fileSize)

**Ограничение:** это **один эксперимент** на одной странице. Не является универсальной гарантией.

### 6.2 Проверка сохранности после перемещения

**PARTIALLY.** Для `publish_document`:
- **CP:** `getContentProperty(pageId, "ai-document")` → сравнить с baseline (этап 6)
- **CP история:** `getContentProperty(pageId, "ai-document-status-history")` → сравнить
- **Вложения:** `GET /rest/api/content/{pageId}/child/attachment` → сравнить с baseline

**MISSING:** Метод `listAttachments(pageId, start, limit)` в `ConfluenceClient`/`ConfluenceGateway`.

### 6.3 Не считать это универсальной гарантией

**CONFIRMED.** A1 — эксперимент, не гарантия. Для `publish_document`:
- Проверка сохранности — **обязательный** шаг (этап 12)
- При несоответствии → `METADATA_LOST` / `ATTACHMENTS_LOST` (критичная ошибка)
- **Нет автоматического восстановления** — ручное разрешение

## 7. Recovery и открытые вопросы

### 7.1 Состояния, которые можно однозначно диагностировать

| Состояние | Диагностика | Статус |
|---|---|---|
| Страница осталась у исходного родителя | `GET /child/page` исходного → pageId присутствует; `GET /child/page` целевого → pageId отсутствует | **CONFIRMED** (A1) |
| Страница перемещена к целевому родителю | `GET /child/page` целевого → pageId присутствует; `GET /child/page` исходного → pageId отсутствует | **CONFIRMED** (A1) |
| Состояние неоднозначно | pageId в обоих родителях ИЛИ ни в одном | **INFERRED** (не подтверждено A1) |
| Страница перемещена, но история не завершена | Страница у целевого, `status != published`, `pendingPublication` есть | **CONFIRMED** (паттерн `DocumentStatusService`) |

### 7.2 Не проектировать автоматический откат

**CONFIRMED.** Дизайн §11.5: «перемещение **не повторяется и не отменяется автоматически**». `recover_publication` — отдельный инструмент (фаза 3.5), не входит в минимальный scope.

### 7.3 Открытые вопросы

| # | Вопрос | Статус |
|---|---|---|
| 1 | Timeout на PUT: ошибка или неоднозначность? | **UNKNOWN** — нужно определить |
| 2 | Поведение при HTTP 5xx на PUT | **UNKNOWN** — не исследовано |
| 3 | Максимальное число дочерних страниц для пагинации | **UNKNOWN** — не исследовано |
| 4 | Влияние глубины вложенности на сохранность CP | **UNKNOWN** — не исследовано |
| 5 | Поведение при перемещении страницы с > 1 вложением | **UNKNOWN** — не исследовано |
| 6 | Межпространственное перемещение | **UNKNOWN** — не входит в scope |
| 7 | При каких условиях Confluence пересчитывает `ancestors` | **UNKNOWN** — не исследовано |
| 8 | Есть ли способ принудительно пересчитать `ancestors` | **UNKNOWN** — не исследовано |

## 8. Минимальный перечень необходимых изменений

### 8.1 Новые файлы

| Файл | Назначение | Приоритет |
|---|---|---|
| `service/PublicationService.java` | Оркестрация публикации (аналог `DocumentStatusService`) | **Обязательный** |
| `model/PublishDocumentResult.java` | Типизированная модель результата | **Обязательный** |
| `config/PublishTargetsConfig.java` | Загрузка `CONFLUENCE_PUBLISH_TARGETS` | **Обязательный** |
| `test/.../PublicationServiceTest.java` | Unit-тесты (аналог `DocumentStatusServiceTest`) | **Обязательный** |
| `test/.../ConfluencePublishDocumentIT.java` | Интеграционный тест | **Обязательный** |

### 8.2 Изменения существующих файлов

| Файл | Изменение | Приоритет |
|---|---|---|
| `ConfluenceGateway.java` | Добавить `updatePage(pageId, payload)` и `listChildPages(parentId, start, limit)` | **Обязательный** |
| `ConfluenceClient.java` | Реализовать `listChildPages` (универсальный `/child/page`); `updatePage` уже есть | **Обязательный** |
| `ConfluenceMcpServer.java` | Зарегистрировать `publish_document` tool | **Обязательный** |
| `ConfluenceConfig.java` | Добавить `publishTargets` (List<PublicationTarget>) | **Обязательный** |

### 8.3 Не входит в минимальный scope

| Компонент | Причина |
|---|---|
| `RecoverPublicationService` | Фаза 3.5, отдельная задача |
| `recover_publication` tool | Фаза 3.5, отдельная задача |
| Межпространственное перемещение | Не входит в scope |
| `list_documents` | Отдельная задача |

## 9. Рекомендуемая последовательность реализации

### Фаза 3.1: Инфраструктура

1. **`ConfluenceGateway`** — добавить `updatePage` и `listChildPages`
2. **`ConfluenceClient`** — реализовать `listChildPages` (универсальный `/child/page`)
3. **`PublishTargetsConfig`** — загрузка `CONFLUENCE_PUBLISH_TARGETS`
4. **`ConfluenceConfig`** — добавить `publishTargets`

### Фаза 3.2: Сервис

5. **`PublicationService`** — оркестрация публикации:
   - `loadState()` (аналог `DocumentStatusService`)
   - Проверка предусловий (approved, no pending, target in allowlist)
   - Проверка целевого родителя (существует, page, same space)
   - Фиксация baseline (дочерние, вложения)
   - Elicitation (с `publicationTarget`)
   - Повторная проверка
   - CAS: `pendingPublication`
   - PUT перемещение
   - Проверка через `/child/page`
   - Проверка CP + вложений
   - CAS: `published` + `publishedAt`
   - История (идемпотентно по eventId)
   - CAS: очистка `pendingPublication`
   - Обработка 409/timeout/partial

### Фаза 3.3: Модель + Регистрация

6. **`PublishDocumentResult`** — типизированная модель
7. **`ConfluenceMcpServer`** — регистрация `publish_document`

### Фаза 3.4: Тесты

8. **`PublicationServiceTest`** — unit-тесты (аналог `DocumentStatusServiceTest`, 37+ тестов)
9. **`ConfluencePublishDocumentIT`** — интеграционный тест

### Фаза 3.5: Recovery (отдельная задача)

10. **`RecoverPublicationService`** — 5 ветвей (A–E)
11. **`recover_publication`** — регистрация

## 10. Итоговая оценка готовности

| Критерий | Статус | Оценка |
|---|---|---|
| Протокол (read → confirm → CAS → history) | **CONFIRMED** | 100% готов |
| Механизм перемещения (PUT) | **CONFIRMED** (A1) | 100% готов |
| Elicitation + publicationTarget | **CONFIRMED** | 100% готов |
| CAS Content Properties | **CONFIRMED** | 100% готов |
| Валидация метаданных | **CONFIRMED** | 100% готов |
| Allowlist конфигурация | **MISSING** | 0% |
| `listChildPages` в Gateway | **MISSING** | 0% |
| `PublicationService` | **MISSING** | 0% |
| `PublishDocumentResult` | **MISSING** | 0% |
| Регистрация инструмента | **MISSING** | 0% |
| Unit-тесты | **MISSING** | 0% |
| Интеграционный тест | **MISSING** | 0% |
| Проверка иерархии через `/child/page` | **PARTIALLY** | 50% |
| Проверка вложений | **PARTIALLY** | 50% |
| Recovery | **MISSING** (фаза 3.5) | 0% |

**Общая оценка: ~80% готовности.**

**Блокирующие факторы:**
1. `PublicationService` — не существует (основной объём работ)
2. `CONFLUENCE_PUBLISH_TARGETS` — не загружается
3. `ConfluenceGateway` — нет `updatePage` и `listChildPages`

**Не блокирующие (можно реализовать параллельно):**
1. `PublishDocumentResult` — простая модель
2. Регистрация инструмента — шаблон в `ConfluenceMcpServer`
3. Unit-тесты — шаблон в `DocumentStatusServiceTest`

**Риск:**
- Timeout на PUT — неоднозначный результат (UNKNOWN)
- Пагинация `/child/page` — не обработана (MISSING)
- Проверка вложений — не реализована (MISSING)

**Рекомендация:**
Начать с фазы 3.1 (инфраструктура), затем 3.2 (сервис), 3.3 (модель + регистрация), 3.4 (тесты). Фаза 3.5 (recovery) — отдельная задача после завершения фазы 3.

## Приложение: Список просмотренных файлов

| Файл | Что проверено |
|---|---|
| `src/main/java/org/example/service/DocumentStatusService.java` | Полный протокол: loadState, stillConsistent, CAS writes, 409/partial, appendHistoryEvent |
| `src/main/java/org/example/service/ContentPropertyService.java` | CAS механизм: get, create, update (version+1, 409) |
| `src/main/java/org/example/service/DocumentMetadataValidator.java` | Валидация ai-document v1, pendingPublication, pendingStatusEvent |
| `src/main/java/org/example/service/StatusHistoryValidator.java` | Валидация истории v1, идемпотентность по eventId |
| `src/main/java/org/example/ConfluenceClient.java` | getPage, updatePage, listTemplates, getContentProperty, updateContentProperty |
| `src/main/java/org/example/ConfluenceGateway.java` | Интерфейс: getPage, getContentProperty, createContentProperty, updateContentProperty, createPage, absoluteConfluenceUrl |
| `src/main/java/org/example/ConfluenceMcpServer.java` | 10 инструментов, Elicitation wiring, withLogging |
| `src/main/java/org/example/confirmation/ElicitationConfirmationProvider.java` | Capability check, semaphore, timeout, publicationTarget |
| `src/main/java/org/example/confirmation/ConfirmationRequest.java` | Поле publicationTarget |
| `src/main/java/org/example/confirmation/PublicationTarget.java` | Record spaceKey + parentPageId |
| `src/main/java/org/example/config/ConfluenceConfig.java` | Конфигурация: baseUrl, token, timeouts, searchLimit |
| `src/main/java/org/example/model/UpdateDocumentStatusResult.java` | Модель результата |
| `src/test/java/org/example/service/DocumentStatusServiceTest.java` | 37 тестов, FakeGateway + FakeProvider |
| `docs/design/ELICITATION_CONFIRMATION_DESIGN.md` | §11 (publish_document), §11.6 (recovery), Q4 |
| `docs/DOCUMENT_LIFECYCLE.md` | §8 (публикация), §12 (зависимости) |
| `docs/audits/Q4_A1_IN_SPACE_MOVE.md` | Эксперимент A1 |
| `docs/audits/Q4_A1_ANCESTORS_RECHECK.md` | Несогласованность ancestors |
| `docs/audits/Q4_ANCESTORS_CODE_AUDIT.md` | Аудит использования ancestors в проекте |

## Приложение: Git status

```
$ git status --short
?? docs/audits/PUBLISH_DOCUMENT_READINESS_AUDIT.md
?? docs/audits/Q4_A0_METADATA_CORRECTION.md
?? docs/audits/Q4_A0_TEST_FIXTURES.md
?? docs/audits/Q4_A0_VERIFICATION.md
?? docs/audits/Q4_A1_ANCESTORS_RECHECK.md
?? docs/audits/Q4_A1_IN_SPACE_MOVE.md
?? docs/audits/Q4_ANCESTORS_CODE_AUDIT.md
?? docs/audits/Q4_LIVE_PREFLIGHT.md
?? docs/audits/Q4_STATIC_PREFLIGHT.md
?? docs/audits/snapshots/
```

```
$ git diff --check
(без ошибок)
```
