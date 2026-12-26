// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopTransport/Sources/RemoteDesktopTransport/DirectTransportProvider.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Only the datagram half is ported. Upstream records the
// address its TCP stream reached; here the caller passes that address in, already resolved.
package dev.sebastiano.geppetto.session.transport

import java.net.InetAddress
import kotlin.time.TimeSource

/**
 * Reaches a machine directly over the network: UDP for datagrams.
 *
 * @param connectedPeer The numeric address the control connection (TCP) reached. Datagrams go to
 *   exactly this address and are never resolved again: for a `.local` name or a dual-stack host a
 *   new lookup can give another address (TCP over IPv6 link-local, UDP over IPv4, say), and the Mac
 *   sends its media to the address its TCP peer is at, so nothing would arrive.
 * @param timeSource The clock that stamps each datagram's arrival. It must be the clock the
 *   receiver reads.
 */
class DirectTransportProvider(
    val connectedPeer: InetAddress,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : TransportProvider {
    override val isTunnelled: Boolean get() = false

    override val supportsDatagrams: Boolean get() = true

    override fun openDatagramChannel(options: DatagramOptions): DatagramChannel =
        UDPDatagramChannel.open(connectedPeer, options, timeSource)
}
