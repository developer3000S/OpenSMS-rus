# Отладка проблем с приложением

## Flutter-версия (`flutter_app/`)

### Сервер не стартует / порт занят
- Проверьте, что порт свободен: `lsof -i :9292` (macOS/Linux) или `netstat -ano | findstr :9292` (Windows). При занятом порте приложение пишет `Server bind error` в лог (`logs/api_logs.json`) и статус становится bindError.
- В настройках порт должен быть в диапазоне 1025–65535; после смены порта перезапустите сервер.

### Foreground Service не запускается (Android)
- Убедитесь, что выданы разрешения: уведомления (`POST_NOTIFICATIONS` на Android 13+), SMS (`SEND_SMS`) и, при необходимости, снято ограничение батареи для приложения.
- Диагностика службы:
```bash
adb shell dumpsys activity services in.daslearning.flutter_app | head -50
adb logcat | grep -i foreground
```
- Если Android блокирует разрешение SMS: `Настройки` > `Приложения` > `OpenSMS` > три точки > `Разрешить ограниченный доступ`, затем предоставьте разрешение в настройках приложения и перезапустите его.

### Проверка эндпоинта вручную
```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/' \
    -H 'Content-Type: application/json' \
    -H 'Authorization: Bearer <ваш-ключ>' \
    -d '{"number": "+1234567890", "text": "test"}'
# Ожидаем: 200 {"stat":true}
# 401 — неверный/отсутствующий API-ключ, 400 — невалидный номер
```

### Логи приложения
- На устройстве: `<data>/logs/api_logs.json` (рядом с каталогом `config/`), открыть можно из экрана «Логи».
- При тестировании на desktop логи лежат в каталоге данных приложения (см. `path_provider`).

### Сообщение висит в `dispatched`, нет `delivered`
- На desktop `DesktopSmsSender` не трекает доставку — статус остаётся `dispatched` (заглушка под модем). Это ожидаемо.
- На Android проверьте: разрешения `SEND_SMS` и `READ_SMS`, оператор поддерживает delivery reports и SIM в слоте активна. `GET /sms/channel` покажет `ready`/`simState`.
- Окно ожидания отчёта — 10 минут: после него диспетчер останавливает polling и пишет событие `delivery_timeout` в историю (`GET /sms/messages/{id}/events`). Поздний отчёт игнорируется.
- Если push-канал недоступен (активность уничтожена), работает polling `pollDelivery` — поведение одинаковое, просто с задержкой до ~1 с.

### Webhook возвращает 400 при создании
- SSRF-защита: URL обязан быть `http`/`https`, а хост не должен быть private/loopback/link-local и не должен резолвиться в такой адрес. Локальный приёмник для тестов — только через `allowPrivateWebhooks=true` при создании сервера (в production не включать).

### Inbox пустой
- На Android нужны разрешения `READ_SMS`/`RECEIVE_SMS`; sync из SMS provider выполняется при каждом `GET /sms/inbox`. На desktop inbox пуст, пока налицо только то, что записано в `sms/inbox.json`.

### Частые проблемы сборки
- `flutter pub get` не проходит: проверьте версию Flutter (`flutter --version`, нужна 3.38+).
- Android-сборка падает на foreground_task: проверены версии `flutter_foreground_task ^10.0.0`, Kotlin 1.9.10+ и Gradle 8.6+ (см. README пакета).
- Gradle падает на `Could not download …armeabi_v7a_debug…jar` / `Received status code 522`: в окружении задано зеркало `FLUTTER_STORAGE_BASE_URL=https://storage.flutter-io.cn` и оно недоступно. `build_flutter.sh` форсит официальные CDN (`storage.googleapis.com`, `pub.dev`) сам; при прямых вызовах `flutter build` нужно: `FLUTTER_STORAGE_BASE_URL=https://storage.googleapis.com PUB_HOSTED_URL=https://pub.dev flutter build apk`. Оставить зеркало можно, выставив `OPENSMS_KEEP_FLUTTER_MIRRORS=1` перед `./build_flutter.sh`.
- Платформа не собрана («каталог не найден» в `build_flutter.sh`): создайте её командой `cd flutter_app && flutter create --platforms=<name> .`.

---

## Python-версия (`app/`, legacy)

### Сбой приложения с kivymd 2.x

- Шаги отладки

```bash
adb logcat -c
adb logcat -b crash -v threadtime

adb shell getprop ro.build.version.release
adb shell getprop ro.product.manufacturer
adb shell getprop ro.product.model
```

- Проверить логи сервиса

```bash
adb shell ps | grep opensms

adb logcat --pid=1234 # change the pid as shown above
```
