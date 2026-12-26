// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/Keysyms.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. A Swift Character is a String holding one grapheme cluster.
package dev.sebastiano.geppetto.ard.input

import dev.sebastiano.geppetto.ard.core.KeyCode
import dev.sebastiano.geppetto.ard.core.KeyEvent
import dev.sebastiano.geppetto.ard.core.PointerButtons
import dev.sebastiano.geppetto.ard.core.X11Keysym

/**
 * Key mapping for a Mac's Screen Sharing server: the shared X11 table, with the modifier keysyms a
 * Mac maps to its own Option and Command keys.
 */
object Keysym {
    const val backSpace: UInt = X11Keysym.backSpace
    const val tab: UInt = X11Keysym.tab
    const val `return`: UInt = X11Keysym.`return`
    const val escape: UInt = X11Keysym.escape
    const val delete: UInt = X11Keysym.delete
    const val shiftLeft: UInt = X11Keysym.shiftLeft
    const val shiftRight: UInt = X11Keysym.shiftRight
    const val controlLeft: UInt = X11Keysym.controlLeft
    const val controlRight: UInt = X11Keysym.controlRight
    const val capsLock: UInt = X11Keysym.capsLock

    /** Option on a Mac. */
    const val metaLeft: UInt = X11Keysym.metaLeft
    const val metaRight: UInt = X11Keysym.metaRight

    /** Command on a Mac. */
    const val superLeft: UInt = X11Keysym.superLeft
    const val superRight: UInt = X11Keysym.superRight

    fun forKey(key: KeyCode): UInt? = X11Keysym.forKey(key, X11Keysym.ModifierStyle.mac)

    /**
     * A Mac drops keysyms above U+FFFF, so a character outside the Basic Multilingual Plane has none
     * here; [X11Keysym.keysyms] sends it as its UTF-16 surrogates instead.
     */
    fun forCharacter(character: String): UInt? = X11Keysym.forCharacter(character, X11Keysym.ModifierStyle.mac)

    /**
     * The keysym to send a Mac for a key event, or `null` if the Mac has nothing for it. Other servers
     * of Apple's protocol (wayshare) take the `standard` style.
     */
    fun forEvent(event: KeyEvent, style: X11Keysym.ModifierStyle = X11Keysym.ModifierStyle.mac): UInt? =
        X11Keysym.forEvent(event, style)
}

/**
 * Pointer buttons in the numbering a Mac reads on this protocol revision: bit 0 left, bit 1 right,
 * bit 2 centre — not RFB's left, middle, right.
 */
object AppleButtonMask {
    fun encode(buttons: PointerButtons): UByte {
        var mask = 0
        if (PointerButtons.primary in buttons) mask = mask or 0x01
        if (PointerButtons.secondary in buttons) mask = mask or 0x02
        if (PointerButtons.middle in buttons) mask = mask or 0x04
        return mask.toUByte()
    }
}
