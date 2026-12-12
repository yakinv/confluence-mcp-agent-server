# Q4-A1 — Live experiment: перемещение страницы внутри пространства Confluence

- Дата и время: 2026-12-12, ~08:38 UTC
- Confluence: Data Center 8.2.3, пространство `MCPTEST`
- Операция: ровно один `PUT /rest/api/content/3768325` — перемещение A под C
- Snapshots: `docs/audits/snapshots/a1-before/`, `docs/audits/snapshots/a1-after/`, `docs/audits/snapshots/a1-put-response.txt`

## 1. Исходное состояние (GET до PUT)

| Объект | ID | Space | Version | Ancestors |
|---|---|---|---|---|
| A | `3768325` | MCPTEST | 1 | `[1540098, 3768321, 3768322]` (под P) |
| B | `3768326` | MCPTEST | 1 | `[1540098, 3768321, 3768322, 3768325]` (под A) |
| P | `3768322` | MCPTEST | 1 | `[1540098, 3768321]` |
| C | `3768327` | MCPTEST | 1 | `[1540098, 3768321]` |
| CP `ai-document` | `3768329` | — | 2 | `templatePageVersion=1` |
| CP `ai-document-status-history` | `3768330` | — | 1 | 1 event |
| Attachment | `3768331` | — | 1 | container=`3768325` (A), 96 bytes |

**Проверки перед PUT (все пройдены):**
- A под P ✓
- B дочерняя A ✓
- A и C в MCPTEST ✓
- версия A = 1 ✓
- `ai-document.templatePageVersion = 1` ✓
- оба CP доступны ✓
- attachment `3768331` принадлежит A ✓

## 2. PUT payload

### Формат `ancestors`

Подтверждён несколькими источниками:
- StackOverflow (accepted): `"ancestors":[{"id":<new_parent_id>}]`
- Atlassian community: `"ancestors":[{"id":1378762}]`
- DC MCP tool (Glama): "Move a Confluence Data Center page to a new parent using the content API"
- Формат создания в проекте (`PageService.createPage`): `ancestors.addObject().put("id", parentId)`

**Вывод:** `ancestors` = массив из одного объекта `{"id": "NEW_PARENT_ID"}`.

### Фактически отправленный payload

```json
{
  "id": "3768325",
  "type": "page",
  "title": "Q4-A0-20261212-Page-A",
  "space": {"key": "MCPTEST"},
  "ancestors": [{"id": "3768327"}],
  "body": {"storage": {"value": "<p>Q4-A0 page A - the page to be moved in A1.</p>", "representation": "storage"}},
  "version": {"number": 2}
}
```

### Обоснование корректности

- `id`: ID страницы A ✓
- `type`: "page" ✓
- `title`: сохранён текущий title ✓
- `space`: сохранён текущий space (MCPTEST) ✓
- `ancestors`: новый родитель C (`3768327`) — формат подтверждён источниками ✓
- `body.storage`: сохранено текущее содержимое ✓
- `version.number`: 2 = текущая версия (1) + 1 ✓
- Content Properties: не изменяются (не входят в payload) ✓

## 3. Результат PUT

| Поле | Значение |
|---|---|
| Endpoint | `PUT /rest/api/content/3768325` |
| Время | 2026-12-12T08:38:46Z |
| HTTP status | **200** |
| Response body | сохранён в `docs/audits/snapshots/a1-put-response.txt` |

Response подтверждает: `id=3768325`, `version.number=2`, `ancestors=[1540098, 3768321, 3768327]` (A теперь под C).

## 4. Результаты GET после PUT

### Иерархия

| Проверка | До | После | Статус |
|---|---|---|---|
| A под C (3768327)? | Нет | **Да** | **CONFIRMED** |
| B дочерняя A (3768325)? | Да | **Да** | **CONFIRMED** |
| P (3768322) в ancestors A? | Да | **Нет** | **CONFIRMED** |
| C children содержит A? | Нет | **Да** (size=1, id=3768325) | **CONFIRMED** |
| P children содержит A? | Да | **Нет** (size=0) | **CONFIRMED** |

**A ancestors:** `[1540098, 3768321, 3768322]` → `[1540098, 3768321, 3768327]` ✓

**B ancestors:** `[1540098, 3768321, 3768322, 3768325]` → `[1540098, 3768321, 3768322, 3768325]` (без изменений)

### ⚠️ Несоответствие в ancestors B

B осталась дочерней A (последний ancestor = `3768325` = A), **но** промежуточные ancestors B по-прежнему указывают на P (`3768322`) как на деда, хотя A теперь под C (`3768327`).

Ожидаемое (если бы ancestors пересчитывались): `[1540098, 3768321, 3768327, 3768325]`
Фактическое: `[1540098, 3768321, 3768322, 3768325]`

**Вывод:** Confluence DC 8.2.3 **не пересчитывает** `ancestors` дочерних страниц при перемещении родителя. Это неожиданное состояние. Фактическая иерархия (по children list) корректна: A под C, B под A. Но `ancestors` B устарели.

### Идентичность и версия

| Поле | До | После | Статус |
|---|---|---|---|
| A id | `3768325` | `3768325` | **CONFIRMED** (без изменений) |
| A space | MCPTEST | MCPTEST | **CONFIRMED** (без изменений) |
| A title | `Q4-A0-20261212-Page-A` | `Q4-A0-20261212-Page-A` | **CONFIRMED** (без изменений) |
| A version | 1 | 2 | **CONFIRMED** (+1, ожидаемо) |
| A body | `<p>Q4-A0 page A...</p>` | `<p>Q4-A0 page A...</p>` | **CONFIRMED** (без изменений) |
| B id | `3768326` | `3768326` | **CONFIRMED** (без изменений) |
| B version | 1 | 1 | **CONFIRMED** (без изменений) |

### Content Properties

| Поле | `ai-document` до | `ai-document` после | Статус |
|---|---|---|---|
| id | `3768329` | `3768329` | **CONFIRMED** |
| key | `ai-document` | `ai-document` | **CONFIRMED** |
| version | 2 | 2 | **CONFIRMED** |
| value | (полный JSON) | (полный JSON) | **CONFIRMED** (идентичны) |
| templatePageVersion | 1 | 1 | **CONFIRMED** |

| Поле | `ai-document-status-history` до | после | Статус |
|---|---|---|---|
| id | `3768330` | `3768330` | **CONFIRMED** |
| key | `ai-document-status-history` | `ai-document-status-history` | **CONFIRMED** |
| version | 1 | 1 | **CONFIRMED** |
| value | (полный JSON) | (полный JSON) | **CONFIRMED** (идентичны) |
| events | 1 | 1 | **CONFIRMED** |

**Вывод:** оба Content Properties **полностью сохранены** — ID, key, version, value без изменений.

### Attachment

| Поле | До | После | Статус |
|---|---|---|---|
| id | `3768331` | `3768331` | **CONFIRMED** |
| title | `Q4-A0-20261212-test-attachment.txt` | `Q4-A0-20261212-test-attachment.txt` | **CONFIRMED** |
| container | `3768325` (A) | `3768325` (A) | **CONFIRMED** |
| version | 1 | 1 | **CONFIRMED** |
| fileSize | 96 | 96 | **CONFIRMED** |
| list size | 1 | 1 | **CONFIRMED** |
| list ids | `[3768331]` | `[3768331]` | **CONFIRMED** |

**Вывод:** вложение **полностью сохранено** — ID, привязка к A, метаданные, размер без изменений.

## 5. Итоговый статус по пунктам

| Пункт | Статус |
|---|---|
| Перемещение A под C | **CONFIRMED** (C children содержит A, P children пуста, A ancestors обновлены) |
| Сохранение идентичности страницы A | **CONFIRMED** (id, space, title, body без изменений) |
| Обновление иерархии B | **PARTIALLY CONFIRMED** (B осталась дочерней A, но ancestors B устарели — не пересчитаны) |
| Сохранность Content Properties | **CONFIRMED** (оба CP: id, key, version, value без изменений) |
| Сохранность attachment | **CONFIRMED** (id, container, version, fileSize без изменений) |

## 6. Отклонения и неизвестные результаты

| # | Отклонение | Влияние |
|---|---|---|
| 1 | **ancestors B устарели** — показывают P как деда, хотя A теперь под C | Фактическая иерархия (children list) корректна. Но код, использующий `ancestors` для навигации, может получить неверные данные. Требует дополнительного исследования. |
| 2 | Версия A увеличилась (1 → 2) | Ожидаемое поведение Confluence при PUT. Не является отклонением. |

## 7. Общий вывод

Эксперимент A1 **успешно подтвердил** перемещение страницы A под C внутри одного пространства Confluence DC 8.2.3:

- **Идентичность страницы A сохранена** (id, space, title, body без изменений)
- **Content Properties полностью сохранены** (оба CP: id, key, version, value без изменений)
- **Вложение полностью сохранено** (id, container, version, fileSize без изменений)
- **Иерархия обновлена** (A теперь под C, B осталась дочерней A)

**Однако обнаружено несоответствие:** `ancestors` дочерней страницы B не пересчитаны после перемещения родителя A. Фактическая иерархия (по children list) корректна, но `ancestors` B устарели. Это требует дополнительного исследования перед использованием в `publish_document`.

**Этот эксперимент проверяет только перемещение внутри одного пространства.** Q4 не закрыт полностью: межпространственное перемещение (сценарий B) не проверялось.
