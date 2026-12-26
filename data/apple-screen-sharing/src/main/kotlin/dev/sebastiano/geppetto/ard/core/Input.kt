// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Input.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin; only the key and button types that the keysym mapping
// needs (KeyCode, KeyModifiers, KeyEvent, PointerButtons). A Swift Character is a String holding one
// grapheme cluster here.
package dev.sebastiano.geppetto.ard.core

/**
 * A physical key, identified by its USB HID keyboard-page usage (page 0x07).
 *
 * Position-based on purpose: back ends translate to whatever their protocol wants (X11 keysyms for
 * RFB, scancodes for RDP) using the accompanying characters where the protocol is symbol-based.
 */
@JvmInline
value class KeyCode(val rawValue: UShort) {
    /** The modifier flag this key toggles while held, if it is a modifier key. */
    val modifier: KeyModifiers?
        get() = when (this) {
            leftControl -> KeyModifiers.leftControl
            rightControl -> KeyModifiers.rightControl
            leftShift -> KeyModifiers.leftShift
            rightShift -> KeyModifiers.rightShift
            leftOption -> KeyModifiers.leftOption
            rightOption -> KeyModifiers.rightOption
            leftCommand -> KeyModifiers.leftCommand
            rightCommand -> KeyModifiers.rightCommand
            function -> KeyModifiers.function
            else -> null
        }

    companion object {
        private fun of(raw: Int) = KeyCode(raw.toUShort())

        // Letters
        val a = of(0x04); val b = of(0x05); val c = of(0x06)
        val d = of(0x07); val e = of(0x08); val f = of(0x09)
        val g = of(0x0A); val h = of(0x0B); val i = of(0x0C)
        val j = of(0x0D); val k = of(0x0E); val l = of(0x0F)
        val m = of(0x10); val n = of(0x11); val o = of(0x12)
        val p = of(0x13); val q = of(0x14); val r = of(0x15)
        val s = of(0x16); val t = of(0x17); val u = of(0x18)
        val v = of(0x19); val w = of(0x1A); val x = of(0x1B)
        val y = of(0x1C); val z = of(0x1D)

        // Number row
        val digit1 = of(0x1E); val digit2 = of(0x1F)
        val digit3 = of(0x20); val digit4 = of(0x21)
        val digit5 = of(0x22); val digit6 = of(0x23)
        val digit7 = of(0x24); val digit8 = of(0x25)
        val digit9 = of(0x26); val digit0 = of(0x27)

        // Editing and whitespace
        val returnOrEnter = of(0x28)
        val escape = of(0x29)
        val deleteBackward = of(0x2A)
        val tab = of(0x2B)
        val space = of(0x2C)
        val hyphen = of(0x2D)
        val equal = of(0x2E)
        val openBracket = of(0x2F)
        val closeBracket = of(0x30)
        val backslash = of(0x31)
        val nonUSPound = of(0x32)
        val semicolon = of(0x33)
        val quote = of(0x34)
        val graveAccent = of(0x35)
        val comma = of(0x36)
        val period = of(0x37)
        val slash = of(0x38)
        val capsLock = of(0x39)

        // Function keys
        val f1 = of(0x3A); val f2 = of(0x3B); val f3 = of(0x3C)
        val f4 = of(0x3D); val f5 = of(0x3E); val f6 = of(0x3F)
        val f7 = of(0x40); val f8 = of(0x41); val f9 = of(0x42)
        val f10 = of(0x43); val f11 = of(0x44); val f12 = of(0x45)
        val f13 = of(0x68); val f14 = of(0x69); val f15 = of(0x6A)
        val f16 = of(0x6B); val f17 = of(0x6C); val f18 = of(0x6D)
        val f19 = of(0x6E); val f20 = of(0x6F)

        // Navigation
        val printScreen = of(0x46)
        val scrollLock = of(0x47)
        val pause = of(0x48)
        val insert = of(0x49)
        val home = of(0x4A)
        val pageUp = of(0x4B)
        val deleteForward = of(0x4C)
        val end = of(0x4D)
        val pageDown = of(0x4E)
        val rightArrow = of(0x4F)
        val leftArrow = of(0x50)
        val downArrow = of(0x51)
        val upArrow = of(0x52)

        // Keypad
        val keypadNumLock = of(0x53)
        val keypadSlash = of(0x54); val keypadAsterisk = of(0x55)
        val keypadHyphen = of(0x56); val keypadPlus = of(0x57)
        val keypadEnter = of(0x58)
        val keypad1 = of(0x59); val keypad2 = of(0x5A)
        val keypad3 = of(0x5B); val keypad4 = of(0x5C)
        val keypad5 = of(0x5D); val keypad6 = of(0x5E)
        val keypad7 = of(0x5F); val keypad8 = of(0x60)
        val keypad9 = of(0x61); val keypad0 = of(0x62)
        val keypadPeriod = of(0x63); val keypadEqual = of(0x67)
        val nonUSBackslash = of(0x64)
        val application = of(0x65)

        // Modifiers
        val leftControl = of(0xE0); val leftShift = of(0xE1)
        val leftOption = of(0xE2); val leftCommand = of(0xE3)
        val rightControl = of(0xE4); val rightShift = of(0xE5)
        val rightOption = of(0xE6); val rightCommand = of(0xE7)

        /** The Globe / fn key. Not part of the HID keyboard page; this value is private to Marionette. */
        val function = of(0xFF01)
    }
}

/** Modifier keys held during an input event, with left and right distinguished. */
@JvmInline
value class KeyModifiers(val rawValue: UShort) {
    operator fun plus(other: KeyModifiers) = KeyModifiers(rawValue or other.rawValue)

    operator fun contains(other: KeyModifiers): Boolean = rawValue and other.rawValue == other.rawValue

    fun isDisjoint(other: KeyModifiers): Boolean = rawValue and other.rawValue == 0.toUShort()

    val hasShift: Boolean get() = !isDisjoint(shift)
    val hasControl: Boolean get() = !isDisjoint(control)
    val hasOption: Boolean get() = !isDisjoint(option)
    val hasCommand: Boolean get() = !isDisjoint(command)

    companion object {
        private fun bit(index: Int) = KeyModifiers((1 shl index).toUShort())

        val none = KeyModifiers(0u)
        val leftShift = bit(0)
        val rightShift = bit(1)
        val leftControl = bit(2)
        val rightControl = bit(3)
        val leftOption = bit(4)
        val rightOption = bit(5)
        val leftCommand = bit(6)
        val rightCommand = bit(7)
        val capsLock = bit(8)
        val function = bit(9)

        val shift = leftShift + rightShift
        val control = leftControl + rightControl
        val option = leftOption + rightOption
        val command = leftCommand + rightCommand
    }
}

/**
 * A key going down or up.
 *
 * Front ends send one `down` and one `up` per physical press. A held key repeats only through
 * further downs marked [isRepeat], which the front end makes on a timer: a Mac or an X server does
 * not repeat a key a remote viewer holds (seen with macOS 27's and TigerVNC's servers).
 */
data class KeyEvent(
    /** The physical key, when known. Software keyboards may only know the character. */
    val key: KeyCode?,
    /** What the key produces with the current modifiers and layout ("A", "å"), if anything. */
    val characters: String? = null,
    /** What the key produces without modifiers other than Shift. */
    val charactersIgnoringModifiers: String? = null,
    /** Modifiers held *while* this event happened, not counting the key itself. */
    val modifiers: KeyModifiers = KeyModifiers.none,
    val phase: Phase,
    /**
     * A further down of a key that is already down, for a held key repeating. Back ends send it as
     * another press; a down of a key already down that is not marked is dropped.
     */
    val isRepeat: Boolean = false,
) {
    enum class Phase { down, up }
}

@JvmInline
value class PointerButtons(val rawValue: UByte) {
    operator fun plus(other: PointerButtons) = PointerButtons(rawValue or other.rawValue)

    operator fun contains(other: PointerButtons): Boolean = rawValue and other.rawValue == other.rawValue

    companion object {
        val none = PointerButtons(0u)
        val primary = PointerButtons(0x01u)
        val secondary = PointerButtons(0x02u)
        val middle = PointerButtons(0x04u)
        val back = PointerButtons(0x08u)
        val forward = PointerButtons(0x10u)
    }
}
