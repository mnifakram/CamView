package com.camviewtv.player

import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Sockets for the RTSP control connection to a camera.
 *
 * - Connects with a bounded time. The platform default can block for over a minute when a camera
 *   is switched off, leaving its tile on "Connecting…" instead of reporting it.
 * - Reads through [RtspMessageNormalizingInputStream], which repairs malformed line endings some
 *   cameras (Reolink) send in their stream description before the player parses it.
 */
class CameraSocketFactory(private val connectTimeoutMs: Int) : SocketFactory() {

    override fun createSocket(): Socket = CameraSocket()

    override fun createSocket(host: String, port: Int): Socket = connect(InetSocketAddress(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connect(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket = connect(InetSocketAddress(host, port))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connect(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))

    private fun connect(remote: InetSocketAddress, local: InetSocketAddress? = null): Socket {
        val socket = CameraSocket()
        try {
            if (local != null) socket.bind(local)
            socket.connect(remote, connectTimeoutMs)
        } catch (e: Exception) {
            socket.close()
            throw e
        }
        return socket
    }

    private class CameraSocket : Socket() {
        private var input: InputStream? = null

        @Synchronized
        override fun getInputStream(): InputStream =
            input ?: RtspMessageNormalizingInputStream(super.getInputStream()).also { input = it }
    }
}
