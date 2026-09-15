# The one CMake project behind every pizco llama.cpp binding: the macOS JNI library the `jvm`
# target loads from its resources, the Android arm64-v8a JNI library AGP builds through
# externalNativeBuild, and the Apple static libraries `PizcoLlama` links.
#
# Where llama.cpp comes from depends on which of those is being built.
#
# * JNI (macOS, Android): from source, fetched at the pinned tag with a URL hash (R-150,
#   pizco-model-llama/pinned.properties). The first configure in a clean build directory downloads
#   ~30 MB and then compiles llama.cpp and ggml from source; that is the cost recorded in R-158.
# * Apple (`-DPIZCO_LLAMA_FRAMEWORK=<slice>/llama.framework`): from the upstream b10978 XCFramework
#   the Swift package already consumes as a `binaryTarget`. Building llama.cpp a second time from
#   source for the same slices would produce a second, differently configured engine inside one
#   process; the shim is the only thing compiled here, and the SwiftPM link resolves its `llama_*`
#   references against that framework.
cmake_minimum_required(VERSION 3.22)

project(pizco_llama C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# When set, the Apple path above: only the shim is built, against this framework's headers.
set(PIZCO_LLAMA_FRAMEWORK "" CACHE PATH "A prebuilt llama.framework slice; empty builds from source")

set(PIZCO_LLAMA_TAG "b10978" CACHE STRING "llama.cpp tag, pinned by pinned.properties")
set(PIZCO_LLAMA_SHA256
    "ec6b00291d17b9f2041def9d6234f452ab4e5ce6ddd1bda8cdbbab288dd9f674"
    CACHE STRING "SHA-256 of the llama.cpp source tarball, pinned by pinned.properties")

if(PIZCO_LLAMA_FRAMEWORK)
  if(NOT EXISTS "${PIZCO_LLAMA_FRAMEWORK}/Headers/llama.h")
    message(FATAL_ERROR "PIZCO_LLAMA_FRAMEWORK=${PIZCO_LLAMA_FRAMEWORK} has no Headers/llama.h")
  endif()
  # A static library archives objects and links nothing, so the framework is needed for its headers
  # only; the `llama_*` and `ggml_*` references stay undefined until SwiftPM links the app against
  # the very same XCFramework.
  add_library(pizco_llama STATIC pizco_llama.c)
  target_include_directories(pizco_llama PUBLIC "${CMAKE_CURRENT_LIST_DIR}"
                             "${PIZCO_LLAMA_FRAMEWORK}/Headers")
  return()
endif()

set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON   OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL           OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS    OFF CACHE BOOL "" FORCE)

if(APPLE)
  set(GGML_METAL ON CACHE BOOL "" FORCE)
  # Embedded, so the shipped library carries its shaders and needs no sidecar file at runtime.
  set(GGML_METAL_EMBED_LIBRARY ON CACHE BOOL "" FORCE)
endif()
if(ANDROID)
  set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
endif()

include(FetchContent)
FetchContent_Declare(
  llama
  URL "https://github.com/ggml-org/llama.cpp/archive/refs/tags/${PIZCO_LLAMA_TAG}.tar.gz"
  URL_HASH "SHA256=${PIZCO_LLAMA_SHA256}"
  DOWNLOAD_EXTRACT_TIMESTAMP TRUE)
FetchContent_MakeAvailable(llama)

add_library(pizco_llama STATIC pizco_llama.c)
target_include_directories(pizco_llama PUBLIC "${CMAKE_CURRENT_LIST_DIR}")
target_link_libraries(pizco_llama PUBLIC llama)

# The JNI library: macOS for the `jvm` target, Android for the `android` target. Not built for the
# Apple device/simulator slices, which link pizco_llama directly from Swift.
if(ANDROID OR (APPLE AND CMAKE_SYSTEM_NAME STREQUAL "Darwin"))
  add_library(pizco_llama_jni SHARED jni.c)
  target_link_libraries(pizco_llama_jni PRIVATE pizco_llama)
  if(ANDROID)
    target_link_libraries(pizco_llama_jni PRIVATE log)
    # AGP strips what externalNativeBuild builds; this library is built outside it (R-159), so it
    # asks the linker directly. Unstripped it is ~53 MB, stripped ~5 MB.
    target_link_options(pizco_llama_jni PRIVATE "-s")
  else()
    # The JDK that runs Gradle supplies jni.h; a JNI library links no JVM symbols, so the headers
    # are all that is needed. find_package(JNI) is not used because it also demands AWT.
    if(NOT PIZCO_JNI_INCLUDE)
      message(FATAL_ERROR "PIZCO_JNI_INCLUDE must point at the JDK's include directory")
    endif()
    target_include_directories(pizco_llama_jni PRIVATE "${PIZCO_JNI_INCLUDE}"
                               "${PIZCO_JNI_INCLUDE}/darwin")
  endif()
endif()
