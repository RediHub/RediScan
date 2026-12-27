package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.sync.SyncProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves the currently-connected [SyncProvider] from Hilt's `@IntoMap`
 * multibinding (contributed by each adapter module's `@Binds @IntoMap
 * @StringKey(...)`) using [ActiveProviderStore]'s persisted choice. A third
 * provider = write an adapter + one `@Binds` line, nothing here changes.
 */
@Singleton
class ActiveSyncProviderResolver @Inject constructor(
    private val providers: Map<String, @JvmSuppressWildcards SyncProvider>,
    private val activeProviderStore: ActiveProviderStore,
) {
    fun current(): SyncProvider? = activeProviderStore.activeProviderId()?.let { providers[it] }
}
