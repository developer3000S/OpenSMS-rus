# OpenSMS (Android)

OpenSMS turns an Android device into a local HTTP SMS API gateway with an asynchronous message queue, delivery tracking, inbox sync, message templates, and HMAC-signed webhooks.

## Features

- **Native Android Foreground Service (`OpenSmsForegroundService`)**: Runs an embedded Ktor CIO HTTP server on `0.0.0.0:<port>` (default `9292`) with persistent notification and optional boot auto-start.
- **Full HTTP API Parity (`API.md`)**:
  - `POST /sms/` — Legacy synchronous SMS dispatch (`{"stat": true|false}`)
  - `POST /control/` — Internal echo passthrough
  - `GET /docs` — Inline API documentation page
  - `POST /sms/messages`, `GET /sms/messages`, `GET /sms/messages/{id}`, `GET /sms/messages/{id}/events`, `POST /sms/messages/batch`, `POST /sms/messages/{id}/cancel`, `POST /sms/messages/{id}/retry`
  - `POST /sms/validate` — E.164 phone validation and GSM-7 / UCS-2 segment analysis
  - `GET /sms/stats` — Aggregated message & segment counters
  - `GET /sms/channel` — Android `SmsManager` & SIM/telephony status
  - `GET /sms/inbox`, `GET /sms/inbox/{id}` — Syncs and queries Android SMS Inbox provider
  - `POST /sms/webhooks`, `GET /sms/webhooks`, `DELETE /sms/webhooks/{id}`, `POST /sms/webhooks/{id}/test` — SSRF-protected webhooks with HMAC-SHA256 signatures
  - `GET /sms/templates`, `POST /sms/templates`, `GET /sms/templates/{id}`, `PUT /sms/templates/{id}`, `DELETE /sms/templates/{id}` — Reusable `{{variable}}` templates
- **Jetpack Compose Material 3 UI**:
  - **SMS**: Server status card, start/stop controls, live LAN/localhost endpoint URLs with one-tap copy, permission and API-key readiness banners.
  - **Настройки**: Autostart toggle, port configuration (`1025`–`65535`), and one-time SHA-256-hashed API key generator.
  - **Логи**: Real-time API & dispatcher log viewer with refresh, copy, and clear actions.

## Tech Stack

- Kotlin + Jetpack Compose (Material 3, Navigation Compose, WindowSizeClass)
- Ktor CIO embedded HTTP server
- `kotlinx.serialization` JSON & JSONL local storage
- Android `SmsManager` with `PendingIntent` sent/delivered broadcast tracking & `Telephony.Sms.Inbox` sync

## Build & Test

```bash
./gradlew assembleDebug
./gradlew :app:testDebugUnitTest
```
