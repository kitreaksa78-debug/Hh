cmake_minimum_required(VERSION 3.22.1)
project("phnompenh_native")

add_library(
    phnompenh_native
    SHARED
    phnompenh_native.cpp
)

target_compile_options(phnompenh_native PRIVATE -O3 -ffast-math)

find_library(log-lib log)
target_link_libraries(phnompenh_native ${log-lib})
