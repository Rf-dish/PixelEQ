cmake_minimum_required(VERSION 3.22.1)
project(pixeleq_dsp LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(ANDROID)
    add_library(pixeleq_dsp SHARED pixeleq_dsp.cpp pixeleq_jni.cpp)
    find_library(log-lib log)
    target_link_libraries(pixeleq_dsp ${log-lib})
else()
    # Linux/Windows: core saja, tanpa JNI
    add_library(pixeleq_dsp STATIC pixeleq_dsp.cpp)
    target_include_directories(pixeleq_dsp PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
endif()
