#!/bin/bash
# Собирает ExecuTorch для Android (arm64-v8a) из исходников - рантайм для модели-энкодера FUTO Swipe.
# Готовый AAR org.pytorch:executorch-android не годится: его libexecutorch.so отдаёт наружу только JNI,
# а движку FUTO нужен C++ API (Module, Tensor, пул потоков).
#
# Рецепт - как у самой FUTO (gitlab.futo.org/keyboard/swipe-library, Makefile и cmake/executorch.cmake
# на коммите 1b13f2c, том же, что в ThirdParty/FutoSwipe):
#   - ExecuTorch v1.2.0 (подмодуль third_party/executorch у FUTO), бэкенд XNNPACK, расширения Module,
#     Tensor, DataLoader, FlatTensor, NamedDataMap, пул потоков;
#   - только ядра, которые нужны модели: список ThirdParty/FutoSwipe/models/honorable_sturgeon/ops.txt;
#   - EXECUTORCH_OPTIMIZE_SIZE (-Os, без исключений и RTTI) и патч FUTO: XNNPACK-бэкенду исключения
#     возвращаются (в v1.2.0 его XNNWeightsCache.cpp ловит std::bad_alloc);
#   - генератору кода ядер нужен torchgen: он берётся из колеса torch 2.10.0 (только папка torchgen,
#     сам torch не ставится), как в Makefile FUTO.
# Отличия от FUTO: CMake 3.31.6 и Ninja из Android SDK (CMake 4 не принимает старый CMakeLists у flatcc),
# Android API 26 (minSdk приложения), журнал ExecuTorch (только ошибки) в logcat, сборка на Mac.
#
# Результат (в git не лежит, .gitignore): lib/arm64-v8a/*.a и заголовки lib/include/. Их подключает
# app/src/main/cpp/swipe/CMakeLists.txt; без них библиотека движка собирается заготовкой («не собран»).
# Исходники, venv и папка сборки - build/ (около 2 ГБ); после удачной сборки она удаляется, оставить: --keep.
#
# Запуск из любой папки: ThirdParty/ExecuTorch/build.sh [--keep]
# Нужны: git, сеть, python3 (3.10+), Android SDK с NDK 29.0.13113456 и CMake 3.31.6 (путь - sdk.dir
# в local.properties или ANDROID_HOME). Первая сборка на Mac M3 Max - около 10 минут.
set -euo pipefail

ET_VERSION=v1.2.0
ET_COMMIT=0b0e2c5cdd67c8b4396a46ea1d1aa72ffb0128d7
TORCH_VERSION=2.10.0
NDK_VERSION=29.0.13113456
CMAKE_VERSION=3.31.6
ABI=arm64-v8a
ANDROID_API=26

# Подмодули ExecuTorch, без которых он не собирается в этой конфигурации (остальные - тесты, другие бэкенды).
SUBMODULES=(
  backends/xnnpack/third-party/XNNPACK
  backends/xnnpack/third-party/FP16
  backends/xnnpack/third-party/FXdiv
  backends/xnnpack/third-party/cpuinfo
  backends/xnnpack/third-party/pthreadpool
  third-party/flatbuffers
  third-party/flatcc
  third-party/json
  third-party/gflags
)

KEEP=0
for arg in "$@"; do
  case "$arg" in
    --keep) KEEP=1 ;;
    *) echo "Неизвестный параметр: $arg (есть только --keep)" >&2; exit 2 ;;
  esac
done

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
BUILD="$HERE/build"
SRC="$BUILD/executorch"
OUT="$BUILD/cmake-out-$ABI"
STAGE="$BUILD/install-$ABI"
VENV="$BUILD/venv"
LIB="$HERE/lib/$ABI"
INCLUDE="$HERE/lib/include"
OPS_FILE="$ROOT/ThirdParty/FutoSwipe/models/honorable_sturgeon/ops.txt"

# Android SDK: ANDROID_HOME или sdk.dir из local.properties
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" && -f "$ROOT/local.properties" ]]; then
  SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | tail -1)"
fi
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/$NDK_VERSION}"
CMAKE="$SDK/cmake/$CMAKE_VERSION/bin/cmake"
NINJA="$SDK/cmake/$CMAKE_VERSION/bin/ninja"
for need in "$NDK/build/cmake/android.toolchain.cmake" "$CMAKE" "$NINJA" "$OPS_FILE"; do
  [[ -f "$need" ]] || { echo "Нет $need (Android SDK, NDK $NDK_VERSION, CMake $CMAKE_VERSION или FutoSwipe/fetch.sh)" >&2; exit 1; }
done
# XNNPACK качает KleidiAI вложенным запуском CMake с тем же генератором: ninja нужен и в PATH
export PATH="$(dirname "$NINJA"):$PATH"
JOBS="${JOBS:-$(sysctl -n hw.ncpu 2>/dev/null || nproc 2>/dev/null || echo 4)}"  # меньше ядер: JOBS=4 build.sh
started=$(date +%s)

# 1. Исходники ExecuTorch: только нужный коммит и нужные подмодули (--depth 1)
if [[ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null || true)" != "$ET_COMMIT" ]]; then
  echo "=== ExecuTorch $ET_VERSION: исходники"
  rm -rf "$SRC"
  mkdir -p "$BUILD"
  git init --quiet "$SRC"
  git -C "$SRC" fetch --quiet --depth 1 https://github.com/pytorch/executorch.git "$ET_COMMIT"
  git -C "$SRC" checkout --quiet FETCH_HEAD
fi
git -C "$SRC" submodule update --init --depth 1 --jobs 8 "${SUBMODULES[@]}"

# 2. Правки FUTO (Makefile, цель patch-et): исключения для XNNPACK-бэкенда и строка в flatcc,
# которую новые компиляторы не принимают (17 знаков с нулём в массиве из 16)
if ! grep -q 'target_compile_options(xnnpack_backend PRIVATE -fexceptions)' "$SRC/backends/xnnpack/CMakeLists.txt"; then
  git -C "$SRC" apply - <<'PATCH'
diff --git a/backends/xnnpack/CMakeLists.txt b/backends/xnnpack/CMakeLists.txt
--- a/backends/xnnpack/CMakeLists.txt
+++ b/backends/xnnpack/CMakeLists.txt
@@ -119,6 +119,7 @@ target_include_directories(
   PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/third-party/cpuinfo/include
 )
 target_compile_options(xnnpack_backend PUBLIC ${_common_compile_options})
+target_compile_options(xnnpack_backend PRIVATE -fexceptions)
 executorch_target_link_options_shared_lib(xnnpack_backend)

 executorch_move_interface_include_directories_to_build_time_only(XNNPACK)
PATCH
fi
perl -pi -e 's/static char hexdigits\[16\] = "0123456789ABCDEF";/static char hexdigits[17] = "0123456789ABCDEF";/' \
  "$SRC/third-party/flatcc/include/flatcc/portable/grisu3_print.h"
# Наше, для Mac: flatcc для самого Mac собирается с -Werror, а clang из Xcode 26 предупреждает
# в pprintint.h (-Wimplicit-int-conversion-on-negation) - предупреждения оставляем предупреждениями
perl -0pi -e 's/-DFLATCC_INSTALL=ON\n(?!\s*-DFLATCC_ALLOW_WERROR)/-DFLATCC_INSTALL=ON\n             -DFLATCC_ALLOW_WERROR=OFF\n/' \
  "$SRC/third-party/CMakeLists.txt"

# 3. venv для генератора кода ядер: pyyaml и torchgen из колеса torch (сам torch не ставится)
if [[ ! -x "$VENV/bin/python3" ]] || ! "$VENV/bin/python3" -c 'import torchgen, yaml' 2>/dev/null; then
  echo "=== venv: pyyaml и torchgen из torch $TORCH_VERSION"
  rm -rf "$VENV"
  python3 -m venv "$VENV"
  "$VENV/bin/python3" -m pip install --quiet --upgrade pip pyyaml typing_extensions
  # колесо для любой платформы годится: torchgen - чистый Python
  "$VENV/bin/python3" -m pip download --quiet --no-deps --only-binary=:all: \
    --platform macosx_11_0_arm64 --python-version 3.12 --implementation cp \
    "torch==$TORCH_VERSION" -d "$VENV/wheel"
  "$VENV/bin/python3" - "$VENV" <<'PY'
import glob, sys, sysconfig, zipfile
wheel = glob.glob(sys.argv[1] + "/wheel/torch-*.whl")[0]
target = sysconfig.get_path("purelib")
with zipfile.ZipFile(wheel) as z:
    for name in z.namelist():
        if name.startswith("torchgen/"):
            z.extract(name, target)
PY
  rm -rf "$VENV/wheel"
fi

# 4. Сборка
SELECTED_OPS="$(grep -v '^[[:space:]]*$' "$OPS_FILE" | sort -u | paste -sd, -)"
echo "=== ExecuTorch $ET_VERSION для $ABI, ядра: $SELECTED_OPS"
"$CMAKE" -S "$SRC" -B "$OUT" -G Ninja -DCMAKE_MAKE_PROGRAM="$NINJA" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="$STAGE" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM="android-$ANDROID_API" \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
  -DPYTHON_EXECUTABLE="$VENV/bin/python3" \
  -DEXECUTORCH_BUILD_XNNPACK=ON \
  -DEXECUTORCH_BUILD_EXTENSION_MODULE=ON \
  -DEXECUTORCH_BUILD_EXTENSION_TENSOR=ON \
  -DEXECUTORCH_BUILD_EXTENSION_DATA_LOADER=ON \
  -DEXECUTORCH_BUILD_EXTENSION_FLAT_TENSOR=ON \
  -DEXECUTORCH_BUILD_EXTENSION_NAMED_DATA_MAP=ON \
  -DEXECUTORCH_BUILD_KERNELS_QUANTIZED=OFF \
  -DEXECUTORCH_BUILD_VULKAN=OFF \
  -DEXECUTORCH_BUILD_MPS=OFF \
  -DEXECUTORCH_BUILD_COREML=OFF \
  -DEXECUTORCH_BUILD_QNN=OFF \
  -DEXECUTORCH_BUILD_SDK=OFF \
  -DEXECUTORCH_BUILD_TESTS=OFF \
  -DEXECUTORCH_BUILD_EXAMPLES=OFF \
  -DEXECUTORCH_BUILD_EXECUTOR_RUNNER=OFF \
  -DEXECUTORCH_OPTIMIZE_SIZE=ON \
  -DEXECUTORCH_PAL_DEFAULT=android \
  -DEXECUTORCH_ENABLE_LOGGING=ON \
  -DEXECUTORCH_LOG_LEVEL=Error \
  -DXNNPACK_BUILD_ALL_MICROKERNELS=OFF \
  -DXNNPACK_ENABLE_SPARSE=OFF \
  -DXNNPACK_BUILD_TESTS=OFF \
  -DXNNPACK_BUILD_BENCHMARKS=OFF \
  -DXNNPACK_ENABLE_ARM_SME=OFF \
  -DXNNPACK_ENABLE_ARM_SME2=OFF \
  -DEXECUTORCH_SELECT_OPS_LIST="$SELECTED_OPS"
"$CMAKE" --build "$OUT" -j"$JOBS"
rm -rf "$STAGE"
"$CMAKE" --install "$OUT" >/dev/null

# 5. Библиотеки и заголовки - те же, что подключает cmake/executorch.cmake FUTO
LIBS=(
  libexecutorch.a
  libexecutorch_core.a
  libexecutorch_selected_kernels.a
  backends/xnnpack/libxnnpack_backend.a
  extension/module/libextension_module_static.a
  extension/tensor/libextension_tensor.a
  extension/data_loader/libextension_data_loader.a
  extension/flat_tensor/libextension_flat_tensor.a
  extension/named_data_map/libextension_named_data_map.a
  extension/threadpool/libextension_threadpool.a
  kernels/portable/libportable_kernels.a
  backends/xnnpack/third-party/XNNPACK/libXNNPACK.a
  backends/xnnpack/third-party/XNNPACK/libxnnpack-microkernels-prod.a
  backends/xnnpack/third-party/pthreadpool/libpthreadpool.a
  backends/xnnpack/third-party/cpuinfo/libcpuinfo.a
)
rm -rf "$LIB" "$INCLUDE"
mkdir -p "$LIB"
for lib in "${LIBS[@]}"; do
  cp "$OUT/$lib" "$LIB/"
done
# KleidiAI (ускоренные ядра Arm для XNNPACK) скачивает сама сборка XNNPACK, путь у неё свой
kleidi="$(find "$OUT" -name 'libkleidiai.a' | head -1)"
[[ -n "$kleidi" ]] && cp "$kleidi" "$LIB/"
cp -R "$STAGE/include" "$INCLUDE"
# Заголовки, которые install ExecuTorch не кладёт, а зовут исходники FUTO (module.h -> data_loader и т.п.)
for dir in extension/module extension/tensor extension/threadpool extension/data_loader extension/flat_tensor \
           extension/named_data_map extension/memory_allocator; do
  (cd "$SRC" && find "$dir" -name '*.h' -exec sh -c 'mkdir -p "$0/executorch/$(dirname "$1")" && cp "$1" "$0/executorch/$1"' "$INCLUDE" {} \;)
done
cp "$SRC/LICENSE" "$HERE/lib/LICENSE"
echo "$ET_COMMIT" > "$HERE/lib/COMMIT"

elapsed=$(( $(date +%s) - started ))
echo "=== Готово за $((elapsed / 60)) мин $((elapsed % 60)) с: $(du -sh "$LIB" | cut -f1) библиотек, $(du -sh "$INCLUDE" | cut -f1) заголовков"
ls -la "$LIB"
if [[ "$KEEP" == 0 ]]; then
  rm -rf "$BUILD"
  echo "Папка сборки удалена (оставить: --keep)"
fi
