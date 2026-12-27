package com.redisense.rediscan.core.imaging

import android.content.res.AssetManager

/**
 * Stub model loader for source-available builds.
 *
 * Proprietary trained neural network weights are not distributed in this
 * repository, so these methods return unavailable/no-op results.
 */
object NativeModelVault {
    /** Returns -1 because proprietary neural model assets are not included in source builds. */
    fun openModelMemfd(assetManager: AssetManager, assetName: String): Int = -1

    /** Returns false because proprietary neural model assets are not included in source builds. */
    fun decryptModelToFile(
        assetManager: AssetManager,
        assetName: String,
        outPath: String,
    ): Boolean = false

    /** No-op stub. */
    fun rewindFd(fd: Int) = Unit

    /** No-op stub. */
    fun closeFd(fd: Int) = Unit
}
