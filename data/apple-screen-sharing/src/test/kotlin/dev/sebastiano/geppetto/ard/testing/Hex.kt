// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Test helpers shared by the ported tests. Changed: written for Kotlin.
package dev.sebastiano.geppetto.ard.testing

/** Bytes from hex digits; spaces and newlines are ignored. */
fun hex(text: String): ByteArray {
    val digits = text.filter { !it.isWhitespace() }
    require(digits.length % 2 == 0) { "odd number of hex digits" }
    return ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
