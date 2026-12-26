// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) MacShortcuts.kt.
package com.joetr.andy.mobile.ui.screen

import com.joetr.andy.mobile.data.screen.RemoteScreenSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class MacModifier(val keysym: Int, val symbol: String, internal val flag: Int) {
    Control(0xffe3, "⌃", 1 shl 18),
    Option(0xffe7, "⌥", 1 shl 19),
    Shift(0xffe1, "⇧", 1 shl 17),
    Command(0xffeb, "⌘", 1 shl 20),
}

data class MacKeyCombo(
    val keysym: Int,
    val label: String,
    val modifiers: Set<MacModifier>,
) {
    val text: String
        get() = MacModifier.entries.filter { it in modifiers }.joinToString("") { it.symbol } + label

    fun send(session: RemoteScreenSession) {
        val held = MacModifier.entries.filter { it in modifiers }
        for (mod in held) session.key(mod.keysym, true)
        session.key(keysym, true)
        session.key(keysym, false)
        for (mod in held.asReversed()) session.key(mod.keysym, false)
    }
}

enum class MacShortcutAction(val label: String, val hotKeyId: Int?, val default: MacKeyCombo?) {
    MissionControl("Mission Control", 32, MacKeyCombo(MacKeys.UP, "↑", setOf(MacModifier.Control))),
    ApplicationWindows("App windows", 33, MacKeyCombo(MacKeys.DOWN, "↓", setOf(MacModifier.Control))),
    ShowDesktop("Show Desktop", 36, MacKeyCombo(MacKeys.F1 + 10, "F11", emptySet())),
    DesktopLeft("Desktop left", 79, MacKeyCombo(MacKeys.LEFT, "←", setOf(MacModifier.Control))),
    DesktopRight("Desktop right", 81, MacKeyCombo(MacKeys.RIGHT, "→", setOf(MacModifier.Control))),
    Desktop1("Desktop 1", 118, null),
    Desktop2("Desktop 2", 119, null),
    Desktop3("Desktop 3", 120, null),
    Desktop4("Desktop 4", 121, null),
    Spotlight("Spotlight", 64, MacKeyCombo(' '.code, "Space", setOf(MacModifier.Command))),
    AppSwitcher("Switch apps", null, MacKeyCombo(MacKeys.TAB, "⇥", setOf(MacModifier.Command))),
    LockScreen("Lock Screen", null, MacKeyCombo('q'.code, "Q", setOf(MacModifier.Control, MacModifier.Command))),
}

enum class ShortcutSource {
    Mac,
    Defaults,
}

data class MacShortcutSet(
    val source: ShortcutSource,
    val shortcuts: List<Pair<MacShortcutAction, MacKeyCombo>>,
) {
    fun comboFor(action: MacShortcutAction): MacKeyCombo? =
        shortcuts.firstOrNull { it.first == action }?.second ?: action.default

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun defaults(): MacShortcutSet = MacShortcutSet(
            source = ShortcutSource.Defaults,
            shortcuts = MacShortcutAction.entries.mapNotNull { action ->
                action.default?.let { action to it }
            },
        )

        /** Parses `com.apple.symbolichotkeys` JSON returned by `andyd`. */
        fun fromSymbolicHotKeysJson(raw: String): MacShortcutSet {
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return defaults()
            val entries = (root["AppleSymbolicHotKeys"] as? JsonObject) ?: root
            val parsed = MacShortcutAction.entries.mapNotNull { action ->
                val id = action.hotKeyId ?: return@mapNotNull action.default?.let { action to it }
                val entry = entries[id.toString()] as? JsonObject
                    ?: return@mapNotNull action.default?.let { action to it }
                val enabled = entry["enabled"]?.jsonPrimitive?.booleanOrNull == true
                if (!enabled) return@mapNotNull null
                val params = ((entry["value"] as? JsonObject)?.get("parameters") as? JsonArray)
                    ?: return@mapNotNull null
                if (params.size < 3) return@mapNotNull null
                val ch = params[0].jsonPrimitive.intOrNull ?: return@mapNotNull null
                val code = params[1].jsonPrimitive.intOrNull ?: return@mapNotNull null
                val flags = params[2].jsonPrimitive.intOrNull ?: return@mapNotNull null
                MacKeys.combo(ch, code, flags)?.let { action to it }
            }
            return MacShortcutSet(ShortcutSource.Mac, parsed)
        }
    }
}

object MacKeys {
    const val TAB = 0xff09
    const val LEFT = 0xff51
    const val UP = 0xff52
    const val RIGHT = 0xff53
    const val DOWN = 0xff54
    const val F1 = 0xffbe
    private const val NO_CHARACTER = 65535

    fun combo(character: Int, keyCode: Int, flags: Int): MacKeyCombo? {
        val modifiers = MacModifier.entries.filter { flags and it.flag != 0 }.toSet()
        val named = NAMED[keyCode]
        val (keysym, label) = when {
            named != null -> named
            character != NO_CHARACTER && character in 0x21..0x7e -> character to character.toChar().uppercase()
            else -> CHARACTERS[keyCode]?.let { it.code to it.uppercase() } ?: return null
        }
        val sent = if (MacModifier.Shift in modifiers && keysym in 'a'.code..'z'.code) keysym - 0x20 else keysym
        return MacKeyCombo(sent, label, modifiers)
    }

    private val NAMED: Map<Int, Pair<Int, String>> = buildMap {
        put(36, 0xff0d to "↩")
        put(48, TAB to "⇥")
        put(49, ' '.code to "Space")
        put(51, 0xff08 to "⌫")
        put(53, 0xff1b to "⎋")
        put(115, 0xff50 to "↖")
        put(116, 0xff55 to "⇞")
        put(117, 0xffff to "⌦")
        put(119, 0xff57 to "↘")
        put(121, 0xff56 to "⇟")
        put(123, LEFT to "←")
        put(124, RIGHT to "→")
        put(125, DOWN to "↓")
        put(126, UP to "↑")
        val fKeys = listOf(122, 120, 99, 118, 96, 97, 98, 100, 101, 109, 103, 111, 105, 107, 113, 106, 64, 79, 80, 90)
        fKeys.forEachIndexed { idx, code -> put(code, (0xffbe + idx) to "F${idx + 1}") }
    }

    private val CHARACTERS: Map<Int, Char> = mapOf(
        0 to 'a', 1 to 's', 2 to 'd', 3 to 'f', 4 to 'h', 5 to 'g', 6 to 'z', 7 to 'x', 8 to 'c', 9 to 'v',
        11 to 'b', 12 to 'q', 13 to 'w', 14 to 'e', 15 to 'r', 16 to 'y', 17 to 't', 18 to '1', 19 to '2',
        20 to '3', 21 to '4', 22 to '6', 23 to '5', 24 to '=', 25 to '9', 26 to '7', 27 to '-', 28 to '8',
        29 to '0', 30 to ']', 31 to 'o', 32 to 'u', 33 to '[', 34 to 'i', 35 to 'p', 37 to 'l', 38 to 'j',
        39 to '\'', 40 to 'k', 41 to ';', 42 to '\\', 43 to ',', 44 to '/', 45 to 'n', 46 to 'm', 47 to '.',
        50 to '`',
    )
}
