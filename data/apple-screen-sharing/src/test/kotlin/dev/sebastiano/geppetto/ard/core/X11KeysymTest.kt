// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopCore/Tests/RemoteDesktopCoreTests/X11KeysymTests.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin; the parametrised tests loop over their arguments.
// Nothing is left out.
package dev.sebastiano.geppetto.ard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class X11KeysymTest {
    @Test fun charactersBecomeKeysyms() {
        val cases: List<Pair<String, List<Int>>> = listOf(
            "a" to listOf(0x61),
            "é" to listOf(0xe9),
            // A letter and a combining accent, as some input methods and pastes deliver it: composed.
            "e\u0301" to listOf(0xe9),
            "€" to listOf(0x0100_20ac),
            // Characters of several scalars go one scalar at a time.
            "❤️" to listOf(0x0100_2764, 0x0100_fe0f),
            "👍🏽" to listOf(0x0101_f44d, 0x0101_f3fd),
            "🇫🇷" to listOf(0x0101_f1eb, 0x0101_f1f7),
            "👩‍💻" to listOf(0x0101_f469, 0x0100_200d, 0x0101_f4bb),
            // A letter with an accent that has no composed form keeps its accent as a second keysym.
            "q\u0301" to listOf(0x71, 0x0100_0301),
            "\n" to listOf(0xff0d),
            "\r\n" to listOf(0xff0d),
            "\t" to listOf(0xff09),
            "\u0001" to emptyList(),
        )
        for ((character, keysyms) in cases) {
            val expected = keysyms.map { it.toUInt() }
            assertEquals(expected, X11Keysym.keysyms(character), character)
            assertEquals(if (expected.size == 1) expected.first() else null, X11Keysym.forCharacter(character), character)
        }
    }

    /** A Mac's server takes a Unicode keysym as one UTF-16 code unit. */
    @Test fun aMacGetsCharactersBeyondTheBasicPlaneAsSurrogates() {
        val mac = X11Keysym.ModifierStyle.mac
        assertEquals(listOf(0x0100_d83du, 0x0100_dc4du, 0x0100_d83cu, 0x0100_dffdu), X11Keysym.keysyms("👍🏽", mac))
        assertEquals(listOf(0x0100_2764u, 0x0100_fe0fu), X11Keysym.keysyms("❤️", mac))
        assertEquals(listOf(0xe9u), X11Keysym.keysyms("é", mac))
        assertNull(X11Keysym.forCharacter("😀", mac))
        assertEquals(0x0101_f600u, X11Keysym.forCharacter("😀"))
    }

    @Test fun keysWithoutCharactersHaveKeysyms() {
        val cases = listOf(
            KeyCode.printScreen to 0xff61u,
            KeyCode.scrollLock to 0xff14u,
            KeyCode.pause to 0xff13u,
            KeyCode.application to 0xff67u,
            KeyCode.f13 to 0xffcau,
            KeyCode.f20 to 0xffd1u,
            KeyCode(0x70u) to 0xffd2u,
            KeyCode(0x73u) to 0xffd5u,
        )
        for ((key, keysym) in cases) assertEquals(keysym, X11Keysym.forKey(key))
    }

    @Test fun pastF24IsNothing() {
        assertNull(X11Keysym.forKey(KeyCode(0x74u)))
    }
}
