# Руководство по кодировке в Confluence

## Правила работы с кодировкой

### 1. Запись Content Property через PowerShell 5.1
При записи значений в Content Property через PowerShell 5.1 необходимо использовать:
- `UTF8.GetBytes()` для преобразования текста в байты
- Указывать заголовок `charset=utf-8` при отправке запроса

Пример использования:
```powershell
$body = [System.Text.Encoding]::UTF8.GetBytes($content)
$headers = @{
    "Content-Type" = "application/json; charset=utf-8"
}
Invoke-RestMethod -Uri $url -Method Put -Headers $headers -Body $body
```

### 2. Диагностическое чтение Content Property
При чтении значений из Content Property для диагностики необходимо использовать явное UTF-8 декодирование HTTP-ответа.

Пример использования:
```powershell
$response = Invoke-RestMethod -Uri $url -Method Get
$content = [System.Text.Encoding]::UTF8.GetString([System.Text.Encoding]::GetEncoding("ISO-8859-1").GetBytes($response.value))
```

## Важность соблюдения правил

### Причина 1: Консистентность данных
- Обеспечивает корректное хранение и чтение текстовых данных с произвольными символами (включая Unicode)
- Предотвращает проблемы с кириллицей, спецсимволами и другими не ASCII символами

### Причина 2: Совместимость с Confluence API
- Confluence REST API ожидает данные в UTF-8 кодировке
- Несоответствие кодировок может привести к некорректному отображению или ошибкам при обработке данных

## Рекомендации по реализации

### В серверной части Java:
- Все HTTP запросы должны использовать UTF-8 кодировку для тела сообщений
- При чтении ответов из Confluence API явно указывать использование UTF-8 
- Убедиться, что все конвертации между строками и байтовыми массивами используют UTF-8

### В клиентской части PowerShell:
- Использовать `[System.Text.Encoding]::UTF8` для всех операций с текстом
- Указывать `charset=utf-8` в заголовках HTTP запросов
- При диагностике использовать явное декодирование ответов

Эти правила должны соблюдаться при всех взаимодействиях с Confluence через Content Property.