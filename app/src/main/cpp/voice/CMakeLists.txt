# Голос: tinyasr (ThirdParty/TinyASR, собирает fetch.sh) и мост JNI -> libkeytnos_voice.so.
# Пока библиотеки нет, мост собирается без неё, и движок отвечает «tinyasr не собран» (как canImport(CTinyASR) на iOS).
# fetch.sh переписывает ThirdParty/TinyASR/COMMIT: по нему CMake сам перечитывает этот файл и находит библиотеку.
set(TINYASR_DIR "${KEYTNOS_ROOT}/ThirdParty/TinyASR")
set(TINYASR_LIB "${TINYASR_DIR}/lib/${ANDROID_ABI}/libtinyasr.a")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${TINYASR_DIR}/COMMIT")

add_library(keytnos_voice SHARED voice_jni.cpp)
target_compile_options(keytnos_voice PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(keytnos_voice PRIVATE log)
# наружу - только функции JNI; сборщик выбрасывает из tinyasr неиспользуемое
target_link_options(keytnos_voice PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,--exclude-libs,ALL")

if(EXISTS "${TINYASR_LIB}")
    add_library(tinyasr STATIC IMPORTED)
    set_target_properties(tinyasr PROPERTIES IMPORTED_LOCATION "${TINYASR_LIB}")
    target_include_directories(keytnos_voice PRIVATE "${TINYASR_DIR}/include")
    target_compile_definitions(keytnos_voice PRIVATE KEYTNOS_HAS_TINYASR=1)
    # стандартная библиотека Rust на Android берёт dl и log
    target_link_libraries(keytnos_voice PRIVATE tinyasr dl m)
    message(STATUS "tinyasr: ${TINYASR_LIB}")
else()
    message(WARNING "tinyasr не собран (ThirdParty/TinyASR/fetch.sh): голосовой ввод ответит «tinyasr не собран»")
endif()
