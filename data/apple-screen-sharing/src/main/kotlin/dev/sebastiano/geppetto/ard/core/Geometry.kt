// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Geometry.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin; only PixelSize and PixelPoint, which the cursor cache needs.
package dev.sebastiano.geppetto.ard.core

data class PixelSize(val width: Int, val height: Int) {
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    companion object {
        val zero = PixelSize(0, 0)
    }
}

/**
 * A position in remote pixels. Fractional so that scaled pointer input keeps sub-pixel precision
 * until the back end rounds it for the wire.
 */
data class PixelPoint(val x: Double, val y: Double) {
    companion object {
        val zero = PixelPoint(0.0, 0.0)
    }
}
