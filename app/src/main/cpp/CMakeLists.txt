cmake_minimum_required(VERSION 3.22.1)
project(mcamera)

add_library(mcamera SHARED native_image_processor.cpp)

find_library(android-lib android)
find_library(jnigraphics-lib jnigraphics)
find_library(log-lib log)

target_link_libraries(mcamera
    ${android-lib}
    ${jnigraphics-lib}
    ${log-lib}
)
