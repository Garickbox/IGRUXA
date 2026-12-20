package com.garickbox.igruxa2.remoteplay

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import android.util.Log
import org.webrtc.DataChannel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class RetroAudioCapturer(
    private val projection: MediaProjection,
    private val channelProvider: () -> DataChannel?,
    private val onStatus: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private var record: AudioRecord? = null

    fun start(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onStatus("Звук на ТВ: нужен Android 10+")
            return false
        }
        if (running.getAndSet(true)) return true
        val started = startInternal()
        if (!started) running.set(false)
        return started
    }

    @SuppressLint("MissingPermission")
    private fun startInternal(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val rate = RemotePlayProtocol.SAMPLE_RATE
        val chunkBytes = RemotePlayProtocol.AUDIO_CHUNK_FRAMES * 4
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            onStatus("Звук на ТВ: формат 48 kHz недоступен")
            return false
        }
        val captureCfg = runCatching {
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUid(Process.myUid())
                .build()
        }.getOrElse {
            Log.w(TAG, "AudioPlaybackCapture unavailable", it)
            onStatus("Звук на ТВ: ошибка захвата (${it.javaClass.simpleName})")
            return false
        }
        val audioFmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val ar = runCatching {
            AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(captureCfg)
                .setAudioFormat(audioFmt)
                .setBufferSizeInBytes(maxOf(minBuf * 2, chunkBytes * 4))
                .build()
        }.getOrElse {
            Log.w(TAG, "AudioRecord creation failed", it)
            onStatus("Звук на ТВ: нет разрешения записи")
            return false
        }
        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { ar.release() }
            onStatus("Звук на ТВ: не удалось инициализировать")
            return false
        }
        return runCatching {
            ar.startRecording()
            record = ar
            worker = thread(name = "rp-retro-audio", isDaemon = true) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                readLoop(ar, chunkBytes)
            }
            true
        }.getOrElse {
            Log.w(TAG, "startRecording failed", it)
            runCatching { ar.release() }
            onStatus("Звук на ТВ: ошибка запуска записи")
            false
        }
    }

    private fun readLoop(ar: AudioRecord, chunkBytes: Int) {
        val raw = ByteArray(chunkBytes)
        val pcm = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.LITTLE_ENDIAN)
        var opus: OpusEncoder? = OpusEncoder.create()
        if (opus != null) {
            onStatus("Звук на ТВ: Opus 128 kbps · 48 kHz (FEC)")
        } else {
            onStatus("Звук на ТВ: PCM 48 kHz стерео (захват игры)")
        }
        var seq = 0
        var previous: ByteArray? = null
        try {
            while (running.get()) {
                val read = ar.read(raw, 0, raw.size, AudioRecord.READ_BLOCKING)
                if (read < 0) break
                val usable = read and 3.inv()
                if (usable <= 0) continue
                val frames = usable / 4
                val ch = channelProvider() ?: continue
                if (ch.state() != DataChannel.State.OPEN) continue
                val behind = ch.bufferedAmount() > MAX_BUFFERED_BYTES
                pcm.clear()
                pcm.put(raw, 0, usable)
                pcm.flip()
                val enc = opus
                if (enc == null) {
                    if (!behind) ch.send(DataChannel.Buffer(RemotePlayProtocol.encodeAudio(seq++, pcm, frames), true))
                    continue
                }
                try {
                    enc.encode(pcm, frames) { packet ->
                        // Keep incrementing seq even when skipping so the receiver plays the FEC copy
                        if (!behind) ch.send(DataChannel.Buffer(RemotePlayProtocol.encodeOpus(seq, packet, previous), true))
                        seq++
                        previous = packet
                    }
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Opus encoder failed in retro stream, falling back to PCM", e)
                    runCatching { enc.release() }
                    opus = null
                    previous = null
                    onStatus("Звук на ТВ: PCM 48 kHz стерео (fallback)")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "retro audio loop ended", t)
        } finally {
            runCatching { opus?.release() }
            runCatching { ar.stop() }
            runCatching { ar.release() }
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        val ar = record
        record = null
        runCatching { ar?.stop() }
        worker?.join(250)
        worker = null
    }

    private companion object {
        const val TAG = "RetroAudio"
        const val MAX_BUFFERED_BYTES = 64 * 1024L
    }
}
