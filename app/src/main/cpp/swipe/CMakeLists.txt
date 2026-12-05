# Движок свайпа -> libkeytnos_swipe.so: FUTO Swipe (ThirdParty/FutoSwipe), ExecuTorch для модели-энкодера
# (ThirdParty/ExecuTorch, библиотеки собирает build.sh), словарь MappedTrie и мост JNI (NativeSwipe.kt).
# Пока ExecuTorch не собран, собирается только заготовка моста: NativeSwipe.available() = false, движок «не собран».
set(FUTO_DIR "${KEYTNOS_ROOT}/ThirdParty/FutoSwipe")
set(ET_DIR "${KEYTNOS_ROOT}/ThirdParty/ExecuTorch/lib")
set(ET_LIB_DIR "${ET_DIR}/${ANDROID_ABI}")

# build.sh пишет lib/COMMIT: по нему CMake сам перечитывает этот файл, когда библиотеки появились или сменились
if(EXISTS "${ET_DIR}/COMMIT")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${ET_DIR}/COMMIT")
else()
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${KEYTNOS_ROOT}/ThirdParty/ExecuTorch")
endif()

if(NOT EXISTS "${ET_LIB_DIR}/libexecutorch.a")
    message(WARNING "ExecuTorch не собран (ThirdParty/ExecuTorch/build.sh): свайп ответит «движок не собран»")
    add_library(keytnos_swipe SHARED swipe_jni.cpp)
    target_link_libraries(keytnos_swipe PRIVATE log)
    target_link_options(keytnos_swipe PRIVATE "-Wl,-z,max-page-size=16384")
    return()
endif()
message(STATUS "ExecuTorch: ${ET_LIB_DIR}")

file(GLOB FUTO_SOURCES CONFIGURE_DEPENDS "${FUTO_DIR}/src/*.cpp")
add_library(keytnos_swipe SHARED
    swipe_jni.cpp
    SwipeRecognizer.cpp
    MappedTrie.cpp
    TextFold.cpp
    ${FUTO_SOURCES}
)
target_include_directories(keytnos_swipe PRIVATE
    "${FUTO_DIR}/include"
    "${ET_DIR}/include"
    "${ET_DIR}/include/executorch/runtime/core/portable_type/c10"
)
target_compile_definitions(keytnos_swipe PRIVATE KEYTNOS_HAS_EXECUTORCH=1 C10_USING_CUSTOM_GENERATED_MACROS)
# -O3 и в отладочной сборке, как у FUTO и на iOS: иначе поиск слов медленнее и замеры нечестные.
# ExecuTorch собран без RTTI (EXECUTORCH_OPTIMIZE_SIZE) - движок тоже, иначе ссылки на typeinfo его классов.
target_compile_options(keytnos_swipe PRIVATE
    -O3 -DNDEBUG -fno-rtti -fvisibility=hidden -ffunction-sections -fdata-sections)
# предупреждения в исходниках FUTO - не наши, их не правим
set_source_files_properties(${FUTO_SOURCES} PROPERTIES COMPILE_OPTIONS "-w")

# Как cmake/executorch.cmake FUTO: рантайм, выбранные ядра и бэкенд XNNPACK целиком (они регистрируют
# себя при загрузке библиотеки, без --whole-archive сборщик их выбросит и модель не загрузится).
set(ET_WHOLE_ARCHIVE
    "${ET_LIB_DIR}/libexecutorch.a"
    "${ET_LIB_DIR}/libexecutorch_selected_kernels.a"
    "${ET_LIB_DIR}/libxnnpack_backend.a"
)
set(ET_LIBS
    "${ET_LIB_DIR}/libextension_module_static.a"
    "${ET_LIB_DIR}/libextension_tensor.a"
    "${ET_LIB_DIR}/libextension_data_loader.a"
    "${ET_LIB_DIR}/libextension_flat_tensor.a"
    "${ET_LIB_DIR}/libextension_named_data_map.a"
    "${ET_LIB_DIR}/libextension_threadpool.a"
    "${ET_LIB_DIR}/libexecutorch_core.a"
    "${ET_LIB_DIR}/libportable_kernels.a"
    "${ET_LIB_DIR}/libXNNPACK.a"
    "${ET_LIB_DIR}/libxnnpack-microkernels-prod.a"
    "${ET_LIB_DIR}/libpthreadpool.a"
    "${ET_LIB_DIR}/libcpuinfo.a"
)
if(EXISTS "${ET_LIB_DIR}/libkleidiai.a")
    list(APPEND ET_LIBS "${ET_LIB_DIR}/libkleidiai.a")
endif()
target_link_libraries(keytnos_swipe PRIVATE
    "-Wl,--whole-archive" ${ET_WHOLE_ARCHIVE} "-Wl,--no-whole-archive"
    ${ET_LIBS}
    log
)
# наружу - только функции JNI; сборщик выбрасывает неиспользуемое
target_link_options(keytnos_swipe PRIVATE
    "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,--exclude-libs,ALL")
