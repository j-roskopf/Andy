// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopTransport/Sources/RemoteDesktopTransport/TCPByteStream.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin over java.net.Socket instead of Network.framework. No
// SOCKS or PAC proxy (the connection is always direct), no Local Network prompt and no isMetered.
// The connected peer is the InetAddress the socket reached. Addresses a name resolves to are tried
// in turn instead of Network.framework's racing. Cancelling a blocked call closes the socket.
package dev.sebastiano.geppetto.session.transport

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.Proxy
import java.net.Socket
import java.net.SocketException
import java.net.SocketOption
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A TCP connection as a [ByteStream]. */
class TcpByteStream private constructor(
    private val socket: Socket,
    /**
     * The address the connection reached. Of the addresses a name resolves to, this is the one TCP
     * got through to, so datagrams for the same machine should go there. An IPv6 link-local address
     * keeps its scope (the interface it was reached on).
     */
    val connectedPeer: InetAddress,
    /** The port the connection reached. */
    val connectedPort: Int,
    private val dispatcher: CoroutineDispatcher,
) : ByteStream {
    private val input: InputStream = socket.getInputStream()
    private val output: OutputStream = socket.getOutputStream()
    private val writeLock = Any()
    private val isClosed = AtomicBoolean(false)

    companion object {
        /**
         * Waits before each new attempt when the first finds no usable path: the first packet to an
         * on-demand VPN (Tailscale, say) wakes the tunnel before any route through it exists.
         */
        internal val redialDelays: List<Duration> = listOf(1.seconds, 2.seconds)

        /**
         * Keepalive: first probe after 30 s of silence, then every 10 s, giving up after 6, so a
         * vanished peer is found within about 90 s rather than the system's ~11 minutes. Not shorter:
         * rootshell-vnc found 15 s / 5 s / 3 ended healthy idle sessions over power-saving Wi-Fi.
         * Screen Sharing is never silent that long: the Mac's status heartbeat comes every 2.1 s.
         */
        internal const val KEEPALIVE_IDLE = 30
        internal const val KEEPALIVE_INTERVAL = 10
        internal const val KEEPALIVE_COUNT = 6

        /**
         * Connects to [endpoint], failing after [timeout]. The 30 s default covers waking a sleeping
         * Mac with "Wake for network access": it accepts only once fully awake, 9–11 s after the first
         * attempt (measured, macOS 15.6); rootshell allows 3 × 10 s.
         */
        suspend fun connect(
            endpoint: Endpoint,
            timeout: Duration = 30.seconds,
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): TcpByteStream {
            if (endpoint.port.toInt() == 0) throw TransportException.Unreachable("invalid port ${endpoint.port}")
            val deadline = TimeSource.Monotonic.markNow() + timeout
            var redials = 0
            while (true) {
                try {
                    return dial(endpoint, deadline, dispatcher)
                } catch (failure: TransportException.Unreachable) {
                    // The path is unusable: wait and try again, as Network.framework's waiting state does.
                    val pause = redialDelays.getOrNull(redials++) ?: throw failure
                    if ((deadline - pause).hasPassedNow()) throw failure
                    delay(pause)
                }
            }
        }

        private suspend fun dial(endpoint: Endpoint, deadline: TimeSource.Monotonic.ValueTimeMark, dispatcher: CoroutineDispatcher): TcpByteStream {
            val addresses = withContext(dispatcher) {
                try {
                    InetAddress.getAllByName(endpoint.host).toList()
                } catch (error: UnknownHostException) {
                    throw TransportException.Unreachable("name lookup failed (${error.message})")
                } catch (error: SecurityException) {
                    throw TransportException.LocalNetworkDenied()
                }
            }
            var lastFailure: TransportException = TransportException.TimedOut()
            for ((index, address) in addresses.withIndex()) {
                val remaining = -deadline.elapsedNow()
                if (!remaining.isPositive()) throw TransportException.TimedOut()
                // Every address but the last gets a share of the time, so one that swallows packets
                // does not use up the attempt.
                val budget = if (index == addresses.lastIndex) remaining else minOf(remaining, 5.seconds)
                val socket = Socket(Proxy.NO_PROXY)
                try {
                    configure(socket)
                    blocking(socket, dispatcher) {
                        socket.connect(InetSocketAddress(address, endpoint.port.toInt()), budget.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
                    }
                    val peer = socket.remoteSocketAddress as InetSocketAddress
                    return TcpByteStream(socket, peer.address, peer.port, dispatcher)
                } catch (error: CancellationException) {
                    closeQuietly(socket)
                    throw error
                } catch (error: IOException) {
                    closeQuietly(socket)
                    lastFailure = map(error)
                }
            }
            throw lastFailure
        }

        private fun configure(socket: Socket) {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            // The keepalive timings are JDK extensions; Android and older runtimes keep the system's.
            runCatching {
                val options = Class.forName("jdk.net.ExtendedSocketOptions")

                @Suppress("UNCHECKED_CAST")
                fun option(name: String) = options.getField(name).get(null) as SocketOption<Int>
                socket.setOption(option("TCP_KEEPIDLE"), KEEPALIVE_IDLE)
                socket.setOption(option("TCP_KEEPINTERVAL"), KEEPALIVE_INTERVAL)
                socket.setOption(option("TCP_KEEPCOUNT"), KEEPALIVE_COUNT)
            }
        }

        /** Runs a blocking socket call on [dispatcher]; cancelling the caller closes the socket, which ends the call. */
        private suspend fun <T> blocking(socket: Socket, dispatcher: CoroutineDispatcher, block: () -> T): T = coroutineScope {
            // The outcome is caught inside, so a failure of the call stays the call's and does not
            // cancel this scope.
            val work = async(dispatcher) { runCatching { block() } }
            val outcome = try {
                work.await()
            } catch (error: CancellationException) {
                closeQuietly(socket)
                throw error
            }
            outcome.getOrThrow()
        }

        private fun closeQuietly(socket: Socket) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }

        internal fun map(error: IOException): TransportException = when (error) {
            is SocketTimeoutException -> TransportException.TimedOut()
            is UnknownHostException -> TransportException.Unreachable("name lookup failed (${error.message})")
            is NoRouteToHostException, is ConnectException, is PortUnreachableException ->
                TransportException.Unreachable(error.message ?: error.javaClass.simpleName)
            // A reset and a broken pipe come from the other end. Anything else is this device's own network:
            // Android ends the sockets of a network that goes away with "Software caused connection abort".
            is SocketException -> {
                val fromPeer = listOf("reset", "broken pipe", "socket closed").any { error.message.orEmpty().contains(it, ignoreCase = true) }
                if (fromPeer) TransportException.Closed() else TransportException.Broken()
            }
            else -> TransportException.Other(error.message ?: error.javaClass.simpleName)
        }
    }

    override suspend fun read(maxLength: Int): ByteArray? {
        val buffer = ByteArray(maxOf(1, maxLength))
        val count = try {
            blocking(socket, dispatcher) { input.read(buffer) }
        } catch (error: IOException) {
            throw if (isClosed.get()) TransportException.Closed() else map(error)
        }
        if (count < 0) return null
        return if (count == buffer.size) buffer else buffer.copyOf(count)
    }

    override suspend fun write(data: ByteArray) {
        if (data.isEmpty()) return
        try {
            // One call to the socket's write, never split here: Apple's SRP login needs the type
            // byte and message 1 to leave together.
            blocking(socket, dispatcher) { synchronized(writeLock) { output.write(data) } }
        } catch (error: IOException) {
            throw if (isClosed.get()) TransportException.Closed() else map(error)
        }
    }

    override suspend fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        closeQuietly(socket)
    }
}
