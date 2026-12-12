# Q4 — Static Preflight перед живым экспериментом

- Дата: 2026-12-12
- Статус: read-only исследование (Confluence выключен, REST-запросы не выполнялись)
- Связанный документ: `docs/audits/Q4_STATIC_RESEARCH.md` (статус Q4: **PARTIALLY VERIFIED**)
- Статусы утверждений: **CONFIRMED** (подтверждено исходниками/документацией проекта), **INFERRED** (логический вывод), **UNKNOWN** (нельзя установить статически)

## 1. Executive summary

Существующий код проекта покрывает основные операции, необходимые для эксперимента Q4: чтение страницы с нужными `expand` (`getPage`), PUT-обновление страницы (`updatePage`), чтение/создание/обновление Content Properties, создание страниц (`createPage`) и перечисление дочерних страниц (`listTemplates`). **Не реализованы** операции с вложениями и с пространствами — для них потребуется отдельный HTTP-клиент (например, curl), что технически возможно.

В локальных материалах проекта (README, интеграционные тесты) подтверждено **одно** тестовое пространство `MCPTEST` с двумя известными родительскими страницами (`2129921` — каталог шаблонов, `1540126` — корень черновиков). Пространства `TEST_SPACE_1` и `TEST_SPACE_2` из плана эксперимента (раздел 9 `Q4_STATIC_RESEARCH.md`) — **плейсхолдеры**, не подтверждённые ни в исходниках, ни в документации. Второе тестовое пространство для сценария B в локальных материалах **не найдено**.

**Итоговая оценка: подготовка сценария A технически возможна (READY TO PREPARE); разрешение на выполнение PUT не дано; сценарий B требует предоставления второго тестового пространства пользователем (NOT READY до подтверждения).**

## 2. Проверенная конфигурация проекта

### 2.1. Обязательные параметры

| Параметр | Тип | Статус | Основание |
|---|---|---|---|
| `CONFLUENCE_BASE_URL` | абсолютный HTTP(S)-URL без креденшелов, query и fragment | **CONFIRMED** (обязательна) | `ConfluenceConfig.fromEnvironment()`, `requiredEnv` |
| `CONFLUENCE_TOKEN` | Bearer-токен (PAT), без пробельных символов | **CONFIRMED** (обязательна) | `ConfluenceConfig.fromEnvironment()`, `ConfluenceClient` строка 31 |

### 2.2. Параметры со значениями по умолчанию

| Параметр | По умолчанию | Диапазон | Статус |
|---|---|---|---|
| `CONFLUENCE_CONNECT_TIMEOUT_SECONDS` | 10 | ≥ 1 | **CONFIRMED** |
| `CONFLUENCE_REQUEST_TIMEOUT_SECONDS` | 30 | ≥ 1 | **CONFIRMED** |
| `CONFLUENCE_SEARCH_LIMIT` | 10 | 1–100 | **CONFIRMED** |

### 2.3. Параметры тестового пространства

| Параметр | Значение в документации | Статус |
|---|---|---|
| `CONFLUENCE_TEST_SPACE_KEY` | `MCPTEST` (пример в README) | **CONFIRMED** (упоминание); **UNKNOWN** (существование пространства в Confluence) |
| `CONFLUENCE_TEST_TEMPLATES_ROOT_ID` | `2129921` (пример в README) | **CONFIRMED** (упоминание); **UNKNOWN** (действительность ID) |
| `CONFLUENCE_TEST_DRAFTS_PARENT_ID` | `1540126` (пример в README) | **CONFIRMED** (упоминание); **UNKNOWN** (действительность ID) |
| `CONFLUENCE_INTEGRATION_TEST` | `true` (флаг включения IT) | **CONFIRMED** |

### 2.4. URL и ID в документации проекта

- `CONFLUENCE_BASE_URL=http://localhost:8090` — **пример** из README (раздел интеграционных тестов). Действительность — **UNKNOWN**.
- `2129921` — «корень каталога `AI Document Templates`» в `MCPTEST` (README). Действительность — **UNKNOWN**.
- `1540126` — «корень тестовых черновиков» в `MCPTEST` (README). Действительность — **UNKNOWN**.
- `TEST_SPACE_1`, `TEST_SPACE_2` — **только плейсхолдеры** из `Q4_STATIC_RESEARCH.md` §9. В исходниках и README **не упоминаются**.

### 2.5. Интеграционные тесты (конфигурация)

Классы, защищённые `CONFLUENCE_INTEGRATION_TEST=true` (CONFIRMED по исходникам тестов):
- `ConfluenceCreatePageIntegrationTest`
- `ConfluenceCreateDocumentIT`
- `DocumentPreparationIntegrationTest`
- `ConfluenceUpdatePageIntegrationTest`
- `ConfluenceUpdateDocumentStatusIT`
- `ListTemplatesToolIntegrationTest`
- `ConfluenceUpdateDocumentIT`

Все используют `CONFLUENCE_TEST_SPACE_KEY`, `CONFLUENCE_TEST_DRAFTS_PARENT_ID`, `CONFLUENCE_TEST_TEMPLATES_ROOT_ID` (CONFIRMED).

## 3. Возможности REST-клиента

### 3.1. Реализованные методы (`ConfluenceClient`)

| Операция | Метод | Endpoint | Изменяет состояние? | Статус |
|---|---|---|---|---|
| GET страницы с `expand` | `getPage(pageId)` | `GET /rest/api/content/{id}?expand=body.storage,version,space,ancestors,_links` | Нет | **CONFIRMED** |
| PUT страницы | `updatePage(pageId, payload)` | `PUT /rest/api/content/{id}` | Да | **CONFIRMED** |
| Чтение Content Property | `getContentProperty(pageId, key)` | `GET /rest/api/content/{id}/property/{key}` | Нет | **CONFIRMED** |
| Создание Content Property | `createContentProperty(pageId, payload)` | `POST /rest/api/content/{id}/property` | Да | **CONFIRMED** |
| Обновление Content Property | `updateContentProperty(pageId, key, payload)` | `PUT /rest/api/content/{id}/property/{key}` | Да | **CONFIRMED** |
| Создание страницы | `createPage(payload)` | `POST /rest/api/content` | Да | **CONFIRMED** |
| Перечисление дочерних страниц | `listTemplates(rootId, start, limit)` | `GET /rest/api/content/{id}/child/page?start=&limit=&expand=space,version,_links` | Нет | **CONFIRMED** (endpoint общий для дочерних страниц) |
| Список страниц пространства | `listPages(spaceKey, start, limit)` | `GET /rest/api/content?spaceKey=...` | Нет | **CONFIRMED** |
| Поиск страниц | `searchPages(query)` | `GET /rest/api/content/search?cql=...` | Нет | **CONFIRMED** |

### 3.2. Нереализованные операции (требуют отдельного HTTP-клиента)

| Операция | Endpoint (кандидат) | Статус |
|---|---|---|
| Получение вложений страницы | `GET /rest/api/content/{id}/child/attachment` | **INFERRED** (endpoint не подтверждён локальным Javadoc DC 8.2.3; не реализован в `ConfluenceClient`) |
| Получение конкретного вложения | `GET /rest/api/content/{id}/child/attachment/{attachmentId}` | **INFERRED** |
| Создание вложения | `POST /rest/api/content/{id}/child/attachment` | **INFERRED** |
| Информация о пространстве | `GET /rest/api/space/{key}` | **INFERRED** |
| Создание пространства | `POST /rest/api/space` | **INFERRED** |

**Вывод:** для проверки вложений и информации о пространствах потребуется отдельный HTTP-клиент (curl или аналог). Использование curl технически возможно — **CONFIRMED** как способ выполнения HTTP-запросов.

## 4. Подготовка сценария A (внутри пространства)

| Объект | Способ подготовки | Статус |
|---|---|---|
| Страница A | `createPage(payload)` с `space` и `ancestors` | **CONFIRMED** (метод существует); **INFERRED** (формат payload для создания с родителем) |
| Дочерняя страница B | `createPage(payload)` с `ancestors=[A]` | **INFERRED** (аналогично) |
| Целевой родитель C | Существующая страница; кандидат: `1540126` (корень черновиков `MCPTEST`) | **UNKNOWN** (действительность ID); пользователь должен подтвердить |
| Content Properties (3 шт.) | `createContentProperty(pageId, payload)` | **CONFIRMED** |
| Вложение | Отдельный HTTP-клиент (curl) | **INFERRED** (endpoint не подтверждён) |
| Ссылка из другой страницы | `createPage(payload)` с ссылкой в `body.storage` | **INFERRED** (формат ссылки в Storage Format не подтверждён) |

**Вывод:** сценарий A можно подготовить преимущественно средствами проекта; вложение и ссылка потребуют curl или ручной подготовки.

## 5. Подготовка сценария B (между пространствами)

| Объект | Способ подготовки | Статус |
|---|---|---|
| Страница D | `createPage(payload)` | **CONFIRMED** (метод); **INFERRED** (payload) |
| Дочерняя страница E | `createPage(payload)` с `ancestors=[D]` | **INFERRED** |
| Целевое пространство `TEST_SPACE_2` | **Не найдено в локальных материалах** | **UNKNOWN** — пользователь должен предоставить |
| Целевой родитель F | Существующая страница в `TEST_SPACE_2` | **UNKNOWN** — зависит от пространства |
| Content Properties (3 шт.) | `createContentProperty(pageId, payload)` | **CONFIRMED** |
| Вложение | Отдельный HTTP-клиент (curl) | **INFERRED** |
| Ссылка из другой страницы | `createPage(payload)` с ссылкой в `body.storage` | **INFERRED** |

**Вывод:** сценарий B **не может быть подготовлен** без предоставления второго тестового пространства и целевого родителя пользователем.

## 6. Snapshot и восстановление

### 6.1. Что можно сохранить до эксперимента

| Данные | Способ | Статус |
|---|---|---|
| Страница (полный JSON с `expand`) | `getPage(pageId)` | **CONFIRMED** |
| Content Properties (каждое) | `getContentProperty(pageId, key)` | **CONFIRMED** |
| Дочерние страницы | `listTemplates(pageId, 0, 100)` (endpoint `/child/page`) | **CONFIRMED** |
| Вложения | Отдельный HTTP-клиент (curl) | **INFERRED** |
| Информация о пространстве | Отдельный HTTP-клиент (curl) | **INFERRED** |
| Ссылки (из body.storage другой страницы) | `getPage(linkSourceId)` | **CONFIRMED** (чтение); **INFERRED** (формат ссылки) |

### 6.2. Восстановление

| Операция | Способ | Гарантия | Статус |
|---|---|---|---|
| Возврат страницы на исходного родителя | `updatePage(pageId, payload)` с исходными `ancestors` | **Не гарантировано** (версия увеличится, история изменится) | **INFERRED** |
| Возврат страницы в исходное пространство | `updatePage(pageId, payload)` с исходным `space.key` | **Не гарантировано** (межпространственное перемещение — UNKNOWN) | **UNKNOWN** |
| Восстановление Content Properties | `updateContentProperty(pageId, key, payload)` | **Не гарантировано** (если свойства были изменены/удалены) | **INFERRED** |
| Полное восстановление исходного состояния | **Невозможно** (версия, история версий, временные метки не откатываются) | — | **CONFIRMED** (ограничение) |

**Вывод:** snapshot — основной механизм фиксации исходного состояния. Восстановление положения — попытка, не гарантия. Полное откатное восстановление невозможно.

## 7. Ограничения и недостающие инструменты

1. **Нет методов для вложений** в `ConfluenceClient` — требуется curl. (INFERRED endpoint)
2. **Нет методов для пространств** в `ConfluenceClient` — требуется curl. (INFERRED endpoint)
3. **Нет второго тестового пространства** в локальных материалах — сценарий B заблокирован. (UNKNOWN)
4. **`TEST_SPACE_1`/`TEST_SPACE_2` — плейсхолдеры** — требуют подстановки реальных значений. (UNKNOWN)
5. **Обязательность `body.storage` и `title` в PUT** — не установлена. (UNKNOWN)
6. **Межпространственное перемещение через REST** — не подтверждено. (UNKNOWN)
7. **Фактическое поведение версии при перемещении** — не проверено. (UNKNOWN)
8. **Сохранение Content Properties при перемещении** — не подтверждено. (INFERRED/UNKNOWN)
9. **Поведение дочерних страниц, вложений, ссылок** — не описано. (UNKNOWN)
10. **HTTP-коды ошибок (409/403)** — не подтверждены javadoc 8.2.3. (UNKNOWN)
11. **Права PAT на перемещение** — не подтверждены. (UNKNOWN)

## 8. Что можно проверить только при включённом Confluence

Следующие действия **требуют включённого Confluence** и **не могут быть выполнены статически**:

1. GET любой страницы (проверка фактического наличия полей в ответе).
2. PUT-перемещение страницы (сценарии A и B).
3. Проверка сохранения Content Properties при перемещении.
4. Проверка поведения дочерних страниц при перемещении.
5. Проверка поведения вложений при перемещении.
6. Проверка поведения ссылок при перемещении.
7. Проверка межпространственного перемещения (сценарий B).
8. Проверка фактического поведения версии при перемещении.
9. Проверка HTTP-кодов ошибок (409/403/400).
10. Проверка прав PAT на перемещение.
11. Создание тестовых страниц, Content Properties, вложений.
12. Создание второго тестового пространства (если не существует).

## 9. Итоговая оценка готовности

| Критерий | Сценарий A | Сценарий B |
|---|---|---|
| Необходимые методы в `ConfluenceClient` | **CONFIRMED** (getPage, updatePage, getContentProperty, createContentProperty, createPage) | **CONFIRMED** (то же) |
| Вложения (curl) | **INFERRED** (endpoint не подтверждён) | **INFERRED** |
| Тестовое пространство | **UNKNOWN** (кандидат `MCPTEST`; требует подтверждения) | **UNKNOWN** (второе пространство не найдено) |
| Тестовые страницы/родители | **UNKNOWN** (требуют создания/назначения) | **UNKNOWN** (требуют создания/назначения) |
| Права PAT | **UNKNOWN** (требуют подтверждения) | **UNKNOWN** |
| Snapshot | **CONFIRMED** (техника) | **CONFIRMED** (техника) |
| Межпространственное перемещение | Н/Д | **UNKNOWN** |

### Оценка

- **Сценарий A: READY TO PREPARE** — техническая подготовка возможна средствами проекта + curl. Разрешение на выполнение PUT не дано. До запуска необходимо: подтвердить пространство, страницы, родителя, права PAT, готовность snapshot.
- **Сценарий B: NOT READY** — отсутствует второе тестовое пространство. Требует предоставления пользователем.
- **Q4: PARTIALLY VERIFIED** — остаётся в этом статусе до получения результатов экспериментов.

### Чек-лист действий пользователя (до включения Confluence)

- [ ] Подтвердить, что экземпляр Confluence — тестовый (не production).
- [ ] Подтвердить версию Confluence 8.2.3 (Data Center).
- [ ] Назначить реальное пространство для сценария A (кандидат: `MCPTEST`).
- [ ] Назначить реальное пространство для сценария B (отличное от A).
- [ ] Назначить/создать страницы A, B, C (сценарий A) и D, E, F (сценарий B).
- [ ] Подтвердить, что PAT имеет права на перемещение страниц.
- [ ] Подтвердить готовность snapshot (место хранения, формат).
- [ ] Подтвердить, что эксперимент выполняется только на выделенных тестовых объектах.
