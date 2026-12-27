package com.redisense.rediscan.sync.webdav

import com.redisense.rediscan.core.sync.SyncProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey

/**
 * The `@Binds @IntoMap` seam every future third provider reuses (see
 * `sync/gdrive`'s `DriveProviderBindingModule` for the Drive equivalent).
 * No base `OkHttpClient` `@Provides` here — unlike Drive's fixed-host bean,
 * [WebDavRestClient] builds/rebuilds its own per-connection client
 * internally, since the server URL and pinned cert can change at runtime.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class WebDavModule {
    @Binds
    @IntoMap
    @StringKey(NEXTCLOUD_PROVIDER_ID)
    abstract fun bindWebDavProvider(impl: WebDavProvider): SyncProvider
}
