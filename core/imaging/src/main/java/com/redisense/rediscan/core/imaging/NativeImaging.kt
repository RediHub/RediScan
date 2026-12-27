package com.redisense.rediscan.core.imaging

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * JNI entry point into `librediscan_imaging.so` (C++ OpenCV; no Java bindings).
 * Most operations pass Android Bitmap buffers zero-copy across JNI; `imgcodecs`
 * is linked for `cv::imencode(".jpg", ...)`.
 */
object NativeImaging {
    init {
        System.loadLibrary("rediscan_imaging")
    }

    /**
     * Perspective-warps the [corners] region of [src] (must be
     * `Bitmap.Config.ARGB_8888`) into [dst] (must already be allocated at
     * the target output size — see [Quad.outputSize]; also `ARGB_8888`).
     *
     * Runs synchronously on whatever thread calls it — caller's
     * responsibility to stay off Dispatchers.Main (SPEC.md §5: decode/warp
     * never on main).
     *
     * @return false if either bitmap has the wrong config/format or the
     *   native warp failed; check Logcat tag `rediscan_imaging` for why.
     */
    external fun warpBitmap(src: Bitmap, dst: Bitmap, corners: FloatArray): Boolean

    /** Perspective-warps [src] into [dst] and applies [enhanceMode] (chaining on GPU when supported). */
    external fun warpAndEnhanceBitmap(src: Bitmap, dst: Bitmap, corners: FloatArray, enhanceMode: Int): Boolean

    /** Composites [src] over opaque white using [maskBytes] (`maskWidth` x `maskHeight` alpha), writing [dst]. */
    external fun compositeMaskOnWhite(
        src: Bitmap,
        maskBytes: ByteArray,
        maskWidth: Int,
        maskHeight: Int,
        dst: Bitmap,
    ): Boolean

    /**
     * Converts direct, already-sliced 8-bit YUV420 planes into [dst] without another full-frame
     * allocation. Respects every plane's row/pixel stride and rotates clockwise into the
     * destination bitmap (ARGB_8888, dimensions swapped for 90/270). [matrix] is 601 or 709;
     * [fullRange] selects 0..255 versus video-limited levels. Source Image must remain open.
     */
    external fun yuv420ToBitmap(
        yBuffer: ByteBuffer, uBuffer: ByteBuffer, vBuffer: ByteBuffer,
        width: Int, height: Int,
        yRowStride: Int, yPixelStride: Int,
        uRowStride: Int, uPixelStride: Int,
        vRowStride: Int, vPixelStride: Int,
        rotation: Int, matrix: Int, fullRange: Boolean, dst: Bitmap,
    ): Boolean

    /** Owned native planar storage. Its views are valid only until releaseYuvFrame(handle). */
    external fun allocateYuvFrame(width: Int, height: Int): Long
    external fun yuvFramePlanes(handle: Long): Array<ByteBuffer>?
    external fun releaseYuvFrame(handle: Long)

    /** Copies a strided/interleaved direct YUV plane into a tightly packed [dst] byte array. */
    external fun copyYuvPlane(
        src: ByteBuffer,
        srcOffset: Int,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        dst: ByteArray,
    ): Boolean

    /** Copies a strided/interleaved direct YUV plane directly into a tightly packed direct [dst] buffer. */
    external fun copyYuvPlaneToBuffer(
        src: ByteBuffer,
        srcOffset: Int,
        dst: ByteBuffer,
        dstOffset: Int,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): Boolean

    /** Packed planar YUV frames; returns [usedFrames, referenceIndex, rejectedFrames, hdrUsed], or null on failure. */
    external fun fuseYuvFrames(
        planes: Array<ByteBuffer>, width: Int, height: Int, matrices: IntArray,
        fullRanges: BooleanArray, hdr: Boolean, rotation: Int, dst: Bitmap,
    ): IntArray?

    /** Multi-threaded native V2 bilinear letterbox preprocessing (neutral127 border, NCHW [0..1]). */
    external fun preprocessV2Letterbox(
        bitmap: Bitmap,
        outWidth: Int,
        outHeight: Int,
        left: Float,
        top: Float,
        sx: Float,
        sy: Float,
        outNchw: FloatArray,
    ): Boolean

    /** Multi-threaded native 3-class softmax + bilinear un-letterbox into source-aligned mask probabilities. */
    external fun softmaxAndSourceMask(
        maskLogits: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        srcWidth: Int,
        srcHeight: Int,
        outWidth: Int,
        outHeight: Int,
        left: Float,
        top: Float,
        sx: Float,
        sy: Float,
        outSourceProbs: FloatArray,
    ): Boolean

    /**
     * Test-only: wraps [yBuffer] (must be a **direct** ByteBuffer, e.g. from
     * `ImageProxy.planes[0].buffer` or `ByteBuffer.allocateDirect`) as a
     * stride-correct grayscale plane and returns its contents packed
     * row-by-row with no padding (length == [width] * [height]). Proves the
     * native Y-plane wrap reads `ptr + r*rowStride + c`, not
     * `ptr + r*width + c` — SPEC.md §5 calls a stride mixup "the single most
     * common bug in this file."
     */
    external fun debugCopyGrayPlane(yBuffer: ByteBuffer, width: Int, height: Int, rowStride: Int): ByteArray

    /**
     * ORB keypoint match between two already-warped, top-down page images (both
     * `ARGB_8888` — see [com.redisense.rediscan.feature.capture.CameraController
     * .computeWarpedPageBitmap]): detects+matches ORB features, runs RANSAC homography, and
     * returns the inlier count. Built for exactly "same physical scene from a different
     * viewpoint," so unlike pixel-level comparison it tolerates the registration slop that comes
     * from independently re-detecting the page's quad on each shot.
     *
     * @return -1 if either image doesn't have enough keypoints/matches to judge at all
     *   (inconclusive — caller should NOT treat this as "same page"); otherwise the number of
     *   RANSAC-inlier matches (higher = more confidently the same page).
     */
    external fun computeOrbInlierCount(bitmapA: Bitmap, bitmapB: Bitmap): Int

    /**
     * Applies [mode] (an [EnhanceMode.nativeValue]) to [bitmap] in place
     * (must be `ARGB_8888`) — enhance never changes dimensions, so unlike
     * [warpBitmap] there's no separate output bitmap.
     *
     * Runs synchronously — caller's responsibility to stay off
     * Dispatchers.Main (SPEC.md §5).
     *
     * @return false if the bitmap has the wrong config or the native
     *   enhance failed; check Logcat tag `rediscan_imaging` for why.
     */
    external fun applyEnhance(bitmap: Bitmap, mode: Int): Boolean

    /** Encodes [bitmap] (`ARGB_8888`) as a true 1-channel grayscale JPEG, or null on failure. */
    external fun encodeGrayscaleJpeg(bitmap: Bitmap, quality: Int): ByteArray?

    /**
     * Test-only: raw Variance-of-Laplacian over the quad interior defined by
     * [corners] (8 floats, TL,TR,BR,BL, in [yBuffer]'s pixel space), with no
     * Canny/LSD/EMA pipeline involved. This is a RAW, content-dependent
     * number (SPEC.md §5's trap: a sharp blank page scores near zero, a
     * blurry newspaper scores high) — production code never reads this
     * directly, only [detectQuad]'s relative sharp-flag.
     */
    external fun debugComputeQuadVol(
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        corners: FloatArray,
    ): Double
}
