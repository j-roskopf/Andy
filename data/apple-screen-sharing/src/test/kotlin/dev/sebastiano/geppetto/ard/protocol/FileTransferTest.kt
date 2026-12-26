// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Tests/ARDProtocolTests/FileTransferTests.swift (upstream 854290c),
// with its fixtures from Tests/ARDProtocolTests/Fixtures/file-transfer.
// Changed: translated from Swift to Kotlin. The parametrised tests loop over their arguments. File
// URLs are strings. Nothing is left out.
package dev.sebastiano.geppetto.ard.protocol

import dev.sebastiano.geppetto.ard.protocol.FileTransferMessage.Body
import dev.sebastiano.geppetto.ard.protocol.FileTransferReceiver.Step
import dev.sebastiano.geppetto.ard.testing.hex
import dev.sebastiano.geppetto.ard.wire.InboundBuffer
import dev.sebastiano.geppetto.ard.wire.WireException
import dev.sebastiano.geppetto.ard.wire.WireReader
import java.time.Instant
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Native file transfer against what Screen Sharing.app and macOS 27.0.1 actually sent. */
class FileTransferTest {
    private fun fixture(name: String): ByteArray =
        assertNotNull(javaClass.getResourceAsStream("/fixtures/file-transfer/$name.bin")).use { it.readBytes() }

    private fun messages(data: ByteArray): List<FileTransferMessage> {
        val reader = WireReader(data)
        val messages = mutableListOf<FileTransferMessage>()
        while (!reader.isAtEnd) messages += FileTransferMessage.parse(reader)
        return messages
    }

    private fun steps(messages: List<FileTransferMessage>): List<Step> {
        val receiver = FileTransferReceiver()
        return messages.flatMap { receiver.receive(it.body) }
    }

    private fun item(name: String, depth: Int, kind: FileTransferItem.Kind = FileTransferItem.Kind.File, size: Long = 0): Body =
        Body.Item(
            FileTransferItem(
                kind = kind, name = name, depth = depth.toUShort(),
                mode = (if (kind == FileTransferItem.Kind.File) "100644" else "40755").toInt(8).toUShort(),
                dataSize = size.toULong(),
            ),
        )

    @Test fun everyRecordedMessageEncodesBackToTheSameBytes() {
        for (name in listOf("upload-folder-from-viewer", "download-file-from-mac", "received-from-mac", "download-folder-with-links")) {
            val data = fixture(name)
            val encoded = messages(data).map { it.encoded() }.fold(ByteArray(0)) { a, b -> a + b }
            assertContentEquals(data, encoded, name)
        }
        val drop = fixture("drop-destination")
        assertContentEquals(drop, DropDestination.parse(WireReader(drop)).encoded())
        val drag = fixture("drag-from-mac")
        assertContentEquals(drag, DragPasteboard.parse(WireReader(drag)).encoded())
    }

    @Test fun aFolderUploadRebuildsItsTree() {
        val messages = messages(fixture("upload-folder-from-viewer"))
        assertTrue(messages.all { it.transferID == 2u })
        assertEquals(Body.Destination("/Users/dev/Desktop"), messages.first().body)

        val steps = steps(messages.drop(1))
        val made = mutableListOf<String>()
        val bytes = mutableMapOf<String, Pair<Int, Int>>()
        var current = ""
        for (step in steps) {
            when (step) {
                is Step.Summary -> assertEquals(FileTransferSummary(0u, 65u, 16384u, 5u, 2u), step.summary)
                is Step.Folder -> {
                    assertEquals(FileTransferItem.Kind.Folder, step.item.kind)
                    assertEquals(0x10.toUShort(), step.item.flags)
                    assertEquals("40755".toInt(8).toUShort(), step.item.mode)
                    made += step.path.joinToString("/") + "/"
                }
                is Step.File -> {
                    current = step.path.joinToString("/")
                    made += current
                    bytes[current] = 0 to 0
                }
                is Step.Data -> {
                    val (data, resource) = bytes.getValue(current)
                    bytes[current] = if (step.fork == FileTransferReceiver.Fork.Data) {
                        (data + step.bytes.size) to resource
                    } else {
                        data to (resource + step.bytes.size)
                    }
                }
                else -> Unit
            }
        }
        assertEquals(listOf("/", "forked.txt", "empty.dat", "sub/", "sub/c.txt", "a.txt", "xattr.txt"), made)
        assertEquals(10 to 30, bytes["forked.txt"])
        assertEquals(7 to 0, bytes["sub/c.txt"])
        assertEquals(0 to 0, bytes["empty.dat"])
        assertEquals(Step.Finished, steps.last())
        assertEquals(5, steps.count { it == Step.FileComplete })
    }

    @Test fun aDownloadCarriesTheFileAndItsDates() {
        val steps = steps(messages(fixture("download-file-from-mac")))
        val file = assertIs<Step.File>(steps[1])
        assertTrue(file.path.isEmpty())
        assertEquals("wfh-transfer-test.txt", file.item.name)
        assertEquals(19uL, file.item.dataSize)
        assertEquals("100644".toInt(8).toUShort(), file.item.mode)
        val modified = assertNotNull(file.item.contentModified.instant)
        assertTrue(abs(modified.epochSecond - 1_795_427_189L) < 2)
        assertNull(file.item.backedUp.instant)
        assertEquals(Step.Data("hello from the Mac\n".encodeToByteArray(), FileTransferReceiver.Fork.Data), steps[2])
        assertEquals(listOf(Step.FileComplete, Step.Finished), steps.takeLast(2))
    }

    @Test fun theMacsDragNamesTheFileItCarries() {
        val drag = DragPasteboard.parse(WireReader(fixture("drag-from-mac")))
        assertEquals(1u, drag.token)
        assertEquals(listOf("file:///Users/dev/Desktop/wfh-transfer-test.txt"), drag.fileURLs())
    }

    @Test fun theServerParserReadsTheNewMessages() {
        val buffer = InboundBuffer()
        for (name in listOf("drop-destination", "received-from-mac", "drag-from-mac", "download-file-from-mac")) {
            val data = fixture(name)
            buffer.append(data, 0, data.size)
        }
        val parser = ServerMessageParser()
        val events = mutableListOf<ServerEvent>()
        while (true) events += parser.next(buffer) ?: break
        assertEquals(3 + 4, events.size)
        assertEquals(ServerEvent.DropDestination(DropDestination(0x327b23c7u, "/Users/dev/Desktop")), events[0])
        assertEquals(ServerEvent.FileTransfer(FileTransferMessage(2u, Body.Received("wfh-batch", 0u))), events[1])
        assertIs<ServerEvent.Drag>(events[2])
        assertEquals(Body.End, assertIs<ServerEvent.FileTransfer>(events[6]).message.body)
    }

    @Test fun aDragOfLocalFilesListsThem() {
        val urls = listOf("file:///tmp/a%20b.txt", "file:///tmp/folder/")
        val drag = DragPasteboard.files(urls, 9u)
        val parsed = DragPasteboard.parse(WireReader(drag.encoded()))
        assertEquals(drag, parsed)
        assertEquals(urls, parsed.fileURLs())
        assertContentEquals(byteArrayOf(0x20) + ByteArray(15), DragPasteboard.end.encoded())
        assertTrue(DragPasteboard.end.isEnd)
    }

    /**
     * A drag that started on the Mac, as it announced it to Screen Sharing.app: the file as a POSIX
     * path that a fetch takes, and the picture Finder showed under the pointer.
     */
    @Test fun theMacsDragCarriesThePathAndThePictureUnderThePointer() {
        val contents = DragPasteboard.parse(WireReader(fixture("drag-from-mac"))).contents()
        assertEquals(listOf("/Users/dev/Desktop/wfh-transfer-test.txt"), contents.paths)
        val picture = assertNotNull(contents.imagePNG)
        assertEquals(3342, picture.size)
        assertContentEquals(hex("89 50 4e 47 0d 0a 1a 0a"), picture.copyOf(8))
        // A 64 × 64 picture, by its header.
        assertContentEquals("IHDR".encodeToByteArray() + hex("00000040 00000040"), picture.copyOfRange(12, 24))
        assertEquals("com.apple.remotedesktop.dragimage-png", DragPasteboard.dragImageType)
    }

    /**
     * When the button comes up on the Mac it says so with its token and two zero lengths; a viewer
     * ends a drag with the token zero as well. Neither carries anything.
     */
    @Test fun anEmptyDragCarriesNothing() {
        val reader = WireReader(hex("20 00 00 00  00 00 00 01  00 00 00 00  00 00 00 00"))
        val ended = DragPasteboard.parse(reader)
        assertTrue(reader.isAtEnd)
        assertEquals(DragPasteboard(1u, 0u, ByteArray(0)), ended)
        // The end is in the lengths, whoever's token it carries.
        assertTrue(ended.isEnd)
        assertTrue(!DragPasteboard.parse(WireReader(fixture("drag-from-mac"))).isEnd)
        assertTrue(ended.contents().paths.isEmpty())
        assertNull(ended.contents().imagePNG)
        assertTrue(DragPasteboard.end.contents().paths.isEmpty())
        assertNull(DragPasteboard.end.contents().imagePNG)
    }

    /** Only files count as dragged files, each item's own; a drag without a picture has none. */
    @Test fun aDragsContentsAreItsFilesInOrder() {
        val urls = listOf("file:///tmp/a%20b.txt", "file:///Users/dev/%C3%BCn%C3%AF/c.pdf")
        val files = DragPasteboard.files(urls, 9u).contents()
        assertEquals(listOf("/tmp/a b.txt", "/Users/dev/ünï/c.pdf"), files.paths)
        assertNull(files.imagePNG)

        val archive = PasteboardArchive.encode(
            listOf(
                ClipboardItem(mapOf("public.file-url" to "https://example.com/not-a-file".encodeToByteArray())),
                ClipboardItem(
                    mapOf(
                        "public.file-url" to "file:///Users/dev/x".encodeToByteArray(),
                        DragPasteboard.dragImageType to byteArrayOf(1, 2, 3),
                    ),
                ),
                ClipboardItem(
                    mapOf("public.utf8-plain-text" to "text".encodeToByteArray(), DragPasteboard.dragImageType to byteArrayOf(4)),
                ),
            ),
        )
        val mixed = DragPasteboard(1u, archive.size.toUInt(), Deflate.compressSyncFlushed(archive))
        assertEquals(listOf("/Users/dev/x"), mixed.contents().paths)
        assertContentEquals(byteArrayOf(1, 2, 3), mixed.contents().imagePNG)

        // An archive that does not inflate to what it claims is refused, not read short.
        val short = DragPasteboard(1u, (archive.size + 1).toUInt(), Deflate.compressSyncFlushed(archive))
        assertFails { short.contents() }
    }

    @Test fun datesAreCarbonDates() {
        val date = FileTransferDate.of(Instant.ofEpochSecond(1_795_428_094L, 295_240_000L))
        assertEquals(0xe729bf7euL, date.seconds)
        assertTrue(abs(date.fraction.toInt() - 0x4b95) < 8)
        assertEquals(0uL, FileTransferDate.of(Instant.ofEpochSecond(-3_000_000_000L)).seconds)
    }

    // Hostile input

    @Test fun unusableNamesAreRefused() {
        for (name in listOf("..", ".", "", "a/b", "../../etc", "nul\u0000byte", "x".repeat(256))) {
            assertFailsWith<FileTransferError>(name) { FileTransferReceiver().receive(item(name, 0)) }
        }
    }

    @Test fun itemsCannotEscapeTheTopItem() {
        // A second top item, an item below a file, and a depth that skips a level.
        var receiver = FileTransferReceiver()
        receiver.receive(item("top", 0, FileTransferItem.Kind.Folder))
        assertFailsWith<FileTransferError> { receiver.receive(item("other", 0)) }

        receiver = FileTransferReceiver()
        receiver.receive(item("file", 0))
        assertFailsWith<FileTransferError> { receiver.receive(item("inside", 1)) }

        receiver = FileTransferReceiver()
        receiver.receive(item("top", 0, FileTransferItem.Kind.Folder))
        assertFailsWith<FileTransferError> { receiver.receive(item("deep", 2)) }

        receiver = FileTransferReceiver()
        assertFailsWith<FileTransferError> { receiver.receive(item("orphan", 1)) }
    }

    @Test fun climbingBackOutOfAFolderIsFine() {
        val folder = FileTransferItem.Kind.Folder
        val steps = steps(
            listOf(item("top", 0, folder), item("a", 1, folder), item("b", 2, folder), item("c.txt", 3), item("d.txt", 1), Body.End)
                .map { FileTransferMessage(1u, it) },
        )
        val paths = steps.mapNotNull {
            when (it) {
                is Step.Folder -> it.path.joinToString("/")
                is Step.File -> it.path.joinToString("/")
                else -> null
            }
        }
        assertEquals(listOf("", "a", "a/b", "a/b/c.txt", "d.txt"), paths)
    }

    @Test fun dataMustMatchWhatWasAnnounced() {
        assertFailsWith<FileTransferError> { FileTransferReceiver().receive(Body.Data(byteArrayOf(1))) }

        var receiver = FileTransferReceiver()
        receiver.receive(item("f", 0, size = 2))
        assertFailsWith<FileTransferError> { receiver.receive(Body.Data(byteArrayOf(1, 2, 3))) }

        receiver = FileTransferReceiver()
        receiver.receive(item("f", 0, size = 2))
        receiver.receive(Body.Data(byteArrayOf(1)))
        assertEquals(
            FileTransferError.Malformed("a file ended 1 bytes short"),
            assertFailsWith<FileTransferError> { receiver.receive(Body.End) },
        )
    }

    @Test fun aBareEndMeansNotFound() {
        val receiver = FileTransferReceiver()
        assertIs<FileTransferError.NotFound>(assertFailsWith<FileTransferError> { receiver.receive(Body.End) })
        assertFailsWith<FileTransferError> { receiver.receive(Body.End) }
    }

    @Test fun framingIsChecked() {
        // Too long and too short: with the length unusable there is no stepping over it.
        assertFailsWith<WireException> { FileTransferMessage.parse(WireReader(hex("22 00 7fffffff"))) }
        assertFailsWith<WireException> { FileTransferMessage.parse(WireReader(hex("22 00 00000004 0001 0068"))) }
    }

    @Test fun aBodyThatDoesNotParseCostsOnlyItsTransfer() {
        fun parse(bytes: ByteArray): FileTransferMessage {
            val reader = WireReader(bytes)
            val message = FileTransferMessage.parse(reader)
            assertTrue(reader.isAtEnd)
            return message
        }
        // A future version, a piece of data over 64 KiB, a summary cut short, an item of an unknown kind.
        assertEquals(
            FileTransferMessage(1u, Body.Unusable(104u, "file transfer version 2")),
            parse(hex("22 00 0000000c 0002 0068 00000001 00000000")),
        )
        val big = hex("22 00 0001000c 0001 0066 00000001 00010001") + ByteArray(65536)
        assertEquals(FileTransferMessage(1u, Body.Unusable(102u, "file data piece of 65537 bytes")), parse(big))
        val short = parse(hex("22 00 0000000c 0001 0064 00000003 00000001")).body
        assertEquals(100.toUShort(), assertIs<Body.Unusable>(short).command)
        val item = FileTransferMessage(4u, item("odd", 0)).encoded()
        item[14] = 9
        assertEquals(FileTransferMessage(4u, Body.Unusable(101u, "file transfer item of kind 9")), parse(item))

        val buffer = InboundBuffer()
        val stream = item + byteArrayOf(0x02)
        buffer.append(stream, 0, stream.size)
        val parser = ServerMessageParser()
        val message = assertIs<ServerEvent.FileTransfer>(parser.next(buffer)).message
        assertEquals(ServerEvent.Bell, parser.next(buffer))
        assertEquals(
            FileTransferError.Malformed("command 101: file transfer item of kind 9"),
            assertFailsWith<FileTransferError> { FileTransferReceiver().receive(message.body) },
        )
    }

    // Links, names, stopping, compression

    @Test fun aDownloadedFolderKeepsItsLinks() {
        // `linkdir` on a Mac: target.txt, sub/, and links rel → target.txt, abs → /etc/hosts and
        // esc → ../../../etc.
        val steps = steps(messages(fixture("download-folder-with-links")))
        val summary = assertIs<Step.Summary>(steps.first()).summary
        // The links' targets count as their size: 5 + 10 + 10 + 12.
        assertEquals(37uL, summary.totalBytes)
        assertEquals(4uL, summary.fileCount)
        val links = mutableMapOf<String, String>()
        val refused = mutableMapOf<String, String>()
        for (step in steps) {
            when (step) {
                is Step.SymbolicLink -> {
                    assertEquals("120755".toInt(8).toUShort(), step.item.mode)
                    assertEquals(step.target.encodeToByteArray().size.toULong(), step.item.dataSize)
                    links[step.path.joinToString("/")] = step.target
                }
                is Step.RefusedLink -> refused[step.path.joinToString("/")] = step.target
                else -> Unit
            }
        }
        assertEquals(mapOf("rel" to "target.txt"), links)
        assertEquals(mapOf("abs" to "/etc/hosts", "esc" to "../../../etc"), refused)
        assertEquals(Step.Finished, steps.last())
    }

    @Test fun linkTargetsMustStayInside() {
        val cases = listOf(
            Triple("a", listOf(), true), Triple("sub/a", listOf(), true), Triple("./a", listOf(), true),
            Triple("..", listOf("x"), true), Triple("../b/c", listOf("x", "y"), true),
            Triple("", listOf(), false), Triple("/etc", listOf("x"), false), Triple("..", listOf(), false),
            Triple("../..", listOf("x"), false),
            // `..` after another component could pass through a link; it is refused whatever the text says.
            Triple("a/../b", listOf("x"), false), Triple("a/..", listOf("x"), false),
        )
        for ((target, directory, inside) in cases) {
            assertEquals(inside, FileTransferReceiver.staysInside(target, directory), "$target from $directory")
        }
    }

    @Test fun aLinkAtTheTopIsRefused() {
        val link = FileTransferItem(
            kind = FileTransferItem.Kind.SymbolicLink, name = "l", depth = 0u, mode = "120755".toInt(8).toUShort(),
            dataSize = 1u, symbolicLinkTarget = "a",
        )
        assertEquals(listOf<Step>(Step.RefusedLink(emptyList(), "a", link)), FileTransferReceiver().receive(Body.Item(link)))
    }

    @Test fun colonsAndSlashesSwapOnTheWire() {
        // macOS 27 sends a file called `a:b` as `a/b`, and saves an upload named `x/y.txt` on the
        // wire as `x:y.txt`, reporting it back as `x/y.txt`.
        val item = FileTransferItem(kind = FileTransferItem.Kind.File, name = "a:b", depth = 0u, mode = "100644".toInt(8).toUShort())
        val encoded = FileTransferMessage(1u, Body.Item(item)).encoded()
        assertTrue(encoded.decodeToString().contains("a/b"))
        assertEquals(Body.Item(item), FileTransferMessage.parse(WireReader(encoded)).body)
        val received = FileTransferMessage(1u, Body.Received("x:y.txt", 0u)).encoded()
        assertTrue(received.decodeToString().contains("x/y.txt"))
        assertEquals(Body.Received("x:y.txt", 0u), FileTransferMessage.parse(WireReader(received)).body)
    }

    @Test fun stopIsTheBareCommand() {
        assertContentEquals(hex("22 00 00000008 0001 0005 00000007"), FileTransferMessage(7u, Body.Stop).encoded())
    }

    @Test fun anEndWithAStatusAbortsTheTransfer() {
        // The status is a Carbon error in the sender's byte order, little-endian. macOS 27 ends a
        // fetch of a file it cannot read (/etc/sudoers) with -5000 after the item.
        val bytes = hex("22 00 0000000c 0001 0068 00000003 78ecffff")
        val message = FileTransferMessage.parse(WireReader(bytes))
        assertEquals(Body.Aborted(-5000), message.body)
        assertContentEquals(bytes, message.encoded())
        var receiver = FileTransferReceiver()
        receiver.receive(item("sudoers", 0, size = 1709))
        assertEquals(FileTransferError.Aborted(-5000), assertFailsWith<FileTransferError> { receiver.receive(message.body) })
        assertTrue(receiver.isFinished)
        // A missing path: -43 and nothing before it.
        receiver = FileTransferReceiver()
        val missing = FileTransferMessage.parse(WireReader(hex("22 00 0000000c 0001 0068 00000003 d5ffffff"))).body
        assertIs<FileTransferError.NotFound>(assertFailsWith<FileTransferError> { receiver.receive(missing) })
    }

    @Test fun compressedPiecesShareOneStream() {
        val first = ByteArray(40_000) { (it / 13).toByte() }
        val second = first.copyOf()
        val chunks = CompressionTest.deflateStream(listOf(first, second))
        val bodies = listOf(
            Body.CompressedData(chunks[0], first.size),
            Body.Data("plain".encodeToByteArray()),
            Body.CompressedData(chunks[1], second.size),
        )
        val inflater = FileTransferInflater()
        val expanded = bodies.map { body ->
            val encoded = FileTransferMessage(1u, body).encoded()
            // Compression type 1, zlib, follows the transfer id.
            if (body is Body.CompressedData) assertContentEquals(byteArrayOf(0, 1), encoded.copyOfRange(14, 16))
            inflater.expand(FileTransferMessage.parse(WireReader(encoded)).body)
        }
        assertEquals(listOf(Body.Data(first), Body.Data("plain".encodeToByteArray()), Body.Data(second)), expanded)
        assertFailsWith<FileTransferError> { FileTransferInflater().expand(Body.CompressedData(chunks[1], 10)) }
    }

    @Test fun unknownCompressionIsUnusable() {
        val reader = WireReader(hex("22 00 00000012 0001 0067 00000001 0002 00000001 00000000"))
        assertEquals(Body.Unusable(103u, "compression type 2"), FileTransferMessage.parse(reader).body)
    }

    @Test fun progressIsADouble() {
        val message = FileTransferMessage(2u, Body.Progress(0.25))
        assertContentEquals(hex("22 00 00000010 0001 012c 00000002 3fd0000000000000"), message.encoded())
        assertEquals(message, FileTransferMessage.parse(WireReader(message.encoded())))
        assertTrue(FileTransferReceiver().receive(Body.Progress(0.5)).isEmpty())
    }
}
