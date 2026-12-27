#pragma once

#include <opencv2/core.hpp>

// Perspective-warps the quadrilateral region defined by srcCorners (TL, TR,
// BR, BL — in that order, in src's pixel space) so it exactly fills dst.
//
// dst must already be allocated at the target output size (Quad.outputSize()
// — computed on the Kotlin side since it's pure geometry, no OpenCV needed
// for it).
//
// No JNI awareness on purpose: reusable as-is when a later batch adds the
// enhance pipeline (illumination normalize, CLAHE, Sauvola) downstream of
// this same warp step.
bool warpDocument(const cv::Mat& src, const cv::Point2f srcCorners[4], cv::Mat& dst);
