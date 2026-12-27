package com.redisense.rediscan.sync.webdav

import android.net.TrafficStats
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * StrictMode's detectUntaggedSockets fires on any socket OkHttp opens
 * without a TrafficStats tag. Shared by every `OkHttpClient` this module
 * builds — `WebDavRestClient`'s per-connection client AND
 * `NextcloudAuthRepository`'s probe/connect-flow client (a real
 * `UntaggedSocketViolation` was caught here when the latter built its own
 * client without this factory, confirmed on-device).
 */
internal class TaggingSocketFactory(private val delegate: SocketFactory) : SocketFactory() {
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
