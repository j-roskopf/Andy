// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) SoundPlayer.kt.
package com.joetr.andy.mobile.data.screen

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Plays macOS High Performance audio: AAC-ELD at 48 kHz, stereo, 480 samples/packet, no SBR.
 */
class SoundPlayer {
    private val thread = HandlerThread("andy-screen-sound", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val handler = Handler(thread.looper)

    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    private val cushion = PlayoutCushion()
    private val info = MediaCodec.BufferInfo()
    private var framesWritten = 0L
    private var framesDropped = 0
    private var expectedTimestamp: UInt? = null
    private var packets = 0L
    private var retryAt = 0L

    @Volatile
    private var isMuted = false

    @Volatile
    private var isClosed = false

    fun play(packet: ByteArray, timestamp: UInt) {
        if (isClosed || isMuted) return
        handler.post { if (!isClosed && !isMuted) take(packet, timestamp) }
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        if (muted) stop()
    }

    fun stop() {
        if (!isClosed) handler.post(::release)
    }

    fun close() {
        if (isClosed) return
        isClosed = true
        handler.post(::release)
        thread.quitSafely()
    }

    private fun take(packet: ByteArray, timestamp: UInt) {
        if (packet.isEmpty() || SystemClock.elapsedRealtime() < retryAt) return
        try {
            val jump = expectedTimestamp?.let { (timestamp - it).toInt() } ?: 0
            if (abs(jump.toLong()) > JUMP_FRAMES) {
                codec?.flush()
                flushTrack()
            }
            expectedTimestamp = timestamp + PACKET_FRAMES.toUInt()
            val codec = codec ?: createCodec().also { codec = it }
            val input = codec.dequeueInputBuffer(WAIT_US)
            if (input >= 0) {
                codec.getInputBuffer(input)!!.apply { clear() }.put(packet)
                codec.queueInputBuffer(input, 0, packet.size, packets++ * PACKET_US, 0)
            }
            var output = codec.dequeueOutputBuffer(info, WAIT_US)
            while (output >= 0 || output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (output >= 0) {
                    if (info.size > 0) {
                        val pcm = codec.getOutputBuffer(output)!!
                        pcm.position(info.offset).limit(info.offset + info.size)
                        write(pcm)
                    }
                    codec.releaseOutputBuffer(output, false)
                }
                output = codec.dequeueOutputBuffer(info, 0)
            }
        } catch (error: Exception) {
            Log.w(TAG, "Audio decode failed; retrying in 1s", error)
            release()
            retryAt = SystemClock.elapsedRealtime() + RETRY_MS
        }
    }

    private fun write(pcm: ByteBuffer) {
        val track = track ?: createTrack().also { track = it }
        val frames = pcm.remaining() / FRAME_BYTES
        val waiting = (framesWritten.toInt() - track.playbackHeadPosition).coerceAtLeast(0)
        val leadIn = when (val decision = cushion.admit(frameTime(waiting), System.nanoTime().nanoseconds)) {
            PlayoutCushion.Decision.Drop -> {
                framesDropped += frames
                if (framesDropped > SAMPLE_RATE) flushTrack()
                return
            }
            is PlayoutCushion.Decision.Play -> decision.leadIn
        }
        framesDropped = 0
        if (leadIn > Duration.ZERO) {
            val silenceBytes = (leadIn / 1.milliseconds * SAMPLE_RATE / 1000).toInt() * FRAME_BYTES
            if (silenceBytes > 0) put(track, ByteBuffer.allocateDirect(silenceBytes))
        }
        put(track, pcm)
    }

    private fun put(track: AudioTrack, pcm: ByteBuffer) {
        val written = track.write(pcm, pcm.remaining(), AudioTrack.WRITE_NON_BLOCKING)
        check(written >= 0) { "AudioTrack.write returned $written" }
        framesWritten += written / FRAME_BYTES
    }

    private fun flushTrack() {
        track?.run {
            pause()
            flush()
            play()
        }
        framesWritten = 0
        framesDropped = 0
        cushion.restart()
    }

    private fun release() {
        runCatching { codec?.release() }
        runCatching { track?.release() }
        codec = null
        track = null
        framesWritten = 0
        framesDropped = 0
        expectedTimestamp = null
        cushion.restart()
    }

    private fun createCodec(): MediaCodec {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(ELD_CONFIG))
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (error: Exception) {
            codec.release()
            throw error
        }
        return codec
    }

    private fun createTrack(): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(BUFFER_FRAMES * FRAME_BYTES)
        .build()
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setStartThresholdInFrames(PACKET_FRAMES)
            }
            play()
        }

    private fun frameTime(frames: Int): Duration = (frames * 1_000_000L / SAMPLE_RATE).microseconds

    private companion object {
        const val TAG = "AndyScreenSound"
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val FRAME_BYTES = 2 * CHANNELS
        const val PACKET_FRAMES = 480
        const val PACKET_US = 10_000L
        const val BUFFER_FRAMES = SAMPLE_RATE / 2
        const val JUMP_FRAMES = SAMPLE_RATE / 4L
        const val WAIT_US = 5_000L
        const val RETRY_MS = 1_000L

        /** AudioSpecificConfig: AAC-ELD (object type 39), 48 kHz, stereo, 480 samples, no SBR. */
        val ELD_CONFIG = byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x50, 0x00)
    }
}
