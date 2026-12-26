// SPDX-License-Identifier: Apache-2.0
// New tests (upstream has none for UDPDatagramChannel): two channels talk over the loopback interface.
package dev.sebastiano.geppetto.session.transport

import dev.sebastiano.geppetto.session.testing.ScriptedMediaPath
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UDPDatagramChannelTest {
    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")

    /** Outside the ephemeral range, which another socket could take between the check and the bind. */
    private fun freePort(): UShort = ScriptedMediaPath.freePort().toUShort()

    @Test fun channelsBindTheirPortsAndCarryDatagramsBothWays() {
        val first = freePort()
        val second = freePort()
        val a = UDPDatagramChannel.open(loopback, DatagramOptions(localPort = first, remotePort = second, receiveBufferSize = 8 shl 20))
        val b = UDPDatagramChannel.open(loopback, DatagramOptions(localPort = second, remotePort = first))
        try {
            assertEquals(first, a.localPort)
            assertEquals(second, b.localPort)
            // Granted, whatever the system allows: never nothing.
            assertTrue(a.receiveBufferSize > 0)

            val atA = LinkedBlockingQueue<Datagram>()
            val atB = LinkedBlockingQueue<Datagram>()
            a.start(onReceive = { atA.put(it) }, onClose = {})
            b.start(onReceive = { atB.put(it) }, onClose = {})
            a.send(byteArrayOf(1, 2, 3))
            a.send(ByteArray(1400) { it.toByte() })
            b.send(byteArrayOf(9))
            assertContentEquals(byteArrayOf(1, 2, 3), assertNotNull(atB.poll(2, TimeUnit.SECONDS)).payload)
            assertContentEquals(ByteArray(1400) { it.toByte() }, assertNotNull(atB.poll(2, TimeUnit.SECONDS)).payload)
            assertContentEquals(byteArrayOf(9), assertNotNull(atA.poll(2, TimeUnit.SECONDS)).payload)
        } finally {
            a.close()
            b.close()
        }
    }

    @Test fun closingEndsTheReceiveThreadAndReportsOnceWithoutAnError() {
        val port = freePort()
        val channel = UDPDatagramChannel.open(loopback, DatagramOptions(localPort = port, remotePort = freePort()))
        val closed = CountDownLatch(1)
        val reports = AtomicInteger()
        var reported: TransportException? = TransportException.Closed()
        channel.start(onReceive = {}, onClose = {
            reported = it
            reports.incrementAndGet()
            closed.countDown()
        })
        channel.close()
        channel.close()
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        assertEquals(null, reported)
        Thread.sleep(50)
        assertEquals(1, reports.get())
        // Sending on a closed channel is quietly dropped.
        channel.send(byteArrayOf(1))
    }

    @Test fun aPortInUseIsReportedAsSuch() {
        DatagramSocket(0).use { taken ->
            // Without SO_REUSEADDR on the other socket, binding its port again fails.
            assertFailsWith<TransportException.AddressInUse> {
                UDPDatagramChannel.open(loopback, DatagramOptions(localPort = taken.localPort.toUShort(), remotePort = freePort()))
                    .close()
            }
        }
    }
}
