# Q5 — Проверка отмены/прерывания реального MCP Elicitation через VeAI

- **Дата:** 2026-12-13 (локальное время, +03:00)
- **Объект проверки:** поведение доверенного подтверждения (MCP Elicitation) при исходах, отличных от `CONFIRMED`, для перехода управляемого ИИ-документа `review → approved` (инструмент `update_document_status`).
- **Клиент:** VeAI, **обычный режим** (не Brave).
- **Цель:** проверить в реальном VeAI исходы `Decline`, серверный `timeout` и (по возможности) прерывание MCP-соединения во время Elicitation, и подтвердить fail-closed поведение (отсутствие записей).
- **Связанные документы:** `docs/audits/ELICITATION_LIVE_VERIFICATION.md` (Accept/Decline), `docs/design/ELICITATION_CONFIRMATION_DESIGN.md`.

> **Важно.** В отчёте разделены подтверждённое поведение сервера и наблюдаемое поведение VeAI. **Не утверждается, что все сценарии Q5 полностью проверены**: третий сценарий (прерывание соединения) не проведён из-за ограничения клиента.

---

## 1. Live test 1 — Decline (отдельного Cancel в UI нет)

- **Документ:** `3965032` («Описание функции search_pages»), пространство `SPC`, шаблон `917507` (v5).
- **Подготовка:** `draft → review` выполнен (`code=OK`); исходное состояние `status=review`, `currentPageVersion=1`, `version_consistent=true`, `history_consistent=true`, `pendingStatusEvent` отсутствует.
- **Проверка:** вызов `review → approved` запустил реальный диалог Elicitation.
- **Наблюдение:** VeAI **не предоставил отдельный пункт Cancel**; в диалоге доступен только Decline (и подтверждение). Выбран **Decline**.
- **Результат инструмента:** `success=false`, `code=DECLINED_BY_USER`, `confirmation_outcome=DECLINED_BY_USER`, `event_id=null`, `completed_steps=[]`, `retryable=false`.
- **Метаданные после:** `status=review`, `currentPageVersion=1`, `updatedAt` не изменился, `version_consistent=true`, `history_consistent=true`, `pendingStatusEvent` отсутствует.
- **Вывод:** **отсутствие изменений метаданных подтверждено**; переход не выполнен, записей нет.

> **Примечание.** Ожидался исход `CANCELLED_BY_USER`, фактически получен `DECLINED_BY_USER`. Причина — не серверная: сервер корректно мапит `CANCEL → CANCELLED_BY_USER` (подтверждено в `ElicitationConfirmationProvider.mapResult`), но VeAI в этом сценарии не предоставил действие Cancel, поэтому исходом стал Decline.

---

## 2. Live test 2 — серверный timeout (AFK)

- **Документ:** `3965040` («Описание функции search_pages (Q5 AFK)»), пространство `SPC`, шаблон `917507` (v5).
- **Подготовка:** `draft → review` выполнен (`code=OK`); исходное состояние `status=review`, `currentPageVersion=1`, `updatedAt=2026-12-13T08:34:41.420083100Z`, `version_consistent=true`, `history_consistent=true`, `pendingStatusEvent` отсутствует.
- **Проверка:** вызов `review → approved` запустил реальный диалог Elicitation; **пользователь не ответил** (ни Accept, ни Decline, ни Cancel).
- **Результат инструмента:** `success=false`, `code=CONFIRMATION_TIMEOUT`, `confirmation_outcome=CONFIRMATION_TIMEOUT`, `event_id=null`, `completed_steps=[]`, `retryable=false`.
- **Время:** wall-clock от запуска вызова до возврата результата — **около 134 секунд** (запуск `11:34:56 +0300`, возврат `11:37:10 +0300`).
- **Согласованность:** результат **согласуется с серверным `requestTimeout` Elicitation (по умолчанию 120 секунд)** плюс время доставки диалога и обработки.
- **Метаданные после:** `status=review`, `currentPageVersion=1`, `updatedAt` не изменился, `version_consistent=true`, `history_consistent=true`, `pendingStatusEvent` отсутствует.
- **Вывод:** **отсутствие изменений метаданных подтверждено**; переход не выполнен, записей нет.

> **Разграничение тайм-аутов.** `CONFIRMATION_TIMEOUT` формируется при истечении **серверного** SDK `requestTimeout` (глобальный `requestTimeout`, по умолчанию 120 с), который истекает, пока клиент не ответил (`ExchangeElicitationTransport` распознаёт `TimeoutException` в цепочке причин и мапит в `CONFIRMATION_TIMEOUT`). **Отдельный клиентский AFK timeout не наблюдался**: если бы VeAI вернул собственный клиентский ответ (cancel/decline), исходом был бы `CANCELLED_BY_USER`/`DECLINED_BY_USER`. По одному результату инструмента клиентский и серверный тайм-ауты как отдельные события различить нельзя; зафиксировано срабатывание серверного тайм-аута.

---

## 3. Live test 3 — прерывание MCP-соединения (не проведён)

- **Документ:** `3965047` («Описание функции search_pages (Q5 interrupt)»), пространство `SPC`, шаблон `917507` (v5).
- **Подготовка:** `draft → review` выполнен (`code=OK`); исходное состояние `status=review`, `currentPageVersion=1`, `updatedAt=2026-12-13T08:42:17.722306800Z`, `version_consistent=true`, `history_consistent=true`, `pendingStatusEvent` отсутствует.
- **Эксперимент:** **вызов подтверждающего перехода `review → approved` не запускался**.
- **Причина:** в VeAI **отсутствует механизм отмены in-flight Elicitation или отключения отдельной MCP-сессии** (доступные действия MCP-шлюза: `install`, `ui-messages`, `auth-start`, `auth-complete`, `cancelTask` для фоновых задач — но не отмена висящего elicitation-запроса и не разрыв сессии). Единственный способ «прервать соединение» — остановить сам MCP-сервер, что задачей запрещено.
- **Сервер:** **не останавливался**.
- **Результат прерывания соединения:** **неизвестен** (соединение не прерывалось, ответ инструмента недоступен).
- **Состояние метаданных (последняя проверка, до эксперимента):** `status=review`, `currentPageVersion=1`, история без изменений, `pendingStatusEvent` отсутствует, `version_consistent=true`, `history_consistent=true`.

> **Примечание.** Запускать `review → approved` без возможности прервать сессию нецелесообразно: вызов заблокировался бы и завершился по тайм-ауту (повтор Live test 2), а не по прерыванию соединения.

---

## 4. Итог

- **Decline** и **серверный timeout** проверены в реальном VeAI.
- **Fail-closed и отсутствие записей подтверждены** для этих двух исходов (`DECLINED_BY_USER`, `CONFIRMATION_TIMEOUT`): статус остался `review`, версия страницы не изменилась, история не изменилась, `pendingStatusEvent` отсутствует, `version_consistent`/`history_consistent` остались `true`.
- **Отдельный Cancel в UI недоступен** — VeAI предоставляет только Decline (и подтверждение).
- **Поведение при потере MCP-соединения не проверено** (Live test 3 не проведён).
- **Ограничение третьего сценария относится к возможностям клиента (VeAI), а не к установленному дефекту сервера.**
- **Не утверждается, что все сценарии Q5 полностью проверены.**

---

## 5. Ограничения (рамки работы)

- Только новый audit-документ.
- Код, тесты, конфигурацию и переменные окружения не менять.
- Не использовать REST API; не публиковать и не удалять документы.
- Не менять тайм-ауты; не повторять исходную операцию.
