package com.redisense.rediscan.sync.gdrive

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface DriveWarmupEntryPoint {
    fun okHttpClient(): OkHttpClient
    fun driveAuthRepository(): DriveAuthRepository
}

/**
 * Two real, otherwise-Main-thread costs, both triggered the moment anything
 * needing [GoogleDriveProvider]/[DriveAuthRepository] is first constructed
 * (e.g. `DriveSyncViewModel`, built on Main by Hilt's ViewModel factory):
 * building the first [OkHttpClient] (`Platform.newSSLContext`, ~1s), and
 * [DriveAuthRepository]'s first `SharedPreferences` disk touch (its own
 * `isConnected()` read, called from `DriveSyncViewModel`'s field
 * initializer). `Context` in, `Unit` out on purpose — keeps both types
 * contained to this module; callers (`RediScanApp`) never need to import
 * either.
 */
object DriveWarmup {
    fun prewarm(context: Context) {
        Thread {
            val entryPoint = EntryPointAccessors.fromApplication(context, DriveWarmupEntryPoint::class.java)
            entryPoint.okHttpClient()
            entryPoint.driveAuthRepository().isConnected()
        }.start()
    }
}
