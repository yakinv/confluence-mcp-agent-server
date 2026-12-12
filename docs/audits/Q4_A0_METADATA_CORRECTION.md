# Q4-A0 — Точечная коррекция метаданных перед A1

- Дата и время: 2026-12-12, ~08:31 UTC
- Операция: ровно один `PUT` — обновление Content Property `ai-document` страницы `3768325`
- Изменено только: `value.templatePageVersion: 2 → 1`

## 1. Исходное состояние (GET до PUT)

### Страница A

| Поле | Значение |
|---|---|
| ID | `3768325` |
| Title | `Q4-A0-20261212-Page-A` |
| Space | MCPTEST |
| Version | 1 |

### Свойство `ai-document`

| Поле | Значение |
|---|---|
| Property ID | `3768329` |
| Key | `ai-document` |
| Version | `1` |
| schemaVersion | `1` |
| documentType | `test-document` |
| status | `draft` |
| templatePageId | `2129923` |
| **templatePageVersion** | **`2`** (ожидаемое до исправления) |
| currentPageVersion | `1` |
| createdAt | `2026-12-12T08:19:00Z` |
| updatedAt | `2026-12-12T08:19:00Z` |

**Проверка перед PUT:** property ID = `3768329` ✓, key = `ai-document` ✓, `templatePageVersion` = `2` ✓, version = `1` ✓. Состояние соответствует ожидаемому.

## 2. PUT payload

### Формат (совместим с проектом)

`ContentPropertyService.update()` строит payload:
```json
{
  "id": "<propertyId>",
  "key": "<propertyKey>",
  "value": { ... },
  "version": { "number": <expectedVersion + 1> }
}
```

Endpoint: `PUT /rest/api/content/{pageId}/property/{key}`

### Фактически отправленный payload

```json
{
  "id": "3768329",
  "key": "ai-document",
  "value": {
    "schemaVersion": 1,
    "documentType": "test-document",
    "status": "draft",
    "templatePageId": "2129923",
    "templatePageVersion": 1,
    "currentPageVersion": 1,
    "createdAt": "2026-12-12T08:19:00Z",
    "updatedAt": "2026-12-12T08:19:00Z"
  },
  "version": { "number": 2 }
}
```

Единственное отличие от исходного `value`: `templatePageVersion: 2 → 1`.

## 3. HTTP-статус

**HTTP 200** — успех.

## 4. Результат повторного GET

| Поле | До PUT | После PUT | Изменение |
|---|---|---|---|
| Property ID | `3768329` | `3768329` | без изменений |
| Key | `ai-document` | `ai-document` | без изменений |
| Version | `1` | `2` | **+1 (ожидаемо)** |
| schemaVersion | `1` | `1` | без изменений |
| documentType | `test-document` | `test-document` | без изменений |
| status | `draft` | `draft` | без изменений |
| templatePageId | `2129923` | `2129923` | без изменений |
| **templatePageVersion** | **`2`** | **`1`** | **изменено (цель)** |
| currentPageVersion | `1` | `1` | без изменений |
| createdAt | `2026-12-12T08:19:00Z` | `2026-12-12T08:19:00Z` | без изменений |
| updatedAt | `2026-12-12T08:19:00Z` | `2026-12-12T08:19:00Z` | без изменений |

## 5. Итог

**CONFIRMED.**

- ID свойства не изменился (`3768329`)
- `templatePageVersion` теперь равен `1` (соответствует `page.version.number` шаблона `2129923`)
- Все остальные поля `value` совпадают с исходным snapshot
- Версия Content Property изменилась ожидаемым образом: `1 → 2`
- Ни один другой объект не изменялся
