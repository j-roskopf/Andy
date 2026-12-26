// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/X11Keysym.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. A Swift Character is a String holding one grapheme
// cluster here; graphemes are found with java.text.BreakIterator.
package dev.sebastiano.geppetto.ard.core

import java.text.BreakIterator
import java.text.Normalizer

/**
 * Turns key events into the X11 keysyms that RFB (VNC) carries.
 *
 * Servers derive Shift from the keysym — an uppercase letter brings Shift with it and a held Shift
 * is dropped from a lowercase one — so shortcuts must be sent as the letter that matches the
 * modifiers actually held.
 */
object X11Keysym {
    const val backSpace: UInt = 0xff08u
    const val tab: UInt = 0xff09u
    const val `return`: UInt = 0xff0du
    const val escape: UInt = 0xff1bu
    const val delete: UInt = 0xffffu
    const val home: UInt = 0xff50u
    const val left: UInt = 0xff51u
    const val up: UInt = 0xff52u
    const val right: UInt = 0xff53u
    const val down: UInt = 0xff54u
    const val pageUp: UInt = 0xff55u
    const val pageDown: UInt = 0xff56u
    const val end: UInt = 0xff57u
    const val shiftLeft: UInt = 0xffe1u
    const val shiftRight: UInt = 0xffe2u
    const val controlLeft: UInt = 0xffe3u
    const val controlRight: UInt = 0xffe4u
    const val capsLock: UInt = 0xffe5u
    const val metaLeft: UInt = 0xffe7u
    const val metaRight: UInt = 0xffe8u
    const val altLeft: UInt = 0xffe9u
    const val altRight: UInt = 0xffeau
    const val superLeft: UInt = 0xffebu
    const val superRight: UInt = 0xffecu

    /** Which keysyms the Option and Command keys are sent as. */
    enum class ModifierStyle {
        /** Option is Alt and Command is Super, as X11 servers expect. */
        standard,

        /**
         * For a Mac's own VNC server, which maps keysyms by its own table: Meta lands on Option, and
         * Alt, Super and Hyper all land on Command. It also reads a Unicode keysym as one UTF-16 code
         * unit, so characters beyond U+FFFF go as their two surrogates (seen on macOS 27 on both its
         * protocols: 👍 as U+1F44D never arrives, as D83D and DC4D it does).
         */
        mac,
    }

    /** The keysym for a key that has no character, or whose meaning is its position. */
    fun forKey(key: KeyCode, style: ModifierStyle = ModifierStyle.standard): UInt? {
        when (key) {
            KeyCode.returnOrEnter -> return `return`
            KeyCode.escape -> return escape
            KeyCode.deleteBackward -> return backSpace
            KeyCode.deleteForward -> return delete
            KeyCode.tab -> return tab
            KeyCode.space -> return 0x20u
            KeyCode.leftArrow -> return left
            KeyCode.rightArrow -> return right
            KeyCode.upArrow -> return up
            KeyCode.downArrow -> return down
            KeyCode.home -> return home
            KeyCode.end -> return end
            KeyCode.pageUp -> return pageUp
            KeyCode.pageDown -> return pageDown
            KeyCode.insert -> return 0xff63u
            KeyCode.printScreen -> return 0xff61u
            KeyCode.scrollLock -> return 0xff14u
            KeyCode.pause -> return 0xff13u
            KeyCode.application -> return 0xff67u
            KeyCode.capsLock -> return capsLock
            KeyCode.leftShift -> return shiftLeft
            KeyCode.rightShift -> return shiftRight
            KeyCode.leftControl -> return controlLeft
            KeyCode.rightControl -> return controlRight
            KeyCode.leftOption -> return if (style == ModifierStyle.mac) metaLeft else altLeft
            KeyCode.rightOption -> return if (style == ModifierStyle.mac) metaRight else altRight
            KeyCode.leftCommand -> return superLeft
            KeyCode.rightCommand -> return superRight
            KeyCode.keypadEnter -> return 0xff8du
            KeyCode.keypadSlash -> return 0xffafu
            KeyCode.keypadAsterisk -> return 0xffaau
            KeyCode.keypadHyphen -> return 0xffadu
            KeyCode.keypadPlus -> return 0xffabu
            KeyCode.keypadPeriod -> return 0xffaeu
            KeyCode.keypadEqual -> return 0xffbdu
            KeyCode.keypadNumLock -> return 0xff7fu
        }
        val raw = key.rawValue.toInt()
        val f1 = KeyCode.f1.rawValue.toInt()
        if (raw in f1..KeyCode.f12.rawValue.toInt()) return (0xffbe + raw - f1).toUInt()
        // F13 to F24 are consecutive in both numberings; F21–F24 have no names of their own here.
        val f13 = KeyCode.f13.rawValue.toInt()
        if (raw in f13..f13 + 11) return (0xffca + raw - f13).toUInt()
        val keypad1 = KeyCode.keypad1.rawValue.toInt()
        if (raw in keypad1..KeyCode.keypad9.rawValue.toInt()) return (0xffb1 + raw - keypad1).toUInt()
        if (key == KeyCode.keypad0) return 0xffb0u
        return null
    }

    /**
     * The keysym for one character: Latin-1 maps to itself, everything else to its Unicode keysym.
     * `null` when the character takes more than one keysym, even composed (NFC); [keysyms] types those.
     */
    fun forCharacter(character: String, style: ModifierStyle = ModifierStyle.standard): UInt? {
        val keysyms = keysyms(character, style)
        return if (keysyms.size == 1) keysyms[0] else null
    }

    /**
     * The keysyms that type one character, in order.
     *
     * A keysym carries one Unicode scalar, while a character may be several: an emoji with a
     * variation selector (❤️) or a skin tone, a flag, a family joined by zero-width joiners, or a
     * letter and its accent as some input methods and pastes deliver them. The character is composed
     * (NFC) first, so a letter with an accent that has a composed form is one keysym; whatever
     * remains is typed one scalar after another, and the remote text system joins them into one
     * character again. Scalars with no keysym (other control characters) are left out.
     */
    fun keysyms(character: String, style: ModifierStyle = ModifierStyle.standard): List<UInt> {
        // CR LF is one character in Swift but one line break.
        if (character == "\r\n") return listOf(`return`)
        return composedScalars(character).flatMap { scalar ->
            if (style == ModifierStyle.mac && scalar > 0xffff) {
                Character.toChars(scalar).map { 0x0100_0000u or it.code.toUInt() }
            } else {
                listOfNotNull(forScalar(scalar))
            }
        }
    }

    private fun composedScalars(character: String): IntArray {
        val scalars = character.codePoints().toArray()
        if (scalars.size <= 1) return scalars
        return Normalizer.normalize(character, Normalizer.Form.NFC).codePoints().toArray()
    }

    private fun forScalar(scalar: Int): UInt? = when (scalar) {
        0x0a, 0x0d -> `return`
        0x09 -> tab
        0x08 -> backSpace
        0x1b -> escape
        0x7f -> delete
        in 0x20..0x7e, in 0xa0..0xff -> scalar.toUInt()
        in 0x100..0x10ffff -> 0x0100_0000u or scalar.toUInt()
        else -> null
    }

    /**
     * What a US keyboard produces for a key position with and without Shift, for when an event
     * carries no characters. The pair is (plain, shifted).
     */
    internal fun usLayout(key: KeyCode): Pair<String, String>? {
        val raw = key.rawValue.toInt()
        val a = KeyCode.a.rawValue.toInt()
        if (raw in a..KeyCode.z.rawValue.toInt()) {
            val letter = 'a' + (raw - a)
            return letter.toString() to letter.uppercaseChar().toString()
        }
        return when (key) {
            KeyCode.digit1 -> "1" to "!"
            KeyCode.digit2 -> "2" to "@"
            KeyCode.digit3 -> "3" to "#"
            KeyCode.digit4 -> "4" to "$"
            KeyCode.digit5 -> "5" to "%"
            KeyCode.digit6 -> "6" to "^"
            KeyCode.digit7 -> "7" to "&"
            KeyCode.digit8 -> "8" to "*"
            KeyCode.digit9 -> "9" to "("
            KeyCode.digit0 -> "0" to ")"
            KeyCode.hyphen -> "-" to "_"
            KeyCode.equal -> "=" to "+"
            KeyCode.openBracket -> "[" to "{"
            KeyCode.closeBracket -> "]" to "}"
            KeyCode.backslash -> "\\" to "|"
            KeyCode.semicolon -> ";" to ":"
            KeyCode.quote -> "'" to "\""
            KeyCode.graveAccent -> "`" to "~"
            KeyCode.comma -> "," to "<"
            KeyCode.period -> "." to ">"
            KeyCode.slash -> "/" to "?"
            else -> null
        }
    }

    /**
     * The keysym to send for a key event, or `null` if the Mac has nothing for it.
     *
     * Keys named by position win over characters, so Return is Return whatever the layout types.
     * With Command or Control held the key is a shortcut: the letter is sent in the case that matches
     * Shift, because servers derive Shift from the keysym's case.
     */
    fun forEvent(event: KeyEvent, style: ModifierStyle = ModifierStyle.standard): UInt? {
        val key = event.key
        if (key != null) {
            val named = forKey(key, style)
            if (named != null) return named
        }
        val isShortcut = event.modifiers.hasCommand || event.modifiers.hasControl
        if (isShortcut) {
            val base = event.charactersIgnoringModifiers?.let { graphemes(it).firstOrNull() }
                ?: key?.let(::usLayout)?.let { if (event.modifiers.hasShift) it.second else it.first }
                ?: return null
            // Swift's Character(base.uppercased()) cannot hold a case mapping of several
            // characters ("ß" to "SS"); such a mapping falls back to the base, as a multi-scalar one does.
            val cased = if (event.modifiers.hasShift) base.uppercase() else base.lowercase()
            return forCharacter(if (cased.codePointCount(0, cased.length) == 1) cased else base)
        }
        val characters = event.characters
        if (characters != null) {
            val clusters = graphemes(characters)
            if (clusters.size == 1) return forCharacter(clusters[0], style)
        }
        if (key != null) {
            val pair = usLayout(key)
            if (pair != null) {
                // Caps Lock shifts letters only, and Shift undoes it.
                val capsApplies = KeyModifiers.capsLock in event.modifiers && pair.first[0].isLetter()
                return forCharacter(if (event.modifiers.hasShift != capsApplies) pair.second else pair.first)
            }
        }
        return null
    }
}

/** The grapheme clusters of [text]: what Swift counts as its characters. */
internal fun graphemes(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    val result = ArrayList<String>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        result.add(text.substring(start, end))
        start = end
        end = iterator.next()
    }
    return result
}
