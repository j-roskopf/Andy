// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) HevcRenderer.kt.
package com.joetr.andy.mobile.data.screen

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.ArrayDeque

/**
 * Decodes macOS High Performance HEVC pictures directly to a [Surface] using Android's
 * hardware [MediaCodec].
 *
 * Input is one Annex B access unit per call (with 4-byte start codes) produced by the
 * RTP depacketizer. Uses the RTP timestamp as `presentationTimeUs` so [onDecoded] can
 * acknowledge decoded frames back to macOS over RTCP, enabling HEVC refresh-frame recovery
 * instead of full IDR stalls.
 */
class HevcRenderer(
    private val onDecoded: (rtpTimestamp: Long) -> Unit,
    private val onFailure: (Exception) -> Unit,
    private val onGaveUp: (Exception) -> Unit,
) {
    private val thread = HandlerThread("andy-hevc-decoder").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var waitingForKeyframe = true
    private val pendingUnits = ArrayDeque<AccessUnit>()
    private val freeInputs = ArrayDeque<Int>()
    private var closed = false
    private var failures = 0

    private class AccessUnit(val bytes: ByteArray, val rtpTimestamp: Long)

    fun setSurface(newSurface: Surface?) {
        val old = synchronized(lock) {
            if (closed || newSurface === surface) return
            surface = newSurface
            waitingForKeyframe = true
            detach()
        }
        dispose(old)
    }

    fun setSize(newWidth: Int, newHeight: Int) {
        val old = synchronized(lock) {
            if (closed || (newWidth == width && newHeight == height)) return
            width = newWidth
            height = newHeight
            waitingForKeyframe = true
            detach()
        }
        dispose(old)
    }

    fun feed(annexB: ByteArray, rtpTimestamp: Long, isKeyframe: Boolean): Boolean {
        var failure: Exception? = null
        var broken: MediaCodec? = null
        val fed = synchronized(lock) {
            if (closed) return false
            if (waitingForKeyframe && !isKeyframe) return false
            if (surface == null || width == 0) return false
            if (codec == null) {
                failure = start()
                if (codec == null) return@synchronized false
            }
            waitingForKeyframe = false
            pendingUnits.addLast(AccessUnit(annexB, rtpTimestamp))
            if (pendingUnits.size > MAX_QUEUED) {
                pendingUnits.clear()
                waitingForKeyframe = true
                return@synchronized false
            }
            failure = drain()
            if (failure != null) {
                broken = detach()
                false
            } else {
                true
            }
        }
        dispose(broken)
        failure?.let(::fail)
        return fed
    }

    private fun fail(error: Exception) {
        val gaveUp = synchronized(lock) {
            failures += 1
            if (failures >= MAX_FAILURES) closed = true
            closed
        }
        if (gaveUp) onGaveUp(error) else onFailure(error)
    }

    fun resetChain() {
        val old = synchronized(lock) {
            waitingForKeyframe = true
            detach()
        }
        dispose(old)
    }

    fun close() {
        val old = synchronized(lock) {
            closed = true
            detach()
        }
        disposeElsewhere(old)
        thread.quitSafely()
    }

    private fun start(): Exception? {
        val target = surface ?: return null
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(width * height, 2 * 1024 * 1024))
        }
        val name = decoderName(format)
            ?: return IllegalStateException("This device has no HEVC decoder for ${width}x$height.")
        var created: MediaCodec? = null
        return try {
            created = MediaCodec.createByCodecName(name)
            created.setCallback(callback, handler)
            created.configure(format, target, null, 0)
            created.start()
            codec = created
            null
        } catch (failure: Exception) {
            created?.let { runCatching { it.release() } }
            failure
        }
    }

    private fun detach(): MediaCodec? {
        val old = codec
        codec = null
        freeInputs.clear()
        pendingUnits.clear()
        return old
    }

    private fun dispose(old: MediaCodec?) {
        old ?: return
        runCatching { old.stop() }
        runCatching { old.release() }
    }

    private fun disposeElsewhere(old: MediaCodec?) {
        old ?: return
        Thread({ dispose(old) }, "andy-hevc-release").start()
    }

    private fun drain(): Exception? {
        val active = codec ?: return null
        try {
            while (freeInputs.isNotEmpty() && pendingUnits.isNotEmpty()) {
                val index = freeInputs.removeFirst()
                val unit = pendingUnits.removeFirst()
                val buffer = active.getInputBuffer(index)
                if (buffer == null || unit.bytes.size > buffer.capacity()) {
                    if (buffer != null) active.queueInputBuffer(index, 0, 0, unit.rtpTimestamp, 0)
                    pendingUnits.clear()
                    waitingForKeyframe = true
                    return null
                }
                buffer.clear()
                buffer.put(unit.bytes)
                active.queueInputBuffer(index, 0, unit.bytes.size, unit.rtpTimestamp, 0)
            }
            return null
        } catch (failure: IllegalStateException) {
            waitingForKeyframe = true
            return failure
        }
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            var broken: MediaCodec? = null
            val failure = synchronized(lock) {
                if (codec !== this@HevcRenderer.codec) return
                freeInputs.addLast(index)
                drain()?.also { broken = detach() }
            }
            disposeElsewhere(broken)
            failure?.let(::fail)
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            synchronized(lock) {
                if (codec !== this@HevcRenderer.codec) return
                runCatching { codec.releaseOutputBuffer(index, true) }
                failures = 0
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                onDecoded(info.presentationTimeUs)
            }
        }

        override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) {
            val broken = synchronized(lock) {
                if (codec !== this@HevcRenderer.codec) return
                waitingForKeyframe = true
                detach()
            }
            disposeElsewhere(broken)
            fail(error)
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit
    }

    companion object {
        private const val MAX_QUEUED = 8
        private const val MAX_FAILURES = 5

        private val hevcDecoders: List<MediaCodecInfo> by lazy {
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                    !info.isEncoder && info.supportedTypes.any {
                        it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
                    }
                }
            }.getOrDefault(emptyList())
        }

        private fun MediaCodecInfo.isHardware(): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                isHardwareAccelerated
            } else {
                !name.startsWith("OMX.google.", ignoreCase = true) &&
                    !name.startsWith("c2.android.", ignoreCase = true)
            }

        fun hasHardwareHevcDecoder(): Boolean = hevcDecoders.any { it.isHardware() }

        fun decoderName(format: MediaFormat): String? {
            val decoders = hevcDecoders.filter { info ->
                runCatching {
                    info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).isFormatSupported(format)
                }.getOrDefault(false)
            }
            return (decoders.firstOrNull { it.isHardware() } ?: decoders.firstOrNull())?.name
        }

        fun supportsSize(width: Int, height: Int): Boolean = hevcDecoders.any { info ->
            info.isHardware() && runCatching {
                val video = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).videoCapabilities
                    ?: return@runCatching false
                video.isSizeSupported(width, height) || video.isSizeSupported(height, width)
            }.getOrDefault(false)
        }
    }
}
