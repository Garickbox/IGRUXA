package com.garickbox.igruxa.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.core.Ps1Buttons
import com.garickbox.igruxa.net.ImaAdpcmCodec
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.garickbox.igruxa.ui.DaisyQuickMenuOverlay
import com.garickbox.igruxa.ui.RetroHostHelper
import com.garickbox.igruxa.ui.ShaderPreset
import com.garickbox.igruxa.ui.TvMirrorControllerActivity
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.LibretroDroid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.system.exitProcess

data class MirrorHostStatus(
    val running: Boolean = false,
    val title: String = "",
    val system: ConsoleSystem = ConsoleSystem.NES,
    val hostName: String = "",
    val fps: Int = 0,
    val kbps: Int = 0,
    val rttMs: Int = 0,
    val targetKbps: Int = 1800,
    val hasAudio: Boolean = false,
    val discCount: Int = 1,
    val currentDisc: Int = 1,
    val sixButtonSega: Boolean = true,
    val dualShockMode: Boolean = true,
    val shaderPreset: ShaderPreset = ShaderPreset.XBR2,
    val statusText: String = "Ожидание запуска...",
    val errorMessage: String? = null
)

class ConsoleMirrorHostService : Service() {

    companion object {
        const val ACTION_START = "com.garickbox.igruxa.MIRROR_START"
        const val ACTION_STOP = "com.garickbox.igruxa.MIRROR_STOP"
        const val EXTRA_ROM_ID = "extra_rom_id"
        const val EXTRA_HOST_IP = "extra_host_ip"
        const val EXTRA_HOST_PORT = "extra_host_port"
        const val EXTRA_HOST_NAME = "extra_host_name"
        const val EXTRA_STREAM_WIDTH = "extra_stream_w"
        const val EXTRA_STREAM_HEIGHT = "extra_stream_h"
        const val EXTRA_PROJ_CODE = "extra_proj_code"
        const val EXTRA_PROJ_DATA = "extra_proj_data"

        private const val NOTIF_CHANNEL_ID = "igruxa_console_mirror"
        private const val NOTIF_ID = 4591
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val EGL_OPENGL_ES3_BIT = 0x0040
        private const val INITIAL_BITRATE = 1_800_000
        private const val MIN_BITRATE = 550_000
        private const val MAX_BITRATE = 3_200_000

        @Volatile
        var activeHost: ConsoleMirrorHostService? = null
            private set

        private val _status = MutableStateFlow(MirrorHostStatus())
        val status: StateFlow<MirrorHostStatus> = _status

        fun isCurrentlyRunning(): Boolean = activeHost?.streaming?.get() == true
    }

    private class OutboundPacket(
        val type: Byte,
        val flags: Int,
        val ptsUs: Long,
        val data: ByteArray,
        val length: Int
    )

    private val streaming = AtomicBoolean(false)
    private val controlQueue = ConcurrentLinkedQueue<Runnable>()
    private val sendLock = Any()

    // Non-blocking TX queue + live adaptive bitrate / frame pacing telemetry
    private val txQueue = ConcurrentLinkedQueue<OutboundPacket>()
    private val senderSignal = Object()
    private val pendingVideoBytes = AtomicInteger(0)
    private val pendingAudioPackets = AtomicInteger(0)
    private val maxWriteMsWindow = AtomicInteger(0)
    private val pingSeqCounter = AtomicInteger(0)
    private val lastPingSentSeq = AtomicInteger(0)
    private val lastPingSentMs = AtomicLong(0L)
    private val lastRttMs = AtomicInteger(0)
    private val lastTvDelayMs = AtomicInteger(0)
    private val lastTvSkipped = AtomicInteger(0)

    @Volatile
    private var currentBitrate = INITIAL_BITRATE
    @Volatile
    private var videoSwapDivider = 1
    private var healthyStreak = 0

    private var repo: RomRepository? = null
    private var currentRom: RomEntry? = null
    private var hostIp = ""
    private var hostPort = TvProjectionProtocol.TCP_CONTROL_PORT
    private var hostName = "Android TV"
    private var streamW = 640
    private var streamH = 480
    private var shaderPreset = ShaderPreset.XBR2
    private var sixButtonSega = true
    private var dualShockMode = true

    private var socket: Socket? = null
    private var inStream: DataInputStream? = null
    private var outStream: DataOutputStream? = null
    private var videoEncoder: MediaCodec? = null
    private var encoderInputSurface: Surface? = null
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var glThread: Thread? = null
    private var drainThread: Thread? = null
    private var senderThread: Thread? = null
    private var audioThread: Thread? = null
    private var commandThread: Thread? = null
    private var callbackView: GLRetroView? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var lastConfigSent: ByteArray? = null
    private val cleaned = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeHost = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMirrorAndExit()
            return START_NOT_STICKY
        }

        val romId = intent?.getStringExtra(EXTRA_ROM_ID).orEmpty()
        hostIp = intent?.getStringExtra(EXTRA_HOST_IP).orEmpty()
        hostPort = intent?.getIntExtra(EXTRA_HOST_PORT, TvProjectionProtocol.TCP_CONTROL_PORT)
            ?: TvProjectionProtocol.TCP_CONTROL_PORT
        hostName = intent?.getStringExtra(EXTRA_HOST_NAME) ?: "Android TV"
        streamW = (intent?.getIntExtra(EXTRA_STREAM_WIDTH, 640) ?: 640).coerceIn(480, 1280)
        streamH = (intent?.getIntExtra(EXTRA_STREAM_HEIGHT, 480) ?: 480).coerceIn(360, 960)
        val projCode = intent?.getIntExtra(EXTRA_PROJ_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val projData: Intent? = intent?.getParcelableExtra(EXTRA_PROJ_DATA)

        val localRepo = RomRepository(this)
        repo = localRepo
        val found = localRepo.listRoms().firstOrNull { it.id == romId }
        if (found == null || !found.fileExists() || hostIp.isBlank()) {
            _status.value = MirrorHostStatus(running = false, errorMessage = "Игра или IP телевизора не найдены")
            stopSelf()
            return START_NOT_STICKY
        }

        val mainPrefs = getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
        shaderPreset = ShaderPreset.fromId(
            mainPrefs.getString("tv_shader_preset_v4", ShaderPreset.XBR2.id),
            ShaderPreset.XBR2
        )
        sixButtonSega = mainPrefs.getBoolean("sega_6btn", true)
        dualShockMode = HardwareControllerConfig.isPs1DualShockEnabled(this)

        currentRom = found
        startSafeForeground(found, withProjection = false)
        if (streaming.getAndSet(true)) {
            return START_NOT_STICKY
        }

        _status.value = MirrorHostStatus(
            running = true,
            title = found.title,
            system = found.system,
            hostName = hostName,
            sixButtonSega = sixButtonSega,
            dualShockMode = dualShockMode,
            shaderPreset = shaderPreset,
            statusText = "Подключение к $hostName ($hostIp)..."
        )
        acquireLocks()
        launchMirrorEngine(found, projCode, projData)
        return START_NOT_STICKY
    }

    private fun startSafeForeground(rom: RomEntry, withProjection: Boolean) {
        val openIntent = Intent(this, TvMirrorControllerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(TvMirrorControllerActivity.EXTRA_ROM_ID, rom.id)
            putExtra(TvMirrorControllerActivity.EXTRA_HOST_IP, hostIp)
            putExtra(TvMirrorControllerActivity.EXTRA_HOST_NAME, hostName)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentPi = PendingIntent.getActivity(this, 10, openIntent, piFlags)
        val stopIntent = Intent(this, ConsoleMirrorHostService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 11, stopIntent, piFlags)

        val notif: Notification = NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("IGRUXA · Стрим на $hostName")
            .setContentText("${rom.system.badge}: ${rom.title} · Геймпад на телефоне")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Остановить", stopPi)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (withProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(NOTIF_CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    NOTIF_CHANNEL_ID,
                    "Трансляция IGRUXA на ТВ",
                    NotificationManager.IMPORTANCE_LOW
                )
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IGRUXA:MirrorWake")?.apply {
                setReferenceCounted(false)
                acquire(6L * 60L * 60L * 1000L)
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "IGRUXA:MirrorWifi")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun launchMirrorEngine(rom: RomEntry, projCode: Int, projData: Intent?) {
        val bootThread = Thread {
            try {
                val wantsAudio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    projCode == Activity.RESULT_OK &&
                    projData != null
                var audioReady = false
                if (wantsAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        startSafeForeground(rom, withProjection = true)
                        val mpm = getSystemService(MediaProjectionManager::class.java)
                        mediaProjection = mpm?.getMediaProjection(projCode, projData!!)
                        audioReady = setupAudioCapture()
                    }
                }

                if (!setupVideoEncoderWithFallback()) {
                    error("Не удалось запустить аппаратный H.264 кодек на телефоне")
                }

                val (sock, inp, out) = TvProjectionProtocol.openMirrorHandshake(
                    hostIp = hostIp,
                    port = hostPort,
                    title = rom.title,
                    systemId = rom.system.id,
                    width = streamW,
                    height = streamH,
                    fps = 60,
                    hasAudio = audioReady,
                    sampleRate = 44100,
                    channels = 1
                )
                socket = sock
                inStream = inp
                outStream = out

                startSenderThread()
                startEncoderDrainThread()
                startReverseCommandThread(rom)
                if (audioReady) {
                    startAudioStreamThread()
                }
                startEmulationGlThread(rom, audioReady)
            } catch (t: Throwable) {
                if (streaming.get()) {
                    _status.value = _status.value.copy(
                        running = false,
                        errorMessage = t.message ?: "Не удалось подключиться к $hostName ($hostIp)"
                    )
                }
                cleanupResources()
            }
        }
        bootThread.name = "IgruxaMirrorBoot"
        bootThread.start()
    }

    private fun setupVideoEncoderWithFallback(): Boolean {
        val candidates = listOf(streamW to streamH, 512 to 384)
        for ((w, h) in candidates) {
            for (useLowLatency in listOf(true, false)) {
                try {
                    currentBitrate = INITIAL_BITRATE
                    val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, currentBitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 3)
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        if (useLowLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                        }
                    }
                    val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    val surf = enc.createInputSurface()
                    enc.start()
                    videoEncoder = enc
                    encoderInputSurface = surf
                    streamW = w
                    streamH = h
                    return true
                } catch (_: Throwable) {
                }
            }
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioCapture(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val proj = mediaProjection ?: return false
        return runCatching {
            val config = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .addMatchingUid(android.os.Process.myUid())
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(44100)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(3528)
            val rec = AudioRecord.Builder()
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                false
            } else {
                audioRecord = rec
                true
            }
        }.getOrDefault(false)
    }

    private fun startAudioStreamThread() {
        val rec = audioRecord ?: return
        audioThread = Thread {
            val adpcmState = ImaAdpcmCodec.EncoderState()
            try {
                rec.startRecording()
                // 20 ms chunks at 44.1kHz stereo 16-bit (3528 bytes) -> ~445 bytes IMA-ADPCM (~178 kbps)
                val chunk = ByteArray(3528)
                while (streaming.get()) {
                    val n = rec.read(chunk, 0, chunk.size)
                    val aligned = n and 3.inv()
                    if (aligned > 0) {
                        val encoded = ImaAdpcmCodec.encodeStereoPcmToMonoAdpcm(chunk, aligned, adpcmState)
                        if (encoded.isNotEmpty()) {
                            enqueuePacket(TvProjectionProtocol.PKT_AUDIO_ADPCM, 0, 0L, encoded, encoded.size)
                        }
                    } else if (n < 0) {
                        break
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply {
            name = "IgruxaMirrorAudio"
            isDaemon = true
            start()
        }
    }

    private fun startSenderThread() {
        senderThread = Thread {
            try {
                while (streaming.get()) {
                    val pkt = txQueue.poll()
                    if (pkt == null) {
                        synchronized(senderSignal) {
                            if (txQueue.isEmpty() && streaming.get()) {
                                senderSignal.wait(250L)
                            }
                        }
                        continue
                    }
                    val t0 = System.currentTimeMillis()
                    writePacketToStream(pkt, flushNow = txQueue.isEmpty() || pkt.type != TvProjectionProtocol.PKT_AUDIO_ADPCM)
                    val writeMs = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
                    if (writeMs > maxWriteMsWindow.get()) {
                        maxWriteMsWindow.set(writeMs)
                    }
                    when (pkt.type) {
                        TvProjectionProtocol.PKT_VIDEO_FRAME ->
                            pendingVideoBytes.addAndGet(-pkt.length).coerceAtLeast(0)
                        TvProjectionProtocol.PKT_AUDIO_ADPCM,
                        TvProjectionProtocol.PKT_AUDIO_PCM ->
                            pendingAudioPackets.decrementAndGet().coerceAtLeast(0)
                    }
                }
            } catch (t: Throwable) {
                if (streaming.get()) {
                    _status.value = _status.value.copy(
                        running = false,
                        errorMessage = "Соединение с ТВ прервано: ${t.message}"
                    )
                    streaming.set(false)
                }
            }
        }.apply {
            name = "IgruxaMirrorTx"
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    private fun startEncoderDrainThread() {
        val enc = videoEncoder ?: return
        drainThread = Thread {
            val info = MediaCodec.BufferInfo()
            var statStartMs = System.currentTimeMillis()
            var lastAdaptAtMs = statStartMs
            var framesInSec = 0
            var bytesInSec = 0L
            try {
                while (streaming.get()) {
                    val outIdx = enc.dequeueOutputBuffer(info, 12_000L)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        extractCodecConfig(enc.outputFormat)?.let { cfg ->
                            sendCodecConfigIfChanged(cfg)
                        }
                    } else if (outIdx >= 0) {
                        val buf = enc.getOutputBuffer(outIdx)
                        if (buf != null && info.size > 0) {
                            val data = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            buf.get(data)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                sendCodecConfigIfChanged(data)
                            } else {
                                enqueuePacket(
                                    TvProjectionProtocol.PKT_VIDEO_FRAME,
                                    info.flags,
                                    info.presentationTimeUs,
                                    data,
                                    data.size
                                )
                                framesInSec++
                                bytesInSec += data.size
                            }
                        }
                        enc.releaseOutputBuffer(outIdx, false)
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastAdaptAtMs >= 500L) {
                        lastAdaptAtMs = now
                        runAdaptiveController(enc, now)
                    }
                    if (now - statStartMs >= 1000L) {
                        val elapsed = maxOf(1L, now - statStartMs)
                        val fps = ((framesInSec * 1000L) / elapsed).toInt()
                        val kbps = ((bytesInSec * 8L) / elapsed).toInt()
                        val cur = _status.value
                        val rtt = lastRttMs.get()
                        _status.value = cur.copy(
                            fps = fps,
                            kbps = kbps,
                            rttMs = rtt,
                            targetKbps = currentBitrate / 1000,
                            statusText = "Стрим на $hostName · $fps FPS · ${String.format("%.1f", kbps / 1000.0)} Мбит/с · ${rtt} мс"
                        )
                        statStartMs = now
                        framesInSec = 0
                        bytesInSec = 0L
                    }
                }
            } catch (t: Throwable) {
                if (streaming.get()) {
                    _status.value = _status.value.copy(
                        running = false,
                        errorMessage = "Ошибка видеопотока: ${t.message}"
                    )
                    streaming.set(false)
                }
            }
        }.apply {
            name = "IgruxaMirrorDrain"
            isDaemon = true
            start()
        }
    }

    private fun runAdaptiveController(enc: MediaCodec, nowMs: Long) {
        // Send lightweight RTT/telemetry ping
        val seq = pingSeqCounter.incrementAndGet()
        lastPingSentSeq.set(seq)
        lastPingSentMs.set(nowMs)
        val pingPayload = byteArrayOf(
            ((seq ushr 24) and 0xFF).toByte(),
            ((seq ushr 16) and 0xFF).toByte(),
            ((seq ushr 8) and 0xFF).toByte(),
            (seq and 0xFF).toByte()
        )
        enqueuePacket(TvProjectionProtocol.PKT_PING, 0, 0L, pingPayload, 4)

        val qBytes = pendingVideoBytes.get()
        val writeMs = maxWriteMsWindow.getAndSet(0)
        val rttMs = lastRttMs.get()
        val tvDelay = lastTvDelayMs.get()
        val tvSkip = lastTvSkipped.getAndSet(0)

        var nextBitrate = currentBitrate
        var nextDivider = videoSwapDivider

        when {
            qBytes > 72_000 || writeMs > 45 || rttMs > 110 || tvDelay > 60 || tvSkip >= 4 -> {
                healthyStreak = 0
                nextBitrate = (currentBitrate * 0.72f).toInt().coerceAtLeast(MIN_BITRATE)
                nextDivider = if (qBytes > 130_000 || rttMs > 200) 3 else 2
            }
            qBytes > 28_000 || writeMs > 24 || rttMs > 70 || tvDelay > 36 || tvSkip >= 2 -> {
                healthyStreak = 0
                nextBitrate = (currentBitrate * 0.84f).toInt().coerceAtLeast(MIN_BITRATE)
                if (nextBitrate <= 900_000 || tvDelay > 45) {
                    nextDivider = 2
                }
            }
            qBytes < 12_000 && writeMs < 14 && rttMs < 52 && tvDelay < 25 && tvSkip == 0 -> {
                healthyStreak++
                if (healthyStreak >= 2) {
                    nextDivider = 1
                }
                if (healthyStreak >= 3 && nextDivider == 1) {
                    nextBitrate = (currentBitrate + 200_000).coerceAtMost(MAX_BITRATE)
                }
            }
            else -> {
                healthyStreak = 0
            }
        }

        videoSwapDivider = nextDivider
        if (abs(nextBitrate - currentBitrate) >= 50_000) {
            currentBitrate = nextBitrate
            runCatching {
                val params = Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, nextBitrate)
                }
                enc.setParameters(params)
            }
        }
    }

    private fun startReverseCommandThread(rom: RomEntry) {
        val inp = inStream ?: return
        commandThread = Thread {
            try {
                while (streaming.get()) {
                    val cmd = try {
                        inp.readByte()
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    when (cmd) {
                        TvProjectionProtocol.CMD_CYCLE_SHADER -> {
                            val delta = inp.readByte().toInt()
                            val next = shaderPreset.step(if (delta >= 0) 1 else -1, isTv = true)
                            applyShaderPreset(next)
                        }
                        TvProjectionProtocol.CMD_SAVE_STATE_1 -> {
                            saveStateSlot(1) {}
                        }
                        TvProjectionProtocol.CMD_LOAD_STATE_1 -> {
                            loadStateSlot(1) {}
                        }
                        TvProjectionProtocol.CMD_RESET_CONSOLE -> {
                            resetConsole()
                        }
                        TvProjectionProtocol.CMD_TELEMETRY -> {
                            val seq = inp.readInt()
                            val tvDelay = inp.readShort().toInt().coerceAtLeast(0)
                            val tvSkipped = inp.readShort().toInt().coerceAtLeast(0)
                            if (seq == lastPingSentSeq.get()) {
                                val rtt = (System.currentTimeMillis() - lastPingSentMs.get()).toInt().coerceIn(0, 5000)
                                lastRttMs.set(rtt)
                            }
                            lastTvDelayMs.set(tvDelay)
                            if (tvSkipped > 0) {
                                lastTvSkipped.addAndGet(tvSkipped)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply {
            name = "IgruxaMirrorCmdRx"
            isDaemon = true
            start()
        }
        sendStateInfoToTv(rom)
    }

    private fun sendStateInfoToTv(rom: RomEntry) {
        val out = outStream ?: return
        val st = _status.value
        val shortLabel = DaisyQuickMenuOverlay.shortFilterName(shaderPreset, rom.system)
        runCatching {
            synchronized(sendLock) {
                out.writeByte(TvProjectionProtocol.PKT_STATE_INFO.toInt())
                out.writeUTF(rom.system.id)
                out.writeUTF(shaderPreset.id)
                out.writeUTF(shortLabel)
                out.writeInt(st.discCount)
                out.writeInt(st.currentDisc)
                out.writeBoolean(st.dualShockMode)
                out.flush()
            }
        }
    }

    private fun extractCodecConfig(format: MediaFormat): ByteArray? {
        val csd0 = if (format.containsKey("csd-0")) format.getByteBuffer("csd-0") else null
        val csd1 = if (format.containsKey("csd-1")) format.getByteBuffer("csd-1") else null
        if (csd0 == null && csd1 == null) return null
        val b0 = csd0?.let { copyRemaining(it) } ?: ByteArray(0)
        val b1 = csd1?.let { copyRemaining(it) } ?: ByteArray(0)
        return b0 + b1
    }

    private fun copyRemaining(bb: ByteBuffer): ByteArray {
        val dup = bb.duplicate()
        val arr = ByteArray(dup.remaining())
        dup.get(arr)
        return arr
    }

    private fun sendCodecConfigIfChanged(cfg: ByteArray) {
        if (cfg.isEmpty()) return
        val prev = lastConfigSent
        if (prev != null && prev.contentEquals(cfg)) return
        lastConfigSent = cfg
        enqueuePacket(TvProjectionProtocol.PKT_VIDEO_CONFIG, 0, 0L, cfg, cfg.size)
    }

    private fun enqueuePacket(type: Byte, flags: Int, ptsUs: Long, data: ByteArray, length: Int) {
        if (!streaming.get()) return
        if (type == TvProjectionProtocol.PKT_AUDIO_ADPCM || type == TvProjectionProtocol.PKT_AUDIO_PCM) {
            // Keep audio drift under ~100 ms when Wi-Fi stalls
            if (pendingAudioPackets.get() >= 5) return
            pendingAudioPackets.incrementAndGet()
        } else if (type == TvProjectionProtocol.PKT_VIDEO_FRAME) {
            pendingVideoBytes.addAndGet(length)
        }
        txQueue.offer(OutboundPacket(type, flags, ptsUs, data, length))
        synchronized(senderSignal) {
            senderSignal.notify()
        }
    }

    private fun writePacketToStream(pkt: OutboundPacket, flushNow: Boolean) {
        val out = outStream ?: return
        synchronized(sendLock) {
            out.writeByte(pkt.type.toInt())
            when (pkt.type) {
                TvProjectionProtocol.PKT_VIDEO_CONFIG -> {
                    out.writeInt(pkt.length)
                    out.write(pkt.data, 0, pkt.length)
                }
                TvProjectionProtocol.PKT_VIDEO_FRAME -> {
                    out.writeInt(pkt.flags)
                    out.writeLong(pkt.ptsUs)
                    out.writeInt(pkt.length)
                    out.write(pkt.data, 0, pkt.length)
                }
                TvProjectionProtocol.PKT_AUDIO_PCM,
                TvProjectionProtocol.PKT_AUDIO_ADPCM -> {
                    out.writeInt(pkt.length)
                    out.write(pkt.data, 0, pkt.length)
                }
                TvProjectionProtocol.PKT_PING -> {
                    out.write(pkt.data, 0, pkt.length)
                }
            }
            if (flushNow) {
                out.flush()
            }
        }
    }

    private fun startEmulationGlThread(rom: RomEntry, hasAudio: Boolean) {
        val localRepo = repo ?: return
        glThread = Thread({
            try {
                val glesVersion = RetroHostHelper.getGlesVersion(this@ConsoleMirrorHostService)
                initEgl(glesVersion)
                val data = RetroHostHelper.buildRetroViewData(
                    context = this@ConsoleMirrorHostService,
                    repo = localRepo,
                    rom = rom,
                    shaderPreset = shaderPreset,
                    sixButtonSega = sixButtonSega,
                    rumbleEnabled = false
                )

                var createdView: GLRetroView? = null
                var createdOwner: LifecycleOwner? = null
                val initLatch = CountDownLatch(1)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching {
                        val owner = object : LifecycleOwner {
                            private val reg = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
                            override val lifecycle: Lifecycle get() = reg
                        }
                        createdOwner = owner
                        createdView = GLRetroView(this@ConsoleMirrorHostService, data)
                    }
                    initLatch.countDown()
                }
                initLatch.await(3L, TimeUnit.SECONDS)
                val view = createdView ?: error("Не удалось создать GLRetroView")
                val dummyOwner = createdOwner ?: error("Не удалось создать LifecycleOwner")

                view.onCreate(dummyOwner)
                callbackView = view

                LibretroDroid.loadGameFromPath(rom.filePath)
                data.saveRAMState?.let {
                    LibretroDroid.unserializeSRAM(it)
                    data.saveRAMState = null
                }
                LibretroDroid.onSurfaceCreated()
                LibretroDroid.onSurfaceChanged(streamW, streamH)

                applyControllerTypeOnGlThread(rom.system)
                LibretroDroid.resume()

                val discs = if (rom.system == ConsoleSystem.PS1) {
                    runCatching { LibretroDroid.availableDisks() }.getOrDefault(1).coerceAtLeast(1)
                } else 1
                val curDisc = if (rom.system == ConsoleSystem.PS1) {
                    runCatching { LibretroDroid.currentDisk() + 1 }.getOrDefault(1)
                } else 1

                _status.value = _status.value.copy(
                    running = true,
                    hasAudio = hasAudio,
                    discCount = discs,
                    currentDisc = curDisc,
                    statusText = "Трансляция на $hostName активна"
                )
                sendStateInfoToTv(rom)

                val frameNs = 16_683_350L
                var nextFrameAtNs = System.nanoTime()
                var frameIndex = 0L

                while (streaming.get()) {
                    while (true) {
                        val task = controlQueue.poll() ?: break
                        runCatching { task.run() }
                    }
                    GLES20.glViewport(0, 0, streamW, streamH)
                    LibretroDroid.step(view)

                    val divider = videoSwapDivider.coerceIn(1, 3)
                    val networkBusy = pendingVideoBytes.get() > 110_000
                    if ((frameIndex % divider == 0L) && !networkBusy) {
                        val ptsNs = System.nanoTime()
                        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
                        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                    }
                    frameIndex++

                    nextFrameAtNs += frameNs
                    val sleepNs = nextFrameAtNs - System.nanoTime()
                    if (sleepNs > 1_000_000L) {
                        Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                    } else if (sleepNs < -frameNs * 4L) {
                        nextFrameAtNs = System.nanoTime()
                    }
                }

                while (true) {
                    val task = controlQueue.poll() ?: break
                    runCatching { task.run() }
                }
                saveSramBlockingOnGlThread()
            } catch (t: Throwable) {
                if (streaming.get()) {
                    _status.value = _status.value.copy(
                        running = false,
                        errorMessage = t.message ?: "Ошибка эмуляции ${rom.system.badge}"
                    )
                }
            } finally {
                cleanupResources()
            }
        }, "GLThread-IgruxaMirror") // MUST start with "GLThread" for GLRetroView.runOnEmulationThread
        glThread?.priority = Thread.MAX_PRIORITY
        glThread?.start()
    }

    private fun applyControllerTypeOnGlThread(system: ConsoleSystem) {
        when (system) {
            ConsoleSystem.SEGA_MD -> {
                val t = if (sixButtonSega) PadButtons.RETRO_DEVICE_MDPAD_6B else PadButtons.RETRO_DEVICE_MDPAD_3B
                LibretroDroid.setControllerType(0, t)
                LibretroDroid.setControllerType(1, t)
            }
            ConsoleSystem.PS1 -> {
                val t = if (dualShockMode) Ps1Buttons.RETRO_DEVICE_PS1_DUALSHOCK else Ps1Buttons.RETRO_DEVICE_PS1_DIGITAL
                LibretroDroid.setControllerType(0, t)
                LibretroDroid.setControllerType(1, t)
            }
            ConsoleSystem.NES -> Unit
        }
    }

    private fun initEgl(requestedGles: Int) {
        val surface = encoderInputSurface ?: error("Surface кодека не готов")
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) error("eglGetDisplay failed")
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) error("eglInitialize failed")

        val glesAttempts = if (requestedGles >= 3) listOf(3, 2) else listOf(2)
        var chosenConfig: EGLConfig? = null
        var chosenCtx: EGLContext = EGL14.EGL_NO_CONTEXT

        for (gles in glesAttempts) {
            val renderBit = if (gles >= 3) EGL_OPENGL_ES3_BIT else EGL14.EGL_OPENGL_ES2_BIT
            val attrLists = listOf(
                intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_DEPTH_SIZE, 16,
                    EGL14.EGL_RENDERABLE_TYPE, renderBit,
                    EGL_RECORDABLE_ANDROID, 1,
                    EGL14.EGL_NONE
                ),
                intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_DEPTH_SIZE, 16,
                    EGL14.EGL_RENDERABLE_TYPE, renderBit,
                    EGL14.EGL_NONE
                )
            )
            for (attrs in attrLists) {
                val configs = arrayOfNulls<EGLConfig>(1)
                val numCfg = IntArray(1)
                if (EGL14.eglChooseConfig(eglDisplay, attrs, 0, configs, 0, 1, numCfg, 0) && numCfg[0] > 0) {
                    val cfg = configs[0] ?: continue
                    val ctx = EGL14.eglCreateContext(
                        eglDisplay, cfg, EGL14.EGL_NO_CONTEXT,
                        intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, gles, EGL14.EGL_NONE), 0
                    )
                    if (ctx != EGL14.EGL_NO_CONTEXT) {
                        chosenConfig = cfg
                        chosenCtx = ctx
                        break
                    }
                }
            }
            if (chosenCtx != EGL14.EGL_NO_CONTEXT) break
        }
        if (chosenConfig == null || chosenCtx == EGL14.EGL_NO_CONTEXT) error("Не удалось создать EGL контекст")

        eglContext = chosenCtx
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, chosenConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) error("eglCreateWindowSurface failed")
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) error("eglMakeCurrent failed")
    }

    private fun saveSramBlockingOnGlThread() {
        val r = repo ?: return
        val rom = currentRom ?: return
        runCatching {
            val bytes = LibretroDroid.serializeSRAM()
            if (bytes.isNotEmpty()) {
                r.getSramFile(rom.id).writeBytes(bytes)
            }
        }
    }

    fun sendKeyEvent(action: Int, keyCode: Int, port: Int = 0) {
        controlQueue.offer(Runnable { LibretroDroid.onKeyEvent(port, action, keyCode) })
    }

    fun sendMotionEvent(source: Int, xAxis: Float, yAxis: Float, port: Int = 0) {
        controlQueue.offer(Runnable { LibretroDroid.onMotionEvent(port, source, xAxis, yAxis) })
    }

    fun toggleDualShockMode(): Boolean {
        dualShockMode = !dualShockMode
        HardwareControllerConfig.setPs1DualShockEnabled(this, dualShockMode)
        controlQueue.offer(Runnable { applyControllerTypeOnGlThread(ConsoleSystem.PS1) })
        _status.value = _status.value.copy(dualShockMode = dualShockMode)
        currentRom?.let { sendStateInfoToTv(it) }
        return dualShockMode
    }

    fun toggleSegaButtons(): Boolean {
        sixButtonSega = !sixButtonSega
        getSharedPreferences("igruxa_prefs", MODE_PRIVATE).edit().putBoolean("sega_6btn", sixButtonSega).apply()
        controlQueue.offer(Runnable { applyControllerTypeOnGlThread(ConsoleSystem.SEGA_MD) })
        _status.value = _status.value.copy(sixButtonSega = sixButtonSega)
        return sixButtonSega
    }

    fun applyShaderPreset(preset: ShaderPreset) {
        shaderPreset = preset
        getSharedPreferences("igruxa_prefs", MODE_PRIVATE).edit()
            .putString("tv_shader_preset_v4", preset.id).apply()
        val sys = currentRom?.system ?: ConsoleSystem.NES
        controlQueue.offer(Runnable {
            callbackView?.let { RetroHostHelper.applyShaderPreset(it, preset, sys) }
        })
        _status.value = _status.value.copy(shaderPreset = preset)
        currentRom?.let { sendStateInfoToTv(it) }
    }

    fun changeDisk(indexZeroBased: Int) {
        controlQueue.offer(Runnable {
            LibretroDroid.changeDisk(indexZeroBased)
            val cur = runCatching { LibretroDroid.currentDisk() + 1 }.getOrDefault(indexZeroBased + 1)
            _status.value = _status.value.copy(currentDisc = cur)
            currentRom?.let { sendStateInfoToTv(it) }
        })
    }

    fun resetConsole() {
        controlQueue.offer(Runnable { LibretroDroid.reset() })
    }

    fun saveStateSlot(slot: Int, onDone: (Boolean) -> Unit) {
        val r = repo ?: return onDone(false)
        val rom = currentRom ?: return onDone(false)
        controlQueue.offer(Runnable {
            val ok = runCatching {
                val bytes = LibretroDroid.serializeState()
                if (bytes.isNotEmpty()) {
                    r.getStateFile(rom.id, slot).writeBytes(bytes)
                    saveSramBlockingOnGlThread()
                    true
                } else false
            }.getOrDefault(false)
            onDone(ok)
        })
    }

    fun loadStateSlot(slot: Int, onDone: (Boolean) -> Unit) {
        val r = repo ?: return onDone(false)
        val rom = currentRom ?: return onDone(false)
        val file = r.getStateFile(rom.id, slot)
        if (!file.exists()) return onDone(false)
        controlQueue.offer(Runnable {
            val ok = runCatching { LibretroDroid.unserializeState(file.readBytes()) }.getOrDefault(false)
            onDone(ok)
        })
    }

    fun saveSramNow() {
        controlQueue.offer(Runnable { saveSramBlockingOnGlThread() })
    }

    fun stopMirrorAndExit() {
        if (!streaming.getAndSet(false)) {
            cleanupResources()
            return
        }
        val latch = CountDownLatch(1)
        controlQueue.offer(Runnable {
            saveSramBlockingOnGlThread()
            latch.countDown()
        })
        Thread {
            runCatching { latch.await(600L, TimeUnit.MILLISECONDS) }
            runCatching { glThread?.join(700L) }
            cleanupResources()
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                exitProcess(0)
            }, 150L)
        }.start()
    }

    private fun cleanupResources() {
        if (!cleaned.compareAndSet(false, true)) return
        streaming.set(false)
        txQueue.clear()
        synchronized(senderSignal) {
            senderSignal.notifyAll()
        }
        runCatching {
            synchronized(sendLock) {
                outStream?.writeByte(TvProjectionProtocol.PKT_STOP.toInt())
                outStream?.flush()
            }
        }
        runCatching { socket?.close() }
        socket = null
        inStream = null
        outStream = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { videoEncoder?.stop() }
        runCatching { videoEncoder?.release() }
        videoEncoder = null
        runCatching { encoderInputSurface?.release() }
        encoderInputSurface = null
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching { EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
            if (eglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
            if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            runCatching { EGL14.eglTerminate(eglDisplay) }
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
        _status.value = _status.value.copy(running = false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        activeHost = null
        cleanupResources()
        super.onDestroy()
    }
}
