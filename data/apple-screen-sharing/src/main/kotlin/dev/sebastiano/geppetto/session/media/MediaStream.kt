// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/AppleScreenSharing/MediaStream.swift (upstream 854290c).
// Changed: translated from Swift to Kotlin. A ReentrantLock replaces Synchronization.Mutex; a
// single-thread scheduled executor per leg replaces each leg's dispatch queue; a dedicated
// scheduled executor thread replaces the dispatch timer that sends reports. Times are kotlin.time
// marks from an injectable TimeSource instead of ContinuousClock. The constructor opens the
// sockets without suspending. An acknowledgement that comes while a keyframe is required no
// longer makes a refresh picture enough to restart from.
package dev.sebastiano.geppetto.session.media

import dev.sebastiano.geppetto.ard.media.AccessUnit
import dev.sebastiano.geppetto.ard.media.MediaLegKeys
import dev.sebastiano.geppetto.ard.media.MediaOffer
import dev.sebastiano.geppetto.ard.media.MediaPacketKind
import dev.sebastiano.geppetto.ard.media.MediaVideoCodec
import dev.sebastiano.geppetto.ard.media.RTCPMessage
import dev.sebastiano.geppetto.ard.media.RTPPacket
import dev.sebastiano.geppetto.ard.media.RTPReorderBuffer
import dev.sebastiano.geppetto.ard.media.RateFeedback
import dev.sebastiano.geppetto.ard.media.ReceiveBandwidthEstimator
import dev.sebastiano.geppetto.ard.media.SequenceTracker
import dev.sebastiano.geppetto.ard.media.VideoDepacketizer
import dev.sebastiano.geppetto.ard.srtp.SRTPSession
import dev.sebastiano.geppetto.session.transport.Datagram
import dev.sebastiano.geppetto.session.transport.DatagramChannel
import dev.sebastiano.geppetto.session.transport.DatagramOptions
import dev.sebastiano.geppetto.session.transport.TransportException
import dev.sebastiano.geppetto.session.transport.TransportProvider
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.concurrent.withLock
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

private val mediaLog: Logger = Logger.getLogger("dev.sebastiano.geppetto.media")

/** What the receiving side of a media stream reports. */
sealed interface MediaStreamEvent {
    /** A whole coded picture of one display. */
    data class Picture(val leg: Int, val unit: AccessUnit, val arrival: ComparableTimeMark) : MediaStreamEvent

    /** One coded audio frame: AAC-ELD, 48 kHz stereo, 480 samples. */
    class Audio(val payload: ByteArray, val timestamp: UInt, val arrival: ComparableTimeMark) : MediaStreamEvent

    /** Pictures of a display were lost; a restart has been requested and pictures resume at it. */
    data class PictureLoss(val leg: Int) : MediaStreamEvent

    /** A socket failed. The stream is over. */
    data class Failed(val error: TransportException) : MediaStreamEvent
}

/** Counters for one leg, for diagnostics and liveness. A snapshot: changing it changes nothing else. */
data class MediaLegStatistics(
    var packets: Long = 0,
    /** Packets the Mac sent, going by their numbering; more than [packets] when some were lost. */
    var expectedPackets: Long = 0,
    var bytes: Long = 0,
    var pictures: Int = 0,
    var keyframes: Int = 0,
    var losses: Int = 0,
    /** Packets that failed authentication or were replays. */
    var rejected: Int = 0,
    /** Packets dropped unread because they belong to a stream this leg has moved on from. */
    var stalePackets: Int = 0,
    /** Datagrams dropped because processing had fallen too far behind the socket. */
    var overflowed: Int = 0,
    var reportsFromServer: Int = 0,
    /** The codec the Mac is sending this leg in, once a picture packet has said. */
    var codec: MediaVideoCodec? = null,
    /** Whole pictures that could not be started from, and broken ones, on the current stream. */
    var withheldPictures: Int = 0,
    var spoiledPictures: Int = 0,
    var lastWithheld: String = "",
    /** The Mac's latest report was a sender report: it has sent media since the one before. */
    var serverIsSending: Boolean = false,
    var lastAuthenticPacket: ComparableTimeMark? = null,
    /** When the current stream's first packet arrived. A new offer starts a new stream. */
    var streamStartedAt: ComparableTimeMark? = null,
    /** Since when pictures have been withheld for want of one to restart from; `null` while they flow. */
    var waitingForRestartSince: ComparableTimeMark? = null,
    var oneWayDelay: Double = 0.0,
    /**
     * What the receiver estimates the path carries, in kbit/s, as its rate reports tell the Mac; 0
     * before the first measurement.
     */
    var bandwidthEstimate: Int = 0,
) {
    /**
     * The share of the Mac's picture packets that never arrived since [packetsBefore] of
     * [expectedBefore] had, from 0 to 1. It is 0 until [LOSS_SAMPLE] packets were sent since then,
     * too few to judge the path by.
     */
    fun lostShareSince(packetsBefore: Long = 0, expectedBefore: Long = 0): Double {
        val expected = expectedPackets - expectedBefore
        if (expected < LOSS_SAMPLE) return 0.0
        val lost = (expected - (packets - packetsBefore)).coerceAtLeast(0)
        return lost.toDouble() / expected
    }

    companion object {
        /** The fewest packets a loss share is worked out from. */
        const val LOSS_SAMPLE = 200L

        /**
         * A loss share at or above this one keeps a keyframe, sent as dozens of packets, from ever
         * arriving whole. Measured: with 27 to 30% lost, no picture ever arrived.
         */
        const val HEAVY_LOSS = 0.05
    }

    /** What a watchdog should make of a picture leg. */
    enum class Health {
        HEALTHY,

        /**
         * Nothing authentic has arrived for too long. A Mac reports on every leg once a second
         * even behind a still screen, so silence means the path is gone.
         */
        SILENT,

        /** Pictures have been broken for too long and no restart got through. */
        UNREPAIRED,
    }

    /**
     * Judges the leg at [now]. Time before [epoch] does not count against it: the moment the
     * session started, or came back from the background, where sockets do not run.
     */
    fun health(now: ComparableTimeMark, epoch: ComparableTimeMark, silenceLimit: Duration, repairLimit: Duration): Health {
        val lastHeard = lastAuthenticPacket?.let { maxOf(it, epoch) } ?: epoch
        if (now - lastHeard >= silenceLimit) return Health.SILENT
        val waiting = waitingForRestartSince
        if (waiting != null && now - maxOf(waiting, epoch) >= repairLimit) return Health.UNREPAIRED
        return Health.HEALTHY
    }
}

/**
 * Receives one negotiated media stream: the sound leg and a picture leg per display.
 *
 * Every datagram is authenticated before anything reads it. Each socket's receive thread only hands
 * datagrams over; authentication, reordering, reassembly and the handler (which decodes) run on a
 * thread per leg, so a slow decoder never stops the socket being drained. Pictures are reassembled
 * here; decoding is the caller's, and so is saying which pictures decoded ([acknowledge]): a Mac
 * predicts a refresh picture from an acknowledged one, which must be one the decoder holds.
 * Thread-safe.
 *
 * Binds the ports and prepares the keys of [offer]. Nothing is received until [start].
 *
 * @param transport Opens the UDP sockets, to the address the control connection reached.
 * @param acknowledgesOnAssembly Acknowledge each picture as soon as it is whole, for a caller that
 *   does not decode (a capture tool). A viewer that decodes leaves this off and calls [acknowledge]
 *   for each picture that decoded.
 * @param timeSource The clock every arrival, report and request is timed by. It must be the clock
 *   the transport stamps arrivals with.
 * @param diagnostics Where notes about unusual packets go.
 * @param handler Called with each event, on the thread of the leg it concerns ([MediaStreamEvent.Failed]
 *   on a socket's thread). Events of one leg come in order.
 * @throws TransportException when a port cannot be opened.
 */
class MediaStreamReceiver(
    transport: TransportProvider,
    ports: Ports,
    offer: MediaOffer,
    private val timing: Timing = Timing(),
    private val acknowledgesOnAssembly: Boolean = false,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    private val diagnostics: ((String) -> Unit)? = null,
    private val handler: (MediaStreamEvent) -> Unit,
) : AutoCloseable {
    data class Ports(val audio: UShort, val video: List<UShort>)

    private sealed interface LegID {
        data object Audio : LegID

        data class Video(val index: Int) : LegID
    }

    private class SenderReport(val time: UInt, val arrival: ComparableTimeMark)

    private class Leg(
        val channel: DatagramChannel,
        var keys: MediaLegKeys,
        /** The viewer's SSRC on this leg, which every report must lead with. */
        var ssrc: UInt,
        var pictureWidth: UShort,
        var pictureHeight: UShort,
        epoch: ComparableTimeMark,
        timing: Timing,
    ) {
        var inbound = SRTPSession(SRTPSession.Direction.INBOUND, keys.serverToViewer.bytes)
        var outbound = SRTPSession(SRTPSession.Direction.OUTBOUND, keys.viewerToServer.bytes)

        /** Undoes reorderings before pictures are assembled, or sound is played. */
        val reorder = RTPReorderBuffer(hold = timing.reorderHold, startupHold = timing.startupHold)

        /** When a release of what [reorder] holds is already scheduled for. */
        var releaseScheduledFor: ComparableTimeMark? = null

        /**
         * Replaced when packets of the other codec arrive: the payload type, not the offer, says
         * which one the Mac chose.
         */
        var depacketizer = VideoDepacketizer(MediaVideoCodec.HEVC)
        val rate = RateFeedback(epoch)
        var mediaSSRC: UInt? = null

        /**
         * The Mac's SSRCs of streams this leg has moved on from, newest last. A Mac sends each
         * offer's stream under new SSRCs; a straggler from an old one would otherwise authenticate
         * (under the same keys) and be taken for a new stream again.
         */
        val retired = ArrayList<UInt>()
        val statistics = MediaLegStatistics()

        /** The Mac's latest sender report: its time as a receiver report echoes it, and when it came. */
        var lastSenderReport: SenderReport? = null
        var reportedExpected = 0L
        var reportedReceived = 0L
        var sequence = SequenceTracker()

        /** Packets expected on earlier streams of this leg; a new offer restarts the numbering. */
        var expectedBefore = 0L

        /** The last packet put in order: a gap after it is a run of lost packets. */
        var lastOrdered: UShort? = null
        var restartRequestedAt: ComparableTimeMark? = null

        /**
         * When the current stream's first packet came, and its latest keyframe or refresh picture:
         * the Mac counts its second from whichever is later.
         */
        var streamStartedAt: ComparableTimeMark? = null
        var lastRestartPointAt: ComparableTimeMark? = null

        /**
         * Since when pictures have been withheld: from a stream's start until its first picture,
         * and from a loss until the picture that mends it.
         */
        var waitingSince: ComparableTimeMark? = null

        /**
         * For following a sender that jumped ahead (see [SRTPSession.unprotectAfterJump]): the
         * latest authentic media packet, rejections of the current stream since, and the latest try.
         */
        var lastAuthenticMedia: ComparableTimeMark? = null
        var rejectedSinceAuthentic = 0
        var lastJumpRecovery: ComparableTimeMark? = null

        /**
         * Bumped when the leg takes new keys or starts a new stream, so a packet authenticated
         * under the old ones is not taken for the new.
         */
        var epoch: ULong = 0uL
        var notedExtension = false

        /** Whether a restart request made now would be read, rather than discarded as too soon. */
        fun acceptsRestartRequest(now: ComparableTimeMark, gap: Duration): Boolean {
            val since = listOfNotNull(streamStartedAt, lastRestartPointAt).maxOrNull() ?: return true
            return now - since >= gap
        }

        /** Whether the timer should make (or repeat) the request now. */
        fun owesRestartRequest(now: ComparableTimeMark, timing: Timing): Boolean {
            if (!depacketizer.isWaitingForRestart || mediaSSRC == null || !acceptsRestartRequest(now, timing.serverGap)) {
                return false
            }
            val requested = restartRequestedAt ?: return true
            return now - requested >= timing.repeatInterval
        }

        /**
         * Moves the leg on from the Mac's current stream: what follows is a new stream, and
         * stragglers of the old one are turned away before they cost an authentication.
         */
        fun retireStream() {
            mediaSSRC?.let { old ->
                if (old !in retired) retired.add(old)
                while (retired.size > 8) retired.removeAt(0)
                inbound.removeStream(old)
            }
            mediaSSRC = null
            reorder.reset()
            releaseScheduledFor = null
            depacketizer = VideoDepacketizer(depacketizer.codec)
            expectedBefore += sequence.expected
            sequence = SequenceTracker()
            lastOrdered = null
            restartRequestedAt = null
            streamStartedAt = null
            lastRestartPointAt = null
            waitingSince = null
            rejectedSinceAuthentic = 0
            notedExtension = false
            epoch += 1uL
        }
    }

    private class State(val audio: Leg, val video: List<Leg>) {
        var isStopped = false
        var timer: ScheduledExecutorService? = null

        fun leg(id: LegID): Leg = when (id) {
            LegID.Audio -> audio
            is LegID.Video -> video[id.index]
        }
    }

    /** When restart requests are made, and how long packets wait for stragglers. */
    data class Timing(
        /**
         * A Mac discards a restart request that comes within a second of the last keyframe or
         * refresh picture it made (it logs "Request key frame too soon, discard"), and nothing
         * later makes up for a discarded one. Requests are held until this long after the last
         * such picture arrived, or after the stream began.
         */
        val serverGap: Duration = 1050.milliseconds,
        /** How long to wait for an answer before asking again. */
        val repeatInterval: Duration = 500.milliseconds,
        /** How long packets behind a gap wait for the missing ones before it counts as a loss. */
        val reorderHold: Duration = 15.milliseconds,
        /** How long a new stream's first packets wait, so that it starts from the lowest number. */
        val startupHold: Duration = 8.milliseconds,
    )

    private val lock = ReentrantLock()
    private val state: State
    private val epoch: ComparableTimeMark = timeSource.markNow()
    private val audioInbox: Inbox
    private val videoInboxes: List<Inbox>
    private val tick = AtomicInteger(0)

    init {
        require(ports.video.size == offer.videos.size) { "one port per offered picture leg" }

        fun leg(port: UShort, keys: MediaLegKeys, ssrc: UInt, width: UShort, height: UShort, buffer: Int?): Leg {
            // The Mac sends from each port to the same port number here.
            val channel = transport.openDatagramChannel(
                DatagramOptions(localPort = port, remotePort = port, receiveBufferSize = buffer),
            )
            try {
                return Leg(channel, keys, ssrc, width, height, epoch, timing)
            } catch (error: Throwable) {
                channel.close()
                throw error
            }
        }

        val audio = leg(ports.audio, offer.audioKeys, offer.audioSSRC, 0u, 0u, buffer = null)
        val video = ArrayList<Leg>()
        try {
            for ((port, description) in ports.video.zip(offer.videos)) {
                video.add(
                    leg(port, description.keys, description.ssrc, description.width, description.height, VIDEO_RECEIVE_BUFFER),
                )
            }
        } catch (error: Throwable) {
            audio.channel.close()
            for (opened in video) opened.channel.close()
            throw error
        }
        state = State(audio, video)
        audioInbox = Inbox("geppetto-media-sound")
        videoInboxes = video.indices.map { Inbox("geppetto-media-picture-$it") }
    }

    companion object {
        /**
         * Size of the socket receive buffer asked for on picture legs. A Mac sends each picture as one
         * burst at the speed of the link, which overruns a default-sized buffer however fast it is read.
         * 8 MB holds a whole 730 KB keyframe ten times over; macOS 27 grants all of it, and where a
         * system grants less the channel settles just below its limit (see `UDPDatagramChannel`).
         */
        const val VIDEO_RECEIVE_BUFFER = 8 shl 20

        /**
         * A packet of the current stream that fails authentication this long after the last one that
         * passed, or after this many failures in a row, may come from a sender that jumped ahead.
         */
        internal val JUMP_SILENCE = 500.milliseconds
        internal const val JUMP_REJECTIONS = 4

        /** Each attempt costs up to 17 HMACs; forged packets must not make it a steady cost. */
        internal val JUMP_RECOVERY_INTERVAL = 50.milliseconds

        /** The sound leg's payload type; anything else on that leg is not the Mac's sound. */
        internal val AUDIO_PAYLOAD_TYPE: UByte = 101u

        /** How often the report timer runs. */
        internal val REPORT_INTERVAL = 50.milliseconds
    }

    fun start() {
        val (audioChannel, videoChannels) = lock.withLock {
            if (state.isStopped || state.timer != null) return
            // Made under the lock, so that a second start does nothing.
            state.timer = Executors.newSingleThreadScheduledExecutor(mediaThreads("geppetto-media-reports"))
            state.audio.channel to state.video.map { it.channel }
        }
        audioInbox.start { batch -> ingest(batch, LegID.Audio) }
        audioChannel.start(
            onReceive = { datagram -> audioInbox.post(datagram) },
            onClose = { error -> if (error != null) deliver(MediaStreamEvent.Failed(error)) },
        )
        for ((index, channel) in videoChannels.withIndex()) {
            val inbox = videoInboxes[index]
            inbox.start { batch -> ingest(batch, LegID.Video(index)) }
            channel.start(
                onReceive = { datagram -> inbox.post(datagram) },
                onClose = { error -> if (error != null) deliver(MediaStreamEvent.Failed(error)) },
            )
        }
        // A thread of its own rather than a coroutine: the Mac's rate control and every repair
        // depend on these reports going out on time, whatever else the process is busy with.
        val timer = lock.withLock { state.timer } ?: return
        val interval = REPORT_INTERVAL.inWholeMilliseconds
        try {
            timer.scheduleAtFixedRate(
                {
                    try {
                        sendPeriodicReports(tick.incrementAndGet())
                    } catch (error: Throwable) {
                        // An exception would cancel every later run.
                        mediaLog.log(Level.WARNING, "media reports failed", error)
                    }
                },
                interval, interval, TimeUnit.MILLISECONDS,
            )
        } catch (_: RejectedExecutionException) {
            return // stopped meanwhile
        }
        // Reports from the viewer's ports are also what opens a path through a NAT.
        sendPeriodicReports(0)
    }

    fun stop() {
        val teardown = lock.withLock {
            if (state.isStopped) return
            state.isStopped = true
            val timer = state.timer
            state.timer = null
            Triple(state.audio.channel, state.video.map { it.channel }, timer)
        }
        teardown.third?.shutdownNow()
        teardown.first.close()
        for (channel in teardown.second) channel.close()
        audioInbox.shutDown()
        for (inbox in videoInboxes) inbox.shutDown()
    }

    /** The same as [stop]. */
    override fun close() = stop()

    val audioStatistics: MediaLegStatistics
        get() {
            val statistics = lock.withLock { state.audio.statistics.copy() }
            statistics.overflowed = audioInbox.overflowed
            return statistics
        }

    fun videoStatistics(leg: Int): MediaLegStatistics {
        val statistics = lock.withLock {
            val video = state.video[leg]
            val statistics = video.statistics.copy()
            statistics.oneWayDelay = video.rate.delay
            statistics.bandwidthEstimate = video.rate.bandwidthEstimate.toInt()
            statistics.waitingForRestartSince = video.waitingSince
            if (video.mediaSSRC != null) statistics.codec = video.depacketizer.codec
            statistics.withheldPictures = video.depacketizer.withheld
            statistics.spoiledPictures = video.depacketizer.spoiled
            video.depacketizer.lastWithheld?.let { last ->
                statistics.lastWithheld = "NAL types ${last.types}${if (last.isRefresh) ", marked refresh" else ""}"
            }
            statistics
        }
        statistics.overflowed = videoInboxes[leg].overflowed
        return statistics
    }

    /** Tells the receiver the size of a display's pictures after a new offer, which restart requests carry. */
    fun setPictureSize(leg: Int, width: UShort, height: UShort) {
        lock.withLock {
            state.video[leg].pictureWidth = width
            state.video[leg].pictureHeight = height
        }
    }

    /**
     * Readies every leg for the stream of a new offer. Call it before sending each offer.
     *
     * Whatever is under way on the current streams is dropped, and their SSRCs are retired, so
     * their stragglers are turned away unread: a Mac sends every offer's streams under new SSRCs,
     * even with the same keys.
     *
     * @throws dev.sebastiano.geppetto.ard.srtp.SRTPException for a key that is not 46 bytes.
     */
    fun beginStream(offer: MediaOffer) {
        require(offer.videos.size == videoInboxes.size) { "one description per picture leg" }
        val ids: List<LegID> = listOf(LegID.Audio) + offer.videos.indices.map { LegID.Video(it) }
        val wanted: Map<LegID, MediaLegKeys> = ids.associateWith { id ->
            when (id) {
                LegID.Audio -> offer.audioKeys
                is LegID.Video -> offer.videos[id.index].keys
            }
        }
        val current: Map<LegID, MediaLegKeys> = lock.withLock { ids.associateWith { state.leg(it).keys } }
        val fresh = HashMap<LegID, Pair<SRTPSession, SRTPSession>>()
        for ((id, keys) in wanted) {
            if (current[id] != keys) {
                fresh[id] = SRTPSession(SRTPSession.Direction.INBOUND, keys.serverToViewer.bytes) to
                    SRTPSession(SRTPSession.Direction.OUTBOUND, keys.viewerToServer.bytes)
            }
        }
        lock.withLock {
            for ((id, keys) in wanted) {
                val leg = state.leg(id)
                leg.retireStream()
                fresh[id]?.let { (inbound, outbound) ->
                    leg.inbound = inbound
                    leg.outbound = outbound
                    leg.keys = keys
                }
            }
            state.audio.ssrc = offer.audioSSRC
            for ((index, video) in offer.videos.withIndex()) {
                state.video[index].ssrc = video.ssrc
                state.video[index].pictureWidth = video.width
                state.video[index].pictureHeight = video.height
            }
        }
    }

    /**
     * Starts one display's pictures over from a keyframe, for a decoder that cannot go on.
     * Pictures are withheld until the keyframe arrives, and the request is repeated until it does.
     */
    fun requestKeyframe(leg: Int) {
        requestRestart(leg) { it.requireKeyframe() }
    }

    /**
     * Asks for a picture to go on from, for a decoder that dropped a picture but still holds the
     * pictures it decoded before: a refresh picture predicted from the newest acknowledged one,
     * where there is one, and otherwise a keyframe. Pictures are withheld until it arrives.
     */
    fun requestRefresh(leg: Int) {
        requestRestart(leg) { it.requireRestart() }
    }

    private fun requestRestart(leg: Int, prepare: (VideoDepacketizer) -> Unit) {
        val packet = lock.withLock {
            if (state.isStopped || leg !in state.video.indices) return
            val video = state.video[leg]
            prepare(video.depacketizer)
            video.restartRequestedAt = null
            val now = timeSource.markNow()
            if (video.waitingSince == null) video.waitingSince = now
            if (!video.acceptsRestartRequest(now, timing.serverGap)) return
            restartRequest(video)?.let { video.channel to it }
        } ?: return
        packet.first.send(packet.second)
    }

    /**
     * Tells the Mac a picture decoded, so that it may predict a refresh picture from it. Ignored
     * for a picture of a stream the leg has moved on from.
     *
     * @param ssrc The picture's [AccessUnit.ssrc].
     * @param timestamp The picture's RTP timestamp, [AccessUnit.timestamp].
     */
    fun acknowledge(leg: Int, ssrc: UInt, timestamp: UInt) {
        val packet = lock.withLock {
            if (state.isStopped || leg !in state.video.indices || state.video[leg].mediaSSRC != ssrc) return
            acknowledgement(state.video[leg], timestamp)?.let { state.video[leg].channel to it }
        } ?: return
        packet.first.send(packet.second)
    }

    private fun acknowledgement(leg: Leg, timestamp: UInt): ByteArray? {
        // Acknowledged pictures are what the Mac can restart from without a keyframe. Its H.264
        // encoder never makes such a picture (its acknowledgements go astray inside the Mac), so
        // a lost H.264 picture always costs a keyframe.
        // Changed from upstream: a late acknowledgement, for a picture decoded before the decoder
        // failed, must not make a refresh picture enough while a keyframe is required. Only a
        // picture delivered after the restart is acknowledged once one is.
        val depacketizer = leg.depacketizer
        if (!depacketizer.isWaitingForRestart || depacketizer.acceptsRefresh) {
            depacketizer.acceptsRefresh = depacketizer.codec == MediaVideoCodec.HEVC
        }
        return runCatching { leg.outbound.protectRTCP(RTCPMessage.acknowledgement(leg.ssrc, timestamp)) }.getOrNull()
    }

    // ---- Receiving (on each leg's thread) ----

    /** What one datagram needs before it can be authenticated outside the lock. */
    private class Admission(val session: SRTPSession, val epoch: ULong, val mayHaveJumped: Boolean)

    private fun ingest(batch: List<Datagram>, id: LegID) {
        val events = ArrayList<MediaStreamEvent>()
        val replies = ArrayList<ByteArray>()
        var channel: DatagramChannel? = null
        for (datagram in batch) {
            // The datagram's bytes have one owner, and are decrypted where they lie.
            val payload = datagram.payload
            val arrival = datagram.receivedAt
            val kind = MediaPacketKind.classify(payload)
            val claimed = MediaPacketKind.claimedSSRC(payload)
            val admission = lock.withLock {
                if (state.isStopped) return@withLock null
                val leg = state.leg(id)
                channel = leg.channel
                if (kind == MediaPacketKind.NEITHER || claimed == null) {
                    leg.statistics.rejected += 1
                    return@withLock null
                }
                if (claimed in leg.retired) {
                    leg.statistics.stalePackets += 1
                    return@withLock null
                }
                val quiet = leg.lastAuthenticMedia?.let { arrival - it >= JUMP_SILENCE } ?: false
                val mayHaveJumped = kind == MediaPacketKind.RTP && claimed == leg.mediaSSRC &&
                    (quiet || leg.rejectedSinceAuthentic >= JUMP_REJECTIONS) &&
                    (leg.lastJumpRecovery?.let { arrival - it >= JUMP_RECOVERY_INTERVAL } ?: true)
                if (mayHaveJumped) leg.lastJumpRecovery = arrival
                Admission(leg.inbound, leg.epoch, mayHaveJumped)
            } ?: continue
            val length = try {
                when {
                    kind == MediaPacketKind.RTCP -> admission.session.unprotectRTCP(payload, 0, payload.size)
                    admission.mayHaveJumped -> admission.session.unprotectAfterJump(payload, 0, payload.size)
                    else -> admission.session.unprotect(payload, 0, payload.size)
                }
            } catch (_: Exception) {
                -1
            }
            lock.withLock {
                if (state.isStopped) return@withLock
                val leg = state.leg(id)
                if (leg.epoch != admission.epoch) return@withLock
                if (length < 0) {
                    leg.statistics.rejected += 1
                    if (kind == MediaPacketKind.RTP && claimed == leg.mediaSSRC) leg.rejectedSinceAuthentic += 1
                    return@withLock
                }
                val clear = payload.copyOf(length)
                if (kind == MediaPacketKind.RTCP) {
                    noteReport(clear, arrival, leg)
                    return@withLock
                }
                val packet = try {
                    RTPPacket.parse(clear)
                } catch (_: Exception) {
                    leg.statistics.rejected += 1
                    return@withLock
                }
                when (id) {
                    LegID.Audio -> takeAudio(packet, arrival, leg, events)
                    is LegID.Video -> takeVideo(packet, length, arrival, leg, id.index, events, replies)
                }
            }
        }
        channel?.let { for (reply in replies) it.send(reply) }
        scheduleRelease(id)
        for (event in events) deliver(event)
    }

    /** Takes an authentic packet of the sound leg. */
    private fun takeAudio(packet: RTPPacket, arrival: ComparableTimeMark, leg: Leg, events: MutableList<MediaStreamEvent>) {
        if (packet.payloadType != AUDIO_PAYLOAD_TYPE) {
            leg.statistics.rejected += 1
            return
        }
        noteAuthentic(packet, arrival, leg)
        for (ordered in leg.reorder.push(packet, arrival)) {
            noteOrdered(ordered, leg)
            events.add(MediaStreamEvent.Audio(ordered.payload, ordered.timestamp, arrival))
        }
    }

    /** Takes an authentic packet of a picture leg. */
    private fun takeVideo(
        packet: RTPPacket,
        size: Int,
        arrival: ComparableTimeMark,
        leg: Leg,
        index: Int,
        events: MutableList<MediaStreamEvent>,
        replies: MutableList<ByteArray>,
    ) {
        noteAuthentic(packet, arrival, leg)
        leg.rate.received(
            ssrc = packet.ssrc, timestamp = packet.timestamp, at = arrival, size = size, marker = packet.marker,
            startsProbe = packet.payload.firstOrNull()?.let { ReceiveBandwidthEstimator.startsProbe(it.toUByte()) } ?: false,
        )
        val control = packet.mediaControl
        if (control != null && !control.isFamiliar && !leg.notedExtension) {
            leg.notedExtension = true
            diagnostics?.invoke("leg $index: an unfamiliar picture header extension, 0x${control.profile.toString(16)}")
        }
        val codec = MediaVideoCodec.fromPayloadType(packet.payloadType)
        if (codec != null && codec != leg.depacketizer.codec) {
            leg.depacketizer = VideoDepacketizer(codec)
        }
        for (ordered in leg.reorder.push(packet, arrival)) {
            consume(ordered, leg, index, arrival, events, replies)
        }
    }

    /**
     * Bookkeeping for every authentic media packet, before reordering. A packet of a new SSRC
     * starts a new stream; the old one is retired.
     */
    private fun noteAuthentic(packet: RTPPacket, arrival: ComparableTimeMark, leg: Leg) {
        if (leg.mediaSSRC != packet.ssrc) {
            if (leg.mediaSSRC != null) leg.retireStream()
            leg.mediaSSRC = packet.ssrc
            leg.streamStartedAt = arrival
            leg.waitingSince = arrival
            leg.statistics.streamStartedAt = arrival
        }
        leg.statistics.packets += 1
        leg.statistics.bytes += packet.payload.size
        leg.statistics.lastAuthenticPacket = arrival
        leg.lastAuthenticMedia = arrival
        leg.rejectedSinceAuthentic = 0
        leg.sequence.note(packet.sequence)
        leg.statistics.expectedPackets = leg.expectedBefore + leg.sequence.expected
    }

    /** Counts the packets missing before one now in order, as a burst for the rate report. */
    private fun noteOrdered(packet: RTPPacket, leg: Leg) {
        leg.lastOrdered?.let { last ->
            val missing = (packet.sequence.toInt() - last.toInt() - 1) and 0xFFFF
            if (missing in 1 until 0x8000) leg.rate.lost(missing)
        }
        leg.lastOrdered = packet.sequence
    }

    /** The Mac's own reports are authenticated for liveness; only their type and time are read. */
    private fun noteReport(clear: ByteArray, arrival: ComparableTimeMark, leg: Leg) {
        val leading = RTCPMessage.leading(clear)
        if (leading == null) {
            leg.statistics.rejected += 1
            return
        }
        leg.statistics.reportsFromServer += 1
        leg.statistics.lastAuthenticPacket = arrival
        if (leading.type == RTCPMessage.SENDER_REPORT_TYPE) {
            RTCPMessage.senderReportTime(clear)?.let { leg.lastSenderReport = SenderReport(it, arrival) }
            leg.statistics.serverIsSending = true
        } else if (leading.type == RTCPMessage.RECEIVER_REPORT_TYPE) {
            leg.statistics.serverIsSending = false
        }
    }

    /** Feeds one packet, now in sending order, to the leg's picture assembly, and gathers what follows from it. */
    private fun consume(
        packet: RTPPacket,
        leg: Leg,
        index: Int,
        arrival: ComparableTimeMark,
        events: MutableList<MediaStreamEvent>,
        replies: MutableList<ByteArray>,
    ) {
        noteOrdered(packet, leg)
        when (val output = leg.depacketizer.push(packet)) {
            VideoDepacketizer.Output.None -> Unit
            VideoDepacketizer.Output.Loss -> {
                leg.statistics.losses += 1
                events.add(MediaStreamEvent.PictureLoss(index))
                // Asked at once where the Mac will listen; otherwise the timer asks the moment it will.
                leg.restartRequestedAt = null
                if (leg.waitingSince == null) leg.waitingSince = arrival
                if (leg.acceptsRestartRequest(arrival, timing.serverGap)) restartRequest(leg)?.let { replies.add(it) }
            }
            is VideoDepacketizer.Output.Picture -> {
                val unit = output.unit
                leg.statistics.pictures += 1
                if (unit.isKeyframe) leg.statistics.keyframes += 1
                if (unit.isKeyframe || unit.isRefresh) leg.lastRestartPointAt = arrival
                leg.restartRequestedAt = null
                leg.waitingSince = null
                if (acknowledgesOnAssembly) acknowledgement(leg, unit.timestamp)?.let { replies.add(it) }
                events.add(MediaStreamEvent.Picture(index, unit, arrival))
            }
        }
    }

    /**
     * The request that gets pictures flowing again.
     *
     * Where this side has acknowledged pictures and its decoder still holds them, a refresh
     * request brings a small picture predicted from the newest of them. Otherwise only a keyframe
     * will do, and a picture-loss indication asks for one. (With nothing acknowledged a Mac
     * running macOS 27 answers a refresh request with ordinary pictures, never a keyframe.) A Mac
     * discards either request within a second of its last keyframe or refresh picture; see [Timing].
     */
    private fun restartRequest(leg: Leg): ByteArray? {
        val media = leg.mediaSSRC ?: return null
        leg.restartRequestedAt = timeSource.markNow()
        val message = if (leg.depacketizer.acceptsRefresh) {
            RTCPMessage.refreshRequest(leg.ssrc, media, leg.pictureWidth, leg.pictureHeight)
        } else {
            RTCPMessage.pictureLoss(leg.ssrc, media)
        }
        return runCatching { leg.outbound.protectRTCP(message) }.getOrNull()
    }

    /**
     * The once-a-second receiver report. Once media flows it carries a report block: a Mac reads
     * one out of every receiver report whether it is there or not, and takes its round-trip time
     * from the echo of its own sender report in it. On the sound leg a source description follows,
     * as Apple's viewer sends it.
     */
    private fun receiverReport(leg: Leg, now: ComparableTimeMark, withDescription: Boolean): ByteArray {
        val description = if (withDescription) RTCPMessage.sourceDescription(leg.ssrc) else ByteArray(0)
        val media = leg.mediaSSRC
        if (media == null || leg.sequence.expected <= 0) return RTCPMessage.receiverReport(leg.ssrc) + description
        val expected = leg.expectedBefore + leg.sequence.expected
        val received = leg.statistics.packets
        val expectedSince = expected - leg.reportedExpected
        val lostSince = maxOf(0L, expectedSince - (received - leg.reportedReceived))
        leg.reportedExpected = expected
        leg.reportedReceived = received
        var echoed = 0u
        var delay = 0u
        leg.lastSenderReport?.let { last ->
            val seconds = (now - last.arrival).toDouble(DurationUnit.SECONDS)
            echoed = last.time
            delay = (maxOf(0.0, seconds) * 65536).toLong().coerceIn(0L, 0xFFFF_FFFFL).toUInt()
        }
        return RTCPMessage.receiverReport(
            leg.ssrc,
            RTCPMessage.ReceptionReport(
                mediaSSRC = media,
                fractionLost = if (expectedSince > 0) (lostSince * 256 / expectedSince).coerceIn(0L, 255L).toInt().toUByte() else 0u,
                cumulativeLost = maxOf(0L, expected - received).coerceAtMost(0xFFFF_FFFFL).toUInt(),
                extendedHighestSequence = leg.sequence.extendedHighest,
                jitter = 0u,
                lastSenderReport = echoed,
                delaySinceLastSenderReport = delay,
            ),
        ) + description
    }

    /**
     * Lets go of packets held for stragglers that never came, so the gap is seen as the loss it
     * is: without this a loss just before a still screen would wait for the screen to change.
     * Runs on the leg's thread, in order with what arrives.
     */
    private fun releaseOverdue(id: LegID) {
        val events = ArrayList<MediaStreamEvent>()
        val replies = ArrayList<ByteArray>()
        val channel = lock.withLock {
            if (state.isStopped) return@withLock null
            val leg = state.leg(id)
            leg.releaseScheduledFor = null
            val now = timeSource.markNow()
            for (packet in leg.reorder.release(now)) {
                when (id) {
                    LegID.Audio -> {
                        noteOrdered(packet, leg)
                        events.add(MediaStreamEvent.Audio(packet.payload, packet.timestamp, now))
                    }
                    is LegID.Video -> consume(packet, leg, id.index, now, events, replies)
                }
            }
            leg.channel
        }
        channel?.let { for (reply in replies) it.send(reply) }
        scheduleRelease(id)
        for (event in events) deliver(event)
    }

    /** Makes sure the leg's thread looks again when what its reorder buffer holds falls due. */
    private fun scheduleRelease(id: LegID) {
        val deadline = lock.withLock {
            if (state.isStopped) return@withLock null
            val leg = state.leg(id)
            val deadline = leg.reorder.deadline ?: return@withLock null
            val scheduled = leg.releaseScheduledFor
            if (scheduled != null && scheduled <= deadline) return@withLock null
            leg.releaseScheduledFor = deadline
            deadline
        } ?: return
        val delay = (deadline - timeSource.markNow()).coerceAtLeast(Duration.ZERO)
        inbox(id).schedule(delay) { releaseOverdue(id) }
    }

    private fun inbox(id: LegID): Inbox = when (id) {
        LegID.Audio -> audioInbox
        is LegID.Video -> videoInboxes[id.index]
    }

    /** Hands an event to the handler; a handler that throws loses its event, not the leg. */
    private fun deliver(event: MediaStreamEvent) {
        try {
            handler(event)
        } catch (error: Exception) {
            mediaLog.log(Level.WARNING, "media event handler failed", error)
        }
    }

    /** Waits until every leg has dealt with what has arrived so far. For tests. */
    internal fun waitUntilIdle() {
        audioInbox.waitUntilIdle()
        for (inbox in videoInboxes) inbox.waitUntilIdle()
    }

    // ---- Reporting ----

    /**
     * Called every 50 ms. Rate reports go out each time; receiver reports once a second; a restart
     * request is repeated every half second until a picture answers it, since the Mac drops
     * requests that come too soon after its last keyframe. Each report goes in a datagram of its own.
     */
    internal fun sendPeriodicReports(tick: Int) {
        val outgoing = ArrayList<Pair<DatagramChannel, ByteArray>>()
        lock.withLock {
            if (state.isStopped) return
            val now = timeSource.markNow()
            if (tick % 20 == 0) {
                runCatching { state.audio.outbound.protectRTCP(receiverReport(state.audio, now, withDescription = true)) }
                    .getOrNull()?.let { outgoing.add(state.audio.channel to it) }
            }
            for (video in state.video) {
                if (tick % 20 == 0) {
                    runCatching { video.outbound.protectRTCP(receiverReport(video, now, withDescription = false)) }
                        .getOrNull()?.let { outgoing.add(video.channel to it) }
                }
                video.rate.report(video.ssrc, now)?.let { report ->
                    runCatching { video.outbound.protectRTCP(report) }.getOrNull()?.let { outgoing.add(video.channel to it) }
                }
                if (video.owesRestartRequest(now, timing)) {
                    restartRequest(video)?.let { outgoing.add(video.channel to it) }
                }
            }
        }
        for ((channel, packet) in outgoing) channel.send(packet)
    }
}

private fun mediaThreads(name: String): ThreadFactory = ThreadFactory { runnable ->
    Thread(runnable, name).apply {
        isDaemon = true
        priority = Thread.MAX_PRIORITY
    }
}

/**
 * Hands datagrams from a socket's receive thread to the thread that processes them, in batches.
 *
 * The socket's handler only appends, so the socket is drained at once however long processing
 * takes; past [CAPACITY] waiting datagrams the newest are dropped, as the socket would drop them.
 */
private class Inbox(name: String) {
    private val queue: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(mediaThreads(name))
    private val lock = Any()
    private var datagrams = ArrayList<Datagram>()
    private var isScheduled = false
    private var overflowedCount = 0
    private var process: ((List<Datagram>) -> Unit)? = null

    companion object {
        /** About 10 MB of picture packets: several keyframes. */
        const val CAPACITY = 8192
    }

    val overflowed: Int get() = synchronized(lock) { overflowedCount }

    fun start(process: (List<Datagram>) -> Unit) {
        synchronized(lock) { this.process = process }
    }

    fun post(datagram: Datagram) {
        val schedule = synchronized(lock) {
            if (datagrams.size >= CAPACITY) {
                overflowedCount += 1
                return
            }
            datagrams.add(datagram)
            val schedule = !isScheduled
            isScheduled = true
            schedule
        }
        if (schedule) {
            try {
                queue.execute { drain() }
            } catch (_: RejectedExecutionException) {
                // Stopped.
            }
        }
    }

    private fun drain() {
        while (true) {
            val (batch, process) = synchronized(lock) {
                val batch = datagrams
                datagrams = ArrayList()
                if (batch.isEmpty()) isScheduled = false
                batch to process
            }
            if (batch.isEmpty()) return
            try {
                process?.invoke(batch)
            } catch (error: Exception) {
                mediaLog.log(Level.WARNING, "media processing failed", error)
            }
        }
    }

    /** Runs [action] on this inbox's thread after [delay], in order with what arrives. */
    fun schedule(delay: Duration, action: () -> Unit) {
        try {
            queue.schedule(action, delay.inWholeNanoseconds, TimeUnit.NANOSECONDS)
        } catch (_: RejectedExecutionException) {
            // Stopped.
        }
    }

    fun waitUntilIdle() {
        try {
            queue.submit {}.get()
        } catch (_: RejectedExecutionException) {
            // Stopped: nothing more runs.
        }
    }

    fun shutDown() {
        queue.shutdown()
    }
}
