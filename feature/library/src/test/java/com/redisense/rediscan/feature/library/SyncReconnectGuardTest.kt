package com.redisense.rediscan.feature.library

import com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID
import com.redisense.rediscan.sync.webdav.NEXTCLOUD_PROVIDER_ID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncReconnectGuardTest {

    @Test
    fun sameProviderReconnectClearsPauseWithoutReactivating() = runBlocking {
        var activated = 0
        var cleared = 0
        activateOrClearPause(
            targetProviderId = GDRIVE_PROVIDER_ID,
            currentProviderId = GDRIVE_PROVIDER_ID,
            onActivate = { activated++ },
            onClearPause = { cleared++ },
        )
        assertEquals(0, activated)
        assertEquals(1, cleared)
    }

    @Test
    fun firstConnectActivatesProvider() = runBlocking {
        var activated = 0
        var cleared = 0
        activateOrClearPause(
            targetProviderId = GDRIVE_PROVIDER_ID,
            currentProviderId = null,
            onActivate = { activated++ },
            onClearPause = { cleared++ },
        )
        assertEquals(1, activated)
        assertEquals(0, cleared)
    }

    @Test
    fun switchingProvidersActivatesNewProvider() = runBlocking {
        var activated = 0
        var cleared = 0
        activateOrClearPause(
            targetProviderId = NEXTCLOUD_PROVIDER_ID,
            currentProviderId = GDRIVE_PROVIDER_ID,
            onActivate = { activated++ },
            onClearPause = { cleared++ },
        )
        assertEquals(1, activated)
        assertEquals(0, cleared)
    }
}
