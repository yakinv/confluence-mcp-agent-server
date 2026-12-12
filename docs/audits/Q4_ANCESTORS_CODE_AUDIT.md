# Q4 — Read-only аудит использования `ancestors` в проекте

- Дата: 2026-12-12
- Confluence: Data Center 8.2.3
- Контекст: эксперимент A1 выявил несогласованность `ancestors` REST/UI после перемещения страницы

## 1. Executive summary

**Проект НЕ читает `ancestors` из ответа Confluence в production-коде.** Поле `ancestors` используется только:
1. В `expand`-параметре `getPage` (запрашивается, но не читается вызывающими)
2. В payload создания страницы (записывается как массив из одного родителя)
3. В одном интеграционном тесте (`hasAncestor`) — читается для проверки создания

**Вывод:** обнаруженное в A1 расхождение `ancestors` REST/UI **не влияет на текущий код проекта**. Однако для будущего `publish_document` (шаг 7: «проверить фактическое расположение») **нельзя использовать `ancestors`** — нужно использовать `/child/page` endpoint.

## 2. Все найденные использования `ancestors`

### 2.1 Production-код (src/main/java)

| Файл | Строка | Направление | Назначение | Читает/пишет | Влияние на родителя | Влияние на иерархию | Влияние на публикацию |
|---|---|---|---|---|---|---|---|
| `ConfluenceClient.java` | 41 | **Читает** (expand) | Запрашивает `ancestors` в GET-ответе | Читает (но вызывающие не используют) | Нет | Нет | Нет |
| `DocumentCreationService.java` | 272 | **Пишет** (payload) | Формирует `ancestors` при создании страницы | Пишет | Да (указывает родителя) | Нет | Нет (создание, не публикация) |
| `PageService.java` | 86–87 | **Пишет** (payload) | Формирует `ancestors` при создании страницы | Пишет | Да (указывает родителя) | Нет | Нет (создание, не публикация) |

**Ключевой факт:** ни один production-код **не читает** `ancestors` из ответа Confluence для определения родителя или проверки иерархии.

### 2.2 Тесты (src/test/java)

| Файл | Строка | Направление | Назначение |
|---|---|---|---|
| `ConfluenceCreateDocumentIT.java` | 149, 238–250 | **Читает** | `hasAncestor()` — проверяет, что созданная страница находится под drafts parent. **Интеграционный тест** (только при `CONFLUENCE_INTEGRATION_TEST=true`) |
| `DocumentCreationServiceTest.java` | 427 | **Читает** (payload) | Проверяет, что payload создания содержит правильный `ancestors[0].id` |
| `PageServiceTest.java` | 82, 95 | **Читает** (payload) | Проверяет, что payload создания содержит `ancestors:[{"id":"123"}]` |

**Ключевой факт:** единственный тест, читающий `ancestors` из **ответа** Confluence — `ConfluenceCreateDocumentIT.hasAncestor`. Он проверяет **создание** (не перемещение), поэтому не подвержен эффекту устаревших `ancestors` после move.

### 2.3 Документация

| Файл | Строка | Контекст |
|---|---|---|
| `docs/design/ELICITATION_CONFIRMATION_DESIGN.md` | 444 | Кандидатный механизм перемещения: PUT с `space.key` + `ancestors` |
| `docs/design/ELICITATION_CONFIRMATION_DESIGN.md` | 623 | Механизм не проверен, блокирует фазу 3 |
| `docs/design/ELICITATION_CONFIRMATION_DESIGN.md` | 667 | A11: механизм верифицируется до реализации |
| `docs/design/ELICITATION_PHASE1_PLAN.md` | 293 | Q4 блокирует `publish_document` |

## 3. Анализ ключевых сервисов

### 3.1 PageService

- **Создание страницы** (`createPage`): читает родителя через `getPage(parentId)` → `parent.path("id")` и `parent.path("space").path("key")`. **Не читает `ancestors`.**
- **Обновление страницы** (`updatePage`): читает `title`, `space.key`, `version.number`. **Не читает `ancestors`.**
- **Формирование payload**: `ancestors.addObject().put("id", parentId)` — один родитель.

### 3.2 DocumentCreationService

- **Создание документа**: читает шаблон через `getPage(templateId)` → `id`, `version.number`. **Не читает `ancestors`.**
- **Чтение метаданных** (`getDocumentMetadata`): читает `version.number`. **Не читает `ancestors`.**
- **Формирование payload**: `pagePayload.putArray("ancestors").addObject().put("id", parentId)` — один родитель.

### 3.3 DocumentStatusService

- **Чтение состояния** (`loadState`): читает `version.number`. **Не читает `ancestors`.**

### 3.4 ConfluenceClient

- **`getPage`**: запрашивает `ancestors` в expand, но **не парсит** их. Возвращает сырой JSON.
- **`listTemplates`**: использует `/child/page` endpoint — **корректный способ** получения дочерних страниц.
- **`listPages`**: использует `/rest/api/content?spaceKey=...` — список страниц пространства, не детей конкретной страницы.
- **Нет метода** «получить детей произвольной страницы» (кроме `listTemplates`, привязанного к template catalog root).

### 3.5 ConfluenceGateway

- Интерфейс: `getPage`, `getContentProperty`, `createContentProperty`, `updateContentProperty`, `createPage`, `absoluteConfluenceUrl`.
- **Нет метода** для получения детей страницы.
- **Нет метода** для перемещения страницы.

### 3.6 MCP tools (ConfluenceMcpServer)

- `get_page` (строка 218): вызывает `client.getPage(pageId)` → возвращает сырой JSON. **Не извлекает `ancestors`.**
- `get_page_template` (строка 253): вызывает `client.getPage(templatePageId)` → возвращает сырой JSON. **Не извлекает `ancestors`.**
- `list_templates`: вызывает `client.listTemplates(...)` → использует `/child/page`. **Корректно.**
- **Нет инструмента** для получения детей произвольной страницы.

## 4. Анализ влияния на `publish_document`

### 4.1 Критический шаг: проверка расположения после перемещения

Дизайн §11.4 шаг 7:
> «Проверить фактическое расположение: GET страницы — space.key и цепочка родителей совпадают с целью; при несоответствии операция НЕ считается завершённой.»

**Проблема:** если реализация использует `ancestors` для проверки «цепочки родителей», она получит **устаревшие данные** (показаны в A1: B ancestors указывают на P, хотя A теперь под C).

**Решение:** использовать `/child/page` endpoint для проверки, что целевой родитель содержит страницу. Это **корректный** способ (подтверждён в A1: children endpoints всегда актуальны).

### 4.2 Какие проверки можно выполнить через `children`

| Проверка | Метод | Корректность |
|---|---|---|
| Страница является дочерней целевого родителя | `GET /rest/api/content/{targetParentId}/child/page` → ищем `pageId` в результатах | **КОРРЕКТНО** (подтверждено A1) |
| Страница НЕ является дочерней исходного родителя | `GET /rest/api/content/{sourceParentId}/child/page` → `pageId` отсутствует | **КОРРЕКТНО** (подтверждено A1) |
| Дочерние страницы перемещённой страницы сохранены | `GET /rest/api/content/{pageId}/child/page` → сравниваем с baseline | **КОРРЕКТНО** (подтверждено A1) |

### 4.3 Можно ли проверить непосредственного родителя без `ancestors`

**Да.** Через `/child/page` endpoint целевого родителя:
```
GET /rest/api/content/{targetParentId}/child/page?limit=100
→ проверить, что pageId присутствует в результатах
```

Это **надёжнее** чем `ancestors`, потому что:
- `children` всегда актуальны (подтверждено A1)
- `ancestors` могут быть устаревшими (подтверждено A1)

### 4.4 Какие проверки требуют чтения страницы-родителя

| Проверка | Метод |
|---|---|
| Родитель существует и доступен | `GET /rest/api/content/{targetParentId}` → HTTP 200 |
| Родитель в нужном пространстве | `GET /rest/api/content/{targetParentId}` → `space.key` == целевому |
| Родитель — страница (не attachment) | `GET /rest/api/content/{targetParentId}` → `type` == "page" |

### 4.5 Может ли устаревший `ancestors` привести к ошибке

| Сценарий | Риск | Вероятность |
|---|---|---|
| Неверная проверка расположения после move | **ДА** — если использовать `ancestors` | Высокая (подтверждено A1) |
| Неверный выбор целевого родителя | **НЕТ** — выбор делается до move, не по `ancestors` | Низкая |
| Некорректное восстановление (recover_publication) | **ДА** — если диагностика использует `ancestors` | Высокая (подтверждено A1) |
| Ошибочная проверка предусловий | **НЕТ** — предусловия не используют `ancestors` | Низкая |

### 4.6 Можно ли обойти ограничение без изменения данных иерархии

**Да.** Использовать `/child/page` endpoint вместо `ancestors` для всех проверок иерархии. Это не требует изменения данных иерархии в Confluence.

## 5. Минимальные рекомендации

### 5.1 Обязательные проверки перед перемещением

1. **Целевой родитель существует и доступен:** `GET /rest/api/content/{targetParentId}` → HTTP 200
2. **Целевой родитель в нужном пространстве:** `space.key` == целевому
3. **Целевой родитель — страница:** `type` == "page"
4. **Дочерние страницы и вложения перечислены:** `GET /rest/api/content/{pageId}/child/page` + `GET /rest/api/content/{pageId}/child/attachment`

### 5.2 Обязательные проверки после перемещения

1. **Страница является дочерней целевого родителя:** `GET /rest/api/content/{targetParentId}/child/page` → `pageId` присутствует
2. **Страница НЕ является дочерней исходного родителя:** `GET /rest/api/content/{sourceParentId}/child/page` → `pageId` отсутствует
3. **Дочерние страницы сохранены:** `GET /rest/api/content/{pageId}/child/page` → совпадает с baseline
4. **Вложения сохранены:** `GET /rest/api/content/{pageId}/child/attachment` → совпадает с baseline
5. **Space и version корректны:** `GET /rest/api/content/{pageId}` → `space.key`, `version.number`

### 5.3 Проверки, которые нельзя строить только на `ancestors`

- **Проверка непосредственного родителя** — использовать `/child/page` целевого родителя
- **Проверка цепочки родителей** — использовать `/child/page` на каждом уровне (или только непосредственного родителя, если этого достаточно)
- **Диагностика в recover_publication** — использовать `/child/page`, не `ancestors`

### 5.4 Необязательные дополнительные проверки

- **Сравнение `ancestors` с ожидаемой цепочкой** — можно добавить как **дополнительную** проверку, но **не как основную** (может дать ложный негатив из-за устаревших данных)
- **Проверка через веб-интерфейс** — не рекомендуется для автоматизации (требует парсинга HTML)

### 5.5 Минимальное изменение алгоритма

**Текущий дизайн (§11.4 шаг 7):**
> «GET страницы — space.key и цепочка родителей совпадают с целью»

**Рекомендуемая формулировка:**
> «GET страницы — space.key совпадает с целью; `GET /rest/api/content/{targetParentId}/child/page` — pageId присутствует в результатах; `GET /rest/api/content/{sourceParentId}/child/page` — pageId отсутствует»

Это **минимальное** изменение: замена «цепочка родителей» на проверку через `/child/page`.

## 6. Открытые вопросы и UNKNOWN

| # | Вопрос | Статус |
|---|---|---|
| 1 | При каких условиях Confluence пересчитывает `ancestors` дочерних страниц? | **UNKNOWN** — не исследовано |
| 2 | Влияет ли межпространственное перемещение на `ancestors`? | **UNKNOWN** — не исследовано (A1 — только внутри пространства) |
| 3 | Влияет ли глубина вложенности на устаревание `ancestors`? | **UNKNOWN** — A1 проверял только 1 уровень (B под A) |
| 4 | Есть ли другие поля, которые могут быть устаревшими после move? | **UNKNOWN** — не исследовано |
| 5 | Влияет ли устаревание `ancestors` на поиск (search)? | **UNKNOWN** — не исследовано |
| 6 | Есть ли способ принудительно пересчитать `ancestors`? | **UNKNOWN** — не исследовано |

## 7. Вывод: блокирует ли проблема реализацию публикации

**НЕТ, не блокирует.**

**Обоснование:**
1. Текущий код проекта **не читает** `ancestors` из ответа — проблема не влияет на существующий код.
2. Для `publish_document` можно использовать `/child/page` endpoint для проверки иерархии — это **корректный** и **надёжный** способ.
3. Минимальное изменение алгоритма: заменить «цепочка родителей» на проверку через `/child/page`.
4. Устаревание `ancestors` — это **ограничение Confluence DC 8.2.3**, а не блокирующая проблема для реализации `publish_document`.

**Условия:**
- Реализация `publish_document` должна использовать `/child/page` для проверки иерархии, **не** `ancestors`.
- Интеграционный тест `ConfluenceCreateDocumentIT.hasAncestor` безопасен (проверяет создание, не перемещение).
- Межпространственное перемещение (сценарий B) **не исследовано** — требует отдельного эксперимента.

## 8. Список просмотренных файлов

| Файл | Что проверено |
|---|---|
| `src/main/java/org/example/ConfluenceClient.java` | `getPage` (expand), `listPages`, `listTemplates`, все public методы |
| `src/main/java/org/example/ConfluenceGateway.java` | Интерфейс, все методы |
| `src/main/java/org/example/service/PageService.java` | `createPage`, `updatePage`, использование `getPage` |
| `src/main/java/org/example/service/DocumentCreationService.java` | `readPage`, `getDocumentMetadata`, формирование payload |
| `src/main/java/org/example/service/DocumentStatusService.java` | `loadState`, использование `getPage` |
| `src/main/java/org/example/ConfluenceMcpServer.java` | `get_page`, `get_page_template`, `list_templates` |
| `src/test/java/org/example/ConfluenceCreateDocumentIT.java` | `hasAncestor` |
| `src/test/java/org/example/DocumentCreationServiceTest.java` | Проверка payload |
| `src/test/java/org/example/PageServiceTest.java` | Проверка payload |
| `docs/design/ELICITATION_CONFIRMATION_DESIGN.md` | §11 (publish_document), §12, Q4 |
| `docs/design/ELICITATION_PHASE1_PLAN.md` | Q4 |
