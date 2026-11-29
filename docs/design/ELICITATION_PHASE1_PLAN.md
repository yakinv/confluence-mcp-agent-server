# План реализации Phase 1: инфраструктура подтверждения (Elicitation)

Статус: план к реализации (обновлён по итогам сверки с фактическим API SDK 2.2.0).
Исходные документы: `ELICITATION_CONFIRMATION_DESIGN.md` (редакция 4), `ELICITATION_PHASE0_REPORT.md`.

## 0. Факты SDK 2.2.0, зафиксированные при подготовке (javap по mcp-core-2.2.0.jar)

- Метод elicitation на `McpSyncServerExchange` — **`createElicitation(McpSchema.ElicitRequest)`** → `McpSchema.ElicitResult` (метода `elicit()` в SDK нет).
- `McpSchema.ElicitFormRequest` — record (`message`, `requestedSchema`, `meta`, `mode`), реализует `ElicitRequest`; конструктор публичный, есть `builder(message, requestedSchema)`.
- `McpSchema.ElicitResult` — record: `Action action` (enum `ACCEPT`/`DECLINE`/`CANCEL`), `Map<String,Object> content`, `Map<String,Object> meta`.
- Capability: `McpSyncServerExchange.getClientCapabilities()` → `McpSchema.ClientCapabilities` (record с полем `elicitation`); `ClientCapabilities.Elicitation` имеет флаг `form()`.
- `McpSyncServerExchange` — конкретный класс, обёртка над `McpAsyncServerExchange` (конкретный класс, требует `McpLoggableSession`). Удобно подменить его в тестах нельзя.
- `McpServer.SyncSpecification` имеет `requestTimeout(Duration)` — глобальный таймаут ожидания ответа клиента на запросы сервера (включая elicitation).
- SDK-дефолт при отсутствии `action` в JSON: `CANCEL` (с WARN-логом «missing required field 'action'... using default 'cancel'»).

## 1. Модели и контракт (без SDK)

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

   **Инвариант `CONFIRMED`:** результат `CONFIRMED` может быть создан только при `rawAction == "accept"` И `content.decision == "confirm"`. Любая другая комбинация (включая `of(CONFIRMED)` без payload) отклоняется `IllegalArgumentException`. Остальные шесть исходов не имеют такого требования. Негативные тесты покрывают все варианты обхода (null/неверный `rawAction`, null/пустой/неверный `content.decision`, обход через фабрику и конструктор).

5. `UserConfirmationProvider.java` — интерфейс:
   ```java
   public interface UserConfirmationProvider {
       ConfirmationResult confirm(ConfirmationRequest request);
   }
   ```
   Javadoc: реализация **не бросает исключений** — все ошибки становятся исходами `CONFIRMATION_UNAVAILABLE`/`CONFIRMATION_FAILED`/`CONFIRMATION_TIMEOUT`.

Тест: `ConfirmationModelsTest` — неизменяемость полей, `content` пуст в не-CONFIRMED исходах, `isConfirmed()`, инвариант `CONFIRMED` (только `rawAction="accept"` + `content.decision="confirm"`; негативные тесты на все варианты обхода), `PublicationTarget` (пара `spaceKey`/`parentPageId`, отклонение blank).

## 2. Адаптер `ElicitationConfirmationProvider` (единственный класс с зависимостью от SDK)

### 2.1 Вынос SDK-вызова за внутренний интерфейс (решение по тестируемости)

`McpSyncServerExchange` — конкретный класс, его нельзя удобно подменить. Поэтому:

```java
// org.example.confirmation.ElicitationTransport — узкая точка контакта с SDK
interface ElicitationTransport {
    boolean supportsFormElicitation();
    McpSchema.ElicitResult createElicitation(McpSchema.ElicitFormRequest request);
}
```

- `ExchangeElicitationTransport` (production, в том же файле или отдельном) — реализация поверх `McpSyncServerExchange`:
  - `supportsFormElicitation()`: `capabilities != null && capabilities.elicitation() != null && capabilities.elicitation().form() != null` (capability check по разделу 7.1 дизайна);
  - `createElicitation(...)`: `exchange.createElicitation(request)`.
- `ElicitationConfirmationProvider` зависит **только от `ElicitationTransport`** — никакого прямого обращения к `McpSyncServerExchange`.

Тесты адаптера используют стаб `ElicitationTransport` (ручная реализация, без Mockito и без новых зависимостей).

### 2.2 Логика адаптера

```java
public class ElicitationConfirmationProvider implements UserConfirmationProvider {
    private final ElicitationTransport transport;
    private final Semaphore slots; // общий ограничитель параллельности (раздел 7.2)

    public ConfirmationResult confirm(ConfirmationRequest request) {
        if (!transport.supportsFormElicitation()) {
            // capability не объявлен — отказ до вызова SDK, без записей
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);
        }
        if (!slots.tryAcquire()) {
            // превышен лимит ожидающих подтверждений — fail-closed
            return ConfirmationResult.of(ConfirmationOutcome.CONFIRMATION_UNAVAILABLE);
        }
        try {
            McpSchema.ElicitFormRequest elicitation = buildElicitation(request);
            McpSchema.ElicitResult result = transport.createElicitation(elicitation);
            return mapResult(result);
        } catch (Exception e) {
            // таймаут, транспорт, abort/закрытие вкладки — без записей
            return ConfirmationResult.of(timeout(e) ? CONFIRMATION_TIMEOUT : CONFIRMATION_FAILED);
        } finally {
            slots.release();
        }
    }
}
```

Порядок: capability check → слот → вызов SDK → маппинг. Ни один исход, кроме `CONFIRMED`, не приводит к изменениям.

### 2.3 Сборка `ElicitFormRequest`

- `message` — человекочитаемое описание операции (page ID, название, пространство, from→to статус, версия, reason, последствия) по разделу 5.3 дизайна.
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
| таймаут ожидания (исключение таймаута) | `CONFIRMATION_TIMEOUT` | пустая карта |
| другое исключение (транспорт, abort, закрытие вкладки) | `CONFIRMATION_FAILED` | пустая карта |
| capability не объявлен | `CONFIRMATION_UNAVAILABLE` | пустая карта (SDK не вызывается) |

`rawAction`/`rawContent` заполняются при любом полученном результате Elicitation (для диагностики).

### 2.5 Таймаут

- `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` (default 120) добавляется в `ConfluenceConfig`.
- Значение передаётся в `McpServer.sync(...).requestTimeout(...)` — глобальный таймаут ожидания ответа клиента (включая elicitation).
- Точное поведение SDK по истечении (тип исключения, отмена pending-запроса) — **не утверждается**; покрывается тестом с медленным стабом и коротким лимитом (исход `CONFIRMATION_TIMEOUT`).
- Запрет executor'а per call соблюдён: ожидание — нативный механизм SDK (`requestTimeout`), параллельность ограничена общим `Semaphore`.

### 2.6 Параллельность

- Общий `Semaphore` (по умолчанию N=3, экспериментальный уровень Phase 0 F, не фиксированный лимит) на провайдере.
- `tryAcquire()` без ожидания: превышение лимита → `CONFIRMATION_UNAVAILABLE` (fail-closed).
- Лимит — конструкторный параметр (по умолчанию 3), чтобы тесты могли задать 1–2.

## 3. Тесты (JUnit Jupiter, без Mockito, без новых зависимостей)

1. `ConfirmationModelsTest` — модели и контракт (раздел 1).
2. `ElicitResultDeserializationTest` — десериализация `{"action":"accept","content":{"decision":"confirm"}}` через `McpJsonDefaults.getMapper().readValue(json, ElicitResult.class)` → `Action.ACCEPT` (закрывает открытый вопрос lowercase→enum; при провале — фикс в маппинге адаптера, не в SDK).
3. `ElicitationConfirmationProviderTest` — адаптер через стаб `ElicitationTransport`:
   - capability отсутствует → `CONFIRMATION_UNAVAILABLE`, `createElicitation` не вызывается (стаб считает вызовы);
   - `ACCEPT + decision=confirm` → `CONFIRMED` + content;
   - `ACCEPT + decision=decline` → `DECLINED_BY_USER`;
   - `DECLINE` → `DECLINED_BY_USER`;
   - `CANCEL` → `CANCELLED_BY_USER`;
   - `ACCEPT` с пустым/чужим content → `CONFIRMATION_INCOMPLETE`;
   - стаб бросает `RuntimeException` → `CONFIRMATION_FAILED`;
   - стаб бросает исключение таймаута → `CONFIRMATION_TIMEOUT`;
   - `content` пуст во всех исходах, кроме `CONFIRMED`;
   - `rawAction`/`rawContent` заполнены при полученных результатах.
4. `ElicitationConcurrencyTest` — лимит 1–2 слота: первый вызов занимает слот (стаб блокируется), второй → `CONFIRMATION_UNAVAILABLE` без ожидания; после освобождения — снова доступен.
5. `ConfluenceConfigTest` (расширение) — `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS`: default 120, кастомное значение, невалидные значения.

## 4. Изменения в существующем коде (минимальные)

- `ConfluenceConfig.java` — поле `elicitationTimeoutSeconds` (env `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS`, default 120).
- `ConfluenceMcpServer.java` — передать `config.elicitationTimeoutSeconds()` в `McpServer.sync(...).requestTimeout(...)`.
- **Не изменяются**: `PageService`, `DocumentCreationService`, `TemplateService`, существующие инструменты, `pom.xml`.
- Подключение подтверждения к операциям (`update_document_status`, `publish_document`) — **не входит** в Phase 1.

## 5. Порядок реализации

1. Модели + `UserConfirmationProvider` + `ConfirmationModelsTest`.
2. `ElicitResultDeserializationTest` (закрывает открытый вопрос lowercase→enum).
3. `ElicitationTransport` + `ExchangeElicitationTransport` + `ElicitationConfirmationProvider` + тесты адаптера (все исходы таблицы 2.4).
4. `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` в `ConfluenceConfig` + `requestTimeout` в `ConfluenceMcpServer` + тест конфига.
5. `Semaphore`-лимит + `ElicitationConcurrencyTest`.
6. `mvn test` и `mvn package` — полный прогон без регрессий.

## 6. Критерии готовности Phase 1

- Все тесты зелёные, `mvn package` собирается.
- Семь исходов `ConfirmationOutcome` покрыты тестами; `content` заполнен только при `CONFIRMED`.
- Capability check выполняется до вызова `createElicitation`; при отсутствии capability — `CONFIRMATION_UNAVAILABLE`.
- Таймаут настраивается через `CONFLUENCE_ELICITATION_TIMEOUT_SECONDS` и передаётся в `requestTimeout`.
- Параллельность ограничена общим `Semaphore`; превышение лимита — fail-closed.
- `requestConfirmation`/`confirm` не бросает исключений наружу.
- Поведение `create_document`, `create_page`, `update_page` не изменилось.
- Живое тестирование VeAI UI остаётся открытым (не блокирует Phase 1).

## 7. Открытые вопросы (сохраняются, не утверждаются)

1. **Lowercase→enum** — закрывается тестом `ElicitResultDeserializationTest` (раздел 3.2).
2. **Поведение SDK при истечении `requestTimeout`** — тип исключения и судьба pending-запроса не зафиксированы; покрывается тестом с медленным стабом.
3. **N=3** — экспериментальный уровень параллельности (Phase 0 F), не фиксированный лимит; параметр настраивается.
