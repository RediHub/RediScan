package com.redisense.rediscan.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.Image
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import java.util.concurrent.Executors

/** Renders the metering YUV stream without adding a third HAL output to the still session. */
class Camera2PreviewView(context: Context) : FrameLayout(context) {
    private val texture = TextureView(context)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val glRenderer = YuvGlPreviewRenderer()
    private val surfaceLock = Any()
    @Volatile private var surfaceReady = false
    private var currentSurfaceTexture: SurfaceTexture? = null
    private var surfaceGeneration = 0L
    @Volatile var onSurfaceReadyChanged: ((Boolean, Int, Int) -> Unit)? = null
    val isSurfaceReady: Boolean get() = surfaceReady
    private data class RenderSize(val width: Int, val height: Int)
    @Volatile private var renderSize = RenderSize(0, 0)

    init {
        setBackgroundColor(Color.BLACK)
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                val gen: Long
                synchronized(surfaceLock) {
                    surfaceReady = true
                    currentSurfaceTexture = surface
                    surfaceGeneration++
                    gen = surfaceGeneration
                }
                onSurfaceReadyChanged?.invoke(true, width, height)
                prewarmExecutor.execute {
                    synchronized(surfaceLock) {
                        if (surfaceReady && currentSurfaceTexture === surface && surfaceGeneration == gen && texture.isAvailable) {
                            glRenderer.prewarm(surface, gen, width, height)
                        }
                    }
                }
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                // Block SurfaceTexture teardown until any in-flight lockCanvas()..unlockCanvasAndPost()
                // or GLES render() on RediScanPreview finishes, and detach EGLSurface from the
                // SurfaceTexture BufferQueue before Android destroys it.
                synchronized(surfaceLock) {
                    surfaceReady = false
                    currentSurfaceTexture = null
                    surfaceGeneration++
                    glRenderer.destroySurfaceOnly()
                }
                onSurfaceReadyChanged?.invoke(false, 0, 0)
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    val displayRotation: Int get() = display?.rotation ?: Surface.ROTATION_0

    /** An owned snapshot for filter swatches; callers may recycle it. Called on the UI thread. */
    val bitmap: Bitmap? get() = if (texture.isAvailable) texture.bitmap else null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        renderSize = RenderSize(w, h)
    }

    fun sensorToViewMatrix(analysisWidth: Int, analysisHeight: Int, rotationDegrees: Int): Matrix? {
        val size = renderSize
        val w = size.width
        val h = size.height
        if (w <= 0 || h <= 0 || analysisWidth <= 0 || analysisHeight <= 0) return null
        return com.redisense.rediscan.feature.capture.sensorToViewMatrix(
            analysisWidth, analysisHeight, rotationDegrees, w, h, cover = false)
    }

    /**
     * Hardware-accelerated GLES 3.0 YUV420->RGB draw on the frame worker thread (RediScanPreview).
     * Returns `true` if the frame was drawn via EGL/GLES, or `false` if unavailable/failed so the
     * caller can fall back to [setFrame] with CPU YUV->RGB conversion.
     */
    fun setYuvFrame(
        image: Image,
        rotationDegrees: Int,
        colorMatrix: Int,
        fullRange: Boolean,
    ): Boolean {
        val size = renderSize
        val w = size.width
        val h = size.height
        if (w <= 0 || h <= 0) return false
        synchronized(surfaceLock) {
            val surface = currentSurfaceTexture
            if (!surfaceReady || surface == null || !texture.isAvailable) return false
            return glRenderer.render(
                surfaceTexture = surface,
                surfaceGeneration = surfaceGeneration,
                image = image,
                rotationDegrees = rotationDegrees,
                viewWidth = w,
                viewHeight = h,
                colorMatrix = colorMatrix,
                fullRange = fullRange,
            )
        }
    }

    /** Safe from any thread; serialized with [setYuvFrame] via `surfaceLock`. */
    fun releaseGlRenderer() {
        synchronized(surfaceLock) {
            glRenderer.release()
        }
    }

    /** Synchronous draw on the frame worker. Bitmap remains borrowed and can be reused after return. */
    fun setFrame(bitmap: Bitmap, rotationDegrees: Int) {
        val transform = sensorToViewMatrix(bitmap.width, bitmap.height, rotationDegrees) ?: return
        synchronized(surfaceLock) {
            if (!surfaceReady || !texture.isAvailable) return
            val canvas = try { texture.lockCanvas() } catch (_: IllegalStateException) { null } ?: return
            try {
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(bitmap, transform, paint)
            } finally {
                try { texture.unlockCanvasAndPost(canvas) } catch (_: IllegalStateException) {
                    // The UI may destroy the texture while a frame is being posted.
                }
            }
        }
    }

    private companion object {
        val prewarmExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "RediScanGlPrewarm").apply { isDaemon = true }
        }
    }
}
