cmake_minimum_required(VERSION 3.22.1)
project(photobridge_gpu LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
add_library(photobridge_gpu SHARED gpu_jni.cpp gpu_resources.cpp gpu_kernels.cpp gpu_skin_mask.cpp gpu_mask_cache.cpp gpu_pipeline.cpp gpu_details.cpp gpu_skin.cpp gpu_wrinkle.cpp gpu_blemish.cpp gpu_pixels.cpp gpu_digest.cpp gpu_worker.cpp gpu_java_worker.cpp)
target_include_directories(photobridge_gpu PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../pb-engine-color/src/main/cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../common/native")
set_source_files_properties(gpu_jni.cpp gpu_kernels.cpp gpu_skin_mask.cpp gpu_pipeline.cpp gpu_details.cpp gpu_skin.cpp gpu_wrinkle.cpp gpu_blemish.cpp PROPERTIES COMPILE_OPTIONS "-ffp-contract=off")
target_compile_options(photobridge_gpu PRIVATE -O2 -Wall -Wextra -Werror)
target_link_options(photobridge_gpu PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(photobridge_gpu PRIVATE EGL GLESv3 jnigraphics android log)
