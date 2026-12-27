#pragma once

#include <opencv2/core.hpp>

enum class EnhanceMode : int {
    kOriginal = 0,
    kMagicColor = 1,
    kGrayscale = 2,
    kBlackAndWhite = 3,
    kCleanDocument = 4,
};

// src/dst both CV_8UC4 RGBA (Android Bitmap.Config.ARGB_8888's actual
// in-memory byte order — despite the name, it's R,G,B,A), same size. dst is
// scratch, must not alias src's backing storage (the JNI bridge copies the
// result back into the locked Bitmap buffer itself once this returns).
bool applyEnhance(const cv::Mat& srcRgba, cv::Mat& dstRgba, EnhanceMode mode);
