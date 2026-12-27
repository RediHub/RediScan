package com.redisense.rediscan.sync.gdrive

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NetworkTransportDetector @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun current(): NetworkTransport {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkTransport.OTHER
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return NetworkTransport.OTHER
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            else -> NetworkTransport.OTHER
        }
    }
}
