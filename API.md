# OpenSMS — API

HTTP API локального SMS-шлюза (Android Kotlin + Ktor CIO). Сервер по
умолчанию слушает порт **9292** (`config/config.json` → `port`).

## Общие положения

- **Base URL:** `http://<хост>:9292` (localhost или IP устройства в LAN).
- **Trailing slash:** маршруты принимаются как со слэшем на конце, так и без него (`/sms/` ≡ `/sms`, `/sms/messages/` ≡ `/sms/messages`).
- **Авторизация:** все эндпоинты `/sms/*`, кроме явно отмеченных, требуют
  заголовок `Authorization: Bearer <api-key>`. Ключ создаётся в настройках
  приложения; сервер хранит только его SHA-256 хэш (`config/keys.json`).
- **Формат:** JSON в UTF-8, `Content-Type: application/json` (поддерживается даже без явного `; charset=utf-8`). Даты — ISO-8601 UTC.
- **Ошибки:** `{"detail": "..."}`:
  - `401 Invalid or expired API key` — нет/неверный ключ;
  - `400` — невалидный JSON, номер вне E.164, отсутствующий `text` и т. п.;
  - `404` — ресурс не найден; `409` — недопустимый переход статуса или удаление активного сообщения;
  - `501 {"detail": "... API is not enabled"}` — блок отключён (без хранилища).

## Номера и текст

- Номер нормализуется: убираются все символы, кроме цифр и `+`, затем
  проверяется E.164 `^\+[1-9]\d{1,14}$`. Пример: `+7 (999) 123-45-67` →
  `+79991234567`.
- Текст анализируется как GSM-7 или UCS-2; в ответах возвращаются
  `encoding` (`GSM-7`/`UCS-2`) и `segments` (1–160 символов GSM-7 = 1 сегмент,
  дальше по 153; UCS-2 — 70/67).

---

## Легаси-эндпоинты

### POST /sms/ — синхронная отправка

```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/' \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <api-key>' \
  -d '{"number": "+79991234567", "text": "Hello from OpenSMS!"}'
# 200 {"stat": true}
```

`{"stat": false}` — транспорт не принял сообщение. `400` при невалидном
номере, `401` без ключа.

### POST /control/ — служебный passthrough

Возвращает тело запроса как есть (без авторизации). Internal use.

```bash
curl -i -X POST 'http://127.0.0.1:9292/control/' \
  -H 'Content-Type: application/json' -d '{"ping": 1}'
# 200 {"ping": 1}
```

### GET /health — состояние сервиса

Проверка доступности сервера без авторизации.

```bash
curl -i 'http://127.0.0.1:9292/health'
# 200 {"status": "ok", "uptimeSeconds": 124, "port": 9292, "transportReady": true}
```

### GET /docs — документация

HTML-страница со списком всех эндпоинтов и ссылкой на OpenAPI-схему (без авторизации).

### GET /openapi.json — OpenAPI-спецификация

JSON-спецификация OpenAPI 3.0.3 (без авторизации).

---

## Сообщения (async API)

Жизненный цикл: `scheduled → queued → sending → dispatched → delivered`
(или `undelivered`/`failed`/`cancelled`). Доставка на Android подтверждается
`PendingIntent`-отчётами (broadcast + polling в течение 10 минут).

Объект сообщения:

```json
{
  "id": "msg_ab12cd34ef56gh78ij90",
  "clientRequestId": "order-1001",
  "number": "+79991234567",
  "text": "Ваш код: 4821",
  "status": "dispatched",
  "segments": 1,
  "encoding": "UCS-2",
  "createdAt": "2026-12-13T22:00:00.000Z",
  "updatedAt": "2026-12-13T22:00:01.000Z",
  "sendAt": null,
  "retryOf": null,
  "error": null,
  "events": [
    {"status": "queued", "at": "…", "detail": null},
    {"status": "sending", "at": "…", "detail": null},
    {"status": "dispatched", "at": "…", "detail": null}
  ]
}
```

### POST /sms/messages — создать сообщение (202)

Тело: `number` (обяз.), `text` **или** `templateId`+`variables`
(см. «Шаблоны»), необязательно `clientRequestId` (идемпотентность:
повторный запрос с тем же ID возвращает существующее сообщение),
`sendAt` (ISO-8601 — отложенная отправка, статус `scheduled`).
Прямой `text` имеет приоритет над шаблоном.

```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/messages' \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <api-key>' \
  -d '{"clientRequestId": "order-1001", "number": "+79991234567", "text": "Ваш код: 4821"}'
# 202 {…объект сообщения, "status": "queued"…}
```

Отложенная отправка:

```bash
curl -X POST 'http://127.0.0.1:9292/sms/messages' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"number": "+79991234567", "text": "Позже", "sendAt": "2026-12-13T23:00:00Z"}'
# 202 {…, "status": "scheduled"…}
```

Из шаблона:

```bash
curl -X POST 'http://127.0.0.1:9292/sms/messages' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"number": "+79991234567", "templateId": "tpl_abc123", "variables": {"code": "4821"}}'
```

Ошибки: `400 Invalid phone number`, `400 Field "text" is required`,
`400 Missing template variable`, `400 Template not found`,
`400 Invalid "sendAt" timestamp`, `400 Templates API is not enabled`.

### GET /sms/messages — список

Query: `status`, `number`, `from`, `to` (ISO-8601), `limit` (по умолчанию 50,
макс. 500), `offset` (по умолчанию 0). Сортировка — новые первыми.

```bash
curl 'http://127.0.0.1:9292/sms/messages?status=delivered&limit=10' \
  -H 'Authorization: Bearer <api-key>'
# 200 {"items": [ {…сообщения…} ], "total": 42, "limit": 10, "offset": 0}
```

### GET /sms/messages/{id} — одно сообщение

```bash
curl 'http://127.0.0.1:9292/sms/messages/msg_ab12cd34ef56gh78ij90' \
  -H 'Authorization: Bearer <api-key>'
# 200 {…сообщение…} | 404 {"detail": "Message not found"}
```

### GET /sms/messages/{id}/events — история статусов

```bash
curl 'http://127.0.0.1:9292/sms/messages/msg_ab12cd34ef56gh78ij90/events' \
  -H 'Authorization: Bearer <api-key>'
# 200 {
#   "id": "msg_ab12cd34ef56gh78ij90",
#   "status": "delivered",
#   "events": [
#     {"status": "queued",     "at": "2026-12-13T22:00:00.000Z", "detail": null},
#     {"status": "sending",    "at": "2026-12-13T22:00:00.100Z", "detail": null},
#     {"status": "dispatched", "at": "2026-12-13T22:00:00.300Z", "detail": null},
#     {"status": "delivered",  "at": "2026-12-13T22:00:05.000Z", "detail": null}
#   ]
# }
```

Если в течение 10 минут отчёт о доставке не приходит, диспетчер перестаёт
поллить и записывает событие `delivery_timeout` (статус остаётся
`dispatched`).

### DELETE /sms/messages/{id} — удалить запись сообщения

Удаляет сообщение из локальной истории. Если сообщение сейчас активно
(`queued` или `sending`), возвращается `409 {detail, status}`.

```bash
curl -X DELETE 'http://127.0.0.1:9292/sms/messages/msg_ab12cd34ef56gh78ij90' \
  -H 'Authorization: Bearer <api-key>'
# 200 {"deleted": "msg_ab12cd34ef56gh78ij90"} | 404 | 409
```

### POST /sms/messages/batch — пакетное создание (202)

Тело: `{"messages": [ {…}, … ]}` (до 500 элементов за запрос) — каждый элемент как в `POST /sms/messages`.
Возвращается частичный результат: принятые получают `id` и начальный статус,
отклонённые — `status: "rejected"` и `error`. Общий ответ всегда `202`,
если сам конверт валиден.

```bash
curl -X POST 'http://127.0.0.1:9292/sms/messages/batch' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"messages": [
        {"number": "+79991234567", "text": "ok"},
        {"number": "12345", "text": "bad"}
      ]}'
# 202 {"results": [
#   {"clientRequestId": null, "id": "msg_…", "status": "queued", "error": null},
#   {"clientRequestId": null, "status": "rejected", "error": "Invalid phone number"}
# ]}
```

### POST /sms/messages/{id}/cancel — отменить запланированное

Только для `scheduled`; иначе `409 {detail, status}`.

```bash
curl -X POST 'http://127.0.0.1:9292/sms/messages/msg_…/cancel' \
  -H 'Authorization: Bearer <api-key>'
# 200 {…сообщение со статусом "cancelled"…}
```

### POST /sms/messages/{id}/retry — повтор

Создаёт **новое** сообщение с `retryOf = <id исходного>`. Допустимо только
для `failed`, `undelivered`, `cancelled`; иначе `409`.

```bash
curl -X POST 'http://127.0.0.1:9292/sms/messages/msg_…/retry' \
  -H 'Authorization: Bearer <api-key>'
# 202 {…новое сообщение, "retryOf": "msg_…", "status": "queued"…}
```

### POST /sms/validate — проверка без отправки

Тело: `number` + `text` (или `templateId`+`variables`), опционально `sendAt` (ISO-8601). Всегда `200`
(кроме `401`/битого JSON): валидность — в поле `valid`.

```bash
curl -X POST 'http://127.0.0.1:9292/sms/validate' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"number": "+7 (999) 123-45-67", "text": "Привет"}'
# 200 {"valid": true, "number": "+79991234567", "errors": [],
#      "characters": 6, "encoding": "UCS-2", "segments": 1}
```

### GET /sms/stats — агрегаты

Query: `from`, `to`. Счётчики считаются по текущим статусам сообщений,
созданных в окне.

```bash
curl 'http://127.0.0.1:9292/sms/stats?from=2026-12-13T00:00:00Z' \
  -H 'Authorization: Bearer <api-key>'
# 200 {"from": "…", "to": null, "total": 128, "scheduled": 2, "queued": 1,
#      "sending": 0, "dispatched": 5, "delivered": 110, "failed": 3,
#      "undelivered": 4, "cancelled": 3, "segments": 140}
```

---

## Канал отправки

### GET /sms/channel — состояние транспорта

```bash
curl 'http://127.0.0.1:9292/sms/channel' -H 'Authorization: Bearer <api-key>'
```

Ответ (Android `SmsManager` и состояние SIM/разрешений):

```json
{"transport": "android", "ready": true, "detail": "Android SmsManager",
 "model": "Pixel 8", "hasTelephony": true, "sendSmsGranted": true,
 "readSmsGranted": true, "simState": "ready", "operator": "MegaFon",
 "phoneType": "gsm", "subscriptionId": 1}
```

### GET /sms/logs — журнал сервера

Query: `limit` (по умолчанию 50, макс. 500), `offset`. Возвращает последние записи API и диспетчера (новые первыми).

```bash
curl 'http://127.0.0.1:9292/sms/logs?limit=20' -H 'Authorization: Bearer <api-key>'
# 200 {"items": ["[2026-12-13T22:00:00] ..."], "total": 12, "limit": 20, "offset": 0}
```

---

## Входящие SMS (inbox)

При входящем SMS (broadcast `SMS_RECEIVED`, требуется `RECEIVE_SMS`) сообщение
сохраняется в реальном времени и отправляет webhook-событие `sms.received`.
Дополнительно при обращении к `/sms/inbox` или `/sms/inbox/sync` выполняется
синхронизация из системного `Telephony.Sms.Inbox` (требуется `READ_SMS`).

### GET /sms/inbox — список входящих

Query: `sender`, `from`, `to`, `limit` (50, макс. 500), `offset`.

```bash
curl 'http://127.0.0.1:9292/sms/inbox?sender=+79990001122&limit=20' \
  -H 'Authorization: Bearer <api-key>'
# 200 {"items": [
#   {"id": "sms_15", "sender": "+79990001122", "body": "Код 4821",
#    "receivedAt": "2026-12-13T22:01:00.000Z"}
# ], "total": 1, "limit": 20, "offset": 0}
```

### POST /sms/inbox/sync — принудительная синхронизация входящих

```bash
curl -X POST 'http://127.0.0.1:9292/sms/inbox/sync' -H 'Authorization: Bearer <api-key>'
# 200 {"added": 2, "total": 17}
```

### GET /sms/inbox/{id} — одно входящее

```bash
curl 'http://127.0.0.1:9292/sms/inbox/sms_15' -H 'Authorization: Bearer <api-key>'
# 200 {…} | 404 {"detail": "Inbox message not found"}
```

### DELETE /sms/inbox/{id} — удалить входящее из локального хранилища

```bash
curl -X DELETE 'http://127.0.0.1:9292/sms/inbox/sms_15' -H 'Authorization: Bearer <api-key>'
# 200 {"deleted": "sms_15"} | 404 {"detail": "Inbox message not found"}
```

---

## Webhooks

Подписка получает `POST` на каждый переход статуса исходящего сообщения и при
получении нового входящего SMS, если событие входит в её список (`events` пустой/отсутствует — все события).

События: `sms.scheduled`, `sms.queued`, `sms.sending`, `sms.dispatched`,
`sms.delivered`, `sms.undelivered`, `sms.failed`, `sms.cancelled`, `sms.received`.
Тест-пинг шлёт `sms.test`.

### POST /sms/webhooks — создать подписку (201)

Тело: `url` (обяз.), `events` (массив, необяз.), `secret` (строка, необяз. —
HMAC-подпись), `active` (bool, по умолчанию `true`).

```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/webhooks' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"url": "https://example.com/hooks/sms", "events": ["sms.delivered", "sms.failed"], "secret": "s3cret"}'
# 201 {"id": "whk_…", "url": "https://example.com/hooks/sms",
#      "events": ["sms.delivered", "sms.failed"], "secret": "s3cret",
#      "active": true, "createdAt": "2026-12-13T22:00:00.000Z"}
```

SSRF-защита: только `http`/`https`; хост не должен быть
private/loopback/link-local и не должен резолвиться в такой адрес —
иначе `400 {"detail": "URL host is a private or reserved address"}`.
Проверка повторяется перед каждой доставкой. Неизвестное событие →
`400 Unknown webhook event: …`.

### GET /sms/webhooks — список подписок

```bash
curl 'http://127.0.0.1:9292/sms/webhooks' -H 'Authorization: Bearer <api-key>'
# 200 {"items": [ {…подписки…} ], "total": 1}
```

### GET /sms/webhooks/{id} — одна подписка

```bash
curl 'http://127.0.0.1:9292/sms/webhooks/whk_…' -H 'Authorization: Bearer <api-key>'
# 200 {…подписка…} | 404 {"detail": "Webhook not found"}
```

### PUT / PATCH /sms/webhooks/{id} — обновить подписку

Принимает любые из полей `url`, `events`, `secret`, `active`. Проверяет SSRF и список событий.

```bash
curl -X PATCH 'http://127.0.0.1:9292/sms/webhooks/whk_…' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"active": false, "events": ["sms.delivered", "sms.received"]}'
# 200 {…обновлённая подписка…}
```

### POST /sms/webhooks/{id}/test — тестовый пинг

```bash
curl -X POST 'http://127.0.0.1:9292/sms/webhooks/whk_…/test' \
  -H 'Authorization: Bearer <api-key>'
# 200 {"id": "whk_…", "ok": true, "status": 200, "attempts": 1, "error": null}
```

Доставка: до 3 попыток, таймаут запроса 5 с, паузы 200/400 мс. Успех —
любой 2xx. `404`, если подписка не найдена.

### DELETE /sms/webhooks/{id} — удалить подписку

```bash
curl -X DELETE 'http://127.0.0.1:9292/sms/webhooks/whk_…' \
  -H 'Authorization: Bearer <api-key>'
# 200 {"deleted": "whk_…"} | 404 {"detail": "Webhook not found"}
```

### Формат доставки и подпись

```http
POST /hooks/sms HTTP/1.1
Content-Type: application/json
X-OpenSMS-Event: sms.delivered
X-OpenSMS-Signature: sha256=<hex hmac-sha256 от сырого тела ключом secret>
```

Для переходов исходящего сообщения:

```json
{
  "event": "sms.delivered",
  "timestamp": "2026-12-13T22:00:05.000Z",
  "message": { …полный объект сообщения… },
  "detail": null
}
```

Для входящего SMS (`event: "sms.received"`):

```json
{
  "event": "sms.received",
  "timestamp": "2026-12-13T22:01:00.000Z",
  "message": null,
  "detail": null,
  "inboxMessage": {
    "id": "sms_1734127260000_1",
    "sender": "+79990001122",
    "body": "Код 4821",
    "receivedAt": "2026-12-13T22:01:00.000Z"
  }
}
```

`detail` — текст ошибки для failed/undelivered переходов, иначе `null`.
Тест-пинг: то же тело с `"event": "sms.test"`, `"message": null`.

Проверка подписи на стороне приёмника (Python):

```python
import hashlib, hmac
expected = "sha256=" + hmac.new(secret.encode(), raw_body, hashlib.sha256).hexdigest()
ok = hmac.compare_digest(expected, request.headers["X-OpenSMS-Signature"])
```

---

## Шаблоны

Шаблон — текст с плейсхолдерами `{{name}}` (имя: `[A-Za-z0-9_]+`).
Рендер подставляет значения из `variables`; отсутствующая переменная —
ошибка `400 Missing template variable` при создании сообщения.
Объект: `{"id": "tpl_…", "text": "Hello {{name}}!"}`.

### GET /sms/templates — список

```bash
curl 'http://127.0.0.1:9292/sms/templates' -H 'Authorization: Bearer <api-key>'
# 200 {"items": [ {"id": "tpl_…", "text": "…"} ], "total": 1}
```

### POST /sms/templates — создать (201)

```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/templates' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"text": "Hello {{name}}, your code is {{code}}"}'
# 201 {"id": "tpl_…", "text": "Hello {{name}}, your code is {{code}}"}
```

### GET /sms/templates/{id} — один шаблон

```bash
curl 'http://127.0.0.1:9292/sms/templates/tpl_…' -H 'Authorization: Bearer <api-key>'
# 200 {"id": "tpl_…", "text": "Hello {{name}}!"} | 404 {"detail": "Template not found"}
```

### PUT /sms/templates/{id} — обновить

```bash
curl -X PUT 'http://127.0.0.1:9292/sms/templates/tpl_…' \
  -H 'Content-Type: application/json' -H 'Authorization: Bearer <api-key>' \
  -d '{"text": "Hi {{name}}!"}'
# 200 {"id": "tpl_…", "text": "Hi {{name}}!"}
```

### DELETE /sms/templates/{id} — удалить

```bash
curl -X DELETE 'http://127.0.0.1:9292/sms/templates/tpl_…' \
  -H 'Authorization: Bearer <api-key>'
# 200 {"deleted": "tpl_…"} | 404 {"detail": "Template not found"}
```

Использование: в `POST /sms/messages` и `POST /sms/validate` вместо `text`
передаются `templateId` и `variables` (см. выше). Прямой `text` приоритетнее.

---

## Коды ответов — сводка

| Код | Когда |
|-----|-------|
| 200 | Успех (GET, cancel, validate, test webhook, delete → `{"deleted": …}`) |
| 201 | Созданы подписка или шаблон |
| 202 | Сообщение принято в очередь (create, batch, retry) |
| 400 | Невалидный JSON/номер/поля, неизвестное webhook-событие, SSRF-URL, отсутствующая переменная шаблона |
| 401 | Нет или неверный Bearer-ключ |
| 404 | Сообщение/шаблон/подписка/inbox-запись не найдены; неизвестный маршрут |
| 409 | cancel не-scheduled, retry не-terminal |
| 501 | Блок API не включён (нет соответствующего хранилища) |

## Python-пример (legacy `POST /sms/`)

```python
import requests

r = requests.post(
    "http://127.0.0.1:9292/sms/",
    json={"number": "+79991234567", "text": "Hello!"},
    headers={"Authorization": "Bearer <api-key>"},
    timeout=10,
)
print(r.status_code, r.json())  # 200 {'stat': True}
```
