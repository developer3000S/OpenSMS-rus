<p align="center"><img width="20%" src="app/data/images/favicont512.png" /></p>

# 📨 OpenSMS
Открытое решение для хостинга API `SMS` локально.

<details>
  <summary>Keeping things simple</summary>

  - Оно предназначено для использования с бэкендом или приложением в локальной сети, где `OpenSMS` служит шлюзом / API для SMS.
  - To keep it simple, rate limiting or other restrictions may be applied at the application layer (not adding in `OpenSMS` app itself).
  - It uses the default `SIM` for sending sms as set in the android settings.
</details>


### 🤔 Why would you choose our app? (Features)
👉 Превращает ваш телефон `Android` в API-сервер для SMS. <br>
👉 Открытый исходный код, без рекламы и с фокусом на приватность.

## 💰 Sponsor Me
Вы можете купить мне кофе по [этой ссылке](https://www.paypal.com/paypalme/soomnathsdas) или нажать на изображение ниже. Спасибо 🙏. <br>
<a href="https://www.paypal.com/paypalme/soomnathsdas"><img src="./docs/images/donate.svg" height="40"></a>

## 📽️ Демо
You can click on the below Image or this [Youtube Link](https://www.youtube.com/watch?v=wNXH_3onjfg) to see the demo. Please let me know in the comments, how do you feel about this App. <br>

<a href="https://www.youtube.com/watch?v=wNXH_3onjfg"><img src="docs/images/OpenSmsThumb.webp" width="70%"></a>

## 🧑‍💻 Быстрый старт

### 📱 Скачайте и запустите Android-приложение
1. Вы можете проверить [Релизы](https://github.com/daslearning-org/OpenSMS/releases) и скачать последнюю версию Android-приложения на свой телефон.
2. Возможно, вам придётся временно отключить `Play Protect` в настройках `Play Store`.
3. Установите приложение и запустите его.
4. Предоставьте разрешения.
5. Android может заблокировать разрешение `sms`. Перейдите в `Настройки` > `Приложения` > `OpenSMS` > Нажмите на три точки в правом верхнем углу > `Разрешить ограниченный доступ`.
6. Затем предоставьте разрешение `SMS` в окне настроек.
7. Перезапустите приложение.
8. Нажмите `Запустить сервер`. Приложение предложит сгенерировать API-ключ в первый раз. Сгенерируйте и сохраните его безопасно.

### 🖥️ Запуск на компьютере (desktop)
Flutter-версия собирается под macOS, Linux и Windows:

```bash
cd flutter_app
flutter pub get
flutter run          # запуск на подключённом устройстве/симуляторе
# или собрать релиз:
flutter build macos  # артефакт: build/macos/Build/Products/Release/
```

На desktop отправка SMS пока является заглушкой (интерфейс `SmsSender`
готов под USB-модем Quectel EC200U), но HTTP-сервер, авторизация и
эндпоинты работают полностью.

### 🧪 Тест API-эндпоинта
Найдите сетевой адрес вашего устройства и протестируйте API. Пример ниже.

```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/' \
    -H 'Content-Type: application/json' \
    -H 'Authorization: Bearer my-secret-api-key' \
    -d '{"number": "+1234567890", "text": "Hello from OpenSMS API!"}'
```

Ожидаемый успешный ответ: `200 {"stat":true}`.

### 🔌 Эндпоинты API

Легаси (синхронный) эндпоинт сохранён для совместимости:

| Метод | Путь | Авторизация | Описание |
|-------|------|-------------|----------|
| POST | `/sms/` | `Authorization: Bearer <ключ>` | Синхронная отправка SMS → `{"stat":true}` |
| POST | `/control/` | нет | Внутренний passthrough: echo тела запроса |
| GET | `/docs` | нет | Краткая страница документации API |

Расширенный асинхронный API сообщений (все — под Bearer-ключом):

| Метод | Путь | Описание |
|-------|------|----------|
| POST | `/sms/messages` | Создать сообщение в очередь (`202`). Поддерживает `clientRequestId` (идемпотентность) и `sendAt` (отложенная отправка, ISO-8601). Ответ — объект сообщения со статусом `queued`/`scheduled` |
| GET | `/sms/messages/{id}` | Одно сообщение и его статус: `scheduled`, `queued`, `sending`, `dispatched`, `delivered`, `failed`, `undelivered`, `cancelled` |
| GET | `/sms/messages?limit=&offset=&status=&number=&from=&to=` | Список сообщений с фильтрацией и пагинацией → `{"items":[...],"total":N}` |
| POST | `/sms/messages/batch` | Пакетное создание: `{"messages":[...]}` → `{"results":[...]}` с частичным успехом |
| POST | `/sms/messages/{id}/cancel` | Отменить запланированное (`scheduled`) сообщение; иначе `409` |
| POST | `/sms/messages/{id}/retry` | Повторить `failed`/`undelivered`/`cancelled` (новое сообщение с `retryOf`); иначе `409` |
| GET | `/sms/messages/{id}/events` | История переходов статуса (persisted): `[{status, at, detail}]` |
| POST | `/sms/validate` | Проверить номер/текст без отправки: нормализованный номер, кодировка GSM-7/UCS-2, число сегментов |
| GET | `/sms/stats?from=&to=` | Агрегированные счётчики по статусам и суммарно сегменты |
| GET | `/sms/channel` | Состояние канала: transport (`android`/`desktop`), ready, SIM/оператор/модель на Android |
| GET | `/sms/inbox?sender=&from=&to=&limit=&offset=` | Входящие SMS (list) |
| GET | `/sms/inbox/{id}` | Одно входящее SMS |
| POST | `/sms/webhooks` | Создать подписку: `{"url","events","secret","active"}` → `201` |
| GET | `/sms/webhooks` | Список подписок |
| DELETE | `/sms/webhooks/{id}` | Удалить подписку |
| POST | `/sms/webhooks/{id}/test` | Тестовый пинг подписке → `{"ok":bool,"status":...}` |
| GET | `/sms/templates` | Список шаблонов |
| POST | `/sms/templates` | Создать шаблон `{"text":"Код {{code}}"}` → `201` |
| GET | `/sms/templates/{id}` | Один шаблон |
| PUT | `/sms/templates/{id}` | Обновить шаблон |
| DELETE | `/sms/templates/{id}` | Удалить шаблон |

Создание сообщения из шаблона: `{"number": "...", "templateId": "tpl_...", "variables": {"code": "4821"}}`.
Прямой `text` имеет приоритет над шаблоном.

Delivery reports (Android): отправка tracked-путем с `PendingIntent`
sent/delivered → статусы `delivered`/`undelivered`/`failed`. Отчёты
приходят push-каналом `opensms/sms-events` и polling'ом как fallback
(окно ожидания 10 мин, затем сообщение остаётся в `dispatched`).

Webhooks: события `sms.scheduled|queued|sending|dispatched|delivered|undelivered|failed|cancelled`.
Тело — `{"event","timestamp","message","detail"}`, заголовок `X-OpenSMS-Event`;
при заданном `secret` — HMAC-SHA256 подпись в `X-OpenSMS-Signature: sha256=...`.
SSRF-защита: только http/https, private/loopback/link-local адреса
и hostnames, резолвящиеся в них, отклоняются (`400` при создании);
доставки повторяются до 3 раз с таймаутом 5 с.

Пример создания асинхронного сообщения:

```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/messages' \
    -H 'Content-Type: application/json' \
    -H 'Authorization: Bearer my-secret-api-key' \
    -d '{"clientRequestId":"order-1001","number":"+79991234567","text":"Ваш код: 4821"}'
# 202 {"id":"msg_...","status":"queued","segments":1,"encoding":"UCS-2",...}
```

Ошибки: `401 {"detail":"Invalid or expired API key"}` при неверном ключе,
`400 {"detail":"Invalid phone number"}` при номере вне формата E.164,
`409` при недопустимом переходе статуса (cancel/retry).

## 📚 Используемый стек технологий

### 🐦 Flutter (основной, каталог `flutter_app/`)
Работает на `Android`, `Linux`, `Windows`, `macOS`, `iOS` и `Web`.
- [Shelf](https://pub.dev/packages/shelf) — HTTP-сервер в Dart (вместо FastAPI), тот же контракт API.
- [flutter_foreground_task](https://pub.dev/packages/flutter_foreground_task) — Foreground Service на Android, чтобы сервер жил в фоне.
- Material 3 UI: экраны SMS / Настройки / Логи.
- SMS на Android — через `SmsManager` (MethodChannel `opensms/sms` → `MainActivity.kt`), на desktop — интерфейс `SmsSender` с заготовкой под модем.
- Хранение совместимо с Python-версией: `config/config.json` и `config/keys.json` (SHA-256 хэши ключей), логи в `logs/api_logs.json`.

### 🐍 Python (legacy, каталог `app/`)
Исходная версия на KivyMD/FastAPI, сохранена для справки и сравнения.
- [FastAPI](https://github.com/fastapi/fastapi) для API-слоя.
- [KivyMD](https://github.com/kivymd/kivymd) и несколько компонентов [Kivy](https://github.com/kivy) для интерфейса и сборки приложения.
- SMS через [pyjnius](https://github.com/kivy/pyjnius) на `Android`.

### 📋 Будущие планы

1. Реализовать отправку SMS на ПК через USB-платы разработки на базе [Quectel EC200U](https://www.quectel.com/product/lte-ec200u-series/) (AT-команды), интерфейс `SmsSender` уже готов.


## 💌 Контактная информация
- Разработчик и автор: [Somnath Das](https://cv.daslearning.in/)
- [Связаться с нами](https://daslearning.in/contact/)

-----

## 🧩 Building your app from code

### 🐦 Build Flutter App (рекомендуется)
Требуется [Flutter SDK](https://docs.flutter.dev/get-started/install) (3.38+). Для Android-сборки также нужен Android SDK.

```bash
git clone https://github.com/daslearning-org/OpenSMS.git
cd OpenSMS/flutter_app
flutter pub get
flutter analyze        # проверка кода
flutter test           # тесты (widget + dart test test/server_test.dart)
flutter run            # запуск
flutter build apk      # Android APK (release)
flutter build appbundle # Android AAB для Google Play
flutter build macos    # macOS (на Mac)
flutter build linux    # Linux (на Linux)
flutter build windows  # Windows (на Windows)
```

Или через готовый скрипт с выбором платформы (интерактивное меню или прямая команда):

```bash
./build_flutter.sh                 # меню выбора платформы
./build_flutter.sh macos           # собрать macOS (release)
./build_flutter.sh macos debug     # собрать macOS (debug)
./build_flutter.sh android-apk     # собрать Android APK
./build_flutter.sh android-aab     # собрать Android App Bundle
./build_flutter.sh ios             # собрать iOS (нужен macOS + Xcode)
./build_flutter.sh web             # собрать веб-версию
./build_flutter.sh all             # собрать все платформы по очереди
./build_flutter.sh analyze         # flutter analyze
./build_flutter.sh test            # flutter test
./build_flutter.sh clean           # flutter clean + pub get
./build_flutter.sh help
```

Артефакты собираются в `flutter_app/build/` (например, `build/app/outputs/flutter-apk/app-release.apk`).

### 📱 Build Android App (Python legacy, через buildozer)
Рекомендуется Linux-среда для разработки приложения. Если вы на Windows, вы можете использовать `WSL` или любую виртуальную машину.
Или готовой обёрткой: `./build.sh` (интерактивное меню) / `./build.sh android-debug`.

```bash
# добавить репозиторий Python (опционально: если нужны другие версии)
sudo add-apt-repository ppa:deadsnakes/ppa
sudo apt update

# установить все зависимости.
sudo apt install -y ant autoconf automake ccache cmake g++ gcc lbzip2 libffi-dev libltdl-dev libtool libssl-dev make openjdk-17-jdk patch patchelf pkg-config unzip wget zip git python3 python3-venv python3-dev libcairo2-dev pkg-config libjpeg-dev zlib1g-dev

# optionally you may check the java installation with below commands
java -version
javac -version

# install python modules
git clone https://github.com/daslearning-org/OpenSMS.git
cd OpenSMS/app
python3 -m venv .env # create python virtual environment
source .env/bin/activate
pip install -r req_android.txt

# build the android apk
buildozer android debug # this may take a good amount of time for the first time & will generate the apk in the bin directory
```

-----

### Зависимости Linux для сборки (Python legacy)
```bash
sudo apt install libcairo2-dev pkg-config python3-dev
sudo apt-get install libjpeg-dev zlib1g-dev
```
