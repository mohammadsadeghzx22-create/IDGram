cmake_minimum_required(VERSION 3.18)
project(IDGramTDLib LANGUAGES C CXX)

if (NOT DEFINED TDLIB_SOURCE_DIR)
    message(FATAL_ERROR "TDLIB_SOURCE_DIR must point to the checked-out TDLib source tree")
endif()

set(TD_ENABLE_JNI ON CACHE BOOL "Build TDLib JNI-compatible API" FORCE)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_subdirectory("${TDLIB_SOURCE_DIR}" "${CMAKE_BINARY_DIR}/tdlib")

add_library(tdjni SHARED "${TDLIB_SOURCE_DIR}/example/java/td_jni.cpp")
target_compile_definitions(tdjni PRIVATE PACKAGE_NAME="org/drinkless/tdlib")
target_link_libraries(tdjni PRIVATE Td::TdStatic)
set_target_properties(tdjni PROPERTIES OUTPUT_NAME "tdjni")
