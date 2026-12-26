// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/PasteboardArchive.swift (upstream 854290c),
// with ClipboardItem from Packages/RemoteDesktopCore/Sources/RemoteDesktopCore/Capabilities.swift.
// Changed: translated from Swift to Kotlin. Android has no UTType, so a flavor that arrives with
// only a MIME tag is named from a short table, or "dyn.mime." and the MIME type. The diagnostic
// describe() is left out.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter

/** One item on a pasteboard: the same content in one or more flavors, keyed by type identifier. */
class ClipboardItem(val representations: Map<String, ByteArray>) {
    constructor(text: String) : this(mapOf(PLAIN_TEXT to text.encodeToByteArray()))

    /** The item's UTF-8 text flavor, if it has one. */
    val text: String? get() = representations[PLAIN_TEXT]?.decodeToString()

    override fun equals(other: Any?): Boolean =
        other is ClipboardItem && other.representations.size == representations.size &&
            representations.all { (name, data) -> other.representations[name]?.contentEquals(data) == true }

    override fun hashCode(): Int = representations.entries.sumOf { it.key.hashCode() xor it.value.contentHashCode() }

    override fun toString(): String = "ClipboardItem(${representations.mapValues { "${it.value.size} bytes" }})"

    companion object {
        const val PLAIN_TEXT = "public.utf8-plain-text"
    }
}

/** Why a pasteboard could not be sent. */
class PasteboardTooLargeException : Exception("The clipboard is too large to send to the Mac.")

/**
 * The format pasteboard contents travel in: a run of items, each a count of flavors, each flavor a
 * counted name (a uniform type identifier), a reserved word, a count of key/value tags, and
 * counted data. Every count is a big-endian 32-bit integer. The whole archive is zlib-compressed.
 */
object PasteboardArchive {
    /** Flavors larger than this are skipped when reading: a copied image can run to many megabytes. */
    const val maximumFlavorSize = 64 shl 20
    internal const val maximumName = 1024
    internal const val maximumItems = 4096

    /**
     * The most compressed archive Apple's viewer sends (rootshell 8834c77: "Apple's viewer refuses
     * to send more"). Beyond it, flavors other than text are left out, largest first.
     */
    const val maximumSentLength = 7 shl 20

    /** Flavors that are never left out to make a pasteboard fit. */
    internal val textFlavors = setOf(
        "public.utf8-plain-text", "public.utf16-plain-text", "public.utf16-external-plain-text", "public.plain-text",
        "NSStringPboardType",
    )

    /** Encodes items. An empty list produces the archive that clears the Mac's pasteboard. */
    fun encode(items: List<ClipboardItem>): ByteArray {
        val writer = WireWriter(256)
        val usable = items.filter { it.representations.isNotEmpty() }
        if (usable.isEmpty()) {
            // One item with no flavors. (A flavor with no data would instead be taken as a promise.)
            writer.u32(0)
            return writer.data
        }
        for (item in usable) {
            // A flavor with no data is a promise to supply it later, which this client never makes.
            val flavors = item.representations.filter { it.value.isNotEmpty() }.toSortedMap()
            writer.u32(flavors.size)
            for ((name, data) in flavors) {
                val nameBytes = name.encodeToByteArray()
                writer.u32(nameBytes.size)
                writer.bytes(nameBytes)
                writer.u32(0) // reserved
                writer.u32(0) // tags
                writer.u32(data.size)
                writer.bytes(data)
            }
        }
        return writer.data
    }

    /** Decodes an inflated archive. Flavors without data (promises) are left out. */
    fun decode(archive: ByteArray): List<ClipboardItem> {
        val reader = WireReader(archive)
        val items = ArrayList<ClipboardItem>()
        try {
            while (!reader.isAtEnd) {
                if (items.size >= maximumItems) throw WireException.Malformed("pasteboard archive has too many items")
                val flavorCount = reader.u32().toLong()
                // Every flavor takes at least sixteen bytes, which bounds a hostile count.
                if (flavorCount > reader.remaining / 16 + 1) throw WireException.Malformed("pasteboard item claims $flavorCount flavors")
                val representations = LinkedHashMap<String, ByteArray>()
                repeat(flavorCount.toInt()) {
                    val nameLength = reader.u32().toLong()
                    if (nameLength > maximumName) throw WireException.Malformed("pasteboard flavor name of $nameLength bytes")
                    var name = reader.take(nameLength.toInt()).decodeToString()
                    reader.skip(4)
                    val tagCount = reader.u32().toLong()
                    if (tagCount > reader.remaining / 8 + 1) throw WireException.Malformed("pasteboard flavor claims $tagCount tags")
                    repeat(tagCount.toInt()) {
                        val tagClass = reader.take(minOf(count(reader), maximumName + 1))
                        val tag = reader.take(count(reader))
                        // A dynamic type arrives with no name, only its tags (a MIME type, say); several
                        // in one item would otherwise overwrite one another under "".
                        if (name.isEmpty()) type(tag, tagClass)?.let { name = it }
                    }
                    val dataLength = count(reader)
                    if (dataLength in 1..maximumFlavorSize && name.isNotEmpty() && name !in representations) {
                        representations[name] = reader.take(dataLength)
                    } else {
                        reader.skip(dataLength)
                    }
                }
                if (representations.isNotEmpty()) items.add(ClipboardItem(representations))
            }
        } catch (truncated: WireException.Truncated) {
            throw WireException.Malformed("pasteboard archive ends early")
        }
        return items
    }

    /** A count from the wire. A count past Int's range can never be satisfied by the bytes left. */
    private fun count(reader: WireReader): Int {
        val value = reader.u32().toLong()
        if (value > Int.MAX_VALUE) throw WireException.Malformed("pasteboard count of $value")
        return value.toInt()
    }

    /** The type a tag stands for. Only MIME tags are understood. */
    internal fun type(tag: ByteArray, tagClass: ByteArray): String? {
        val tagText = tag.decodeToString()
        if (tagText.isEmpty() || tagClass.decodeToString() != "public.mime-type") return null
        return mimeTypes[tagText.lowercase()] ?: "dyn.mime.$tagText"
    }

    private val mimeTypes = mapOf(
        "text/plain" to "public.plain-text",
        "text/html" to "public.html",
        "text/rtf" to "public.rtf",
        "image/png" to "public.png",
        "image/jpeg" to "public.jpeg",
        "image/tiff" to "public.tiff",
        "application/pdf" to "com.adobe.pdf",
    )

    /**
     * The complete message that puts [items] on the Mac's pasteboard.
     *
     * Kept to [maximumSentLength] compressed, as Apple's viewer keeps it: flavors other than text
     * are left out, largest first, until it fits. Text is never left out; text that does not fit
     * alone throws [PasteboardTooLargeException].
     */
    fun message(items: List<ClipboardItem>, token: UInt = 0u): ByteArray {
        val current = items.map { it.representations.toMutableMap() }.toMutableList()
        var archive = encode(current.map(::ClipboardItem))
        var compressed = Deflate.compressSyncFlushed(archive)
        while (compressed.size > maximumSentLength) {
            val largest = current.indices.flatMap { index ->
                current[index].filter { it.key !in textFlavors }.map { Triple(index, it.key, it.value.size) }
            }.maxByOrNull { it.third } ?: throw PasteboardTooLargeException()
            current[largest.first].remove(largest.second)
            // Nothing left would clear the Mac's pasteboard, which is not what was copied either.
            if (current.none { it.isNotEmpty() }) throw PasteboardTooLargeException()
            archive = encode(current.map(::ClipboardItem))
            compressed = Deflate.compressSyncFlushed(archive)
        }
        val writer = WireWriter(16 + compressed.size)
        writer.u8(ClientMessageType.pasteboardData)
        writer.zeros(3)
        writer.u32(token)
        writer.u32(archive.size)
        writer.u32(compressed.size)
        writer.bytes(compressed)
        return writer.data
    }

    /** Inflates and decodes what a Mac sent. */
    fun items(data: PasteboardData): List<ClipboardItem> {
        // An empty pasteboard arrives as a zero length with a few bytes of empty zlib stream.
        if (data.isPromisesOnly || data.uncompressedLength == 0u) return emptyList()
        if (data.uncompressedLength > Int.MAX_VALUE.toUInt()) throw WireException.Malformed("pasteboard archive of ${data.uncompressedLength} bytes")
        val expected = data.uncompressedLength.toInt()
        val inflated = try {
            InflateStream.inflateWhole(data.compressed, limit = expected)
        } catch (error: CompressionException) {
            throw WireException.Malformed("pasteboard archive: ${error.message}")
        }
        if (inflated.size != expected) {
            throw WireException.Malformed("pasteboard archive inflated to ${inflated.size} of $expected bytes")
        }
        return decode(inflated)
    }
}
