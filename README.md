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

### 🧪 Тест API-эндпоинта
Найдите сетевой адрес вашего устройства и протестируйте API. Пример ниже.

```bash
curl -i -X POST 'http://127.0.0.1:9292/sms/' \
    -H 'Content-Type: application/json' \
    -H 'Authorization: Bearer my-secret-api-key' \
    -d '{"number": "+1234567890", "text": "Hello from OpenSMS API!"}'
```

## 📚 Используемый стек технологий

### Стек Python
Работает на `Android` и будет перенесён на `Linux` и `Windows`.
- [FastAPI](https://github.com/fastapi/fastapi) для API-слоя.
- [KivyMD](https://github.com/kivymd/kivymd) и несколько компонентов [Kivy](https://github.com/kivy) для интерфейса и сборки приложения.
- SMS через [pyjnius](https://github.com/kivy/pyjnius) на `Android`.

### 📋 Будущие планы

1. Принести этот вариант SMS API на платформу ПК. Будем использовать USB-платы разработки на базе [Quectel EC200U](https://www.quectel.com/product/lte-ec200u-series/) для отправки SMS.


## 💌 Контактная информация
- Разработчик и автор: [Somnath Das](https://cv.daslearning.in/)
- [Связаться с нами](https://daslearning.in/contact/)

-----

## 🧩 Building your app from code

### 📱 Build Android App
Рекомендуется Linux-среда для разработки приложения. Если вы на Windows, вы можете использовать `WSL` или любую виртуальную машину.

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

### Зависимости Linux для сборки
```bash
sudo apt install libcairo2-dev pkg-config python3-dev
sudo apt-get install libjpeg-dev zlib1g-dev
```
