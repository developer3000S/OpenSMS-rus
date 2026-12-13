# OpenSMS (Flutter)

SMS API-шлюз: превращает Android-телефон (и desktop) в локальный HTTP-сервер
для отправки SMS по API. Порт по умолчанию — 9292.

Полная документация проекта (установка, эндпоинты, сборка) — в корневом
[`README.md`](../README.md); отладка — в [`docs/troubleshoot.md`](../docs/troubleshoot.md).

## Быстрый старт

```bash
flutter pub get
flutter run            # запуск на устройстве/симуляторе/desktop
flutter build apk      # Android APK (release)
flutter build macos    # macOS (на Mac)
```

Или через скрипт из корня репозитория: `../build_flutter.sh`.

## API

| Метод | Путь | Авторизация | Описание |
|-------|------|-------------|----------|
| POST | `/sms/` | `Authorization: Bearer <ключ>` | `{"number":"+1234567890","text":"..."}` → `{"stat":true}` |
| POST | `/sms/messages` | Bearer | Асинхронное создание (202): `clientRequestId`, `sendAt`, `templateId`+`variables` |
| GET | `/sms/messages`, `/sms/messages/{id}` | Bearer | Список/одно сообщение + статус |
| GET | `/sms/messages/{id}/events` | Bearer | История переходов статуса |
| POST | `/sms/messages/batch` | Bearer | Пакетное создание, частичный успех |
| POST | `/sms/messages/{id}/cancel\|retry` | Bearer | Отмена scheduled / повтор failed, undelivered, cancelled |
| POST | `/sms/validate` | Bearer | Валидация без отправки (GSM-7/UCS-2, сегменты) |
| GET | `/sms/stats` | Bearer | Счётчики по статусам |
| GET | `/sms/channel` | Bearer | transport, ready, SIM/оператор/модель |
| GET | `/sms/inbox`, `/sms/inbox/{id}` | Bearer | Входящие SMS |
| POST/GET/DELETE | `/sms/webhooks`, `/sms/webhooks/{id}` | Bearer | Подписки; `POST /sms/webhooks/{id}/test` — пинг |
| GET/POST/PUT/DELETE | `/sms/templates`, `/sms/templates/{id}` | Bearer | Шаблоны `{{var}}` |
| POST | `/control/` | нет | Echo тела запроса |
| GET | `/docs` | нет | Страница документации API |

Полный контракт (примеры curl, события вебхуков, delivery reports) —
в корневом [`README.md`](../README.md).

Ключи хранятся в виде SHA-256 хэшей в `config/keys.json` (формат совместим
с Python-версией проекта). Настройки — `config/config.json`: app, port,
boot (автозапуск), permissions.

## Архитектура

```
lib/
├── main.dart                  # точка входа, initCommunicationPort()
├── open_sms_app.dart          # MaterialApp, навигация SMS/Настройки/Логи, форвардер delivery reports
├── server/
│   ├── sms_server.dart        # Shelf HTTP-сервер: легаси + полный async API
│   ├── server_controller.dart # foreground_task на Android / прямой запуск на desktop
│   ├── message_dispatcher.dart # очередь отправки, polling/push delivery reports
│   └── webhook_dispatcher.dart # доставка вебхуков: SSRF, HMAC, ретраи
├── sms/
│   ├── sms_sender.dart        # SmsSender: tracked send, SendResult, ChannelInfo
│   ├── android_sms_channel.dart # MethodChannel opensms/sms + opensms/sms-events
│   ├── sms_message.dart       # сообщение + история событий (events)
│   ├── message_template.dart  # шаблон {{var}} + render()
│   ├── webhook_subscription.dart / incoming_message.dart / sms_event.dart
│   ├── phone_utils.dart       # E.164 валидация номера
│   └── sms_text.dart          # GSM-7/UCS-2 анализ и сегменты
├── storage/
│   ├── config_store.dart      # config.json + keys.json (SHA-256)
│   ├── message_store.dart     # sms/messages.json (JSONL) + transitions
│   ├── inbox_store.dart       # sms/inbox.json
│   ├── template_store.dart    # sms/templates.json
│   ├── webhook_store.dart     # sms/webhooks.json
│   ├── log_service.dart       # logs/api_logs.json
│   └── app_paths.dart         # каталоги приложения (path_provider)
├── network/
│   └── network_interfaces.dart # локальные IP для списка эндпоинтов
└── screens/                   # home / settings / logs
```

- Android: сервер живёт в `ServerTaskHandler` (`flutter_foreground_task`),
  SMS отправляет `MainActivity.kt` через `SmsManager`. Tracked-отправка —
  с `PendingIntent` sent/delivered: отчёты приходят push-каналом
  `opensms/sms-events` (main isolate → task isolate → диспетчер),
  polling `pollDelivery` — fallback. Входящие читаются из SMS provider.
- Desktop (Linux/Windows/macOS): сервер запускается в приложении,
  `DesktopSmsSender` пока возвращает `true` — интерфейс готов под
  USB-модем Quectel EC200U.

## Зависимости

- `shelf ^1.4.3` — HTTP-сервер
- `flutter_foreground_task ^10.0.0` — Foreground Service (Android)
- `path_provider ^2.1.6`, `path ^1.9.1` — каталоги данных
- `crypto ^3.0.8` — SHA-256 для хэшей ключей

## Тесты

```bash
flutter analyze
flutter test test/widget_test.dart        # widget-тест
dart test                                 # HTTP API: server (4) + messages (8) + full API (12)
```
