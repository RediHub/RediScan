#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <vector>
#include <cmath>
#include <climits>
#include <cstdint>
#include <exception>
#include <algorithm>
#include <atomic>

#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/calib3d.hpp>

#include "enhance.h"
#include "sharpness.h"
#include "warp.h"
#include "gpu_warp.h"
#include "frame_fusion.h"
#include "yuv_frame.h"
#include "yuv_colour.h"

#define LOG_TAG "rediscan_imaging"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// RAII guard so an early return can never leave a Bitmap locked.
class BitmapLock {
public:
    BitmapLock(JNIEnv* env, jobject bitmap) : env_(env), bitmap_(bitmap) {
        ok_ = AndroidBitmap_lockPixels(env_, bitmap_, &pixels_) == ANDROID_BITMAP_RESULT_SUCCESS;
    }
    ~BitmapLock() {
        if (ok_) {
            AndroidBitmap_unlockPixels(env_, bitmap_);
        }
    }
    BitmapLock(const BitmapLock&) = delete;
    BitmapLock& operator=(const BitmapLock&) = delete;

    [[nodiscard]] bool ok() const { return ok_; }
    [[nodiscard]] void* pixels() const { return pixels_; }

private:
    JNIEnv* env_;
    jobject bitmap_;
    void* pixels_ = nullptr;
    bool ok_ = false;
};

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_yuv420ToBitmap(
        JNIEnv* env, jobject /*thiz*/, jobject yBuffer, jobject uBuffer, jobject vBuffer,
        jint width, jint height, jint yRowStride, jint yPixelStride,
        jint uRowStride, jint uPixelStride, jint vRowStride, jint vPixelStride,
        jint rotation, jint matrix, jboolean fullRange, jobject dstBitmap) {
    if (width <= 0 || height <= 0 || (matrix != 601 && matrix != 709) ||
        (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270)) return JNI_FALSE;
    auto* y = static_cast<const uint8_t*>(env->GetDirectBufferAddress(yBuffer));
    auto* u = static_cast<const uint8_t*>(env->GetDirectBufferAddress(uBuffer));
    auto* v = static_cast<const uint8_t*>(env->GetDirectBufferAddress(vBuffer));
    const int chromaWidth = width / 2 + width % 2;
    const int chromaHeight = height / 2 + height % 2;
    auto fits = [](jlong capacity, int w, int h, int row, int pixel) {
        if (row <= 0 || pixel <= 0 || capacity < 0) return false;
        const int64_t rowBytes = (static_cast<int64_t>(w) - 1) * pixel + 1;
        const int64_t required = (static_cast<int64_t>(h) - 1) * row + rowBytes;
        return rowBytes <= row && required <= capacity;
    };
    if (!y || !u || !v ||
        !fits(env->GetDirectBufferCapacity(yBuffer), width, height, yRowStride, yPixelStride) ||
        !fits(env->GetDirectBufferCapacity(uBuffer), chromaWidth, chromaHeight, uRowStride, uPixelStride) ||
        !fits(env->GetDirectBufferCapacity(vBuffer), chromaWidth, chromaHeight, vRowStride, vPixelStride)) return JNI_FALSE;
    AndroidBitmapInfo info;
    const bool swapped = rotation == 90 || rotation == 270;
    if (AndroidBitmap_getInfo(env, dstBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width != static_cast<uint32_t>(swapped ? height : width) ||
        info.height != static_cast<uint32_t>(swapped ? width : height) ||
        info.stride < static_cast<uint64_t>(info.width) * 4) return JNI_FALSE;
    const BitmapLock lock(env, dstBitmap);
    if (!lock.ok()) return JNI_FALSE;
    auto* dst = static_cast<uint8_t*>(lock.pixels());
    const auto coefficients = yuvRgbCoefficients(matrix, fullRange == JNI_TRUE);
    constexpr int kBandRows = 32;
    const int numBands = (height + kBandRows - 1) / kBandRows;
    cv::parallel_for_(cv::Range(0, numBands), [&](const cv::Range& bandRange) {
        const int syStart = bandRange.start * kBandRows;
        const int syEnd = std::min(bandRange.end * kBandRows, height);
        convertYuv420ToRgbaRows(y, u, v, width, height, yRowStride, yPixelStride,
                                uRowStride, uPixelStride, vRowStride, vPixelStride,
                                rotation, coefficients, dst, info.stride, syStart, syEnd);
    });
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_copyYuvPlane(
        JNIEnv* env, jobject /*thiz*/, jobject srcBuffer, jint srcOffset,
        jint width, jint height, jint rowStride, jint pixelStride, jbyteArray dstArray) {
    if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0 || srcOffset < 0 || !dstArray) {
        return JNI_FALSE;
    }
    const auto* srcBase = static_cast<const uint8_t*>(env->GetDirectBufferAddress(srcBuffer));
    const jlong srcCap = env->GetDirectBufferCapacity(srcBuffer);
    const int64_t rowBytes = (static_cast<int64_t>(width) - 1) * pixelStride + 1;
    const int64_t required = static_cast<int64_t>(srcOffset) +
                             (static_cast<int64_t>(height) - 1) * rowStride + rowBytes;
    if (!srcBase || rowBytes > rowStride || required > srcCap) return JNI_FALSE;

    const int64_t dstSize = static_cast<int64_t>(width) * height;
    if (env->GetArrayLength(dstArray) < dstSize) return JNI_FALSE;
    jbyte* dstPtr = env->GetByteArrayElements(dstArray, nullptr);
    if (!dstPtr) return JNI_FALSE;

    const uint8_t* src = srcBase + srcOffset;
    auto* dst = reinterpret_cast<uint8_t*>(dstPtr);
    if (dstSize >= 262144) {
        constexpr int kBandRows = 64;
        const int numBands = (height + kBandRows - 1) / kBandRows;
        cv::parallel_for_(cv::Range(0, numBands), [&](const cv::Range& bandRange) {
            const int syStart = bandRange.start * kBandRows;
            const int syEnd = std::min(bandRange.end * kBandRows, height);
            copyYuvPlaneRows(src, width, height, rowStride, pixelStride, dst, syStart, syEnd);
        });
    } else {
        copyYuvPlane(src, width, height, rowStride, pixelStride, dst);
    }
    env->ReleaseByteArrayElements(dstArray, dstPtr, 0);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_copyYuvPlaneToBuffer(
        JNIEnv* env, jobject /*thiz*/, jobject srcBuffer, jint srcOffset,
        jobject dstBuffer, jint dstOffset,
        jint width, jint height, jint rowStride, jint pixelStride) {
    if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0 ||
        srcOffset < 0 || dstOffset < 0) {
        return JNI_FALSE;
    }
    const auto* srcBase = static_cast<const uint8_t*>(env->GetDirectBufferAddress(srcBuffer));
    const jlong srcCap = env->GetDirectBufferCapacity(srcBuffer);
    const int64_t rowBytes = (static_cast<int64_t>(width) - 1) * pixelStride + 1;
    const int64_t required = static_cast<int64_t>(srcOffset) +
                             (static_cast<int64_t>(height) - 1) * rowStride + rowBytes;
    if (!srcBase || rowBytes > rowStride || required > srcCap) return JNI_FALSE;

    auto* dstBase = static_cast<uint8_t*>(env->GetDirectBufferAddress(dstBuffer));
    const jlong dstCap = env->GetDirectBufferCapacity(dstBuffer);
    const int64_t dstSize = static_cast<int64_t>(width) * height;
    if (!dstBase || static_cast<int64_t>(dstOffset) + dstSize > dstCap) return JNI_FALSE;

    const uint8_t* src = srcBase + srcOffset;
    uint8_t* dst = dstBase + dstOffset;
    if (dstSize >= 262144) {
        constexpr int kBandRows = 64;
        const int numBands = (height + kBandRows - 1) / kBandRows;
        cv::parallel_for_(cv::Range(0, numBands), [&](const cv::Range& bandRange) {
            const int syStart = bandRange.start * kBandRows;
            const int syEnd = std::min(bandRange.end * kBandRows, height);
            copyYuvPlaneRows(src, width, height, rowStride, pixelStride, dst, syStart, syEnd);
        });
    } else {
        copyYuvPlane(src, width, height, rowStride, pixelStride, dst);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_warpBitmap(
        JNIEnv* env, jobject /*thiz*/,
        jobject srcBitmap, jobject dstBitmap, jfloatArray corners) {
    AndroidBitmapInfo srcInfo;
    AndroidBitmapInfo dstInfo;

    if (!srcBitmap || !dstBitmap || !corners) {
        return JNI_FALSE;
    }

    if (AndroidBitmap_getInfo(env, srcBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dstBitmap, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("AndroidBitmap_getInfo failed");
        return JNI_FALSE;
    }

    if (srcInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        dstInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        srcInfo.width == 0 || srcInfo.height == 0 ||
        dstInfo.width == 0 || dstInfo.height == 0 ||
        srcInfo.stride < static_cast<uint64_t>(srcInfo.width) * 4 ||
        dstInfo.stride < static_cast<uint64_t>(dstInfo.width) * 4) {
        LOGE("expected valid RGBA_8888 bitmaps, got src=%d dst=%d", srcInfo.format, dstInfo.format);
        return JNI_FALSE;
    }

    if (env->GetArrayLength(corners) != 8) {
        LOGE("corners must be 8 floats (TL,TR,BR,BL), got %d", env->GetArrayLength(corners));
        return JNI_FALSE;
    }

    const BitmapLock srcLock(env, srcBitmap);
    if (!srcLock.ok()) {
        LOGE("AndroidBitmap_lockPixels failed for src");
        return JNI_FALSE;
    }
    const BitmapLock dstLock(env, dstBitmap);
    if (!dstLock.ok()) {
        LOGE("AndroidBitmap_lockPixels failed for dst");
        return JNI_FALSE;
    }

    jfloat* c = env->GetFloatArrayElements(corners, nullptr);
    if (!c) {
        LOGE("warpBitmap: GetFloatArrayElements failed");
        return JNI_FALSE;
    }
    const cv::Point2f srcCorners[4] = {
        {c[0], c[1]},  // TL
        {c[2], c[3]},  // TR
        {c[4], c[5]},  // BR
        {c[6], c[7]},  // BL
    };
    env->ReleaseFloatArrayElements(corners, c, JNI_ABORT);  // read-only, no copy-back

    // Wrap the locked Bitmap pixel buffers directly — zero copy. `stride` is
    // respected explicitly (Bitmap rows can be padded), same discipline as
    // the analysis-frame Y-plane wrap documented in SPEC.md §5.
    const cv::Mat src(static_cast<int>(srcInfo.height), static_cast<int>(srcInfo.width),
                       CV_8UC4, srcLock.pixels(), srcInfo.stride);
    cv::Mat dst(static_cast<int>(dstInfo.height), static_cast<int>(dstInfo.width),
                CV_8UC4, dstLock.pixels(), dstInfo.stride);

    bool ok = false;
    try {
        ok = warpDocument(src, srcCorners, dst);
    } catch (const std::exception& e) {
        LOGE("warpBitmap exception: %s", e.what());
        return JNI_FALSE;
    }
    if (!ok) {
        LOGE("warpDocument failed");
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_warpAndEnhanceBitmap(
        JNIEnv* env, jobject /*thiz*/,
        jobject srcBitmap, jobject dstBitmap, jfloatArray corners, jint mode) {
    AndroidBitmapInfo srcInfo;
    AndroidBitmapInfo dstInfo;
    if (!srcBitmap || !dstBitmap || !corners) {
        return JNI_FALSE;
    }
    if (AndroidBitmap_getInfo(env, srcBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dstBitmap, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("warpAndEnhanceBitmap: AndroidBitmap_getInfo failed");
        return JNI_FALSE;
    }
    if (srcInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        dstInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        srcInfo.width == 0 || srcInfo.height == 0 ||
        dstInfo.width == 0 || dstInfo.height == 0 ||
        srcInfo.stride < static_cast<uint64_t>(srcInfo.width) * 4 ||
        dstInfo.stride < static_cast<uint64_t>(dstInfo.width) * 4) {
        LOGE("warpAndEnhanceBitmap: expected valid RGBA_8888 bitmaps");
        return JNI_FALSE;
    }
    if (env->GetArrayLength(corners) != 8) {
        return JNI_FALSE;
    }

    const BitmapLock srcLock(env, srcBitmap);
    if (!srcLock.ok()) return JNI_FALSE;
    const BitmapLock dstLock(env, dstBitmap);
    if (!dstLock.ok()) return JNI_FALSE;

    jfloat* c = env->GetFloatArrayElements(corners, nullptr);
    if (!c) {
        LOGE("warpAndEnhanceBitmap: GetFloatArrayElements failed");
        return JNI_FALSE;
    }
    const cv::Point2f srcCorners[4] = {
        {c[0], c[1]},
        {c[2], c[3]},
        {c[4], c[5]},
        {c[6], c[7]},
    };
    env->ReleaseFloatArrayElements(corners, c, JNI_ABORT);

    const cv::Mat src(static_cast<int>(srcInfo.height), static_cast<int>(srcInfo.width),
                       CV_8UC4, srcLock.pixels(), srcInfo.stride);
    cv::Mat dst(static_cast<int>(dstInfo.height), static_cast<int>(dstInfo.width),
                CV_8UC4, dstLock.pixels(), dstInfo.stride);

    try {
        if (warpAndEnhanceDocumentGpuEwa(src, srcCorners, dst, static_cast<int>(mode))) {
            return JNI_TRUE;
        }

        if (!warpDocument(src, srcCorners, dst)) {
            LOGE("warpAndEnhanceBitmap: warpDocument fallback failed");
            return JNI_FALSE;
        }
        cv::Mat enhanced;
        if (!applyEnhance(dst, enhanced, static_cast<EnhanceMode>(mode))) {
            LOGE("warpAndEnhanceBitmap: applyEnhance fallback failed");
            return JNI_FALSE;
        }
        enhanced.copyTo(dst);
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("warpAndEnhanceBitmap exception: %s", e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_compositeMaskOnWhite(
        JNIEnv* env, jobject /*thiz*/,
        jobject srcBitmap, jbyteArray maskBytes, jint maskWidth, jint maskHeight, jobject dstBitmap) {
    if (!maskBytes || maskWidth <= 0 || maskHeight <= 0) return JNI_FALSE;
    AndroidBitmapInfo srcInfo;
    AndroidBitmapInfo dstInfo;
    if (AndroidBitmap_getInfo(env, srcBitmap, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dstBitmap, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (srcInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        dstInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        srcInfo.width != dstInfo.width || srcInfo.height != dstInfo.height) {
        return JNI_FALSE;
    }
    if (static_cast<int64_t>(env->GetArrayLength(maskBytes)) < static_cast<int64_t>(maskWidth) * maskHeight) return JNI_FALSE;

    const BitmapLock srcLock(env, srcBitmap);
    if (!srcLock.ok()) return JNI_FALSE;
    const BitmapLock dstLock(env, dstBitmap);
    if (!dstLock.ok()) return JNI_FALSE;

    jbyte* maskPtr = env->GetByteArrayElements(maskBytes, nullptr);
    if (!maskPtr) return JNI_FALSE;

    const cv::Mat src(static_cast<int>(srcInfo.height), static_cast<int>(srcInfo.width),
                       CV_8UC4, srcLock.pixels(), srcInfo.stride);
    cv::Mat dst(static_cast<int>(dstInfo.height), static_cast<int>(dstInfo.width),
                CV_8UC4, dstLock.pixels(), dstInfo.stride);
    const bool ok = compositeMaskOnWhiteGpu(
        src, reinterpret_cast<const uint8_t*>(maskPtr), maskWidth, maskHeight, dst);
    env->ReleaseByteArrayElements(maskBytes, maskPtr, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Test-only helper: wraps a direct-ByteBuffer Y-plane via wrapYPlane, then
// copies it into a contiguous (unpadded) buffer. Exists so
// NativeImagingYPlaneStrideTest can assert the wrap reads
// ptr + r*rowStride + c, not ptr + r*width + c, without needing a real
// detection pipeline in place yet. Always compiled — cheap, and a later
// batch may find it useful for debugging a real device's frame layout.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_debugCopyGrayPlane(
        JNIEnv* env, jobject /*thiz*/,
        jobject yBuffer, jint width, jint height, jint rowStride) {
    if (!yBuffer || width <= 0 || height <= 0 || rowStride < width) {
        return nullptr;
    }
    auto* ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(yBuffer));
    if (ptr == nullptr) {
        LOGE("debugCopyGrayPlane: yBuffer is not a direct ByteBuffer");
        return nullptr;
    }
    const jlong required = (static_cast<jlong>(height) - 1) * static_cast<jlong>(rowStride) + static_cast<jlong>(width);
    const jlong outSize = static_cast<jlong>(width) * static_cast<jlong>(height);
    if (env->GetDirectBufferCapacity(yBuffer) < required || outSize <= 0 || outSize > INT32_MAX) {
        return nullptr;
    }

    try {
        const cv::Mat wrapped = wrapYPlane(ptr, width, height, rowStride);
        cv::Mat packed;
        wrapped.copyTo(packed);  // contiguous, step == width

        jbyteArray out = env->NewByteArray(static_cast<jsize>(outSize));
        if (!out) return nullptr;
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(outSize), reinterpret_cast<const jbyte*>(packed.data));
        return out;
    } catch (const std::exception& e) {
        LOGE("debugCopyGrayPlane exception: %s", e.what());
        return nullptr;
    }
}

// Duplicate-page check for Auto Capture, run once per already-captured photo (not per live
// frame) against two perspective-rectified page images. ORB+RANSAC is built for "same physical
// scene from a different viewpoint" — unlike raw pixel/intensity comparison (tried first; see
// git history), it tolerates the registration slop that comes from independently re-detecting
// the page's quad on each shot, which is what kept false-triggering on ordinary camera pan.
extern "C" JNIEXPORT jint JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_computeOrbInlierCount(
        JNIEnv* env, jobject /*thiz*/, jobject bitmapA, jobject bitmapB) {
    if (!bitmapA || !bitmapB) return -1;
    AndroidBitmapInfo infoA, infoB;
    if (AndroidBitmap_getInfo(env, bitmapA, &infoA) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, bitmapB, &infoB) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("computeOrbInlierCount: AndroidBitmap_getInfo failed");
        return -1;
    }
    if (infoA.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || infoB.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        infoA.width == 0 || infoA.height == 0 || infoB.width == 0 || infoB.height == 0 ||
        infoA.stride < static_cast<uint64_t>(infoA.width) * 4 ||
        infoB.stride < static_cast<uint64_t>(infoB.width) * 4) {
        LOGE("computeOrbInlierCount: expected valid RGBA_8888 bitmaps");
        return -1;
    }

    const BitmapLock lockA(env, bitmapA);
    const BitmapLock lockB(env, bitmapB);
    if (!lockA.ok() || !lockB.ok()) {
        LOGE("computeOrbInlierCount: AndroidBitmap_lockPixels failed");
        return -1;
    }

    try {
        const cv::Mat rgbaA(static_cast<int>(infoA.height), static_cast<int>(infoA.width), CV_8UC4, lockA.pixels(), infoA.stride);
        const cv::Mat rgbaB(static_cast<int>(infoB.height), static_cast<int>(infoB.width), CV_8UC4, lockB.pixels(), infoB.stride);
        cv::Mat grayA, grayB;
        cv::cvtColor(rgbaA, grayA, cv::COLOR_RGBA2GRAY);
        cv::cvtColor(rgbaB, grayB, cv::COLOR_RGBA2GRAY);

        const auto orb = cv::ORB::create(500);
        std::vector<cv::KeyPoint> kpA, kpB;
        cv::Mat descA, descB;
        orb->detectAndCompute(grayA, cv::noArray(), kpA, descA);
        orb->detectAndCompute(grayB, cv::noArray(), kpB, descB);

        // Too few keypoints to judge either way (e.g. a near-blank page) — inconclusive, not "same."
        if (descA.rows < 8 || descB.rows < 8) {
            return -1;
        }

        cv::BFMatcher matcher(cv::NORM_HAMMING);
        std::vector<std::vector<cv::DMatch>> knnMatches;
        matcher.knnMatch(descA, descB, knnMatches, 2);

        std::vector<cv::Point2f> ptsA, ptsB;
        for (const auto& m : knnMatches) {
            if (m.size() < 2) continue;
            // Lowe's ratio test — keeps only matches that are meaningfully better than the runner-up,
            // filtering out ambiguous matches before they ever reach RANSAC.
            if (m[0].distance < 0.75f * m[1].distance) {
                ptsA.push_back(kpA[m[0].queryIdx].pt);
                ptsB.push_back(kpB[m[0].trainIdx].pt);
            }
        }

        // Plenty of features on both sides but they don't correspond — confidently a different page.
        if (ptsA.size() < 8) {
            return 0;
        }

        std::vector<uchar> inlierMask;
        cv::findHomography(ptsA, ptsB, cv::RANSAC, 5.0, inlierMask);
        int inliers = 0;
        for (uchar v : inlierMask) {
            if (v) inliers++;
        }
        return inliers;
    } catch (const std::exception& e) {
        LOGE("computeOrbInlierCount exception: %s", e.what());
        return -1;
    }
}

// Test-only: exposes computeQuadVol directly so SharpnessTest can assert
// sharp-vs-blurred and blank-page-vs-newsprint behavior without a whole
// DetectContext + Canny/LSD pipeline in the loop.
extern "C" JNIEXPORT jdouble JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_debugComputeQuadVol(
        JNIEnv* env, jobject /*thiz*/,
        jobject yBuffer, jint width, jint height, jint rowStride, jfloatArray corners) {
    if (!yBuffer || !corners || width <= 0 || height <= 0 || rowStride < width) {
        return -1.0;
    }
    auto* ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(yBuffer));
    if (ptr == nullptr) {
        LOGE("debugComputeQuadVol: yBuffer is not a direct ByteBuffer");
        return -1.0;
    }
    const jlong required = (static_cast<jlong>(height) - 1) * static_cast<jlong>(rowStride) + static_cast<jlong>(width);
    if (env->GetDirectBufferCapacity(yBuffer) < required) {
        return -1.0;
    }
    if (env->GetArrayLength(corners) != 8) {
        LOGE("debugComputeQuadVol: corners must be 8 floats (TL,TR,BR,BL)");
        return -1.0;
    }
    try {
        const cv::Mat gray = wrapYPlane(ptr, width, height, rowStride);
        jfloat* c = env->GetFloatArrayElements(corners, nullptr);
        if (!c) {
            LOGE("debugComputeQuadVol: GetFloatArrayElements failed");
            return -1.0;
        }
        const cv::Point2f pts[4] = {{c[0], c[1]}, {c[2], c[3]}, {c[4], c[5]}, {c[6], c[7]}};
        env->ReleaseFloatArrayElements(corners, c, JNI_ABORT);
        return computeQuadVol(gray, pts);
    } catch (const std::exception& e) {
        LOGE("debugComputeQuadVol exception: %s", e.what());
        return -1.0;
    }
}

// In-place (unlike warpBitmap): enhance never changes dimensions, so a
// second same-size output Bitmap would be a wasted allocation, and
// double-locking one jobject isn't a documented-safe contract. Locks
// bitmap once, computes into a local scratch Mat via applyEnhance(), then
// copies the result back into the same locked buffer before unlocking.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_applyEnhance(
        JNIEnv* env, jobject /*thiz*/, jobject bitmap, jint mode) {
    if (!bitmap) return JNI_FALSE;
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("applyEnhance: AndroidBitmap_getInfo failed");
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width == 0 || info.height == 0 ||
        info.stride < static_cast<uint64_t>(info.width) * 4) {
        LOGE("applyEnhance: expected valid RGBA_8888, got %d", info.format);
        return JNI_FALSE;
    }

    const BitmapLock lock(env, bitmap);
    if (!lock.ok()) {
        LOGE("applyEnhance: AndroidBitmap_lockPixels failed");
        return JNI_FALSE;
    }

    try {
        const cv::Mat srcRgba(static_cast<int>(info.height), static_cast<int>(info.width),
                               CV_8UC4, lock.pixels(), info.stride);
        cv::Mat dstRgba;
        const bool ok = applyEnhance(srcRgba, dstRgba, static_cast<EnhanceMode>(mode));
        if (ok) {
            cv::Mat dstView(static_cast<int>(info.height), static_cast<int>(info.width),
                             CV_8UC4, lock.pixels(), info.stride);
            dstRgba.copyTo(dstView);
        } else {
            LOGE("applyEnhance: native enhance failed");
        }
        return ok ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception& e) {
        LOGE("applyEnhance exception: %s", e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_encodeGrayscaleJpeg(
        JNIEnv* env, jobject /*thiz*/, jobject bitmap, jint quality) {
    if (!bitmap) return nullptr;
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("encodeGrayscaleJpeg: AndroidBitmap_getInfo failed");
        return nullptr;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width == 0 || info.height == 0 ||
        info.stride < static_cast<uint64_t>(info.width) * 4) {
        LOGE("encodeGrayscaleJpeg: expected valid RGBA_8888, got %d", info.format);
        return nullptr;
    }

    const BitmapLock lock(env, bitmap);
    if (!lock.ok()) {
        LOGE("encodeGrayscaleJpeg: AndroidBitmap_lockPixels failed");
        return nullptr;
    }

    try {
        const cv::Mat rgba(static_cast<int>(info.height), static_cast<int>(info.width),
                           CV_8UC4, lock.pixels(), info.stride);
        cv::Mat gray;
        cv::cvtColor(rgba, gray, cv::COLOR_RGBA2GRAY);

        std::vector<uchar> buf;
        const int clampedQuality = std::clamp(static_cast<int>(quality), 1, 100);
        const std::vector<int> params = {
            cv::IMWRITE_JPEG_QUALITY, clampedQuality,
            cv::IMWRITE_JPEG_OPTIMIZE, 1,
        };
        if (!cv::imencode(".jpg", gray, buf, params) || buf.empty() || buf.size() > static_cast<size_t>(INT32_MAX)) {
            LOGE("encodeGrayscaleJpeg: imencode failed");
            return nullptr;
        }

        jbyteArray out = env->NewByteArray(static_cast<jsize>(buf.size()));
        if (!out) return nullptr;
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(buf.size()),
                                reinterpret_cast<const jbyte*>(buf.data()));
        return out;
    } catch (const std::exception& e) {
        LOGE("encodeGrayscaleJpeg exception: %s", e.what());
        return nullptr;
    }
}


extern "C" JNIEXPORT jintArray JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_fuseYuvFrames(
        JNIEnv* env, jobject, jobjectArray planes, jint width, jint height, jintArray matrices,
        jbooleanArray ranges, jboolean hdr, jint rotation, jobject bitmap) {
    if (!planes || !matrices || !ranges || !bitmap || width <= 0 || height <= 0 ||
        static_cast<int64_t>(width) * height > 51000000 ||
        (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270)) return nullptr;
    const int count = env->GetArrayLength(matrices);
    if (count < 1 || count > 4 || env->GetArrayLength(ranges) != count || env->GetArrayLength(planes) != count*3) return nullptr;
    AndroidBitmapInfo info;
    const bool swapped = rotation == 90 || rotation == 270;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width != (swapped ? height : width) || info.height != (swapped ? width : height) || info.stride < static_cast<uint64_t>(info.width)*4) return nullptr;
    jint colour[4]; jboolean full[4];
    env->GetIntArrayRegion(matrices, 0, count, colour);
    env->GetBooleanArrayRegion(ranges, 0, count, full);
    try {
        std::vector<FusionYuvView> frames;
        frames.reserve(count);
        for (int i = 0; i < count; ++i) {
          if (colour[i] != 601 && colour[i] != 709) return nullptr;
          const uint8_t* p[3];
          for (int c = 0; c < 3; ++c) {
              jobject buffer = env->GetObjectArrayElement(planes, i*3+c);
              if (!buffer) return nullptr;
              const int64_t required = c == 0 ? static_cast<int64_t>(width)*height : static_cast<int64_t>((width+1)/2)*((height+1)/2);
              p[c] = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
              const auto capacity = env->GetDirectBufferCapacity(buffer);
              env->DeleteLocalRef(buffer);
              if (!p[c] || capacity < required) return nullptr;
          }
          frames.push_back({p[0],p[1],p[2],width,height,yuvRgbCoefficients(colour[i],full[i])});
        }
        const BitmapLock lock(env, bitmap);
        if (!lock.ok()) return nullptr;
        const auto report = fuseYuvFrames(frames, hdr, rotation, static_cast<uint8_t*>(lock.pixels()), info.stride);
        const jint values[] = {report.usedFrames, report.referenceIndex, report.rejectedFrames, report.hdrUsed ? 1 : 0};
        jintArray result = env->NewIntArray(4);
        if (result) env->SetIntArrayRegion(result,0,4,values);
        return result;
    } catch (const std::exception& e) {
        LOGE("frame fusion failed: %s", e.what());
        return nullptr;
    }
}


namespace {
struct OwnedFusionYuv {
    int width, height;
    std::vector<uint8_t> bytes;
    OwnedFusionYuv(int w,int h) : width(w),height(h),bytes(static_cast<size_t>(w)*h + 2*static_cast<size_t>((w+1)/2)*((h+1)/2)) {}
};
}
extern "C" JNIEXPORT jlong JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_allocateYuvFrame(JNIEnv*,jobject,jint width,jint height) {
    if (width <= 0 || height <= 0 || static_cast<int64_t>(width)*height > 51000000) return 0;
    try { return reinterpret_cast<jlong>(new OwnedFusionYuv(width,height)); }
    catch (const std::exception&) { return 0; }
}
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_yuvFramePlanes(JNIEnv* env,jobject,jlong handle) {
    auto* frame = reinterpret_cast<OwnedFusionYuv*>(handle);
    if (!frame) return nullptr;
    jclass bufferClass = env->FindClass("java/nio/ByteBuffer");
    if (!bufferClass) return nullptr;
    jobjectArray result = env->NewObjectArray(3,bufferClass,nullptr);
    env->DeleteLocalRef(bufferClass);
    if (!result) return nullptr;
    const size_t y = static_cast<size_t>(frame->width)*frame->height;
    const size_t c = static_cast<size_t>((frame->width+1)/2)*((frame->height+1)/2);
    const size_t offsets[] = {0,y,y+c}, lengths[] = {y,c,c};
    for (int i=0;i<3;++i) {
        jobject buffer = env->NewDirectByteBuffer(frame->bytes.data()+offsets[i],lengths[i]);
        if (!buffer) return nullptr;
        env->SetObjectArrayElement(result,i,buffer);
        env->DeleteLocalRef(buffer);
    }
    return result;
}
extern "C" JNIEXPORT void JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_releaseYuvFrame(JNIEnv*,jobject,jlong handle) {
    delete reinterpret_cast<OwnedFusionYuv*>(handle);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_preprocessV2Letterbox(
        JNIEnv* env,
        jobject,
        jobject bitmap,
        jint outWidth,
        jint outHeight,
        jfloat left,
        jfloat top,
        jfloat sx,
        jfloat sy,
        jfloatArray outNchw) {
    if (!bitmap || !outNchw || outWidth <= 0 || outHeight <= 0 ||
        !std::isfinite(left) || !std::isfinite(top) || !std::isfinite(sx) || !std::isfinite(sy) ||
        sx <= 0.0f || sy <= 0.0f) {
        return JNI_FALSE;
    }
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width == 0 || info.height == 0 ||
        info.stride < static_cast<uint64_t>(info.width) * 4) {
        return JNI_FALSE;
    }
    const uint64_t plane64 = static_cast<uint64_t>(outWidth) * static_cast<uint64_t>(outHeight);
    if (plane64 == 0 || plane64 > static_cast<uint64_t>(INT32_MAX) / 3) {
        return JNI_FALSE;
    }
    const size_t plane = static_cast<size_t>(plane64);
    if (static_cast<uint64_t>(env->GetArrayLength(outNchw)) < 3 * plane64) {
        return JNI_FALSE;
    }
    BitmapLock lock(env, bitmap);
    if (!lock.ok()) {
        return JNI_FALSE;
    }
    const uint8_t* srcBytes = static_cast<const uint8_t*>(lock.pixels());
    const int srcW = static_cast<int>(info.width);
    const int srcH = static_cast<int>(info.height);
    const size_t srcStride = static_cast<size_t>(info.stride);

    std::vector<float> dst(3 * plane);
    const double dLeft = static_cast<double>(left);
    const double dTop = static_cast<double>(top);
    const double dSx = static_cast<double>(sx);
    const double dSy = static_cast<double>(sy);
    constexpr uint8_t kNeutral[3] = {127, 127, 127};

    cv::parallel_for_(cv::Range(0, outHeight), [&](const cv::Range& rows) {
        for (int y = rows.start; y < rows.end; ++y) {
            const double srcY = (static_cast<double>(y) - dTop) / dSy;
            const int y0 = static_cast<int>(std::floor(srcY));
            const int y1 = y0 + 1;
            const double fy = srcY - y0;
            const bool y0Valid = (y0 >= 0 && y0 < srcH);
            const bool y1Valid = (y1 >= 0 && y1 < srcH);
            const uint8_t* row0 = y0Valid ? (srcBytes + static_cast<size_t>(y0) * srcStride) : nullptr;
            const uint8_t* row1 = y1Valid ? (srcBytes + static_cast<size_t>(y1) * srcStride) : nullptr;
            const size_t rowOffset = static_cast<size_t>(y) * static_cast<size_t>(outWidth);

            for (int x = 0; x < outWidth; ++x) {
                const double srcX = (static_cast<double>(x) - dLeft) / dSx;
                const int x0 = static_cast<int>(std::floor(srcX));
                const int x1 = x0 + 1;
                const double fx = srcX - x0;
                const bool x0Valid = (x0 >= 0 && x0 < srcW);
                const bool x1Valid = (x1 >= 0 && x1 < srcW);

                const uint8_t* p00 = (row0 && x0Valid) ? (row0 + static_cast<size_t>(x0) * 4) : kNeutral;
                const uint8_t* p10 = (row0 && x1Valid) ? (row0 + static_cast<size_t>(x1) * 4) : kNeutral;
                const uint8_t* p01 = (row1 && x0Valid) ? (row1 + static_cast<size_t>(x0) * 4) : kNeutral;
                const uint8_t* p11 = (row1 && x1Valid) ? (row1 + static_cast<size_t>(x1) * 4) : kNeutral;

                const size_t idx = rowOffset + static_cast<size_t>(x);
                for (int c = 0; c < 3; ++c) {
                    const double topVal = p00[c] * (1.0 - fx) + p10[c] * fx;
                    const double botVal = p01[c] * (1.0 - fx) + p11[c] * fx;
                    const long rounded = std::lrint(topVal * (1.0 - fy) + botVal * fy);
                    const int clamped = std::clamp(static_cast<int>(rounded), 0, 255);
                    dst[static_cast<size_t>(c) * plane + idx] = static_cast<float>(clamped) / 255.0f;
                }
            }
        }
    });

    env->SetFloatArrayRegion(outNchw, 0, static_cast<jsize>(3 * plane), dst.data());
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_redisense_rediscan_core_imaging_NativeImaging_softmaxAndSourceMask(
        JNIEnv* env,
        jobject,
        jfloatArray maskLogits,
        jint maskWidth,
        jint maskHeight,
        jint srcWidth,
        jint srcHeight,
        jint outWidth,
        jint outHeight,
        jfloat left,
        jfloat top,
        jfloat sx,
        jfloat sy,
        jfloatArray outSourceProbs) {
    if (!maskLogits || !outSourceProbs ||
        maskWidth <= 1 || maskHeight <= 1 ||
        srcWidth <= 1 || srcHeight <= 1 ||
        outWidth <= 0 || outHeight <= 0 ||
        !std::isfinite(left) || !std::isfinite(top) || !std::isfinite(sx) || !std::isfinite(sy) ||
        sx <= 0.0f || sy <= 0.0f) {
        return JNI_FALSE;
    }
    const uint64_t plane64 = static_cast<uint64_t>(maskWidth) * static_cast<uint64_t>(maskHeight);
    if (plane64 == 0 || plane64 > static_cast<uint64_t>(INT32_MAX) / 3) {
        return JNI_FALSE;
    }
    const size_t plane = static_cast<size_t>(plane64);
    if (static_cast<uint64_t>(env->GetArrayLength(maskLogits)) < 3 * plane64 ||
        static_cast<uint64_t>(env->GetArrayLength(outSourceProbs)) < 3 * plane64) {
        return JNI_FALSE;
    }

    std::vector<float> logits(3 * plane);
    env->GetFloatArrayRegion(maskLogits, 0, static_cast<jsize>(3 * plane), logits.data());

    std::vector<float> probs(3 * plane);
    std::atomic<bool> ok{true};
    const size_t twoPlane = 2 * plane;

    cv::parallel_for_(cv::Range(0, static_cast<int>(plane)), [&](const cv::Range& range) {
        for (int idx = range.start; idx < range.end; ++idx) {
            if (!ok.load(std::memory_order_relaxed)) return;
            const float v0 = logits[idx];
            const float v1 = logits[plane + idx];
            const float v2 = logits[twoPlane + idx];
            if (!std::isfinite(v0) || !std::isfinite(v1) || !std::isfinite(v2)) {
                ok.store(false, std::memory_order_relaxed);
                return;
            }
            const float m = std::max({v0, v1, v2});
            const double e0 = std::exp(static_cast<double>(v0 - m));
            const double e1 = std::exp(static_cast<double>(v1 - m));
            const double e2 = std::exp(static_cast<double>(v2 - m));
            const double sum = e0 + e1 + e2;
            if (!std::isfinite(sum) || sum <= 0.0) {
                ok.store(false, std::memory_order_relaxed);
                return;
            }
            const double inv = 1.0 / sum;
            probs[idx] = static_cast<float>(e0 * inv);
            probs[plane + idx] = static_cast<float>(e1 * inv);
            probs[twoPlane + idx] = static_cast<float>(e2 * inv);
        }
    });
    if (!ok.load()) {
        return JNI_FALSE;
    }

    std::vector<float> outProbs(3 * plane);
    const double strideX = static_cast<double>(outWidth) / maskWidth;
    const double strideY = static_cast<double>(outHeight) / maskHeight;
    const double maxCoordX = static_cast<double>(maskWidth - 1);
    const double maxCoordY = static_cast<double>(maskHeight - 1);
    const double dLeft = static_cast<double>(left);
    const double dTop = static_cast<double>(top);
    const double dSx = static_cast<double>(sx);
    const double dSy = static_cast<double>(sy);

    cv::parallel_for_(cv::Range(0, maskHeight), [&](const cv::Range& rows) {
        for (int y = rows.start; y < rows.end; ++y) {
            const double gy = std::clamp(
                (dTop + static_cast<double>(y) / (maskHeight - 1) * (srcHeight - 1) * dSy) / strideY,
                0.0, maxCoordY);
            const int y0 = std::clamp(static_cast<int>(std::floor(gy)), 0, maskHeight - 1);
            const int y1 = std::min(y0 + 1, maskHeight - 1);
            const double fy = gy - y0;

            for (int x = 0; x < maskWidth; ++x) {
                const double gx = std::clamp(
                    (dLeft + static_cast<double>(x) / (maskWidth - 1) * (srcWidth - 1) * dSx) / strideX,
                    0.0, maxCoordX);
                const int x0 = std::clamp(static_cast<int>(std::floor(gx)), 0, maskWidth - 1);
                const int x1 = std::min(x0 + 1, maskWidth - 1);
                const double fx = gx - x0;

                for (int c = 0; c < 3; ++c) {
                    const size_t base = static_cast<size_t>(c) * plane;
                    const double topVal = probs[base + static_cast<size_t>(y0) * maskWidth + x0] * (1.0 - fx) +
                                          probs[base + static_cast<size_t>(y0) * maskWidth + x1] * fx;
                    const double botVal = probs[base + static_cast<size_t>(y1) * maskWidth + x0] * (1.0 - fx) +
                                          probs[base + static_cast<size_t>(y1) * maskWidth + x1] * fx;
                    outProbs[base + static_cast<size_t>(y) * maskWidth + x] =
                        std::clamp(static_cast<float>(topVal * (1.0 - fy) + botVal * fy), 0.0f, 1.0f);
                }
            }
        }
    });

    env->SetFloatArrayRegion(outSourceProbs, 0, static_cast<jsize>(3 * plane), outProbs.data());
    return JNI_TRUE;
}
