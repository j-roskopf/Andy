// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopTransport/Sources/RemoteDesktopTransport/UDPDatagramChannel.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. A java.nio DatagramChannel in blocking mode with a
// dedicated receive thread replaces the BSD socket and its dispatch read source. The peer is an
// InetAddress that is never resolved again. Java exceptions replace errno codes. No service class
// is set (upstream asks Darwin for NET_SERVICE_TYPE_RV, which has no JVM equivalent).
package dev.sebastiano.geppetto.session.transport

import java.io.IOException
import java.net.BindException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.util.logging.Logger
import kotlin.time.TimeSource
import java.nio.channels.DatagramChannel as NioDatagramChannel

internal val transportLog: Logger = Logger.getLogger("dev.sebastiano.geppetto.transport")

/**
 * A connected UDP socket as a [DatagramChannel].
 *
 * A plain socket rather than anything higher level: the media path needs a fixed local port shared
 * with nothing else, a large receive buffer, and arrival times taken as the datagram is read. Each
 * channel has its own receive thread, which blocks in `read` and only hands each datagram on, so
 * nothing else in the process can delay reading the socket.
 */
class UDPDatagramChannel private constructor(
    private val channel: NioDatagramChannel,
    override val localPort: UShort,
    /**
     * The receive buffer the kernel granted, in bytes, as the socket reports it. It can be less
     * than was asked for. Linux reports twice the room it keeps for data.
     */
    val receiveBufferSize: Int,
    private val timeSource: TimeSource.WithComparableMarks,
) : DatagramChannel {
    private val lock = Any()
    private var isClosed = false
    private var isStarted = false
    private var closeReason: TransportException? = null
    private var survived = 0
    private val errorsByKind = HashMap<String, Int>()

    /** Errors from receiving or sending that the channel carried on through. */
    val survivedErrors: Int get() = synchronized(lock) { survived }

    companion object {
        private const val RECEIVE_BUFFER = 65_536

        /** Opens a socket to [peer], bound and connected as [options] ask. */
        fun open(
            peer: InetAddress,
            options: DatagramOptions,
            timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
        ): UDPDatagramChannel {
            val isV6 = peer is Inet6Address
            val channel = try {
                NioDatagramChannel.open(if (isV6) StandardProtocolFamily.INET6 else StandardProtocolFamily.INET)
            } catch (error: IOException) {
                throw TransportException.Other("socket: ${error.message}")
            }
            var succeeded = false
            try {
                // Sessions to two Macs bind the same fixed ports. For connected unicast UDP,
                // SO_REUSEADDR suffices: the kernel delivers by peer, and only a second socket to
                // the same Mac is refused, at connect.
                runCatching { channel.setOption(StandardSocketOptions.SO_REUSEADDR, true) }
                options.receiveBufferSize?.let { wanted ->
                    // A kernel may refuse more than its maximum: step down in small steps until it
                    // agrees. (Linux clamps quietly instead; the size read back below tells.)
                    var size = wanted
                    while (size >= 64 * 1024) {
                        try {
                            channel.setOption(StandardSocketOptions.SO_RCVBUF, size)
                            break
                        } catch (_: IOException) {
                            size -= size / 8
                        }
                    }
                }
                val granted = runCatching { channel.getOption(StandardSocketOptions.SO_RCVBUF) }.getOrDefault(0)

                options.localPort?.let { localPort ->
                    val any = InetAddress.getByName(if (isV6) "::" else "0.0.0.0")
                    try {
                        channel.bind(InetSocketAddress(any, localPort.toInt()))
                    } catch (_: BindException) {
                        throw TransportException.AddressInUse(localPort)
                    } catch (error: IOException) {
                        throw TransportException.Other("bind: ${error.message}")
                    }
                }
                val remote = InetSocketAddress(peer, options.remotePort.toInt())
                try {
                    channel.connect(remote)
                } catch (error: BindException) {
                    // With SO_REUSEADDR the bind succeeds; a duplicate local-and-remote pair fails here.
                    val localPort = options.localPort ?: throw TransportException.Unreachable("connect: ${error.message}")
                    throw TransportException.AddressInUse(localPort)
                } catch (error: IOException) {
                    throw TransportException.Unreachable("connect: ${error.message}")
                }
                val port = (channel.localAddress as? InetSocketAddress)?.port
                    ?: throw TransportException.Other("getsockname: no local address")
                succeeded = true
                val asked = options.receiveBufferSize?.toString() ?: "the default"
                transportLog.fine("UDP $port to ${peer.hostAddress} port ${options.remotePort}: receive buffer $granted bytes, asked for $asked")
                return UDPDatagramChannel(channel, port.toUShort(), granted, timeSource)
            } finally {
                if (!succeeded) runCatching { channel.close() }
            }
        }
    }

    /**
     * Counts an error the channel carries on through, logging the first of each kind and then
     * each time its count doubles.
     *
     * On a connected UDP socket, ICMP errors for earlier datagrams come back through later calls
     * (as [PortUnreachableException] here); one of them, spoofed or from a routing blip, must not
     * end the session (the media watchdog decides when the path is dead).
     */
    private fun survive(error: Throwable, during: String) {
        val kind = error.javaClass.simpleName
        val count = synchronized(lock) {
            survived += 1
            val count = (errorsByKind[kind] ?: 0) + 1
            errorsByKind[kind] = count
            count
        }
        // The first port-unreachable error is expected: the Mac opens its media ports a moment after
        // it names them, so the viewer's first datagram can arrive before anyone listens.
        val expected = kind == "PortUnreachableException" && count == 1
        if (count and (count - 1) == 0) {
            val log: (String) -> Unit = if (expected) transportLog::fine else transportLog::info
            log("UDP $localPort: $during failed with $kind ${error.message ?: ""} ($count so far); carrying on")
        }
    }

    override fun start(onReceive: (Datagram) -> Unit, onClose: (TransportException?) -> Unit) {
        val refused = synchronized(lock) {
            if (isClosed || isStarted) {
                true
            } else {
                isStarted = true
                false
            }
        }
        if (refused) {
            onClose(TransportException.Closed())
            return
        }
        val thread = Thread({ receive(onReceive, onClose) }, "geppetto-udp-$localPort")
        thread.isDaemon = true
        thread.priority = Thread.MAX_PRIORITY
        thread.start()
    }

    /** The receive thread: reads until the socket is closed, reusing one buffer. */
    private fun receive(onReceive: (Datagram) -> Unit, onClose: (TransportException?) -> Unit) {
        val buffer = ByteBuffer.allocate(RECEIVE_BUFFER)
        val bytes = buffer.array()
        // Each error reported is a separate one; still, pause after a run of them.
        var errorsInARow = 0
        var failure: TransportException? = null
        while (true) {
            buffer.clear()
            val count = try {
                channel.read(buffer)
            } catch (_: ClosedChannelException) {
                // Closed here, or by an interrupt; either way the socket is gone.
                if (!synchronized(lock) { isClosed }) failure = TransportException.Other("recv: the socket was closed")
                break
            } catch (error: IOException) {
                if (!channel.isOpen) {
                    failure = TransportException.Other("recv: ${error.message}")
                    break
                }
                survive(error, "recv")
                errorsInARow += 1
                if (errorsInARow >= 16) {
                    errorsInARow = 0
                    try {
                        Thread.sleep(1)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                continue
            }
            val arrival = timeSource.markNow()
            errorsInARow = 0
            if (count <= 0) continue
            try {
                onReceive(Datagram(bytes.copyOf(count), arrival))
            } catch (error: Exception) {
                // A failure in what handles the datagram must end the channel visibly, not stop the
                // thread and leave the session waiting for pictures that never come.
                failure = TransportException.Other("recv: the receiver failed (${error.javaClass.simpleName}: ${error.message})")
                break
            }
        }
        shutDown(failure)
        val reason = synchronized(lock) { closeReason }
        onClose(reason)
    }

    override fun send(payload: ByteArray) {
        if (synchronized(lock) { isClosed }) return
        try {
            channel.write(ByteBuffer.wrap(payload))
        } catch (_: ClosedChannelException) {
            if (!synchronized(lock) { isClosed }) shutDown(TransportException.Other("send: the socket is closed"))
        } catch (error: PortUnreachableException) {
            survive(error, "send")
        } catch (error: IOException) {
            // A full send buffer drops the datagram, as UDP may.
            survive(error, "send")
        }
    }

    override fun close() {
        shutDown(null)
    }

    private fun shutDown(error: TransportException?) {
        synchronized(lock) {
            if (isClosed) return
            isClosed = true
            closeReason = error
        }
        // Wakes the receive thread, which then reports the close.
        runCatching { channel.close() }
    }
}
