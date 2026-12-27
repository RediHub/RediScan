#pragma once

#include <algorithm>
#include <cstdint>
#include <cstddef>
#include <cstring>
#include <vector>
#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif

// Fixed-point 8-bit SDR conversion, matching BT.601/709 matrix and declared sample range.
// Stored directly in Android RGBA bitmap byte order, no packed Java int buffer required.
struct YuvRgbCoefficients {
    int yOffset;
    int yScale;
    int redV;
    int greenU;
    int greenV;
    int blueU;
};

inline YuvRgbCoefficients yuvRgbCoefficients(int matrix, bool fullRange) {
    if (matrix == 709) {
        return fullRange ? YuvRgbCoefficients{0, 256, 403, 48, 120, 475}
                         : YuvRgbCoefficients{16, 298, 459, 55, 136, 541};
    }
    return fullRange ? YuvRgbCoefficients{0, 256, 359, 88, 183, 454}
                     : YuvRgbCoefficients{16, 298, 409, 100, 208, 516};
}

inline void writeYuvRgb(uint8_t y, uint8_t u, uint8_t v,
                        const YuvRgbCoefficients& coefficients, uint8_t* rgba) {
    const int luminance = (static_cast<int>(y) - coefficients.yOffset) * coefficients.yScale;
    const int cb = static_cast<int>(u) - 128;
    const int cr = static_cast<int>(v) - 128;
    auto channel = [](int scaled) -> uint8_t {
        return static_cast<uint8_t>(std::clamp((scaled + 128) >> 8, 0, 255));
    };
    rgba[0] = channel(luminance + coefficients.redV * cr);
    rgba[1] = channel(luminance - coefficients.greenU * cb - coefficients.greenV * cr);
    rgba[2] = channel(luminance + coefficients.blueU * cb);
    rgba[3] = 255;
}

// Caller validates capacities, dimensions, strides and destination size before entering.
// Kept free of Android/JNI dependencies so the exact production pixel loop can be tested
// on the host with synthetic padded/sliced/interleaved planes under sanitizers.
inline void convertYuv420ToRgbaRows(
        const uint8_t* y, const uint8_t* u, const uint8_t* v,
        int width, int height, int yRowStride, int yPixelStride,
        int uRowStride, int uPixelStride, int vRowStride, int vPixelStride,
        int rotation, const YuvRgbCoefficients& coefficients, uint8_t* dst, size_t dstStride,
        int syStart, int syEnd) {
    if (syStart >= syEnd) return;
    const int chromaWidth = width / 2 + width % 2;
    const size_t yRowBytes = static_cast<size_t>(width - 1) * yPixelStride + 1;
    const size_t uRowBytes = static_cast<size_t>(chromaWidth - 1) * uPixelStride + 1;
    const size_t vRowBytes = static_cast<size_t>(chromaWidth - 1) * vPixelStride + 1;

    if (rotation == 0 || rotation == 180) {
        std::vector<uint8_t> yCache(yRowBytes);
        std::vector<uint8_t> uCache(uRowBytes);
        std::vector<uint8_t> vCache(vRowBytes);
        int cachedCy = -1;
        for (int sy = syStart; sy < syEnd; ++sy) {
            std::memcpy(yCache.data(), y + static_cast<size_t>(sy) * yRowStride, yRowBytes);
            const int cy = sy / 2;
            if (cy != cachedCy) {
                std::memcpy(uCache.data(), u + static_cast<size_t>(cy) * uRowStride, uRowBytes);
                std::memcpy(vCache.data(), v + static_cast<size_t>(cy) * vRowStride, vRowBytes);
                cachedCy = cy;
            }
            const int dy = (rotation == 180) ? (height - 1 - sy) : sy;
            auto* dstRow = dst + static_cast<size_t>(dy) * dstStride;
            const auto* yPtr = yCache.data();
            const auto* uPtr = uCache.data();
            const auto* vPtr = vCache.data();
            if (rotation == 0) {
                for (int sx = 0; sx < width; ++sx) {
                    const size_t cx = static_cast<size_t>(sx / 2);
                    writeYuvRgb(yPtr[static_cast<size_t>(sx) * yPixelStride],
                                uPtr[cx * uPixelStride],
                                vPtr[cx * vPixelStride],
                                coefficients, dstRow + static_cast<size_t>(sx) * 4);
                }
            } else {
                for (int sx = 0; sx < width; ++sx) {
                    const size_t cx = static_cast<size_t>(sx / 2);
                    const int dx = width - 1 - sx;
                    writeYuvRgb(yPtr[static_cast<size_t>(sx) * yPixelStride],
                                uPtr[cx * uPixelStride],
                                vPtr[cx * vPixelStride],
                                coefficients, dstRow + static_cast<size_t>(dx) * 4);
                }
            }
        }
        return;
    }

    // 90° / 270°: cache 32-row Y/U/V bands via NEON-friendly memcpy, then transpose through
    // a 32x32 RGBA stack tile so destination writes are contiguous row-major bursts.
    constexpr int kTile = 32;
    const int maxChromaRows = kTile / 2 + 2;
    std::vector<uint8_t> yBand(static_cast<size_t>(kTile) * yRowBytes);
    std::vector<uint8_t> uBand(static_cast<size_t>(maxChromaRows) * uRowBytes);
    std::vector<uint8_t> vBand(static_cast<size_t>(maxChromaRows) * vRowBytes);
    uint8_t tile[kTile][kTile][4];

    for (int sy0 = syStart; sy0 < syEnd; sy0 += kTile) {
        const int sy1 = std::min(sy0 + kTile, syEnd);
        const int bandH = sy1 - sy0;
        const int cy0 = sy0 / 2;
        const int cy1 = (sy1 - 1) / 2;
        const int chromaCount = cy1 - cy0 + 1;

        for (int ly = 0; ly < bandH; ++ly) {
            std::memcpy(yBand.data() + static_cast<size_t>(ly) * yRowBytes,
                        y + static_cast<size_t>(sy0 + ly) * yRowStride, yRowBytes);
        }
        for (int lc = 0; lc < chromaCount; ++lc) {
            const int cy = cy0 + lc;
            std::memcpy(uBand.data() + static_cast<size_t>(lc) * uRowBytes,
                        u + static_cast<size_t>(cy) * uRowStride, uRowBytes);
            std::memcpy(vBand.data() + static_cast<size_t>(lc) * vRowBytes,
                        v + static_cast<size_t>(cy) * vRowStride, vRowBytes);
        }

        for (int sx0 = 0; sx0 < width; sx0 += kTile) {
            const int sx1 = std::min(sx0 + kTile, width);
            const int tileW = sx1 - sx0;
            for (int ly = 0; ly < bandH; ++ly) {
                const int sy = sy0 + ly;
                const int lc = sy / 2 - cy0;
                const int col = (rotation == 90) ? (bandH - 1 - ly) : ly;
                const auto* yPtr = yBand.data() + static_cast<size_t>(ly) * yRowBytes;
                const auto* uPtr = uBand.data() + static_cast<size_t>(lc) * uRowBytes;
                const auto* vPtr = vBand.data() + static_cast<size_t>(lc) * vRowBytes;
                for (int lx = 0; lx < tileW; ++lx) {
                    const int sx = sx0 + lx;
                    const size_t cx = static_cast<size_t>(sx / 2);
                    writeYuvRgb(yPtr[static_cast<size_t>(sx) * yPixelStride],
                                uPtr[cx * uPixelStride],
                                vPtr[cx * vPixelStride],
                                coefficients, tile[lx][col]);
                }
            }
            const size_t rowCopyBytes = static_cast<size_t>(bandH) * 4;
            if (rotation == 90) {
                const int dxStart = height - sy1;
                for (int lx = 0; lx < tileW; ++lx) {
                    const int dy = sx0 + lx;
                    std::memcpy(dst + static_cast<size_t>(dy) * dstStride + static_cast<size_t>(dxStart) * 4,
                                tile[lx][0], rowCopyBytes);
                }
            } else {
                for (int lx = 0; lx < tileW; ++lx) {
                    const int dy = width - 1 - (sx0 + lx);
                    std::memcpy(dst + static_cast<size_t>(dy) * dstStride + static_cast<size_t>(sy0) * 4,
                                tile[lx][0], rowCopyBytes);
                }
            }
        }
    }
}

inline void convertYuv420ToRgba(
        const uint8_t* y, const uint8_t* u, const uint8_t* v,
        int width, int height, int yRowStride, int yPixelStride,
        int uRowStride, int uPixelStride, int vRowStride, int vPixelStride,
        int rotation, const YuvRgbCoefficients& coefficients, uint8_t* dst, size_t dstStride) {
    convertYuv420ToRgbaRows(
        y, u, v, width, height, yRowStride, yPixelStride,
        uRowStride, uPixelStride, vRowStride, vPixelStride,
        rotation, coefficients, dst, dstStride, 0, height);
}

// Copies [syStart, syEnd) rows from a strided/interleaved YUV plane into a tightly packed
// destination buffer. Bulk-memcpys each source row into L1-cached scratch before deinterleaving
// so uncached DMA-buf reads use burst loads instead of byte-by-byte accesses.
inline void copyYuvPlaneRows(
        const uint8_t* src, int width, int height, int rowStride, int pixelStride,
        uint8_t* dst, int syStart, int syEnd) {
    if (syStart >= syEnd || width <= 0 || height <= 0) return;
    const size_t srcRowBytes = static_cast<size_t>(width - 1) * pixelStride + 1;
    if (pixelStride == 1) {
        for (int row = syStart; row < syEnd; ++row) {
            std::memcpy(dst + static_cast<size_t>(row) * width,
                        src + static_cast<size_t>(row) * rowStride,
                        static_cast<size_t>(width));
        }
        return;
    }
    if (pixelStride == 2) {
        // Allocate width * 2 bytes so NEON vld2q_u8 at the final 16-pixel chunk never reads
        // past rowScratch, while memcpying only srcRowBytes (width * 2 - 1) from src.
        std::vector<uint8_t> rowScratch(static_cast<size_t>(width) * 2, 0);
        for (int row = syStart; row < syEnd; ++row) {
            std::memcpy(rowScratch.data(),
                        src + static_cast<size_t>(row) * rowStride,
                        srcRowBytes);
            const uint8_t* scratch = rowScratch.data();
            uint8_t* dstRow = dst + static_cast<size_t>(row) * width;
            int x = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
            for (; x + 16 <= width; x += 16) {
                const uint8x16x2_t pair = vld2q_u8(scratch + static_cast<size_t>(x) * 2);
                vst1q_u8(dstRow + x, pair.val[0]);
            }
#endif
            for (; x < width; ++x) {
                dstRow[x] = scratch[static_cast<size_t>(x) * 2];
            }
        }
        return;
    }
    std::vector<uint8_t> rowScratch(srcRowBytes);
    for (int row = syStart; row < syEnd; ++row) {
        std::memcpy(rowScratch.data(),
                    src + static_cast<size_t>(row) * rowStride,
                    srcRowBytes);
        const uint8_t* scratch = rowScratch.data();
        uint8_t* dstRow = dst + static_cast<size_t>(row) * width;
        for (int x = 0; x < width; ++x) {
            dstRow[x] = scratch[static_cast<size_t>(x) * pixelStride];
        }
    }
}

inline void copyYuvPlane(
        const uint8_t* src, int width, int height, int rowStride, int pixelStride,
        uint8_t* dst) {
    copyYuvPlaneRows(src, width, height, rowStride, pixelStride, dst, 0, height);
}
