#pragma once

#include <opencv2/core.hpp>

// Variance-of-Laplacian over the quad interior only (mask-restricted via
// fillConvexPoly, so background outside the document doesn't dilute the
// score). `gray` is a full-resolution CV_8UC1 frame (same buffer detectQuad
// receives, via wrapYPlane); `corners` are TL,TR,BR,BL in `gray`'s own pixel
// space (post scale-back, pre-EMA — see quad_detect.cpp).
//
// This is a RAW, content-dependent number by design (SPEC.md §5's explicit
// trap: a sharp blank page scores near zero, a blurry newspaper scores high).
// Callers MUST gate on it relatively (rolling max), never against a fixed
// cutoff. Kept in its own file — mirrors warp.h/enhance.h — so it's
// independently unit-testable without the Canny/LSD/EMA pipeline in the loop.
double computeQuadVol(const cv::Mat& gray, const cv::Point2f corners[4]);
