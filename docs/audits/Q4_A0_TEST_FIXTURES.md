# Q4 — A0: Тестовые объекты (fixtures)

- Дата и время: 2026-12-12, ~08:19–08:21 UTC
- Статусы: **CONFIRMED** (проверено GET после создания), **FAILED** (неуспешно), **NOT VERIFIED** (не удалось проверить), **NOT CREATED** (намеренно не создавалось)

## 1. Список созданных страниц

| Роль | Title | ID | Space | Version | Родитель (ancestors) | Статус |
|---|---|---|---|---|---|---|
| R (корень) | `Q4-A0-20261212` | `3768321` | MCPTEST | 1 | `[1540098]` | **CONFIRMED** |
| P (исходный родитель) | `Q4-A0-20261212-Source` | `3768322` | MCPTEST | 1 | `[1540098, 3768321]` | **CONFIRMED** |
| A (перемещаемая) | `Q4-A0-20261212-Page-A` | `3768325` | MCPTEST | 1 | `[1540098, 3768321, 3768322]` | **CONFIRMED** |
| B (дочерняя A) | `Q4-A0-20261212-Child-B` | `3768326` | MCPTEST | 1 | `[1540098, 3768321, 3768322, 3768325]` | **CONFIRMED** |
| C (целевой родитель) | `Q4-A0-20261212-Target` | `3768327` | MCPTEST | 1 | `[1540098, 3768321]` | **CONFIRMED** |
| Link-Source | `Q4-A0-20261212-Link-Source` | `3768328` | MCPTEST | 1 | `[1540098, 3768321]` | **CONFIRMED** |

## 2. Фактическая иерархия

```text
1540098 — homepage (не изменялась)
└── 3768321 — Q4-A0-20261212 (R)
    ├── 3768322 — Q4-A0-20261212-Source (P)
    │   └── 3768325 — Q4-A0-20261212-Page-A (A)
    │       └── 3768326 — Q4-A0-20261212-Child-B (B)
    ├── 3768327 — Q4-A0-20261212-Target (C)
    └── 3768328 — Q4-A0-20261212-Link-Source
```

**CONFIRMED:** иерархия R → P → A → B соответствует плану. C — отдельный потомок R, а не потомок A.

## 3. Content Properties страницы A (3768325)

### `ai-document`

| Поле | Значение | Статус |
|---|---|---|
| Property ID | `3768329` | **CONFIRMED** |
| Key | `ai-document` | **CONFIRMED** |
| Version | `1` | **CONFIRMED** |
| schemaVersion | `1` | **CONFIRMED** |
| documentType | `test-document` | **CONFIRMED** |
| status | `draft` | **CONFIRMED** |
| templatePageId | `2129923` | **CONFIRMED** |
| templatePageVersion | `2` | **CONFIRMED** |
| currentPageVersion | `1` | **CONFIRMED** |
| createdAt | `2026-12-12T08:19:00Z` | **CONFIRMED** |
| updatedAt | `2026-12-12T08:19:00Z` | **CONFIRMED** |
| pendingStatusEvent | отсутствует | **CONFIRMED** |
| pendingPublication | отсутствует | **CONFIRMED** |

### `ai-document-status-history`

| Поле | Значение | Статус |
|---|---|---|
| Property ID | `3768330` | **CONFIRMED** |
| Key | `ai-document-status-history` | **CONFIRMED** |
| Version | `1` | **CONFIRMED** |
| schemaVersion | `1` | **CONFIRMED** |
| events[0].eventId | `a1b2c3d4-e5f6-7890-abcd-ef1234567890` | **CONFIRMED** |
| events[0].timestamp | `2026-12-12T08:19:00Z` | **CONFIRMED** |
| events[0].fromStatus | `null` | **CONFIRMED** |
| events[0].toStatus | `draft` | **CONFIRMED** |
| events[0].actorType | `ai` | **CONFIRMED** |
| events[0].pageVersion | `1` | **CONFIRMED** |

**Согласованность:** последний `toStatus` в истории (`draft`) совпадает со `status` в `ai-document` (`draft`). **CONFIRMED.**

### `ai-document-template`

**NOT CREATED.** Анализ кода (`DocumentCreationService` строка 170: "The selected page has no ai-document-template metadata") подтверждает, что `ai-document-template` находится на странице **шаблона** (например, `2129923`), а не на странице документа. Создание этого свойства на странице A не требуется.

## 4. Вложение страницы A

| Поле | Значение | Статус |
|---|---|---|
| Attachment ID | `3768331` | **CONFIRMED** |
| Title | `Q4-A0-20261212-test-attachment.txt` | **CONFIRMED** |
| Container (page) | `3768325` (A) | **CONFIRMED** |
| File size | `96` bytes | **CONFIRMED** |
| Media type | `text/plain` | **CONFIRMED** |
| Version | `1` | **CONFIRMED** |
| Comment | `Q4-A0 test attachment` | **CONFIRMED** |
| Содержимое | `Q4-A0 test attachment. Created 2026-12-12. This is a test file for the Q4 page-move experiment.` | **CONFIRMED** |

**Примечание:** для загрузки вложения потребовался заголовок `X-Atlassian-Token: no-check` (без него — HTTP 403 XSRF check failed).

## 5. Результат проверки ссылки

| Поле | Значение | Статус |
|---|---|---|
| Страница Link-Source | `3768328` | **CONFIRMED** (существует) |
| Ссылка на A | `<ac:link><ri:page ri:space-key="MCPTEST" /></ac:link>` | **FAILED** |

**Проблема:** при создании страницы `ri:content-id="3768325"` был удалён Confluence. Ссылка указывает на пространство `MCPTEST`, но не на конкретную страницу A. Ссылка **не является рабочей ссылкой на A**.

**Причина:** Confluence DC 8.2.3 при создании страницы через REST API не сохраняет `ri:content-id` в storage format ссылки. Это ограничение API, а не ошибка формата запроса.

**Влияние на A1:** проверка поведения ссылок при перемещении (пункт 9.3.7 плана) **не может быть выполнена** с текущим fixture. Для A1 потребуется либо создать ссылку другим способом (например, через UI), либо использовать простую HTML-ссылку `<a href="/display/MCPTEST/Q4-A0-20261212-Page-A">`.

## 6. Результаты контрольных GET

| Проверка | Результат | Статус |
|---|---|---|
| Все 6 страниц существуют в MCPTEST | Да | **CONFIRMED** |
| Иерархия R → P → A → B | Корректна | **CONFIRMED** |
| C — потомок R, не потомок A | Да | **CONFIRMED** |
| Link-Source содержит ссылку на A | Ссылка без content-id | **FAILED** |
| Content Properties A доступны | Да (2 свойства) | **CONFIRMED** |
| Вложение связано с A | Да (container=3768325) | **CONFIRMED** |
| Версии страниц зафиксированы | Все v=1 | **CONFIRMED** |
| Существующие страницы не изменялись | 2129921 v=1, 1540126 v=5, 2129923 v=1 (без изменений) | **CONFIRMED** |

## 7. Подтверждение, что существующие страницы не изменялись

| ID | Title | Version | When | Статус |
|---|---|---|---|---|
| `2129921` | AI Document Templates | 1 | 2026-11-08T11:33:39.481Z | **CONFIRMED** (без изменений) |
| `1540126` | AI Drafts — Integration Tests | 5 | 2026-11-08T12:13:31.624Z | **CONFIRMED** (без изменений) |
| `2129923` | Шаблон описания функции | 1 | 2026-11-08T11:34:34.929Z | **CONFIRMED** (без изменений) |

## 8. Список неудачных или неподготовленных пунктов

| Пункт | Статус | Причина |
|---|---|---|
| Ссылка на A в Link-Source | **FAILED** | Confluence удалил `ri:content-id` при создании страницы |
| Создание страницы A (1-я попытка) | **FAILED** (HTTP 500) | Временная ошибка; успешно создана при 3-й попытке |

## 9. Точные ID и значения для сценария A1

| Объект | ID | Значение |
|---|---|---|
| Страница A (перемещаемая) | `3768325` | title=`Q4-A0-20261212-Page-A`, space=MCPTEST, v=1 |
| Исходный родитель P | `3768322` | title=`Q4-A0-20261212-Source` |
| Целевой родитель C | `3768327` | title=`Q4-A0-20261212-Target` |
| Дочерняя страница B | `3768326` | title=`Q4-A0-20261212-Child-B` |
| Content Property `ai-document` | `3768329` | v=1, status=draft |
| Content Property `ai-document-status-history` | `3768330` | v=1, 1 event (draft) |
| Вложение | `3768331` | 96 bytes, text/plain |
| Link-Source | `3768328` | ссылка **не работает** (FAILED) |

### Baseline для A1

**До перемещения:**
- A: id=`3768325`, ancestors=`[1540098, 3768321, 3768322]`, v=1
- B: id=`3768326`, ancestors=`[1540098, 3768321, 3768322, 3768325]`, v=1
- C: id=`3768327`, ancestors=`[1540098, 3768321]`, v=1
- `ai-document`: id=`3768329`, v=1, status=draft, currentPageVersion=1
- `ai-document-status-history`: id=`3768330`, v=1, events=[1]
- Вложение: id=`3768331`, v=1, container=`3768325`

**Ожидаемое после перемещения A под C:**
- A: ancestors=`[1540098, 3768321, 3768327]` (C вместо P)
- B: ancestors=`[1540098, 3768321, 3768327, 3768325]` (следует за A)
- Content Properties: id и value без изменений (к проверить)
- Вложение: container=`3768325` (к проверить)

## 10. Заключение о готовности A1

| Критерий | Статус |
|---|---|
| Страницы A, B, C созданы | **CONFIRMED** |
| Content Properties на A | **CONFIRMED** |
| Вложение на A | **CONFIRMED** |
| Ссылка на A | **FAILED** (не работает) |
| Существующие страницы не тронуты | **CONFIRMED** |
| **Итог** | **READY TO A1 (с оговоркой)** — все ключевые объекты готовы; проверка ссылок при перемещении невозможна с текущим fixture |

**Важно:** успешное выполнение A0 **не является** разрешением на A1. Перемещение страницы A будет выполняться только после отдельного просмотра отчёта и отдельного согласования пользователя.
