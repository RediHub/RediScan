package com.redisense.rediscan.sync.gdrive

import android.net.TrafficStats
import com.redisense.rediscan.core.sync.SyncProvider
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import javax.net.SocketFactory
import okhttp3.OkHttpClient

/**
 * StrictMode's detectUntaggedSockets fires on any socket OkHttp opens
 * without a TrafficStats tag. An interceptor alone doesn't cover it: OkHttp
 * 5's dual-stack "happy eyeballs" connector ([okhttp3.internal.connection
 * .FastFallbackExchangeFinder]) races IPv4/IPv6 connects on its own
 * TaskRunner background threads, outside any interceptor's thread context.
 * Tagging at the actual socket-creation call — wherever it happens to run —
 * is the only place that's guaranteed to see the real creating thread.
 */
private class TaggingSocketFactory(private val delegate: SocketFactory) : SocketFactory() {
    override fun createSocket(): Socket = tag(delegate.createSocket())
    override fun createSocket(host: String, port: Int): Socket = tag(delegate.createSocket(host, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        tag(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress, port: Int): Socket = tag(delegate.createSocket(host, port))
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        tag(delegate.createSocket(address, port, localAddress, localPort))

    private fun tag(socket: Socket): Socket {
        TrafficStats.setThreadStatsTag(1)
        TrafficStats.tagSocket(socket)
        return socket
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DriveGdriveModule {
    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .socketFactory(TaggingSocketFactory(SocketFactory.getDefault()))
            .build()
}

// @Binds needs an abstract declaration — can't live in DriveGdriveModule's object above.
@Module
@InstallIn(SingletonComponent::class)
abstract class DriveProviderBindingModule {
    @Binds
    @IntoMap
    @StringKey(GDRIVE_PROVIDER_ID)
    abstract fun bindGoogleDriveProvider(impl: GoogleDriveProvider): SyncProvider
}
