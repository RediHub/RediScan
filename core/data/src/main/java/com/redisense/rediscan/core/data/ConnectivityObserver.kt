package com.redisense.rediscan.core.data

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.stateIn

/**
 * Observable sibling of RediScanApp's fire-and-forget
 * `registerDefaultNetworkCallback` — same API, exposed as state instead of a
 * one-shot side effect, for the "Offline · N changes pending" status line.
 */
@Singleton
class ConnectivityObserver @Inject constructor(
    @ApplicationContext context: android.content.Context,
) {
    private val scope = CoroutineScope(SupervisorJob())

    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)

    private fun checkOnline(): Boolean =
        connectivityManager.activeNetwork
            ?.let(connectivityManager::getNetworkCapabilities)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    val isOnline: StateFlow<Boolean> = callbackFlow {
        trySend(checkOnline())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(checkOnline())
            }

            override fun onLost(network: Network) {
                trySend(checkOnline())
            }
        }
        connectivityManager.registerDefaultNetworkCallback(callback)
        awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
    }.stateIn(scope, SharingStarted.Eagerly, initialValue = checkOnline())
}
