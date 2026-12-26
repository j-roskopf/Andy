// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) TouchInput.kt, PreciseTaps.kt & MouseInput.kt.
package com.joetr.andy.mobile.ui.screen

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.unit.IntSize
import com.joetr.andy.mobile.data.ScreenPointerMode
import com.joetr.andy.mobile.data.screen.RemotePointerButton
import com.joetr.andy.mobile.data.screen.RemoteScreenSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

@Stable
class ScreenPointerState(mode: ScreenPointerMode) {
    var mode by mutableStateOf(mode)
    var precise by mutableStateOf(false)
        internal set
    var finger by mutableStateOf(Offset.Zero)
        internal set
    internal var position: Offset? = null
}

/**
 * Full-featured touch input for High Performance mode:
 * - Direct mode: when zoomed in / overflowing, 1-finger drag pans the viewport smoothly;
 *   when fitted (zoom 1×), 1-finger drag clicks & drags. Tap clicks immediately (with 40dp
 *   double/triple-tap pinning), 2-finger pinch zooms & pans simultaneously, 2-finger parallel
 *   drag scrolls the Mac, 2-finger tap right-clicks, and long-press enters Precise loupe mode
 *   (fine aim, 2nd-finger click, hold 2nd finger to mouse-drag even while zoomed).
 * - Trackpad mode: relative accelerated movement (auto-panning to follow the cursor), tap-drag,
 *   2-finger scroll/right-click, pinch zoom & pan, 3-finger swipes for Mission Control / App
 *   Windows / Spaces, long-press Precise mode.
 */
suspend fun PointerInputScope.screenTouchInput(
    session: RemoteScreenSession,
    pointer: ScreenPointerState,
    viewport: ScreenViewport,
    contentSize: IntSize,
    onSwipe: (MacShortcutAction) -> Unit,
    onPreciseStart: () -> Unit,
    onPointerClick: () -> Unit = {},
) = coroutineScope {
    val swipeDistance = SWIPE_DISTANCE_DP * density
    val slop = viewConfiguration.touchSlop
    val longPress = viewConfiguration.longPressTimeoutMillis
    val doubleTap = viewConfiguration.doubleTapTimeoutMillis
    var pendingClick: Job? = null
    var lastTap: TouchTap? = null

    fun clamp(point: Offset) = Offset(
        point.x.coerceIn(0f, (contentSize.width - 1).coerceAtLeast(0).toFloat()),
        point.y.coerceIn(0f, (contentSize.height - 1).coerceAtLeast(0).toFloat()),
    )

    fun moveTo(point: Offset) {
        val clamped = clamp(point)
        pointer.position = clamped
        session.movePointer(clamped.x.toInt(), clamped.y.toInt())
    }

    fun here(): Pair<Int, Int> {
        val point = pointer.position ?: Offset(contentSize.width / 2f, contentSize.height / 2f)
        return point.x.toInt() to point.y.toInt()
    }

    fun press(button: RemotePointerButton) = here().let { (x, y) ->
        onPointerClick()
        session.pressPointer(button, x, y)
    }

    fun release(button: RemotePointerButton) = here().let { (x, y) ->
        session.releasePointer(button, x, y)
    }

    fun click(button: RemotePointerButton = RemotePointerButton.Primary) {
        press(button)
        release(button)
    }

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.type == PointerType.Mouse) return@awaitEachGesture
        val mode = pointer.mode
        val onPicture = mode == ScreenPointerMode.Trackpad || viewport.bounds.contains(down.position)

        val followsTap = pendingClick?.isActive == true
        pendingClick?.cancel()
        pendingClick = null
        var owedClick = followsTap
        fun payOwedClick() {
            if (owedClick) click()
            owedClick = false
        }

        if (mode == ScreenPointerMode.Trackpad) {
            session.cursor.value.position?.let {
                pointer.position = Offset(it.x.toFloat(), it.y.toFloat())
            }
        }
        var stays = mode == ScreenPointerMode.Direct && onPicture &&
            isSecondTap(lastTap, TouchTap(down.position, down.uptimeMillis), doubleTap, DOUBLE_TAP_DISTANCE_DP * density)
        lastTap = null
        var landed = false
        fun land() {
            stays = false
            landed = true
            moveTo(viewport.toContent(down.position))
        }
        // When the viewport can pan, wait until tap/long-press/drag before moving the remote cursor
        // so 1-finger panning does not jump the Mac pointer around.
        if (mode == ScreenPointerMode.Direct && onPicture && !stays && !viewport.canPan) land()

        var phase = TouchPhase.Undecided
        var last = down.position
        var lastTime = down.uptimeMillis
        var buttonDown = false
        var maxFingers = 1
        var cancelled = false
        var preciseFingerStart = Offset.Zero
        var precisePointerStart = Offset.Zero
        val preciseTaps = PreciseTapsHelper(slop, longPress, doubleTap, ::press, ::release)
        var preciseOthers = 0
        var twoStartCentroid = Offset.Zero
        var twoStartSpan = 0f
        var lastCentroid = Offset.Zero
        var lastSpan = 0f
        var fingers = 0

        fun startPrecise(at: Offset) {
            payOwedClick()
            if (mode == ScreenPointerMode.Direct && onPicture && !landed) land()
            phase = TouchPhase.Precise
            preciseFingerStart = at
            precisePointerStart = pointer.position ?: clamp(viewport.toContent(at))
            pointer.position = precisePointerStart
            pointer.finger = at
            pointer.precise = true
            onPreciseStart()
        }

        try {
            while (true) {
                val holdsAt = preciseTaps.holdsAt.takeIf { phase == TouchPhase.Precise }
                val event: PointerEvent? = if (holdsAt != null) {
                    val remaining = holdsAt - lastTime
                    if (remaining <= 0) null else withTimeoutOrNull(remaining) { awaitPointerEvent() }
                } else if (phase == TouchPhase.Undecided && onPicture) {
                    val remaining = longPress - (lastTime - down.uptimeMillis)
                    if (remaining <= 0) null else withTimeoutOrNull(remaining) { awaitPointerEvent() }
                } else {
                    awaitPointerEvent()
                }
                if (event == null && holdsAt != null) {
                    lastTime = holdsAt
                    if (preciseTaps.update(preciseOthers, pointer.finger, holdsAt) == PreciseTapsHelper.Pointer.StartsAgain) {
                        preciseFingerStart = pointer.finger
                        precisePointerStart = pointer.position!!
                    }
                    continue
                }
                if (event == null) {
                    startPrecise(last)
                    continue
                }
                event.changes.firstOrNull()?.let { lastTime = it.uptimeMillis }
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    cancelled = event.changes.any { it.isConsumed }
                    break
                }
                maxFingers = max(maxFingers, pressed.size)

                if (phase == TouchPhase.Precise) {
                    val first = pressed.firstOrNull { it.id == down.id }
                    if (first == null) {
                        preciseTaps.end()
                        pointer.precise = false
                        phase = TouchPhase.Finished
                    } else {
                        preciseOthers = pressed.size - 1
                        val movement = preciseTaps.update(preciseOthers, first.position, lastTime)
                        val fingerMoved = first.position != pointer.finger
                        pointer.finger = first.position
                        if (movement == PreciseTapsHelper.Pointer.StartsAgain) {
                            preciseFingerStart = first.position
                            precisePointerStart = pointer.position!!
                        } else if (movement == PreciseTapsHelper.Pointer.Follows && fingerMoved) {
                            val moved = (first.position - preciseFingerStart) * (PRECISE_SPEED * viewport.contentPerScreenPixel)
                            moveTo(precisePointerStart + moved)
                            viewport.reveal(pointer.position!!, REVEAL_MARGIN)
                        }
                    }
                    event.changes.forEach { it.consume() }
                    continue
                }
                if (phase == TouchPhase.Finished) {
                    event.changes.forEach { it.consume() }
                    continue
                }

                if (pressed.size >= 2) {
                    val centroid = pressed.fold(Offset.Zero) { sum, c -> sum + c.position } / pressed.size.toFloat()
                    val span = pressed.map { (it.position - centroid).getDistance() }.average().toFloat()
                    if (mode == ScreenPointerMode.Trackpad && pressed.size >= 3 && phase != TouchPhase.ThreeFingers) {
                        if (buttonDown) release(RemotePointerButton.Primary)
                        buttonDown = false
                        payOwedClick()
                        phase = TouchPhase.ThreeFingers
                        twoStartCentroid = centroid
                    }
                    when (phase) {
                        TouchPhase.Undecided, TouchPhase.Moving, TouchPhase.Dragging, TouchPhase.Panning -> {
                            if (buttonDown) release(RemotePointerButton.Primary)
                            buttonDown = false
                            payOwedClick()
                            phase = TouchPhase.TwoFingers
                            twoStartCentroid = centroid
                            twoStartSpan = span
                        }
                        TouchPhase.TwoFingers -> if (pressed.size != fingers) {
                            twoStartCentroid = centroid
                            twoStartSpan = span
                        } else when {
                            abs(span - twoStartSpan) > slop * PINCH_SLOP_FACTOR -> phase = TouchPhase.Pinching
                            (centroid - twoStartCentroid).getDistance() > slop -> phase = TouchPhase.Scrolling
                        }
                        TouchPhase.Scrolling -> if (pressed.size == fingers) {
                            val delta = centroid - lastCentroid
                            session.scroll(delta.x / density, delta.y / density)
                        }
                        TouchPhase.Pinching -> if (pressed.size == fingers) {
                            val factor = if (lastSpan > 0f && span > 0f) span / lastSpan else 1f
                            viewport.transform(centroid, centroid - lastCentroid, factor)
                        }
                        TouchPhase.ThreeFingers -> if (pressed.size != fingers) {
                            twoStartCentroid = centroid
                        } else {
                            threeFingerSwipeAction(centroid - twoStartCentroid, swipeDistance)?.let { action ->
                                onSwipe(action)
                                phase = TouchPhase.Finished
                            }
                        }
                        else -> Unit
                    }
                    fingers = pressed.size
                    lastCentroid = centroid
                    lastSpan = span
                    event.changes.forEach { it.consume() }
                    continue
                }
                fingers = pressed.size
                if (phase.isTwoFinger || !onPicture) {
                    event.changes.forEach { it.consume() }
                    continue
                }

                val change = pressed.first()
                if (phase == TouchPhase.Undecided && (change.position - down.position).getDistance() > slop) {
                    phase = when {
                        mode == ScreenPointerMode.Direct && viewport.canPan -> TouchPhase.Panning
                        mode == ScreenPointerMode.Direct -> TouchPhase.Dragging
                        owedClick -> TouchPhase.Dragging
                        else -> TouchPhase.Moving
                    }
                    owedClick = false
                    if (phase == TouchPhase.Panning) {
                        viewport.panBy(change.position - down.position)
                    } else if (phase == TouchPhase.Dragging) {
                        if (mode == ScreenPointerMode.Direct && !landed) land()
                        press(RemotePointerButton.Primary)
                        buttonDown = true
                    }
                } else if (phase == TouchPhase.Panning) {
                    val delta = change.position - last
                    if (delta != Offset.Zero) viewport.panBy(delta)
                }
                if (phase == TouchPhase.Moving || phase == TouchPhase.Dragging) {
                    val delta = change.position - last
                    if (delta != Offset.Zero) {
                        if (mode == ScreenPointerMode.Direct) {
                            moveTo(viewport.toContent(change.position))
                        } else {
                            val elapsed = (change.uptimeMillis - change.previousUptimeMillis).coerceAtLeast(1)
                            val speed = delta.getDistance() / density / elapsed
                            val gain = 1f + minOf(MAX_EXTRA_GAIN, speed * ACCELERATION)
                            val start = pointer.position ?: Offset(contentSize.width / 2f, contentSize.height / 2f)
                            moveTo(start + delta * (gain * viewport.contentPerScreenPixel))
                            viewport.reveal(pointer.position!!, REVEAL_MARGIN)
                        }
                    }
                }
                last = change.position
                change.consume()
            }
        } finally {
            if (buttonDown) release(RemotePointerButton.Primary)
            preciseTaps.end()
            pointer.precise = false
        }
        if (cancelled) return@awaitEachGesture
        when {
            phase == TouchPhase.TwoFingers && maxFingers == 2 && lastTime - down.uptimeMillis < longPress -> {
                if (mode == ScreenPointerMode.Direct && onPicture && !landed) land()
                click(RemotePointerButton.Secondary)
            }
            phase != TouchPhase.Undecided || !onPicture -> payOwedClick()
            mode == ScreenPointerMode.Direct -> {
                if (!stays && !landed) land()
                click()
                lastTap = TouchTap(down.position, lastTime)
            }
            owedClick -> {
                click()
                click()
            }
            else -> pendingClick = launch {
                delay(doubleTap)
                click()
            }
        }
    }
}

/** Hardware mouse / touchpad input handler. */
suspend fun PointerInputScope.screenMouseInput(
    session: RemoteScreenSession,
    isOnPicture: (Offset) -> Boolean,
    toRemote: (Float, Float) -> Pair<Int, Int>,
) {
    awaitPointerEventScope {
        var previous = PointerButtons(0)
        var x = 0
        var y = 0
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
                val inside = isOnPicture(change.position)
                if (inside) {
                    val mapped = toRemote(change.position.x, change.position.y)
                    x = mapped.first
                    y = mapped.second
                }
                val buttons = event.buttons
                when (event.type) {
                    PointerEventType.Move, PointerEventType.Enter -> if (inside) session.movePointer(x, y)
                    PointerEventType.Press, PointerEventType.Release -> {
                        syncMouseButton(session, RemotePointerButton.Primary, previous.isPrimaryPressed, buttons.isPrimaryPressed, x, y)
                        syncMouseButton(session, RemotePointerButton.Secondary, previous.isSecondaryPressed, buttons.isSecondaryPressed, x, y)
                        syncMouseButton(session, RemotePointerButton.Middle, previous.isTertiaryPressed, buttons.isTertiaryPressed, x, y)
                    }
                    PointerEventType.Scroll -> {
                        val delta = change.scrollDelta
                        session.scroll(-delta.x * WHEEL_STEP_POINTS, -delta.y * WHEEL_STEP_POINTS)
                    }
                }
                previous = buttons
                change.consume()
            }
        } finally {
            if (previous.isPrimaryPressed) session.releasePointer(RemotePointerButton.Primary, x, y)
            if (previous.isSecondaryPressed) session.releasePointer(RemotePointerButton.Secondary, x, y)
            if (previous.isTertiaryPressed) session.releasePointer(RemotePointerButton.Middle, x, y)
        }
    }
}

private fun syncMouseButton(
    session: RemoteScreenSession,
    button: RemotePointerButton,
    was: Boolean,
    now: Boolean,
    x: Int,
    y: Int,
) {
    when {
        now && !was -> session.pressPointer(button, x, y)
        was && !now -> session.releasePointer(button, x, y)
    }
}

internal data class TouchTap(val position: Offset, val uptimeMillis: Long)

internal fun isSecondTap(previous: TouchTap?, next: TouchTap, timeoutMillis: Long, distance: Float): Boolean =
    previous != null &&
        next.uptimeMillis - previous.uptimeMillis <= timeoutMillis &&
        (next.position - previous.position).getDistance() <= distance

internal fun threeFingerSwipeAction(moved: Offset, distance: Float): MacShortcutAction? {
    val x = abs(moved.x)
    val y = abs(moved.y)
    if (maxOf(x, y) < distance) return null
    return when {
        y >= x && moved.y < 0 -> MacShortcutAction.MissionControl
        y >= x -> MacShortcutAction.ApplicationWindows
        moved.x < 0 -> MacShortcutAction.DesktopRight
        else -> MacShortcutAction.DesktopLeft
    }
}

private enum class TouchPhase {
    Undecided, Moving, Dragging, Panning, Precise, TwoFingers, Scrolling, Pinching, ThreeFingers, Finished;
    val isTwoFinger: Boolean
        get() = this == TwoFingers || this == Scrolling || this == Pinching || this == ThreeFingers
}

internal class PreciseTapsHelper(
    private val slop: Float,
    private val holdMillis: Long,
    private val doubleTapMillis: Long,
    private val press: (RemotePointerButton) -> Unit,
    private val release: (RemotePointerButton) -> Unit,
) {
    enum class Pointer { Follows, Stays, StartsAgain }

    private var tapStart: Long? = null
    private var most = 0
    private var anchor = Offset.Zero
    private var staysUntil: Long? = null
    private var buttonDown = false

    val holdsAt: Long? get() = tapStart?.takeIf { most == 1 && !buttonDown }?.plus(holdMillis)

    fun update(others: Int, finger: Offset, time: Long): Pointer {
        if (others > 0) {
            val start = tapStart ?: time.also {
                tapStart = it
                most = 0
                anchor = finger
            }
            most = max(most, others)
            if (buttonDown) return Pointer.Follows
            if (most > 1 || !(movedFrom(finger) || time - start >= holdMillis)) return Pointer.Stays
            press(RemotePointerButton.Primary)
            buttonDown = true
            return Pointer.StartsAgain
        }
        tapStart?.let { start ->
            tapStart = null
            if (buttonDown) {
                end()
                return Pointer.Follows
            }
            if (time - start < holdMillis) {
                val button = if (most == 1) RemotePointerButton.Primary else RemotePointerButton.Secondary
                press(button)
                release(button)
            }
            anchor = finger
            staysUntil = time + doubleTapMillis
            return Pointer.Stays
        }
        val until = staysUntil ?: return Pointer.Follows
        if (time <= until && !movedFrom(finger)) return Pointer.Stays
        staysUntil = null
        return Pointer.StartsAgain
    }

    fun end() {
        if (buttonDown) release(RemotePointerButton.Primary)
        buttonDown = false
    }

    private fun movedFrom(finger: Offset) = (finger - anchor).getDistance() > slop
}

private const val SWIPE_DISTANCE_DP = 48f
private const val DOUBLE_TAP_DISTANCE_DP = 40f
private const val PINCH_SLOP_FACTOR = 0.65f
private const val PRECISE_SPEED = 0.5f
private const val ACCELERATION = 1.5f
private const val MAX_EXTRA_GAIN = 2f
private const val REVEAL_MARGIN = 96f
private const val WHEEL_STEP_POINTS = 24f
