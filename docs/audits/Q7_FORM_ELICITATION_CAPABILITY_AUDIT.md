# Q7 — Read-only проверка отсутствия Form Elicitation capability

- **Дата:** 2026-12-13 (локальное время, +03:00)
- **Объект проверки:** как сервер `confluence-mcp-server` обрабатывает отсутствие у MCP-клиента поддержки Form Elicitation (`capabilities.elicitation.form`) и можно ли безопасно воспроизвести это состояние в VeAI.
- **Зависимости:** `io.modelcontextprotocol.sdk:mcp-core:2.2.0`, `io.modelcontextprotocol.sdk:mcp-json-jackson2:2.2.0` (эффективная версия Jackson `2.22.4`), Java 21.
- **Метод:** read-only изучение исходников проекта, исходников SDK 2.2.0 из локального Maven-репозитория (`mcp-core-2.2.0-sources.jar`), тестов проекта, а также локальной установки VeAI (документация + минифицированный код клиента + фактические файлы конфигурации). **Никакие изменения не вносились; live Elicitation не запускалась; Confluence не перезапускался; изменяющие MCP-инструменты не вызывались.**
- **Связанные документы:** `docs/audits/Q6_ELICITRESULT_CONTENT_COMPATIBILITY.md`, `docs/audits/Q5_ELICITATION_CANCELLATION_VERIFICATION.md`, `docs/audits/ELICITATION_LIVE_VERIFICATION.md`.

> **Важно.** В отчёте разделены: (а) **подтверждённые факты** (код/документация/конфигурация, прочитанные напрямую), (б) **результаты анализа исходников** (выводы из чтения кода), (в) **результаты локальной проверки VeAI**, (г) **предположения**, (д) **ограничения**. Поведение, покрытое тестами, и поведение, установленное только чтением кода, помечены отдельно.

---

## 1. Подтверждённые факты

### 1.1 Серверная реализация (код проекта)

- **Точка получения capabilities.** Сервер не запрашивает capabilities явно — он читает их из `McpSyncServerExchange`, который SDK заполняет из `initialize`-запроса клиента. Единственное место чтения:
  - `ExchangeElicitationTransport.supportsFormElicitation()` — `src/main/java/org/example/confirmation/ExchangeElicitationTransport.java:33-37`:
    ```java
    McpSchema.ClientCapabilities capabilities = exchange.getClientCapabilities();
    return capabilities != null
            && capabilities.elicitation() != null
            && capabilities.elicitation().form() != null;
    ```
- **Определение поддержки.** `ElicitationConfirmationProvider.confirm()` делегирует проверку транспорту и **до** неё ничего не вызывает:
  - `src/main/java/org/example/confirmation/ElicitationConfirmationProvider.java:65-66`:
    ```java
    if (!transport.supportsFormElicitation()) {
        return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);
    }
    ```
  - Вызов транспорта `transport.createElicitation(...)` идёт **после** этой проверки (`ElicitationConfirmationProvider.java:73`).
- **`CONFIRMATION_UNAVAILABLE` как единственный исход при отсутствии capability.** `ConfirmationOutcome.CONFIRMATION_UNAVAILABLE` — «The client did not declare form-elicitation capability; SDK was not invoked» (`ConfirmationOutcome.java`).
- **Только два вызывающих сервиса, оба останавливаются до записи:**
  - `PublicationService.java:219-221` — `provider.confirm(...)`; `if (!confirmation.isConfirmed()) return fail(...)` **до** любых CAS-записей.
  - `DocumentStatusService.java:133-135` — `provider.confirm(...)`; `if (!result.isConfirmed()) return fail(...)` **до** шагов записи (update_ai_document и т.д.).
- **Провайдер создаётся на каждый вызов инструмента** с реальным `exchange` и общим `Semaphore`:
  - `ConfluenceMcpServer.java:81-83` (`publish_document`) и `ConfluenceMcpServer.java:492-494` (`update_document_status`).
- **`isConfirmed()` истинен только для `CONFIRMED`** (`ConfirmationResult.java`, `isConfirmed()`); для `CONFIRMATION_UNAVAILABLE` — `false`, `content()` пуст.
- **Конфигурация elicitation** (`ElicitationConfig.java`): `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` (default 120), `CONFLUENCE_ELICITATION_MAX_CONCURRENT` (default 3). На capability-проверку не влияет.

### 1.2 SDK 2.2.0 (структура capabilities)

- `McpSchema.ClientCapabilities` — `io/modelcontextprotocol/spec/McpSchema.java` (mcp-core 2.2.0): поле `elicitation` типа `Elicitation`, nullable.
- `McpSchema.Elicitation` — record с полями `form` (`Form`, nullable) и `url` (`Url`, nullable). Пустой объект `{}` по спецификации эквивалентен поддержке только `form`.
- Builder: `elicitation(boolean form, boolean url)` → `new Elicitation(form ? new Form() : null, url ? new Url() : null)`. То есть:
  - `elicitation(true, false)` → `form` присутствует, `url` = null;
  - `elicitation(false, false)` → оба null (пустой объект);
  - `elicitation()` (deprecated) → оба null.

### 1.3 Тесты (что покрыто)

- **`ElicitationConfirmationProviderTest.missingCapabilityReturnsUnavailableWithoutCallingTransport()`** — единственный тест, прямо проверяющий «capability отсутствует»:
  - ставит `FakeTransport.supported = false`;
  - утверждает `CONFIRMATION_UNAVAILABLE`, **`createElicitationCalls == 0`** (SDK не вызывался), пустой `content()`, `isConfirmed() == false`.
  - Это подтверждает: при отсутствии capability транспорт **не вызывается** и исход — `CONFIRMATION_UNAVAILABLE`.
- **`ExchangeElicitationTransportTest`** строит реальный `McpSyncServerExchange` с `ClientCapabilities.builder().elicitation(true, false)` (т.е. `form` **присутствует**) — но использует его только для проверки нормализации таймаута/ошибки, **не** для capability-проверки.
- **`ElicitationConcurrencyTest`** — проверяет семафор (лимит одновременных подтверждений), не capability.

### 1.4 Локальная установка VeAI

- **Версия:** `@veai-ru/ai-agent` **0.8.0** (bundle `4.1.0`), из `package.json` в `.../install/releases/0.8.0+0.5.0/node_modules/@veai-ru/ai-agent`.
- **Подключение confluence-mcp:** проект-уровневый STDIO-сервер в `<project>/.veai/mcp.json` → `cmd.exe /c run-confluence-mcp.bat` → `java -jar target/confluence-mcp-server-1.0-SNAPSHOT-jar-with-dependencies.jar`. (Значения `CONFLUENCE_TOKEN` и других секретов в `run-confluence-mcp.bat` **не приводятся**.)
- **Глобальные настройки** `~/.veai/settings.json` содержат только `tui.recentModels` и `extensions.disabledBuiltin`; ключа `elicitation` **нет** (значит, по умолчанию включён).
- **`mcp.log`** отсутствует/пуст; **`mcp-cache.json`** хранит только метаданные инструментов сервера (описания), **не** capabilities клиента.

---

## 2. Результаты анализа исходников (сервер)

### 2.1 Матрица четырёх сценариев

Проверка `supportsFormElicitation()` — конъюнкция трёх условий (`capabilities != null && elicitation() != null && form() != null`):

| Сценарий | `capabilities` | `elicitation()` | `form()` | `supportsFormElicitation()` | Исход `confirm()` | `createElicitation` |
|---|---|---|---|---|---|---|
| 1. capabilities отсутствуют | `null` | — | — | `false` | `CONFIRMATION_UNAVAILABLE` | **нет** |
| 2. `elicitation` отсутствует | объект | `null` | — | `false` | `CONFIRMATION_UNAVAILABLE` | **нет** |
| 3. `elicitation` есть, `form` отсутствует | объект | объект | `null` | `false` | `CONFIRMATION_UNAVAILABLE` | **нет** |
| 4. `form` присутствует | объект | объект | объект | `true` | → `tryAcquire()` → `createElicitation(...)` | **да** |

- **Этап возврата `CONFIRMATION_UNAVAILABLE`:** самое начало `confirm()`, **до** `semaphore.tryAcquire()` и **до** любого обращения к транспорту/SDK. (Второй путь к тому же исходу — исчерпанный семафор, `ElicitationConfirmationProvider.java:68-70`.)
- **Может ли при отсутствии Form Elicitation вызваться `createElicitation`?** Нет. Единственный вызывающий код — `ElicitationConfirmationProvider.confirm()`, и он возвращает `CONFIRMATION_UNAVAILABLE` до строки `transport.createElicitation(...)` (`:73`). Транспорт `ExchangeElicitationTransport.createElicitation()` (`:41-46`) вызывается только из провайдера, после capability-проверки.
- **Может ли начаться запись в Confluence?** Нет. Оба сервиса (`PublicationService`, `DocumentStatusService`) при `!isConfirmed()` возвращают `fail(...)` **до** любых CAS-записей. `CONFIRMATION_UNAVAILABLE` → `isConfirmed() == false` → запись не начинается.

### 2.2 Что подтверждено тестами, а что — только чтением кода

- **Подтверждено тестом:** «capability отсутствует → `CONFIRMATION_UNAVAILABLE`, SDK-транспорт не вызывается, запись не авторизована» (`ElicitationConfirmationProviderTest.missingCapabilityReturnsUnavailableWithoutCallingTransport`).
- **Подтверждено только чтением кода (нет прямого теста):** различие трёх «отсутствующих» форм — `capabilities == null` (сценарий 1), `elicitation() == null` (сценарий 2), `form() == null` (сценарий 3). Ни один тест не прогоняет эти три формы через реальный `McpSyncServerExchange`/`ExchangeElicitationTransport.supportsFormElicitation()`. Единственная реальная capability в тестах — `elicitation(true, false)` (сценарий 4, `form` присутствует), и она используется лишь для проверки таймаута/ошибки.
- **Вывод:** логика «все три null-проверки дают `false`» следует из кода однозначно, но **не покрыта** целевым тестом на четыре формы.

---

## 3. Результаты локальной проверки VeAI

### 3.1 Как VeAI формирует MCP client capabilities

Минифицированный код клиента `dist/mcp-adapter.js`, метод `buildClientCapabilities`:

```js
buildClientCapabilities(t){return{
  ...t.openUi===!1 ? {} : {extensions:{"io.modelcontextprotocol/ui":{mimeTypes:[...]}}},
  ...this.samplingConfig ? {sampling:{}} : {},
  ...this.rootsFor(t) ? {roots:{}} : {},
  ...this.elicitationConfig ? {elicitation:{form:{}, ...this.elicitationConfig.allowUrl?{url:{}}:{}}} : {}
}}
```

**Ключевой вывод:** `elicitation.form` объявляется **тогда и только тогда**, когда `this.elicitationConfig` установлен.

### 3.2 Когда `elicitationConfig` устанавливается

В `initializeMcp` (тот же файл):

```js
E.settings?.elicitation !== false && a && p && b.setElicitationConfig({ui:p, allowUrl:c==="tui"})
```

где `a = t.hasUI` (наличие UI), `p` — обработчик UI-запросов (есть только при UI), `c = t.mode`. То есть `elicitation.form` объявляется, когда **все** условия истинны:

1. глобальная настройка `elicitation` **не** равна `false`;
2. клиент **имеет UI** (`hasUI`);
3. доступен UI-обработчик запросов.

### 3.3 Отвечают ли на пункты Части 2

1. **Версия клиента:** 0.8.0 (bundle 4.1.0).
2. **Как формируются capabilities:** `buildClientCapabilities()`; `elicitation.form` — условно, только при установленном `elicitationConfig`.
3. **Объявляет ли клиент `elicitation.form`:** **да, но условно** — в интерактивной TUI-сессии (UI есть, `elicitation` не `false`) capability объявляется; в headless/print/JSON-запуске (нет UI) — **не** объявляется.
4. **Штатная настройка/режим отключения только Form Elicitation:**
   - `settings.elicitation: false` отключает весь elicitation-блок (и `form`, и `url`) — это **глобальная** настройка (`~/.veai/settings.json`), не per-session; в документации не описана как отдельный переключатель (в docs упоминается только поведение `afk`).
   - Отдельного per-session переключателя «только form» в документации **нет**.
   - Режим `afk` capability **не отключает** — он **отменяет** диалог (capability остаётся объявленным, исход — `CANCELLED_BY_USER`, а не `CONFIRMATION_UNAVAILABLE`). Значит, `afk` — **не** способ воспроизвести «нет form capability».
5. **Отдельная MCP-сессия с тем же сервером, но без Form Elicitation, без изменения глобальных настроек и без влияния на рабочую сессию:** **да** — headless print/JSON-запуск (`veai -p "..."` / `--mode json -p "..."`) идёт отдельным процессом без UI → `hasUI == false` → `elicitationConfig` не устанавливается → `elicitation.form` **не** объявляется. Глобальные настройки не меняются, рабочая сессия не затрагивается.
6. **Достоверное подтверждение фактических capabilities из логов/диагностики:** **нет прямого источника.** `mcp.log` пуст/отсутствует; `mcp-cache.json` хранит только метаданные инструментов сервера, не capabilities клиента; сам сервер capabilities клиента **не логирует** (в стартовом логе только `requestTimeout`/`maxConcurrent`). Единственный надёжный сигнал — **поведенческий**: в headless-запуске вызов инструмента, требующего подтверждения, должен вернуть `CONFIRMATION_UNAVAILABLE`.

> **Примечание по методологии:** отсутствие capability **не** выводится из того, что UI не показывает диалог. Вывод строится на коде клиента (`buildClientCapabilities` + условие установки `elicitationConfig`) и на поведенческом критерии (`CONFIRMATION_UNAVAILABLE`).

---

## 4. Предположения

- **P1.** В текущей интерактивной TUI-сессии (эта) VeAI **объявляет** `elicitation.form` (UI есть, `elicitation` не `false`). Основание: код `buildClientCapabilities` + условие установки `elicitationConfig`. Не подтверждено живым прогоном.
- **P2.** В headless print/JSON-запуске VeAI **не объявляет** `elicitation.form` (нет UI). Основание: то же условие `a = t.hasUI`. Не подтверждено живым прогоном.
- **P3.** `settings.elicitation: false` действительно снимает capability (код `E.settings?.elicitation !== false`), но это глобальное изменение — противоречит ограничениям задачи.

---

## 5. Ограничения исследования

- **L1.** Четыре формы capabilities (сценарии 1–3) **не покрыты** целевым тестом через реальный SDK-транспорт; установлены только чтением кода.
- **L2.** Поведение VeAI (P1, P2) установлено **чтением минифицированного кода**, а не живым прогоном; live Elicitation по условиям задачи не запускалась.
- **L3.** Нет прямого лога/диагностики, фиксирующего capabilities клиента; `mcp-cache.json` и `mcp.log` не являются источником.
- **L4.** Headless-прогон (вариант A) доходит до capability-проверки **только** если документ находится в состоянии, проходящем все предпроверки (валидный статус, нет pending-операции, совпадение версии, иерархия). Иначе инструмент завершится раньше (`INVALID_STATUS`, `PENDING_OPERATION_EXISTS`, `VERSION_MISMATCH`, …) и capability-проверка не выполнится.
- **L5.** Headless-прогон — это live-вызов к Confluence (чтение состояния документа). По замыслу он **не** должен писать (остановка на `CONFIRMATION_UNAVAILABLE` до записи), но это live-взаимодействие, а не изолированный unit-тест.
- **L6.** Исследование read-only: ни один из вариантов (A/B/C) **не реализован**.

---

## 6. Оценка вариантов безопасного тестирования (Часть 3)

### Вариант A. Отключить Form Elicitation в VeAI для отдельной сессии (headless print/JSON)

- **Реализуемость:** высокая. `veai -p "..."` / `--mode json -p "..."` — отдельный процесс без UI → `elicitation.form` не объявляется. Глобальные настройки не меняются, рабочая сессия не затрагивается.
- **Необходимые изменения:** нет в конфигурации. Нужен headless-запуск, указывающий на тот же `confluence-mcp` (проектный `mcp.json`), и документ в состоянии, доходящем до `confirm()` (см. L4).
- **Риски:** (a) live-вызов к Confluence (чтение); (b) инструмент может не дойти до capability-проверки из-за предпроверок (L4); (c) покрывает только форму «`elicitation` отсутствует целиком» (нет UI → нет ключа `elicitation`), а **не** форму «`elicitation` есть, `form` отсутствует» (сценарий 3); (d) `afk` **не подходит** (capability остаётся, исход `CANCELLED_BY_USER`).
- **Достоверность для Q7:** **высокая** для сценария «capability отсутствует → `CONFIRMATION_UNAVAILABLE`, запись не начинается» — проходит реальный SDK-handshake и реальную серверную проверку end-to-end.

### Вариант B. Отдельный тестовый MCP-клиент без Form Elicitation

- **Реализуемость:** средняя. Требуется написать небольшой MCP-клиент (Node/Python на MCP SDK), который подключается к STDIO-серверу `confluence-mcp`, объявляет capabilities **без** `elicitation.form` (и, при желании, с `elicitation` без `form`) и вызывает инструмент, требующий подтверждения.
- **Необходимые изменения:** новый файл-клиент (артефакт). **Вывод за рамками текущей read-only задачи** — реализация не требуется сейчас.
- **Риски:** (a) лишний артефакт и работа по написанию клиента; (b) корректная реализация MCP-handshake; (c) та же live-зависимость от Confluence, что и у A.
- **Достоверность для Q7:** **наивысшая** — клиент **точно контролирует** объявленные capabilities, поэтому можно воспроизвести **каждую** из четырёх форм (сценарии 1–4), включая «`elicitation` есть, `form` отсутствует» (сценарий 3), который A не покрывает.

### Вариант C. Unit/integration-тест с capabilities без `form`

- **Реализуемость:** высокая (частично уже есть). `ElicitationConfirmationProviderTest` уже покрывает «не поддерживается → `UNAVAILABLE`, транспорт не вызывается». Не хватает теста, прогоняющего **реальный** `ExchangeElicitationTransport.supportsFormElicitation()` на четырёх формах `ClientCapabilities` (через реальный `McpSyncServerExchange`, как уже делает `ExchangeElicitationTransportTest` с `elicitation(true,false)`).
- **Необходимые изменения:** расширение/новый тест. **Вывод за рамками текущей read-only задачи.**
- **Риски:** (a) проверяет серверную логику capability-проверки в изоляции, **не** реальный handshake VeAI; (b) не подтверждает, что VeAI реально опускает capability в живой сессии.
- **Достоверность для Q7:** **средне-высокая** для серверной логики (все четыре сценария), **низкая** для утверждения «VeAI не объявляет capability».

---

## 7. Вывод и статус Q7

**Однозначный вывод: `LIVE_TEST_FEASIBLE`.**

- Серверная обработка отсутствия Form Elicitation **понятна и частично подтверждена тестом**: при отсутствии `capabilities.elicitation.form` провайдер возвращает `CONFIRMATION_UNAVAILABLE` **до** вызова `createElicitation` и **до** любой записи в Confluence; оба сервиса останавливаются на `!isConfirmed()`.
- Состояние «клиент не объявляет `elicitation.form`» **можно безопасно воспроизвести в VeAI** через headless print/JSON-запуск (вариант A) — отдельный процесс, без изменения глобальных настроек и без влияния на рабочую сессию. Это live-тест, не запускающий live Elicitation (capability отсутствует → `createElicitation` не вызывается).
- **Оговорка:** вариант A покрывает форму «`elicitation` отсутствует целиком». Для полного четырёхсценарного матрикса (включая «`elicitation` есть, `form` отсутствует») точнее **вариант B** (тестовый клиент) или **вариант C** (расширенный unit-тест) — оба требуют создания кода/теста, т.е. выходят за рамки текущей read-only задачи.

**Рекомендуемый следующий шаг:**
1. Провести **вариант A** — headless `veai -p` (или `--mode json -p`) вызов `update_document_status`/`publish_document` на документе, доходящем до `confirm()`, и зафиксировать исход `CONFIRMATION_UNAVAILABLE` + отсутствие записи (проверить, что версия/содержимое страницы не изменились).
2. Параллельно (отдельной задачей, с разрешением на изменения) закрыть разрыв L1 — добавить unit-тест, прогоняющий реальный `ExchangeElicitationTransport.supportsFormElicitation()` на четырёх формах `ClientCapabilities` (вариант C), либо подготовить тестовый клиент (вариант B) для точного воспроизведения сценария 3.

---

## 8. Live-проверка (Q7) — headless VeAI

- **Дата и время:** 2026-12-13 14:55 (+03:00) / `2026-12-13T11:55Z`.
- **Цель:** воспроизвести состояние «клиент не объявляет `elicitation.form`» живым headless-вызовом `update_document_status` и зафиксировать исход `CONFIRMATION_UNAVAILABLE` + отсутствие записи в Confluence.

### 8.1 Способ запуска headless VeAI

- Команда (в каталоге проекта `C:\develop\trobot\confluence-mcp-server`):
  ```
  veai --mode json --model custom-localhost-1235/qwen/qwen3.8-27b -p "<промпт: один вызов update_document_status, page_id=3965040, target_status=approved, не повторять>" < /dev/null
  ```
- **Отдельный процесс:** `veai` запущен как отдельный процесс (print/JSON-режим, без UI) — **не** рабочая интерактивная сессия. Рабочая сессия оставалась запущенной и не использовалась для headless-вызова.
- **Отдельное MCP-соединение:** headless-процесс сам поднял проектный STDIO-сервер `confluence-mcp` (одобрение `project-server-approvals.json` → `c:/develop/trobot/confluence-mcp-server` → `own:confluence-mcp: allow`).
- **Актуальный JAR:** `<project>/.veai/mcp.json` → `run-confluence-mcp.bat` → `java -jar target/confluence-mcp-server-1.0-SNAPSHOT-jar-with-dependencies.jar` (JAR от 2026-12-13 10:33) — тот же артефакт, что использует рабочая сессия. Конфигурация и JAR не изменялись.
- **Отсутствие UI:** print/JSON-режим → `hasUI == false` → `elicitationConfig` не устанавливается → `elicitation.form` **не** объявляется (см. раздел 3.2). Глобальные настройки не менялись, Brave mode не запускался.

### 8.2 Исходные метаданные (до вызова, `get_document_metadata`, page_id `3965040`)

| Поле | Значение |
|---|---|
| `status` | `review` |
| `currentPageVersion` | `1` |
| `updatedAt` | `2026-12-13T08:34:41.420083100Z` |
| `version_consistent` | `true` |
| `history_consistent` | `true` |
| `is_managed_document` | `true` |
| `pendingStatusEvent` | отсутствует |

Состояние соответствует ожидаемому (статус `review`, история и версии консистентны, pending-операций нет) — шаг 1 пройден.

### 8.3 Полный ответ `update_document_status` (headless)

**ФАКТ:** вызов выполнен **один раз** и отклонён на этапе валидации аргументов по MCP-схеме — **до** бизнес-логики и capability-проверки. Ожидаемый `code=CONFIRMATION_UNAVAILABLE` **не получен**.

- Текст ответа инструмента (дословно):
  > `Failed to call tool: data/page_id must be string`
  >
  > Expected parameters:
  > - `reason` (string) — Причина перехода; обязательна для review→draft и *→rejected, необязательна для остальных
  > - `target_status` (enum: `draft`, `review`, `approved`, `rejected`) *required*
  > - `page_id` (string) *required* — Числовой ID управляемого ИИ-документа
- Детали вызова (из события `toolResult`): `{ "mode": "call", "error": "call_failed", "server": "confluence-mcp", "tool": "update_document_status", "canonicalTool": "confluence-mcp_update_document_status", "message": "data/page_id must be string" }`, `isError: true`.
- **Причина (ФАКТ):** модель передала `page_id` как **число** `3965040`, тогда как схема инструмента требует **строку** (`"3965040"`). Ошибка валидации типов на стороне MCP-клиента/схемы, а не серверная логика подтверждения.

### 8.4 Итоговые метаданные (после вызова, `get_document_metadata`, page_id `3965040`)

| Поле | Значение |
|---|---|
| `status` | `review` |
| `currentPageVersion` | `1` |
| `updatedAt` | `2026-12-13T08:34:41.420083100Z` |
| `version_consistent` | `true` |
| `history_consistent` | `true` |
| `is_managed_document` | `true` |
| `pendingStatusEvent` | отсутствует |

### 8.5 Сравнение до/после

- **Полное совпадение** исходного и итогового состояния: `status`, `currentPageVersion`, `updatedAt`, `version_consistent`, `history_consistent`, `pendingStatusEvent` не изменились.
- **Записей в Confluence не произошло** (согласуется с тем, что вызов отклонён до бизнес-логики).

### 8.6 Факты и предположения

- **ФАКТ:** headless-вызов `update_document_status` выполнен один раз, отклонён на валидации схемы (`page_id` числом вместо строки), до capability-проверки/`confirm()`; состояние документа не изменилось; повторный вызов **не** выполнялся (явный запрет задачи).
- **ФАКТ:** headless-процесс — отдельный, с отдельным MCP-соединением и тем же актуальным JAR; UI отсутствует, `elicitation.form` не объявляется (по коду клиента, раздел 3.2).
- **ПРЕДПОЛОЖЕНИЕ (первый прогон):** при корректном `page_id` (строка) вызов дойдёт до `confirm()` и вернёт `CONFIRMATION_UNAVAILABLE` без записи. Основание — код и тест (разделы 1–2). **Подтверждено живым прогоном в 8.8.**

### 8.7 Ограничения этой live-проверки

- **L7.** Первый прогон не подтвердил поведение: вызов не дошёл до capability-проверки из-за ошибки типов аргумента (`page_id` числом). Поведение подтверждено повторной попыткой (8.8).
- **L8.** Повторный вызов с корректным `page_id` (строкой) выполнен **один раз** по явном разрешении пользователя (8.8); дополнительных попыток не было.
- **L9.** Headless print/JSON-режим на Windows: запуск поддерживается, но официально «не поддерживается и не тестировался» (`agent-docs/ci.md`); результат может отличаться от Linux/macOS.
- **L10.** Проверка не покрывает сценарий 3 («`elicitation` есть, `form` отсутствует») — headless-клиент опускает весь блок `elicitation` (сценарий 1/2); см. раздел 6, вариант A.

### 8.8 Повторная попытка (разрешена пользователем)

- **Дата и время:** 2026-12-13 15:00 (+03:00) / `2026-12-13T12:00Z`.
- **Разрешение:** пользователь явно разрешил одну повторную попытку live-проверки.
- **Среда:** та же подготовленная headless-среда — отдельный процесс VeAI в JSON-режиме, отдельное MCP-соединение, тот же актуальный JAR, без UI и без Form Elicitation capability.
- **Аргументы (корректные типы):** `page_id` — строка `"3965040"`, `target_status` — строка `"approved"`.
- **Вызов выполнен один раз; повторных попыток не было.**

**Полный ответ `update_document_status` (дословно):**

```json
{"success":false,"code":"CONFIRMATION_UNAVAILABLE","page_id":"3965040","from_status":"review","to_status":"approved","page_version":1,"event_id":null,"confirmation_outcome":"CONFIRMATION_UNAVAILABLE","completed_steps":[],"error_message":"confirmation outcome: CONFIRMATION_UNAVAILABLE","retryable":false,"details":null}
```

- **Совпадение с ожидаемым:** `success=false` ✓, `code=CONFIRMATION_UNAVAILABLE` ✓, Elicitation не вызвана (сервер отказал до записи) ✓, `completed_steps=[]` (ни одного шага не выполнено) ✓, `retryable=false`.
- **Вывод (ФАКТ):** сервер обнаружил отсутствие Form Elicitation capability и вернул `CONFIRMATION_UNAVAILABLE` **до** любой записи — цель Q7 достигнута end-to-end.

**Метаданные до/после (page_id `3965040`):**

| Поле | До | После |
|---|---|---|
| `status` | `review` | `review` |
| `currentPageVersion` | `1` | `1` |
| `updatedAt` | `2026-12-13T08:34:41.420083100Z` | `2026-12-13T08:34:41.420083100Z` |
| `version_consistent` | `true` | `true` |
| `history_consistent` | `true` | `true` |
| `is_managed_document` | `true` | `true` |
| `pendingStatusEvent` | отсутствует | отсутствует |

- **Сравнение:** полное совпадение; записей в Confluence не произошло.

### 8.9 Статус live-проверки Q7

- **`LIVE_TEST_PASSED`** (подтверждено): headless-среда (отдельный процесс, актуальный JAR, без UI, без `elicitation.form`) + корректные аргументы → сервер вернул `CONFIRMATION_UNAVAILABLE` до записи; состояние документа `3965040` не изменилось.
- **Безопасность подтверждена:** записей в Confluence не произошло, `completed_steps=[]`, метаданные до/после идентичны.
- **Оговорка:** подтверждена форма «`elicitation` отсутствует целиком» (headless-клиент не объявляет capability). Сценарий 3 («`elicitation` есть, `form` отсутствует») по-прежнему не покрыт живым прогоном — см. раздел 6, варианты B/C.

---

## Приложение. Просмотренные файлы и настройки (без секретов)

**Проект `confluence-mcp-server`:**
- `src/main/java/org/example/confirmation/ElicitationConfirmationProvider.java`
- `src/main/java/org/example/confirmation/ExchangeElicitationTransport.java`
- `src/main/java/org/example/confirmation/ElicitationTransport.java`
- `src/main/java/org/example/confirmation/UserConfirmationProvider.java`
- `src/main/java/org/example/confirmation/ConfirmationResult.java`
- `src/main/java/org/example/confirmation/ConfirmationOutcome.java`
- `src/main/java/org/example/ConfluenceMcpServer.java` (wiring: строки 81-83, 492-494)
- `src/main/java/org/example/service/PublicationService.java` (строки 219-221)
- `src/main/java/org/example/service/DocumentStatusService.java` (строки 133-135)
- `src/main/java/org/example/config/ElicitationConfig.java`
- `src/test/java/org/example/confirmation/ElicitationConfirmationProviderTest.java`
- `src/test/java/org/example/confirmation/ExchangeElicitationTransportTest.java`
- `src/test/java/org/example/confirmation/ElicitationConcurrencyTest.java`
- `pom.xml` (версии SDK)
- `docs/audits/Q6_ELICITRESULT_CONTENT_COMPATIBILITY.md` (формат)

**SDK 2.2.0 (из Maven-репозитория):**
- `mcp-core-2.2.0-sources.jar` → `io/modelcontextprotocol/spec/McpSchema.java` (`ClientCapabilities`, `Elicitation`, `Form`, builder `elicitation(boolean,boolean)`)

**VeAI (локальная установка 0.8.0 / bundle 4.1.0):**
- `agent-docs/mcp.md`, `agent-docs/settings.md` (строки 224, 307), `agent-docs/ci.md` (print/JSON)
- `dist/mcp-adapter.js` (`buildClientCapabilities`, `initializeMcp`, `setElicitationConfig`)
- `package.json` (версия)
- `~/.veai/settings.json` (ключи: `tui.recentModels`, `extensions.disabledBuiltin`; ключа `elicitation` нет)
- `~/.veai/mcp.json` (идея/jb-idea/postgres-mcp; секреты не приведены)
- `<project>/.veai/mcp.json` (confluence-mcp → `run-confluence-mcp.bat`)
- `run-confluence-mcp.bat` (только структура запуска; **значения токенов не приведены**)
- `~/.local/share/veai-ai-agent/agent/mcp-cache.json` (только метаданные инструментов)
- `~/.local/share/veai-ai-agent/agent/mcp.log` (отсутствует/пуст)

**Ключевые участки кода (классы/методы):**
- `ExchangeElicitationTransport.supportsFormElicitation()` — capability-проверка (3 null-условия).
- `ElicitationConfirmationProvider.confirm()` — возврат `CONFIRMATION_UNAVAILABLE` до транспорта (`:65-66`), `createElicitation` после (`:73`).
- `PublicationService.publishDocument(...)` / `DocumentStatusService.updateDocumentStatus(...)` — остановка на `!isConfirmed()` до записи.
- VeAI `buildClientCapabilities()` — условное объявление `elicitation.form`; `initializeMcp` — условие установки `elicitationConfig` (`settings.elicitation !== false && hasUI && uiHandler`).

**Тесты, подтверждающие поведение:**
- `ElicitationConfirmationProviderTest.missingCapabilityReturnsUnavailableWithoutCallingTransport()` — `CONFIRMATION_UNAVAILABLE`, `createElicitationCalls == 0`.
- `ExchangeElicitationTransportTest` — реальный `McpSyncServerExchange` с `elicitation(true,false)` (только таймаут/ошибка, не capability).
- `ElicitationConcurrencyTest` — семафор (не capability).

**Статус Q7:** `LIVE_TEST_FEASIBLE` (вариант A — headless print/JSON). Для полного четырёхсценарного матрикса — `TEST_CLIENT_REQUIRED`/`AUTOMATED_TEST_ONLY` (варианты B/C, требуют создания кода/теста).
