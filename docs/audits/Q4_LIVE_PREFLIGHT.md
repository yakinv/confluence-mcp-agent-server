# Q4 — Live Preflight (read-only) Confluence DC 8.2.3

- Дата и время проверки: 2026-12-12
- Статус: read-only проверка (только GET-запросы, ни одного write-запроса не выполнялось)
- Связанные документы: `Q4_STATIC_RESEARCH.md`, `Q4_STATIC_PREFLIGHT.md`
- Статусы: **CONFIRMED** (подтверждено успешным GET), **FAILED** (отрицательный результат), **NOT VERIFIED** (требует записи или не проверено), **NOT APPLICABLE**

## 1. Подтверждённая версия и тип экземпляра

| Параметр | Значение | Статус | Источник |
|---|---|---|---|
| Версия Confluence | **8.2.3** | **CONFIRMED** | `<meta name="ajs-version-number" content="8.2.3">` в HTML-ответе `GET /` |
| Тип (flavour) | **VANILLA** (Data Center) | **CONFIRMED** | `<meta name="ajs-confluence-flavour" content="VANILLA">` в HTML-ответе `GET /` |
| Base URL | `http://localhost:8090` | **CONFIRMED** | `<meta name="confluence-base-url" content="http://localhost:8090">` |

**Вывод:** экземпляр — Confluence Data Center 8.2.3, не Cloud.

## 2. Результат подключения и аутентификации

| Проверка | HTTP status | Статус |
|---|---|---|
| `GET /rest/api/content?limit=1` | 200 | **CONFIRMED** — REST API доступен, Bearer-аутентификация работает |
| `GET /rest/api/space/MCPTEST` | 200 | **CONFIRMED** — доступ к пространствам |
| `GET /rest/api/content/2129921` | 200 | **CONFIRMED** — доступ к страницам |
| `GET /rest/api/content/1540126` | 200 | **CONFIRMED** — доступ к страницам |
| `GET /rest/api/content/2129923/property/ai-document-template` | 200 | **CONFIRMED** — доступ к Content Properties |
| `GET /rest/api/content/2129921/child/page` | 200 | **CONFIRMED** — доступ к дочерним страницам |
| `GET /rest/api/content/2129921/child/attachment` | 200 | **CONFIRMED** — endpoint вложений работает |

**Вывод:** аутентификация успешна, учётная запись имеет read-only доступ к REST API.

## 3. Результат проверки пространства `MCPTEST`

| Поле | Значение | Статус |
|---|---|---|
| key | `MCPTEST` | **CONFIRMED** |
| name | `Тестовое пространство mcp сервера` | **CONFIRMED** |
| id | `1572865` | **CONFIRMED** |
| type | `global` | **CONFIRMED** |
| homepage | `1540098` | **CONFIRMED** |
| Доступность для текущей учётной записи | Да (HTTP 200) | **CONFIRMED** |

## 4. Результат проверки ID `2129921` и `1540126`

### Страница `2129921`

| Поле | Значение | Статус |
|---|---|---|
| id | `2129921` | **CONFIRMED** |
| title | `AI Document Templates` | **CONFIRMED** |
| type | `page` | **CONFIRMED** |
| space.key | `MCPTEST` | **CONFIRMED** |
| version.number | `1` | **CONFIRMED** |
| ancestors | `[1540098]` (homepage) | **CONFIRMED** |
| body.storage | Доступна (содержит macro `children`) | **CONFIRMED** |
| HTTP status | 200 | **CONFIRMED** |

### Страница `1540126`

| Поле | Значение | Статус |
|---|---|---|
| id | `1540126` | **CONFIRMED** |
| title | `AI Drafts — Integration Tests` | **CONFIRMED** |
| type | `page` | **CONFIRMED** |
| space.key | `MCPTEST` | **CONFIRMED** |
| version.number | `5` | **CONFIRMED** |
| ancestors | `[1540098]` (homepage) | **CONFIRMED** |
| body.storage | Доступна (содержит macro `children`) | **CONFIRMED** |
| HTTP status | 200 | **CONFIRMED** |

**Вывод:** обе страницы существуют, доступны, находятся в `MCPTEST`, являются дочерними homepage.

## 5. Результаты чтения Content Properties

### Страница `2129921` (AI Document Templates)

| Ключ | HTTP status | Статус |
|---|---|---|
| `ai-document` | 404 | **FAILED** — не найдено (ожидаемо: это каталог, не документ) |
| `ai-document-status-history` | 404 | **FAILED** — не найдено |
| `ai-document-template` | 404 | **FAILED** — не найдено |

### Страница `1540126` (AI Drafts — Integration Tests)

| Ключ | HTTP status | Статус |
|---|---|---|
| `ai-document` | 404 | **FAILED** — не найдено (ожидаемо: это корень черновиков) |
| `ai-document-status-history` | 404 | **FAILED** — не найдено |
| `ai-document-template` | 404 | **FAILED** — не найдено |

### Страница `2129923` (Шаблон описания функции — дочерняя 2129921)

| Ключ | HTTP status | id | version | value (структура) | Статус |
|---|---|---|---|---|---|
| `ai-document-template` | 200 | `2326532` | `2` | `{active: true, schemaVersion: 1, templateType: "test-document", description: "..."}` | **CONFIRMED** |

**Вывод:** Content Properties на корневых страницах отсутствуют (ожидаемо). На шаблоне `2129923` свойство `ai-document-template` существует и читается. Структура соответствует ожидаемой схеме (schemaVersion, templateType, description, active).

## 6. Результаты проверки дочерних страниц

### Дочерние страницы `2129921`

| Поле | Значение | Статус |
|---|---|---|
| HTTP status | 200 | **CONFIRMED** |
| Число дочерних | 1 | **CONFIRMED** |
| id | `2129923` | **CONFIRMED** |
| title | `Шаблон описания функции` | **CONFIRMED** |
| space.key | `MCPTEST` | **CONFIRMED** |

### Дочерние страницы `1540126`

| Поле | Значение | Статус |
|---|---|---|
| HTTP status | 200 | **CONFIRMED** |
| Число дочерних | 0 | **CONFIRMED** |

**Вывод:** в каталоге шаблонов один активный шаблон. Корень черновиков пуст.

## 7. Подтверждённые read-only права

| Право | Статус | Основание |
|---|---|---|
| Чтение пространства | **CONFIRMED** | `GET /rest/api/space/MCPTEST` → 200 |
| Чтение страниц | **CONFIRMED** | `GET /rest/api/content/{id}` → 200 |
| Чтение Content Properties | **CONFIRMED** | `GET /rest/api/content/{id}/property/{key}` → 200 |
| Чтение дочерних страниц | **CONFIRMED** | `GET /rest/api/content/{id}/child/page` → 200 |
| Чтение вложений (endpoint) | **CONFIRMED** | `GET /rest/api/content/{id}/child/attachment` → 200 |

## 8. NOT VERIFIED

| Операция | Причина |
|---|---|
| Перемещение страницы (PUT с `ancestors`) | Требует write-операцию |
| Создание страницы (POST) | Требует write-операцию |
| Обновление страницы (PUT) | Требует write-операцию |
| Создание/обновление Content Properties | Требует write-операцию |
| Загрузка вложений | Требует write-операцию |
| Удаление страниц/свойств | Требует write-операцию |
| Межпространственное перемещение | Требует write-операцию + второе пространство |
| Права на перемещение | Не проверяются действиями записи |
| HTTP-коды ошибок (409/403) | Требуют write-операции |
| Фактическое поведение версии при перемещении | Требует write-операцию |
| Сохранение Content Properties при перемещении | Требует write-операцию |
| Поведение дочерних страниц при перемещении | Требует write-операцию |
| Поведение вложений при перемещении | Требует write-операцию |
| Поведение ссылок при перемещении | Требует write-операцию |
| Второе тестовое пространство (сценарий B) | Не найдено в локальных материалах; не проверялось |

## 9. Оценка готовности

### Сценарий A (внутри пространства)

| Критерий | Статус |
|---|---|
| Confluence доступен, версия 8.2.3 DC | **CONFIRMED** |
| Аутентификация работает | **CONFIRMED** |
| Тестовое пространство `MCPTEST` существует | **CONFIRMED** |
| Родительская страница для перемещения (кандидат: `1540126`) | **CONFIRMED** (существует, доступна) |
| Content Properties на тестовой странице | **NOT VERIFIED** (отсутствуют на корневых; присутствуют на шаблоне `2129923`) |
| Вложения на тестовой странице | **NOT VERIFIED** (отсутствуют) |
| Права на перемещение | **NOT VERIFIED** (требует write) |
| **Итог** | **READY TO PREPARE** — техническая инфраструктура подтверждена; тестовые объекты (страница с Content Properties, вложение) требуют создания (write-фаза) |

### Сценарий B (между пространствами)

| Критерий | Статус |
|---|---|
| Второе тестовое пространство | **NOT VERIFIED** (не найдено) |
| Целевой родитель во втором пространстве | **NOT VERIFIED** |
| Межпространственное перемещение | **NOT VERIFIED** (требует write) |
| **Итог** | **NOT READY** — отсутствует второе тестовое пространство |

## 10. Итог

- **Q4 остаётся PARTIALLY VERIFIED.** Успешный read-only preflight подтверждает доступность инфраструктуры, но **не доказывает** корректность перемещения страниц.
- **Ни одного write-запроса не выполнялось.**
- Для перехода к экспериментальной фазе (write) необходимо:
  1. Разрешение пользователя на write-операции.
  2. Создание тестовых страниц с Content Properties и вложениями (сценарий A).
  3. Предоставление второго тестового пространства (сценарий B).
  4. Подтверждение прав PAT на перемещение.
