// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) ImeBridge.kt, KeyboardInput.kt, TypedText.kt, HardwareKeys.kt.
package com.joetr.andy.mobile.ui.screen

import android.annotation.SuppressLint
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.joetr.andy.mobile.data.screen.RemoteScreenSession
import java.text.BreakIterator
import kotlin.math.abs

/**
 * Sticky/lockable modifier controller and typing bridge for both soft and hardware keyboards.
 */
@Stable
class ScreenKeyboardController(private val sessionProvider: () -> RemoteScreenSession?) {
    enum class ModifierKey(val keysym: Int, val symbol: String, val label: String) {
        Control(0xffe3, "⌃", "Ctrl"),
        Option(0xffe7, "⌥", "Opt"),
        Command(0xffeb, "⌘", "Cmd"),
        Shift(0xffe1, "⇧", "Shift"),
    }

    enum class LatchState { Off, Once, Locked }

    private val latches = mutableStateMapOf<ModifierKey, LatchState>()
    var onCursorMoved: (() -> Unit)? = null

    fun latch(mod: ModifierKey): LatchState = latches[mod] ?: LatchState.Off

    fun toggle(mod: ModifierKey) {
        cursorMoved()
        latches[mod] = when (latch(mod)) {
            LatchState.Off -> LatchState.Once
            LatchState.Once -> LatchState.Locked
            LatchState.Locked -> LatchState.Off
        }
    }

    fun clearLatches() {
        latches.clear()
    }

    fun cursorMoved() {
        onCursorMoved?.invoke()
    }

    private val anyLatched: Boolean get() = latches.values.any { it != LatchState.Off }

    fun tap(keysym: Int) {
        press(keysym)
        cursorMoved()
    }

    private fun press(keysym: Int) {
        val session = sessionProvider() ?: return
        val held = ModifierKey.entries.filter { latch(it) != LatchState.Off }
        for (mod in held) session.key(mod.keysym, true)
        session.key(keysym, true)
        session.key(keysym, false)
        for (mod in held.asReversed()) session.key(mod.keysym, false)
        for (mod in held) if (latch(mod) == LatchState.Once) latches[mod] = LatchState.Off
    }

    fun type(text: String) {
        if (text.isEmpty()) return
        val session = sessionProvider() ?: return
        if (!anyLatched) {
            session.type(text)
            return
        }
        val shifted = latch(ModifierKey.Shift) != LatchState.Off
        text.codePoints().forEach { cp ->
            keysymForCodePoint(if (shifted) Character.toUpperCase(cp) else cp)?.let(::tap)
        }
    }

    fun backspace(count: Int = 1) = edit(BACKSPACE, count)

    fun forwardDelete(count: Int = 1) = edit(DELETE, count)

    fun moveCursor(delta: Int) = edit(if (delta < 0) LEFT else RIGHT, abs(delta))

    private fun edit(keysym: Int, count: Int) = repeat(count) {
        if (anyLatched) tap(keysym) else press(keysym)
    }

    companion object {
        const val BACKSPACE = 0xff08
        const val DELETE = 0xffff
        const val RETURN = 0xff0d
        const val TAB = 0xff09
        const val ESCAPE = 0xff1b
        const val LEFT = 0xff51
        const val UP = 0xff52
        const val RIGHT = 0xff53
        const val DOWN = 0xff54
        const val F1 = 0xffbe

        fun keysymForCodePoint(codePoint: Int): Int? = when (codePoint) {
            0x0a, 0x0d -> RETURN
            0x09 -> TAB
            in 0x20..0x7e, in 0xa0..0xff -> codePoint
            in 0x100..0x10ffff -> 0x0100_0000 or codePoint
            else -> null
        }
    }
}

/** Hardware keyboard translator tracking held keys so Shift release never sticks keys. */
class HardwareKeyHandler {
    private val pressed = mutableMapOf<Int, Int>()

    fun handle(session: RemoteScreenSession, event: KeyEvent): Boolean {
        val down = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> return false
        }
        val keyCode = event.keyCode
        val keysym = when {
            !down -> pressed.remove(keyCode) ?: keysymFor(event)
            event.repeatCount > 0 -> pressed[keyCode] ?: keysymFor(event)?.also { pressed[keyCode] = it }
            else -> keysymFor(event)?.also { pressed[keyCode] = it } ?: run {
                pressed.remove(keyCode)
                null
            }
        } ?: return false
        session.key(keysym, down)
        return true
    }

    fun clear() = pressed.clear()

    companion object {
        fun keysymFor(event: KeyEvent): Int? {
            SPECIAL[event.keyCode]?.let { return it }
            val ch = event.getUnicodeChar(
                event.metaState and (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON),
            )
            if (ch <= 0) return null
            return if (ch in 0x20..0x7e || ch in 0xa0..0xff) ch else 0x0100_0000 or ch
        }

        private val SPECIAL = mapOf(
            KeyEvent.KEYCODE_ENTER to 0xff0d,
            KeyEvent.KEYCODE_NUMPAD_ENTER to 0xff8d,
            KeyEvent.KEYCODE_DEL to 0xff08,
            KeyEvent.KEYCODE_FORWARD_DEL to 0xffff,
            KeyEvent.KEYCODE_TAB to 0xff09,
            KeyEvent.KEYCODE_ESCAPE to 0xff1b,
            KeyEvent.KEYCODE_DPAD_LEFT to 0xff51,
            KeyEvent.KEYCODE_DPAD_UP to 0xff52,
            KeyEvent.KEYCODE_DPAD_RIGHT to 0xff53,
            KeyEvent.KEYCODE_DPAD_DOWN to 0xff54,
            KeyEvent.KEYCODE_MOVE_HOME to 0xff50,
            KeyEvent.KEYCODE_MOVE_END to 0xff57,
            KeyEvent.KEYCODE_PAGE_UP to 0xff55,
            KeyEvent.KEYCODE_PAGE_DOWN to 0xff56,
            KeyEvent.KEYCODE_SHIFT_LEFT to 0xffe1,
            KeyEvent.KEYCODE_SHIFT_RIGHT to 0xffe2,
            KeyEvent.KEYCODE_CTRL_LEFT to 0xffe3,
            KeyEvent.KEYCODE_CTRL_RIGHT to 0xffe4,
            KeyEvent.KEYCODE_CAPS_LOCK to 0xffe5,
            // macOS Screen Sharing reads Meta as Option and Super as Command.
            KeyEvent.KEYCODE_META_LEFT to 0xffeb,
            KeyEvent.KEYCODE_META_RIGHT to 0xffec,
            KeyEvent.KEYCODE_ALT_LEFT to 0xffe7,
            KeyEvent.KEYCODE_ALT_RIGHT to 0xffe8,
            KeyEvent.KEYCODE_SPACE to 0x20,
            KeyEvent.KEYCODE_F1 to 0xffbe,
            KeyEvent.KEYCODE_F2 to 0xffbf,
            KeyEvent.KEYCODE_F3 to 0xffc0,
            KeyEvent.KEYCODE_F4 to 0xffc1,
            KeyEvent.KEYCODE_F5 to 0xffc2,
            KeyEvent.KEYCODE_F6 to 0xffc3,
            KeyEvent.KEYCODE_F7 to 0xffc4,
            KeyEvent.KEYCODE_F8 to 0xffc5,
            KeyEvent.KEYCODE_F9 to 0xffc6,
            KeyEvent.KEYCODE_F10 to 0xffc7,
            KeyEvent.KEYCODE_F11 to 0xffc8,
            KeyEvent.KEYCODE_F12 to 0xffc9,
        )
    }
}

/** Grapheme-aware diffing bounded to the last 3 words so IME autocorrect never rewrites older Mac text. */
internal class BoundedTypedText(
    private val type: (String) -> Unit,
    private val backspace: (Int) -> Unit,
) {
    private var text = ""

    fun change(newText: String): Boolean {
        val limit = lastWordsStart(text)
        val common = commonStart(text, newText)
        if (common >= limit || common == newText.length) {
            replaceFrom(common, newText)
            return true
        }
        val kept = text.substring(0, limit)
        val cut = kept + newText.substring(startOfWord(newText, words(kept)))
        replaceFrom(commonStart(text, cut), cut)
        return false
    }

    private fun replaceFrom(start: Int, newText: String) {
        val removed = characters(text.substring(start))
        if (removed > 0) backspace(removed)
        if (start < newText.length) type(newText.substring(start))
        text = newText
    }

    companion object {
        fun characters(text: String): Int {
            val breaks = BreakIterator.getCharacterInstance().apply { setText(text) }
            var count = 0
            while (breaks.next() != BreakIterator.DONE) count++
            return count
        }

        fun previousCharacter(text: String, position: Int): Int =
            BreakIterator.getCharacterInstance().apply { setText(text) }.preceding(position).coerceAtLeast(0)

        private const val WORDS = 3
        private val WORD = Regex("\\S+")
        private fun words(text: String): Int = WORD.findAll(text).count()
        private fun startOfWord(text: String, index: Int): Int =
            WORD.findAll(text).elementAtOrNull(index)?.range?.first ?: text.length
        private fun lastWordsStart(text: String): Int {
            val w = words(text)
            return if (w <= WORDS) 0 else startOfWord(text, w - WORDS)
        }
        private fun commonStart(one: String, other: String): Int {
            var same = one.commonPrefixWith(other).length
            while (!isBoundary(one, same) || !isBoundary(other, same)) same--
            return same
        }
        private fun isBoundary(text: String, pos: Int): Boolean =
            pos <= 0 || pos >= text.length || BreakIterator.getCharacterInstance().apply { setText(text) }.isBoundary(pos)
    }
}

@Stable
class RemoteImeController {
    internal var view: RemoteScreenImeView? = null

    fun show() {
        val v = view ?: return
        v.requestFocus()
        v.imm().showSoftInput(v, 0)
    }

    fun hide() {
        val v = view ?: return
        v.imm().hideSoftInputFromWindow(v.windowToken, 0)
    }
}

@Composable
fun rememberRemoteImeController(): RemoteImeController = remember { RemoteImeController() }

/**
 * Zero-chrome soft-keyboard & hardware-key focus bridge.
 * Always sets `IME_FLAG_NO_PERSONALIZED_LEARNING` so Android keyboards never learn remote passwords.
 */
@Composable
fun RemoteImeBridge(
    controller: RemoteImeController,
    keyboard: ScreenKeyboardController,
    onHardwareKey: (KeyEvent) -> Boolean,
    modifier: Modifier = Modifier,
    holdFocus: Boolean = true,
    plainKeys: Boolean = false,
) {
    AndroidView(
        factory = { context -> RemoteScreenImeView(context).also { controller.view = it } },
        update = { view ->
            view.keyboard = keyboard
            keyboard.onCursorMoved = view::forgetText
            view.plainKeys = plainKeys
            view.onHardwareKey = onHardwareKey
            controller.view = view
            if (holdFocus && !view.hasFocus()) view.requestFocus()
        },
        onRelease = { if (controller.view === it) controller.view = null },
        modifier = modifier,
    )
}

@SuppressLint("ViewConstructor")
internal class RemoteScreenImeView(context: Context) : View(context) {
    var keyboard: ScreenKeyboardController? = null
    var onHardwareKey: ((KeyEvent) -> Boolean)? = null

    var plainKeys = false
        set(value) {
            if (field == value) return
            field = value
            restartInput()
        }

    private val connections = mutableListOf<Connection>()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or if (plainKeys) {
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else {
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        return Connection().also { connections += it }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        onHardwareKey?.invoke(event) == true || super.dispatchKeyEvent(event)

    fun forgetText() {
        if (connections.any { !it.isEmpty }) restartInput()
    }

    private fun restartInput() {
        connections.forEach { it.stop() }
        connections.clear()
        imm().restartInput(this)
    }

    private inner class Connection : BaseInputConnection(this, true) {
        private val content = SpannableStringBuilder().also { Selection.setSelection(it, 0) }
        private val typed = BoundedTypedText(
            type = { keyboard?.type(it) },
            backspace = { keyboard?.backspace(it) },
        )
        private var batches = 0
        private var stopped = false

        val isEmpty: Boolean get() = content.isEmpty()

        fun stop() {
            stopped = true
        }

        override fun closeConnection() {
            super.closeConnection()
            stop()
            connections -= this
        }

        override fun getEditable(): Editable = content

        override fun beginBatchEdit(): Boolean {
            batches++
            return true
        }

        override fun endBatchEdit(): Boolean {
            if (batches > 0) batches--
            sync()
            return batches > 0
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean =
            super.commitText(text, newCursorPosition).also { sync() }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean =
            super.setComposingText(text, newCursorPosition).also { sync() }

        override fun setSelection(start: Int, end: Int): Boolean =
            super.setSelection(start, end).also { sync() }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val moreBefore = beforeLength - Selection.getSelectionStart(content)
            val moreAfter = afterLength - (content.length - Selection.getSelectionEnd(content))
            super.deleteSurroundingText(beforeLength, afterLength)
            sync()
            if (stopped) return true
            if (moreBefore > 0) keyboard?.backspace(moreBefore)
            if (moreAfter > 0) keyboard?.forwardDelete(moreAfter)
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action != KeyEvent.ACTION_DOWN || stopped) return true
            if (event.keyCode == KeyEvent.KEYCODE_DEL) {
                val start = Selection.getSelectionStart(content)
                val end = Selection.getSelectionEnd(content)
                when {
                    start != end -> {
                        content.delete(minOf(start, end), maxOf(start, end))
                        sync()
                    }
                    start > 0 -> {
                        content.delete(BoundedTypedText.previousCharacter(content.toString(), start), start)
                        sync()
                    }
                    else -> keyboard?.backspace()
                }
                return true
            }
            val ks = HardwareKeyHandler.keysymFor(event) ?: return true
            keyboard?.tap(ks)
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            if (!stopped) keyboard?.tap(ScreenKeyboardController.RETURN)
            return true
        }

        private fun sync() {
            if (stopped || batches > 0) return
            val text = content.toString()
            if (!typed.change(text)) {
                restartInput()
                return
            }
            if (stopped) return
            val cursor = Selection.getSelectionEnd(content)
            if (cursor in 0 until content.length) {
                keyboard?.moveCursor(-BoundedTypedText.characters(text.substring(cursor)))
                restartInput()
                return
            }
            val compStart = getComposingSpanStart(content)
            if (content.length > 2000 && compStart < 0) {
                restartInput()
                return
            }
            imm().updateSelection(
                this@RemoteScreenImeView,
                Selection.getSelectionStart(content),
                Selection.getSelectionEnd(content),
                compStart,
                getComposingSpanEnd(content),
            )
        }
    }
}

private fun View.imm(): InputMethodManager =
    context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
