cmake_minimum_required(VERSION 3.22.1)
project(pbstitch LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(PBSTITCH_SOURCES
    src/affine.cpp
    src/image.cpp
    src/frame_source.cpp
    src/features.cpp
    src/matching.cpp
    src/ransac.cpp
    src/align.cpp
    src/canvas.cpp
    src/composite.cpp
    src/stack_align.cpp
    src/astro_align.cpp
    src/astro_composite.cpp
    src/astro_session.cpp
    src/stack_fusion.cpp
    src/gpu_composite.cpp
    src/png_tiles.cpp
    src/pipeline.cpp
    src/global.cpp
    jni/stitch_jni.cpp
)

add_library(pbstitch SHARED ${PBSTITCH_SOURCES})

target_include_directories(pbstitch PRIVATE
    include
    src
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../common/native"
)

target_compile_options(pbstitch PRIVATE -O2 -Wall -Wextra)
target_link_options(pbstitch PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(pbstitch jnigraphics log EGL GLESv3 z)

set(PHOTO_JPEG_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../common/jpeg)
target_sources(pbstitch PRIVATE ${PHOTO_JPEG_DIR}/jpge.cpp)
target_include_directories(pbstitch PRIVATE ${PHOTO_JPEG_DIR})
include(opencv.cmake)
target_sources(pbstitch PRIVATE src/panorama.cpp)
