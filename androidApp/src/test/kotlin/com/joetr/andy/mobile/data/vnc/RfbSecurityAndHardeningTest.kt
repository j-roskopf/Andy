package com.joetr.andy.mobile.data.vnc

import com.joetr.andy.mobile.data.DiagnosticScrubber
import com.joetr.andy.mobile.data.SavedHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RfbSecurityAndHardeningTest {
    @Test
    fun securityTypePrefersArdOverWeakDesAndNoneWhenPasswordPresent() {
        assertEquals(30, chooseSecurityType(intArrayOf(1, 2, 30), hasPassword = true))
        assertEquals(30, chooseSecurityType(intArrayOf(2, 30), hasPassword = true))
        assertEquals(2, chooseSecurityType(intArrayOf(1, 2), hasPassword = true))
        assertEquals(1, chooseSecurityType(intArrayOf(1), hasPassword = true))
        assertNull(chooseSecurityType(intArrayOf(35, 36), hasPassword = true))
    }

    @Test
    fun securityTypeUsesNoneWhenNoPasswordConfiguredAndNoneOffered() {
        assertEquals(1, chooseSecurityType(intArrayOf(1, 2, 30), hasPassword = false))
        assertEquals(30, chooseSecurityType(intArrayOf(2, 30), hasPassword = false))
    }

    @Test(expected = IllegalArgumentException::class)
    fun ardRejectsShortKeyLengthBelow64Bytes() {
        ArdAuthentication.authenticate(
            generatorBytes = byteArrayOf(0, 5),
            keyLength = 32,
            prime = ByteArray(32) { 0x7F },
            peerPublicKey = ByteArray(32) { 0x03 },
            username = "user",
            password = "secret",
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun ardRejectsEvenPrime() {
        val evenPrime = ByteArray(64) { 0x10 }
        evenPrime[63] = 0x02 // even
        val peer = ByteArray(64).also { it[63] = 0x07 }
        ArdAuthentication.authenticate(
            generatorBytes = byteArrayOf(0, 5),
            keyLength = 64,
            prime = evenPrime,
            peerPublicKey = peer,
            username = "user",
            password = "secret",
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun ardRejectsPasswordOf64OrMoreBytesInsteadOfTruncating() {
        val prime = ByteArray(64) { 0xFF.toByte() }
        val peer = ByteArray(64).also { it[63] = 0x07 }
        ArdAuthentication.authenticate(
            generatorBytes = byteArrayOf(0, 5),
            keyLength = 64,
            prime = prime,
            peerPublicKey = peer,
            username = "user",
            password = "a".repeat(64),
        )
    }

    @Test
    fun savedHostCredentialAadChangesWhenEndpointChanges() {
        val a = SavedHost(id = "h1", displayName = "Mac", address = "100.64.0.1", vncPort = 5900)
        val b = a.copy(address = "100.64.0.2")
        val c = a.copy(vncPort = 5901)
        val d = a.copy(displayName = "Renamed Mac")

        assertFalse(a.vncCredentialAad().contentEquals(b.vncCredentialAad()))
        assertFalse(a.vncCredentialAad().contentEquals(c.vncCredentialAad()))
        // Renaming display name keeps the same host binding.
        assertTrue(a.vncCredentialAad().contentEquals(d.vncCredentialAad()))
    }

    @Test
    fun diagnosticScrubberRedactsPrivateValuesAndClassifiesIps() {
        val scrubber = DiagnosticScrubber { listOf("Studio Mac" to "Mac 1") }
        val raw = "Connected to Studio Mac at 100.72.168.32 (192.168.1.10) studio.tailnet.ts.net /Users/joer/Code user@example.com"
        val scrubbed = scrubber.scrub(raw)
        assertFalse(scrubbed.contains("Studio Mac"))
        assertFalse(scrubbed.contains("100.72.168.32"))
        assertFalse(scrubbed.contains("192.168.1.10"))
        assertFalse(scrubbed.contains("studio.tailnet.ts.net"))
        assertFalse(scrubbed.contains("/Users/joer"))
        assertFalse(scrubbed.contains("user@example.com"))
        assertTrue(scrubbed.contains("Tailscale or CGNAT"))
        assertTrue(scrubbed.contains("local network"))
        assertNotEquals(raw, scrubbed)
    }
}
