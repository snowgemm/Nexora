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
    game-activity::game-activity_static
)
