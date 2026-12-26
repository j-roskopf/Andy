// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Transport.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Only the stream half is ported here: Endpoint and
// ByteStream (without isMetered). The datagram half is in Transport.kt.
package dev.sebastiano.geppetto.session.transport

/** A network address: host name or literal address, and port. */
data class Endpoint(val host: String, val port: UShort) {
    override fun toString(): String = if (host.contains(":")) "[$host]:$port" else "$host:$port"
}

/**
 * A reliable, ordered byte stream (TCP, or an SSH channel).
 *
 * Failures are [TransportException]s. [TransportException.Closed] means the stream ended.
 */
interface ByteStream {
    /** Waits for data. Returns between 1 and [maxLength] bytes, or `null` at end of stream. */
    suspend fun read(maxLength: Int): ByteArray?

    /**
     * Writes all of [data], suspending while the peer applies back-pressure. One call is one write
     * to the underlying transport: the bytes are never split into several writes by the stream.
     */
    suspend fun write(data: ByteArray)

    /** Closes both directions. Pending and later reads end; idempotent. */
    suspend fun close()
}
