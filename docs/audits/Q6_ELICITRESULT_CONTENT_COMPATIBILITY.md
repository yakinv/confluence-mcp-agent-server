# Q6 — Проверка совместимости `ElicitResult.content` (MCP SDK 2.2.0 / VeAI)

- **Дата:** 2026-12-13 (локальное время, +03:00)
- **Объект проверки:** структура и обработка результата MCP Form Elicitation — от JSON-RPC ответа клиента до бизнес-исхода `ConfirmationResult`.
- **Зависимости:** `io.modelcontextprotocol.sdk:mcp-core:2.2.0`, `io.modelcontextprotocol.sdk:mcp-json-jackson2:2.2.0`, `jackson-databind:2.22.4` (эффективная версия).
- **Метод:** изучение **реальных** исходников SDK 2.2.0 из локального Maven-репозитория (`mcp-core-2.2.0-sources.jar`, `mcp-json-jackson2-2.2.0-sources.jar`), эмпирическая проверка десериализации и полного пути через реальный `McpSyncServerExchange` на тех же JAR, анализ тестов проекта.
- **Связанные документы:** `docs/design/ELICITATION_CONFIRMATION_DESIGN.md` (разделы 5.2, 7.1), `docs/audits/ELICITATION_LIVE_VERIFICATION.md` (Accept/Decline), `docs/audits/Q5_ELICITATION_CANCELLATION_VERIFICATION.md` (Decline/AFK).

> **Важно.** В отчёте разделены (а) поведение SDK, подтверждённое исходниками и эмпирическими прогонами, (б) поведение сервера (код проекта) и (в) наблюдаемые живые результаты VeAI. Успешный бизнес-исход **не** трактуется как доказательство всех деталей сериализации.

---

## 1. Точная структура `ElicitResult` в SDK 2.2.0

Источник: `io/modelcontextprotocol/spec/McpSchema.java` (mcp-core 2.2.0), строки 5076–5160.

```java
@JsonInclude(JsonInclude.Include.NON_ABSENT)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ElicitResult(
    @JsonProperty("action")  Action action,                 // ОБЯЗАТЕЛЬНО (non-null)
    @JsonProperty("content") Map<String, Object> content,   // nullable
    @JsonProperty("_meta")   Map<String, Object> meta)      // nullable
    implements Result {

    public ElicitResult {
        Assert.notNull(action, "action must not be null");  // только action обязателен
    }

    @JsonCreator
    static ElicitResult fromJson(@JsonProperty("action") Action action,
            @JsonProperty("content") Map<String, Object> content,
            @JsonProperty("_meta") Map<String, Object> meta) {
        if (action == null) {
            logger.warn("...missing required field 'action'... using default 'cancel'");
            action = Action.CANCEL;                          // отсутствующий action → CANCEL
        }
        return new ElicitResult(action, content, meta);
    }

    public enum Action {
        @JsonProperty("accept")  ACCEPT,
        @JsonProperty("decline") DECLINE,
        @JsonProperty("cancel")  CANCEL
    }
}
```

### 1.1 Типы и nullable-семантика

| Поле | Тип | Nullable | Примечание |
|---|---|---|---|
| `action` | `ElicitResult.Action` (enum) | **нет** | `Assert.notNull` в компактном конструкторе; при отсутствии в JSON `fromJson` подставляет `CANCEL` (с WARN-логом) |
| `content` | `Map<String, Object>` | **да** | без `Assert.notNull`; по спецификации присутствует только при `accept`; при `decline`/`cancel` — `null` |
| `meta` | `Map<String, Object>` | **да** | без `Assert.notNull`; `_meta` |

### 1.2 Jackson-сериализация/десериализация

- **`@JsonIgnoreProperties(ignoreUnknown = true)`** — неизвестные *свойства* (лишние поля) при десериализации **игнорируются** (проверено: `{"action":"accept","content":{...},"extra":42}` → `extra` отброшен, результат корректен).
- **`@JsonInclude(NON_ABSENT)`** — при сериализации null-поля опускаются.
- **`@JsonCreator fromJson`** — единственный входной конструктор; единственный «умный» случай — `action == null` → `CANCEL`.
- **Объект маппинга:** `JacksonMcpJsonMapperSupplier.get()` возвращает **чистый** `new ObjectMapper()` без кастомной конфигурации enum. Следовательно:
  - неизвестные *значения enum* **не** мапятся в null и **не** игнорируются — они **бросают исключение** (см. 1.3);
  - `FAIL_ON_UNKNOWN_PROPERTIES` не влияет на enum (это разные механизмы).

### 1.3 Допустимые значения `action` (эмпирически подтверждено)

Enum принимает **только** lowercase-алиасы из `@JsonProperty`: `accept`, `decline`, `cancel`. Имена констант (`ACCEPT`, `DECLINE`, `CANCEL`) **не** принимаются.

| Wire-значение `action` | Результат десериализации |
|---|---|
| `"accept"` / `"decline"` / `"cancel"` | → `ACCEPT` / `DECLINE` / `CANCEL` |
| `"ACCEPT"`, `"Accept"`, `"Decline"` и т.п. (другой регистр) | **бросает исключение** |
| `"maybe"` и любое другое неизвестное | **бросает исключение** |
| отсутствует / `null` | → `CANCEL` (default из `fromJson`, WARN-лог) |

**Тип исключения зависит от способа вызова** (важно для пути данных, раздел 2):

- `ObjectMapper.readValue(String, Class)` (используется в `ElicitResultDeserializationTest`) → checked `com.fasterxml.jackson.databind.exc.InvalidFormatException` (наследуется от `IOException`).
- `ObjectMapper.convertValue(Map, Type)` (используется в реальном пути `unmarshalFrom`) → **unchecked `java.lang.IllegalArgumentException`** (Jackson оборачивает `InvalidFormatException`).

Оба случая подтверждены эмпирически на JAR 2.2.0 (см. раздел 6, «Метод эмпирической проверки»).

---

## 2. Путь данных: JSON-RPC → `ElicitResult` → `ConfirmationResult`

Полная цепочка (все ссылки — на исходники mcp-core 2.2.0 и код проекта):

```
JSON-RPC response от VeAI
  └─ McpServerSession.handle(JSONRPCResponse)                    [McpServerSession.java:225]
       └─ sink.success(response)  (совпадение по id)
  └─ McpServerSession.sendRequest(...).handle(...)               [McpServerSession.java:188-199]
       ├─ если response.error() != null → sink.error(new McpError(...))   → McpError (RuntimeException)
       └─ иначе → sink.next(transport.unmarshalFrom(result, ELICITATION_RESULT_TYPE_REF))
  └─ StdioServerTransportProvider.unmarshalFrom(data, typeRef)   [StdioServerTransportProvider.java:189]
       └─ jsonMapper.convertValue(data, typeRef)                 [JacksonMcpJsonMapper.java]
            ├─ валидный lowercase action → ElicitResult
            ├─ невалидный action (регистр/неизвестное) → IllegalArgumentException (RuntimeException)
            └─ отсутствующий action → ElicitResult(CANCEL, null)
  └─ McpSyncServerExchange.createElicitation(req).block()        [McpSyncServerExchange.java:103]
       └─ .block() пробрасывает RuntimeException как есть
  └─ ExchangeElicitationTransport.createElicitation(req)         [ExchangeElicitationTransport.java:44]
       ├─ catch RuntimeException:
       │    ├─ isSdkTimeout(e) (TimeoutException в цепочке причин) → throw ElicitationTimeoutException
       │    └─ иначе → rethrow (IllegalArgumentException, McpError и др.)
  └─ ElicitationConfirmationProvider.confirm(req)                [ElicitationConfirmationProvider.java:66]
       ├─ !supportsFormElicitation() → CONFIRMATION_UNAVAILABLE (SDK не вызывается)
       ├─ !semaphore.tryAcquire()  → CONFIRMATION_UNAVAILABLE (лимит исчерпан)
       ├─ catch ElicitationTimeoutException → CONFIRMATION_TIMEOUT
       ├─ catch Exception (остальное)      → CONFIRMATION_FAILED
       └─ mapResult(result)                                    [ElicitationConfirmationProvider.java:140]
            ├─ result == null || action == null → CONFIRMATION_INCOMPLETE
            ├─ ACCEPT:
            │    ├─ content != null && "confirm".equals(content.get("decision")) → CONFIRMED
            │    ├─ "decline".equals(decision) → DECLINED_BY_USER
            │    └─ иначе (нет decision / пусто / неизвестное / не-String) → CONFIRMATION_INCOMPLETE
            ├─ DECLINE → DECLINED_BY_USER
            └─ CANCEL  → CANCELLED_BY_USER
  └─ ConfirmationResult (record)                                 [ConfirmationResult.java]
       └─ конструктор повторно проверяет инвариант CONFIRMED:
            rawAction == "accept"  И  content.decision == "confirm"  (иначе IllegalArgumentException)
```

### 2.1 Где извлекается `decision` и какой у него тип

- `decision` извлекается в `ElicitationConfirmationProvider.mapResult` (строка ~146):
  ```java
  Object decision = rawContent == null ? null : rawContent.get("decision");
  ```
- **Фактический Java-тип значения:** `Object`. В реальном пути `content` — `Map<String, Object>`, поэтому `decision` — произвольный `Object` (String, Integer, Boolean, вложенный Map и т.д.).
- Сравнение — `"confirm".equals(decision)` (метод `String.equals`): возвращает `true` **только** если `decision` является именно `String` со значением `"confirm"`. Для `Integer 123`, `""`, `"maybe"`, `null` — `false`.

### 2.2 Ключевые проверки и их исходы

| Ситуация | Где обрабатывается | Исход |
|---|---|---|
| capability `elicitation.form` отсутствует | `ExchangeElicitationTransport.supportsFormElicitation` (до вызова SDK) | `CONFIRMATION_UNAVAILABLE` |
| `result == null` или `action == null` | `mapResult` | `CONFIRMATION_INCOMPLETE` |
| `ACCEPT` + `decision=confirm` | `mapResult` | `CONFIRMED` |
| `ACCEPT` + `decision=decline` | `mapResult` | `DECLINED_BY_USER` |
| `ACCEPT` + (нет `decision` / пусто / неизвестное / не-String) | `mapResult` | `CONFIRMATION_INCOMPLETE` |
| `DECLINE` (любой content) | `mapResult` | `DECLINED_BY_USER` |
| `CANCEL` (любой content) | `mapResult` | `CANCELLED_BY_USER` |
| невалидный `action` (регистр/неизвестное) | SDK `convertValue` → `IllegalArgumentException` → `catch Exception` | `CONFIRMATION_TIMEOUT`? **нет** → `CONFIRMATION_FAILED` |
| таймаут ожидания ответа | SDK `timeout` → `TimeoutException` → `ElicitationTimeoutException` | `CONFIRMATION_TIMEOUT` |
| клиентская JSON-RPC ошибка (abort/закрытие вкладки) | SDK → `McpError` → `catch Exception` | `CONFIRMATION_FAILED` |
| лимит параллельных подтверждений исчерпан | `semaphore.tryAcquire()` | `CONFIRMATION_UNAVAILABLE` |

### 2.3 Исключается ли случайный `CONFIRMED` без явного `decision=confirm`

**Нет.** Для получения `CONFIRMED` необходимо **одновременно**:

1. `result.action() == ACCEPT` — enum, который SDK формирует **только** из lowercase `"accept"` (другие значения либо бросают исключение, либо дают `DECLINE`/`CANCEL`);
2. `rawContent != null`;
3. `"confirm".equals(rawContent.get("decision"))` — строго `String "confirm"`.

Дополнительно **двойная защита** в конструкторе `ConfirmationResult`: для `CONFIRMED` он требует `rawAction == "accept"` **и** `content.decision == "confirm"`, иначе бросает `IllegalArgumentException`. Таким образом, даже гипотетический сбой в `mapResult` не смог бы выдать `CONFIRMED` без явного `decision=confirm`.

---

## 3. Таблица позитивных и негативных сценариев

Все строки подтверждены эмпирически на JAR 2.2.0 (раздел 6) и/или кодом проекта. «Запись» = изменение Confluence.

| # | Wire `result` (JSON-RPC) | SDK → `ElicitResult` | Исход провайдера | Запись |
|---|---|---|---|---|
| P1 | `{"action":"accept","content":{"decision":"confirm"}}` | `ACCEPT` + `{decision=confirm}` | **CONFIRMED** | **да** |
| P2 | `{"action":"accept","content":{"decision":"confirm","note":"ok"}}` | `ACCEPT` + `{decision=confirm,note=ok}` | **CONFIRMED** | **да** |
| N1 | `{"action":"accept","content":{"decision":"decline"}}` | `ACCEPT` + `{decision=decline}` | DECLINED_BY_USER | нет |
| N2 | `{"action":"accept"}` (нет content) | `ACCEPT` + `null` | CONFIRMATION_INCOMPLETE | нет |
| N3 | `{"action":"accept","content":null}` | `ACCEPT` + `null` | CONFIRMATION_INCOMPLETE | нет |
| N4 | `{"action":"accept","content":{}}` | `ACCEPT` + `{}` | CONFIRMATION_INCOMPLETE | нет |
| N5 | `{"action":"accept","content":{"decision":""}}` | `ACCEPT` + `{decision=}` | CONFIRMATION_INCOMPLETE | нет |
| N6 | `{"action":"accept","content":{"decision":123}}` | `ACCEPT` + `{decision=123}` (Integer) | CONFIRMATION_INCOMPLETE | нет |
| N7 | `{"action":"accept","content":{"decision":"maybe"}}` | `ACCEPT` + `{decision=maybe}` | CONFIRMATION_INCOMPLETE | нет |
| N8 | `{"action":"decline"}` | `DECLINE` + `null` | DECLINED_BY_USER | нет |
| N9 | `{"action":"cancel"}` | `CANCEL` + `null` | CANCELLED_BY_USER | нет |
| N10 | `{}` (нет action) | `CANCEL` + `null` (default) | CANCELLED_BY_USER | нет |
| N11 | `{"action":null}` | `CANCEL` + `null` (default) | CANCELLED_BY_USER | нет |
| N12 | `{"action":"ACCEPT","content":{"decision":"confirm"}}` | **IllegalArgumentException** | CONFIRMATION_FAILED | нет |
| N13 | `{"action":"maybe"}` | **IllegalArgumentException** | CONFIRMATION_FAILED | нет |
| N14 | клиентская JSON-RPC ошибка | **McpError** | CONFIRMATION_FAILED | нет |
| N15 | таймаут (ответ не пришёл) | **TimeoutException → ElicitationTimeoutException** | CONFIRMATION_TIMEOUT | нет |
| N16 | capability `form` не объявлен | (SDK не вызывается) | CONFIRMATION_UNAVAILABLE | нет |
| N17 | лимит параллельных исчерпан | (SDK не вызывается) | CONFIRMATION_UNAVAILABLE | нет |

**Вывод:** единственный путь к записи — P1/P2. Все негативные сценарии завершаются fail-closed (без записей). Ни один сценарий не приводит к `CONFIRMED` без явного `decision=confirm`.

---

## 4. Анализ тестового покрытия

Все 74 теста пакета `confirmation` + `config` проходят (`mvn test`, `BUILD SUCCESS`).

### 4.1 `ElicitResultDeserializationTest` (3 теста)

- Проверяет lowercase `accept`/`decline`/`cancel` → enum через **реальный** `McpJsonDefaults.getMapper().readValue(json, ElicitResult.class)`.
- **Покрывает:** happy-path десериализации (P1, N8, N9).
- **Не покрывает:** невалидный `action` (N12/N13 — бросают исключение), отсутствующий `action` (N10/N11 — default `CANCEL`), `content=null` (N2/N3), не-String `decision` (N6).
- **Нюанс:** использует `readValue` (String→объект), тогда как реальный путь использует `convertValue` (Map→объект). Для happy-path результат идентичен; различие — только тип исключения в негативном случае (checked vs unchecked), что тестом не фиксируется.

### 4.2 `ElicitationConfirmationProviderTest` (18 тестов)

- Использует `FakeTransport`, возвращающий **предсозданные** `ElicitResult`-объекты (`new ElicitResult(action, content, null)`).
- **Покрывает:** capability (N16), P1, N1, N8, N9, N2 (нет decision), N5 (пусто), N7 (неизвестное), N6 (не-String `123`), N3 (null content), N15 (таймаут), N14 (транспортное исключение и `McpError`), null result, сборка запроса (message + schema), контракты конструктора.
- **Не покрывает:** N12/N13 — путь «невалидный `action` → `IllegalArgumentException` → `CONFIRMATION_FAILED`». `FakeTransport` не бросает `IllegalArgumentException`, поэтому маппинг этого конкретного исключения в `CONFIRMATION_FAILED` не зафиксирован тестом.

### 4.3 `ExchangeElicitationTransportTest` (3 теста)

- Проходит **реальный** SDK (`McpServerSession` + фейковый `McpServerTransport`).
- **Покрывает:** N15 (SDK timeout → `ElicitationTimeoutException` с `TimeoutException` в цепочке причин), не-таймаутное транспортное исключение **не** переклассифицируется, null request отклоняется.
- **Не покрывает:** N12/N13 — ни один из фейковых транспортов не возвращает ответ с невалидным `action` (один никогда не отвечает → timeout; другой падает на `sendMessage` → транспортная ошибка). Путь «ответ с невалидным `action` → `convertValue` → `IllegalArgumentException`» не exercised.

### 4.4 `ConfirmationModelsTest` (27 тестов)

- **Покрывает:** инвариант `CONFIRMED` (отрицательные: null/wrong rawAction, null/empty content, wrong decision; положительные: валидный payload), defensive-копии, контракты `ConfirmationRequest`/`ConfirmationField`/`PublicationTarget`, 7 исходов.
- Это **двойная защита** на уровне модели: даже если провайдер ошибётся, `ConfirmationResult` не даст создать `CONFIRMED` без `rawAction="accept"` и `decision="confirm"`.

### 4.5 `ElicitationConcurrencyTest` (8) и `ElicitationConfigTest` (15)

- **Покрывают:** лимит параллельных подтверждений (N17), release permit при успехе/ошибке/таймауте; fail-fast валидацию конфигурации.

### 4.6 Являются ли тестовые объекты проще реального JSON-RPC response

**Частично — да, и это главное покрытие-разрыв:**

- `ElicitResultDeserializationTest` использует **реальный** wire-JSON для `result`-объекта (happy-path) — здесь объекты **не** проще.
- `ElicitationConfirmationProviderTest` и `ConfirmationModelsTest` используют **предсозданные** `ElicitResult`-объекты, минуя десериализацию — они «проще» в том смысле, что не проходят шаг wire→объект.
- `ExchangeElicitationTransportTest` использует реальный SDK, но фейковые транспорты **не возвращают** реальный тело ответа — шаг wire→объект для негативных случаев не exercised.

**Следствие:** негативный wire-формат (невалидный `action`, N12/N13) **не зафиксирован ни одним тестом** end-to-end. Он подтверждён только эмпирическим прогоном (раздел 6). При этом поведение безопасно (fail-closed → `CONFIRMATION_FAILED`), а для конформного клиента (VeAI отправляет lowercase, см. раздел 5) этот случай нереалистичен.

---

## 5. Сопоставление с живыми результатами VeAI

| Живой исход (документ) | Зафиксированный результат | Соответствие коду/SDK |
|---|---|---|
| **Accept** → `CONFIRMED`, переход `review → approved` выполнен (ELICITATION_LIVE_VERIFICATION, doc `3965002`) | `success=true`, `code=OK`, `event_id` записан, `version_consistent=true`, `history_consistent=true` | Совпадает с P1: VeAI вернул lowercase `accept` + `content.decision=confirm` → `ACCEPT` → `CONFIRMED` |
| **Decline** → `DECLINED_BY_USER`, записей нет (Q5, doc `3965032`) | `success=false`, `code=DECLINED_BY_USER`, `completed_steps=[]`, статус остался `review` | Совпадает с N1/N8: `decline` (или `accept`+`decision=decline`) → `DECLINED_BY_USER` |
| **AFK** → `CONFIRMATION_TIMEOUT`, записей нет (Q5, doc `3965040`) | `success=false`, `code=CONFIRMATION_TIMEOUT`, ~134 с (≈ 120 с requestTimeout + доставка), статус остался `review` | Совпадает с N15: истёк серверный `requestTimeout` → `TimeoutException` → `ElicitationTimeoutException` → `CONFIRMATION_TIMEOUT` |

**Все три живых исхода согласуются** с кодом проекта и поведением SDK 2.2.0.

### 5.1 Ограничение: wire-format VeAI не зафиксирован напрямую

- Живые результаты подтверждают **бизнес-исход** (`CONFIRMED` / `DECLINED_BY_USER` / `CONFIRMATION_TIMEOUT`) и **отсутствие записей** при отказах.
- **Сырые JSON-RPC payload от VeAI и клиентские логи в результатах отсутствуют.** Точный wire-формат (lowercase `action`, наличие/отсутствие `content`) **не зафиксирован непосредственно** — он **выведен** из инспекции кода клиента + `javap` по SDK (зафиксировано в `ELICITATION_CONFIRMATION_DESIGN.md`, редакция 4, раздел «Нормализация lowercase→enum»).
- **Не утверждается**, что успешный бизнес-исход доказывает все детали сериализации: он доказывает только, что в проверенных сценариях VeAI вернул payload, который SDK корректно десериализовал в `ACCEPT`+`confirm` / `DECLINE` / (таймаут).

---

## 6. Метод эмпирической проверки (воспроизводимость)

Проверка выполнена **без** обращения к Confluence и **без** живых Elicitation-вызовов (только фейковые транспорты и прямая десериализация на JAR 2.2.0).

1. **Структура и enum** — чтение исходников `mcp-core-2.2.0-sources.jar` (`McpSchema.ElicitResult`, `Action`, `ElicitFormRequest`, capability `Elicitation`) и `mcp-json-jackson2-2.2.0-sources.jar` (`JacksonMcpJsonMapperSupplier` → чистый `ObjectMapper`).
2. **Десериализация (readValue)** — standalone-программа на classpath JAR 2.2.0: 20 wire-форматов → подтверждено, что lowercase работает, а `"ACCEPT"`/`"Accept"`/`"maybe"` бросают `InvalidFormatException`, `{}`/`action:null` → `CANCEL`.
3. **Десериализация (convertValue, реальный путь)** — та же программа через `McpJsonDefaults.getMapper().convertValue(map, ElicitResult)`: невалидный `action` → **`IllegalArgumentException`** (unchecked).
4. **Полный путь через реальный `McpSyncServerExchange.createElicitation`** — standalone-программа с фейковым `McpServerTransport`, возвращающим JSON-RPC ответ: подтверждено, что валидные lowercase → `ElicitResult`, невалидный `action` → `IllegalArgumentException`, клиентская ошибка → `McpError`.
5. **Тесты проекта** — `mvn test` по пакетам `confirmation`/`config`: 74 теста, `BUILD SUCCESS`.

---

## 7. Выводы и рекомендации

### 7.1 Обнаруженные расхождения

**Расхождение 1 — тестовый разрыв для невалидного `action` (N12/N13).**

- **Класс/метод:** `ElicitationConfirmationProvider.confirm` (`catch Exception → CONFIRMATION_FAILED`), `ExchangeElicitationTransport.createElicitation` (rethrow не-таймаутного `RuntimeException`); SDK `convertValue`.
- **Фактическое поведение:** невалидный `action` (другой регистр / неизвестное значение) → SDK бросает `IllegalArgumentException` → провайдер мапит в `CONFIRMATION_FAILED` (fail-closed).
- **Ожидаемое поведение:** `CONFIRMATION_FAILED` (fail-closed) — **совпадает**.
- **Риск:** **низкий**. Поведение безопасно; не зафиксировано только то, что именно это исключение мапится в `CONFIRMATION_FAILED` (а не, например, в `CONFIRMATION_INCOMPLETE`). Для конформного клиента (VeAI — lowercase) случай нереалистичен.
- **Требуется ли изменение:** **нет** — код корректен. Тест для фиксации этого пути добавить *можно*, но задачей запрещено менять тесты; изменение не требуется.

**Расхождение 2 — `supportsFormElicitation()` строже SDK (наблюдение, не дефект).**

- **Класс/метод:** `ExchangeElicitationTransport.supportsFormElicitation` требует `form() != null`; SDK `McpAsyncServerExchange.createElicitation` разрешает form при `form() != null || url() == null` (пустой `elicitation: {}` ≡ только form).
- **Фактическое поведение:** клиент с `elicitation: {}` (пусто) → проект вернёт `CONFIRMATION_UNAVAILABLE`; SDK позволил бы вызов.
- **Ожидаемое поведение:** по дизайну §7.1 — `form() == null` → `CONFIRMATION_UNAVAILABLE`. Проект **совпадает с дизайном**.
- **Риск:** **отсутствует** (fail-closed, соответствует архитектурному решению).
- **Требуется ли изменение:** **нет**.

**Расхождение 3 — `ElicitResultDeserializationTest` использует `readValue`, а не `convertValue` (наблюдение, не дефект).**

- **Класс/метод:** тест vs реальный путь `StdioServerTransportProvider.unmarshalFrom` → `convertValue`.
- **Фактическое поведение:** для happy-path результат идентичен; различие — только тип исключения в негативном случае (checked `InvalidFormatException` vs unchecked `IllegalArgumentException`).
- **Ожидаемое поведение:** корректная десериализация lowercase — **совпадает**.
- **Риск:** **отсутствует**.
- **Требуется ли изменение:** **нет**.

### 7.2 Итоговый вердикт

- **Реализация корректна и fail-closed.** Единственный путь к записи — `ACCEPT` + `decision=confirm` (P1/P2). Все рассмотренные негативные сценарии N1–N17 по установленной логике SDK и сервера завершаются fail-closed, без записи в Confluence. Для отдельных сценариев это подтверждено эмпирически, для остальных — анализом исходников и цепочки обработки исключений. Ограничения тестового покрытия и живой проверки перечислены в разделах 4 и 8.
- **Случайный `CONFIRMED` без явного `decision=confirm` исключён** на двух уровнях: логика `mapResult` (строгое `"confirm".equals(decision)` при `action==ACCEPT`) и инвариант конструктора `ConfirmationResult` (двойная проверка `rawAction="accept"` и `content.decision="confirm"`).
- **Структура `ElicitResult` в SDK 2.2.0** точно установлена: `action` обязателен (default `CANCEL` при отсутствии), `content`/`meta` nullable; enum принимает только lowercase `accept`/`decline`/`cancel`; неизвестные свойства игнорируются; невалидный `action` бросает исключение.
- **Тестовое покрытие** хорошее для happy-path и основных негативных случаев (отсутствие/пустое/неизвестное/не-String `decision`, null content, таймаут, транспортная ошибка, `McpError`, capability, лимит). Единственный разрыв — невалидный `action` (N12/N13) не зафиксирован тестом, но поведение безопасно и подтверждено эмпирически.
- **Живые результаты VeAI** (Accept/Decline/AFK) полностью согласуются с кодом и SDK; при этом **сырой wire-format VeAI не зафиксирован напрямую** (выведен из кода клиента + `javap`).

**Изменения кода, тестов, зависимостей и конфигурации не требуются.**

---

## 8. Открытые ограничения

1. **Wire-format VeAI не зафиксирован напрямую** — сырые JSON-RPC payload и клиентские логи отсутствуют; lowercase-формат выведен из инспекции кода клиента и `javap` по SDK (раздел 5.1).
2. **Невалидный `action` (N12/N13)** подтверждён эмпирически, но не зафиксирован тестом (раздел 4.6, 7.1).
3. **Поведение при потере MCP-соединения** (abort/закрытие вкладки) в живом VeAI не проверялось (Q5, Live test 3 не проведён); по коду и SDK это `McpError` → `CONFIRMATION_FAILED` (N14).
4. Эмпирические прогоны выполнялись на **локальных JAR 2.2.0** с фейковыми транспортами; они подтверждают поведение SDK и пути данных, но **не** заменяют живую проверку конкретного клиента.

---

## 9. Ограничения (рамки работы)

- Только новый audit-документ.
- Production-код, тесты, зависимости и конфигурацию **не менять**.
- Не обращаться к Confluence; не запускать живые Elicitation-вызовы.
- Не создавать коммит.
