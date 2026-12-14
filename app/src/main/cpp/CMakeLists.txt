cmake_minimum_required(VERSION 3.18.1)
project("vcam_audio")

find_package(shadowhook REQUIRED CONFIG)

add_library(vcam_audio SHARED native_audio_hook.cpp)

target_link_libraries(
    vcam_audio
    shadowhook::shadowhook
    log
    dl
)
