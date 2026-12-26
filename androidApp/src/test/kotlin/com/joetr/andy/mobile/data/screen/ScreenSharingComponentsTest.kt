package com.joetr.andy.mobile.data.screen

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.joetr.andy.mobile.data.networkaccess.ScreenFocusEventDto
import com.joetr.andy.mobile.data.vnc.Framebuffer
import com.joetr.andy.mobile.data.vnc.VncStreamQuality
import com.joetr.andy.mobile.ui.screen.BoundedTypedText
import com.joetr.andy.mobile.ui.screen.MacModifier
import com.joetr.andy.mobile.ui.screen.MacShortcutAction
import com.joetr.andy.mobile.ui.screen.MacShortcutSet
import com.joetr.andy.mobile.ui.screen.ScreenViewport
import com.joetr.andy.mobile.ui.screen.ShortcutSource
import com.joetr.andy.mobile.ui.screen.TouchTap
import com.joetr.andy.mobile.ui.screen.isSecondTap
import com.joetr.andy.mobile.ui.screen.threeFingerSwipeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ScreenSharingComponentsTest {
    @Test
    fun playoutCushionGrowsOnUnderrunAndDropsExcessBacklog() {
        val cushion = PlayoutCushion()
        assertEquals(PlayoutCushion.Decision.Play(60.milliseconds), cushion.admit(Duration.ZERO, 0.seconds))
        // Underrun grows target from 60ms -> 100ms
        assertEquals(PlayoutCushion.Decision.Play(100.milliseconds), cushion.admit(Duration.ZERO, 1.seconds))
        assertEquals(1, cushion.underruns)
        // Backlog > target + 200ms drops frames
        assertEquals(PlayoutCushion.Decision.Drop, cushion.admit(350.milliseconds, 2.seconds))
    }

    @Test
    fun displayRequestProducesEvenDimensionsAndClampsToDecoder() {
        val portrait = matchPhoneDisplayRequest(1080, 2400) { w, h -> w <= 3840 && h <= 2160 }
        assertEquals(0, portrait.pointWidth % 2)
        assertEquals(0, portrait.pointHeight % 2)
        assertTrue(portrait.pointHeight > portrait.pointWidth)
        assertTrue(portrait.pointHeight * portrait.scale <= 3840)

        assertEquals(VirtualDisplaySize.MatchPhone, VirtualDisplaySize.parse("phone"))
        assertEquals(
            VirtualDisplaySize.Fixed(1920, 1080, retina = true),
            VirtualDisplaySize.parse("1920x1080@2"),
        )
    }

    @Test
    fun macShortcutParserReadsEnabledAndSkipsDisabledEntries() {
        val json = """
            {
              "AppleSymbolicHotKeys": {
                "32": { "enabled": true, "value": { "parameters": [65535, 126, 262144] } },
                "64": { "enabled": false, "value": { "parameters": [32, 49, 1048576] } }
              }
            }
        """.trimIndent()
        val set = MacShortcutSet.fromSymbolicHotKeysJson(json)
        assertEquals(ShortcutSource.Mac, set.source)
        val mc = set.shortcuts.firstOrNull { it.first == MacShortcutAction.MissionControl }
        assertTrue(mc != null)
        assertEquals(setOf(MacModifier.Control), mc!!.second.modifiers)
        // Spotlight (id 64) was disabled on the Mac so it should be omitted from the list.
        assertNull(set.shortcuts.firstOrNull { it.first == MacShortcutAction.Spotlight })
    }

    @Test
    fun boundedTypedTextRewritesRecentWordButClampsOldChanges() {
        val typed = mutableListOf<String>()
        var backspaces = 0
        val tracker = BoundedTypedText(
            type = { typed += it },
            backspace = { backspaces += it },
        )
        assertTrue(tracker.change("teh"))
        assertEquals(listOf("teh"), typed)
        assertTrue(tracker.change("the"))
        assertEquals(2, backspaces)
        assertEquals(listOf("teh", "he"), typed)
    }

    @Test
    fun doubleTapPinningAndThreeFingerSwipesWork() {
        val first = TouchTap(Offset(100f, 100f), 1000L)
        assertTrue(isSecondTap(first, TouchTap(Offset(115f, 110f), 1200L), 300L, 40f))
        assertFalse(isSecondTap(first, TouchTap(Offset(200f, 100f), 1200L), 300L, 40f))
        assertFalse(isSecondTap(first, TouchTap(Offset(105f, 105f), 1500L), 300L, 40f))

        assertEquals(MacShortcutAction.MissionControl, threeFingerSwipeAction(Offset(0f, -60f), 48f))
        assertEquals(MacShortcutAction.ApplicationWindows, threeFingerSwipeAction(Offset(0f, 60f), 48f))
        assertEquals(MacShortcutAction.DesktopRight, threeFingerSwipeAction(Offset(-60f, 0f), 48f))
        assertEquals(MacShortcutAction.DesktopLeft, threeFingerSwipeAction(Offset(60f, 0f), 48f))
        assertNull(threeFingerSwipeAction(Offset(10f, 10f), 48f))
    }

    @Test
    fun focusEventDisablesAutocorrectForSecureFieldsAndTerminals() {
        assertTrue(ScreenFocusEventDto(secure = true, bundleId = "com.apple.Safari").prefersPlainKeys())
        assertTrue(ScreenFocusEventDto(secure = false, bundleId = "com.mitchellh.ghostty").prefersPlainKeys())
        assertTrue(ScreenFocusEventDto(secure = false, bundleId = "com.apple.Terminal").prefersPlainKeys())
        assertFalse(ScreenFocusEventDto(secure = false, bundleId = "com.apple.Notes").prefersPlainKeys())
    }

    @Test
    fun screenViewportSupportsPanByAndZoomToFillClampedToEdges() {
        val vp = ScreenViewport(maxZoom = 8f)
        vp.container = Size(1080f, 2000f)
        vp.content = Size(1920f, 1080f)

        // Fitted at 1×: letterboxed vertically, nothing overflows yet.
        assertFalse(vp.canPan)
        assertTrue(vp.fillZoom > 2f)

        // Zooming to fill makes the landscape Mac cover the portrait height and enables horizontal pan.
        vp.zoomToFill()
        assertTrue(vp.isZoomed)
        assertTrue(vp.canPan)
        val beforeLeft = vp.bounds.left
        vp.panBy(Offset(200f, 0f))
        assertTrue(vp.bounds.left > beforeLeft)

        // Panning way past edge clamps cleanly so image never detaches from container edge.
        vp.panBy(Offset(50_000f, 0f))
        assertEquals(0f, vp.bounds.left, 0.5f)
        vp.panBy(Offset(-50_000f, 0f))
        assertEquals(1080f, vp.bounds.right, 0.5f)

        vp.fit()
        assertFalse(vp.isZoomed)
        assertFalse(vp.canPan)
    }

    @Test
    fun appleStandardBlitConvertsBgrxAndClipsSafely() {
        val fb = Framebuffer(4, 3)
        // 2×2 rect at (1, 1) with BGRX bytes:
        // pixel (1,1): B=0x33, G=0x22, R=0x11, X=0x00 -> 0xFF112233
        // pixel (2,1): B=0x66, G=0x55, R=0x44, X=0x99 -> 0xFF445566
        val bgrx = byteArrayOf(
            0x33, 0x22, 0x11, 0x00, 0x66, 0x55, 0x44, 0x99.toByte(),
            0x01, 0x02, 0x03, 0x00, 0x04, 0x05, 0x06, 0x00,
        )
        AppleStandardSession.blitBgrxToFramebuffer(bgrx, fb, rx = 1, ry = 1, rw = 2, rh = 2)
        assertEquals(0xFF112233.toInt(), fb.pixels[1 * 4 + 1])
        assertEquals(0xFF445566.toInt(), fb.pixels[1 * 4 + 2])
        assertEquals(0xFF030201.toInt(), fb.pixels[2 * 4 + 1])
        assertEquals(0xFF060504.toInt(), fb.pixels[2 * 4 + 2])
        assertEquals(0, fb.pixels[0])

        // Verify quality scaling map.
        assertEquals(0.5, AppleStandardSession.serverScaleForQuality(VncStreamQuality.Compact), 0.001)
        assertEquals(0.75, AppleStandardSession.serverScaleForQuality(VncStreamQuality.Balanced), 0.001)
        assertEquals(1.0, AppleStandardSession.serverScaleForQuality(VncStreamQuality.Smooth), 0.001)
    }
}
