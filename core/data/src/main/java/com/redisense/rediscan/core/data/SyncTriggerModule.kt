package com.redisense.rediscan.core.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

// @Binds needs an abstract declaration.
@Module
@InstallIn(SingletonComponent::class)
abstract class SyncTriggerModule {
    @Binds
    abstract fun bindSyncTrigger(impl: WorkManagerSyncTrigger): SyncTrigger
}
