#pragma once

#include <opencv2/core.hpp>
#include "yuv_colour.h"
#include <cstdint>
#include <vector>

/**
 * GLES 3.0 GPU EWA (Elliptical Weighted Average) Lanczos2 perspective page warper
 * in linear light with anti-ringing 2x2 neighborhood clamp.
 */
bool warpDocumentGpuEwa(const cv::Mat& src, const cv::Point2f srcCorners[4], cv::Mat& dst);

/**
 * GLES 3.0 GPU EWA warp chained directly into GPU enhance in VRAM (zero CPU round-trip)
 * for kOriginal (0) and kGrayscale (2). For other modes, warps on GPU and runs CPU
 * applyEnhance() for exact Sauvola/CLAHE fidelity.
 */
bool warpAndEnhanceDocumentGpuEwa(
    const cv::Mat& src,
    const cv::Point2f srcCorners[4],
    cv::Mat& dst,
    int enhanceMode);

/**
 * GLES 3.0 GPU composite of [src] (CV_8UC4) over opaque white using [maskBytes]
 * (GL_R8 bilinear upsampled).
 */
bool compositeMaskOnWhiteGpu(
    const cv::Mat& src,
    const uint8_t* maskBytes,
    int maskWidth,
    int maskHeight,
    cv::Mat& dst);

struct GpuYuvFrame {
    const uint8_t* y = nullptr;
    const uint8_t* u = nullptr;
    const uint8_t* v = nullptr;
    int width = 0;
    int height = 0;
    YuvRgbCoefficients colour{};
};

struct GpuAlignedFrame {
    GpuYuvFrame yuv;
    float invH[9];
    cv::Mat motionMask; // CV_32F
    float gain;
};

/**
 * GLES 3.0 GPU multi-frame burst warp + robust merge directly from planar YUV (GL_R8).
 */
bool fuseFramesGpu(
    const GpuYuvFrame& referenceYuv,
    const std::vector<GpuAlignedFrame>& aligned,
    bool hdr,
    bool toneHdr,
    int rotation,
    uint8_t* output,
    size_t outputStride);
