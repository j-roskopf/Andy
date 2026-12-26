// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDFileTransfers.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin coroutines. An upload sends an UploadSource (Android
// content is a stream, not a path) or an UploadFolder of them, instead of a LocalTransferPlan. A
// download writes into a staging folder under a local directory and moves the top item into place
// when it is complete. Symbolic links are left out of downloads. Resource forks are counted and
// dropped. Browsing is not offered.
package dev.sebastiano.geppetto.session.engine

import dev.sebastiano.geppetto.ard.protocol.FileTransferDate
import dev.sebastiano.geppetto.ard.protocol.FileTransferError
import dev.sebastiano.geppetto.ard.protocol.FileTransferInflater
import dev.sebastiano.geppetto.ard.protocol.FileTransferItem
import dev.sebastiano.geppetto.ard.protocol.FileTransferMessage
import dev.sebastiano.geppetto.ard.protocol.FileTransferMessage.Body
import dev.sebastiano.geppetto.ard.protocol.FileTransferReceiver
import dev.sebastiano.geppetto.ard.protocol.FileTransferSummary
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One file to send to the Mac. */
interface UploadSource {
    /** The file's name, as it will appear on the Mac. */
    val name: String

    /** The exact size in bytes. A source that ends early fails the upload. */
    val size: Long

    /** When the file was last changed, if known. */
    val modified: Instant? get() = null

    fun open(): InputStream
}

/** A folder to send to the Mac with everything in it. */
class UploadFolder(
    val name: String,
    val files: List<File>,
    val folders: List<UploadFolder>,
    /** When the folder was last changed, if known. */
    val modified: Instant? = null,
) {
    /** An [executable] file is a program that the Mac may run. */
    class File(val source: UploadSource, val executable: Boolean = false)
}

/** How far a transfer has got. [total] is null until the Mac has said how much it will send. */
data class TransferProgress(val transferred: Long, val total: Long?)

/** Why a transfer failed, in words a person can act on. */
sealed class FileTransferFailure(message: String) : Exception(message) {
    /** The Mac sent nothing for this path: it does not exist, or the account cannot read it. */
    class NotFound(val path: String) :
        FileTransferFailure("“${path.substringAfterLast('/')}” isn't on the Mac, or this account can't read it.")

    /** The Mac could not save what was sent in this folder (it may not write there). */
    class Refused(val directory: String, val status: Int) :
        FileTransferFailure("The Mac couldn't save to “$directory”. This account may not be allowed to write there.")

    class NoAnswer : FileTransferFailure("The Mac stopped responding to the transfer.")

    /** The Mac gave up sending part way, and said so with this Carbon error. */
    class AbortedByMac(val status: Int) : FileTransferFailure("The Mac stopped sending part way (error $status).")

    class SessionEnded : FileTransferFailure("The session ended before the transfer finished.")

    /** What the Mac sent made no sense. */
    class Malformed(val detail: String) : FileTransferFailure("The Mac sent something unexpected ($detail).")

    /** A local file changed size while it was being sent. */
    class SourceChanged(val name: String) : FileTransferFailure("“$name” changed while it was being sent.")

    companion object {
        internal fun of(error: FileTransferError, path: String): FileTransferFailure = when (error) {
            is FileTransferError.NotFound -> NotFound(path)
            // afpAccessDenied and permErr: what the Mac says of a file this account may not read.
            is FileTransferError.Aborted -> if (error.status == -5000 || error.status == -54) NotFound(path) else AbortedByMac(error.status)
            is FileTransferError.Malformed -> Malformed(error.reason)
        }
    }
}

/**
 * Screen Sharing's own file transfer, the one Screen Sharing.app uses when files are dragged in or
 * out of its window. A Mac accepts a transfer without a drag before it: a destination folder (which
 * it creates if missing, `~` allowed) and the items to put there, or an absolute path to send back.
 * It cannot list folders, so it cannot browse.
 *
 * One transfer runs at a time. Uploads keep only half a megabyte queued, so typing and pointing
 * stay responsive while a large file goes out. Downloads hold at most [inboxMessages] pieces
 * between the socket and the disk; beyond that [receive] waits, and with it the session's reading,
 * so a slow destination slows the Mac down rather than filling memory.
 */
class FileTransfers(
    private val send: (ByteArray) -> Unit,
    private val waitForSendRoom: suspend (limit: Int) -> Unit,
    private val diagnostics: ((String) -> Unit)? = null,
    /** Notes that name files. For debug builds only. */
    private val details: ((String) -> Unit)? = null,
    private val answerTimeout: Duration = 30.seconds,
) {
    private val nextID = AtomicInteger(1)
    private val turn = Mutex()
    private val downloads = ConcurrentHashMap<UInt, Channel<Body>>()
    private val uploads = ConcurrentHashMap<UInt, UploadAnswer>()

    /** Downloads this viewer stopped. The Mac still sends what was already on its way. */
    private val stopped = ConcurrentHashMap.newKeySet<UInt>()

    @Volatile private var isClosed = false

    /** Where uploads go unless the user picks another folder. */
    val defaultUploadDirectory: String get() = "~/Downloads"

    // Messages from the Mac

    /**
     * Called by the session for every file-transfer message. Returns once a download has room for
     * what arrived, which holds up the session's reading while that download's writer is behind.
     */
    suspend fun receive(message: FileTransferMessage) {
        val id = message.transferID
        val upload = uploads[id]
        val download = downloads[id]
        when {
            upload != null -> when (val body = message.body) {
                is Body.Received -> upload.resolve(Result.success(body))
                is Body.Progress -> {
                    upload.touch()
                    diagnostics?.invoke("file transfer $id: the Mac has written ${(body.fraction * 100).toInt()}%")
                }
                is Body.Unusable -> upload.resolve(Result.failure(FileTransferFailure.Malformed("command ${body.command}: ${body.reason}")))
                else -> diagnostics?.invoke("file transfer $id: command ${message.command} during an upload")
            }
            download != null -> try {
                download.send(message.body)
            } catch (_: ClosedSendChannelException) {
                // The download ended while this piece was on its way.
            }
            id !in stopped -> diagnostics?.invoke("file transfer $id: command ${message.command} for no one")
        }
    }

    /** Fails everything in progress: the session has ended. */
    fun close() {
        isClosed = true
        for (download in downloads.values) download.close()
        downloads.clear()
        for (upload in uploads.values) upload.resolve(Result.failure(FileTransferFailure.SessionEnded()))
        uploads.clear()
    }

    private fun newID(): UInt {
        if (isClosed) throw FileTransferFailure.SessionEnded()
        return nextID.getAndIncrement().toUInt()
    }

    private fun send(id: UInt, body: Body) = send(FileTransferMessage(id, body).encoded())

    private suspend fun room(limit: Int) {
        try {
            waitForSendRoom(limit)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            throw if (isClosed) FileTransferFailure.SessionEnded() else FileTransferFailure.NoAnswer()
        }
    }

    // Upload

    /**
     * Sends [source] into [directory] on the Mac, which creates the folder if it is missing.
     * Returns the name the Mac saved it under, which differs when the name was taken.
     */
    suspend fun upload(source: UploadSource, directory: String, progress: (TransferProgress) -> Unit = {}): String =
        turn.withLock { performUpload(listOf(Outgoing(source.name, 0, source, FILE_MODE)), directory, progress) }

    /** Sends [folder] with everything in it, such as a Mac app, like [upload]. */
    suspend fun upload(folder: UploadFolder, directory: String, progress: (TransferProgress) -> Unit = {}): String =
        turn.withLock { performUpload(folder.outgoing(), directory, progress) }

    /** One item to send. [source] is `null` for a folder. */
    private class Outgoing(
        val name: String,
        val depth: Int,
        val source: UploadSource?,
        val mode: UShort,
        val changed: Instant? = source?.modified,
    ) {
        val size: Long get() = source?.size ?: 0

        fun item(): FileTransferItem {
            val modified = changed?.let(FileTransferDate::of) ?: FileTransferDate.zero
            return FileTransferItem(
                kind = if (source == null) FileTransferItem.Kind.Folder else FileTransferItem.Kind.File,
                name = name, depth = depth.toUShort(), mode = mode, dataSize = size.toULong(),
                created = modified, contentModified = modified, attributesModified = modified, accessed = modified,
            )
        }
    }

    /** The folder, then what it holds, each folder before its own items. */
    private fun UploadFolder.outgoing(depth: Int = 0): List<Outgoing> =
        listOf(Outgoing(name, depth, null, FOLDER_MODE, modified)) +
            files.map { Outgoing(it.source.name, depth + 1, it.source, if (it.executable) PROGRAM_MODE else FILE_MODE) } +
            folders.flatMap { it.outgoing(depth + 1) }

    private suspend fun performUpload(items: List<Outgoing>, directory: String, progress: (TransferProgress) -> Unit): String {
        val id = newID()
        val answer = UploadAnswer()
        // Waiting from the start: the Mac may answer (or the session end) at any point.
        uploads[id] = answer
        try {
            if (isClosed) throw FileTransferFailure.SessionEnded()
            val total = items.sumOf { it.size }
            val fileCount = items.count { it.source != null }
            progress(TransferProgress(0, total))
            send(id, Body.Destination(directory))
            send(
                id,
                Body.Summary(
                    FileTransferSummary(
                        singleFile = if (items.size == 1 && fileCount == 1) 1u else 0u,
                        totalBytes = total.toULong(), allocatedBytes = items.sumOf { (it.size + 4095) / 4096 * 4096 }.toULong(),
                        fileCount = fileCount.toULong(), folderCount = (items.size - fileCount).toULong(),
                    ),
                ),
            )
            var finished = false
            try {
                var sent = 0L
                val buffer = ByteArray(FileTransferMessage.chunkSize)
                for (item in items) {
                    if (answer.isResolved) break
                    send(id, Body.Item(item.item()))
                    val source = item.source ?: continue
                    withContext(Dispatchers.IO) {
                        source.open().use { input ->
                            var left = item.size
                            while (left > 0 && !answer.isResolved) {
                                room(QUEUE_LIMIT)
                                val want = minOf(left, buffer.size.toLong()).toInt()
                                val read = input.readNBytes(buffer, 0, want)
                                if (read <= 0) throw FileTransferFailure.SourceChanged(source.name)
                                send(id, Body.Data(buffer.copyOf(read)))
                                left -= read
                                sent += read
                                progress(TransferProgress(sent, total))
                            }
                        }
                    }
                }
                finished = true
                send(id, Body.End)
            } finally {
                // A Mac keeps whatever arrived before the end, so a cancelled upload leaves a short file.
                if (!finished) send(id, Body.End)
            }
            // The Mac answers once it has everything, so its time starts when the last byte has left:
            // half a megabyte can take a minute to drain over a slow tunnel.
            val received = coroutineScope {
                val timer = launch {
                    try {
                        room(1)
                        answer.touch()
                        while (true) {
                            val idle = answer.idle
                            if (idle >= answerTimeout) break
                            delay(answerTimeout - idle)
                        }
                        answer.resolve(Result.failure(FileTransferFailure.NoAnswer()))
                    } catch (error: FileTransferFailure) {
                        answer.resolve(Result.failure(error))
                    }
                }
                try {
                    answer.value()
                } finally {
                    timer.cancel()
                }
            }
            if (received.status.toInt() != 0) throw FileTransferFailure.Refused(directory, received.status.toInt())
            diagnostics?.invoke("file transfer $id: the Mac has the file")
            details?.invoke("sent ${items.first().name} to $directory as ${received.name}")
            return received.name
        } finally {
            uploads.remove(id)
        }
    }

    /** The Mac's answer to one upload, which may arrive before anyone waits for it. */
    private class UploadAnswer {
        private val outcome = CompletableDeferred<Result<Body.Received>>()

        @Volatile private var lastHeard = TimeSource.Monotonic.markNow()

        /** Settles the answer; later calls change nothing. */
        fun resolve(result: Result<Body.Received>) {
            outcome.complete(result)
        }

        val isResolved: Boolean get() = outcome.isCompleted

        /** The Mac said something about this upload. */
        fun touch() {
            lastHeard = TimeSource.Monotonic.markNow()
        }

        val idle: Duration get() = lastHeard.elapsedNow()

        suspend fun value(): Body.Received = outcome.await().getOrThrow()
    }

    // Download

    /**
     * Fetches [remotePath] (a file or a folder) from the Mac into [directory]. Returns what was made:
     * a file, or a folder with everything the Mac sent. An existing name gets a number added.
     */
    suspend fun download(remotePath: String, directory: File, progress: (TransferProgress) -> Unit = {}): File =
        turn.withLock { performDownload(remotePath, directory, progress) }

    private suspend fun performDownload(remotePath: String, directory: File, progress: (TransferProgress) -> Unit): File {
        val id = newID()
        val inbox = Channel<Body>(inboxMessages)
        downloads[id] = inbox
        if (isClosed) {
            downloads.remove(id)
            throw FileTransferFailure.SessionEnded()
        }
        val receiver = FileTransferReceiver()
        val writer = DownloadWriter(directory)
        try {
            send(id, Body.Fetch(remotePath))
            return FileTransferInflater().use { inflater ->
                var total: Long? = null
                var received = 0L
                while (true) {
                    // The Mac sends a whole transfer without pausing; a silence this long means it has stopped.
                    val body = withTimeoutOrNull(answerTimeout) { inbox.receiveCatching() }
                        ?: throw FileTransferFailure.NoAnswer()
                    val next = body.getOrNull() ?: throw if (isClosed) FileTransferFailure.SessionEnded() else FileTransferFailure.NoAnswer()
                    val steps = try {
                        receiver.receive(inflater.expand(next))
                    } catch (error: FileTransferError) {
                        throw FileTransferFailure.of(error, remotePath)
                    }
                    for (step in steps) {
                        when (step) {
                            is FileTransferReceiver.Step.Summary -> {
                                total = step.summary.totalBytes.toLong()
                                progress(TransferProgress(0, total))
                            }
                            is FileTransferReceiver.Step.Data -> {
                                received += step.bytes.size
                                progress(TransferProgress(received, total))
                            }
                            is FileTransferReceiver.Step.SymbolicLink, is FileTransferReceiver.Step.RefusedLink -> {
                                // The summary counts a link's target as its size.
                                val item = (step as? FileTransferReceiver.Step.SymbolicLink)?.item
                                    ?: (step as FileTransferReceiver.Step.RefusedLink).item
                                received += item.dataSize.toLong()
                                progress(TransferProgress(received, total))
                                details?.invoke("left out the link ${item.name}")
                            }
                            else -> Unit
                        }
                        withContext(Dispatchers.IO) { writer.apply(step) }
                    }
                    if (receiver.isFinished) break
                }
                withContext(Dispatchers.IO) { writer.commit() }
            }
        } catch (error: Throwable) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { writer.discard() }
            throw error
        } finally {
            val stop = !receiver.isFinished
            // Marked before it stops being a download, so nothing that follows is reported as lost.
            if (stop) stopped += id
            downloads.remove(id)
            inbox.close()
            // Otherwise the Mac sends the rest anyway, as fast as it can.
            if (stop && !isClosed) send(id, Body.Stop)
        }
    }

    /**
     * Writes one download into a staging folder inside [directory], then moves the top item into
     * [directory] under a free name.
     */
    private class DownloadWriter(private val directory: File) {
        private val staging = File(directory, ".geppetto-partial-${System.nanoTime()}")
        private var top: File? = null
        private var output: OutputStream? = null
        private var current: Pair<File, FileTransferItem>? = null
        private val modified = mutableListOf<Pair<File, Instant>>()

        private fun place(path: List<String>, item: FileTransferItem): File {
            val root = top ?: File(staging, item.name).also { top = it }
            return path.fold(root) { folder, name -> File(folder, name) }
        }

        fun apply(step: FileTransferReceiver.Step) {
            when (step) {
                is FileTransferReceiver.Step.Folder -> {
                    staging.mkdirs()
                    val folder = place(step.path, step.item)
                    if (!folder.mkdirs() && !folder.isDirectory) throw java.io.IOException("could not make $folder")
                    step.item.contentModified.instant?.let { modified += folder to it }
                }
                is FileTransferReceiver.Step.File -> {
                    staging.mkdirs()
                    val file = place(step.path, step.item)
                    output = FileOutputStream(file)
                    current = file to step.item
                }
                is FileTransferReceiver.Step.Data -> {
                    // Android has nowhere to keep a resource fork.
                    if (step.fork == FileTransferReceiver.Fork.Data) output?.write(step.bytes)
                }
                FileTransferReceiver.Step.FileComplete -> {
                    output?.close()
                    output = null
                    current?.let { (file, item) -> item.contentModified.instant?.let { modified += file to it } }
                    current = null
                }
                else -> Unit
            }
        }

        fun commit(): File {
            output?.close()
            output = null
            // Folders last, deepest first: writing a file inside one changes its date again.
            for ((file, instant) in modified.asReversed()) file.setLastModified(instant.toEpochMilli())
            val made = top ?: throw FileTransferFailure.Malformed("nothing was sent")
            val target = freeName(directory, made.name)
            if (!made.renameTo(target)) throw java.io.IOException("could not move ${made.name} into $directory")
            staging.deleteRecursively()
            return target
        }

        fun discard() {
            try {
                output?.close()
            } catch (_: Exception) {
            }
            output = null
            staging.deleteRecursively()
        }

        companion object {
            /** [name] in [directory], or "name 2.ext", "name 3.ext" and so on if it is taken. */
            fun freeName(directory: File, name: String): File {
                var candidate = File(directory, name)
                if (!candidate.exists()) return candidate
                val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                val stem = name.substring(0, dot)
                val extension = name.substring(dot)
                var number = 2
                while (candidate.exists()) candidate = File(directory, "$stem ${number++}$extension")
                return candidate
            }
        }
    }

    companion object {
        internal const val QUEUE_LIMIT = 512 * 1024

        /** About 8 MiB of 64 KiB pieces. */
        internal const val inboxMessages = 128

        /** `-rw-r--r--`, a regular file. */
        private val FILE_MODE: UShort = "100644".toInt(8).toUShort()

        /** `-rwxr-xr-x`, a program. */
        private val PROGRAM_MODE: UShort = "100755".toInt(8).toUShort()

        /** `drwxr-xr-x`. */
        private val FOLDER_MODE: UShort = "40755".toInt(8).toUShort()
    }
}
