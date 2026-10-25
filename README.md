# Confluence MCP Server

Локальный MCP-сервер на Java для Confluence Data Center / Server 8.2.3, работающий через STDIO.

## Требования

- JDK 21+
- Maven 3.9+
- PAT пользователя Confluence с необходимыми правами

## Конфигурация

Обязательные переменные окружения:

- `CONFLUENCE_BASE_URL` — базовый URL, например `https://confluence.example.com` или `https://example.com/confluence`.
- `CONFLUENCE_TOKEN` — Personal Access Token пользователя Confluence.

Необязательные переменные:

- `CONFLUENCE_CONNECT_TIMEOUT_SECONDS` — таймаут подключения, по умолчанию `10`.
- `CONFLUENCE_REQUEST_TIMEOUT_SECONDS` — таймаут одного HTTP-запроса, по умолчанию `30`.
- `CONFLUENCE_SEARCH_LIMIT` — размер выдачи `search_pages`, от `1` до `100`, по умолчанию `10`.
- `CONFLUENCE_TEMPLATE_PAGE_ID` — ID страницы шаблона; по умолчанию `917507`.

Не добавляйте токен в исходники, `pom.xml` или конфигурацию, которую коммитите в Git.

## Сборка и тесты

```bash
mvn test
mvn package
```

Fat JAR создаётся в `target/`.

## Текущие инструменты

- `search_pages`
- `get_page`
- `get_page_template`
- `create_page`

HTTP-клиент использует Bearer PAT, общие таймауты и безопасные сообщения об HTTP-ошибках.

### Создание страницы

Инструмент `create_page` принимает:

- `title` — обязательный заголовок;
- `space_key` — обязательный ключ пространства;
- `content` — обязательное содержимое в Confluence Storage Format (XHTML-подобная разметка), не Markdown;
- `parent_id` — необязательный числовой ID родительской страницы;
- `dry_run` — необязательный boolean; если `true`, проверяет входные данные и, при наличии родителя, проверяет его пространство, но не создаёт страницу.

Для создания дочерней страницы родитель должен находиться в том же пространстве. Успешный результат содержит ID, заголовок, ключ пространства, версию и ссылку (если Confluence вернул ссылку).

Рекомендуется сначала проверить запрос с `dry_run=true`, затем вызвать инструмент с `dry_run=false`. Это не заменяет подтверждение записи на стороне MCP-клиента.

### Тестирование реального Confluence

Автоматические тесты используют локальный HTTP-мок и не создают страницы в настоящем Confluence. Для ручной проверки подключи сервер к тестовому пространству и вызови `create_page` сначала с `dry_run=true`. После проверки параметров повтори вызов с `dry_run=false`. Убедись, что у PAT есть права на создание страниц в целевом пространстве.



Для opt-in интеграционного теста, который создаёт настоящую страницу в тестовом пространстве, явно задай `CONFLUENCE_INTEGRATION_TEST=true`, `CONFLUENCE_TEST_SPACE_KEY` и стандартные `CONFLUENCE_BASE_URL` / `CONFLUENCE_TOKEN`, затем выполни `mvn -Dtest=ConfluenceCreatePageIntegrationTest test`. Без `CONFLUENCE_INTEGRATION_TEST=true` тест пропускается. Он оставляет созданную страницу в Confluence, чтобы её можно было проверить вручную.
