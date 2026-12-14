#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT_DIR"

BUILD_TYPE="debug"
INSTALL_APK=false

usage() {
  cat <<'EOF'
Использование: ./build.sh [debug|release] [--install]

Опции:
  debug        Собрать debug APK (по умолчанию)
  release      Собрать release APK
  --install    Установить собранный APK на подключённый по ADB телефон
  -h, --help   Показать эту справку
EOF
}

for arg in "$@"; do
  case "$arg" in
    debug)
      BUILD_TYPE="debug"
      ;;
    release)
      BUILD_TYPE="release"
      ;;
    --install|-i)
      INSTALL_APK=true
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Неизвестный аргумент: $arg" >&2
      usage >&2
      exit 1
      ;;
  esac
done

if [[ -x "./gradlew" ]]; then
  GRADLE_CMD="./gradlew"
elif [[ -f "./gradlew" ]]; then
  chmod +x "./gradlew"
  GRADLE_CMD="./gradlew"
elif command -v gradle >/dev/null 2>&1; then
  GRADLE_CMD="gradle"
else
  echo "Ошибка: не найден ./gradlew или системный gradle." >&2
  exit 1
fi

if [[ ! -f "debug.keystore" && -f "debug.keystore.base64" ]]; then
  echo "Восстановление debug.keystore из debug.keystore.base64..."
  if base64 --help 2>&1 | grep -q -- "-d"; then
    base64 -d debug.keystore.base64 > debug.keystore
  else
    base64 --decode debug.keystore.base64 > debug.keystore
  fi
fi

if [[ "$BUILD_TYPE" == "release" ]]; then
  GRADLE_TASK=":app:assembleRelease"
  APK_SRC="app/build/outputs/apk/release/app-release.apk"
  APK_ALT_SRC="app/build/outputs/apk/release/app-release-unsigned.apk"
else
  GRADLE_TASK=":app:assembleDebug"
  APK_SRC="app/build/outputs/apk/debug/app-debug.apk"
  APK_ALT_SRC=""
fi

echo "Сборка OpenSMS ($BUILD_TYPE APK)..."
"$GRADLE_CMD" "$GRADLE_TASK"

if [[ ! -f "$APK_SRC" && -n "$APK_ALT_SRC" && -f "$APK_ALT_SRC" ]]; then
  APK_SRC="$APK_ALT_SRC"
fi

if [[ ! -f "$APK_SRC" ]]; then
  echo "Ошибка: APK файл не найден по ожидаемому пути: $APK_SRC" >&2
  exit 1
fi

mkdir -p "$ROOT_DIR/dist"
APK_DEST="$ROOT_DIR/dist/OpenSMS-${BUILD_TYPE}.apk"
cp -f "$APK_SRC" "$APK_DEST"

APK_SIZE="$(du -h "$APK_DEST" | cut -f1)"
echo ""
echo "APK успешно собран!"
echo "  Файл: $APK_DEST ($APK_SIZE)"
echo "  Исходный путь Gradle: $ROOT_DIR/$APK_SRC"

if [[ "$INSTALL_APK" == true ]]; then
  if ! command -v adb >/dev/null 2>&1; then
    echo "Ошибка: утилита adb не найдена в PATH." >&2
    exit 1
  fi
  echo "Установка APK на устройство через adb..."
  adb install -r "$APK_DEST"
else
  echo ""
  echo "Для установки на телефон скопируйте $APK_DEST на устройство или выполните:"
  echo "  adb install -r \"$APK_DEST\""
fi
