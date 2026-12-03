cmake_minimum_required(VERSION 3.22.1)
project(nexora_runtime LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

find_package(game-activity REQUIRED CONFIG)

add_library(
    nexora_runtime
    SHARED
    runtime_host.cpp
)

target_compile_options(
    nexora_runtime
    PRIVATE
    -Wall
    -Wextra
    -Wno-unused-parameter
)

target_link_options(
    nexora_runtime
    PRIVATE
    "-Wl,-z,max-page-size=16384"
    # Preserve GameActivity's JNI entry point when the linker removes unused sections.
    "-Wl,-u,Java_com_google_androidgamesdk_GameActivity_initializeNativeCode"
)

target_link_libraries(
    nexora_runtime
    PRIVATE
    android
    log
    dl
    game-activity::game-activity_static
)

# This self-owned probe verifies Android's documented APK-FD + ZIP-offset
# loading path. It is debug-only and is never shipped in release variants.
if(CMAKE_BUILD_TYPE STREQUAL "Debug")
    target_sources(nexora_runtime PRIVATE apk_library_loader_probe.cpp)

    add_library(nexora_apk_loader_probe_dep SHARED apk_loader_probe_dep.cpp)
    target_link_options(nexora_apk_loader_probe_dep PRIVATE "-Wl,-z,max-page-size=16384")

    add_library(nexora_apk_loader_probe SHARED apk_loader_probe.cpp)
    target_link_options(nexora_apk_loader_probe PRIVATE "-Wl,-z,max-page-size=16384")
    target_link_libraries(nexora_apk_loader_probe PRIVATE nexora_apk_loader_probe_dep)
endif()
