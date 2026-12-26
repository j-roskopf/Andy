package com.joetr.andy.mobile.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

object VncReachability {
    suspend fun probe(host: String, port: Int, timeoutMs: Long = 2_500): HostStatus =
        withContext(Dispatchers.IO) {
            val banner = probeRfbBanner(host, port, timeoutMs)
            if (banner != null) {
                val isApple = banner.startsWith("RFB 003.889")
                HostStatus(
                    reachability = HostReachability.VncOpen,
                    message = if (isApple) {
                        "Mac Screen Sharing (RFB 3.889) on $host:$port"
                    } else {
                        "VNC listening on $host:$port"
                    },
                    isAppleServer = isApple,
                )
            } else {
                HostStatus(
                    reachability = HostReachability.Unreachable,
                    message = "Nothing answered on $host:$port — enable Screen Sharing / start a VNC server, and stay on Tailscale.",
                )
            }
        }

    /**
     * Connects briefly to [host]:[port] and reads the 12-byte RFB server version banner.
     * Returns the banner string (e.g. `"RFB 003.889\n"`), `""` if TCP connected without a banner,
     * or `null` if unreachable.
     */
    suspend fun probeRfbBanner(host: String, port: Int, timeoutMs: Long = 2_500): String? =
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(timeoutMs) {
                runCatching {
                    Socket().use { socket ->
                        socket.tcpNoDelay = true
                        socket.connect(InetSocketAddress(host, port), timeoutMs.toInt())
                        socket.soTimeout = timeoutMs.toInt().coerceAtMost(1_500)
                        val buf = ByteArray(12)
                        val read = runCatching {
                            DataInputStream(socket.getInputStream()).readFully(buf)
                            buf.decodeToString()
                        }.getOrDefault("")
                        read
                    }
                }.getOrNull()
            }
        }
}
