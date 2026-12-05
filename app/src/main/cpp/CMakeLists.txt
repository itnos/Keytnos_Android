# Нативные библиотеки клавиатуры (arm64-v8a, STL c++_shared - общая на обе):
#   swipe/ - движок свайпа FUTO Swipe + словарь MappedTrie + мост JNI -> libkeytnos_swipe.so
#   voice/ - распознавание речи tinyasr + мост JNI -> libkeytnos_voice.so
# Сторонние исходники и собранные библиотеки - в ThirdParty/ репозитория (скрипты fetch.sh и сборки).
# Пока ExecuTorch или tinyasr не собраны, подпапки собирают мост без них, и движок отвечает «не собран».
cmake_minimum_required(VERSION 3.22.1)
project(keytnos LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Корень репозитория Keytnos_Android (ThirdParty/ лежит там).
get_filename_component(KEYTNOS_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)

add_subdirectory(swipe)
add_subdirectory(voice)
