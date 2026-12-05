cmake_minimum_required(VERSION 3.22.1)
project(igruxa_upscale LANGUAGES CXX)

add_library(igruxa_upscale SHARED igruxa_upscale.cpp)

target_compile_features(igruxa_upscale PRIVATE cxx_std_17)
target_compile_options(igruxa_upscale PRIVATE -O3 -ffast-math -fvisibility=default)

find_library(log-lib log)
target_link_libraries(igruxa_upscale PRIVATE ${log-lib} dl pthread)
