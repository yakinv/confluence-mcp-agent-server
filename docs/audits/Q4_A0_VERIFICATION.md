# Q4 — A0 Verification: три контрольные проверки перед A1

- Дата и время: 2026-12-12
- Ограничения: только GET-запросы к Confluence, чтение исходников. Ни одной write-операции не выполнялось.
- Изменён только этот файл. `Q4_A0_TEST_FIXTURES.md` не изменялся.

## 1. Проверка уникальности страницы A

### Метод

1. GET-поиск по точному title в пространстве MCPTEST: `GET /rest/api/content?spaceKey=MCPTEST&title=Q4-A0-20261212-Page-A&expand=space,version,ancestors`
2. GET списка дочерних страниц P: `GET /rest/api/content/3768322/child/page?limit=25&expand=space,version`

### Результат

| Источник | Число страниц | ID | Title | Space | Version | Ancestors |
|---|---|---|---|---|---|---|
| Поиск по title | **1** | `3768325` | `Q4-A0-20261212-Page-A` | MCPTEST | 1 | `[1540098, 3768321, 3768322]` |
| Дочерние P | **1** | `3768325` | `Q4-A0-20261212-Page-A` | MCPTEST | 1 | — |

**Статус: CONFIRMED.** Ровно одна страница A, ID `3768325`, ancestors `[1540098, 3768321, 3768322]`. Baseline однозначен.

## 2. Семантика `templatePageVersion`

### 2.1. Что означает `templatePageVersion`

**CONFIRMED по исходному коду.**

`DocumentCreationService.loadTemplate()` (строка 156):
```java
int actualTemplateVersion = requiredPageVersion(templatePage, "template");
```

`requiredPageVersion()` (строка 445–455):
```java
JsonNode version = page.path("version").path("number");
```

**Вывод:** `templatePageVersion` — это **версия страницы шаблона** (`page.version.number`), а **не** версия Content Property `ai-document-template`.

### 2.2. Откуда берётся значение

При создании документа `DocumentCreationService` читает страницу шаблона через `readPage(templatePageId, "template")` и извлекает `page.version.number`. Это значение записывается в `ai-document.templatePageVersion`.

### 2.3. Фактические данные (GET)

| Объект | Поле | Значение |
|---|---|---|
| Страница `2129923` (шаблон) | `page.version.number` | **1** |
| Свойство `ai-document-template` на `2129923` | `property.version.number` | **2** |
| `ai-document` на A (`3768325`) | `templatePageVersion` | **2** |

### 2.4. Соответствие

| Проверка | Ожидаемое (по коду) | Фактическое | Статус |
|---|---|---|---|
| `templatePageVersion` = `page.version.number` шаблона | **1** | **2** | **FAILED** |

**Вывод:** значение `templatePageVersion=2` в `ai-document` страницы A **не соответствует** текущей реализации проекта. По коду оно должно быть `1` (версия страницы шаблона `2129923`). Значение `2` совпадает с версией **свойства** `ai-document-template`, что является ошибкой при создании fixture.

**Влияние на A1:** если A1 использует код проекта (`DocumentCreationService.loadTemplate`), сравнение `actualTemplateVersion (1) != expectedTemplatePageVersion (2)` приведёт к ошибке `TEMPLATE_VERSION_CHANGED`. Для A1 необходимо либо исправить `templatePageVersion` на `1` (требует PUT — не разрешено на текущем этапе), либо учесть это ограничение.

## 3. Проверка ссылки на страницу A

### 3.1. Фактический `body.storage` Link-Source (`3768328`)

```html
<p>Q4-A0 link source. Link to page A: <ac:link><ri:page ri:space-key="MCPTEST" /></ac:link></p>
```

### 3.2. Анализ

| Вопрос | Ответ | Статус |
|---|---|---|
| Какой storage format сохранён? | `<ac:link><ri:page ri:space-key="MCPTEST" /></ac:link>` | **CONFIRMED** (наблюдаемый факт) |
| Есть ли ID страницы A (`3768325`)? | **Нет.** `ri:content-id` отсутствует. | **CONFIRMED** (наблюдаемый факт) |
| Можно ли утверждать, что ссылка ведёт на A? | **Нет.** Ссылка содержит только `ri:space-key="MCPTEST"` без идентификатора страницы. | **CONFIRMED** |
| Альтернативные способы ссылки в коде проекта? | **Не найдены.** В исходниках, тестах и документации проекта нет примеров `ac:link`, `ri:page` или `ri:content-id`. | **CONFIRMED** (отсутствие) |

### 3.3. Наблюдаемый факт vs гипотеза

- **Наблюдаемый факт (CONFIRMED):** при создании страницы через `POST /rest/api/content` с body `<ac:link><ri:page ri:content-id="3768325" ri:space-key="MCPTEST"/></ac:link>` Confluence сохранил `<ac:link><ri:page ri:space-key="MCPTEST" /></ac:link>` — атрибут `ri:content-id` отсутствует.
- **Гипотеза (НЕ подтверждена надёжным источником):** Confluence DC 8.2.3 REST API не поддерживает сохранение `ri:content-id` в storage format. **Эта гипотеза не подтверждена** документацией Confluence или исходным кодом. Возможные альтернативные причины: ошибка формата запроса, поведение конкретного билда, ограничение прав учётной записи.

### 3.4. Вывод

**Статус: FAILED.** Ссылка в Link-Source **не указывает** на страницу A. Проверка поведения ссылок при перемещении (пункт 9.3.7 плана A1) **не может быть выполнена** с текущим fixture.

**Рекомендация:** исключить проверку ссылок из A1 или создать ссылку альтернативным способом (например, через UI Confluence или простую HTML-ссылку `<a href="/display/MCPTEST/Q4-A0-20261212-Page-A">`).

## 4. Сводная таблица

| # | Проверка | Статус |
|---|---|---|
| 1 | Уникальность страницы A (ровно одна, ID 3768325) | **CONFIRMED** |
| 2 | `templatePageVersion` = версия страницы шаблона (по коду) | **CONFIRMED** (семантика) |
| 2a | Значение `templatePageVersion=2` в A соответствует реализации | **FAILED** (должно быть 1) |
| 3 | Ссылка в Link-Source указывает на A | **FAILED** (ri:content-id отсутствует) |
| 3a | Причина потери ri:content-id | **UNKNOWN** (гипотеза не подтверждена) |
| 3b | Альтернативные форматы ссылок в проекте | **NOT VERIFIED** (не найдены в коде) |

## 5. Вывод: можно ли принимать baseline A0 для A1

**Baseline A0 принимается с двумя оговорками:**

1. **`templatePageVersion=2` в `ai-document` страницы A — ошибочное значение.** По коду проекта оно должно быть `1` (версия страницы шаблона `2129923`). Если A1 использует код проекта для валидации метаданных, это приведёт к ошибке `TEMPLATE_VERSION_CHANGED`. Для A1 необходимо:
   - либо исправить значение (требует PUT — отдельное разрешение),
   - либо не использовать валидацию `templatePageVersion` в A1,
   - либо зафиксировать это как известное отклонение.

2. **Ссылка в Link-Source не работает.** Проверка поведения ссылок при перемещении исключается из A1.

Все остальные элементы baseline (страницы, иерархия, Content Properties, вложение) — **CONFIRMED** и готовы к использованию.

## 6. Ограничения для A1

| # | Ограничение | Влияние |
|---|---|---|
| 1 | `templatePageVersion=2` вместо `1` | Валидация метаданных кодом проекта провалится; либо исправить, либо обойти |
| 2 | Ссылка в Link-Source не указывает на A | Проверка ссылок при перемещении исключается из A1 |
| 3 | Причина потери `ri:content-id` не установлена | Не делать выводов о поддержке/неподдержке REST API без дополнительного подтверждения |
| 4 | `ai-document-template` не создавалось на A | Корректно (свойство страницы шаблона, не документа) |
