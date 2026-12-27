package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.storage.DeviceIdRepository
import com.redisense.rediscan.core.sync.BlobPort
import com.redisense.rediscan.core.sync.HlcClock
import com.redisense.rediscan.core.sync.OpLogPort
import com.redisense.rediscan.core.sync.SystemDeviceClock
import com.redisense.rediscan.core.sync.TrustedClock
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Local mutations ([ScanLibraryRepository]) and remote pulls ([RoomOpLogPort]
 * via `SyncEngine`) must share ONE [HlcClock]/[TrustedClock] instance, not
 * two independently-diverging ones — hence singletons, not per-call-site
 * construction (that was `DriveSyncViewModel`'s old, now-fixed, shape).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SyncCoreModule {
    @Binds
    abstract fun bindOpLogPort(impl: RoomOpLogPort): OpLogPort

    @Binds
    abstract fun bindBlobPort(impl: RoomBlobPort): BlobPort

    companion object {
        @Provides
        @Singleton
        fun provideTrustedClock(): TrustedClock = TrustedClock(SystemDeviceClock)

        @Provides
        @Singleton
        fun provideHlcClock(deviceIdRepository: DeviceIdRepository, trustedClock: TrustedClock): HlcClock =
            HlcClock(deviceIdRepository.deviceId, trustedClock)
    }
}
