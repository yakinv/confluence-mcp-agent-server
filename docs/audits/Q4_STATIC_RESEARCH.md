# Q4 — Статическое исследование перемещения страниц в Confluence DC 8.2.3

- Дата: 2026-12-06
- Статус: статическое исследование (Confluence выключен, REST-запросы не выполнялись)
- Оценка Q4: **PARTIALLY VERIFIED** (см. раздел 10)

## 1. Executive summary

Перемещение страницы в Confluence Data Center 8.2.3 выполняется штатным эндпоинтом обновления контента `PUT /rest/api/content/{id}`. Смена родителя **внутри пространства** через поле `ancestors` подтверждена javadoc Confluence 8.2.3 (`ContentResource.update`). **Межпространственное перемещение** через `space.key` + `ancestors` **не подтверждено** javadoc 8.2.3 — это INFERRED/UNKNOWN. Отдельного «move»-эндпоинта в публичном REST API DC 8.2.3 нет: эндпоинт `PUT /rest/api/content/{id}/move/{position}/{targetId}` существует только в Confluence Cloud (добавлен в 2020 г.), и его нельзя использовать в DC.

Javadoc 8.2.3 требует, чтобы **клиент** передавал увеличенный `version.number` при обновлении («you must increment the version.number»). Фактическое поведение версии при перемещении проверяется по ответу PUT и последующему GET. Идентичность страницы (`pageId`) при перемещении сохраняется по построению API (обновление того же ресурса `/content/{id}`) — это INFERRED. **Обязательность полей `title` и `body.storage` в PUT-запросе не установлена** (UNKNOWN). **Официальная документация не содержит прямого утверждения** о том, что Content Properties (`ai-document`, `ai-document-status-history`, `ai-document-template`) сохраняются при перемещении, а также о судьбе дочерних страниц, вложений и ссылок при межпространственном перемещении. Эти свойства логически следуют из модели данных (свойства привязаны к content ID, а не к пространству), но требуют подтверждения экспериментом.

В исходном коде проекта механизма перемещения нет: `ConfluenceClient` реализует только `getPage`, `createPage`, `updatePage` и операции с Content Properties. `updatePage` уже формирует payload в формате, совместимом с перемещением (id, type, title, space, body, version), но не передаёт `ancestors`. Для `publish_document` потребуется новый метод клиента (например `movePage`) и новый сервис; существующие `ContentPropertyService` и `PageService` остаются без изменений.

Критические свойства, которые можно проверить только живым экспериментом: сохранение трёх Content Properties (id, версия, значение) при перемещении внутри пространства и между пространствами; поведение дочерних страниц; межпространственное перемещение через `space.key` + `ancestors` в 8.2.3; точное поведение версионирования и ошибок (409/400/403).

## 2. Исследованная версия и ограничения источников

- Целевая версия: **Confluence Data Center 8.2.3**.
- Основные источники — javadoc Confluence Server 8.2.3 (docs.atlassian.com/ConfluenceServer/javadoc/8.2.3/...) и справочные страницы developer.atlassian.com/server/confluence (актуальны для DC 8.x/9.x, не Cloud).
- Ограничения:
  - Javadoc 8.2.3 описывает REST-контракт (`ContentResource`, `ContentPropertyResource`), но не содержит полного описания ошибок (409/403) и не описывает поведение при межпространственном перемещении.
  - Справочные страницы developer.atlassian.com/server/confluence не всегда помечают версию; где источник относится к другой версии (Cloud, 9.x), это помечено отдельно.
  - Источники сообщества (StackOverflow, Atlassian Community) использованы только как вспомогательные и не являются подтверждением.
  - Confluence выключен: ни один вывод не является VERIFIED (экспериментальный).

## 3. REST API перемещения

### 3.1. Механизм перемещения в DC 8.2.3

**SOURCE-VERIFIED** (javadoc Confluence 8.2.3, `ContentResource.update`):

> «To update a page and change its parent page, supply the ancestors property with the request with the parent as the first ancestor i.e. to move a page to be a child of page with ID 789: `PUT /rest/api/content/456` { "version":{ "number": 2 }, "ancestors": [{"id":789}], "type":"page", "body":{...} }»

- HTTP-метод и endpoint: **`PUT /rest/api/content/{id}`** (тот же эндпоинт, что и для обновления страницы).
- Параметры: `version.number` (обязательно, = текущая версия + 1), `ancestors` (массив, первый элемент — новый родитель), `type: "page"`, `body` (storage), `title`, `space.key` (для смены пространства).
- Целевой родитель: `ancestors[0].id`. Целевое пространство: `space.key`.
- Источник: https://docs.atlassian.com/ConfluenceServer/javadoc/8.2.3/com/atlassian/confluence/plugins/restapi/resources/ContentResource.html (метод `update`).

**SOURCE-VERIFIED** (javadoc 8.2.3, `ContentResource.update`): «To update a piece of content you must increment the version.number, supplying the number of the version you are creating».

**SOURCE-VERIFIED** (javadoc 8.2.3, `ContentResource.update`, Returns): «a JSON representation of an updated content, or a 400 BAD REQUEST if no space or no content type, or setup a wrong version type set to content, or status param is not draft and status content is current or a 404 NOT FOUND if can not find draft...». Т.е. документированы 400 и 404; **409 Conflict и 403 Forbidden в javadoc 8.2.3 не описаны** (см. 3.4).

**SOURCE-VERIFIED** (javadoc 8.2.3, `ContentResource`): в списке публичных методов класса `ContentResource` **нет отдельного метода `move`** (методы: `getContentByGraph`, `getContentById`, `getHistory`, `getMacroBodyByHash`, `getMacroBodyByMacroId`, `createContent`, `getContent`, `scanContent`, `search`, `update`, `delete`). Т.е. в DC 8.2.3 перемещение — это `update`.

**SOURCE-VERIFIED** (javadoc 8.2.3, `MovePageCommandHelper`): во внутренней модели DC 8.2.3 существуют команды `MovePageToTopOfSpaceCommand` и `MovePageCommandHelper.newMovePageCommand(PageLocator, SpaceLocator, MovePageMode)` — т.е. **перемещение страницы в другое пространство поддерживается на уровне внутренней модели** (используется UI). Это подтверждает, что межпространственное перемещение — штатная операция Confluence, но **не подтверждает, что REST `update` с `space.key` + `ancestors` из другого пространства работает** (см. 3.3).

### 3.2. Отличие от Confluence Cloud

**SOURCE-VERIFIED** (анонс Atlassian, 27.03.2020): «Added Move and Copy Page APIs — Move page `PUT /wiki/rest/api/content/{id}/move/{position}/{targetId}`» — это **Confluence Cloud**.

**SOURCE-VERIFIED** (developer.atlassian.com/cloud/confluence/rest/v1): Cloud имеет отдельный эндпоинт `PUT /rest/api/content/{pageId}/move/{position}/{targetId}`. **Этот эндпоинт отсутствует в javadoc DC 8.2.3** (см. 3.1) и не должен использоваться в DC.

> Важно: не смешивать Cloud и DC. В DC 8.2.3 перемещение — только через `PUT /rest/api/content/{id}` с `ancestors`/`space.key`.

### 3.3. Межпространственное перемещение

**INFERRED**: для смены пространства в `PUT /rest/api/content/{id}` нужно передать `space.key` (целевое) + `ancestors` (новый родитель в целевом пространстве). Основание: `Content`-модель 8.2.3 имеет `getSpace()`/`getSpaceRef()`, `update` принимает `space`, а внутренняя модель поддерживает `MovePageToTopOfSpaceCommand`. **Прямого подтверждения в javadoc 8.2.3, что REST `update` меняет пространство, нет** — пример в javadoc показывает только смену родителя внутри пространства. Это требует эксперимента.

**UNKNOWN**: точное поведение при попытке передать `ancestors` из другого пространства без `space.key` (в Cloud сообщество сообщает об ошибке «not possible to update the content with an ancestor from a different space» — источник Cloud 2019, не подтверждено для DC 8.2.3).

### 3.4. Права, ошибки, ограничения

- **INFERRED**: для перемещения нужны права на редактирование страницы (источник) и права на создание/редактирование в целевом пространстве/под целевым родителем. Javadoc 8.2.3 не описывает требования к правам для `update` явно.
- **UNKNOWN**: полный набор HTTP-кодов ошибок при перемещении в 8.2.3. Документированы 400/404 (javadoc). 409 Conflict (конфликт версии) и 403 (недостаточно прав) логично ожидаются, но **не подтверждены javadoc 8.2.3** — требуют эксперимента.
- **UNKNOWN**: ограничения для перемещения между пространствами (например, требования к правам администратора пространства, ограничения типов пространств) — не описаны в доступных источниках для 8.2.3.

## 4. Идентичность страницы и версия

| Вопрос | Статус | Основание |
|---|---|---|
| Сохраняется ли `pageId` | **INFERRED** (высокая уверенность) | Перемещение — это `update` того же ресурса `/rest/api/content/{id}`; javadoc 8.2.3 не упоминает смены ID. Прямого утверждения «ID сохраняется» в javadoc нет. |
| Увеличивается ли версия | **SOURCE-VERIFIED** (требование) / **UNKNOWN** (фактическое поведение) | Javadoc 8.2.3 `update`: «you must increment the version.number» — клиент обязан передать увеличенный номер. Фактическое поведение при перемещении проверяется по ответу PUT и последующему GET. |
| Меняется ли URL | **INFERRED** | URL страницы в Confluence строится из `pageId` (и space key для некоторых форм). При смене пространства URL может измениться (space key в пути), `pageId` — нет. Не подтверждено документом. |
| Меняются ли space key и parent page ID | **SOURCE-VERIFIED** (для parent) / **INFERRED** (для space) | `ancestors` задаёт нового родителя (javadoc). Смена `space.key` — INFERRED (см. 3.3). |
| Что видно через REST после перемещения | **INFERRED** | `GET /rest/api/content/{id}` вернёт новый `space.key`, новый `ancestors`, увеличенную `version.number`, тот же `id`. Не подтверждено экспериментом. |
| Особенности межпространственного перемещения | **UNKNOWN** | Не описаны в доступных источниках для 8.2.3. |

## 5. Content Properties

### 5.1. Привязка к идентификатору

**SOURCE-VERIFIED** (javadoc 8.2.3, `ContentPropertyResource`): «Content properties are a key / value store of properties attached to a piece of Content». Все операции адресуются по `contentId`: `GET/POST /rest/api/content/{contentId}/property`, `GET/PUT/DELETE /rest/api/content/{contentId}/property/{key}`. Т.е. **свойства привязаны к content ID (pageId), а не к пространству**.

**SOURCE-VERIFIED** (developer.atlassian.com/server/confluence/content-properties-in-the-rest-api): «Content properties are a form of key-value storage, where the key is associated with a piece of Confluence Content... store up to 32 KB of JSON with each piece of content (for example, a page, blog post, or attachment)».

### 5.2. Сохранение при перемещении

**INFERRED** (не подтверждено документом): поскольку свойства привязаны к `contentId`, а перемещение сохраняет `contentId` (см. раздел 4), логически свойства (`ai-document`, `ai-document-status-history`, `ai-document-template`) должны сохраниться при перемещении и внутри пространства, и между пространствами. **Официальная документация не содержит прямого утверждения о сохранении Content Properties при перемещении страницы.** Это критический вывод, требующий эксперимента.

**UNKNOWN**:
- Меняются ли `id` и `version` Content Properties при перемещении (логически — нет, т.к. свойства не изменяются; не подтверждено).
- Остаются ли свойства доступны через REST после межпространственного перемещения (логически — да; не подтверждено).
- Различия между перемещением внутри пространства и между пространствами для свойств (не описаны).

### 5.3. Вывод

**Не делать вывод о гарантированном сохранении свойств.** До эксперимента (раздел 9) сохранение `ai-document`, `ai-document-status-history`, `ai-document-template` при перемещении считается **INFERRED/UNKNOWN** и не может использоваться как основание для реализации `publish_document`.

## 6. Результаты анализа исходного кода проекта

### 6.1. Реализованные REST-операции (`ConfluenceClient`)

- `getPage(pageId)` — `GET /rest/api/content/{id}` (expand: body.storage, version, space, ancestors, _links).
- `createPage(payload)` — `POST /rest/api/content`.
- `updatePage(pageId, payload)` — `PUT /rest/api/content/{id}`.
- `listPages`, `listTemplates`, `searchPages`.
- `getContentProperty`, `createContentProperty`, `updateContentProperty` — операции с Content Properties.
- `absoluteConfluenceUrl` — нормализация URL.

**Механизма перемещения (`movePage`) в `ConfluenceClient` нет.** `updatePage` принимает произвольный JSON payload, поэтому технически через него можно передать `ancestors`, но:
- `PageService.updatePage` не передаёт `ancestors` и не меняет `space.key` (использует текущий space из `getPage`).
- Нет отдельного метода/сервиса для перемещения с проверкой целевого родителя/пространства.

**Статусы технических возможностей (Preflight-уточнение):**

| Утверждение | Статус | Основание |
|---|---|---|
| `updatePage(pageId, jsonPayload)` отправляет произвольное JSON-тело через `PUT /rest/api/content/{id}` | **CONFIRMED** | Исходники `ConfluenceClient.java` строки 55–61 |
| Confluence DC 8.2.3 поддерживает перемещение посредством такого PUT (внутри пространства) | **INFERRED** | Javadoc 8.2.3 `ContentResource.update` подтверждает `ancestors`; межпространственное — не подтверждено |
| Confluence DC 8.2.3 поддерживает межпространственное перемещение посредством такого PUT | **UNKNOWN** | Внутренняя модель поддерживает (`MovePageCommandHelper`); REST не подтверждён |
| `getPage(pageId)` запрашивает `body.storage`, `version`, `space`, `ancestors`, `_links` через `expand` | **CONFIRMED** | Исходники `ConfluenceClient.java` строки 37–42 |
| Фактическое наличие и полнота этих полей в ответе Confluence | **UNKNOWN** | Требует живого GET |
| Обязательность `body.storage` и `title` в PUT-запросе | **UNKNOWN** | Javadoc 8.2.3 не подтверждает обязательность |
| Использование отдельного HTTP-клиента (curl) для проверки вложений | **CONFIRMED** | Технически возможно (HTTP-запросы) |
| Endpoint `GET /rest/api/content/{id}/child/attachment` | **INFERRED** | Не подтверждён локальным Javadoc DC 8.2.3; не реализован в ConfluenceClient |
| Восстановление исходного положения через PUT обратно | **INFERRED** | Попытка, а не гарантия. Версия увеличится. Полное восстановление не гарантировано |

### 6.2. Идентификация документа

- Документ идентифицируется по **`pageId`** + Content Property `ai-document` (ключ `ai-document`).
- `DocumentCreationService` создаёт страницу под `CONFLUENCE_DRAFTS_PARENT_ID`, записывает `ai-document` и начальное событие истории.
- `PageService` читает `ai-document` для проверки статуса/версии перед `update_page`.
- `ContentPropertyService` работает с `pageId` + ключом свойства.

**Вывод:** идентификация документа опирается на `pageId` и Content Properties. Если при перемещении `pageId` сохраняется (INFERRED), а свойства сохраняются (UNKNOWN), то идентификация остаётся работоспособной. **Но это не подтверждено экспериментом.**

### 6.3. Предположения о перемещении в lifecycle design

- `docs/DOCUMENT_LIFECYCLE.md` §8: «Публикация — отдельная операция... перемещение одобренной страницы... сервер записывает `pendingPublication`... выполняет перемещение, проверяет фактическое расположение...». **Механизм перемещения не указан** — предполагается, что он будет определён после Q4.
- `docs/design/ELICITATION_CONFIRMATION_DESIGN.md` §11.3: «Кандидатный механизм: PUT `/rest/api/content/{id}` с новым `space.key` + массивом `ancestors` и `version.number = current+1`, обработка HTTP 409 как конфликта. Статус: **требует исследования** — поведение перемещения в Confluence Data Center 8.2.3, включая перемещение между пространствами, судьбу дочерних страниц и вложений, не проверено (раздел 15, вопрос Q4)».
- `docs/PROJECT_PLANS.md` §5.8: «Исследовать REST API Confluence Data Center 8.2.3 для перемещения страницы между пространствами/родителями, включая влияние на дочерние страницы, вложения и ссылки» — **не выполнено до настоящего отчёта**.

### 6.4. Компоненты, потенциально требующие изменений

- `ConfluenceClient`: новый метод `movePage(pageId, targetSpaceKey, targetParentId, currentVersion)` (или расширение `updatePage` для передачи `ancestors`/`space.key`).
- Новый сервис (например `PublicationService`): предусловия, запись `pendingPublication`, вызов `movePage`, проверка фактического расположения, финализация.
- `PageService`/`DocumentCreationService`: без изменений (идентификация по `pageId` + `ai-document` остаётся).
- `ContentPropertyService`: без изменений (операции по `pageId` + ключу).

## 7. Сопоставление с текущим lifecycle design

- Lifecycle design (§8) предполагает, что публикация — это перемещение одобренной страницы в целевую область (allowlist `spaceKey` + `parentPageId`). **Механизм перемещения не зафиксирован** — ожидается результат Q4.
- Кандидатный механизм (PUT с `space.key` + `ancestors`) **частично подтверждён** javadoc 8.2.3 (смена родителя внутри пространства), но **межпространственное перемещение и сохранение Content Properties не подтверждены**.
- `pendingPublication` и обработка частичных сбоев (§7) не зависят от механизма перемещения, но **зависят от подтверждения, что перемещение атомарно и не теряет метаданные**.
- **Вывод:** текущий lifecycle design совместим с кандидатным механизмом, но **не может быть реализован до подтверждения Q4 экспериментом**.

## 8. Таблица подтверждённых фактов и неизвестных вопросов

| # | Вопрос | Статус | Источник |
|---|---|---|---|
| 1 | Перемещение в DC 8.2.3 — `PUT /rest/api/content/{id}` с `ancestors` | SOURCE-VERIFIED | javadoc 8.2.3 `ContentResource.update` |
| 2 | Клиент обязан передавать увеличенный `version.number` при PUT | SOURCE-VERIFIED | javadoc 8.2.3 `update`: «must increment version.number» |
| 2a | Фактическое поведение версии при перемещении | UNKNOWN | Проверяется по ответу PUT и последующему GET |
| 3 | Отдельного `move`-эндпоинта в DC 8.2.3 нет | SOURCE-VERIFIED | javadoc 8.2.3 `ContentResource` (нет метода `move`) |
| 4 | `move`-эндпоинт существует только в Cloud | SOURCE-VERIFIED | Atlassian анонс 2020, developer.atlassian.com/cloud |
| 5 | Content Properties привязаны к `contentId`, а не к пространству | SOURCE-VERIFIED | javadoc 8.2.3 `ContentPropertyResource`, developer.atlassian.com/server |
| 6 | `pageId` сохраняется при перемещении | INFERRED | Логическое следствие `update` того же ресурса; не подтверждено документом |
| 7 | URL меняется при смене пространства | INFERRED | Не подтверждено документом |
| 8 | Space key и parent page ID меняются | INFERRED (parent — SOURCE-VERIFIED) | `ancestors` в javadoc; `space.key` — INFERRED |
| 9 | Content Properties сохраняются при перемещении | INFERRED/UNKNOWN | Не подтверждено документом; требует эксперимента |
| 10 | Межпространственное перемещение через REST `update` | INFERRED | Внутренняя модель поддерживает (javadoc `MovePageCommandHelper`); REST не подтверждён |
| 11 | HTTP-коды ошибок (409/403) при перемещении | UNKNOWN | Javadoc 8.2.3 описывает только 400/404 |
| 12 | Поведение дочерних страниц при перемещении | UNKNOWN | Не описано в доступных источниках для 8.2.3 |
| 13 | Поведение вложений при перемещении | UNKNOWN | Не описано в доступных источниках для 8.2.3 |
| 14 | Поведение ссылок при перемещении | UNKNOWN | Не описано в доступных источниках для 8.2.3 |
| 15 | Требования к правам для перемещения | INFERRED | Не описано в javadoc 8.2.3 |
| 16 | `updatePage` отправляет произвольный JSON через PUT | CONFIRMED | Исходники `ConfluenceClient.java` |
| 17 | `getPage` запрашивает `body.storage`, `version`, `space`, `ancestors`, `_links` | CONFIRMED | Исходники `ConfluenceClient.java` |
| 18 | Обязательность `body.storage` и `title` в PUT | UNKNOWN | Javadoc 8.2.3 не подтверждает |
| 19 | Использование curl для проверки вложений | CONFIRMED | Технически возможно (HTTP-клиент) |
| 19a | Endpoint `GET /rest/api/content/{id}/child/attachment` | INFERRED | Не подтверждён локальным Javadoc DC 8.2.3; не реализован в ConfluenceClient |
| 20 | Восстановление положения через PUT обратно | INFERRED | Попытка, не гарантия. Версия увеличится |

## 9. План будущего эксперимента

**Важно:** это только план. Никаких реальных операций с Confluence не выполнять. Для выполнения эксперимента потребуется отдельное разрешение.

### 9.1. Общие принципы

- Два независимых сценария (A и B) с разными тестовыми объектами.
- Не использовать объекты сценария A в сценарии B — это исключает влияние первого перемещения на второй эксперимент.
- Для каждого сценария отдельно определять критерии успешности.
- Не объединять результаты двух сценариев в один общий вывод.
- Не создавать искусственные ошибки путём изменения прав или состояния Confluence в рамках основного эксперимента.
- После любой неоднозначной ошибки сначала выполнять GET для определения фактического состояния.
- Не повторять PUT автоматически.
- Не считать сохранение `pageId` доказанным заранее — это проверяемая гипотеза.

**Обязательные меры протокола (Preflight-уточнение):**

1. Выполнять GET **непосредственно перед** PUT (минимизировать окно между GET и PUT).
2. Проверять наличие необходимых полей (`title`, `body.storage.value`, `version.number`, `space.key`) в фактическом GET-ответе перед формированием PUT.
3. Сохранять snapshot (полный JSON GET) **до первого изменения**.
4. Не выполнять автоматический повтор PUT после неоднозначной ошибки.
5. После неоднозначной ошибки сначала перечитать страницу и связанные объекты (Content Properties, дочерние страницы, вложения).
6. Считать восстановление положения отдельной операцией, **не гарантирующей** восстановления версии, истории и Content Properties.

### 9.2. Подготовка PUT-запроса (безопасность payload)

Перед каждым перемещением:

1. Прочитать актуальную страницу через GET.
2. Зафиксировать все используемые поля.
3. Подготовить payload на основе актуального состояния.
4. Изменить только необходимые для перемещения поля (`ancestors`, `space.key` при смене пространства).
5. Сохранить исходные `title` и `body.storage`, если API требует их передачи.
6. Использовать актуальный `version.number` с учётом обязательного инкремента.
7. После PUT повторно прочитать страницу и проверить содержимое.

**Риск:** PUT-запрос перезаписывает содержимое страницы. Если `body.storage` не передан или передан некорректно, содержимое может быть потеряно. Не утверждать, что передача `body.storage` обязательна или что конкретный минимальный payload достаточен, если это не подтверждено источником для DC 8.2.3.

**Статус обязательности полей (Preflight-уточнение):**
- `body.storage` — **UNKNOWN** (javadoc 8.2.3 показывает в примере, но не подтверждает обязательность).
- `title` — **UNKNOWN** (аналогично).
- `version.number` — **CONFIRMED** (javadoc 8.2.3: «you must increment the version.number»).
- `ancestors` (для смены родителя **внутри пространства**) — **SOURCE-VERIFIED** (javadoc 8.2.3: «supply the ancestors property»). Для родителя **из другого пространства** — **UNKNOWN** до живого эксперимента.
- `space.key` (для смены пространства) — **INFERRED** (модель `Content` 8.2.3 имеет `getSpace()`; REST не подтверждён).

**Семантика версии (Preflight-уточнение):**
- Javadoc 8.2.3 требует передавать увеличенный `version.number` при обновлении.
- Для экспериментального PUT следует использовать актуальный номер версии из GET **+ 1**.
- Фактическое поведение при перемещении необходимо проверить на Confluence DC 8.2.3.
- Восстановительный PUT также должен использовать актуальную версию **+ 1**.
- Не утверждать безоговорочно, что сервер автоматически увеличивает версию при любом PUT — клиент обязан передать увеличенный номер.

### 9.3. Сценарий A — перемещение внутри одного пространства

Тестовые объекты:
- Страница A (в пространстве `TEST_SPACE_1`).
- Дочерняя страница B (под A).
- Целевой родитель C (в `TEST_SPACE_1`).
- Content Properties на A: `ai-document`, `ai-document-status-history`, `ai-document-template`.
- Вложение с уникальным именем на A.
- Ссылка на A из другой тестовой страницы.

#### 9.3.1. Подготовка

1. **Создать страницу A** в `TEST_SPACE_1`.
   - Зафиксировать: `pageId`, `space.key`, `parent page ID`, `version`, URL, `title`, `body.storage`.
   - Успешная проверка: страница создана, все поля зафиксированы.

2. **Создать дочернюю страницу B** под A.
   - Зафиксировать: `pageId` B, `space.key` B, `parent page ID` B (= `pageId` A), `version` B, URL B.
   - Успешная проверка: B создана, `parent page ID` B = `pageId` A.

3. **Создать Content Properties** на A:
   - `ai-document` с тестовым JSON-значением.
   - `ai-document-status-history` с тестовым JSON-значением.
   - `ai-document-template` с тестовым JSON-значением.
   - Для каждого свойства зафиксировать: `key`, `id`, `version`, `value` (полное JSON-значение).
   - Успешная проверка: все три свойства созданы, значения зафиксированы.

4. **Создать вложение** с уникальным именем на странице A.
   - Зафиксировать: attachment ID, имя, доступность через `GET /rest/api/content/{pageId_A}/child/attachment`.
   - Успешная проверка: вложение создано, ID зафиксирован.

5. **Создать ссылку** на страницу A из другой тестовой страницы (LINK_SOURCE).
   - Зафиксировать: URL ссылки, тип ссылки.
   - Успешная проверка: ссылка создана.

6. **Зафиксировать исходное состояние**:
   - Страница A: `pageId`, `space.key`, `parent page ID`, `version`, URL, `title`, `body.storage`.
   - Страница B: `pageId`, `space.key`, `parent page ID`, `version`, URL.
   - Content Properties A: для каждого — `key`, `id`, `version`, `value`.
   - Вложение: attachment ID, доступность.
   - Ссылка: URL, доступность.
   - Успешная проверка: все поля записаны в протокол эксперимента.

#### 9.3.2. Перемещение

7. **Подготовить PUT-запрос** (см. 9.2).
   - `PUT /rest/api/content/{pageId_A}` с:
     - `ancestors=[{"id": pageId_C}]`
     - `space.key = TEST_SPACE_1`
     - `version.number = current_version_A + 1`
     - `type="page"`
     - `title` (без изменений, из актуального GET)
     - `body.storage` (без изменений, из актуального GET)
   - Измеряется: HTTP-статус, тело ответа.
   - Варианты:
     - Успех: HTTP 200.
     - Ошибка: HTTP 400/403/409/500 (409 и 403 — возможные, но не подтверждённые javadoc 8.2.3).
   - При неоднозначной ошибке: выполнить GET для определения фактического состояния. Не повторять PUT автоматически.

8. **После PUT** (успешного или ошибочного) выполнить GET:
   - Страница A: `pageId`, `space.key`, `parent page ID`, `version`, URL, `title`, `body.storage`.
   - Страница B: `pageId`, `space.key`, `parent page ID`, `version`, URL.
   - Content Properties A: для каждого — `key`, `id`, `version`, `value`.
   - Вложение: attachment ID, доступность.
   - Ссылка: URL, доступность.
   - Успешная проверка: все поля зафиксированы.

#### 9.3.3. Проверка результатов сценария A

9. **Проверить идентичность и версию**:
   - `pageId` A: сохранён или изменился? (проверяемая гипотеза, не доказанная заранее)
   - `version` A: сравнить с исходной версией непосредственно перед PUT и с версией после PUT.
   - Если версия изменилась неожиданно (не +1), остановить сценарий и исследовать причину.

10. **Проверить Content Properties**:
    - Для каждого из трёх свойств:
      - Доступно ли свойство после перемещения? (результат 1)
      - Полностью ли сохранено: `key`, `id`, `version`, `value`? (результат 2)
    - Для JSON-значений сравнивать структуру и содержимое, а не только форматированное текстовое представление.
    - Не считать результат 2 подтверждённым, если проверен только результат 1.

11. **Проверить дочернюю страницу B**:
    - `pageId` B, `space.key` B, `parent page ID` B, `version` B, URL B.
    - Не предполагать заранее, что B обязательно переместилась вместе с A.
    - Возможные результаты:
      - B переместилась вместе с A и сохранила связь (`parent page ID` B = `pageId` A).
      - B осталась в исходном пространстве (не переместилась).
      - B переместилась, но связь изменилась.
      - Иной результат.
    - Фактическое поведение устанавливается через REST GET, а не по ответу PUT.

12. **Проверить вложение**:
    - Доступно ли вложение по attachment ID?
    - Доступно ли вложение через страницу A?
    - Не делать вывод о сохранности только по сохранению `pageId`.

13. **Проверить ссылку**:
    - Продолжает ли ссылка открывать нужную страницу?
    - Если нельзя проверить безопасно, отметить как UNKNOWN.

#### 9.3.4. Критерии успешности сценария A

- Перемещение выполнено (HTTP 200, `parent page ID` A = `pageId` C).
- `pageId` A сохранён (проверяемая гипотеза).
- `space.key` A = `TEST_SPACE_1` (не изменилось).
- `version` A увеличена на 1 относительно версии перед PUT.
- Содержимое страницы A (`title`, `body.storage`) не потеряно.
- Все три Content Properties доступны.
- Идентификаторы, версии и значения свойств сопоставлены с исходными.
- Поведение дочерней страницы B установлено.
- Поведение вложения и ссылки установлено либо явно отмечено как UNKNOWN.

### 9.4. Сценарий B — перемещение между пространствами

Тестовые объекты (совершенно другие, не страница A):
- Страница D (в пространстве `TEST_SPACE_1`).
- Дочерняя страница E (под D).
- Целевое пространство `TEST_SPACE_2`.
- Целевой родитель F (в `TEST_SPACE_2`).
- Content Properties на D: `ai-document`, `ai-document-status-history`, `ai-document-template`.
- Вложение с уникальным именем на D.
- Ссылка на D из другой тестовой страницы.

#### 9.4.1. Подготовка

1. **Создать страницу D** в `TEST_SPACE_1`.
   - Зафиксировать: `pageId`, `space.key`, `parent page ID`, `version`, URL, `title`, `body.storage`.
   - Успешная проверка: страница создана, все поля зафиксированы.

2. **Создать дочернюю страницу E** под D.
   - Зафиксировать: `pageId` E, `space.key` E, `parent page ID` E (= `pageId` D), `version` E, URL E.
   - Успешная проверка: E создана, `parent page ID` E = `pageId` D.

3. **Создать Content Properties** на D:
   - `ai-document`, `ai-document-status-history`, `ai-document-template`.
   - Для каждого: `key`, `id`, `version`, `value`.
   - Успешная проверка: все три свойства созданы, значения зафиксированы.

4. **Создать вложение** с уникальным именем на странице D.
   - Зафиксировать: attachment ID, имя, доступность.
   - Успешная проверка: вложение создано, ID зафиксирован.

5. **Создать ссылку** на страницу D из другой тестовой страницы.
   - Зафиксировать: URL ссылки, тип ссылки.
   - Успешная проверка: ссылка создана.

6. **Создать целевое пространство** `TEST_SPACE_2` (если не существует) и целевого родителя F.
   - Зафиксировать: `space.key` `TEST_SPACE_2`, `pageId` F.
   - Успешная проверка: пространство и родитель доступны.

7. **Зафиксировать исходное состояние**:
   - Страница D: `pageId`, `space.key`, `parent page ID`, `version`, URL, `title`, `body.storage`.
   - Страница E: `pageId`, `space.key`, `parent page ID`, `version`, URL.
   - Content Properties D: для каждого — `key`, `id`, `version`, `value`.
   - Вложение: attachment ID, доступность.
   - Ссылка: URL, доступность.
   - Успешная проверка: все поля записаны в протокол эксперимента.

#### 9.4.2. Перемещение

8. **Подготовить PUT-запрос** (см. 9.2).
   - `PUT /rest/api/content/{pageId_D}` с:
     - `ancestors=[{"id": pageId_F}]`
     - `space.key = TEST_SPACE_2`
     - `version.number = current_version_D + 1`
     - `type="page"`
     - `title` (без изменений, из актуального GET)
     - `body.storage` (без изменений, из актуального GET)
   - Измеряется: HTTP-статус, тело ответа.
   - Варианты:
     - Успех: HTTP 200.
     - Ошибка: HTTP 400/403/409/500 (409 и 403 — возможные, но не подтверждённые javadoc 8.2.3).
     - Ошибка «ancestor from a different space»: HTTP 400 (если `space.key` не передан или не поддерживается).
   - При неоднозначной ошибке: выполнить GET для определения фактического состояния. Не повторять PUT автоматически.

9. **После PUT** (успешного или ошибочного) выполнить GET:
   - Страница D: `pageId`, `space.key`, `parent page ID`, `version`, URL, `title`, `body.storage`.
   - Страница E: `pageId`, `space.key`, `parent page ID`, `version`, URL.
   - Content Properties D: для каждого — `key`, `id`, `version`, `value`.
   - Вложение: attachment ID, доступность.
   - Ссылка: URL, доступность.
   - Успешная проверка: все поля зафиксированы.

#### 9.4.3. Проверка результатов сценария B

10. **Проверить идентичность и версию**:
    - `pageId` D: сохранён или изменился? (проверяемая гипотеза)
    - `version` D: сравнить с исходной версией непосредственно перед PUT и с версией после PUT.
    - Если версия изменилась неожиданно, остановить сценарий и исследовать причину.

11. **Проверить Content Properties**:
    - Для каждого из трёх свойств:
      - Доступно ли свойство после перемещения? (результат 1)
      - Полностью ли сохранено: `key`, `id`, `version`, `value`? (результат 2)
    - Для JSON-значений сравнивать структуру и содержимое.
    - Не считать результат 2 подтверждённым, если проверен только результат 1.

12. **Проверить дочернюю страницу E**:
    - `pageId` E, `space.key` E, `parent page ID` E, `version` E, URL E.
    - Не предполагать заранее, что E обязательно переместилась вместе с D.
    - Возможные результаты:
      - E переместилась вместе с D и сохранила связь.
      - E осталась в исходном пространстве.
      - E переместилась, но связь изменилась.
      - Иной результат.
    - Фактическое поведение устанавливается через REST GET.

13. **Проверить вложение**:
    - Доступно ли вложение по attachment ID?
    - Доступно ли вложение через страницу D?
    - Не делать вывод о сохранности только по сохранению `pageId`.

14. **Проверить ссылку**:
    - Продолжает ли ссылка открывать нужную страницу?
    - Если нельзя проверить безопасно, отметить как UNKNOWN.

#### 9.4.4. Критерии успешности сценария B

- Перемещение выполнено (HTTP 200, `space.key` D = `TEST_SPACE_2`, `parent page ID` D = `pageId` F).
- `pageId` D сохранён (проверяемая гипотеза).
- `space.key` D = `TEST_SPACE_2` (изменилось).
- `version` D увеличена на 1 относительно версии перед PUT.
- Содержимое страницы D (`title`, `body.storage`) не потеряно.
- Все три Content Properties доступны.
- Идентификаторы, версии и значения свойств сопоставлены с исходными.
- Поведение дочерней страницы E установлено.
- Поведение вложения и ссылки установлено либо явно отмечено как UNKNOWN.

### 9.5. Обработка ошибок

- HTTP 409 и 403 — возможные, но не подтверждённые javadoc Confluence DC 8.2.3 варианты. Не указывать их как гарантированные ожидаемые ответы.
- Фиксировать фактический HTTP status и тело ответа.
- После любой неоднозначной ошибки сначала выполнять GET для определения фактического состояния.
- Не повторять PUT автоматически.
- Не создавать искусственные ошибки путём изменения прав или состояния Confluence в рамках основного эксперимента.

### 9.6. Итоговая проверка

- Сравнить исходное и итоговое состояние для каждого сценария отдельно.
- Не объединять результаты двух сценариев в один общий вывод.
- Для каждого сценария: все критические свойства подтверждены или зафиксированы как отклонения/UNKNOWN.

## 10. Оценка Q4

**Оценка: PARTIALLY VERIFIED**

- **Подтверждено источниками (SOURCE-VERIFIED):** механизм перемещения (`PUT /rest/api/content/{id}` с `ancestors`), увеличение версии, отсутствие отдельного `move`-эндпоинта в DC 8.2.3, привязка Content Properties к `contentId`.
- **Подтверждено исходниками проекта (CONFIRMED):** `updatePage` отправляет произвольный JSON через PUT; `getPage` запрашивает `body.storage`, `version`, `space`, `ancestors`, `_links` через `expand`.
- **Не подтверждено (INFERRED/UNKNOWN):** сохранение Content Properties при перемещении, межпространственное перемещение через REST, поведение дочерних страниц/вложений/ссылок, HTTP-коды ошибок (409/403), требования к правам, обязательность `body.storage` и `title` в PUT, фактическое наличие полей в ответе GET.
- **Критические свойства, требующие эксперимента:** сохранение `ai-document`, `ai-document-status-history`, `ai-document-template` при перемещении внутри пространства и между пространствами; межпространственное перемещение через `space.key` + `ancestors`; поведение дочерних страниц.

**Q4 не считается закрытым.** Окончательное решение о закрытии Q4 зависит от результатов обоих независимых сценариев (A и B, раздел 9). Если межпространственное перемещение не удалось проверить, это не означает автоматически, что механизм не поддерживается: необходимо зафиксировать фактическую ошибку и оставить вопрос открытым до выяснения причины.

**Готовность сценария A (Preflight-уточнение):**

- Подготовка сценария A **технически возможна** (необходимые методы `getPage`, `updatePage`, `getContentProperty` реализованы в `ConfluenceClient`).
- Это **не означает разрешения** на выполнение первого PUT.
- До запуска необходимо подтвердить: тестовые пространства, страницы, родителей, права PAT, готовность snapshot.
- Эксперимент допускается **только на специально выделенных тестовых объектах**.
- Сценарий A **не закрывает** вопрос межпространственного перемещения (это сценарий B).
- Q4 остаётся **PARTIALLY VERIFIED** до получения результатов экспериментов.

## 11. Вопросы, требующие живого эксперимента

1. Сохраняются ли `ai-document`, `ai-document-status-history`, `ai-document-template` при перемещении внутри пространства?
2. Сохраняются ли `ai-document`, `ai-document-status-history`, `ai-document-template` при перемещении между пространствами?
3. Меняются ли `id` и `version` Content Properties при перемещении?
4. Работает ли межпространственное перемещение через `PUT /rest/api/content/{id}` с `space.key` + `ancestors` в DC 8.2.3?
5. Как ведут себя дочерние страницы при перемещении (остаются дочерними, отделяются, удаляются)?
6. Как ведут себя вложения при перемещении?
7. Как ведут себя ссылки на страницу при перемещении?
8. Какие HTTP-коды ошибок возвращаются при конфликте версии (409), недостатке прав (403), ошибке пространства (400)?
9. Какие права нужны для перемещения (редактирование источника, создание в целевом пространстве)?
10. Сохраняется ли `pageId` при перемещении (подтверждение INFERRED)?

## 12. Источники

1. Javadoc Confluence 8.2.3, `ContentResource`: https://docs.atlassian.com/ConfluenceServer/javadoc/8.2.3/com/atlassian/confluence/plugins/restapi/resources/ContentResource.html
2. Javadoc Confluence 8.2.3, `ContentPropertyResource`: https://docs.atlassian.com/ConfluenceServer/javadoc/8.2.3/com/atlassian/confluence/plugins/restapi/resources/ContentPropertyResource.html
3. Javadoc Confluence 8.2.3, `Content`: https://docs.atlassian.com/ConfluenceServer/javadoc/8.2.3/com/atlassian/confluence/api/model/content/Content.html
4. Javadoc Confluence 8.2.3, `MovePageCommandHelper`: https://docs.atlassian.com/ConfluenceServer/javadoc/8.2.3/com/atlassian/confluence/content/service/page/MovePageCommandHelper.html
5. Developer Atlassian, «Content properties in the REST API»: https://developer.atlassian.com/server/confluence/content-properties-in-the-rest-api/
6. Atlassian Community, «Added Move and Copy Page APIs» (Cloud, 2020): https://community.developer.atlassian.com/t/added-move-and-copy-page-apis/37749
7. Developer Atlassian, Confluence Cloud REST API (move endpoint): https://developer.atlassian.com/cloud/confluence/rest/v1/api-group-content---children-and-descendants/
8. Исходный код проекта: `ConfluenceClient.java`, `PageService.java`, `ContentPropertyService.java`, `DocumentCreationService.java`.
9. Документация проекта: `docs/DOCUMENT_LIFECYCLE.md`, `docs/PROJECT_PLANS.md`, `docs/design/ELICITATION_CONFIRMATION_DESIGN.md`.
