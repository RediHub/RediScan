package com.redisense.rediscan.feature.capture

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight 3D gyroscope homography predictor (H = K * R_delta^T * K^-1) that projects
 * the last neural document quad forward at 60-90 fps between neural frames.
 */
internal object GyroQuadTracker {
    private const val MAX_ANGLE_RAD = 0.4363323f // 25 degrees safety clamp
    private const val FOCAL_RATIO = 0.85f        // ~24-26mm equiv smartphone main lens

    /** Integrates angular velocity (rad/s) over dt (seconds) into unit quaternion [w, x, y, z]. */
    fun integrate(q: FloatArray, wx: Float, wy: Float, wz: Float, dt: Float): FloatArray {
        if (dt <= 0f || dt > 0.08f) return q
        val omega = sqrt(wx * wx + wy * wy + wz * wz)
        if (!omega.isFinite() || omega < 1e-5f) return q
        val halfTheta = 0.5f * omega * dt
        val s = sin(halfTheta) / omega
        val dw = cos(halfTheta)
        val dx = wx * s
        val dy = wy * s
        val dz = wz * s
        // q_new = q * dq
        val nw = q[0] * dw - q[1] * dx - q[2] * dy - q[3] * dz
        val nx = q[0] * dx + q[1] * dw + q[2] * dz - q[3] * dy
        val ny = q[0] * dy - q[1] * dz + q[2] * dw + q[3] * dx
        val nz = q[0] * dz + q[1] * dy - q[2] * dx + q[3] * dw
        val norm = sqrt(nw * nw + nx * nx + ny * ny + nz * nz)
        if (!norm.isFinite() || norm < 1e-6f) return floatArrayOf(1f, 0f, 0f, 0f)
        val inv = 1f / norm
        return floatArrayOf(nw * inv, nx * inv, ny * inv, nz * inv)
    }

    /**
     * Warps 4 upright view-space corners [x0,y0, x1,y1, x2,y2, x3,y3] in-place using
     * the device's gyro rotation between [anchorQuat] and [currentQuat].
     * Returns true if warped, false if rotation is outside safe bounds.
     */
    fun projectViewQuad(
        pts: FloatArray,
        viewWidth: Float,
        viewHeight: Float,
        anchorQuat: FloatArray,
        currentQuat: FloatArray,
    ): Boolean {
        if (pts.size < 8 || anchorQuat.size < 4 || currentQuat.size < 4) return false
        if (viewWidth < 16f || viewHeight < 16f) return false

        // q_rel = conj(currentQuat) * anchorQuat -> maps anchor device ray into current device frame
        val cw = currentQuat[0]; val cx = -currentQuat[1]; val cy = -currentQuat[2]; val cz = -currentQuat[3]
        val aw = anchorQuat[0]; val ax = anchorQuat[1]; val ay = anchorQuat[2]; val az = anchorQuat[3]
        val w = cw * aw - cx * ax - cy * ay - cz * az
        val x = cw * ax + cx * aw + cy * az - cz * ay
        val y = cw * ay - cx * az + cy * aw + cz * ax
        val z = cw * az + cx * ay - cy * ax + cz * aw

        val absW = kotlin.math.abs(w).coerceIn(0f, 1f)
        val angle = 2f * acos(absW)
        if (!angle.isFinite() || angle > MAX_ANGLE_RAD) return false
        if (angle < 1e-4f) return true

        // 3x3 rotation matrix from unit quaternion (w, x, y, z)
        val r00 = 1f - 2f * (y * y + z * z)
        val r01 = 2f * (x * y - w * z)
        val r02 = 2f * (x * z + w * y)
        val r10 = 2f * (x * y + w * z)
        val r11 = 1f - 2f * (x * x + z * z)
        val r12 = 2f * (y * z - w * x)
        val r20 = 2f * (x * z - w * y)
        val r21 = 2f * (y * z + w * x)
        val r22 = 1f - 2f * (x * x + y * y)

        val f = maxOf(viewWidth, viewHeight) * FOCAL_RATIO
        val halfW = viewWidth * 0.5f
        val halfH = viewHeight * 0.5f
        val out = FloatArray(8)
        for (i in 0 until 4) {
            // Upright view pixel (u right, v down) -> device ray (+X right, +Y up, -Z forward)
            val rx = (pts[i * 2] - halfW) / f
            val ry = -(pts[i * 2 + 1] - halfH) / f
            val rz = -1f
            val nx = r00 * rx + r01 * ry + r02 * rz
            val ny = r10 * rx + r11 * ry + r12 * rz
            val nz = r20 * rx + r21 * ry + r22 * rz
            if (nz >= -0.15f) return false
            val invNegZ = -1f / nz
            out[i * 2] = halfW + f * nx * invNegZ
            out[i * 2 + 1] = halfH - f * ny * invNegZ
        }
        System.arraycopy(out, 0, pts, 0, 8)
        return true
    }
}
