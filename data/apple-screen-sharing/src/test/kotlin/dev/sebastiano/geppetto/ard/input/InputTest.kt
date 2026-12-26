// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/InputAndPasteboardTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Only the input parts: KeysymTests and CursorCacheTests.
// Left out: PasteboardArchiveTests (PasteboardArchive is not ported).
package dev.sebastiano.geppetto.ard.input

import dev.sebastiano.geppetto.ard.core.KeyCode
import dev.sebastiano.geppetto.ard.core.KeyEvent
import dev.sebastiano.geppetto.ard.core.KeyModifiers
import dev.sebastiano.geppetto.ard.core.PixelPoint
import dev.sebastiano.geppetto.ard.core.PixelSize
import dev.sebastiano.geppetto.ard.core.PointerButtons
import dev.sebastiano.geppetto.ard.protocol.CursorCache
import dev.sebastiano.geppetto.ard.protocol.Deflate
import dev.sebastiano.geppetto.ard.testing.bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeysymTest {
    private fun keysym(
        key: KeyCode?,
        characters: String? = null,
        ignoring: String? = null,
        modifiers: KeyModifiers = KeyModifiers.none,
    ): UInt? = Keysym.forEvent(KeyEvent(key, characters, ignoring, modifiers, KeyEvent.Phase.down))

    @Test fun namedKeysWinOverCharacters() {
        assertEquals(0xff0du, keysym(KeyCode.returnOrEnter, "\r"))
        assertEquals(0xff1bu, keysym(KeyCode.escape, "\u001b"))
        assertEquals(0xff08u, keysym(KeyCode.deleteBackward, "\u007f"))
        assertEquals(0xffffu, keysym(KeyCode.deleteForward))
        assertEquals(0xff09u, keysym(KeyCode.tab, "\t"))
        assertEquals(0x20u, keysym(KeyCode.space, " "))
        assertEquals(
            listOf(0xff51u, 0xff52u, 0xff53u, 0xff54u),
            listOf(KeyCode.leftArrow, KeyCode.upArrow, KeyCode.rightArrow, KeyCode.downArrow).map { keysym(it) },
        )
        assertEquals(listOf(0xff50u, 0xff57u, 0xff55u, 0xff56u), listOf(KeyCode.home, KeyCode.end, KeyCode.pageUp, KeyCode.pageDown).map { keysym(it) })
        assertEquals(0xffbeu, keysym(KeyCode.f1))
        assertEquals(0xffc9u, keysym(KeyCode.f12))
        assertEquals(0xffcau, keysym(KeyCode.f13))
        assertEquals(0xffb0u, keysym(KeyCode.keypad0))
        assertEquals(0xffb9u, keysym(KeyCode.keypad9))
    }

    @Test fun modifiersUseTheKeysymsAMacMapsToItsOwnKeys() {
        // Option must go as Meta and Command as Super: a by-the-book Alt would arrive as Command.
        assertEquals(0xffe7u, keysym(KeyCode.leftOption))
        assertEquals(0xffe8u, keysym(KeyCode.rightOption))
        assertEquals(0xffebu, keysym(KeyCode.leftCommand))
        assertEquals(0xffecu, keysym(KeyCode.rightCommand))
        assertEquals(0xffe3u, keysym(KeyCode.leftControl))
        assertEquals(0xffe2u, keysym(KeyCode.rightShift))
    }

    @Test fun typedCharactersMapDirectly() {
        assertEquals(0x61u, keysym(KeyCode.a, "a"))
        assertEquals(0x41u, keysym(KeyCode.a, "A", "a", KeyModifiers.leftShift))
        assertEquals(0xe9u, keysym(KeyCode.e, "é", "e", KeyModifiers.leftOption))
        assertEquals(0x0100_20ACu, keysym(KeyCode.digit2, "€", "2", KeyModifiers.leftOption + KeyModifiers.leftShift))
        assertEquals(0xdfu, keysym(null, "ß"))
        assertEquals(0x0100_3042u, keysym(null, "あ"))
        // A Mac drops keysyms beyond U+FFFF; such a character goes as text, as two surrogates
        // (X11Keysym.keysyms), never as one key.
        assertNull(keysym(null, "😀"))
    }

    @Test fun shortcutsSendTheLetterWhoseCaseMatchesShift() {
        // Under Caps Lock the layout types "Z", but Command-Z must not arrive as Command-Shift-Z.
        assertEquals(0x7au, keysym(KeyCode.z, "Z", "Z", KeyModifiers.leftCommand + KeyModifiers.capsLock))
        assertEquals(0x5au, keysym(KeyCode.z, "z", "z", KeyModifiers.leftCommand + KeyModifiers.leftShift))
        assertEquals(0x63u, keysym(KeyCode.c, "\u0003", "c", KeyModifiers.leftControl))
        assertEquals(0x73u, keysym(KeyCode.s, "ß", "s", KeyModifiers.leftOption + KeyModifiers.leftCommand))
        assertEquals(0x31u, keysym(KeyCode.digit1, "1", "1", KeyModifiers.rightCommand))
    }

    @Test fun fallsBackToUSLayoutWithoutCharacters() {
        assertEquals(0x71u, keysym(KeyCode.q))
        assertEquals(0x51u, keysym(KeyCode.q, null, null, KeyModifiers.leftShift))
        assertEquals(0x51u, keysym(KeyCode.q, null, null, KeyModifiers.capsLock))
        assertEquals(0x71u, keysym(KeyCode.q, null, null, KeyModifiers.capsLock + KeyModifiers.leftShift))
        assertEquals(0x25u, keysym(KeyCode.digit5, null, null, KeyModifiers.leftShift))
        assertEquals(0x35u, keysym(KeyCode.digit5, null, null, KeyModifiers.capsLock))
        assertEquals(0x3fu, keysym(KeyCode.slash, null, null, KeyModifiers.leftCommand + KeyModifiers.leftShift))
        assertNull(keysym(KeyCode.function))
        assertNull(keysym(null))
    }

    @Test fun buttonMaskUsesAppleNumbering() {
        assertEquals(0u, AppleButtonMask.encode(PointerButtons.none).toUInt())
        assertEquals(0x01u, AppleButtonMask.encode(PointerButtons.primary).toUInt())
        // RFB would put the right button in bit 2; a Mac on this revision reads bit 1.
        assertEquals(0x02u, AppleButtonMask.encode(PointerButtons.secondary).toUInt())
        assertEquals(0x04u, AppleButtonMask.encode(PointerButtons.middle).toUInt())
        assertEquals(0x03u, AppleButtonMask.encode(PointerButtons.primary + PointerButtons.secondary + PointerButtons.back).toUInt())
    }
}

class CursorCacheTest {
    /** A 2 × 2 shape: BGRX pixels, then the separate alpha plane. */
    private val raw = bytes(
        255, 0, 0, 99, 0, 255, 0, 99, 0, 0, 255, 99, 200, 100, 50, 99,
        255, 128, 0, 255,
    )

    private fun CursorCache.select(cacheID: Int) = apply(cacheID.toUInt(), 0u, 0u, 0u, 0u, ByteArray(0))

    @Test fun storesThenSelects() {
        val cache = CursorCache()
        val stored = cache.apply(7u, 1u, 0u, 2u, 2u, Deflate.compress(raw))
        val image = assertIs<CursorCache.Update.Shape>(stored).image
        assertEquals(PixelSize(2, 2), image.pixelSize)
        assertEquals(PixelPoint(1.0, 0.0), image.hotspot)
        // Premultiplied by the alpha plane; the pixels' own fourth byte is ignored.
        assertContentEquals(bytes(255, 0, 0, 255, 0, 128, 0, 128, 0, 0, 0, 0, 200, 100, 50, 255), image.bgraPixels)

        assertEquals(CursorCache.Update.Shape(image), cache.select(7))
        assertEquals(CursorCache.Update.Unchanged, cache.select(8))
    }

    /**
     * The Mac may store a new shape under a cache id it used before (an arrow, then a resize pointer,
     * under one id): the new image must not pass for the old one, or a renderer that keeps a texture
     * per image goes on drawing the old shape.
     */
    @Test fun aNewShapeUnderAnOldCacheIDIsANewImage() {
        val cache = CursorCache()
        val first = assertIs<CursorCache.Update.Shape>(cache.apply(7u, 0u, 0u, 2u, 2u, Deflate.compress(raw))).image
        val other = raw.copyOf()
        other[0] = 1
        val second = assertIs<CursorCache.Update.Shape>(cache.apply(7u, 1u, 1u, 2u, 2u, Deflate.compress(other))).image
        assertNotEquals(first.id, second.id)
        assertNotEquals(first, second)
        assertEquals(CursorCache.Update.Shape(second), cache.select(7))
    }

    @Test fun badShapesAreSkippedWithoutDisturbingGoodOnes() {
        val cache = CursorCache()
        val good = cache.apply(1u, 0u, 0u, 2u, 2u, Deflate.compress(raw))
        assertEquals(CursorCache.Update.Unchanged, cache.apply(2u, 0u, 0u, 2u, 2u, bytes(1, 2, 3)))
        assertEquals(CursorCache.Update.Unchanged, cache.apply(3u, 0u, 0u, 3u, 3u, Deflate.compress(raw)))
        assertEquals(CursorCache.Update.Unchanged, cache.apply(4u, 0u, 0u, 4000u, 4000u, Deflate.compress(raw)))
        assertEquals(CursorCache.Update.Unchanged, cache.apply(5u, 0u, 0u, 0u, 2u, Deflate.compress(raw)))
        assertEquals(good, cache.select(1))
    }

    @Test fun cacheIsBounded() {
        val cache = CursorCache()
        val shape = Deflate.compress(raw)
        for (id in 0 until 300) {
            cache.apply(id.toUInt(), 0u, 0u, 2u, 2u, shape)
            // Selecting shape 10 keeps it in use, so it outlives older and newer neighbours.
            if (id > 10) cache.select(10)
        }
        assertEquals(CursorCache.Update.Unchanged, cache.select(0))
        assertEquals(CursorCache.Update.Unchanged, cache.select(11))
        assertNotEquals(CursorCache.Update.Unchanged, cache.select(10))
        assertNotEquals(CursorCache.Update.Unchanged, cache.select(299))
    }

    @Test fun largeShapesStayWithinTheByteBudget() {
        // 256 × 256 shapes of 256 KiB each: a 16 MiB budget holds 64 of them, wherever they came from.
        val edge = 256
        val shape = Deflate.compress(ByteArray(edge * edge * 5))
        assertTrue(shape.size < 2048)
        val cache = CursorCache()
        for (id in 0 until 200) {
            assertNotEquals(CursorCache.Update.Unchanged, cache.apply(id.toUInt(), 0u, 0u, edge.toUShort(), edge.toUShort(), shape))
        }
        val kept = (0 until 200).filter { cache.select(it) != CursorCache.Update.Unchanged }
        assertEquals((136 until 200).toList(), kept)
        val large = Deflate.compress(ByteArray(257 * 257 * 5))
        assertEquals(CursorCache.Update.Unchanged, cache.apply(999u, 0u, 0u, 257u, 257u, large))
    }
}
