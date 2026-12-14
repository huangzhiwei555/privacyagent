cmake_minimum_required(VERSION 3.14)
project("privacy-agent-native" C CXX)

# llama.cpp 作为子项目，关闭不需要的组件
set(LLAMA_BUILD_COMMON  OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER  OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS   OFF CACHE BOOL "" FORCE)

# Android 不需要 Vulkan（可选开启）
# set(GGML_VULKAN ON CACHE BOOL "" FORCE)

add_subdirectory(llama_cpp)

# JNI 桥接库
add_library(llama-jni SHARED native-lib.cpp)

target_include_directories(llama-jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/llama_cpp/include
    ${CMAKE_CURRENT_SOURCE_DIR}/llama_cpp/common
    ${CMAKE_CURRENT_SOURCE_DIR}/llama_cpp/ggml/include
)

target_link_libraries(llama-jni
    llama
    ggml
    android
    log
)
