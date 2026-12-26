// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) DisplaySizing.kt.
package com.joetr.andy.mobile.data.screen

import kotlin.math.roundToInt

/** Virtual display size requested from macOS in High Performance mode. */
data class DisplayRequest(
    val pointWidth: Int,
    val pointHeight: Int,
    val scale: Int,
)

sealed interface VirtualDisplaySize {
    data object MatchPhone : VirtualDisplaySize

    data class Fixed(val longPoints: Int, val shortPoints: Int, val retina: Boolean) : VirtualDisplaySize {
        val scale: Int get() = if (retina) 2 else 1
    }

    companion object {
        val presets: List<Pair<Int, Int>> = listOf(
            1280 to 720,
            1440 to 900,
            1512 to 982,
            1680 to 1050,
            1920 to 1080,
            2560 to 1440,
        )

        fun parse(text: String?): VirtualDisplaySize {
            val match = text?.let { Regex("""(\d+)x(\d+)@([12])""").matchEntire(it) } ?: return MatchPhone
            val (long, short, scale) = match.destructured
            val l = long.toInt()
            val s = short.toInt()
            if (l < s || s < 640 || l > 4096) return MatchPhone
            return Fixed(l, s, scale == "2")
        }

        fun format(size: VirtualDisplaySize): String = when (size) {
            MatchPhone -> "phone"
            is Fixed -> "${size.longPoints}x${size.shortPoints}@${size.scale}"
        }

        fun label(size: VirtualDisplaySize): String = when (size) {
            MatchPhone -> "Match phone shape"
            is Fixed -> "${size.longPoints}×${size.shortPoints} ${if (size.retina) "Retina" else "1×"}"
        }
    }
}

fun displayRequestFor(
    size: VirtualDisplaySize,
    windowWidthPx: Int,
    windowHeightPx: Int,
    decoderFits: (Int, Int) -> Boolean = HevcRenderer::supportsSize,
): DisplayRequest = when (size) {
    VirtualDisplaySize.MatchPhone -> matchPhoneDisplayRequest(windowWidthPx, windowHeightPx, decoderFits)
    is VirtualDisplaySize.Fixed -> {
        val long = even(size.longPoints)
        val short = even(size.shortPoints)
        if (windowWidthPx >= windowHeightPx) {
            DisplayRequest(long, short, size.scale)
        } else {
            DisplayRequest(short, long, size.scale)
        }
    }
}

internal fun matchPhoneDisplayRequest(
    windowWidth: Int,
    windowHeight: Int,
    decoderFits: (Int, Int) -> Boolean,
): DisplayRequest {
    val landscape = windowWidth >= windowHeight
    val long = maxOf(windowWidth, windowHeight, 1)
    val short = maxOf(minOf(windowWidth, windowHeight), 1)
    val aspect = long.toDouble() / short
    var longPoints: Int
    var shortPoints: Int
    if (aspect >= MIN_LONG.toDouble() / MIN_SHORT) {
        shortPoints = maxOf(MIN_SHORT, short)
        longPoints = (shortPoints * aspect).roundToInt()
    } else {
        longPoints = maxOf(MIN_LONG, long)
        shortPoints = (longPoints / aspect).roundToInt()
    }
    longPoints = even(longPoints)
    shortPoints = even(shortPoints)
    while (!decoderFits(longPoints * SCALE, shortPoints * SCALE) && (longPoints > MIN_LONG || shortPoints > MIN_SHORT)) {
        longPoints = even(maxOf(MIN_LONG, (longPoints * SHRINK_STEP).toInt()))
        shortPoints = even(maxOf(MIN_SHORT, (shortPoints * SHRINK_STEP).toInt()))
    }
    return if (landscape) {
        DisplayRequest(longPoints, shortPoints, SCALE)
    } else {
        DisplayRequest(shortPoints, longPoints, SCALE)
    }
}

private fun even(value: Int): Int = value and 1.inv()

private const val MIN_LONG = 1280
private const val MIN_SHORT = 720
private const val SCALE = 2
private const val SHRINK_STEP = 0.95
