// SPDX-License-Identifier: Apache-2.0
// Loopback tests for TcpByteStream (RFC 9293 TCP over java.net.Socket). Not a port: upstream has no
// unit test for TCPByteStream.
package dev.sebastiano.geppetto.session.transport

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking

class TcpByteStreamTest {
    @Test
    fun connectsExchangesBytesAndNamesThePeerItReached(): Unit = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            var received = ByteArray(0)
            val peer = thread {
                server.accept().use { socket ->
                    received = socket.getInputStream().readNBytes(5)
                    socket.getOutputStream().write(byteArrayOf(9, 8, 7))
                    socket.shutdownOutput()
                }
            }
            val stream = TcpByteStream.connect(Endpoint("localhost", server.localPort.toUShort()), timeout = 5.seconds)
            assertEquals(server.localPort, stream.connectedPort)
            assertTrue(stream.connectedPeer.isLoopbackAddress)
            stream.write(byteArrayOf(1, 2, 3, 4, 5))
            var answer = ByteArray(0)
            while (true) answer += stream.read(64) ?: break
            assertContentEquals(byteArrayOf(9, 8, 7), answer)
            peer.join()
            assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), received)
            stream.close()
            stream.close()
        }
    }

    @Test
    fun aPortNobodyListensOnIsUnreachable(): Unit = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertFailsWith<TransportException.Unreachable> {
            TcpByteStream.connect(Endpoint("127.0.0.1", port.toUShort()), timeout = 1.5.seconds)
        }
    }

    @Test
    fun aLostNetworkIsNotACloseByTheMac() {
        assertTrue(TcpByteStream.map(java.net.SocketException("Software caused connection abort")) is TransportException.Broken)
        assertTrue(TcpByteStream.map(java.net.SocketException("Network is unreachable")) is TransportException.Broken)
        for (words in listOf("Connection reset", "Broken pipe", "Socket closed")) {
            assertTrue(TcpByteStream.map(java.net.SocketException(words)) is TransportException.Closed, words)
        }
    }

    @Test
    fun readsEndOnceClosedHere(): Unit = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val peer = thread { server.accept().use { Thread.sleep(500) } }
            val stream = TcpByteStream.connect(Endpoint("127.0.0.1", server.localPort.toUShort()))
            stream.close()
            val outcome = runCatching { stream.read(16) }
            assertTrue(outcome.getOrNull() == null)
            assertTrue(outcome.isSuccess || outcome.exceptionOrNull() is TransportException.Closed)
            peer.join()
        }
    }
}
