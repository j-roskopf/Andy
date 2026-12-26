// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/EncryptedInput.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. The message type is the literal 0x10 rather than a
// reference to ClientMessageType, which is ported separately.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.wire.WireWriter

/**
 * `EncryptedInputEvent` (`0x10`): a key or pointer event as Screen Sharing.app sends every one of
 * them (Docs/protocol/apple-screen-sharing.md, "Apple's viewer and input").
 *
 *     10 | u8 flags | one AES-128-ECB block under the record layer's key
 *
 * The block holds a key event or a pointer event; which one shows in where its `0xff` marker is.
 * Besides hiding input from the record layer's known-plaintext structure, the Mac takes pointer
 * events sent this way as coming from a viewer that may drag files in and out: a drag announced
 * by a viewer whose pointer events are plain is not picked up.
 *
 * This file only lays the block out; encrypting it needs the session's key (`InputCipher` in the
 * crypto package).
 */
object EncryptedInputEvent {
    const val BLOCK_LENGTH = 16

    private const val MESSAGE_TYPE = 0x10 // ClientMessageType.encryptedInputEvent

    /**
     * The flag byte this client sends: nothing but the event. The Mac then counts clicks itself,
     * from the elapsed times and its own double-click setting, and maps a key by its keysym.
     *
     * Screen Sharing.app sets bit 0 and puts its own click count in bits 1–3 of a pointer event
     * (`01` with no button down, `03` while one is, read from screensharingd). On a key event it
     * sends `03` and fills in its keyboard's type and the key's virtual code, which the Mac then
     * goes by: with `03` and those fields zero, ⌘Space did nothing on macOS 27.0.1, while `00`
     * and `01` typed as a plain key event does.
     */
    val plainFlags: UByte = 0x00u

    /**
     * A pointer event's block: six zero bytes, the microseconds since the event before it (what
     * the Mac times double clicks by), the marker, the button mask (Apple's numbering: bit 0 left,
     * bit 1 right, bit 2 centre), x, y.
     */
    fun pointerBlock(buttonMask: UByte, x: UShort, y: UShort, elapsedMicroseconds: UInt): ByteArray {
        val writer = WireWriter(BLOCK_LENGTH)
        writer.zeros(6)
        writer.u32(elapsedMicroseconds)
        writer.u8(0xff)
        writer.u8(buttonMask)
        writer.u16(x)
        writer.u16(y)
        return writer.data
    }

    /**
     * A key event's block: the marker, the down flag, the keysym, the microseconds since the
     * event before it, and six bytes Screen Sharing.app fills with its keyboard's type and the
     * key's virtual code. Left zero, the Mac maps the keysym through its own layout, as it does
     * for a plain key event.
     */
    fun keyBlock(keysym: UInt, isDown: Boolean, elapsedMicroseconds: UInt): ByteArray {
        val writer = WireWriter(BLOCK_LENGTH)
        writer.u8(0xff)
        writer.u8(if (isDown) 1 else 0)
        writer.u32(keysym)
        writer.u32(elapsedMicroseconds)
        writer.zeros(6)
        return writer.data
    }

    /** The message around an encrypted block. */
    fun message(flags: UByte, sealedBlock: ByteArray): ByteArray {
        val writer = WireWriter(2 + BLOCK_LENGTH)
        writer.u8(MESSAGE_TYPE)
        writer.u8(flags)
        writer.bytes(sealedBlock)
        return writer.data
    }

    sealed interface Event {
        data class Pointer(val buttonMask: UByte, val x: UShort, val y: UShort) : Event

        data class Key(val keysym: UInt, val isDown: Boolean) : Event
    }

    /** Reads a decrypted block; `null` when it carries neither marker. */
    fun parse(block: ByteArray): Event? {
        if (block.size != BLOCK_LENGTH) return null
        fun at(index: Int): Int = block[index].toInt() and 0xFF
        if (at(10) == 0xff && at(0) == 0) {
            return Event.Pointer(
                buttonMask = at(11).toUByte(),
                x = ((at(12) shl 8) or at(13)).toUShort(),
                y = ((at(14) shl 8) or at(15)).toUShort(),
            )
        }
        if (at(0) == 0xff) {
            var keysym = 0u
            for (index in 2..5) keysym = (keysym shl 8) or at(index).toUInt()
            return Event.Key(keysym, at(1) != 0)
        }
        return null
    }
}
