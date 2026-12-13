#!/bin/bash
# Скрипт сборки Flutter-проекта OpenSMS (flutter_app/).
# Поддерживает интерактивное меню и прямые команды.
#
# Использование:
#   ./build_flutter.sh                 интерактивное меню
#   ./build_flutter.sh macos           собрать macOS (release)
#   ./build_flutter.sh macos debug     собрать macOS (debug)
#   ./build_flutter.sh linux           собрать Linux (release)
#   ./build_flutter.sh windows         собрать Windows (release)
#   ./build_flutter.sh android-apk     собрать Android APK (release)
#   ./build_flutter.sh android-apk debug
#   ./build_flutter.sh android-aab     собрать Android App Bundle (release)
#   ./build_flutter.sh ios             собрать iOS (release, нужен macOS+Xcode)
#   ./build_flutter.sh web             собрать Web (release)
#   ./build_flutter.sh all             собрать всё доступное по очереди
#   ./build_flutter.sh analyze         flutter analyze
#   ./build_flutter.sh test            flutter test
#   ./build_flutter.sh clean           flutter clean + pub get
#   ./build_flutter.sh help

set -u

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP="$ROOT/flutter_app"

usage() {
    cat <<'EOF'
Доступные варианты:
  (без аргументов)  интерактивное меню выбора
  macos             собрать приложение для macOS
  linux             собрать приложение для Linux
  windows           собрать приложение для Windows
  android-apk       собрать Android APK
  android-aab       собрать Android App Bundle (AAB)
  ios               собрать приложение для iOS (нужен macOS + Xcode)
  web               собрать веб-версию
  all               собрать все платформы по очереди (не останавливаясь на ошибках)
  analyze           flutter analyze
  test              flutter test
  clean             flutter clean и повторный pub get
  help              показать эту справку

Режим сборки: по умолчанию release, второй аргумент "debug" — debug-сборка.
Примеры:
  ./build_flutter.sh
  ./build_flutter.sh macos
  ./build_flutter.sh android-apk debug
  ./build_flutter.sh help
EOF
}

die() {
    echo "Ошибка: $1" >&2
    exit 1
}

info() {
    echo "==> $1"
}

check_flutter() {
    command -v flutter >/dev/null 2>&1 || die "flutter не найден. Установите Flutter SDK и добавьте его в PATH."
    [ -d "$APP" ] || die "Каталог Flutter-проекта не найден: $APP"
    # Зеркальные env-переменные (FLUTTER_STORAGE_BASE_URL/PUB_HOSTED_URL на
    # *.flutter-io.cn) периодически недоступны (HTTP 522) и роняют загрузку
    # движка/артефактов Gradle. Форсим официальные CDN, если пользователь
    # явно не попросил оставить своё зеркало (OPENSMS_KEEP_FLUTTER_MIRRORS=1).
    if [ "${OPENSMS_KEEP_FLUTTER_MIRRORS:-}" != "1" ]; then
        export FLUTTER_STORAGE_BASE_URL="https://storage.googleapis.com"
        export PUB_HOSTED_URL="https://pub.dev"
    fi
}

ensure_pub_get() {
    info "flutter pub get"
    (cd "$APP" && flutter pub get) || die "flutter pub get завершился с ошибкой."
}

# Проверка, что платформа создана в проекте (flutter create --platforms=...)
check_platform_dir() {
    local dir="$1"
    local name="$2"
    if [ ! -d "$APP/$dir" ]; then
        die "Платформа $name не создана в проекте (нет каталога $APP/$dir). Создайте её: cd flutter_app && flutter create --platforms=$dir ."
    fi
}

# Режим из второго аргумента: release (по умолчанию) или debug
mode_args() {
    if [ "${1:-}" = "debug" ]; then
        echo "--debug"
    else
        echo "--release"
    fi
}

# Универсальный запуск flutter build <target> [--release|--debug]
# Использование: build_target <flutter-target> <dir> <имя> <mode>
build_target() {
    local target="$1"
    local dir="$2"
    local name="$3"
    local mode="$4"
    check_platform_dir "$dir" "$name"
    local mode_flag
    mode_flag=$(mode_args "$mode")
    info "Сборка $name ($mode_flag): flutter build $target $mode_flag"
    (cd "$APP" && flutter build "$target" $mode_flag) \
        || die "Сборка $name завершилась с ошибкой."
    info "Готово: $name собран. Артефакты: $APP/build/"
}

build_all() {
    local mode="${1:-release}"
    local failed=""
    # Собираем всё, что есть в проекте; ошибки фиксируем в конце, не падаем сразу.
    for spec in "macos:macos:macOS" "linux:linux:Linux" "windows:windows:Windows" "apk:android:Android APK" "appbundle:android:Android AAB" "ios:ios:iOS" "web:web:Web"; do
        local target dir name
        target=$(echo "$spec" | cut -d: -f1)
        dir=$(echo "$spec" | cut -d: -f2)
        name=$(echo "$spec" | cut -d: -f3)
        if [ ! -d "$APP/$dir" ]; then
            echo "Пропуск $name: платформа не создана."
            continue
        fi
        local mode_flag
        mode_flag=$(mode_args "$mode")
        info "Сборка $name ($mode_flag)"
        if ! (cd "$APP" && flutter build "$target" $mode_flag); then
            echo "Ошибка сборки $name" >&2
            failed="$failed $name"
        fi
    done
    if [ -n "$failed" ]; then
        die "Не удалось собрать:$failed"
    fi
    info "Сборка всех платформ завершена."
}

do_clean() {
    info "flutter clean"
    (cd "$APP" && flutter clean) || die "flutter clean завершился с ошибкой."
    ensure_pub_get
    info "Очистка завершена."
}

do_analyze() {
    info "flutter analyze"
    (cd "$APP" && flutter analyze) || die "flutter analyze нашёл проблемы."
}

do_test() {
    info "flutter test"
    (cd "$APP" && flutter test) || die "flutter test завершился с ошибкой."
}

menu() {
    echo "Сборка OpenSMS (Flutter). Выберите платформу:"
    echo "  1) macOS"
    echo "  2) Linux"
    echo "  3) Windows"
    echo "  4) Android APK (release)"
    echo "  5) Android APK (debug)"
    echo "  6) Android App Bundle / AAB (release)"
    echo "  7) iOS"
    echo "  8) Web"
    echo "  9) Все платформы"
    echo " 10) Анализ кода (flutter analyze)"
    echo " 11) Тесты (flutter test)"
    echo " 12) Очистка (flutter clean)"
    echo "  0) Выход"
    read -r choice
    case "$choice" in
        1) build_target macos macos "macOS" release ;;
        2) build_target linux linux "Linux" release ;;
        3) build_target windows windows "Windows" release ;;
        4) build_target apk android "Android APK" release ;;
        5) build_target apk android "Android APK" debug ;;
        6) build_target appbundle android "Android AAB" release ;;
        7) build_target ios ios "iOS" release ;;
        8) build_target web web "Web" release ;;
        9) build_all release ;;
        10) do_analyze ;;
        11) do_test ;;
        12) do_clean ;;
        0) echo "Выход."; exit 0 ;;
        *) echo "Неизвестный вариант: $choice" ;;
    esac
}

# Точка входа
check_flutter

case "${1:-menu}" in
    ""|menu|--menu)
        ensure_pub_get
        menu
        ;;
    help|-h|--help)
        usage
        exit 0
        ;;
    macos|mac)
        ensure_pub_get
        build_target macos macos "macOS" "${2:-release}"
        ;;
    linux)
        ensure_pub_get
        build_target linux linux "Linux" "${2:-release}"
        ;;
    windows|win)
        ensure_pub_get
        build_target windows windows "Windows" "${2:-release}"
        ;;
    android-apk|apk|android)
        ensure_pub_get
        build_target apk android "Android APK" "${2:-release}"
        ;;
    android-aab|aab|appbundle)
        ensure_pub_get
        build_target appbundle android "Android AAB" "${2:-release}"
        ;;
    ios)
        ensure_pub_get
        build_target ios ios "iOS" "${2:-release}"
        ;;
    web)
        ensure_pub_get
        build_target web web "Web" "${2:-release}"
        ;;
    all)
        ensure_pub_get
        build_all "${2:-release}"
        ;;
    analyze)
        do_analyze
        ;;
    test)
        do_test
        ;;
    clean)
        do_clean
        ;;
    -*)
        usage
        exit 0
        ;;
    *)
        echo "Неизвестная команда: $1" >&2
        usage
        exit 1
        ;;
esac
