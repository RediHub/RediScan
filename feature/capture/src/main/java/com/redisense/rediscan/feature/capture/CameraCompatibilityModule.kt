package com.redisense.rediscan.feature.capture

import com.redisense.rediscan.core.data.CameraCompatibilityService
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class CameraCompatibilityModule {
    @Binds
    abstract fun compatibilityService(controller: CameraController): CameraCompatibilityService
}
