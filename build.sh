#!/bin/bash
# Скрипт для выбора вариантов запуска/сборки проекта OpenSMS.
# Поддерживает интерактивное меню и прямые команды.

set -u

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP="$ROOT/app"
VENV="$APP/.env"
REQ_ANDROID="$APP/req_android.txt"
REQ_DESKTOP="$APP/requirements.txt"

usage() {
    cat <<'EOF'
Доступные варианты:
  (без аргументов)  интерактивное меню выбора
  deps              установить зависимости в виртуальное окружение (Linux)
  run-linux         запустить приложение OpenSMS на Linux
  android-debug     собрать Android APK (buildozer android debug)
  android-release   собрать Android AAB (buildozer android release)
  help              показать эту справку

Примеры:
  ./build.sh
  ./build.sh run-linux
  ./build.sh android-debug -- android.debug_artifact=apk
  ./build.sh help
EOF
}

die() {
    echo "Ошибка: $1" >&2
    exit 1
}

info() {
    echo "==> $1"
}

# Проверить, что python3 доступен
check_python3() {
    command -v python3 >/dev/null 2>&1 || die "python3 не найден. Установите python3."
}

# Создать (или переиспользовать) виртуальное окружение
ensure_venv() {
    if [ ! -d "$VENV" ]; then
        info "Создание виртуального окружения: $VENV"
        python3 -m venv "$VENV" || die "Не удалось создать venv (нужен модуль venv)."
    fi
}

# Установить зависимости в venv
install_deps() {
    ensure_venv
    info "Установка зависимостей (req_android.txt + requirements.txt)"
    "$VENV/bin/pip" install -r "$REQ_ANDROID" -r "$REQ_DESKTOP" \
        || die "pip install завершился с ошибкой."
}

# Запустить приложение на Linux (используя venv, если он есть)
run_linux() {
    check_python3
    if [ -x "$VENV/bin/python" ]; then
        info "Запуск OpenSMS через venv..."
        (cd "$APP" && exec "$VENV/bin/python" main.py)
    else
        info "Запуск OpenSMS через системный python3..."
        (cd "$APP" && exec python3 main.py)
    fi
}

# Собрать Android-приложение через buildozer
# Использование: build_android <debug|release> [extra args...]
build_android() {
    local mode="$1"
    shift
    local cmd=()
    if [ "$mode" = "debug" ]; then
        cmd=(android debug)
    else
        cmd=(android release)
    fi
    # Проверка наличия Cython (требуется buildozer/Kivy)
    ensure_venv
    if ! "$VENV/bin/python" -c "import Cython" 2>/dev/null \
        || ! "$VENV/bin/cython" --version >/dev/null 2>&1; then
        info "Cython не найден, установка..."
        "$VENV/bin/pip" install Cython==0.29.36 || die "Не удалось установить Cython."
    fi
    info "Запуск buildozer: ${cmd[*]}"
    # Без VIRTUAL_ENV buildozer добавляет pip флаг --user, что внутри venv
    # приводит к ошибке "User site-packages are not visible in this virtualenv".
    export VIRTUAL_ENV="$VENV"
    # Указываем системный CA-бандл, т.к. Python из Framework не видит /etc/ssl/cert.pem
    if [ -f /etc/ssl/cert.pem ]; then
        export SSL_CERT_FILE=/etc/ssl/cert.pem
    fi
    if [ -x "$VENV/bin/buildozer" ]; then
        (cd "$APP" && export PATH="$VENV/bin:$PATH" && exec "$VENV/bin/buildozer" "${cmd[@]}" "$@")
    elif command -v buildozer >/dev/null 2>&1; then
        (cd "$APP" && export PATH="$VENV/bin:$PATH" && exec buildozer "${cmd[@]}" "$@")
    else
        die "buildozer не найден. Сначала выполните: ./build.sh deps"
    fi
}

# Интерактивное меню
menu() {
    echo "Выберите вариант:"
    echo "  1) Установить зависимости (Linux/venv)"
    echo "  2) Запустить приложение на Linux"
    echo "  3) Собрать Android APK (debug)"
    echo "  4) Собрать Android AAB (release)"
    echo "  0) Выход"
    read -r choice
    case "$choice" in
        1) install_deps ;;
        2) run_linux ;;
        3) build_android debug ;;
        4) build_android release ;;
        0) echo "Выход."; exit 0 ;;
        *) echo "Неизвестный вариант: $choice" ;;
    esac
}

case "${1:-menu}" in
    "") menu ;;
    "menu"|"--menu") menu ;;
    help|-h|--help) usage; exit 0 ;;
    deps|install) install_deps ;;
    run-linux|run|linux) run_linux ;;
    android-debug|debug|android_debug)
        check_python3
        if [ "${2:-}" = "--" ]; then shift 2; else shift; fi
        build_android debug "$@" ;;

    android-release|release|android_release)
        check_python3
        if [ "${2:-}" = "--" ]; then shift 2; else shift; fi
        build_android release "$@" ;;

    -*) usage; exit 0 ;;
    *) echo "Неизвестная команда: $1"; usage; exit 1 ;;
esac
