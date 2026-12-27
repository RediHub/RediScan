package com.redisense.rediscan.app

import com.redisense.rediscan.core.data.AppUpdatePort
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AppUpdateModule {
    @Binds
    @Singleton
    abstract fun bindAppUpdatePort(impl: AppUpdateManager): AppUpdatePort
}
