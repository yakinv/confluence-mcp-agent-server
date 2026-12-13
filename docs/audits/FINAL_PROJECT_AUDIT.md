# Итоговый аудит проекта Confluence MCP Server

- **Дата:** 2026-12-13
- **Ветка:** `main`, **HEAD:** `ce7dfe5` ("docs: complete Form Elicitation capability audit")
- **Рабочее дерево:** чистое (no uncommitted changes)
- **Режим:** read-only, без коммитов

---

## 1. Обзор проекта

| Параметр | Значение |
|----------|----------|
| Язык | Java 21 (`maven.compiler.release=21`) |
| Сборка | Maven, fat-JAR через `maven-assembly-plugin` |
| MCP SDK | `io.modelcontextprotocol.sdk:mcp-core` 2.2.0 |
| Протокол | MCP STDIO (stdout — JSON-RPC, stderr — логирование) |
| Целевая система | Confluence Data Center / Server 8.2.3 |
| Логирование | SLF4J + slf4j-simple → stderr |
| CI | Bitbucket Pipelines (`mvn -B clean package`, image `maven:3.9-eclipse-temurin-21`) |

---

## 2. Инвентарь MCP-инструментов (11)

| # | Инструмент | Сервис | Назначение |
|---|-----------|--------|------------|
| 1 | `search_pages` | `PageService` | Поиск страниц по тексту |
| 2 | `list_pages` | `PageService` | Постраничный список страниц пространства |
| 3 | `get_page` | `PageService` | Получение страницы по ID |
| 4 | `get_page_template` | `TemplateService` | Содержимое активного шаблона |
| 5 | `list_templates` | `TemplateService` | Список активных шаблонов из каталога |
| 6 | `create_page` | `PageService` | Создание черновика (поддерживает `dry_run`) |
| 7 | `create_document` | `DocumentCreationService` | Создание управляемого ИИ-документа по шаблону |
| 8 | `update_page` | `PageService` | Обновление страницы (автоматический инкремент версии, `dry_run`) |
| 9 | `get_document_metadata` | `DocumentCreationService` | Чтение метаданных + проверка согласованности истории |
| 10 | `update_document_status` | `DocumentStatusService` | Переход статуса документа (Elicitation-подтверждение) |
| 11 | `publish_document` | `PublicationService` | Публикация approved-документа (5 recovery-веток) |

> **Несоответствие:** `AGENTS.md` (строка 19) указывает «10 MCP-инструментов». Фактически в `ConfluenceMcpServer.java` зарегистрировано **11**. README.md и PROJECT_PLANS.md корректно указывают 11.

---

## 3. Жизненный цикл документа

### Статусы (5)
`draft` → `review` → `approved` → `published`
`draft` → `rejected`
`review` → `rejected`
`review` → `draft` (возврат)

### Допустимые переходы (7)
| Откуда | Куда | Требует Elicitation |
|--------|------|---------------------|
| `draft` | `review` | Нет |
| `review` | `draft` | Нет |
| `review` | `approved` | **Да** |
| `draft` | `rejected` | **Да** |
| `review` | `rejected` | **Да** |
| `approved` | `published` | **Да** (через `publish_document`) |
| `rejected` | `draft` | Нет |

### Валидационная цепочка
1. `DocumentMetadataValidator` — структура и обязательные поля метаданных
2. `StatusTransitionPolicy` — допустимость перехода
3. `StatusHistoryValidator` — согласованность `ai-document-status-history`
4. `ContentPropertyService` — чтение/запись Content Properties

### Content Properties
| Ключ | Назначение |
|------|------------|
| `ai-document-template` | Метка шаблона (на страницах-шаблонах) |
| `ai-document` | Метка управляемого документа |
| `ai-document-status-history` | Аудит-трейл переходов статусов (JSON) |

---

## 4. Система Elicitation-подтверждения

### Реализовано
- **Phase 1:** Базовый контракт (`UserConfirmationProvider`, `ConfirmationRequest/Result/Outcome/Field`)
- **Phase 1.5:** MCP-адаптер (`ElicitationConfirmationProvider`, `ExchangeElicitationTransport`)
- **Phase 2:** Конфигурация (`ElicitationConfig`), тайм-ауты, лимиты конкурентности
- **Q5:** Проверка отмены/прерывания через VeAI — подтверждено
- **Q6:** Совместимость `ElicitResult.content` (MCP SDK 2.2.0) — подтверждено

### Открытые вопросы
- **Q7 (Form Elicitation):** Статус `LIVE_TEST_FEASIBLE` (вариант A — headless). Полная матрица 4 сценариев требует `TEST_CLIENT_REQUIRED` (варианты B/C). VeAI 0.8.0 (bundle 4.1.0) объявляет `elicitation.form` только при наличии UI и `elicitation` ≠ `false`. Режим `afk` отменяет диалог (`CANCELLED_BY_USER`), но не отключает capability.

### Brave-режим
Подтверждено: Brave **автоматически подтверждает** Elicitation без показа пользователю. **Не подходит** для операций, требующих осознанного согласия. Рекомендация: использовать обычный режим VeAI.

---

## 5. Публикация (`publish_document`)

### Recovery-ветки (5)
| Ветка | Сценарий |
|-------|----------|
| A | Успешная публикация (move + status) |
| B | Move выполнен, status не обновлён → восстановление |
| C | Move не выполнен, status обновлён → откат status |
| D | Оба выполнены, но `pendingPublication` осталась → очистка |
| E | Частичный сбой → диагностика + `pendingPublication` |

### Ключевые механизмы
- `movePage` — перемещение страницы в целевой каталог
- `attachmentsMatch` — проверка вложений перед публикацией
- `pendingPublication` — маркер незавершённой публикации для recovery
- `PublishTargetsConfig` — конфигурация целевых каталогов

### Статус
- Phase 3.4 (live integration test): **пройдена** (`ConfluencePublishDocumentIT`)
- Phase 3.5 (`recover_publication` как отдельный MCP-инструмент): **отложена**

---

## 6. Тестирование

| Категория | Кол-во | Результат |
|-----------|--------|-----------|
| Unit-тесты (всего) | **428** | 0 failures, 0 errors, BUILD SUCCESS |
| Интеграционные (IT) | 11 | Требуют `CONFLUENCE_INTEGRATION_TEST=true` + `-Pintegration` |
| Smoke test | 1 | `ConfluenceConnectionSmokeTest` (ручной запуск) |

### Распределение тестов
- Корень `org.example`: 10 файлов (ConfluenceClient, PageService, TemplateService, DocumentCreation, PublishDocument, UpdatePage, ListTemplates, ContentProperty, UpdatePageDiagnostics)
- `org.example.service`: 4 файла (DocumentCreationServiceGetMetadata, DocumentStatus, Publication, StatusTransitionPolicy)
- `org.example.confirmation`: 7 файлов (ConfirmationModels, ElicitResult, ElicitationCapability, Concurrency, Provider, ExchangeTransport × 2)
- `org.example.config`: 2 файла (ElicitationConfig, PublishTargetsConfig)
- Интеграционные: 8 файлов (CreateDocument, PublishDocument, UpdateDocument, UpdateDocumentStatus, CreatePage, UpdatePage, DocumentPreparation, ListTemplates)

> **Примечание:** Более ранние аудиты упоминали 417 тестов. Текущий прогон: **428** (11 новых тестов добавлены с тех пор).

---

## 7. Документация

### Основные документы
| Файл | Строк | Статус |
|------|-------|--------|
| `README.md` | 210 | Актуален (11 инструментов) |
| `PROJECT_PLANS.md` | 212 | Актуален (фазы, статусы) |
| `DOCUMENT_LIFECYCLE.md` | 255 | Актуален (5 статусов, 7 переходов) |
| `TEMPLATE_SYSTEM.md` | 180 | Актуален |
| `AGENTS.md` | — | **Несоответствие: 10 vs 11 инструментов** |
| `AGENT_INSTRUCTIONS.md` | — | Актуален |
| `CONFLUENCE_ENCODING_GUIDELINES.md` | — | Актуален |
| `design/ELICITATION_CONFIRMATION_DESIGN.md` | 684 | Актуален |
| `ELICITATION_PHASE1_PLAN.md` | — | Завершён |
| `ELICITATION_PHASE0_REPORT.md` | — | Завершён |

### Аудиты и отчёты (`docs/audits/`)
| Файл | Статус |
|------|--------|
| `Q4_A0_*.md`, `Q4_A1_*.md` | Закрыты |
| `Q5_ELICITATION_CANCELLATION_VERIFICATION.md` | Закрыт |
| `Q6_ELICITRESULT_CONTENT_COMPATIBILITY.md` | Закрыт |
| `Q7_FORM_ELICITATION_CAPABILITY_AUDIT.md` | **Открыт** (варианты B/C) |
| `PUBLISH_DOCUMENT_READINESS_AUDIT.md` | Закрыт |
| `PHASE3_4_LIVE_INTEGRATION_TEST.md` | Закрыт |
| `DOCUMENT_STATUS_LIFECYCLE_AUDIT.md` | Исторический (до `update_document_status`) |
| `ELICITATION_LIVE_VERIFICATION.md` | Закрыт |

---

## 8. Конфигурация (переменные окружения)

### Обязательные
| Переменная | Назначение |
|------------|------------|
| `CONFLUENCE_BASE_URL` | Базовый URL Confluence (HTTP/HTTPS) |
| `CONFLUENCE_TOKEN` | Токен API |

### Необязательные (с дефолтами)
| Переменная | Дефолт | Назначение |
|------------|--------|------------|
| `CONFLUENCE_CONNECT_TIMEOUT_SECONDS` | 10 | Таймаут подключения |
| `CONFLUENCE_REQUEST_TIMEOUT_SECONDS` | 30 | Таймаут запроса |
| `CONFLUENCE_SEARCH_LIMIT` | 10 | Лимит поиска (1–100) |
| `CONFLUENCE_TEMPLATES_ROOT_ID` | — | ID каталога шаблонов |
| `CONFLUENCE_DRAFTS_PARENT_ID` | — | Родительская страница черновиков |
| `CONFLUENCE_DEFAULT_SPACE_KEY` | — | Пространство по умолчанию |
| `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` | 120 | Тайм-аут Elicitation |
| `CONFLUENCE_ELICITATION_MAX_CONCURRENT` | 3 | Лимит конкурентных Elicitation |

---

## 9. Открытые задачи и отложенная работа

| Задача | Статус | Приоритет |
|--------|--------|-----------|
| `update_template_metadata` | Не реализован (упомянут в TEMPLATE_SYSTEM.md) | Средний |
| `list_documents` | Не реализован | Низкий |
| `recover_publication` (отдельный MCP-инструмент, фаза 3.5) | Отложена | Средний |
| Q7 варианты B/C (полная матрица Form Elicitation) | `TEST_CLIENT_REQUIRED` | Низкий |
| `request_id` идемпотентность | Не реализован | Низкий |
| Исправление `AGENTS.md` (10 → 11 инструментов) | Несоответствие | Низкий |

---

## 10. Несоответствия и замечания

| # | Описание | Влияние |
|---|----------|---------|
| 1 | `AGENTS.md` строка 19: «10 MCP-инструментов» vs фактические 11 | Документационная ошибка |
| 2 | Ранние аудиты упоминают 417 тестов; текущий прогон — 428 | Нормальная эволюция |
| 3 | `DocumentMetadataResult.java` отсутствует в `model/` — результат возвращается как `JsonNode` | Не ошибка, но отклонение от паттерна |
| 4 | `recover_publication` упоминается в PROJECT_PLANS как часть recovery-модели, но не зарегистрирован как отдельный инструмент | Ожидаемо (фаза 3.5 отложена) |

---

## 11. Интеграция с VeAI

- **Версия:** VeAI 0.8.0 (bundle 4.1.0)
- **`elicitation.form`:** Объявляется условно (UI present + `elicitation` ≠ `false`)
- **Brave-режим:** Автоматически подтверждает Elicitation — **не использовать** для операций с явным согласием
- **Рекомендация:** Обычный режим VeAI для подтверждаемых операций
- **Конфигурация MCP:** `.veai/mcp.json` (проектная)

---

## 12. Итоговая оценка

| Аспект | Оценка |
|--------|--------|
| Архитектура | ✅ Чёткое разделение слоёв (server → service → client) |
| Тестирование | ✅ 428 unit + 11 IT, 0 failures |
| Документация | ✅ Полная, с незначительным несоответствием в AGENTS.md |
| Elicitation | ✅ Phase 1/1.5/2 реализованы; Q7 частично открыт |
| Публикация | ✅ 5 recovery-веток, live-тест пройден |
| Жизненный цикл | ✅ 5 статусов, 7 переходов, валидация |
| CI/CD | ✅ Bitbucket Pipelines, `mvn -B clean package` |
| Готовность к эксплуатации | ✅ **Готов** (с оговорками по Q7 B/C и recover_publication) |

**Общий вердикт:** Проект в стабильном, рабочем состоянии. Все основные фазы реализованы и протестированы. Открытые задачи имеют низкий/средний приоритет и не блокируют эксплуатацию.
