cmake_minimum_required(VERSION 3.22.1)
project(pbstitch_host LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(CORE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../src/main/cpp")
set(CORE_SOURCES
    "${CORE_DIR}/src/affine.cpp"
    "${CORE_DIR}/src/image.cpp"
    "${CORE_DIR}/src/frame_source.cpp"
    "${CORE_DIR}/src/features.cpp"
    "${CORE_DIR}/src/matching.cpp"
    "${CORE_DIR}/src/ransac.cpp"
    "${CORE_DIR}/src/align.cpp"
    "${CORE_DIR}/src/canvas.cpp"
    "${CORE_DIR}/src/composite.cpp"
    "${CORE_DIR}/src/stack_align.cpp"
    "${CORE_DIR}/src/astro_align.cpp"
    "${CORE_DIR}/src/astro_composite.cpp"
    "${CORE_DIR}/src/stack_fusion.cpp"
    "${CORE_DIR}/src/pipeline.cpp"
    "${CORE_DIR}/src/global.cpp"
)

add_library(pbstitch_core STATIC ${CORE_SOURCES})
target_include_directories(pbstitch_core PUBLIC
    "${CORE_DIR}/include"
    "${CORE_DIR}/src"
)
if (MSVC)
    target_compile_options(pbstitch_core PRIVATE /W3 /permissive- /utf-8)
else()
    target_compile_options(pbstitch_core PRIVATE -Wall -Wextra -O2)
endif()

enable_testing()
add_executable(pbstitch_tests tests/test_stitch.cpp)
target_link_libraries(pbstitch_tests PRIVATE pbstitch_core)
add_test(NAME pbstitch_tests COMMAND pbstitch_tests)
