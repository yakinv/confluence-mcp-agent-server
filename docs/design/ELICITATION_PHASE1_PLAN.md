# План реализации Phase 1: инфраструктура подтверждения (Elicitation)

Статус: **Phase 1 (Stage 1 + 2A + 2B) — ЗАВЕРШЕНА.** Stage 3 (интеграция с операциями) — **НЕ НАЧАТ.**
Исходные документы: `ELICITATION_CONFIRMATION_DESIGN.md` (редакция 4), `ELICITATION_PHASE0_REPORT.md`.

## Сводка статусов

| Этап | Статус |
|---|---|
| Stage 1 — модели и контракт подтверждения | **ЗАВЕРШЁН** |
| Stage 2A — транспорт и провайдер | **ЗАВЕРШЁН** |
| Stage 2B — распознавание timeout | **ЗАВЕРШЁН** |
| Конфигурация timeout (`CONFLUENCE_ELICITATION_TIMEOUT_SECONDS`) | **ОТЛОЖЕН** → включён в подготовительную часть Stage 3 (редакция 5) |
| Параллельность (общий `Semaphore`) | **НЕ НАЧАТ** → включён в подготовительную часть Stage 3 (редакция 5) |
| Stage 3 — интеграция `UserConfirmationProvider` с операциями | **НЕ НАЧАТ** (включает фазы 1.5, 2, 3, 3.5 — редакция 5) |

Результат проверки: `mvn test` — **237 тестов, 0 ошибок, 0 провалов, 4 пропущено** (интеграционные тесты).

Тесты пакета `org.example.confirmation`:
- `ConfirmationModelsTest` — 27 тестов (Stage 1).
- `ElicitResultDeserializationTest` — 3 теста (Stage 2A).
- `ElicitationConfirmationProviderTest` — 17 тестов (Stage 2A + 2B).
- `ExchangeElicitationTransportTest` — 3 теста (Stage 2B).

## 0. Факты SDK 2.2.0, зафиксированные при подготовке (javap по mcp-core-2.2.0.jar)

- Метод elicitation на `McpSyncServerExchange` — **`createElicitation(McpSchema.ElicitRequest)`** → `McpSchema.ElicitResult` (метода `elicit()` в SDK нет).
- `McpSchema.ElicitFormRequest` — record (`message`, `requestedSchema`, `meta`, `mode`), реализует `ElicitRequest`; конструктор публичный, есть `builder(message, requestedSchema)`.
- `McpSchema.ElicitResult` — record: `Action action` (enum `ACCEPT`/`DECLINE`/`CANCEL`), `Map<String,Object> content`, `Map<String,Object> meta`.
- Capability: `McpSyncServerExchange.getClientCapabilities()` → `McpSchema.ClientCapabilities` (record с полем `elicitation`); `ClientCapabilities.Elicitation` имеет флаг `form()`.
- `McpSyncServerExchange` — конкретный класс, обёртка над `McpAsyncServerExchange` (конкретный класс, требует `McpLoggableSession`). Удобно подменить его в тестах нельзя.
- `McpServer.SyncSpecification` имеет `requestTimeout(Duration)` — глобальный таймаут ожидания ответа клиента на запросы сервера (включая elicitation).
- SDK-дефолт при отсутствии `action` в JSON: `CANCEL` (с WARN-логом «missing required field 'action'... using default 'cancel'»).

## 1. Stage 1 — модели и контракт (без SDK) — **ЗАВЕРШЁН**

Пакет `org.example.confirmation`, файлы:

1. `ConfirmationOutcome.java` — enum из **семи** канонических исходов (названия — из дизайна, раздел 5.2/7.1):
   ```java
   public enum ConfirmationOutcome {
       CONFIRMED,                 // пользователь подтвердил операцию
       DECLINED_BY_USER,          // осознанный отказ пользователя
       CANCELLED_BY_USER,         // отмена/закрытие диалога (в т.ч. AFK)
       CONFIRMATION_INCOMPLETE,   // ACCEPT без корректного decision
       CONFIRMATION_UNAVAILABLE,  // capability не объявлен клиентом
       CONFIRMATION_FAILED,       // ошибка SDK/транспорта (в т.ч. abort, закрытие вкладки)
       CONFIRMATION_TIMEOUT       // таймаут ожидания ответа
   }
   ```
   Единственный исход, разрешающий изменение документа, — `CONFIRMED`.

2. `ConfirmationField.java` — record: `name`, `label`, `type` (`string`/`boolean`), `required`, `options` (List<String>, nullable).

3. `ConfirmationRequest.java` — record: `operationType`, `pageId`, `pageTitle`, `spaceKey`, `fromStatus`, `toStatus`, `reason`, `pageVersion`, `publicationTarget` (PublicationTarget, nullable), `consequences` (List<String>), `fields` (List<ConfirmationField>).

   `PublicationTarget.java` — record: `spaceKey`, `parentPageId` (оба обязательны, не blank). Целевое расположение публикации — пара `(spaceKey, parentPageId)` (дизайн, разделы 4.3, 5.3, 11.1); для операций, не являющихся публикацией, поле `publicationTarget` равно null.

4. `ConfirmationResult.java` — record:
   ```java
   public record ConfirmationResult(
       ConfirmationOutcome outcome,
       Map<String, Object> content,   // только при CONFIRMED; иначе пустая карта
       String rawAction,              // исходный action SDK для диагностики (nullable)
       Map<String, Object> rawContent // исходный content SDK для диагностики (nullable)
   ) {
       public static ConfirmationResult of(ConfirmationOutcome outcome) { ... } // только для шести не-CONFIRMED исходов
       public boolean isConfirmed() { return outcome == ConfirmationOutcome.CONFIRMED; }
   }
   ```
   Контракт: `content` заполнен только при `CONFIRMED`; во всех остальных исходах — пустая карта. `rawAction`/`rawContent` — диагностические поля (дизайн, раздел 4), заполняются, если результат Elicitation получен.

   Фабрика `of(outcome)` доступна для шести не-CONFIRMED исходов: `DECLINED_BY_USER`, `CANCELLED_BY_USER`, `CONFIRMATION_INCOMPLETE`, `CONFIRMATION_UNAVAILABLE`, `CONFIRMATION_FAILED`, `CONFIRMATION_TIMEOUT`.

   **Инвариант `CONFIRMED`:** результат `CONFIRMED` может быть создан только при `rawAction == "accept"` И `content.decision == "confirm"`. Любая другая комбинация (включая `of(CONFIRMED)` без payload) отклоняется `IllegalArgumentException`. Остальные шесть исходов не имеют такого требования. Негативные тесты покрывают все варианты обхода (null/неверный `rawAction`, null/пустой/неверный `content.decision`, обход через фабрику и конструктор).

5. `UserConfirmationProvider.java` — интерфейс:
   ```java
   public interface UserConfirmationProvider {
       ConfirmationResult confirm(ConfirmationRequest request);
   }
   ```
   Javadoc: реализация **не бросает исключений** — все ошибки становятся исходами `CONFIRMATION_UNAVAILABLE`/`CONFIRMATION_FAILED`/`CONFIRMATION_TIMEOUT`.

Тест: `ConfirmationModelsTest` — **27 тестов**: неизменяемость полей, `content` пуст в не-CONFIRMED исходах, `isConfirmed()`, инвариант `CONFIRMED` (только `rawAction="accept"` + `content.decision="confirm"`; негативные тесты на все варианты обхода), `PublicationTarget` (пара `spaceKey`/`parentPageId`, отклонение blank).

## 2. Stage 2A — транспорт и провайдер — **ЗАВЕРШЁН**

### 2.1 Вынос SDK-вызова за внутренний интерфейс (решение по тестируемости)

`McpSyncServerExchange` — конкретный класс, его нельзя удобно подменить. Поэтому:

```java
// org.example.confirmation.ElicitationTransport — узкая точка контакта с SDK
interface ElicitationTransport {
    boolean supportsFormElicitation();
    McpSchema.ElicitResult createElicitation(McpSchema.ElicitFormRequest request);
}
```

- `ExchangeElicitationTransport` (production, отдельный файл) — реализация поверх `McpSyncServerExchange`:
  - `supportsFormElicitation()`: `capabilities != null && capabilities.elicitation() != null && capabilities.elicitation().form() != null` (capability check по разделу 7.1 дизайна);
  - `createElicitation(...)`: `exchange.createElicitation(request)` (в Stage 2B обёрнут в нормализацию timeout, см. раздел 3).
- `ElicitationConfirmationProvider` зависит **только от `ElicitationTransport`** — никакого прямого обращения к `McpSyncServerExchange`.

Тесты провайдера используют стаб `ElicitationTransport` (ручная реализация, без Mockito и без новых зависимостей).

### 2.2 Логика провайдера (фактическая реализация)

```java
public final class ElicitationConfirmationProvider implements UserConfirmationProvider {
    private final ElicitationTransport transport;

    public ConfirmationResult confirm(ConfirmationRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Request must not be null");
        }
        if (!transport.supportsFormElicitation()) {
            // capability не объявлен — отказ до вызова SDK, без записей
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);
        }
        try {
            McpSchema.ElicitResult result = transport.createElicitation(buildElicitation(request));
            return mapResult(result);
        } catch (ElicitationTimeoutException e) {
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_TIMEOUT);
        } catch (Exception e) {
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_FAILED);
        }
    }
}
```

Порядок: capability check → вызов SDK → маппинг. Ни один исход, кроме `CONFIRMED`, не приводит к изменениям. Провайдер не бросает исключений наружу (кроме `IllegalArgumentException` на null-аргументы).

> Примечание: в исходном плане (раздел 2.2) между capability check и вызовом SDK был общий `Semaphore`-лимит параллельности. **Он не реализован** — см. раздел 4.2.

### 2.3 Сборка `ElicitFormRequest`

- `message` — человекочитаемое описание операции (page ID, название, пространство, from→to статус, версия, reason, цель публикации, последствия) по разделу 5.3 дизайна.
- `requestedSchema` — JSON Schema формы (раздел 5.1 дизайна):
  ```json
  {
    "type": "object",
    "properties": {
      "decision": { "type": "string", "enum": ["confirm", "decline"], "title": "Подтвердить операцию?" }
    },
    "required": ["decision"]
  }
  ```

### 2.4 Маппинг результата (таблица раздела 5.2 + 7.1 дизайна)

| Исход Elicitation | ConfirmationOutcome | content |
|---|---|---|
| `ACCEPT` + `decision=confirm` | `CONFIRMED` | content из SDK |
| `ACCEPT` + `decision=decline` | `DECLINED_BY_USER` | пустая карта |
| `DECLINE` (с любым content) | `DECLINED_BY_USER` | пустая карта |
| `CANCEL` (AFK, закрытие диалога) | `CANCELLED_BY_USER` | пустая карта |
| `ACCEPT` без корректного `decision` (отсутствует, пусто, иное значение) | `CONFIRMATION_INCOMPLETE` | пустая карта |
| таймаут ожидания (`ElicitationTimeoutException`) | `CONFIRMATION_TIMEOUT` | пустая карта |
| другое исключение (транспорт, abort, закрытие вкладки) | `CONFIRMATION_FAILED` | пустая карта |
| capability не объявлен | `CONFIRMATION_UNAVAILABLE` | пустая карта (SDK не вызывается) |

`rawAction`/`rawContent` заполняются при любом полученном результате Elicitation (для диагностики).

**Статус маппинга:** в Stage 2A реализовано шесть достижимых исходов из семи (все, кроме `CONFIRMATION_TIMEOUT`); седьмой добавлен в Stage 2B (раздел 3).

### 2.5 Тесты Stage 2A

- `ElicitationConfirmationProviderTest` — провайдер через стаб `ElicitationTransport`:
  - capability отсутствует → `CONFIRMATION_UNAVAILABLE`, `createElicitation` не вызывается (стаб считает вызовы);
  - `ACCEPT + decision=confirm` → `CONFIRMED` + content;
  - `ACCEPT + decision=decline` → `DECLINED_BY_USER`;
  - `DECLINE` → `DECLINED_BY_USER`;
  - `CANCEL` → `CANCELLED_BY_USER`;
  - `ACCEPT` с пустым/чужим content → `CONFIRMATION_INCOMPLETE`;
  - стаб бросает `RuntimeException` → `CONFIRMATION_FAILED`;
  - стаб бросает `McpError` (abort) → `CONFIRMATION_FAILED` (не `CONFIRMATION_TIMEOUT`);
  - `content` пуст во всех исходах, кроме `CONFIRMED`;
  - `rawAction`/`rawContent` заполнены при полученных результатах.
- `ElicitResultDeserializationTest` — десериализация `{"action":"accept","content":{"decision":"confirm"}}` через `McpJsonDefaults.getMapper().readValue(json, ElicitResult.class)` → `Action.ACCEPT` (закрывает открытый вопрос lowercase→enum; при провале — фикс в маппинге адаптера, не в SDK).

## 3. Stage 2B — распознавание timeout — **ЗАВЕРШЁН**

Задача: корректно распознавать истечение `requestTimeout` SDK при ожидании ответа клиента на elicitation и маппить его в `CONFIRMATION_TIMEOUT` (отдельно от `CONFIRMATION_FAILED`).

### 3.1 Факт SDK, зафиксированный эмпирически (Reactor 3.9.0-RC1 из зависимостей)

При истечении `requestTimeout` `McpSyncServerExchange.createElicitation` **не** бросает `java.util.concurrent.TimeoutException` напрямую. Поскольку это checked-исключение, `reactor.core.Exceptions.propagate()` оборачивает его в package-private `reactor.core.Exceptions.ReactiveException` (это `RuntimeException`), чья причина — `TimeoutException`. Цепочка: `ReactiveException → TimeoutException → null` (глубина 2).

### 3.2 Реализация

- `ElicitationTimeoutException.java` — **новый** типизированный `RuntimeException` в `org.example.confirmation`; единственный сигнал «таймаут SDK» на шве транспорта.
- `ExchangeElicitationTransport.createElicitation` — ловит `RuntimeException`; если в цепочке причин есть `java.util.concurrent.TimeoutException` — перебрасывает `ElicitationTimeoutException`, иначе — исходное исключение.
- `ElicitationConfirmationProvider.confirm` — `catch (ElicitationTimeoutException)` → `CONFIRMATION_TIMEOUT`; `catch (Exception)` → `CONFIRMATION_FAILED`.

### 3.3 Ключевое решение: распознавание по типу, не по тексту

Таймаут определяется **только по типу исключения** в цепочке причин (`instanceof java.util.concurrent.TimeoutException`), текст сообщения нигде не читается. Это устойчиво к изменениям формулировок в Reactor/SDK.

Защита обхода cause chain:
- Ложные срабатывания исключены: в этой цепочке `TimeoutException` порождает только `Mono.timeout`; ошибки STDIO-транспорта (`RuntimeException` поверх `Sinks.EmissionException`), `McpError` (поверх `JSONRPCError`) и capability-проверка (`IllegalStateException`) не несут `TimeoutException` в cause chain.
- Ложные отрицания исключены: SDK всегда выдаёт `ReactiveException(cause=TimeoutException)` (эмпирически подтверждено).
- Защита от цикла: self-cycle (`cause == this`) обрабатывается `break`; фактическая глубина цепочки — 2 уровня, создаётся только SDK/Reactor.

### 3.4 Тесты Stage 2B

- `ElicitationConfirmationProviderTest` (+2 теста): стаб бросает `ElicitationTimeoutException` → `CONFIRMATION_TIMEOUT`; стаб бросает `McpError` (abort) → `CONFIRMATION_FAILED` (не `CONFIRMATION_TIMEOUT`).
- `ExchangeElicitationTransportTest` — **новый**, 3 теста на реальном `McpServerSession` (без мока exchange) с коротким `requestTimeout` (300 мс) поверх фейкового `McpServerTransport`:
  - транспорт никогда не отвечает → `ElicitationTimeoutException` с `TimeoutException` в cause chain;
  - транспорт падает при отправке → исходная ошибка, **не** `ElicitationTimeoutException`;
  - null-запрос → `IllegalArgumentException`.

## 4. Отложенные / не начатые части

### 4.1 Конфигурация timeout — **ОТЛОЖЕН**

В исходном плане (раздел 2.5) предполагалось:
- `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` (default 120) в `ConfluenceConfig`;
- передача значения в `McpServer.sync(...).requestTimeout(...)`;
- расширение `ConfluenceConfigTest`.

**Фактически не реализовано.** `requestTimeout` остаётся стандартным значением SDK — **10 секунд**. `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` не существует. Увеличение timeout до 120 секунд — **отдельная будущая задача**, не включённая в Stage 2B. Распознавание timeout (Stage 2B) от этого не зависит: оно работает при любом значении `requestTimeout`.

**Обновление (редакция 5, решение 2 и 6):** `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` (дефолт **120 с**, принято) включён в **подготовительную часть Stage 3** (дизайн §14, фаза 1.5). Механизм — **требует исследования** до реализации: глобальный SDK `requestTimeout` **пока не изменяется**; сначала исследовать фактическое поведение используемой версии Java MCP SDK и возможность отдельного timeout для Elicitation. Если SDK ограничивает исходящий запрос десятью секундами и не позволяет задать индивидуальный timeout, представить обоснование необходимого изменения глобального timeout. **Не допускать расхождения** между заявленными 120 секундами и фактическим временем ожидания.

### 4.2 Параллельность (общий `Semaphore`) — **НЕ НАЧАТ**

В исходном плане (раздел 2.6) предполагался общий `Semaphore` (по умолчанию N=3) на провайдере с `tryAcquire()` без ожидания (превышение лимита → `CONFIRMATION_UNAVAILABLE`, fail-closed) и `ElicitationConcurrencyTest`.

**Фактически не реализован**: в пакете `org.example.confirmation` нет `Semaphore`, `ElicitationConcurrencyTest` отсутствует. Ограничение параллельности ожидающих подтверждений — отдельная будущая задача.

**Обновление (редакция 5, решение 3):** общий `Semaphore` для Elicitation включён в **подготовительную часть Stage 3** (дизайн §14, фаза 1.5). Начальное ограничение — **3 одновременных запроса** (`CONFLUENCE_ELICITATION_MAX_CONCURRENT`, дефолт **3**, принято); значение конфигурируемо. При исчерпании лимита возвращается **явный отказ** (`CONFIRMATION_UNAVAILABLE`), **не создаётся неограниченная очередь**.

## 5. Следующий этап: Stage 3 — **НЕ НАЧАТ**

Интеграция `UserConfirmationProvider` с операциями `update_document_status` и `publish_document`:
- вызов `confirm(...)` перед фактическим изменением статуса/публикацией;
- применение только при исходе `CONFIRMED`; все остальные исходы — остановка без записей;
- диагностика исхода в ответе инструмента.

Пока не реализован. Инфраструктура (Stage 1 + 2A + 2B) готова к подключению.

**Обновление (редакция 5):** Stage 3 включает подготовительную часть (фаза 1.5: `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` + общий `Semaphore`), `update_document_status` (фаза 2), `publish_document` (фаза 3, заблокирована до Q4) и `recover_publication` (фаза 3.5, модель восстановления, дизайн §11.6). Порядок: **1.5 → 2 → 3 → 3.5**.

Предварительные условия:
1. Завершение Q4 (REST API перемещения страниц) — блокирует `publish_document`.
2. Живое тестирование VeAI UI (рендеринг формы, AFK, capability IDE-клиента) — для `update_document_status` не блокирует, но рекомендуется; **обязательно до признания Elicitation готовым к эксплуатации** (решение 9).
3. Реализация timeout-конфигурации (раздел 4.1) — **включена в подготовительную часть Stage 3** (фаза 1.5).
4. Реализация Semaphore (раздел 4.2) — **включена в подготовительную часть Stage 3** (фаза 1.5).

## 6. История решений и оставшиеся открытые вопросы

### Решения

- **Вынос SDK-вызова за `ElicitationTransport`** — из-за того, что `McpSyncServerExchange` — конкретный класс, неудобный для подмены в тестах. Провайдер зависит только от узкого интерфейса.
- **Распознавание timeout по типу в cause chain** — SDK оборачивает checked `TimeoutException` в `ReactiveException`; надёжный сигнал — тип `TimeoutException` в цепочке причин, а не текст. Адаптер нормализует его в `ElicitationTimeoutException`.
- **`ElicitationTimeoutException` — отдельный `RuntimeException`** — отличается от `McpError` (JSON-RPC ошибка клиента) и ошибок транспорта; служит типизированным контрактом на шве транспорта.
- **`requestTimeout` не изменён в Stage 2B** — намеренно вынесен в отдельную задачу (раздел 4.1).
- **Поведение SDK при истечении `requestTimeout`** — исследование завершено, поведение подтверждено исходниками и экспериментом (раздел 3.1): `ReactiveException(cause=TimeoutException)`, поздний ответ не принимается. Вопрос закрыт.

### Оставшиеся открытые вопросы

1. **N=3** — экспериментальный уровень параллельности (Phase 0 F), не фиксированный лимит; `Semaphore` пока не реализован (раздел 4.2).
2. **Живое тестирование VeAI UI** — остаётся открытым (не блокирует Phase 1).
3. **Идентификация пользователя (`actorId`)** — Elicitation подтверждает действие, но сам по себе не устанавливает личность пользователя. Как сервер получит достоверный `actorId` (если возможно) — открытый вопрос Stage 3 (см. `PROJECT_PLANS.md` §5.7).
