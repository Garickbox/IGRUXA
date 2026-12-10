cmake_minimum_required(VERSION 3.22.1)
project(igruxa_upscale LANGUAGES CXX)

add_library(igruxa_upscale SHARED igruxa_upscale.cpp)

target_compile_features(igruxa_upscale PRIVATE cxx_std_17)
target_compile_options(igruxa_upscale PRIVATE -O3 -fvisibility=default)

find_library(log-lib log)
find_library(gles3-lib GLESv3)
find_library(egl-lib EGL)
find_library(android-lib android)
target_link_libraries(igruxa_upscale PRIVATE ${log-lib} ${gles3-lib} ${egl-lib} ${android-lib} dl)
