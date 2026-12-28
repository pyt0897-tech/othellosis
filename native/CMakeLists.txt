# OTHELLOSIS — Native CMake Bridge for Othello Sensei (Android)
# Copyright 2026 OTHELLOSIS Project
# Links against upstream borassi/othello-sensei (Apache License 2.0)
#
# Target ABI utama: arm64-v8a (Android 13-15, RAM 6-8 GB).
# Jangan gunakan -march=native agar binary tetap kompatibel lintas perangkat.

cmake_minimum_required(VERSION 3.18.1)
project("othellosis_jni" CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Lokasi source engine Othello Sensei (di-clone oleh scripts/setup_sensei_source.sh)
set(SENSEI_ENGINE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/othello-sensei/engine" CACHE PATH "Path to othello-sensei/engine")

if(NOT EXISTS "${SENSEI_ENGINE_DIR}/CMakeLists.txt")
    message(FATAL_ERROR
        "Source Othello Sensei tidak ditemukan di: ${SENSEI_ENGINE_DIR}\n"
        "Jalankan dulu: bash scripts/setup_sensei_source.sh"
    )
endif()

# Pastikan variabel ANDROID aktif untuk engine/CMakeLists.txt dan engine/utils/constants.h
if(CMAKE_SYSTEM_NAME STREQUAL "Android")
    set(ANDROID TRUE)
    add_compile_definitions(ANDROID=1)
endif()

# Flag Release yang aman untuk perangkat Android universal (tanpa -march=native / -mbmi2)
# Upstream engine/CMakeLists.txt sudah menyertakan -O3 -ffast-math -DNDEBUG -funroll-loops -fomit-frame-pointer.
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} -O3 -DNDEBUG")

# Muat proyek engine Othello Sensei -> menghasilkan shared library target "ui" (libui.so)
# Catatan: Upstream engine/CMakeLists.txt menetapkan ENABLE_GOOGLETEST=TRUE secara paksa.
# Saat Gradle membangun hanya target "othellosis_jni" (yang bergantung pada "ui"),
# target unit test GoogleTest TIDAK ikut dikompilasi maupun dimasukkan ke APK.
add_subdirectory("${SENSEI_ENGINE_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/sensei_engine_build")

# Pustaka jembatan JNI OTHELLOSIS
add_library(
    othellosis_jni
    SHARED
    othellosis_jni.cpp
)

target_include_directories(
    othellosis_jni
    PRIVATE
    "${SENSEI_ENGINE_DIR}/main"
    "${SENSEI_ENGINE_DIR}/utils"
)

find_library(LOG_LIB log)
find_library(ANDROID_LIB android)

target_link_libraries(
    othellosis_jni
    PRIVATE
    ui
    ${LOG_LIB}
    ${ANDROID_LIB}
)

# Wajib untuk kompatibilitas 16 KB page size pada Android 15 (selaras dengan engine/main/CMakeLists.txt)
if(CMAKE_SYSTEM_NAME STREQUAL "Android")
    target_link_options(othellosis_jni PRIVATE "-Wl,-z,max-page-size=16384")
endif()
