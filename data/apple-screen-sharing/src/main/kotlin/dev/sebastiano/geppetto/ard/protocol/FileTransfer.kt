// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/ARDProtocol/FileTransfer.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. Dates convert to and from java.time.Instant. Each
// message has a parse() that reads its type byte and a parseAfterType() that ServerMessageParser
// calls once it has read the type itself. DragPasteboard.files takes file URLs as strings, and
// DragPasteboard.contents returns a DragContents.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import dev.sebastiano.geppetto.ard.wire.WireWriter
import java.net.URI
import java.time.Instant

// Screen Sharing's own file transfer, as recorded between Screen Sharing.app and macOS 27.0.1
// (Docs/protocol/apple-screen-sharing.md, "Native file transfer").
//
// Three message types carry it:
// - `0x20` DragPasteboard, both ways: a drag that crosses the window edge, as a pasteboard archive.
// - `0x1e` DropDestination, from the Mac: the folder a viewer's drag was dropped on.
// - `0x22` FileTransfer, both ways: one command of a transfer.
//
// A transfer is a flat list of items in pre-order (each folder before what it holds); an item's
// depth says which folder it belongs to. Each file's data fork follows its header, then its
// resource fork. Neither side acknowledges anything until the receiver names what it made.

object FileTransferCommand {
    /** Viewer: send me these paths. */
    const val fetch: UShort = 1u

    /** Viewer: what follows goes in this folder. */
    const val destination: UShort = 2u

    /**
     * Viewer: stop sending this transfer. The Mac stops at once and sends nothing more for it, not
     * even an end; pieces already on their way still arrive.
     */
    const val stop: UShort = 5u

    /** Sender: totals for the whole transfer. */
    const val summary: UShort = 100u

    /** Sender: the next file or folder. */
    const val item: UShort = 101u

    /** Sender: a piece of the current file. */
    const val data: UShort = 102u

    /**
     * Sender: a piece of the current file, compressed. A sender switches to it when its own queue
     * backs up behind a slow link (`SSFileCopySender`'s `IsBufferWorthCompressing`).
     */
    const val compressedData: UShort = 103u

    /** Sender: nothing more follows. */
    const val end: UShort = 104u

    /**
     * Receiver (seen from the Mac): how the transfer went, and the name the top item was saved
     * under (renamed if the name was taken).
     */
    const val received: UShort = 200u

    /** Receiver: how far an upload has got, as a fraction. */
    const val progress: UShort = 300u
}

/** Totals sent before the items, which the receiver shows as progress. */
data class FileTransferSummary(
    /** 1 when the transfer is a single file, 0 when it holds a folder. */
    val singleFile: UInt,
    /** Data and resource forks together. */
    val totalBytes: ULong,
    /** The space the items take on the sender's disk. */
    val allocatedBytes: ULong,
    val fileCount: ULong,
    val folderCount: ULong,
)

/** A date as Carbon's `UTCDateTime`: seconds since 1904-01-01 UTC in 48 bits and 1/65536ths. */
data class FileTransferDate(val seconds: ULong, val fraction: UShort) {
    /** Null for the zero date, which means "never". */
    val instant: Instant?
        get() {
            if (this == zero) return null
            val unixSeconds = seconds.toLong() - EPOCH_OFFSET
            val nanos = (fraction.toLong() * 1_000_000_000L) / 65536L
            return Instant.ofEpochSecond(unixSeconds, nanos)
        }

    internal fun write(writer: WireWriter) {
        writer.u16((seconds shr 32).toInt() and 0xFFFF)
        writer.u32(seconds.toInt())
        writer.u16(fraction)
    }

    companion object {
        val zero = FileTransferDate(0u, 0u)
        internal const val EPOCH_OFFSET = 2_082_844_800L

        fun of(instant: Instant): FileTransferDate {
            val since1904 = instant.epochSecond + EPOCH_OFFSET
            if (since1904 < 0) return zero
            val fraction = minOf(65535L, instant.nano.toLong() * 65536L / 1_000_000_000L)
            return FileTransferDate(since1904.toULong(), fraction.toInt().toUShort())
        }

        internal fun read(reader: WireReader): FileTransferDate {
            val high = reader.u16().toULong()
            val low = reader.u32().toULong()
            return FileTransferDate((high shl 32) or low, reader.u16())
        }
    }
}

/** One file, folder or symbolic link of a transfer. */
class FileTransferItem(
    val kind: Kind,
    /**
     * The POSIX name. On the wire it is spelled as the Finder spells it, with `:` and `/` swapped
     * (`a:b` in Terminal travels as `a/b`); [FileTransferMessage] swaps them both ways.
     */
    val name: String,
    /** 0 for a top item; one more than its folder's for anything inside one. */
    val depth: UShort,
    /** POSIX type and permission bits, as `st_mode`. */
    val mode: UShort,
    /** For a symbolic link, the length of its target, which the summary's total counts. */
    val dataSize: ULong = 0u,
    val resourceForkSize: ULong = 0u,
    val created: FileTransferDate = FileTransferDate.zero,
    val contentModified: FileTransferDate = FileTransferDate.zero,
    val attributesModified: FileTransferDate = FileTransferDate.zero,
    val accessed: FileTransferDate = FileTransferDate.zero,
    val backedUp: FileTransferDate = FileTransferDate.zero,
    /** The classic Finder information (type, creator, flags, label), 32 bytes. */
    val finderInfo: ByteArray = ByteArray(FINDER_INFO_LENGTH),
    flags: UShort? = null,
    /** What a symbolic link points to, exactly as stored on the sender's disk. */
    val symbolicLinkTarget: String? = null,
) {
    enum class Kind(val rawValue: UByte) {
        File(1u),
        Folder(2u),

        /** No data follows; the target travels in the item itself. */
        SymbolicLink(3u),
        ;

        companion object {
            fun of(raw: UByte): Kind? = entries.firstOrNull { it.rawValue == raw }
        }
    }

    /** 0x10 on folders. */
    val flags: UShort = flags ?: if (kind == Kind.Folder) 0x10u else 0u

    override fun equals(other: Any?): Boolean =
        other is FileTransferItem && other.kind == kind && other.name == name && other.depth == depth &&
            other.mode == mode && other.dataSize == dataSize && other.resourceForkSize == resourceForkSize &&
            other.created == created && other.contentModified == contentModified &&
            other.attributesModified == attributesModified && other.accessed == accessed && other.backedUp == backedUp &&
            other.finderInfo.contentEquals(finderInfo) && other.flags == flags && other.symbolicLinkTarget == symbolicLinkTarget

    override fun hashCode(): Int = name.hashCode() * 31 + depth.hashCode()

    override fun toString(): String = "FileTransferItem($kind $name, depth $depth, $dataSize bytes)"

    companion object {
        /** Always this value in every recorded header, from either side. */
        internal const val CONSTANT: UInt = 0x7eu
        const val FINDER_INFO_LENGTH = 32
        internal const val MAXIMUM_NAME_LENGTH = 1024

        /** The Mac's own limit on a link's target (`SSFileCopyReceiver`: "link path too long"). */
        internal const val MAXIMUM_LINK_TARGET_LENGTH = 0x3ff
    }
}

/** One `FileTransfer` (`0x22`) message. */
class FileTransferMessage(val transferID: UInt, val body: Body) {
    sealed interface Body {
        data class Fetch(val path: String) : Body

        data class Destination(val path: String) : Body

        data object Stop : Body

        data class Summary(val summary: FileTransferSummary) : Body

        data class Item(val item: FileTransferItem) : Body

        class Data(val bytes: ByteArray) : Body {
            override fun equals(other: Any?): Boolean = other is Data && other.bytes.contentEquals(bytes)

            override fun hashCode(): Int = bytes.contentHashCode()

            override fun toString(): String = "Data(${bytes.size} bytes)"
        }

        /**
         * The next piece of the transfer's one zlib stream, sync-flushed, which inflates to
         * [uncompressedLength] bytes of the current file. See [FileTransferInflater].
         */
        class CompressedData(val bytes: ByteArray, val uncompressedLength: Int) : Body {
            override fun equals(other: Any?): Boolean =
                other is CompressedData && other.uncompressedLength == uncompressedLength && other.bytes.contentEquals(bytes)

            override fun hashCode(): Int = bytes.contentHashCode() * 31 + uncompressedLength

            override fun toString(): String = "CompressedData(${bytes.size} bytes → $uncompressedLength)"
        }

        /** The sender's end, with status 0: everything was sent. */
        data object End : Body

        /**
         * The sender's end with a non-zero status, a Carbon `OSErr`: it gave up part way. macOS 27
         * sent -43 (`fnfErr`) for a missing path, -5000 (`afpAccessDenied`) for a file it could not
         * read, and -1 for a folder it could not list.
         */
        data class Aborted(val status: Int) : Body

        /**
         * [status] is 0 when the items were saved; a Mac that could not write them (a folder it may
         * not write to) sends 5. [name] is the POSIX name, like an item's.
         */
        data class Received(val name: String, val status: UShort) : Body

        /** How much of an upload the receiver has written, from 0 to 1. */
        data class Progress(val fraction: Double) : Body

        class Unknown(val command: UShort, val bytes: ByteArray) : Body {
            override fun equals(other: Any?): Boolean =
                other is Unknown && other.command == command && other.bytes.contentEquals(bytes)

            override fun hashCode(): Int = command.hashCode() * 31 + bytes.contentHashCode()
        }

        /**
         * A message whose own length was intact but whose fields could not be read. Only the
         * transfer it names is lost; the stream goes on after it. Never sent.
         */
        data class Unusable(val command: UShort, val reason: String) : Body
    }

    val command: UShort
        get() = when (body) {
            is Body.Fetch -> FileTransferCommand.fetch
            is Body.Destination -> FileTransferCommand.destination
            Body.Stop -> FileTransferCommand.stop
            is Body.Summary -> FileTransferCommand.summary
            is Body.Item -> FileTransferCommand.item
            is Body.Data -> FileTransferCommand.data
            is Body.CompressedData -> FileTransferCommand.compressedData
            Body.End, is Body.Aborted -> FileTransferCommand.end
            is Body.Received -> FileTransferCommand.received
            is Body.Progress -> FileTransferCommand.progress
            is Body.Unknown -> body.command
            is Body.Unusable -> body.command
        }

    override fun equals(other: Any?): Boolean =
        other is FileTransferMessage && other.transferID == transferID && other.body == body

    override fun hashCode(): Int = transferID.hashCode() * 31 + body.hashCode()

    override fun toString(): String = "FileTransferMessage($transferID, $body)"

    /** The whole message, type byte included. */
    fun encoded(): ByteArray {
        val fields = WireWriter(128)
        fields.u16(VERSION)
        fields.u16(command)
        fields.u32(transferID)
        when (val body = body) {
            is Body.Fetch -> {
                fields.u32(1) // paths
                fields.u32(0)
                writeCString(body.path, fields)
            }
            is Body.Destination -> {
                fields.u64(0L)
                writeCString(body.path, fields)
            }
            Body.Stop, is Body.Unusable -> Unit
            is Body.Summary -> {
                val summary = body.summary
                fields.u32(summary.singleFile)
                fields.u32(0)
                fields.u64(summary.totalBytes)
                fields.u64(summary.allocatedBytes)
                fields.u64(summary.fileCount)
                fields.u64(0L)
                fields.u64(summary.folderCount)
                fields.u32(0)
            }
            is Body.Item -> {
                val item = body.item
                fields.u8(item.kind.rawValue)
                fields.u8(0)
                val info = item.finderInfo.copyOf(FileTransferItem.FINDER_INFO_LENGTH)
                fields.bytes(info)
                fields.u64(item.resourceForkSize)
                fields.u64(item.dataSize)
                for (date in listOf(item.created, item.contentModified, item.attributesModified, item.accessed, item.backedUp)) {
                    date.write(fields)
                }
                fields.u16(item.flags)
                fields.u16(item.depth)
                fields.u16(item.mode)
                fields.u32(FileTransferItem.CONSTANT)
                val name = swapSeparators(item.name).encodeToByteArray()
                val target = (item.symbolicLinkTarget ?: "").encodeToByteArray()
                fields.u16(name.size)
                // A link's target is `dataSize` bytes after the name's NUL; macOS 27 puts one less than
                // that here, and reads only `dataSize`.
                fields.u16(maxOf(target.size - 1, 0))
                fields.bytes(name)
                fields.u8(0)
                fields.bytes(target)
            }
            is Body.Data -> {
                fields.u32(body.bytes.size)
                fields.bytes(body.bytes)
            }
            is Body.CompressedData -> {
                fields.u16(ZLIB_COMPRESSION)
                fields.u32(body.uncompressedLength)
                fields.u32(body.bytes.size)
                fields.bytes(body.bytes)
            }
            Body.End -> fields.u32(0)
            // The sender writes the status in its own byte order, which is little-endian.
            is Body.Aborted -> fields.u32(Integer.reverseBytes(body.status))
            is Body.Received -> {
                fields.u16(body.status)
                writeCString(swapSeparators(body.name), fields)
            }
            is Body.Progress -> fields.f64(body.fraction)
            is Body.Unknown -> fields.bytes(body.bytes)
        }
        val payload = fields.data
        val writer = WireWriter(payload.size + 6)
        writer.u8(ClientMessageType.fileTransfer)
        writer.u8(0)
        writer.u32(payload.size)
        writer.bytes(payload)
        return writer.data
    }

    companion object {
        /** The largest piece of a file one message carries, as Apple's viewer and the Mac both send. */
        const val chunkSize = 65536

        /**
         * A compressed piece may come out a little larger than its input: the Mac gives deflate the
         * piece's size plus 10,006 bytes of room.
         */
        internal const val maximumLength = chunkSize + 16384
        internal const val VERSION: UShort = 1u

        /**
         * The one compression a sender uses (`SSFileCopyReceiver` refuses any other: "unknown
         * compression type").
         */
        internal const val ZLIB_COMPRESSION: UShort = 1u

        /**
         * Reads a message, type byte included.
         *
         * Only a bad type or length is an error: with those intact the message can be stepped over,
         * so fields that do not parse become [Body.Unusable] and cost only their transfer.
         */
        fun parse(reader: WireReader): FileTransferMessage {
            if (reader.u8() != ClientMessageType.fileTransfer) throw WireException.Malformed("not a file transfer message")
            return parseAfterType(reader)
        }

        /** [parse] once the type byte has been read. */
        internal fun parseAfterType(reader: WireReader): FileTransferMessage {
            reader.skip(1)
            val length = reader.u32().toLong()
            if (length < 8 || length > maximumLength) throw WireException.Malformed("file transfer message of $length bytes")
            val fields = reader.sub(length.toInt())
            val version = fields.u16()
            val command = fields.u16()
            val transferID = fields.u32()
            if (version != VERSION) {
                return FileTransferMessage(transferID, Body.Unusable(command, "file transfer version $version"))
            }
            return try {
                FileTransferMessage(transferID, parseBody(command, fields))
            } catch (error: WireException) {
                val reason = when (error) {
                    is WireException.Malformed -> error.reason
                    is WireException.Truncated -> "command $command is cut short"
                }
                FileTransferMessage(transferID, Body.Unusable(command, reason))
            }
        }

        private fun parseBody(command: UShort, fields: WireReader): Body = when (command) {
            FileTransferCommand.fetch -> {
                val count = fields.u32()
                if (count != 1u) throw WireException.Malformed("file fetch of $count paths")
                fields.skip(4)
                Body.Fetch(readCString(fields))
            }
            FileTransferCommand.destination -> {
                fields.skip(8)
                Body.Destination(readCString(fields))
            }
            FileTransferCommand.stop -> Body.Stop
            FileTransferCommand.summary -> {
                val singleFile = fields.u32()
                fields.skip(4)
                val total = fields.u64()
                val allocated = fields.u64()
                val files = fields.u64()
                fields.skip(8)
                val folders = fields.u64()
                Body.Summary(FileTransferSummary(singleFile, total, allocated, files, folders))
            }
            FileTransferCommand.item -> Body.Item(parseItem(fields))
            FileTransferCommand.data -> {
                val count = fields.u32().toLong()
                if (count > chunkSize) throw WireException.Malformed("file data piece of $count bytes")
                Body.Data(fields.take(count.toInt()))
            }
            FileTransferCommand.compressedData -> {
                val compression = fields.u16()
                if (compression != ZLIB_COMPRESSION) throw WireException.Malformed("compression type $compression")
                val uncompressed = fields.u32().toLong()
                val count = fields.u32().toLong()
                if (uncompressed > chunkSize) throw WireException.Malformed("compressed piece of $uncompressed bytes")
                if (count > maximumLength) throw WireException.Malformed("compressed piece of $count bytes")
                Body.CompressedData(fields.take(count.toInt()), uncompressed.toInt())
            }
            FileTransferCommand.end -> {
                // Every recorded end has the status word; one without it still ends the transfer.
                if (fields.remaining < 4) {
                    Body.End
                } else {
                    val status = Integer.reverseBytes(fields.u32().toInt())
                    if (status == 0) Body.End else Body.Aborted(status)
                }
            }
            FileTransferCommand.received -> {
                val status = fields.u16()
                Body.Received(swapSeparators(readCString(fields)), status)
            }
            FileTransferCommand.progress -> Body.Progress(fields.f64())
            else -> Body.Unknown(command, fields.rest())
        }

        private fun parseItem(fields: WireReader): FileTransferItem {
            val rawKind = fields.u8()
            val kind = FileTransferItem.Kind.of(rawKind) ?: throw WireException.Malformed("file transfer item of kind $rawKind")
            fields.skip(1)
            val finderInfo = fields.take(FileTransferItem.FINDER_INFO_LENGTH)
            val resourceForkSize = fields.u64()
            val dataSize = fields.u64()
            val created = FileTransferDate.read(fields)
            val contentModified = FileTransferDate.read(fields)
            val attributesModified = FileTransferDate.read(fields)
            val accessed = FileTransferDate.read(fields)
            val backedUp = FileTransferDate.read(fields)
            val flags = fields.u16()
            val depth = fields.u16()
            val mode = fields.u16()
            fields.skip(4)
            val nameLength = fields.u16().toInt()
            if (nameLength > FileTransferItem.MAXIMUM_NAME_LENGTH) throw WireException.Malformed("file name of $nameLength bytes")
            fields.skip(2)
            val name = fields.take(nameLength).decodeToString()
            var target: String? = null
            if (kind == FileTransferItem.Kind.SymbolicLink) {
                if (dataSize > FileTransferItem.MAXIMUM_LINK_TARGET_LENGTH.toULong()) {
                    throw WireException.Malformed("link target of $dataSize bytes")
                }
                fields.skip(1) // the name's NUL
                target = fields.take(dataSize.toInt()).decodeToString()
            }
            return FileTransferItem(
                kind = kind, name = swapSeparators(name), depth = depth, mode = mode, dataSize = dataSize,
                resourceForkSize = resourceForkSize, created = created, contentModified = contentModified,
                attributesModified = attributesModified, accessed = accessed, backedUp = backedUp,
                finderInfo = finderInfo, flags = flags, symbolicLinkTarget = target,
            )
        }

        /**
         * Between a POSIX name and the Finder's spelling of it, which the wire carries: each `:`
         * becomes `/` and each `/` becomes `:`. Its own inverse.
         */
        internal fun swapSeparators(name: String): String =
            name.map { if (it == ':') '/' else if (it == '/') ':' else it }.joinToString("")

        /** A counted string followed by a NUL the count leaves out. */
        internal fun writeCString(text: String, writer: WireWriter) {
            val bytes = text.encodeToByteArray()
            writer.u16(bytes.size)
            writer.bytes(bytes)
            writer.u8(0)
        }

        internal fun readCString(reader: WireReader): String {
            val count = reader.u16().toInt()
            if (count > 4096) throw WireException.Malformed("file transfer path of $count bytes")
            val text = reader.take(count).decodeToString()
            if (reader.remaining > 0) reader.skip(1)
            return text
        }
    }
}

/** What a drag from the Mac carries: the dragged files as POSIX paths, and the picture under the pointer. */
class DragContents(val paths: List<String>, val imagePNG: ByteArray?)

/**
 * `DragPasteboard` (`0x20`): a drag crossing the window edge, in either direction. A viewer
 * announces its drag when the pointer enters the Mac's picture with it; the Mac announces one of
 * its own when the pointer leaves with it. Sixteen zero bytes after the type say the drag ended.
 */
class DragPasteboard(
    /** Ties the Mac's `DropDestination` to the viewer's drag. The Mac uses 1 for its own drags. */
    val token: UInt,
    val uncompressedLength: UInt,
    val compressed: ByteArray,
) {
    /** Whether this says a drag is over. A viewer's has token 0; a Mac's keeps its token, 1. */
    val isEnd: Boolean get() = uncompressedLength == 0u && compressed.isEmpty()

    override fun equals(other: Any?): Boolean =
        other is DragPasteboard && other.token == token && other.uncompressedLength == uncompressedLength &&
            other.compressed.contentEquals(compressed)

    override fun hashCode(): Int = token.hashCode() * 31 + compressed.contentHashCode()

    override fun toString(): String = "DragPasteboard($token, ${compressed.size} bytes → $uncompressedLength)"

    private fun items(): List<ClipboardItem> = PasteboardArchive.items(
        PasteboardData(isPromisesOnly = false, token = token, uncompressedLength = uncompressedLength, compressed = compressed),
    )

    /** The file URLs a drag carries, from its archive. */
    fun fileURLs(): List<String> {
        if (uncompressedLength == 0u) return emptyList()
        return items().mapNotNull { it.representations[FILE_URL]?.decodeToString() }
    }

    /** What a drag from the Mac carries: the dragged files as POSIX paths, and the picture under the pointer. */
    fun contents(): DragContents {
        if (uncompressedLength == 0u) return DragContents(emptyList(), null)
        val paths = mutableListOf<String>()
        var image: ByteArray? = null
        for (item in items()) {
            item.representations[FILE_URL]?.let { reference -> filePath(reference.decodeToString())?.let(paths::add) }
            if (image == null) image = item.representations[dragImageType]
        }
        return DragContents(paths, image)
    }

    fun encoded(): ByteArray {
        val writer = WireWriter(16 + compressed.size)
        writer.u8(ClientMessageType.dragPasteboard)
        writer.u8(0)
        writer.u16(0)
        writer.u32(token)
        writer.u32(uncompressedLength)
        writer.u32(compressed.size)
        writer.bytes(compressed)
        return writer.data
    }

    companion object {
        /** The flavor a Mac puts the dragged picture in. */
        const val dragImageType = "com.apple.remotedesktop.dragimage-png"
        internal const val FILE_URL = "public.file-url"

        val end = DragPasteboard(0u, 0u, ByteArray(0))

        /** The POSIX path of a `file://` URL, or null if it is not one. */
        fun filePath(url: String): String? = try {
            val uri = URI(url)
            if (uri.scheme == "file") uri.path else null
        } catch (_: Exception) {
            null
        }

        /** A drag of local files, described as Finder describes them: one item per file, each a file URL. */
        fun files(urls: List<String>, token: UInt): DragPasteboard {
            val writer = WireWriter(256)
            for (url in urls) {
                writer.u32(1) // flavors
                val name = FILE_URL.encodeToByteArray()
                writer.u32(name.size)
                writer.bytes(name)
                writer.u32(0)
                writer.u32(1) // tags
                val key = "com.apple.ostype".encodeToByteArray()
                writer.u32(key.size)
                writer.bytes(key)
                writer.u32(4)
                writer.bytes("furl".encodeToByteArray())
                val value = url.encodeToByteArray()
                writer.u32(value.size)
                writer.bytes(value)
            }
            val archive = writer.data
            return DragPasteboard(token, archive.size.toUInt(), Deflate.compressSyncFlushed(archive))
        }

        fun parse(reader: WireReader): DragPasteboard {
            if (reader.u8() != ClientMessageType.dragPasteboard) throw WireException.Malformed("not a drag message")
            return parseAfterType(reader)
        }

        internal fun parseAfterType(reader: WireReader): DragPasteboard {
            reader.skip(3)
            val token = reader.u32()
            val uncompressed = reader.u32()
            val compressed = reader.u32().toLong()
            if (compressed > ServerMessageParser.maximumPasteboardPayload ||
                uncompressed.toLong() > ServerMessageParser.maximumPasteboardPayload
            ) {
                throw WireException.Malformed("drag archive of $compressed bytes, $uncompressed inflated")
            }
            return DragPasteboard(token, uncompressed, reader.take(compressed.toInt()))
        }
    }
}

/** `DropDestination` (`0x1e`), from the Mac: where a viewer's drag (matched by token) was dropped. */
data class DropDestination(val token: UInt, val path: String) {
    fun encoded(): ByteArray {
        val bytes = path.encodeToByteArray()
        val writer = WireWriter(12 + bytes.size)
        writer.u8(ServerMessageType.dropDestination)
        writer.u8(0)
        writer.u16(0)
        writer.u32(token)
        writer.u32(bytes.size)
        writer.bytes(bytes)
        return writer.data
    }

    companion object {
        fun parse(reader: WireReader): DropDestination {
            if (reader.u8() != ServerMessageType.dropDestination) throw WireException.Malformed("not a drop message")
            return parseAfterType(reader)
        }

        internal fun parseAfterType(reader: WireReader): DropDestination {
            reader.skip(3)
            val token = reader.u32()
            val length = reader.u32().toLong()
            if (length > 4096) throw WireException.Malformed("drop path of $length bytes")
            return DropDestination(token, reader.take(length.toInt()).decodeToString())
        }
    }
}

/** Why an incoming transfer was refused. */
sealed class FileTransferError(message: String) : Exception(message) {
    /** The Mac ended the transfer without sending anything: the path does not exist or cannot be read. */
    class NotFound : FileTransferError("not found") {
        override fun equals(other: Any?): Boolean = other is NotFound

        override fun hashCode(): Int = 1
    }

    /** The sender gave up part way and said so in its end, with a Carbon `OSErr`. */
    class Aborted(val status: Int) : FileTransferError("aborted with status $status") {
        override fun equals(other: Any?): Boolean = other is Aborted && other.status == status

        override fun hashCode(): Int = status
    }

    /** The sender broke the format: a bad name, an impossible depth, more data than announced. */
    class Malformed(val reason: String) : FileTransferError(reason) {
        override fun equals(other: Any?): Boolean = other is Malformed && other.reason == reason

        override fun hashCode(): Int = reason.hashCode()
    }
}

/**
 * Follows one incoming transfer and says what to make where.
 *
 * Every name comes off the wire, so it is checked before it becomes part of a path: no separators,
 * no `.` or `..`, nothing empty. Depths must follow the folders actually announced, so an item can
 * never land outside the top item. A symbolic link is made only when its target stays inside the
 * top folder (see [staysInside]); others are reported and left out.
 */
class FileTransferReceiver {
    enum class Fork { Data, Resource }

    sealed interface Step {
        data class Summary(val summary: FileTransferSummary) : Step

        /** Make this folder. The path is relative to where the top item goes; the top item's is empty. */
        data class Folder(val path: List<String>, val item: FileTransferItem) : Step

        /** Start this file, which [Data] steps then fill. */
        data class File(val path: List<String>, val item: FileTransferItem) : Step

        /** Make this symbolic link; its target stays inside the transfer. */
        data class SymbolicLink(val path: List<String>, val target: String, val item: FileTransferItem) : Step

        /** A symbolic link that would point outside the transfer (or is the transfer), left out. */
        data class RefusedLink(val path: List<String>, val target: String, val item: FileTransferItem) : Step

        class Data(val bytes: ByteArray, val fork: Fork) : Step {
            override fun equals(other: Any?): Boolean = other is Data && other.fork == fork && other.bytes.contentEquals(bytes)

            override fun hashCode(): Int = bytes.contentHashCode() * 31 + fork.hashCode()

            override fun toString(): String = "Data(${bytes.size} bytes, $fork)"
        }

        /** The current file has all its bytes. */
        data object FileComplete : Step

        data object Finished : Step
    }

    private class OpenFile(var dataRemaining: ULong, var resourceRemaining: ULong)

    /** Names of the folders enclosing the next item, outermost first: the top folder and below. */
    private val folders = mutableListOf<String>()
    private var openFile: OpenFile? = null
    private var sawSummary = false
    private var sawTopItem = false

    var isFinished = false
        private set

    fun receive(body: FileTransferMessage.Body): List<Step> {
        if (isFinished) throw FileTransferError.Malformed("a message after the end")
        return when (body) {
            is FileTransferMessage.Body.Summary -> {
                if (sawSummary || sawTopItem) throw FileTransferError.Malformed("a second summary")
                sawSummary = true
                listOf(Step.Summary(body.summary))
            }
            is FileTransferMessage.Body.Item -> receiveItem(body.item)
            is FileTransferMessage.Body.Data -> {
                val file = openFile ?: throw FileTransferError.Malformed("data outside a file")
                val steps = mutableListOf<Step>()
                var bytes = body.bytes
                if (file.dataRemaining > 0u) {
                    val take = minOf(bytes.size.toULong(), file.dataRemaining).toInt()
                    steps += Step.Data(bytes.copyOf(take), Fork.Data)
                    file.dataRemaining -= take.toULong()
                    bytes = bytes.copyOfRange(take, bytes.size)
                }
                if (bytes.isNotEmpty()) {
                    if (bytes.size.toULong() > file.resourceRemaining) {
                        throw FileTransferError.Malformed("more data than the file announced")
                    }
                    steps += Step.Data(bytes, Fork.Resource)
                    file.resourceRemaining -= bytes.size.toULong()
                }
                steps + closeFileIfDone()
            }
            FileTransferMessage.Body.End, is FileTransferMessage.Body.Aborted -> {
                isFinished = true
                // A Mac answers a fetch of a path that is not there with the end alone (status -43).
                if (!sawTopItem) throw FileTransferError.NotFound()
                if (body is FileTransferMessage.Body.Aborted) throw FileTransferError.Aborted(body.status)
                closeFile() + Step.Finished
            }
            is FileTransferMessage.Body.Progress -> emptyList()
            is FileTransferMessage.Body.Unusable -> throw FileTransferError.Malformed("command ${body.command}: ${body.reason}")
            // FileTransferInflater turns these into plain data before they get here.
            is FileTransferMessage.Body.CompressedData -> throw FileTransferError.Malformed("compressed data that was not inflated")
            is FileTransferMessage.Body.Fetch, is FileTransferMessage.Body.Destination, FileTransferMessage.Body.Stop,
            is FileTransferMessage.Body.Received, is FileTransferMessage.Body.Unknown,
            -> throw FileTransferError.Malformed("command ${FileTransferMessage(0u, body).command} inside a transfer")
        }
    }

    private fun receiveItem(item: FileTransferItem): List<Step> {
        val steps = closeFile().toMutableList()
        check(item.name)
        val depth = item.depth.toInt()
        if (depth == 0) {
            if (sawTopItem) throw FileTransferError.Malformed("a second top item, ${item.name}")
            sawTopItem = true
        } else if (!sawTopItem || depth > folders.size || depth > maximumDepth) {
            // Inside the top folder: its depth must name a folder already opened.
            throw FileTransferError.Malformed("${item.name} at depth $depth with ${folders.size} folders open")
        }
        while (folders.size > depth) folders.removeAt(folders.size - 1)
        // The top item's own path is empty: it goes where the caller says.
        val path = if (depth == 0) emptyList() else folders.drop(1) + item.name
        when (item.kind) {
            FileTransferItem.Kind.Folder -> {
                folders += item.name
                steps += Step.Folder(path, item)
            }
            FileTransferItem.Kind.File -> {
                // A file is not added to `folders`, so an item one level below it is refused.
                openFile = OpenFile(item.dataSize, item.resourceForkSize)
                steps += Step.File(path, item)
                steps += closeFileIfDone()
            }
            FileTransferItem.Kind.SymbolicLink -> {
                // Neither is a link added to `folders`: nothing can be put inside one.
                val target = item.symbolicLinkTarget ?: ""
                val safe = depth > 0 && staysInside(target, path.dropLast(1))
                steps += if (safe) Step.SymbolicLink(path, target, item) else Step.RefusedLink(path, target, item)
            }
        }
        return steps
    }

    private fun closeFileIfDone(): List<Step> {
        val file = openFile ?: return emptyList()
        if (file.dataRemaining != 0uL || file.resourceRemaining != 0uL) return emptyList()
        openFile = null
        return listOf(Step.FileComplete)
    }

    private fun closeFile(): List<Step> {
        val file = openFile ?: return emptyList()
        if (file.dataRemaining != 0uL || file.resourceRemaining != 0uL) {
            throw FileTransferError.Malformed("a file ended ${file.dataRemaining + file.resourceRemaining} bytes short")
        }
        openFile = null
        return listOf(Step.FileComplete)
    }

    companion object {
        internal const val maximumDepth = 256

        /**
         * Whether a link at [directory] (folder names below the top folder) pointing at [target]
         * resolves to somewhere inside the top folder.
         *
         * `..` is allowed only at the start of the target. Later in the path it would apply to whatever
         * an earlier link component resolves to, which no reading of the text alone can check
         * (`a/../..` escapes when `a` is itself a link to `..`). Leading ones climb real folders made
         * by this transfer, and every link below was checked in the same way, so the result stays inside.
         */
        internal fun staysInside(target: String, directory: List<String>): Boolean {
            if (target.isEmpty() || target.startsWith("/") || target.contains('\u0000')) return false
            var depth = directory.size
            var climbing = true
            for (component in target.split('/').filter { it.isNotEmpty() }) {
                when (component) {
                    "." -> continue
                    ".." -> {
                        if (!climbing || depth <= 0) return false
                        depth -= 1
                    }
                    else -> climbing = false
                }
            }
            return true
        }

        /** A name that is safe as one path component. */
        internal fun check(name: String) {
            if (name.isEmpty() || name == "." || name == ".." || name.contains('/') || name.contains('\u0000') ||
                name.encodeToByteArray().size > 255
            ) {
                throw FileTransferError.Malformed("unusable file name \"$name\"")
            }
        }
    }
}

/**
 * Inflates a transfer's compressed pieces (command 103).
 *
 * A sender keeps one zlib stream for the whole transfer and sync-flushes it after each piece, so
 * every piece depends on those before it: one inflater per transfer, fed in order. Plain pieces may
 * come between compressed ones and do not touch the stream. Not thread-safe.
 */
class FileTransferInflater : AutoCloseable {
    private var stream: InflateStream? = null

    /** [body] with a compressed piece replaced by the data it stands for; anything else unchanged. */
    fun expand(body: FileTransferMessage.Body): FileTransferMessage.Body {
        if (body !is FileTransferMessage.Body.CompressedData) return body
        val stream = stream ?: InflateStream().also { stream = it }
        return try {
            FileTransferMessage.Body.Data(stream.inflateExactly(body.bytes, body.uncompressedLength))
        } catch (error: CompressionException) {
            throw FileTransferError.Malformed("compressed file data: ${error.message}")
        }
    }

    override fun close() {
        stream?.close()
        stream = null
    }
}
