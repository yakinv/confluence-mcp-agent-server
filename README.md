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

HTTP-клиент использует Bearer PAT, общие таймауты и безопасные сообщения об HTTP-ошибках. Создание и обновление страниц — следующий этап разработки.
