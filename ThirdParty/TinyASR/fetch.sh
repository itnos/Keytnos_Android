#!/bin/bash
# Собирает библиотеку распознавания речи tinyasr (Rust, C API) для голосового ввода на Android (arm64-v8a).
# Исходники берутся из нашей копии github.com/itnos/tinyasr (форк github.com/dkaraush/tinyasr), если её нет - из
# исходного репозитория; коммит тот же, что у iOS-версии клавиатуры. Результат: lib/arm64-v8a/libtinyasr.a,
# include/tinyasr.h, LICENSE и COMMIT. Библиотека в git не лежит (.gitignore): после клонирования проекта запустить
# этот скрипт. Её линкует app/src/main/cpp/voice/CMakeLists.txt; без неё голос отвечает «tinyasr не собран».
# Лицензия tinyasr и её моделей GPL-3.0-or-later, как у движка FUTO Swipe: исходники клавиатуры открыты.
# Модели в сборку не входят: клавиатура качает их при первом включении голоса (voice/VoiceModel.kt) из релиза
# voice-model-<7 знаков COMMIT> репозитория Keytnos_iOS - там копия моделей с того же коммита. Формат файла модели
# привязан к версии библиотеки: COMMIT менять только вместе с VoiceModel.kt (и VoiceModel.swift на iOS) и новым
# релизом с моделями (форк itnos/tinyasr перед этим обновить кнопкой Sync fork на GitHub).
# Нужны git, сеть, Rust (brew install rustup; rustup default stable; цель aarch64-linux-android скрипт ставит сам)
# и NDK той же версии, что ndkVersion в app/build.gradle.kts (Android Studio → SDK Manager).
# Из репозитория берутся только исходники: папки models/ и web/ (около 380 МБ) не скачиваются.
# Запуск: ThirdParty/TinyASR/fetch.sh (из любой папки). После него Gradle сам пересоберёт мост (CMake следит за COMMIT).
set -euo pipefail
COMMIT=074a32767c4e9a1088355399156372b38ee09354
NDK_VERSION=29.0.13113456
API=26  # minSdk приложения
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
export PATH="/opt/homebrew/opt/rustup/bin:$HOME/.cargo/bin:$PATH"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] && [ -f "$ROOT/local.properties" ]; then
  SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties")"
fi
SDK="${SDK:-$HOME/Library/Android/sdk}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/$NDK_VERSION}"
case "$(uname -s)" in
  Darwin) HOST=darwin-x86_64 ;;
  Linux) HOST=linux-x86_64 ;;
  *) echo "неизвестная система: $(uname -s)" >&2; exit 1 ;;
esac
BIN="$NDK/toolchains/llvm/prebuilt/$HOST/bin"
if [ ! -x "$BIN/aarch64-linux-android$API-clang" ]; then
  echo "нет NDK $NDK_VERSION: $NDK (поставить в Android Studio → SDK Manager → SDK Tools → NDK)" >&2
  exit 1
fi
rustup target add aarch64-linux-android >/dev/null

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
SRC="$TMP/tinyasr"
git init --quiet "$SRC"
# частичная загрузка: сначала только дерево коммита, содержимое файлов - лишь тех, что попали в рабочую копию
fetch() {
  git -C "$SRC" remote remove origin 2>/dev/null || true
  git -C "$SRC" remote add origin "$1"
  git -C "$SRC" fetch --quiet --depth 1 --filter=blob:none origin "$COMMIT"
}
fetch https://github.com/itnos/tinyasr.git || fetch https://github.com/dkaraush/tinyasr.git
git -C "$SRC" sparse-checkout set --no-cone '/*' '!/models/' '!/web/'
git -C "$SRC" checkout --quiet FETCH_HEAD

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/aarch64-linux-android$API-clang"
export CC_aarch64_linux_android="$BIN/aarch64-linux-android$API-clang"
export AR_aarch64_linux_android="$BIN/llvm-ar"
cargo build --quiet --manifest-path "$SRC/Cargo.toml" --release --lib --features c-api --target aarch64-linux-android
mkdir -p "$HERE/lib/arm64-v8a" "$HERE/include"
cp "$SRC/target/aarch64-linux-android/release/libtinyasr.a" "$HERE/lib/arm64-v8a/"
cp "$SRC/include/tinyasr.h" "$HERE/include/"
cp "$SRC/LICENSE" "$HERE/LICENSE"
echo "$COMMIT" > "$HERE/COMMIT"
echo "tinyasr $COMMIT:"; ls -la "$HERE"/lib/*/libtinyasr.a
