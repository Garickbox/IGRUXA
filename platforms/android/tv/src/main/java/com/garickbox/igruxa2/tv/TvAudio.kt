package com.garickbox.igruxa2.tv

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class TvAudioOut {
    private val queue = LinkedBlockingDeque<ByteArray>()
    private val queuedBytes = AtomicInteger(0)
    @Volatile private var maxQueuedBytes = MAX_QUEUED_BYTES
    @Volatile private var running = false
    private var worker: Thread? = null
    private var closed = false

    @Synchronized
    fun enqueue(pcm: ByteArray) {
        if (closed) return
        if (!running) {
            running = true
            worker = thread(name = "tv-audio-out", isDaemon = true) { play() }
        }
        queue.offerLast(pcm)
        queuedBytes.addAndGet(pcm.size)
        while (queuedBytes.get() > maxQueuedBytes) {
            val dropped = queue.pollFirst() ?: break
            queuedBytes.addAndGet(-dropped.size)
        }
    }

    fun setBufferMs(ms: Int) { maxQueuedBytes = 48_000 * 4 * ms.coerceIn(40, 350) / 1000 }

    fun stop() {
        synchronized(this) { closed = true }
        running = false
        worker?.join(300)
        worker = null
        queue.clear()
        queuedBytes.set(0)
    }

    private fun play() {
        val minBuf = AudioTrack.getMinBufferSize(
            TvProtocol.SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(TvProtocol.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(minBuf.coerceAtLeast(8_192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return
        try {
            track.play()
            while (running) {
                val chunk = queue.pollFirst()
                if (chunk == null) {
                    Thread.sleep(2)
                    continue
                }
                queuedBytes.addAndGet(-chunk.size)
                track.write(chunk, 0, chunk.size)
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { track.stop(); track.release() }
        }
    }

    companion object {
        private const val MAX_QUEUED_BYTES = 48_000 * 4 / 10 // 100 ms max backlog
    }
}

class TvOpusIn(private val out: TvAudioOut) {
    private var codec: MediaCodec? = null
    private var lastSeq = Int.MIN_VALUE
    private val info = MediaCodec.BufferInfo()

    @Synchronized
    fun offer(pkt: TvProtocol.OpusPacket) {
        if (!opusSupported()) return
        val dec = ensureCodec() ?: return
        if (lastSeq != Int.MIN_VALUE && pkt.seq == lastSeq + 2 && pkt.previous != null) {
            decodeFrame(dec, pkt.previous)
        }
        decodeFrame(dec, pkt.frame)
        lastSeq = pkt.seq
    }

    @Synchronized
    fun stop() {
        codec?.let { runCatching { it.stop(); it.release() } }
        codec = null
        lastSeq = Int.MIN_VALUE
    }

    private fun ensureCodec(): MediaCodec? {
        codec?.let { return it }
        return runCatching {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, TvProtocol.SAMPLE_RATE, 2)
            val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".toByteArray(Charsets.US_ASCII))
                .put(1).put(2).putShort(0).putInt(TvProtocol.SAMPLE_RATE).putShort(0).put(0)
            head.flip()
            fmt.setByteBuffer("csd-0", head)
            fmt.setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(0L).also { it.flip() })
            fmt.setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(80_000_000L).also { it.flip() })
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
                configure(fmt, null, null, 0)
                start()
            }
        }.getOrNull()?.also { codec = it }
    }

    private fun decodeFrame(dec: MediaCodec, frame: ByteArray) {
        runCatching {
            val inIdx = dec.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                dec.getInputBuffer(inIdx)?.apply { clear(); put(frame) }
                dec.queueInputBuffer(inIdx, 0, frame.size, 0L, 0)
            }
            while (true) {
                val outIdx = dec.dequeueOutputBuffer(info, 5_000L)
                if (outIdx < 0) break
                val buf = dec.getOutputBuffer(outIdx)
                if (buf != null && info.size > 0) {
                    val pcm = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(pcm)
                    out.enqueue(pcm)
                }
                dec.releaseOutputBuffer(outIdx, false)
            }
        }
    }

    companion object {
        fun opusSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    }
}
