# App Details

## Changes

### 0.4.0 — полный SMS API (Flutter, `flutter_app/`)
- Асинхронные сообщения: `POST/GET /sms/messages`, batch с частичным успехом, cancel/retry, идемпотентность через `clientRequestId`, отложенная отправка через `sendAt`; хранение JSONL (`sms/messages.json`).
- История статусов: `GET /sms/messages/{id}/events` — переходы persisted в самом сообщении (совместимо со старыми записями), включая восстановление после рестарта.
- Delivery reports на Android: tracked-отправка с `PendingIntent` sent/delivered (multipart-части коррелируются), push через канал `opensms/sms-events` + polling fallback (10 мин), dedupe против поздних/дублирующихся отчётов; статусы `delivered`/`undelivered`/`failed`.
- Webhooks: CRUD подписок (`POST/GET/DELETE /sms/webhooks`, `POST /sms/webhooks/{id}/test`), события `sms.*`, HMAC-SHA256 подпись секретом, SSRF-защита (private/loopback отклоняются, DNS перепроверяется при каждой доставке), до 3 ретраев с таймаутом 5 с.
- Шаблоны: CRUD `/sms/templates` (`{{var}}` плейсхолдеры), создание сообщений по `templateId`+`variables`, поддержка в `/sms/validate`.
- Входящие: `GET /sms/inbox`, `GET /sms/inbox/{id}`; на Android синхронизация из SMS provider (разрешения `READ_SMS`/`RECEIVE_SMS`) при каждом запросе, merge без дублей.
- `GET /sms/channel` — transport/SIM/оператор/модель устройства.
- Исправление безопасности: `GET /sms/stats` теперь проверяет Bearer-ключ (была пропущена авторизация).
- Тесты: legacy HTTP-контракт (4), фаза 1 (8), полный API (12), widget (1) — всего 25; `flutter analyze` чистый, сборка macOS проходит.

### 0.4.0 (Flutter, `flutter_app/`)
- Полная переписка проекта с Python/KivyMD на Flutter (Dart) в каталоге `flutter_app/`; Python-версия в `app/` сохранена как legacy.
- HTTP-сервер на Shelf вместо FastAPI: `POST /sms/` и `POST /control/` с Bearer-авторизацией, контракт и коды ошибок (401/400) совместимы со старой версией, формат `config.json`/`keys.json` не менялся.
- Фоновая работа на Android через `flutter_foreground_task` (Foreground Service), на desktop — прямой запуск сервера в приложении.
- Отправка SMS на Android через `SmsManager` (MethodChannel `opensms/sms`); на desktop — интерфейс `SmsSender` с заглушкой под USB-модем Quectel EC200U.
- UI на Material 3: экраны SMS, Настройки и Логи.
- Добавлен скрипт сборки `build_flutter.sh` с выбором платформы (macOS/Linux/Windows/Android APK/AAB/iOS/Web), режимами release/debug и командами `analyze`/`test`/`clean`.
- Тесты: `dart test test/server_test.dart` (HTTP-контракт) и widget-тест.

### 0.3.0
- Service type is sticky now, should restart automatically unless stopped. [android]
- Service should run even when app is closed. [android]
- Added a stop button at notification to stop the service. [android]

### 0.2.1
- Fixing permission requirement as per Android version.
- Movig from DATA_SYNC to SPECIAL_USE service type.
- A single config source for the entire app.

### 0.2.0
- Adding a check for correct mobile number formatting.
- SMS in parts if it exits character limit.
- Showing the API endpoints and API Doc button once server is started.
- Some UI updates.

### 0.1.1
- Fixing app crash on some mobile GPU with kivymd 2.x . Thanks to [DorDeorz](https://github.com/DorDeorz) for the fix in [UniversalDownlaoder](https://github.com/DorDeorz/UniversalDownloader).

### 0.1.0
- App will check if required permissions are granted
- Adding logging for API requests
- Fixing the android bottom padding
- Adding a back button

### 0.0.1
- Initial version
