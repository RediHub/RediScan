package com.redisense.rediscan.sync.webdav

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface NextcloudWarmupEntryPoint {
    fun nextcloudAuthRepository(): NextcloudAuthRepository
}

/** Mirrors DriveWarmup — first Tink AEAD `SharedPreferences` disk/keystore touch off Main. */
object NextcloudWarmup {
    fun prewarm(context: Context) {
        Thread {
            val entryPoint = EntryPointAccessors.fromApplication(context, NextcloudWarmupEntryPoint::class.java)
            entryPoint.nextcloudAuthRepository().isConnected()
        }.start()
    }
}
