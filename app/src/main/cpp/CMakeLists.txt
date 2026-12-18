cmake_minimum_required(VERSION 3.22.1)
project(fourthward_xr LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
find_package(OpenXR REQUIRED CONFIG)
add_library(native_app_glue STATIC ${ANDROID_NDK}/sources/android/native_app_glue/android_native_app_glue.c)
target_include_directories(native_app_glue PUBLIC ${ANDROID_NDK}/sources/android/native_app_glue)
add_library(fourthward_xr SHARED openxr_main.cpp)
target_compile_definitions(fourthward_xr PRIVATE XR_USE_PLATFORM_ANDROID XR_USE_GRAPHICS_API_OPENGL_ES)
target_compile_options(fourthward_xr PRIVATE
    -Wall -Wextra -Wno-missing-field-initializers
    # Keep debug symbols while running the native frame loop at normal optimization.
    $<$<CONFIG:Debug>:-O2>)
target_link_libraries(fourthward_xr PRIVATE OpenXR::openxr_loader native_app_glue android log EGL GLESv3 jnigraphics)
target_link_options(fourthward_xr PRIVATE -Wl,-u,ANativeActivity_onCreate)

if(SIXTH_FACE_XR OR LI4WEI_MATERIAL_REVIEW)
    target_include_directories(fourthward_xr PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${CMAKE_CURRENT_SOURCE_DIR}/../../../../spatial-film/renderer)
    if(SIXTH_FACE_XR)
        target_compile_definitions(fourthward_xr PRIVATE SIXTH_FACE_XR=1)
        if(SIXTH_INK)
            target_compile_definitions(fourthward_xr PRIVATE SIXTH_INK=1)
        endif()
    else()
        target_compile_definitions(fourthward_xr PRIVATE LI4WEI_MATERIAL_REVIEW=1)
    endif()
endif()

# Only the standalone annotation app is built with access to scene geometry.
if(LI4WEI_AREA_RECORDER)
    target_include_directories(fourthward_xr PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../../../area-recorder/src/main/cpp)
    target_compile_definitions(fourthward_xr PRIVATE LI4WEI_ROOM_SCAN=1)
endif()

if(LI4WEI_CAPTURE)
    target_compile_definitions(fourthward_xr PRIVATE LI4WEI_CAPTURE=1)
endif()
