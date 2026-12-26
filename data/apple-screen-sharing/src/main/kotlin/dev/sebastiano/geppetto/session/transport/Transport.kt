// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Transport.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Only the datagram half is ported: TransportError,
// Datagram, DatagramChannel, DatagramOptions and the datagram part of TransportProvider. Endpoint,
// ByteStream and openStream are left to the control channel. Arrival times are kotlin.time marks.
package dev.sebastiano.geppetto.session.transport

import kotlin.time.ComparableTimeMark

/** Failures below the remote-desktop protocols. */
sealed class TransportException(message: String) : Exception(message) {
    class Unreachable(val detail: String) : TransportException(detail)

    class TimedOut : TransportException("The connection timed out.")

    class Closed : TransportException("The connection was closed.")

    /** The way to the peer broke, for example because this device left the network. The peer did not close. */
    class Broken : TransportException("The connection to the Mac was lost.")

    class LocalNetworkDenied : TransportException("Local network access is off.")

    class AddressInUse(val port: UShort) : TransportException("Port $port is in use on this device.")

    class Tunnel(val detail: String) : TransportException(detail)

    class Unsupported(val detail: String) : TransportException(detail)

    class Other(val detail: String) : TransportException(detail)

    /** The failure in words fit to show, for a back end to pass on as a failure's detail. */
    val explanation: String get() = message ?: ""
}

/**
 * One received datagram and when it arrived. Rate control needs the arrival time measured as close
 * to the socket as possible, not when a consumer got around to it.
 *
 * The payload belongs to whoever holds the datagram: a receiver may decrypt it where it lies.
 */
class Datagram(
    val payload: ByteArray,
    val receivedAt: ComparableTimeMark,
)

/**
 * An unreliable datagram flow to one peer (UDP).
 *
 * Receiving is callback-based on purpose: media arrives at thousands of packets per second, and the
 * handler runs on the channel's own I/O thread without a task or coroutine hop per packet.
 */
interface DatagramChannel {
    /** The local port actually bound. */
    val localPort: UShort

    /**
     * Starts delivery. Call once. [onReceive] runs serially on the channel's I/O thread;
     * [onClose] runs once, after the last [onReceive]. Its argument is `null` for a [close] asked
     * for here.
     */
    fun start(
        onReceive: (Datagram) -> Unit,
        onClose: (TransportException?) -> Unit,
    )

    /** Sends without waiting. Datagrams that cannot be queued are dropped, as UDP allows. */
    fun send(payload: ByteArray)

    /** Idempotent. */
    fun close()
}

data class DatagramOptions(
    /** Local port to bind, or `null` for any. */
    val localPort: UShort? = null,
    /** Remote port. The remote host is always the provider's peer. */
    val remotePort: UShort,
    /** Requested socket receive buffer, in bytes. A hint. */
    val receiveBufferSize: Int? = null,
)

/**
 * How a back end reaches one remote machine, as far as datagrams go. Created above the back ends,
 * so a back end never knows whether it is talking directly or through a tunnel — except through
 * [isTunnelled] and [supportsDatagrams], which decide what it may attempt.
 */
interface TransportProvider {
    /** True when streams are carried by an intermediary (SSH). */
    val isTunnelled: Boolean

    /** Whether [openDatagramChannel] can work at all on this path. */
    val supportsDatagrams: Boolean

    fun openDatagramChannel(options: DatagramOptions): DatagramChannel
}
