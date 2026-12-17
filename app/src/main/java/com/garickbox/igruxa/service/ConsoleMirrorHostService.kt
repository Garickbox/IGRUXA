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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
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
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
import com.garickbox.igruxa.net.H264LowLatencySps
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.garickbox.igruxa.ui.DaisyQuickMenuOverlay
import com.garickbox.igruxa.ui.RetroHostHelper
import com.garickbox.igruxa.ui.ShaderPreset
import com.garickbox.igruxa.ui.TvServerActivity
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.LibretroDroid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

interface MirrorRemoteHostListener {
    fun onRemoteMenuKey(action: Int, keyCode: Int)
    fun onRemoteTogglePauseMenu()
    fun onMirrorDisconnected(reason: String?)
}

data class MirrorHostStatus(
    val running: Boolean = false,
    val connected: Boolean = false,
    val inMenu: Boolean = true,
    val gameLoaded: Boolean = false,
    val gamePaused: Boolean = false,
    val title: String = "",
    val system: ConsoleSystem = ConsoleSystem.NES,
    val hostName: String = "",
    val hostIp: String = "",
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
    val statusText: String = "Ожидание подключения...",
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
        const val EXTRA_INITIAL_BITRATE = "extra_initial_bitrate"
        const val EXTRA_PROJ_CODE = "extra_proj_code"
        const val EXTRA_PROJ_DATA = "extra_proj_data"

        private const val NOTIF_CHANNEL_ID = "igruxa_console_mirror"
        private const val NOTIF_ID = 4591
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val EGL_OPENGL_ES3_BIT = 0x0040
        private const val INITIAL_BITRATE = 1_800_000
        private const val MIN_BITRATE = 600_000
        private const val MAX_BITRATE = 3_200_000

        @Volatile
        var activeHost: ConsoleMirrorHostService? = null
            private set

        @Volatile
        var remoteListener: MirrorRemoteHostListener? = null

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
    @Volatile
    private var dropDeltaUntilKeyframe = false
    private var healthyStreak = 0

    private var repo: RomRepository? = null
    @Volatile
    private var currentRom: RomEntry? = null
    @Volatile
    private var activeSystem: ConsoleSystem = ConsoleSystem.NES
    @Volatile
    private var menuTitle: String = "Выбор игры / приставки"
    @Volatile
    private var showMenuUi: Boolean = true
    @Volatile
    private var gameLoaded: Boolean = false
    @Volatile
    private var gamePaused: Boolean = false
    @Volatile
    private var ps2ConfirmedForCurrentGame: Boolean = false
    private var ps2StepCount: Int = 0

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

    @Volatile
    private var callbackView: GLRetroView? = null
    @Volatile
    private var callbackOwner: LifecycleOwner? = null
    @Volatile
    private var callbackRegistry: LifecycleRegistry? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var activeGlesVersion = 2
    private var lastConfigSent: ByteArray? = null
    private val cleaned = AtomicBoolean(false)
    private val sessionEpoch = AtomicLong(0L)
    private val controlSignal = Object()
    private var initialBitrateTarget = INITIAL_BITRATE
    @Volatile
    private var reverseUdpSocket: DatagramSocket? = null
    private var reverseUdpThread: Thread? = null

    // UDP video (phone -> TV), replaces TCP head-of-line blocking for media
    @Volatile
    private var videoUdpSocket: DatagramSocket? = null
    @Volatile
    private var tvVideoAddr: InetSocketAddress? = null
    private val videoSeqCounter = AtomicInteger(0)
    private val videoUdpQueue = ConcurrentLinkedQueue<VideoUdpFrame>()
    private val videoUdpSignal = Object()
    private var videoUdpThread: Thread? = null

    private data class VideoUdpFrame(val seq: Int, val flags: Int, val ptsUs: Long, val data: ByteArray)

    // Menu mirror quad state (GLThread-owned GL resources + synchronized staging Bitmap)
    private val menuBitmapLock = Any()
    private var stagingMenuBitmap: Bitmap? = null
    private var activeUploadBitmap: Bitmap? = null
    @Volatile
    private var menuFrameDirty = false
    private var menuProgram = 0
    private var menuTextureId = 0
    private var menuPosLoc = -1
    private var menuTexLoc = -1
    private var menuSamplerLoc = -1
    private var menuTexInitialized = false
    private var quadVertBuf: FloatBuffer? = null
    private var quadUvBuf: FloatBuffer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeHost = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMirrorAndDisconnect()
            return START_NOT_STICKY
        }

        val romId = intent?.getStringExtra(EXTRA_ROM_ID).orEmpty()
        hostIp = intent?.getStringExtra(EXTRA_HOST_IP).orEmpty()
        hostPort = intent?.getIntExtra(EXTRA_HOST_PORT, TvProjectionProtocol.TCP_CONTROL_PORT)
            ?: TvProjectionProtocol.TCP_CONTROL_PORT
        hostName = intent?.getStringExtra(EXTRA_HOST_NAME) ?: "Android TV"
        streamW = (intent?.getIntExtra(EXTRA_STREAM_WIDTH, 640) ?: 640).coerceIn(320, 1280)
        streamH = (intent?.getIntExtra(EXTRA_STREAM_HEIGHT, 480) ?: 480).coerceIn(240, 960)
        initialBitrateTarget = (intent?.getIntExtra(EXTRA_INITIAL_BITRATE, INITIAL_BITRATE) ?: INITIAL_BITRATE).coerceIn(MIN_BITRATE, MAX_BITRATE)
        val projCode = intent?.getIntExtra(EXTRA_PROJ_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val projData: Intent? = intent?.getParcelableExtra(EXTRA_PROJ_DATA)

        if (hostIp.isBlank()) {
            _status.value = MirrorHostStatus(
                running = false,
                connected = false,
                errorMessage = "IP телевизора не указан"
            )
            stopSelf()
            return START_NOT_STICKY
        }

        val localRepo = RomRepository(this)
        repo = localRepo
        val found = if (romId.isNotBlank()) {
            localRepo.listRoms().firstOrNull { it.id == romId && it.fileExists() }
        } else {
            null
        }

        val mainPrefs = getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
        shaderPreset = ShaderPreset.fromId(
            mainPrefs.getString("tv_shader_preset_v4", ShaderPreset.XBR2.id),
            ShaderPreset.XBR2
        )
        sixButtonSega = mainPrefs.getBoolean("sega_6btn", true)
        dualShockMode = HardwareControllerConfig.isPs1DualShockEnabled(this)

        currentRom = found
        activeSystem = found?.system ?: ConsoleSystem.NES
        menuTitle = found?.title ?: "Меню IGRUXA · Окно №2"
        showMenuUi = found == null
        gameLoaded = false
        gamePaused = false
        if (streaming.get()) {
            if (found != null) {
                loadGame(found)
            }
            return START_NOT_STICKY
        }
        // Wait briefly if a previous session was still shutting down so we never collide on ports/encoders
        runCatching { glThread?.join(700L) }
        val myEpoch = sessionEpoch.incrementAndGet()
        cleaned.set(false)
        streaming.set(true)
        pendingVideoBytes.set(0)
        pendingAudioPackets.set(0)
        videoSwapDivider = 1
        dropDeltaUntilKeyframe = false
        healthyStreak = 0
        lastConfigSent = null
        startSafeForeground(found, withProjection = false)

        _status.value = MirrorHostStatus(
            running = true,
            connected = false,
            inMenu = showMenuUi,
            gameLoaded = false,
            gamePaused = false,
            title = menuTitle,
            system = activeSystem,
            hostName = hostName,
            hostIp = hostIp,
            sixButtonSega = sixButtonSega,
            dualShockMode = dualShockMode,
            shaderPreset = shaderPreset,
            statusText = "Подключение к $hostName ($hostIp)..."
        )
        acquireLocks()
        launchMirrorEngine(found, projCode, projData, myEpoch)
        return START_NOT_STICKY
    }

    private fun startSafeForeground(rom: RomEntry?, withProjection: Boolean) {
        val openIntent = Intent(this, TvServerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(TvServerActivity.EXTRA_HOST_IP, hostIp)
            putExtra(TvServerActivity.EXTRA_HOST_PORT, hostPort)
            putExtra(TvServerActivity.EXTRA_HOST_NAME, hostName)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentPi = PendingIntent.getActivity(this, 10, openIntent, piFlags)
        val stopIntent = Intent(this, ConsoleMirrorHostService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 11, stopIntent, piFlags)

        val contentLabel = rom?.let { "${it.system.badge}: ${it.title} · Пульт на телефоне" }
            ?: "Меню выбора игр и консолей на ТВ"

        val notif: Notification = NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("IGRUXA · ТВ: $hostName")
            .setContentText(contentLabel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Отключить ТВ", stopPi)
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

    private fun launchMirrorEngine(initialRom: RomEntry?, projCode: Int, projData: Intent?, myEpoch: Long) {
        val bootThread = Thread {
            try {
                if (myEpoch != sessionEpoch.get()) return@Thread
                val wantsAudio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    projCode == Activity.RESULT_OK &&
                    projData != null
                var audioReady = false
                if (wantsAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        startSafeForeground(initialRom, withProjection = true)
                        val mpm = getSystemService(MediaProjectionManager::class.java)
                        mediaProjection = mpm?.getMediaProjection(projCode, projData!!)
                        audioReady = setupAudioCapture()
                    }
                }

                if (!setupVideoEncoderWithFallback()) {
                    error("Не удалось запустить аппаратный H.264 кодек на телефоне")
                }

                val handshakeTitle = initialRom?.title ?: menuTitle
                val handshakeSysId = (initialRom?.system ?: activeSystem).id
                val (sock, inp, out) = TvProjectionProtocol.openMirrorHandshake(
                    hostIp = hostIp,
                    port = hostPort,
                    title = handshakeTitle,
                    systemId = handshakeSysId,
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
                tvVideoAddr = InetSocketAddress(sock.inetAddress, TvProjectionProtocol.UDP_VIDEO_PORT)

                _status.value = _status.value.copy(
                    running = true,
                    connected = true,
                    hasAudio = audioReady,
                    inMenu = showMenuUi || initialRom == null,
                    statusText = if (initialRom == null) {
                        "Подключено к $hostName · Меню на ТВ"
                    } else {
                        "Запуск ${initialRom.title} на $hostName..."
                    }
                )

                startSenderThread(myEpoch)
                startEncoderDrainThread(myEpoch)
                startReverseCommandThread()
                startReverseUdpInputThread()
                startVideoUdpSender(myEpoch)
                if (audioReady) {
                    startAudioStreamThread()
                }
                startUnifiedGlThread(initialRom, audioReady, myEpoch)
            } catch (t: Throwable) {
                if (myEpoch == sessionEpoch.get()) {
                    val errMsg = t.message ?: "Не удалось подключиться к $hostName ($hostIp)"
                    if (streaming.get()) {
                        _status.value = _status.value.copy(
                            running = false,
                            connected = false,
                            errorMessage = errMsg
                        )
                    }
                    remoteListener?.onMirrorDisconnected(errMsg)
                    cleanupResources(myEpoch)
                }
            }
        }
        bootThread.name = "IgruxaMirrorBoot"
        bootThread.start()
    }

    private fun setupVideoEncoderWithFallback(): Boolean {
        val candidates = listOf(streamW to streamH, 512 to 384, 480 to 360).distinct()
        data class EncProfile(val noBFramesAndLowLat: Boolean, val lowLatOnly: Boolean)
        val profiles = listOf(
            EncProfile(noBFramesAndLowLat = true, lowLatOnly = true),
            EncProfile(noBFramesAndLowLat = false, lowLatOnly = true),
            EncProfile(noBFramesAndLowLat = false, lowLatOnly = false)
        )
        for ((w, h) in candidates) {
            for (prof in profiles) {
                var enc: MediaCodec? = null
                try {
                    currentBitrate = initialBitrateTarget.coerceIn(MIN_BITRATE, MAX_BITRATE)
                    // Build 23 encoder profile: default VBR + 3s IDR + KEY_LOW_LATENCY without KEY_LATENCY=1
                    // (KEY_LATENCY=1 forces aggressive single-frame QP spikes on scrolling scenes)
                    val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, currentBitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    runCatching { setInteger(MediaFormat.KEY_PRIORITY, 0) }
                    runCatching { setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0) }
                    // Encoder-only low-latency: desired latency in frames (KEY_LATENCY),
                    // NOT KEY_LOW_LATENCY which is decoder-only.
                    runCatching { setInteger(MediaFormat.KEY_LATENCY, 1) }
                    }
                    enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    val surf = enc.createInputSurface()
                    enc.start()
                    videoEncoder = enc
                    encoderInputSurface = surf
                    streamW = w
                    streamH = h
                    return true
                } catch (_: Throwable) {
                    runCatching { enc?.release() }
                }
            }
        }
        return false
    }

    private fun requestSyncFrame() {
        val enc = videoEncoder ?: return
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            enc.setParameters(params)
        }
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

    private fun isSilentPcm(buf: ByteArray, len: Int): Boolean {
        var i = 0
        while (i + 1 < len) {
            val lo = buf[i].toInt() and 0xFF
            val hi = buf[i + 1].toInt()
            val sample = (hi shl 8) or lo
            if (sample > 140 || sample < -140) return false
            i += 2
        }
        return true
    }

    private fun startAudioStreamThread() {
        val rec = audioRecord ?: return
        audioThread = Thread {
            val adpcmState = ImaAdpcmCodec.EncoderState()
            try {
                rec.startRecording()
                // 20 ms chunks at 44.1kHz stereo 16-bit (3528 bytes) -> ~445 bytes IMA-ADPCM (~50 pkt/s, low Wi-Fi overhead)
                val chunk = ByteArray(3528)
                while (streaming.get()) {
                    val n = rec.read(chunk, 0, chunk.size)
                    val aligned = n and 3.inv()
                    if (aligned > 0) {
                        val inMenuNow = showMenuUi || !gameLoaded || gamePaused
                        if (inMenuNow && isSilentPcm(chunk, aligned)) {
                            continue
                        }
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

    private fun startVideoUdpSender(myEpoch: Long) {
        val thread = Thread {
            var sock: DatagramSocket? = null
            try {
                val addr = tvVideoAddr ?: return@Thread
                sock = DatagramSocket(null).apply { reuseAddress = true }
                val buf = ByteArray(TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE + TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD)
                while (streaming.get() && myEpoch == sessionEpoch.get()) {
                    val frame = videoUdpQueue.poll()
                    if (frame == null) {
                        synchronized(videoUdpSignal) {
                            if (videoUdpQueue.isEmpty() && streaming.get() && myEpoch == sessionEpoch.get()) {
                                videoUdpSignal.wait(200L)
                            }
                        }
                        continue
                    }
                    val total = frame.data.size
                    val fragCount = maxOf(1, (total + TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD - 1) / TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD)
                    for (i in 0 until fragCount) {
                        val off = i * TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD
                        val len = minOf(TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD, total - off)
                        val bb = ByteBuffer.wrap(buf, 0, TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE + len)
                            .order(ByteOrder.LITTLE_ENDIAN)
                        bb.put(TvProjectionProtocol.MAGIC_UDP_VIDEO_0)
                        bb.put(TvProjectionProtocol.MAGIC_UDP_VIDEO_1)
                        bb.putInt(frame.seq)
                        bb.putInt(frame.flags)
                        bb.putLong(frame.ptsUs)
                        bb.putInt(total)
                        bb.putInt(i)
                        bb.putInt(fragCount)
                        frame.data.copyInto(buf, TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE, off, off + len)
                        sock.send(DatagramPacket(buf, TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE + len, addr))
                    }
                    pendingVideoBytes.updateAndGet { (it - frame.data.size).coerceAtLeast(0) }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { sock?.close() }
            }
        }.apply {
            name = "IgruxaMirrorUdpVideo"
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }
        videoUdpThread = thread
    }

    private fun startSenderThread(myEpoch: Long) {
        senderThread = Thread {
            try {
                while (streaming.get() && myEpoch == sessionEpoch.get()) {
                    val pkt = txQueue.poll()
                    if (pkt == null) {
                        synchronized(senderSignal) {
                            if (txQueue.isEmpty() && streaming.get() && myEpoch == sessionEpoch.get()) {
                                senderSignal.wait(200L)
                            }
                        }
                        continue
                    }
                    val t0 = System.currentTimeMillis()
                    val shouldFlush = txQueue.isEmpty() || pkt.type != TvProjectionProtocol.PKT_AUDIO_ADPCM
                    writePacketToStream(pkt, flushNow = shouldFlush)
                    val writeMs = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
                    if (writeMs > maxWriteMsWindow.get()) {
                        maxWriteMsWindow.set(writeMs)
                    }
                    when (pkt.type) {
                        TvProjectionProtocol.PKT_VIDEO_FRAME ->
                            pendingVideoBytes.updateAndGet { (it - pkt.length).coerceAtLeast(0) }
                        TvProjectionProtocol.PKT_AUDIO_ADPCM,
                        TvProjectionProtocol.PKT_AUDIO_PCM ->
                            pendingAudioPackets.updateAndGet { (it - 1).coerceAtLeast(0) }
                    }
                }
            } catch (t: Throwable) {
                if (streaming.get() && myEpoch == sessionEpoch.get()) {
                    val msg = "Соединение с ТВ прервано: ${t.message}"
                    _status.value = _status.value.copy(
                        running = false,
                        connected = false,
                        errorMessage = msg
                    )
                    streaming.set(false)
                    remoteListener?.onMirrorDisconnected(msg)
                }
            }
        }.apply {
            name = "IgruxaMirrorTx"
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    private fun startEncoderDrainThread(myEpoch: Long) {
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
                                val outFrame = if ((info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                                    H264LowLatencySps.patchKeyframeAnnexBIfContainsSps(data)
                                } else {
                                    data
                                }
                                enqueuePacket(
                                    TvProjectionProtocol.PKT_VIDEO_FRAME,
                                    info.flags,
                                    info.presentationTimeUs,
                                    outFrame,
                                    outFrame.size
                                )
                                framesInSec++
                                bytesInSec += outFrame.size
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
                            statusText = "ТВ $hostName · $fps FPS · ${String.format("%.1f", kbps / 1000.0)} Мбит/с · ${rtt} мс"
                        )
                        statStartMs = now
                        framesInSec = 0
                        bytesInSec = 0L
                    }
                }
            } catch (t: Throwable) {
                if (streaming.get() && myEpoch == sessionEpoch.get()) {
                    val msg = "Ошибка видеопотока: ${t.message}"
                    _status.value = _status.value.copy(
                        running = false,
                        connected = false,
                        errorMessage = msg
                    )
                    streaming.set(false)
                    remoteListener?.onMirrorDisconnected(msg)
                }
            }
        }.apply {
            name = "IgruxaMirrorDrain"
            isDaemon = true
            start()
        }
    }

    private fun runAdaptiveController(enc: MediaCodec, nowMs: Long) {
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
        // Build 23 queue discipline: allow normal scrolling/keyframes (30-90 KB) without choking bitrate
        when {
            qBytes > 190_000 || writeMs > 65 || rttMs > 170 || tvDelay > 85 || tvSkip >= 6 -> {
                healthyStreak = 0
                nextBitrate = (currentBitrate * 0.76f).toInt().coerceAtLeast(MIN_BITRATE)
                nextDivider = if (qBytes > 280_000 || rttMs > 240) 3 else 2
            }
            qBytes > 95_000 || writeMs > 38 || rttMs > 110 || tvDelay > 55 || tvSkip >= 3 -> {
                healthyStreak = 0
                nextBitrate = (currentBitrate * 0.88f).toInt().coerceAtLeast(MIN_BITRATE)
                if (nextBitrate <= 800_000 || tvDelay > 70) {
                    nextDivider = 2
                }
            }
            qBytes < 45_000 && writeMs < 24 && rttMs < 85 && tvDelay < 45 && tvSkip == 0 -> {
                healthyStreak++
                if (healthyStreak >= 2) {
                    nextDivider = 1
                }
                val ceiling = maxOf(initialBitrateTarget, MAX_BITRATE)
                if (healthyStreak >= 2 && nextDivider == 1) {
                    nextBitrate = (currentBitrate + 250_000).coerceAtMost(ceiling)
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

    private fun startReverseCommandThread() {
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
                            if (gameLoaded) saveStateSlot(1) {}
                        }
                        TvProjectionProtocol.CMD_LOAD_STATE_1 -> {
                            if (gameLoaded) loadStateSlot(1) {}
                        }
                        TvProjectionProtocol.CMD_RESET_CONSOLE -> {
                            if (gameLoaded) resetConsole()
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
                        TvProjectionProtocol.CMD_REMOTE_KEY -> {
                            val action = inp.readByte().toInt()
                            val keyCode = inp.readInt()
                            val port = inp.readByte().toInt().coerceIn(0, 1)
                            if (showMenuUi || !gameLoaded || gamePaused) {
                                remoteListener?.onRemoteMenuKey(action, keyCode)
                            } else {
                                sendKeyEvent(action, keyCode, port)
                            }
                        }
                        TvProjectionProtocol.CMD_REMOTE_MOTION -> {
                            val port = inp.readByte().toInt().coerceIn(0, 1)
                            val source = inp.readInt()
                            val x = inp.readFloat()
                            val y = inp.readFloat()
                            if (!showMenuUi && gameLoaded && !gamePaused) {
                                sendMotionEvent(source, x, y, port)
                            }
                        }
                        TvProjectionProtocol.CMD_TOGGLE_PAUSE_MENU -> {
                            remoteListener?.onRemoteTogglePauseMenu()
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
        sendStateInfoToTv()
    }

    private fun startReverseUdpInputThread() {
        reverseUdpThread = Thread {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    soTimeout = 400
                    bind(InetSocketAddress(TvProjectionProtocol.UDP_REVERSE_INPUT_PORT))
                }
                reverseUdpSocket = sock
                val buf = ByteArray(64)
                val packet = DatagramPacket(buf, buf.size)
                while (streaming.get()) {
                    try {
                        sock.receive(packet)
                        if (packet.length < 3) continue
                        if (buf[0] != TvProjectionProtocol.REVERSE_UDP_MAGIC_0 ||
                            buf[1] != TvProjectionProtocol.REVERSE_UDP_MAGIC_1
                        ) continue
                        val bb = ByteBuffer.wrap(buf, 2, packet.length - 2)
                        val cmd = bb.get()
                        when (cmd) {
                            TvProjectionProtocol.CMD_REMOTE_KEY -> {
                                if (bb.remaining() < 6) continue
                                val action = bb.get().toInt()
                                val keyCode = bb.getInt()
                                val port = bb.get().toInt().coerceIn(0, 1)
                                if (showMenuUi || !gameLoaded || gamePaused) {
                                    remoteListener?.onRemoteMenuKey(action, keyCode)
                                } else {
                                    sendKeyEvent(action, keyCode, port)
                                }
                            }
                            TvProjectionProtocol.CMD_REMOTE_MOTION -> {
                                if (bb.remaining() < 13) continue
                                val port = bb.get().toInt().coerceIn(0, 1)
                                val source = bb.getInt()
                                val x = bb.getFloat()
                                val y = bb.getFloat()
                                if (!showMenuUi && gameLoaded && !gamePaused) {
                                    sendMotionEvent(source, x, y, port)
                                }
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { sock?.close() }
                if (reverseUdpSocket === sock) reverseUdpSocket = null
            }
        }.apply {
            name = "IgruxaMirrorUdpIn"
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun sendStateInfoToTv() {
        val out = outStream ?: return
        val st = _status.value
        val sys = currentRom?.system ?: activeSystem
        val shortLabel = DaisyQuickMenuOverlay.shortFilterName(shaderPreset, sys)
        runCatching {
            synchronized(sendLock) {
                out.writeByte(TvProjectionProtocol.PKT_STATE_INFO.toInt())
                out.writeUTF(sys.id)
                out.writeUTF(shaderPreset.id)
                out.writeUTF(shortLabel)
                out.writeInt(st.discCount)
                out.writeInt(st.currentDisc)
                out.writeBoolean(st.dualShockMode)
                out.writeBoolean(st.inMenu)
                out.writeInt(4)
                out.writeInt(3)
                out.writeUTF(st.title)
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
        val lowLatCfg = H264LowLatencySps.patchAnnexBConfig(cfg)
        val prev = lastConfigSent
        if (prev != null && prev.contentEquals(lowLatCfg)) return
        lastConfigSent = lowLatCfg
        enqueuePacket(TvProjectionProtocol.PKT_VIDEO_CONFIG, 0, 0L, lowLatCfg, lowLatCfg.size)
    }

    private fun enqueuePacket(type: Byte, flags: Int, ptsUs: Long, data: ByteArray, length: Int) {
        if (!streaming.get()) return
        if (type == TvProjectionProtocol.PKT_AUDIO_ADPCM || type == TvProjectionProtocol.PKT_AUDIO_PCM) {
            if (pendingAudioPackets.get() >= 5) return
            pendingAudioPackets.incrementAndGet()
        } else if (type == TvProjectionProtocol.PKT_VIDEO_FRAME) {
            val isKey = (flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
            if (isKey) {
                dropDeltaUntilKeyframe = false
            } else if (dropDeltaUntilKeyframe) {
                return
            } else if (pendingVideoBytes.get() > 220_000) {
                dropDeltaUntilKeyframe = true
                requestSyncFrame()
                return
            }
            pendingVideoBytes.addAndGet(length)
            videoUdpQueue.offer(VideoUdpFrame(videoSeqCounter.getAndIncrement(), flags, ptsUs, data))
            synchronized(videoUdpSignal) { videoUdpSignal.notify() }
            return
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

    private fun startUnifiedGlThread(initialRom: RomEntry?, hasAudio: Boolean, myEpoch: Long) {
        glThread = Thread({
            try {
                val glesVersion = RetroHostHelper.getGlesVersion(this@ConsoleMirrorHostService)
                initEgl(glesVersion)
                initMenuQuadGl()

                if (initialRom != null) {
                    loadGameOnGlThread(initialRom, hasAudio)
                } else {
                    sendStateInfoToTv()
                    requestSyncFrame()
                }

                val gameFrameNs = 16_683_350L
                val menuFrameNs = 16_683_350L // ~60 FPS snappy menu mirror
                var nextFrameAtNs = System.nanoTime()
                var frameIndex = 0L

                while (streaming.get() && myEpoch == sessionEpoch.get()) {
                    while (true) {
                        val task = controlQueue.poll() ?: break
                        runCatching { task.run() }
                    }
                    val activeView = callbackView
                    val renderingMenu = showMenuUi || !gameLoaded || gamePaused || activeView == null
                    if (renderingMenu) {
                        drawMenuQuadOnGlThread()
                        val ptsNs = System.nanoTime()
                        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
                        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                        menuFrameDirty = false
                        val deadlineNs = ptsNs + menuFrameNs
                        while (streaming.get() && myEpoch == sessionEpoch.get() && System.nanoTime() < deadlineNs && !menuFrameDirty) {
                            while (true) {
                                val task = controlQueue.poll() ?: break
                                runCatching { task.run() }
                            }
                            if (!showMenuUi && gameLoaded && !gamePaused && callbackView != null) break
                            synchronized(controlSignal) {
                                if (controlQueue.isEmpty() && !menuFrameDirty && streaming.get()) {
                                    controlSignal.wait(6L)
                                }
                            }
                        }
                        nextFrameAtNs = System.nanoTime()
                    } else {
                        GLES20.glViewport(0, 0, streamW, streamH)
                        LibretroDroid.step(activeView!!)
                        if (activeSystem == ConsoleSystem.PS2 && !ps2ConfirmedForCurrentGame) {
                            ps2StepCount++
                            if (ps2StepCount >= 12) {
                                ps2ConfirmedForCurrentGame = true
                                RetroHostHelper.markPs2BootSucceeded(this@ConsoleMirrorHostService)
                            }
                        }
                        // Drain any button presses that arrived during core step immediately
                        while (true) {
                            val task = controlQueue.poll() ?: break
                            runCatching { task.run() }
                        }
                        val divider = videoSwapDivider.coerceIn(1, 3)
                        val networkBusy = pendingVideoBytes.get() > 110_000
                        if ((frameIndex % divider == 0L) && !networkBusy) {
                            val ptsNs = System.nanoTime()
                            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
                            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                        }
                        frameIndex++
                        nextFrameAtNs += gameFrameNs
                        val sleepNs = nextFrameAtNs - System.nanoTime()
                        if (sleepNs > 1_000_000L) {
                            val ms = (sleepNs / 1_000_000L).coerceAtMost(18L)
                            synchronized(controlSignal) {
                                if (controlQueue.isEmpty() && streaming.get()) {
                                    controlSignal.wait(ms)
                                }
                            }
                        } else if (sleepNs < -gameFrameNs * 4L) {
                            nextFrameAtNs = System.nanoTime()
                        }
                    }
                }

                while (true) {
                    val task = controlQueue.poll() ?: break
                    runCatching { task.run() }
                }
                unloadActiveGameOnGlThread()
            } catch (t: Throwable) {
                if (streaming.get() && myEpoch == sessionEpoch.get()) {
                    val msg = t.message ?: "Ошибка эмуляции ${activeSystem.badge}"
                    _status.value = _status.value.copy(
                        running = false,
                        connected = false,
                        errorMessage = msg
                    )
                    remoteListener?.onMirrorDisconnected(msg)
                }
            } finally {
                cleanupResources(myEpoch)
            }
        }, "GLThread-IgruxaMirror") // MUST start with "GLThread" for GLRetroView.runOnEmulationThread
        glThread?.priority = Thread.MAX_PRIORITY
        glThread?.start()
    }

    private fun loadGameOnGlThread(rom: RomEntry, hasAudio: Boolean = _status.value.hasAudio) {
        val localRepo = repo ?: return
        unloadActiveGameOnGlThread()
        ps2ConfirmedForCurrentGame = false
        ps2StepCount = 0

        val mainPrefs = getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
        sixButtonSega = mainPrefs.getBoolean("sega_6btn", true)
        dualShockMode = HardwareControllerConfig.isPs1DualShockEnabled(this)

        val data = RetroHostHelper.buildRetroViewData(
            context = this,
            repo = localRepo,
            rom = rom,
            shaderPreset = shaderPreset,
            sixButtonSega = sixButtonSega,
            rumbleEnabled = false
        )

        var createdView: GLRetroView? = null
        var createdOwner: LifecycleOwner? = null
        var createdReg: LifecycleRegistry? = null
        val initLatch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            runCatching {
                lateinit var reg: LifecycleRegistry
                val owner = object : LifecycleOwner {
                    override val lifecycle: Lifecycle get() = reg
                }
                reg = LifecycleRegistry(owner).apply {
                    currentState = Lifecycle.State.CREATED
                }
                createdOwner = owner
                createdReg = reg
                createdView = GLRetroView(this@ConsoleMirrorHostService, data)
            }
            initLatch.countDown()
        }
        initLatch.await(3L, TimeUnit.SECONDS)
        val view = createdView ?: error("Не удалось создать GLRetroView")
        val dummyOwner = createdOwner ?: error("Не удалось создать LifecycleOwner")

        view.onCreate(dummyOwner)
        callbackView = view
        callbackOwner = dummyOwner
        callbackRegistry = createdReg
        currentRom = rom
        activeSystem = rom.system
        menuTitle = rom.title

        try {
            LibretroDroid.loadGameFromPath(rom.filePath)
            data.saveRAMState?.let {
                LibretroDroid.unserializeSRAM(it)
                data.saveRAMState = null
            }
            LibretroDroid.onSurfaceCreated()
            LibretroDroid.onSurfaceChanged(streamW, streamH)

            applyControllerTypeOnGlThread(rom.system)
            LibretroDroid.resume()
        } catch (t: Throwable) {
            unloadActiveGameOnGlThread()
            throw t
        }

        val discs = if (rom.system == ConsoleSystem.PS1) {
            runCatching { LibretroDroid.availableDisks() }.getOrDefault(1).coerceAtLeast(1)
        } else 1
        val curDisc = if (rom.system == ConsoleSystem.PS1) {
            runCatching { LibretroDroid.currentDisk() + 1 }.getOrDefault(1)
        } else 1

        gameLoaded = true
        gamePaused = false
        showMenuUi = false
        videoSwapDivider = 1
        dropDeltaUntilKeyframe = false
        healthyStreak = 0
        val targetBps = initialBitrateTarget.coerceIn(MIN_BITRATE, MAX_BITRATE)
        if (currentBitrate < targetBps) {
            currentBitrate = targetBps
            videoEncoder?.let { enc ->
                runCatching {
                    enc.setParameters(Bundle().apply {
                        putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, targetBps)
                    })
                }
            }
        }
        _status.value = _status.value.copy(
            running = true,
            connected = true,
            inMenu = false,
            gameLoaded = true,
            gamePaused = false,
            title = rom.title,
            system = rom.system,
            hasAudio = hasAudio,
            discCount = discs,
            currentDisc = curDisc,
            sixButtonSega = sixButtonSega,
            dualShockMode = dualShockMode,
            shaderPreset = shaderPreset,
            targetKbps = currentBitrate / 1000,
            statusText = "Трансляция ${rom.title} на $hostName"
        )
        sendStateInfoToTv()
        requestSyncFrame()
        startSafeForeground(rom, withProjection = mediaProjection != null)
    }

    private fun unloadActiveGameOnGlThread() {
        val oldView = callbackView
        if (oldView == null && !gameLoaded) return
        saveSramBlockingOnGlThread()
        runCatching { LibretroDroid.pause() }
        if (oldView != null) {
            // GLRetroView.onDestroy() calls LibretroDroid.destroy() internally; calling both double-frees native state
            runCatching { oldView.onDestroy() }
        } else {
            runCatching { LibretroDroid.destroy() }
        }
        callbackView = null
        callbackOwner = null
        callbackRegistry = null
        currentRom = null
        gameLoaded = false
        gamePaused = false
    }

    private fun initMenuQuadGl() {
        val vSrc = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTex = aTex;
            }
        """.trimIndent()
        val fSrc = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTex);
            }
        """.trimIndent()

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)

        menuProgram = prog
        menuPosLoc = GLES20.glGetAttribLocation(prog, "aPos")
        menuTexLoc = GLES20.glGetAttribLocation(prog, "aTex")
        menuSamplerLoc = GLES20.glGetUniformLocation(prog, "uTex")

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        menuTextureId = texIds[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, menuTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        menuTexInitialized = false

        val verts = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val uvs = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
        quadVertBuf = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(verts)
            position(0)
        }
        quadUvBuf = ByteBuffer.allocateDirect(uvs.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(uvs)
            position(0)
        }
    }

    private fun compileShader(type: Int, src: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, src)
        GLES20.glCompileShader(id)
        return id
    }

    private fun drawMenuQuadOnGlThread() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (activeGlesVersion >= 3) {
            runCatching { GLES30.glBindVertexArray(0) }
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_STENCIL_TEST)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glViewport(0, 0, streamW, streamH)
        GLES20.glClearColor(0.043f, 0.051f, 0.071f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        var needUpload = false
        synchronized(menuBitmapLock) {
            val stg = stagingMenuBitmap
            if (stg != null && !stg.isRecycled && (menuFrameDirty || !menuTexInitialized)) {
                val dst = activeUploadBitmap
                if (dst == null || dst.isRecycled || dst.width != stg.width || dst.height != stg.height) {
                    dst?.recycle()
                    activeUploadBitmap = Bitmap.createBitmap(stg.width, stg.height, Bitmap.Config.ARGB_8888)
                }
                activeUploadBitmap?.let { uploadBmp ->
                    Canvas(uploadBmp).drawBitmap(stg, 0f, 0f, null)
                    needUpload = true
                }
            }
        }

        val uploadBmp = activeUploadBitmap
        if (uploadBmp == null || uploadBmp.isRecycled) return

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, menuTextureId)
        if (needUpload) {
            if (!menuTexInitialized) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, uploadBmp, 0)
                menuTexInitialized = true
            } else {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, uploadBmp)
            }
        }
        if (!menuTexInitialized) return

        GLES20.glUseProgram(menuProgram)
        val vb = quadVertBuf ?: return
        val ub = quadUvBuf ?: return
        vb.position(0)
        ub.position(0)
        GLES20.glEnableVertexAttribArray(menuPosLoc)
        GLES20.glVertexAttribPointer(menuPosLoc, 2, GLES20.GL_FLOAT, false, 0, vb)
        GLES20.glEnableVertexAttribArray(menuTexLoc)
        GLES20.glVertexAttribPointer(menuTexLoc, 2, GLES20.GL_FLOAT, false, 0, ub)
        GLES20.glUniform1i(menuSamplerLoc, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(menuPosLoc)
        GLES20.glDisableVertexAttribArray(menuTexLoc)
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
            ConsoleSystem.PS2 -> {
                // PCSX2 libretro only accepts device ID 1 (DualShock 2) for gamepads; ID 5 unplugs the port.
                LibretroDroid.setControllerType(0, 1)
                LibretroDroid.setControllerType(1, 1)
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
        var chosenGles = 2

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
                        chosenGles = gles
                        break
                    }
                }
            }
            if (chosenCtx != EGL14.EGL_NO_CONTEXT) break
        }
        if (chosenConfig == null || chosenCtx == EGL14.EGL_NO_CONTEXT) error("Не удалось создать EGL контекст")

        activeGlesVersion = chosenGles
        eglContext = chosenCtx
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, chosenConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) error("eglCreateWindowSurface failed")
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) error("eglMakeCurrent failed")
        runCatching { EGL14.eglSwapInterval(eglDisplay, 0) }
    }

    private fun saveSramBlockingOnGlThread() {
        val r = repo ?: return
        val rom = currentRom ?: return
        if (!gameLoaded || rom.system == ConsoleSystem.PS2) return
        runCatching {
            val bytes = LibretroDroid.serializeSRAM()
            if (bytes.isNotEmpty()) {
                r.getSramFile(rom.id).writeBytes(bytes)
            }
        }
    }

    fun submitMenuFrame(bmp: Bitmap) {
        if (!streaming.get() || bmp.isRecycled) return
        synchronized(menuBitmapLock) {
            var stg = stagingMenuBitmap
            if (stg == null || stg.isRecycled || stg.width != streamW || stg.height != streamH) {
                stg?.recycle()
                stg = Bitmap.createBitmap(streamW, streamH, Bitmap.Config.ARGB_8888)
                stagingMenuBitmap = stg
            }
            val c = Canvas(stg)
            if (bmp.width == streamW && bmp.height == streamH) {
                c.drawBitmap(bmp, 0f, 0f, null)
            } else {
                c.drawBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), Rect(0, 0, streamW, streamH), null)
            }
            menuFrameDirty = true
        }
        synchronized(controlSignal) { controlSignal.notifyAll() }
    }

    fun updateMenuContext(system: ConsoleSystem, title: String, inMenu: Boolean) {
        val changedMode = (showMenuUi != inMenu) || (activeSystem != system)
        activeSystem = system
        menuTitle = title
        showMenuUi = inMenu
        _status.value = _status.value.copy(
            system = currentRom?.system ?: system,
            title = if (gameLoaded && !inMenu) (currentRom?.title ?: title) else title,
            inMenu = inMenu || !gameLoaded || gamePaused
        )
        sendStateInfoToTv()
        if (changedMode) {
            requestSyncFrame()
        }
    }

    fun loadGame(rom: RomEntry) {
        if (!streaming.get()) return
        controlQueue.offer(Runnable {
            runCatching {
                loadGameOnGlThread(rom, _status.value.hasAudio)
            }.onFailure { err ->
                showMenuUi = true
                _status.value = _status.value.copy(
                    inMenu = true,
                    gameLoaded = false,
                    errorMessage = "Ошибка запуска ${rom.title}: ${err.message}"
                )
                sendStateInfoToTv()
            }
        })
    }

    fun setGamePaused(paused: Boolean) {
        if (!gameLoaded) return
        gamePaused = paused
        showMenuUi = paused
        controlQueue.offer(Runnable {
            runCatching {
                if (paused) {
                    saveSramBlockingOnGlThread()
                    LibretroDroid.pause()
                } else {
                    LibretroDroid.resume()
                }
            }
            requestSyncFrame()
        })
        _status.value = _status.value.copy(
            gamePaused = paused,
            inMenu = paused
        )
        sendStateInfoToTv()
    }

    fun returnToMenuShell() {
        showMenuUi = true
        controlQueue.offer(Runnable {
            unloadActiveGameOnGlThread()
            _status.value = _status.value.copy(
                inMenu = true,
                gameLoaded = false,
                gamePaused = false,
                title = menuTitle,
                discCount = 1,
                currentDisc = 1,
                statusText = "Подключено к $hostName · Меню на ТВ"
            )
            sendStateInfoToTv()
            requestSyncFrame()
            startSafeForeground(null, withProjection = mediaProjection != null)
        })
    }

    fun sendKeyEvent(action: Int, keyCode: Int, port: Int = 0) {
        if (!gameLoaded || gamePaused || showMenuUi) return
        controlQueue.offer(Runnable { LibretroDroid.onKeyEvent(port, action, keyCode) })
        synchronized(controlSignal) { controlSignal.notify() }
    }

    fun sendMotionEvent(source: Int, xAxis: Float, yAxis: Float, port: Int = 0) {
        if (!gameLoaded || gamePaused || showMenuUi) return
        controlQueue.offer(Runnable { LibretroDroid.onMotionEvent(port, source, xAxis, yAxis) })
        synchronized(controlSignal) { controlSignal.notify() }
    }

    fun toggleDualShockMode(): Boolean {
        dualShockMode = !dualShockMode
        HardwareControllerConfig.setPs1DualShockEnabled(this, dualShockMode)
        val sys = currentRom?.system
        if (gameLoaded && (sys == ConsoleSystem.PS1 || sys == ConsoleSystem.PS2)) {
            controlQueue.offer(Runnable {
                applyControllerTypeOnGlThread(sys)
                if (sys == ConsoleSystem.PS2) {
                    RetroHostHelper.applyPs2AnalogMode(callbackView, dualShockMode)
                }
            })
        }
        _status.value = _status.value.copy(dualShockMode = dualShockMode)
        sendStateInfoToTv()
        return dualShockMode
    }

    fun applyPs2RuntimeOptions(speedMode: String, filter: String, resScale: String) {
        if (!gameLoaded || currentRom?.system != ConsoleSystem.PS2) return
        controlQueue.offer(Runnable {
            RetroHostHelper.applyPs2RuntimeOptions(this, callbackView, speedMode, filter, resScale)
        })
    }

    fun reloadCurrentGame() {
        val rom = currentRom ?: return
        if (!streaming.get()) return
        loadGame(rom)
    }

    fun toggleSegaButtons(): Boolean {
        sixButtonSega = !sixButtonSega
        getSharedPreferences("igruxa_prefs", MODE_PRIVATE).edit().putBoolean("sega_6btn", sixButtonSega).apply()
        if (gameLoaded) {
            controlQueue.offer(Runnable { applyControllerTypeOnGlThread(ConsoleSystem.SEGA_MD) })
        }
        _status.value = _status.value.copy(sixButtonSega = sixButtonSega)
        return sixButtonSega
    }

    fun applyShaderPreset(preset: ShaderPreset) {
        shaderPreset = preset
        getSharedPreferences("igruxa_prefs", MODE_PRIVATE).edit()
            .putString("tv_shader_preset_v4", preset.id).apply()
        val sys = currentRom?.system ?: activeSystem
        if (gameLoaded) {
            controlQueue.offer(Runnable {
                callbackView?.let { RetroHostHelper.applyShaderPreset(it, preset, sys) }
            })
        }
        _status.value = _status.value.copy(shaderPreset = preset)
        sendStateInfoToTv()
    }

    fun changeDisk(indexZeroBased: Int) {
        if (!gameLoaded) return
        controlQueue.offer(Runnable {
            LibretroDroid.changeDisk(indexZeroBased)
            val cur = runCatching { LibretroDroid.currentDisk() + 1 }.getOrDefault(indexZeroBased + 1)
            _status.value = _status.value.copy(currentDisc = cur)
            sendStateInfoToTv()
        })
    }

    fun resetConsole() {
        if (!gameLoaded) return
        controlQueue.offer(Runnable {
            LibretroDroid.reset()
            requestSyncFrame()
        })
    }

    fun saveStateSlot(slot: Int, onDone: (Boolean) -> Unit) {
        val r = repo ?: return onDone(false)
        val rom = currentRom ?: return onDone(false)
        if (!gameLoaded) return onDone(false)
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
        if (!gameLoaded) return onDone(false)
        val file = r.getStateFile(rom.id, slot)
        if (!file.exists()) return onDone(false)
        controlQueue.offer(Runnable {
            val ok = runCatching { LibretroDroid.unserializeState(file.readBytes()) }.getOrDefault(false)
            if (ok) requestSyncFrame()
            onDone(ok)
        })
    }

    fun saveSramNow() {
        controlQueue.offer(Runnable { saveSramBlockingOnGlThread() })
    }

    fun stopMirrorAndDisconnect() {
        val epoch = sessionEpoch.get()
        if (!streaming.getAndSet(false)) {
            cleanupResources(epoch)
            return
        }
        synchronized(controlSignal) { controlSignal.notifyAll() }
        val latch = CountDownLatch(1)
        controlQueue.offer(Runnable {
            saveSramBlockingOnGlThread()
            latch.countDown()
        })
        Thread {
            runCatching { latch.await(600L, TimeUnit.MILLISECONDS) }
            runCatching { glThread?.join(900L) }
            cleanupResources(epoch)
            if (epoch == sessionEpoch.get()) {
                remoteListener?.onMirrorDisconnected(null)
            }
        }.start()
    }

    fun stopMirrorAndExit() {
        stopMirrorAndDisconnect()
    }

    private fun cleanupResources(expectedEpoch: Long = sessionEpoch.get()) {
        if (expectedEpoch != sessionEpoch.get()) return
        if (!cleaned.compareAndSet(false, true)) return
        runCatching { reverseUdpSocket?.close() }
        reverseUdpSocket = null
        streaming.set(false)
        gameLoaded = false
        gamePaused = false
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
        synchronized(menuBitmapLock) {
            stagingMenuBitmap?.recycle()
            stagingMenuBitmap = null
            activeUploadBitmap?.recycle()
            activeUploadBitmap = null
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (menuProgram != 0) runCatching { GLES20.glDeleteProgram(menuProgram) }
            if (menuTextureId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(menuTextureId), 0) }
            menuProgram = 0
            menuTextureId = 0
            menuTexInitialized = false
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
        _status.value = _status.value.copy(
            running = false,
            connected = false,
            gameLoaded = false,
            gamePaused = false
        )
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        activeHost = null
        cleanupResources(sessionEpoch.get())
        super.onDestroy()
    }
}
