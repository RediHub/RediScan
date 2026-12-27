package com.redisense.rediscan.feature.capture

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.Image
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.util.Log
import com.redisense.rediscan.core.imaging.NativeImaging
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * GLES 3.0 + EGL14 YUV420->RGB renderer targeting [Camera2PreviewView]'s [SurfaceTexture].
 *
 * All calls MUST be serialized by the caller (`Camera2PreviewView.surfaceLock`). EGL context and
 * surface are unbound at the end of every [render] call so resolution switches that replace the
 * `RediScanPreview` HandlerThread seamlessly reuse the same unbound EGL context/surface without
 * leaving a stuck `NATIVE_WINDOW_API_EGL` producer on `SurfaceTexture`.
 */
internal class YuvGlPreviewRenderer {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var boundGeneration: Long = -1L
    private var failed: Boolean = false

    private var program: Int = 0
    private var locTexY: Int = -1
    private var locTexU: Int = -1
    private var locTexV: Int = -1
    private var locYOffset: Int = -1
    private var locYScale: Int = -1
    private var locRV: Int = -1
    private var locGU: Int = -1
    private var locGV: Int = -1
    private var locBU: Int = -1

    private val texIds = IntArray(3)
    private var texWidth = 0
    private var texHeight = 0
    private var texChromaW = 0
    private var texChromaH = 0

    // Vertex attributes: (x_ndc, y_ndc, u, v) for 4 corners of GL_TRIANGLE_STRIP.
    private val vertexData = FloatArray(16)
    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(16 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val scratchMatrix = Matrix()
    private val sensorCorners = FloatArray(8)
    private val viewCorners = FloatArray(8)

    private var lastFrameW = 0
    private var lastFrameH = 0
    private var lastViewW = 0
    private var lastViewH = 0
    private var lastRotation = -1

    // Reusable direct staging buffers for non-contiguous / tight-limit YUV planes.
    private var yScratch: ByteBuffer? = null
    private var uScratch: ByteBuffer? = null
    private var vScratch: ByteBuffer? = null
    private var rowScratch: ByteArray = ByteArray(0)

    /**
     * Uploads [image] as Y/U/V R8 textures and draws it rotated + aspect-fitted to [surfaceTexture].
     * Returns `true` on success, `false` if EGL/GLES is unavailable or fails (caller falls back to CPU).
     */
    fun render(
        surfaceTexture: SurfaceTexture,
        surfaceGeneration: Long,
        image: Image,
        rotationDegrees: Int,
        viewWidth: Int,
        viewHeight: Int,
        colorMatrix: Int,
        fullRange: Boolean,
    ): Boolean {
        if (failed || viewWidth <= 0 || viewHeight <= 0) return false
        val width = image.width
        val height = image.height
        val planes = image.planes
        if (width <= 0 || height <= 0 || planes.size < 3) return false

        if (!ensureEglContext()) {
            return false
        }

        if (boundGeneration != surfaceGeneration || eglSurface === EGL14.EGL_NO_SURFACE) {
            destroySurface()
            if (!createSurface(surfaceTexture)) {
                return false
            }
            boundGeneration = surfaceGeneration
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            Log.w(TAG, "eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            destroySurface()
            return false
        }

        try {
            if (program == 0 && !initGlResources()) {
                failed = true
                return false
            }

            val cw = (width + 1) / 2
            val ch = (height + 1) / 2
            ensureTextures(width, height, cw, ch)

            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            uploadPlane(
                texId = texIds[0],
                plane = planes[0],
                planeW = width,
                planeH = height,
                scratchIndex = 0,
            )
            uploadPlane(
                texId = texIds[1],
                plane = planes[1],
                planeW = cw,
                planeH = ch,
                scratchIndex = 1,
            )
            uploadPlane(
                texId = texIds[2],
                plane = planes[2],
                planeW = cw,
                planeH = ch,
                scratchIndex = 2,
            )
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)

            if (width != lastFrameW || height != lastFrameH ||
                viewWidth != lastViewW || viewHeight != lastViewH ||
                rotationDegrees != lastRotation
            ) {
                updateVertices(width, height, rotationDegrees, viewWidth, viewHeight)
                lastFrameW = width
                lastFrameH = height
                lastViewW = viewWidth
                lastViewH = viewHeight
                lastRotation = rotationDegrees
            }

            GLES30.glViewport(0, 0, viewWidth, viewHeight)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

            GLES30.glUseProgram(program)
            setColorUniforms(colorMatrix, fullRange)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
            GLES30.glUniform1i(locTexY, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[1])
            GLES30.glUniform1i(locTexU, 1)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[2])
            GLES30.glUniform1i(locTexV, 2)

            vertexBuffer.position(0)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

            vertexBuffer.position(2)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisableVertexAttribArray(1)

            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                Log.w(TAG, "eglSwapBuffers failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                destroySurface()
                return false
            }
            return true
        } finally {
            // Always release the context/surface from the current thread so another RediScanPreview
            // thread (after a resolution switch) can bind and reuse or destroy them cleanly.
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (failed) {
                release()
            }
        }
    }

    /**
     * Pre-warms EGL context, window surface, and shader program so Frame #1 does not pay
     * shader-compile or EGL-init latency. Always unbinds EGL in `finally`.
     */
    fun prewarm(
        surfaceTexture: SurfaceTexture,
        surfaceGeneration: Long,
        viewWidth: Int,
        viewHeight: Int,
    ): Boolean {
        if (failed || viewWidth <= 0 || viewHeight <= 0) return false
        if (!ensureEglContext()) return false

        if (boundGeneration != surfaceGeneration || eglSurface === EGL14.EGL_NO_SURFACE) {
            destroySurface()
            if (!createSurface(surfaceTexture)) return false
            boundGeneration = surfaceGeneration
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            Log.w(TAG, "prewarm eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            destroySurface()
            return false
        }

        try {
            if (program == 0 && !initGlResources()) {
                failed = true
                return false
            }
            GLES30.glViewport(0, 0, viewWidth, viewHeight)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        } finally {
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (failed) {
                release()
            }
        }
    }

    /** Disconnects the current [EGLSurface] from `SurfaceTexture` while keeping the context warm. */
    fun destroySurfaceOnly() {
        destroySurface()
    }

    /** Releases all EGL/GLES resources. Safe from any thread serialized by `surfaceLock`. */
    fun release() {
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
            if (program != 0 && eglContext !== EGL14.EGL_NO_CONTEXT) {
                val targetSurface = eglSurface
                if (EGL14.eglMakeCurrent(eglDisplay, targetSurface, targetSurface, eglContext)) {
                    GLES30.glDeleteProgram(program)
                    GLES30.glDeleteTextures(3, texIds, 0)
                }
            }
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface !== EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
            }
            if (eglContext !== EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
            }
            // Do NOT call EGL14.eglTerminate(eglDisplay) on EGL_DEFAULT_DISPLAY — it tears down
            // the shared process-wide display used by other GL/HWUI/LiteRT OpenCL clients.
        }
        forgetHandles()
    }

    private fun forgetHandles() {
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglConfig = null
        eglSurface = EGL14.EGL_NO_SURFACE
        boundGeneration = -1L
        program = 0
        texIds[0] = 0
        texIds[1] = 0
        texIds[2] = 0
        texWidth = 0
        texHeight = 0
        texChromaW = 0
        texChromaH = 0
        lastFrameW = 0
        lastFrameH = 0
        lastViewW = 0
        lastViewH = 0
        lastRotation = -1
    }

    private fun ensureEglContext(): Boolean {
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY && eglContext !== EGL14.EGL_NO_CONTEXT) return true
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display === EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false

        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT or 0x0040, // EGL_OPENGL_ES3_BIT_KHR
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
            EGL14.eglTerminate(display)
            return false
        }
        val config = configs[0] ?: return false
        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE,
        )
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        if (context === EGL14.EGL_NO_CONTEXT) {
            EGL14.eglTerminate(display)
            return false
        }
        eglDisplay = display
        eglConfig = config
        eglContext = context
        return true
    }

    private fun createSurface(surfaceTexture: SurfaceTexture): Boolean {
        val config = eglConfig ?: return false
        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        val surface = try {
            EGL14.eglCreateWindowSurface(eglDisplay, config, surfaceTexture, surfaceAttribs, 0)
        } catch (t: Throwable) {
            Log.w(TAG, "eglCreateWindowSurface threw: ${t.message}")
            EGL14.EGL_NO_SURFACE
        }
        if (surface === EGL14.EGL_NO_SURFACE) return false
        eglSurface = surface
        return true
    }

    private fun destroySurface() {
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY && eglSurface !== EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        boundGeneration = -1L
    }

    private fun initGlResources(): Boolean {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        if (vs == 0) return false
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return false
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glBindAttribLocation(prog, 0, "aPos")
        GLES30.glBindAttribLocation(prog, 1, "aTexCoord")
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        val linked = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            Log.w(TAG, "Shader link failed: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return false
        }
        program = prog
        locTexY = GLES30.glGetUniformLocation(prog, "uTexY")
        locTexU = GLES30.glGetUniformLocation(prog, "uTexU")
        locTexV = GLES30.glGetUniformLocation(prog, "uTexV")
        locYOffset = GLES30.glGetUniformLocation(prog, "uYOffset")
        locYScale = GLES30.glGetUniformLocation(prog, "uYScale")
        locRV = GLES30.glGetUniformLocation(prog, "uRV")
        locGU = GLES30.glGetUniformLocation(prog, "uGU")
        locGV = GLES30.glGetUniformLocation(prog, "uGV")
        locBU = GLES30.glGetUniformLocation(prog, "uBU")

        GLES30.glGenTextures(3, texIds, 0)
        for (id in texIds) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        return true
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.w(TAG, "Shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun ensureTextures(w: Int, h: Int, cw: Int, ch: Int) {
        if (w == texWidth && h == texHeight && cw == texChromaW && ch == texChromaH) return
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[1])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, cw, ch, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[2])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, cw, ch, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null)
        texWidth = w
        texHeight = h
        texChromaW = cw
        texChromaH = ch
    }

    private fun uploadPlane(
        texId: Int,
        plane: Image.Plane,
        planeW: Int,
        planeH: Int,
        scratchIndex: Int,
    ) {
        val src = plane.buffer.slice()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val minRequiredBytes = rowStride * (planeH - 1) + planeW

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        if (pixelStride == 1 && src.remaining() >= minRequiredBytes) {
            val unpackRowLen = if (rowStride == planeW) 0 else rowStride
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, unpackRowLen)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0, planeW, planeH,
                GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, src,
            )
            return
        }

        val needed = planeW * planeH
        val dst = ensureScratch(scratchIndex, needed)
        dst.clear()
        val nativeCopied = if (src.isDirect && dst.isDirect) {
            try {
                NativeImaging.copyYuvPlaneToBuffer(
                    src = src,
                    srcOffset = src.position(),
                    dst = dst,
                    dstOffset = 0,
                    width = planeW,
                    height = planeH,
                    rowStride = rowStride,
                    pixelStride = pixelStride,
                )
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        } else {
            false
        }
        if (!nativeCopied) {
            val srcRowBytes = (planeW - 1) * pixelStride + 1
            if (rowScratch.size < srcRowBytes) rowScratch = ByteArray(srcRowBytes)
            val tmp = rowScratch
            val limit = src.limit()

            if (pixelStride == 1) {
                for (row in 0 until planeH) {
                    val rowStart = row * rowStride
                    val copyLen = minOf(planeW, (limit - rowStart).coerceAtLeast(0))
                    if (copyLen > 0) {
                        src.position(rowStart)
                        src.get(tmp, 0, copyLen)
                        dst.put(tmp, 0, copyLen)
                    }
                    if (copyLen < planeW) {
                        val pad = if (copyLen > 0) tmp[copyLen - 1] else 0
                        repeat(planeW - copyLen) { dst.put(pad) }
                    }
                }
            } else {
                for (row in 0 until planeH) {
                    val rowStart = row * rowStride
                    val avail = (limit - rowStart).coerceAtLeast(0)
                    val readLen = minOf(srcRowBytes, avail)
                    if (readLen > 0) {
                        src.position(rowStart)
                        src.get(tmp, 0, readLen)
                    }
                    var outIdx = row * planeW
                    for (x in 0 until planeW) {
                        val srcOff = x * pixelStride
                        val b = if (srcOff < readLen) tmp[srcOff] else if (readLen > 0) tmp[readLen - 1] else 0
                        dst.put(outIdx++, b)
                    }
                }
            }
        }
        dst.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, planeW, planeH,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, dst,
        )
    }

    private fun ensureScratch(index: Int, size: Int): ByteBuffer {
        val existing = when (index) {
            0 -> yScratch
            1 -> uScratch
            else -> vScratch
        }
        if (existing != null && existing.capacity() >= size) return existing
        val created = ByteBuffer.allocateDirect(size)
        when (index) {
            0 -> yScratch = created
            1 -> uScratch = created
            else -> vScratch = created
        }
        return created
    }

    private fun updateVertices(frameW: Int, frameH: Int, rotationDegrees: Int, viewW: Int, viewH: Int) {
        val matrix = sensorToViewMatrix(frameW, frameH, rotationDegrees, viewW, viewH, cover = false)
        scratchMatrix.set(matrix)
        // Triangle strip order: TL(0,0), TR(w,0), BL(0,h), BR(w,h)
        sensorCorners[0] = 0f; sensorCorners[1] = 0f
        sensorCorners[2] = frameW.toFloat(); sensorCorners[3] = 0f
        sensorCorners[4] = 0f; sensorCorners[5] = frameH.toFloat()
        sensorCorners[6] = frameW.toFloat(); sensorCorners[7] = frameH.toFloat()
        scratchMatrix.mapPoints(viewCorners, sensorCorners)

        val invW = 2f / viewW.toFloat()
        val invH = 2f / viewH.toFloat()
        // Vertex 0: TL -> uv(0,0)
        vertexData[0] = viewCorners[0] * invW - 1f
        vertexData[1] = 1f - viewCorners[1] * invH
        vertexData[2] = 0f; vertexData[3] = 0f
        // Vertex 1: TR -> uv(1,0)
        vertexData[4] = viewCorners[2] * invW - 1f
        vertexData[5] = 1f - viewCorners[3] * invH
        vertexData[6] = 1f; vertexData[7] = 0f
        // Vertex 2: BL -> uv(0,1)
        vertexData[8] = viewCorners[4] * invW - 1f
        vertexData[9] = 1f - viewCorners[5] * invH
        vertexData[10] = 0f; vertexData[11] = 1f
        // Vertex 3: BR -> uv(1,1)
        vertexData[12] = viewCorners[6] * invW - 1f
        vertexData[13] = 1f - viewCorners[7] * invH
        vertexData[14] = 1f; vertexData[15] = 1f

        vertexBuffer.position(0)
        vertexBuffer.put(vertexData)
    }

    /** Matches core/imaging/src/main/cpp/yuv_colour.h fixed-point coefficients exactly. */
    private fun setColorUniforms(colorMatrix: Int, fullRange: Boolean) {
        if (colorMatrix == 709) {
            if (fullRange) {
                GLES30.glUniform1f(locYOffset, 0f)
                GLES30.glUniform1f(locYScale, 256f / 256f)
                GLES30.glUniform1f(locRV, 403f / 256f)
                GLES30.glUniform1f(locGU, 48f / 256f)
                GLES30.glUniform1f(locGV, 120f / 256f)
                GLES30.glUniform1f(locBU, 475f / 256f)
            } else {
                GLES30.glUniform1f(locYOffset, 16f / 255f)
                GLES30.glUniform1f(locYScale, 298f / 256f)
                GLES30.glUniform1f(locRV, 459f / 256f)
                GLES30.glUniform1f(locGU, 55f / 256f)
                GLES30.glUniform1f(locGV, 136f / 256f)
                GLES30.glUniform1f(locBU, 541f / 256f)
            }
        } else {
            if (fullRange) {
                GLES30.glUniform1f(locYOffset, 0f)
                GLES30.glUniform1f(locYScale, 256f / 256f)
                GLES30.glUniform1f(locRV, 359f / 256f)
                GLES30.glUniform1f(locGU, 88f / 256f)
                GLES30.glUniform1f(locGV, 183f / 256f)
                GLES30.glUniform1f(locBU, 454f / 256f)
            } else {
                GLES30.glUniform1f(locYOffset, 16f / 255f)
                GLES30.glUniform1f(locYScale, 298f / 256f)
                GLES30.glUniform1f(locRV, 409f / 256f)
                GLES30.glUniform1f(locGU, 100f / 256f)
                GLES30.glUniform1f(locGV, 208f / 256f)
                GLES30.glUniform1f(locBU, 516f / 256f)
            }
        }
    }

    private companion object {
        const val TAG = "YuvGlPreviewRenderer"

        const val VERTEX_SHADER = """#version 300 es
            in vec2 aPos;
            in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """

        const val FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            in highp vec2 vTexCoord;
            out vec4 outColor;
            uniform sampler2D uTexY;
            uniform sampler2D uTexU;
            uniform sampler2D uTexV;
            uniform float uYOffset;
            uniform float uYScale;
            uniform float uRV;
            uniform float uGU;
            uniform float uGV;
            uniform float uBU;
            void main() {
                float y = (texture(uTexY, vTexCoord).r - uYOffset) * uYScale;
                float cb = texture(uTexU, vTexCoord).r - 0.5019608;
                float cr = texture(uTexV, vTexCoord).r - 0.5019608;
                vec3 rgb = vec3(
                    y + uRV * cr,
                    y - uGU * cb - uGV * cr,
                    y + uBU * cb
                );
                outColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
            }
        """
    }
}
