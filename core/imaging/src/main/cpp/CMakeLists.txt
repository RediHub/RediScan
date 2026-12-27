cmake_minimum_required(VERSION 3.22.1)
project(rediscan_imaging LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# core+imgproc (+geometry, features, calib, imgcodecs) — no OpenCV Java bindings.
# Pixels cross the JNI boundary as a locked Android Bitmap buffer wrapped
# zero-copy into a cv::Mat. `imgcodecs` is linked specifically for `cv::imencode(".jpg", ...)`.
#
# `geometry` is the OpenCV 5 module split out of OpenCV 4's imgproc/calib3d
# (`getPerspectiveTransform` lives there now, `warpPerspective` stays in imgproc).
#
# PATHS+NO_DEFAULT_PATH does not work with OpenCV's generated Config module —
# OpenCVConfig.cmake's own ABI-dispatch include() only runs correctly when
# discovered via OpenCV_DIR.
#
# features + calib are linked for ORB/BFMatcher/findHomography (Auto Capture
# same-page duplicate check in jni_bridge.cpp's computeOrbInlierCount).
set(OpenCV_DIR "${OpenCV_ANDROID_SDK}/sdk/native/jni")
find_package(OpenCV REQUIRED COMPONENTS core imgproc geometry features calib imgcodecs)

add_library(rediscan_imaging SHARED
    jni_bridge.cpp
    warp.cpp
    gpu_warp.cpp
    frame_fusion.cpp
    yuv_frame.cpp
    sharpness.cpp
    enhance.cpp
)

target_include_directories(rediscan_imaging PRIVATE
    ${OpenCV_INCLUDE_DIRS}
)

target_compile_options(rediscan_imaging PRIVATE
    -O3
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -ffunction-sections
    -fdata-sections
)

target_link_libraries(rediscan_imaging PRIVATE
    ${OpenCV_LIBS}
    android
    log
    jnigraphics
    $<$<BOOL:${ANDROID}>:EGL>
    $<$<BOOL:${ANDROID}>:GLESv3>
)

# NDK r27 (pinned) doesn't 16KB-page-align by default (r28+ does) — Google
# Play requires it since Nov 2025.
target_link_options(rediscan_imaging PRIVATE
    "-Wl,--exclude-libs,ALL"
    "-Wl,--gc-sections"
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
