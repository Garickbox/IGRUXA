package com.garickbox.igruxa.ui

import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import com.garickbox.igruxa.net.H264LowLatencySps
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.net.ImaAdpcmCodec
import com.garickbox.igruxa.net.ManagedSocketLoop
import com.garickbox.igruxa.net.MirrorStreamSession
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.net.TvServerHealth
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TreeMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Ultra-lightweight TV Client:
 * - Launches directly into "Мой IP: ..., жду подключения!"
 * - Receives persistent H.264 stream (both Menu Shell AND Active Games) + IMA-ADPCM Audio from Phone
 * - Never drops P-frames after static frames (blocks safely on decoder input slots & measures true decode queue latency)
 * - Unconditionally intercepts PS / Mode button & Select+Start -> sends CMD_TOGGLE_PAUSE_MENU to Phone
 * - Forwards TV remote & paired gamepad controls to Phone during Menu and Gameplay seamlessly
 */
class TvReceiverActivity : AppCompatActivity() {

    companion object {
        private const val PREFS = "igruxa_prefs"
        private const val KEY_TV_ASPECT = "tv_aspect_mode_v1"
        private const val KEY_TV_SHADER = "tv_shader_preset_v4"
    }

    private lateinit var repo: RomRepository
    private lateinit var rootLayout: FrameLayout
    private lateinit var videoContainer: FrameLayout
    private lateinit var mirrorContainer: FrameLayout
    private lateinit var mirrorSurfaceView: SurfaceView
    private lateinit var waitingLayout: LinearLayout
    private lateinit var hudBadge: TextView
    private lateinit var ipInfoText: TextView
    private lateinit var serverHealthText: TextView
    private lateinit var daisyMenu: DaisyQuickMenuOverlay

    private var retroView: GLRetroView? = null
    private var currentRom: RomEntry? = null
    private var shaderPreset = ShaderPreset.XBR2
    private var aspectMode = AspectMode.AUTO
    private var tvRenderScale = TvRenderScale.NATIVE
    private var multicastLock: WifiManager.MulticastLock? = null

    private var discoveryLoop: ManagedSocketLoop? = null
    private var tcpLoop: ManagedSocketLoop? = null
    private var udpLoop: ManagedSocketLoop? = null
    private var nsdRegistration: Closeable? = null

    @Volatile
    private var health = TvServerHealth()
    @Volatile
    private var lastSenderIp: String? = null
    private val remoteMasks = IntArray(2)
    private var menuVisible = false
    private var sramSavedThisPause = false

    // Mirror H.264 state
    private val mirrorActive = AtomicBoolean(false)
    @Volatile
    private var activeMirrorSession: MirrorStreamSession? = null
    @Volatile
    private var activeMirrorThread: Thread? = null
    private val activeSessionId = AtomicLong(0L)
    @Volatile
    private var activeVideoUdpSocket: DatagramSocket? = null
    @Volatile
    private var activeVideoUdpThread: Thread? = null
    @Volatile
    private var reverseUdpSocket: DatagramSocket? = null
    @Volatile
    private var phoneReverseAddr: InetAddress? = null
    @Volatile
    private var surfaceReady = false
    @Volatile
    private var surfaceLatch = CountDownLatch(1)
    @Volatile
    private var mirrorInMenu = true
    @Volatile
    private var mirrorAspectW = 4
    @Volatile
    private var mirrorAspectH = 3
    @Volatile
    private var mirrorSystem = ConsoleSystem.NES
    @Volatile
    private var mirrorFilterLabel = "xBR 2×"
    @Volatile
    private var mirrorTitle = ""

    private var menuHatDirX = 0
    private var menuHatDirY = 0
    private var reverseTxExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideHudRunnable = Runnable {
        if (!daisyMenu.isShowing && mirrorActive.get()) {
            hudBadge.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RomRepository(this)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        shaderPreset = ShaderPreset.fromId(
            prefs.getString(KEY_TV_SHADER, ShaderPreset.XBR2.id),
            ShaderPreset.XBR2
        )
        aspectMode = AspectMode.fromId(prefs.getString(KEY_TV_ASPECT, AspectMode.AUTO.id))
        tvRenderScale = TvRenderScale.fromId(
            prefs.getString("tv_render_scale_v2", TvRenderScale.NATIVE.id),
            TvRenderScale.NATIVE
        )
        mirrorFilterLabel = DaisyQuickMenuOverlay.shortFilterName(shaderPreset, ConsoleSystem.PS1)

        multicastLock = TvProjectionProtocol.acquireMulticastLock(this)
        RetroHostHelper.prepareCutoutFullscreen(this)

        buildUi()
        setContentView(rootLayout)
        RetroHostHelper.enableImmersiveFullscreen(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    daisyMenu.isShowing -> daisyMenu.hide()
                    mirrorActive.get() && mirrorInMenu -> {
                        sendReverseKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0)
                        sendReverseKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0)
                    }
                    mirrorActive.get() -> showMirrorSettingsMenu()
                    currentRom != null -> showTvPauseMenu()
                    else -> finish()
                }
            }
        })

        startNetworkReceivers()
    }

    private fun buildUi() {
        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }

        videoContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateVideoBounds() }
        }
        rootLayout.addView(
            videoContainer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        mirrorContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateMirrorSurfaceBounds() }
        }
        mirrorSurfaceView = SurfaceView(this).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    surfaceReady = true
                    surfaceLatch.countDown()
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    surfaceReady = false
                    surfaceLatch = CountDownLatch(1)
                }
            })
            setOnClickListener {
                if (!mirrorInMenu) toggleDaisyQuickMenu()
            }
        }
        mirrorContainer.addView(
            mirrorSurfaceView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
        rootLayout.addView(
            mirrorContainer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        waitingLayout = buildWaitingScreen()
        rootLayout.addView(
            waitingLayout,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        hudBadge = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            background = UiKit.makeCardDrawable(this@TvReceiverActivity, fillHex = "#AA0B0D12", radiusDp = 6)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 6), UiKit.dp(context, 12), UiKit.dp(context, 6))
            textSize = 11f
            visibility = View.GONE
        }
        rootLayout.addView(
            hudBadge,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = UiKit.dp(this@TvReceiverActivity, 12)
                marginEnd = UiKit.dp(this@TvReceiverActivity, 16)
            }
        )

        daisyMenu = DaisyQuickMenuOverlay(this).apply {
            onCycleFilter = { delta ->
                if (mirrorActive.get()) {
                    sendReverseCommand(TvProjectionProtocol.CMD_CYCLE_SHADER, delta.toByte())
                } else {
                    val sys = currentRom?.system ?: ConsoleSystem.NES
                    shaderPreset = shaderPreset.step(delta, isTv = true)
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_SHADER, shaderPreset.id).apply()
                    RetroHostHelper.applyShaderPreset(retroView, shaderPreset, sys)
                    val label = DaisyQuickMenuOverlay.shortFilterName(shaderPreset, sys)
                    updateState(label, aspectMode.label)
                }
            }
            onCycleAspect = { delta ->
                aspectMode = aspectMode.step(delta)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_ASPECT, aspectMode.id).apply()
                updateMirrorSurfaceBounds()
                updateVideoBounds()
                val filterLabel = if (mirrorActive.get()) {
                    mirrorFilterLabel
                } else {
                    DaisyQuickMenuOverlay.shortFilterName(shaderPreset, currentRom?.system ?: ConsoleSystem.NES)
                }
                updateState(filterLabel, aspectMode.label)
            }
        }
        rootLayout.addView(
            daisyMenu,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    private fun buildWaitingScreen(): LinearLayout {
        val ips = TvProjectionProtocol.getLocalIpv4Addresses()
        val ipText = if (ips.isEmpty()) "Wi-Fi / LAN не подключён" else ips.joinToString("  /  ")

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
            setPadding(UiKit.dp(context, 36), UiKit.dp(context, 24), UiKit.dp(context, 36), UiKit.dp(context, 24))

            addView(TextView(context).apply {
                text = "IGRUXA · ТВ ПРИЁМНИК"
                setTextColor(Color.parseColor(UiKit.EMERALD))
                textSize = 13f
                letterSpacing = 0.09f
                setTypeface(null, Typeface.BOLD)
            })

            ipInfoText = TextView(context).apply {
                text = "Мой IP: $ipText\nЖду подключения!"
                setTextColor(Color.parseColor(UiKit.AMBER))
                textSize = 26f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setPadding(0, UiKit.dp(context, 12), 0, UiKit.dp(context, 10))
            }
            addView(ipInfoText)

            addView(TextView(context).apply {
                text = "Открой IGRUXA на телефоне и выбери «ИГРАТЬ НА ЭКРАНЕ (ТВ)».\n" +
                    "После подключения всё меню выбора консолей, каталог и игры сразу появятся здесь!\n\n" +
                    "Управление на ТВ:\n" +
                    "PS (или Select+Start) — Меню консоли / Переключение игр\n" +
                    "OK (в игре с пульта) — «Ромашка» (Фильтр и Формат)"
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, UiKit.dp(context, 14))
            })

            serverHealthText = TextView(context).apply {
                text = "Запуск приёмника..."
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 12f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, UiKit.dp(context, 18))
            }
            addView(serverHealthText)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            val refreshBtn = UiKit.makeHardwareButton(
                context, "Обновить IP / Сеть",
                fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", padH = 16, padV = 11
            ).apply {
                setOnClickListener {
                    refreshIpBanner()
                    startNetworkReceivers()
                    Toast.makeText(this@TvReceiverActivity, "Сетевые службы обновлены", Toast.LENGTH_SHORT).show()
                }
            }
            row.addView(refreshBtn)
            row.addView(UiKit.makeHardwareButton(
                context, "Выйти", padH = 16, padV = 11
            ).apply {
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = UiKit.dp(this@TvReceiverActivity, 10) })

            addView(row)
            refreshBtn.post { refreshBtn.requestFocus() }
        }
    }

    private fun refreshIpBanner() {
        val ips = TvProjectionProtocol.getLocalIpv4Addresses()
        val ipText = if (ips.isEmpty()) "Wi-Fi / LAN не подключён" else ips.joinToString("  /  ")
        ipInfoText.text = "Мой IP: $ipText\nЖду подключения!"
    }

    private fun updateHealthDisplay() {
        val h = health
        runOnUiThread {
            val allOk = h.discoveryOk && h.tcpOk && h.udpOk
            val parts = listOf(
                "Поиск(${TvProjectionProtocol.DISCOVERY_PORT}): ${if (h.discoveryOk) "OK" else "..."}",
                "Стрим/TCP(${TvProjectionProtocol.TCP_CONTROL_PORT}): ${if (h.tcpOk) "OK" else "..."}",
                "Пульт(${TvProjectionProtocol.UDP_INPUT_PORT}): ${if (h.udpOk) "OK" else "..."}",
                "mDNS: ${if (h.nsdOk) "OK" else "—"}"
            ).joinToString(" · ")
            serverHealthText.text = if (h.lastError != null && !allOk) "$parts\n⚠ ${h.lastError}" else parts
            serverHealthText.setTextColor(
                Color.parseColor(
                    when {
                        allOk -> UiKit.EMERALD
                        h.lastError != null -> UiKit.AMBER
                        else -> UiKit.TEXT_MUTED
                    }
                )
            )
        }
    }

    private fun updateMirrorSurfaceBounds() {
        val cw = mirrorContainer.width
        val ch = mirrorContainer.height
        if (cw <= 0 || ch <= 0) return
        RetroHostHelper.applyAspectBounds(
            targetView = mirrorSurfaceView,
            containerW = cw,
            containerH = ch,
            aspectMode = aspectMode,
            nativeW = mirrorAspectW,
            nativeH = mirrorAspectH,
            isRawSurfaceStream = true
        )
    }

    private fun updateVideoBounds() {
        val rv = retroView ?: return
        val cw = videoContainer.width
        val ch = videoContainer.height
        if (cw <= 0 || ch <= 0) return
        RetroHostHelper.applyAspectBounds(
            targetView = rv,
            containerW = cw,
            containerH = ch,
            aspectMode = aspectMode,
            nativeW = 4,
            nativeH = 3
        )
    }

    private fun toggleDaisyQuickMenu() {
        if (!mirrorActive.get() && currentRom == null) return
        if (daisyMenu.isShowing) {
            daisyMenu.hide()
        } else {
            val fLabel = if (mirrorActive.get()) {
                mirrorFilterLabel
            } else {
                DaisyQuickMenuOverlay.shortFilterName(shaderPreset, currentRom?.system ?: ConsoleSystem.NES)
            }
            daisyMenu.show(fLabel, aspectMode.label)
        }
    }

    private fun stopNetworkReceivers() {
        runCatching { discoveryLoop?.close() }
        runCatching { tcpLoop?.close() }
        runCatching { udpLoop?.close() }
        runCatching { nsdRegistration?.close() }
        discoveryLoop = null
        tcpLoop = null
        udpLoop = null
        nsdRegistration = null
    }

    private fun startNetworkReceivers() {
        stopNetworkReceivers()
        health = TvServerHealth()
        updateHealthDisplay()

        discoveryLoop = TvProjectionProtocol.startDiscoveryResponder { ok, err ->
            health = health.copy(discoveryOk = ok, lastError = err ?: health.lastError)
            updateHealthDisplay()
        }

        tcpLoop = TvProjectionProtocol.startTcpRomServer(
            onStatus = { ok, err ->
                health = health.copy(tcpOk = ok, lastError = err ?: health.lastError)
                updateHealthDisplay()
            },
            onRomReceived = { fileName, bytes ->
                repo.importBytes(fileName, bytes)
                    .onSuccess { imported ->
                        runOnUiThread { launchRomOnTv(imported) }
                    }
                    .onFailure { err ->
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                "Не удалось принять ROM: ${err.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
            },
            onMirrorStreamConnected = { session ->
                handleMirrorStream(session)
            }
        )

        udpLoop = TvProjectionProtocol.startUdpInputServer(
            onStatus = { ok, err ->
                health = health.copy(udpOk = ok, lastError = err ?: health.lastError)
                updateHealthDisplay()
            },
            onInputFrame = { frame, senderIp ->
                if (frame.playerIndex in 0..1) {
                    val idx = frame.playerIndex
                    val prev = remoteMasks[idx]
                    val next = frame.bitmask
                    if (prev != next) {
                        remoteMasks[idx] = next
                        val rv = retroView
                        if (rv != null && !menuVisible && !daisyMenu.isShowing) {
                            PadButtons.dispatchDelta(prev, next) { action, keyCode ->
                                rv.sendKeyEvent(action, keyCode, idx)
                            }
                        }
                    }
                    if (!senderIp.isNullOrBlank() && senderIp != lastSenderIp && currentRom != null) {
                        lastSenderIp = senderIp
                        runOnUiThread {
                            hudBadge.text = "Телефон подключён ($senderIp) · OK — Ромашка"
                            hudBadge.visibility = View.VISIBLE
                        }
                    }
                }
            }
        )

        nsdRegistration = TvProjectionProtocol.registerNsdService(this) { ok ->
            health = health.copy(nsdOk = ok)
            updateHealthDisplay()
        }
    }

    private fun dequeueInputSlotBlocking(dec: MediaCodec): Int {
        var attempts = 0
        while (mirrorActive.get() && !Thread.currentThread().isInterrupted && attempts < 20) {
            val idx = dec.dequeueInputBuffer(4_000L)
            if (idx >= 0) return idx
            attempts++
        }
        return -1
    }

    private fun handleMirrorStream(session: MirrorStreamSession) {
        val mySessionId = activeSessionId.incrementAndGet()
        val prevThread = activeMirrorThread
        stopCurrentMirrorSession()
        if (prevThread != null && prevThread !== Thread.currentThread()) {
            runCatching { prevThread.join(1400L) }
        }
        activeMirrorThread = Thread.currentThread()
        activeMirrorSession = session
        phoneReverseAddr = session.socket.inetAddress
        if (reverseUdpSocket == null || reverseUdpSocket?.isClosed == true) {
            runCatching { reverseUdpSocket = DatagramSocket() }
        }
        mirrorActive.set(true)
        mirrorAspectW = 4
        mirrorAspectH = 3
        mirrorSystem = ConsoleSystem.fromId(session.systemId)
        mirrorTitle = session.title
        mirrorInMenu = true
        menuHatDirX = 0
        menuHatDirY = 0
        HardwareControllerConfig.resetActivePorts()

        runOnUiThread {
            retroView?.let { old ->
                currentRom?.let { r -> RetroHostHelper.persistSramSafe(old, repo, r.id) }
                lifecycle.removeObserver(old)
                videoContainer.removeView(old)
                retroView = null
                currentRom = null
            }
            waitingLayout.visibility = View.GONE
            mirrorContainer.visibility = View.VISIBLE
            hudBadge.text = "Телефон подключён · PS — Меню консоли"
            hudBadge.visibility = View.VISIBLE
            updateMirrorSurfaceBounds()
            uiHandler.removeCallbacks(hideHudRunnable)
            uiHandler.postDelayed(hideHudRunnable, 4000L)
        }

        if (!surfaceReady) {
            surfaceLatch.await(3L, TimeUnit.SECONDS)
        }
        val surface = mirrorSurfaceView.holder.surface
        if (surface == null || !surface.isValid) {
            runCatching { session.socket.close() }
            return
        }

        var decoder: MediaCodec? = null
        val decoderRef = AtomicReference<MediaCodec?>(null)
        var decoderStarted = false
        var audioTrack: AudioTrack? = null
        var drainThread: Thread? = null
        val queuedFrameTimes = ArrayDeque<Pair<Long, Long>>(32) // (ptsUs, arrivedMs)
        val queueLock = Any()
        val tvDecodeDelayMs = AtomicInteger(0)
        val skippedFramesWindow = AtomicInteger(0)

        try {
            runCatching { session.socket.tcpNoDelay = true }
            if (session.hasAudio) {
                val chMask = if (session.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                val minBuf = AudioTrack.getMinBufferSize(session.sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT)
                    .coerceAtLeast(2048)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val afmt = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(session.sampleRate)
                    .setChannelMask(chMask)
                    .build()
                val builder = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(afmt)
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                }
                audioTrack = builder.build().apply { play() }
            }

            fun pollArrivedMsForPts(ptsUs: Long): Long {
                synchronized(queueLock) {
                    while (queuedFrameTimes.isNotEmpty() && queuedFrameTimes.first().first < ptsUs) {
                        queuedFrameTimes.removeFirst()
                    }
                    if (queuedFrameTimes.isNotEmpty() && queuedFrameTimes.first().first == ptsUs) {
                        return queuedFrameTimes.removeFirst().second
                    }
                    return if (queuedFrameTimes.isNotEmpty()) queuedFrameTimes.removeFirst().second else 0L
                }
            }

            val initialKeyframeLock = Any()
            var pendingInitialKeyframe: Triple<ByteArray, Long, Int>? = null

            fun submitFrameToDecoder(dec: MediaCodec, frameData: ByteArray, ptsUs: Long, flags: Int) {
                val slot = dequeueInputSlotBlocking(dec)
                if (slot >= 0) {
                    dec.getInputBuffer(slot)?.apply {
                        clear()
                        put(frameData)
                    }
                    dec.queueInputBuffer(slot, 0, frameData.size, ptsUs, flags)
                    synchronized(queueLock) {
                        if (queuedFrameTimes.size >= 32) queuedFrameTimes.removeFirst()
                        queuedFrameTimes.addLast(ptsUs to System.currentTimeMillis())
                    }
                } else {
                    skippedFramesWindow.incrementAndGet()
                }
            }

            fun buildDecFormat(csd: ByteArray?, withLowLatency: Boolean, withPriority: Boolean): MediaFormat {
                return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, session.width, session.height).apply {
                    if (csd != null && csd.isNotEmpty()) {
                        setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                    }
                    if (withPriority) {
                        runCatching { setInteger(MediaFormat.KEY_PRIORITY, 0) }
                    }
                    if (withLowLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        runCatching { setInteger(MediaFormat.KEY_LOW_LATENCY, 1) }
                    }
                }
            }

            fun ensureDecoderConfigured(rawCsd: ByteArray?): MediaCodec {
                decoder?.let { if (decoderStarted) return it }
                val csd = rawCsd?.let { if (it.isNotEmpty()) H264LowLatencySps.patchAnnexBConfig(it) else it }
                val dec = decoder ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
                    decoder = it
                }
                val candidates = listOf(
                    buildDecFormat(csd, withLowLatency = true, withPriority = true),
                    buildDecFormat(csd, withLowLatency = false, withPriority = true),
                    buildDecFormat(csd, withLowLatency = false, withPriority = false)
                )
                var configured = false
                var lastErr: Throwable? = null
                for (fmt in candidates) {
                    try {
                        dec.configure(fmt, surface, null, 0)
                        configured = true
                        break
                    } catch (t: Throwable) {
                        lastErr = t
                    }
                }
                if (!configured) throw (lastErr ?: IllegalStateException("Decoder configure failed"))
                dec.start()
                decoderStarted = true
                decoderRef.set(dec)
                val cachedKey = synchronized(initialKeyframeLock) {
                    val k = pendingInitialKeyframe
                    pendingInitialKeyframe = null
                    k
                }
                if (cachedKey != null) {
                    runCatching { submitFrameToDecoder(dec, cachedKey.first, cachedKey.second, cachedKey.third) }
                }
                drainThread = Thread {
                    val info = MediaCodec.BufferInfo()
                    val nextInfo = MediaCodec.BufferInfo()
                    try {
                        while (mirrorActive.get() && !Thread.currentThread().isInterrupted) {
                            var outIdx = dec.dequeueOutputBuffer(info, 4_000L)
                            if (outIdx >= 0) {
                                // Skip stale decoded frames if newer ones are already ready in TV decoder
                                while (true) {
                                    val newerIdx = dec.dequeueOutputBuffer(nextInfo, 0L)
                                    if (newerIdx >= 0) {
                                        dec.releaseOutputBuffer(outIdx, false)
                                        skippedFramesWindow.incrementAndGet()
                                        info.set(nextInfo.offset, nextInfo.size, nextInfo.presentationTimeUs, nextInfo.flags)
                                        outIdx = newerIdx
                                    } else {
                                        break
                                    }
                                }
                                dec.releaseOutputBuffer(outIdx, true)
                                val arrived = pollArrivedMsForPts(info.presentationTimeUs)
                                if (arrived > 0L) {
                                    val gap = (System.currentTimeMillis() - arrived).toInt().coerceIn(0, 1500)
                                    val prev = tvDecodeDelayMs.get()
                                    tvDecodeDelayMs.set(if (prev == 0) gap else (prev * 3 + gap) / 4)
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }.apply {
                    name = "TvMirrorDecoderOut"
                    isDaemon = true
                    priority = Thread.MAX_PRIORITY - 1
                    start()
                }
                return dec
            }

            val inp = session.input
            session.socket.soTimeout = 15000
            val udpVideo = DatagramSocket(null).apply {
                reuseAddress = true
                receiveBufferSize = 512 * 1024
                soTimeout = 500
                bind(InetSocketAddress(TvProjectionProtocol.UDP_VIDEO_PORT))
            }
            activeVideoUdpSocket = udpVideo
            class FragSlot(
                val data: ByteArray,
                val flags: Int,
                val ptsUs: Long,
                val count: Int,
                val createdMs: Long
            ) {
                val seen = BooleanArray(count)
                var got = 0
            }
            class ReadyVideoFrame(
                val seq: Int,
                val data: ByteArray,
                val flags: Int,
                val ptsUs: Long,
                val readyMs: Long
            )
            val udpBuf = ByteArray(TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE + TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD + 64)
            val udpPacket = DatagramPacket(udpBuf, udpBuf.size)
            val inflight = HashMap<Int, FragSlot>()
            val readyFrames = TreeMap<Int, ReadyVideoFrame>()
            var lastSubmittedSeq = -1
            var waitingForKeyframe = true
            var lastSyncReqMs = 0L

            fun flushReadyFrames(nowMs: Long) {
                val dec = decoderRef.get()
                if (dec == null) {
                    val keyEntry = readyFrames.entries.lastOrNull {
                        (it.value.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    }?.value
                    if (keyEntry != null) {
                        synchronized(initialKeyframeLock) {
                            pendingInitialKeyframe = Triple(keyEntry.data, keyEntry.ptsUs, keyEntry.flags)
                        }
                        lastSubmittedSeq = keyEntry.seq
                        waitingForKeyframe = false
                    }
                    readyFrames.clear()
                    return
                }
                while (readyFrames.isNotEmpty()) {
                    val firstEntry = readyFrames.firstEntry() ?: break
                    val frame = firstEntry.value
                    val isKey = (frame.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    if (lastSubmittedSeq >= 0 && frame.seq <= lastSubmittedSeq) {
                        readyFrames.remove(frame.seq)
                        continue
                    }
                    if (waitingForKeyframe) {
                        if (isKey) {
                            readyFrames.remove(frame.seq)
                            submitFrameToDecoder(dec, frame.data, frame.ptsUs, frame.flags)
                            lastSubmittedSeq = frame.seq
                            waitingForKeyframe = false
                            continue
                        } else {
                            val newerKey = readyFrames.values.firstOrNull {
                                (it.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            }
                            if (newerKey != null) {
                                val dropped = readyFrames.headMap(newerKey.seq, false).size
                                if (dropped > 0) skippedFramesWindow.addAndGet(dropped)
                                readyFrames.headMap(newerKey.seq, false).clear()
                                continue
                            }
                            if (nowMs - frame.readyMs >= 40L) {
                                readyFrames.remove(frame.seq)
                                skippedFramesWindow.incrementAndGet()
                                if (nowMs - lastSyncReqMs >= 250L) {
                                    lastSyncReqMs = nowMs
                                    sendReverseCommand(TvProjectionProtocol.CMD_REQUEST_SYNC_FRAME)
                                }
                                continue
                            }
                            break
                        }
                    }
                    val expectedSeq = lastSubmittedSeq + 1
                    if (frame.seq == expectedSeq) {
                        readyFrames.remove(frame.seq)
                        submitFrameToDecoder(dec, frame.data, frame.ptsUs, frame.flags)
                        lastSubmittedSeq = frame.seq
                        continue
                    }
                    val jumpKey = readyFrames.values.lastOrNull {
                        (it.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    }
                    if (jumpKey != null) {
                        val dropped = readyFrames.headMap(jumpKey.seq, false).size
                        if (dropped > 0) skippedFramesWindow.addAndGet(dropped)
                        readyFrames.headMap(jumpKey.seq, false).clear()
                        readyFrames.remove(jumpKey.seq)
                        submitFrameToDecoder(dec, jumpKey.data, jumpKey.ptsUs, jumpKey.flags)
                        lastSubmittedSeq = jumpKey.seq
                        waitingForKeyframe = false
                        continue
                    }
                    val waitedMs = nowMs - frame.readyMs
                    if (readyFrames.size > TvProjectionProtocol.UDP_VIDEO_JITTER_FRAMES || waitedMs >= 18L) {
                        val droppedCount = maxOf(1, frame.seq - expectedSeq)
                        skippedFramesWindow.addAndGet(droppedCount)
                        waitingForKeyframe = true
                        if (nowMs - lastSyncReqMs >= 250L) {
                            lastSyncReqMs = nowMs
                            sendReverseCommand(TvProjectionProtocol.CMD_REQUEST_SYNC_FRAME)
                        }
                        if (readyFrames.size > TvProjectionProtocol.UDP_VIDEO_JITTER_FRAMES) {
                            readyFrames.remove(frame.seq)
                        }
                        continue
                    }
                    break
                }
            }

            val udpVideoThread = Thread {
                try {
                    while (mirrorActive.get() && mySessionId == activeSessionId.get()) {
                        udpVideo.soTimeout = if (readyFrames.isNotEmpty()) 12 else 500
                        val received = try {
                            udpVideo.receive(udpPacket)
                            true
                        } catch (_: SocketTimeoutException) {
                            false
                        } catch (_: Throwable) {
                            break
                        }
                        val nowMs = System.currentTimeMillis()
                        if (received) {
                            val len = udpPacket.length
                            if (len >= TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE) {
                                val bb = ByteBuffer.wrap(udpBuf, 0, len).order(ByteOrder.LITTLE_ENDIAN)
                                val m0 = bb.get()
                                val m1 = bb.get()
                                if (m0 == TvProjectionProtocol.MAGIC_UDP_VIDEO_0 &&
                                    m1 == TvProjectionProtocol.MAGIC_UDP_VIDEO_1
                                ) {
                                    val seq = bb.int
                                    val flags = bb.int
                                    val pts = bb.long
                                    val total = bb.int
                                    val idx = bb.int
                                    val count = bb.int
                                    val expectedCount = maxOf(
                                        1,
                                        (total + TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD - 1) / TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD
                                    )
                                    val payloadLen = len - TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE
                                    val off = idx.toLong() * TvProjectionProtocol.UDP_VIDEO_MAX_PAYLOAD.toLong()
                                    if (total in 1..(8 * 1024 * 1024) &&
                                        count == expectedCount &&
                                        idx in 0 until count &&
                                        payloadLen > 0 &&
                                        off >= 0L &&
                                        off + payloadLen <= total.toLong() &&
                                        !(lastSubmittedSeq >= 0 && seq <= lastSubmittedSeq)
                                    ) {
                                        var slot = inflight[seq]
                                        if (slot == null || slot.data.size != total || slot.count != count) {
                                            if (inflight.size >= 48) {
                                                val it = inflight.entries.iterator()
                                                while (it.hasNext()) {
                                                    val e = it.next()
                                                    if (nowMs - e.value.createdMs > 120L || e.key < seq - 16) {
                                                        it.remove()
                                                    }
                                                }
                                                if (inflight.size >= 64) inflight.clear()
                                            }
                                            slot = FragSlot(ByteArray(total), flags, pts, count, nowMs)
                                            inflight[seq] = slot
                                        }
                                        if (!slot.seen[idx]) {
                                            slot.seen[idx] = true
                                            udpBuf.copyInto(
                                                slot.data,
                                                destinationOffset = off.toInt(),
                                                startIndex = TvProjectionProtocol.UDP_VIDEO_HEADER_SIZE,
                                                endIndex = len
                                            )
                                            slot.got++
                                            if (slot.got == slot.count) {
                                                inflight.remove(seq)
                                                readyFrames[seq] = ReadyVideoFrame(seq, slot.data, slot.flags, slot.ptsUs, nowMs)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (inflight.isNotEmpty() && !received) {
                            val it = inflight.entries.iterator()
                            while (it.hasNext()) {
                                val e = it.next()
                                if (nowMs - e.value.createdMs > 120L) {
                                    it.remove()
                                }
                            }
                        }
                        flushReadyFrames(nowMs)
                    }
                } catch (_: Throwable) {
                } finally {
                    if (activeVideoUdpSocket === udpVideo) {
                        activeVideoUdpSocket = null
                    }
                    runCatching { udpVideo.close() }
                }
            }.apply {
                name = "TvMirrorUdpVideoRx"
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                start()
            }
            activeVideoUdpThread = udpVideoThread
            while (mirrorActive.get() && mySessionId == activeSessionId.get()) {
                when (inp.readByte()) {
                    TvProjectionProtocol.PKT_VIDEO_CONFIG -> {
                        val len = inp.readInt().coerceIn(0, 1024 * 1024)
                        val rawCfg = ByteArray(len)
                        if (len > 0) inp.readFully(rawCfg)
                        val cfg = if (rawCfg.isNotEmpty()) H264LowLatencySps.patchAnnexBConfig(rawCfg) else rawCfg
                        if (!decoderStarted) {
                            ensureDecoderConfigured(cfg)
                        } else if (cfg.isNotEmpty()) {
                            val dec = decoder ?: continue
                            val idx = dequeueInputSlotBlocking(dec)
                            if (idx >= 0) {
                                dec.getInputBuffer(idx)?.apply {
                                    clear()
                                    put(cfg)
                                }
                                dec.queueInputBuffer(idx, 0, cfg.size, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                            }
                        }
                    }
                    TvProjectionProtocol.PKT_AUDIO_PCM -> {
                        val len = inp.readInt().coerceIn(0, 262144)
                        val pcm = ByteArray(len)
                        if (len > 0) {
                            inp.readFully(pcm)
                            audioTrack?.write(pcm, 0, len, AudioTrack.WRITE_NON_BLOCKING)
                        }
                    }
                    TvProjectionProtocol.PKT_AUDIO_ADPCM -> {
                        val len = inp.readInt().coerceIn(0, 65536)
                        val adpcm = ByteArray(len)
                        if (len > 0) {
                            inp.readFully(adpcm)
                            val pcm = ImaAdpcmCodec.decodeMonoAdpcmToPcm(adpcm, len)
                            if (pcm.isNotEmpty()) {
                                audioTrack?.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
                            }
                        }
                    }
                    TvProjectionProtocol.PKT_PING -> {
                        val seq = inp.readInt()
                        val delay = tvDecodeDelayMs.get().coerceIn(0, 30000)
                        val skipped = skippedFramesWindow.getAndSet(0).coerceIn(0, 1000)
                        sendReverseTelemetry(seq, delay, skipped)
                    }
                    TvProjectionProtocol.PKT_STATE_INFO -> {
                        val sysId = inp.readUTF()
                        val shaderId = inp.readUTF()
                        val shortLabel = inp.readUTF()
                        inp.readInt() // discCount
                        inp.readInt() // curDisc
                        inp.readBoolean() // dualShockMode
                        val inMenu = inp.readBoolean()
                        val aw = inp.readInt().coerceAtLeast(1)
                        val ah = inp.readInt().coerceAtLeast(1)
                        val titleStr = inp.readUTF()

                        mirrorSystem = ConsoleSystem.fromId(sysId)
                        shaderPreset = ShaderPreset.fromId(shaderId, shaderPreset)
                        mirrorFilterLabel = shortLabel.ifBlank {
                            DaisyQuickMenuOverlay.shortFilterName(shaderPreset, mirrorSystem)
                        }
                        val aspectChanged = (mirrorAspectW != aw || mirrorAspectH != ah)
                        mirrorInMenu = inMenu
                        mirrorAspectW = aw
                        mirrorAspectH = ah
                        mirrorTitle = titleStr

                        runOnUiThread {
                            if (aspectChanged) updateMirrorSurfaceBounds()
                            if (daisyMenu.isShowing) {
                                daisyMenu.updateState(mirrorFilterLabel, aspectMode.label)
                            }
                            if (titleStr.isNotBlank() && !inMenu) {
                                hudBadge.text = "${mirrorSystem.badge} · $titleStr · PS — Меню · OK — Ромашка"
                                hudBadge.visibility = View.VISIBLE
                                uiHandler.removeCallbacks(hideHudRunnable)
                                uiHandler.postDelayed(hideHudRunnable, 4000L)
                            }
                        }
                    }
                    TvProjectionProtocol.PKT_STOP -> break
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (mySessionId == activeSessionId.get()) {
                mirrorActive.set(false)
            }
            runCatching { activeVideoUdpSocket?.close() }
            val vThread = activeVideoUdpThread
            if (vThread != null && vThread !== Thread.currentThread()) {
                runCatching { vThread.interrupt() }
                runCatching { vThread.join(300L) }
            }
            if (activeVideoUdpThread === vThread) {
                activeVideoUdpThread = null
            }
            runCatching { drainThread?.interrupt() }
            runCatching { drainThread?.join(250L) }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            runCatching { session.socket.close() }
            if (activeMirrorSession === session) {
                activeMirrorSession = null
            }
            if (activeMirrorThread === Thread.currentThread()) {
                activeMirrorThread = null
            }
            if (mySessionId == activeSessionId.get()) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && retroView == null && mySessionId == activeSessionId.get()) {
                        daisyMenu.hide()
                        hudBadge.visibility = View.GONE
                        mirrorContainer.visibility = View.GONE
                        waitingLayout.visibility = View.VISIBLE
                        refreshIpBanner()
                    }
                }
            }
        }
    }

    private fun sendReverseTelemetry(seq: Int, delay: Int, skipped: Int) {
        val session = activeMirrorSession ?: return
        runCatching {
            reverseTxExecutor.execute {
                runCatching {
                    synchronized(session.output) {
                        session.output.writeByte(TvProjectionProtocol.CMD_TELEMETRY.toInt())
                        session.output.writeInt(seq)
                        session.output.writeShort(delay)
                        session.output.writeShort(skipped)
                        session.output.flush()
                    }
                }
            }
        }
    }

    private fun sendReverseCommand(cmd: Byte, arg: Byte? = null) {
        val session = activeMirrorSession ?: return
        runCatching {
            reverseTxExecutor.execute {
                runCatching {
                    synchronized(session.output) {
                        session.output.writeByte(cmd.toInt())
                        if (arg != null) session.output.writeByte(arg.toInt())
                        session.output.flush()
                    }
                }
            }
        }
    }

    private fun sendReverseKey(action: Int, keyCode: Int, port: Int) {
        val addr = phoneReverseAddr
        val udp = reverseUdpSocket
        val session = activeMirrorSession
        if (addr == null && session == null) return
        runCatching {
            reverseTxExecutor.execute {
                var sentUdp = false
                if (addr != null && udp != null && !udp.isClosed) {
                    sentUdp = runCatching {
                        val bb = ByteBuffer.allocate(9).apply {
                            put(TvProjectionProtocol.REVERSE_UDP_MAGIC_0)
                            put(TvProjectionProtocol.REVERSE_UDP_MAGIC_1)
                            put(TvProjectionProtocol.CMD_REMOTE_KEY)
                            put(action.toByte())
                            putInt(keyCode)
                            put(port.toByte())
                        }
                        val arr = bb.array()
                        udp.send(DatagramPacket(arr, arr.size, addr, TvProjectionProtocol.UDP_REVERSE_INPUT_PORT))
                        true
                    }.getOrDefault(false)
                }
                if (!sentUdp && session != null) {
                    runCatching {
                        synchronized(session.output) {
                            session.output.writeByte(TvProjectionProtocol.CMD_REMOTE_KEY.toInt())
                            session.output.writeByte(action)
                            session.output.writeInt(keyCode)
                            session.output.writeByte(port)
                            session.output.flush()
                        }
                    }
                }
            }
        }
    }

    private fun sendReverseMotion(port: Int, source: Int, x: Float, y: Float) {
        val addr = phoneReverseAddr
        val udp = reverseUdpSocket
        val session = activeMirrorSession
        if (addr == null && session == null) return
        runCatching {
            reverseTxExecutor.execute {
                var sentUdp = false
                if (addr != null && udp != null && !udp.isClosed) {
                    sentUdp = runCatching {
                        val bb = ByteBuffer.allocate(16).apply {
                            put(TvProjectionProtocol.REVERSE_UDP_MAGIC_0)
                            put(TvProjectionProtocol.REVERSE_UDP_MAGIC_1)
                            put(TvProjectionProtocol.CMD_REMOTE_MOTION)
                            put(port.toByte())
                            putInt(source)
                            putFloat(x)
                            putFloat(y)
                        }
                        val arr = bb.array()
                        udp.send(DatagramPacket(arr, arr.size, addr, TvProjectionProtocol.UDP_REVERSE_INPUT_PORT))
                        true
                    }.getOrDefault(false)
                }
                if (!sentUdp && session != null) {
                    runCatching {
                        synchronized(session.output) {
                            session.output.writeByte(TvProjectionProtocol.CMD_REMOTE_MOTION.toInt())
                            session.output.writeByte(port)
                            session.output.writeInt(source)
                            session.output.writeFloat(x)
                            session.output.writeFloat(y)
                            session.output.flush()
                        }
                    }
                }
            }
        }
    }

    private fun stopCurrentMirrorSession() {
        mirrorActive.set(false)
        runCatching { activeVideoUdpSocket?.close() }
        activeVideoUdpSocket = null
        runCatching { activeMirrorSession?.socket?.close() }
        activeMirrorSession = null
    }

    private fun launchRomOnTv(rom: RomEntry) {
        stopCurrentMirrorSession()
        mirrorContainer.visibility = View.GONE
        currentRom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
        sramSavedThisPause = false
        retroView?.let { old ->
            lifecycle.removeObserver(old)
            runCatching { old.onPause() }
            videoContainer.removeView(old)
        }
        remoteMasks.fill(0)
        lastSenderIp = null
        currentRom = rom
        repo.markPlayed(rom.id)
        waitingLayout.visibility = View.GONE

        HardwareControllerConfig.resetActivePorts()
        val newView = try {
            RetroHostHelper.createRetroView(
                context = this,
                repo = repo,
                rom = rom,
                shaderPreset = shaderPreset,
                sixButtonSega = true,
                dualShockMode = true,
                scope = lifecycleScope,
                onCoreError = { msg ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this@TvReceiverActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            currentRom = null
            waitingLayout.visibility = View.VISIBLE
            Toast.makeText(this, "Не удалось запустить ${rom.title}: ${t.message}", Toast.LENGTH_LONG).show()
            return
        }
        retroView = newView
        lifecycle.addObserver(newView)
        RetroHostHelper.attachSurfaceScaleListener(newView) { tvRenderScale }
        videoContainer.addView(
            newView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
        updateVideoBounds()
        hudBadge.text = "${rom.title} · OK — Ромашка"
        hudBadge.visibility = View.VISIBLE
        Toast.makeText(this, "Запущено на ТВ: ${rom.title}", Toast.LENGTH_SHORT).show()
    }

    private fun isSystemAudioOrPowerKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
            keyCode == KeyEvent.KEYCODE_MUTE ||
            keyCode == KeyEvent.KEYCODE_POWER ||
            keyCode == KeyEvent.KEYCODE_SLEEP ||
            keyCode == KeyEvent.KEYCODE_WAKEUP

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (daisyMenu.isShowing && daisyMenu.handleKeyEvent(event)) {
            return true
        }
        if (HardwareControllerConfig.isDedicatedPsOrModeKey(event)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (mirrorActive.get() && !menuVisible) {
                    sendReverseCommand(TvProjectionProtocol.CMD_TOGGLE_PAUSE_MENU)
                } else if (currentRom != null && !menuVisible) {
                    showTvPauseMenu()
                }
            }
            return true
        }
        if (HardwareControllerConfig.checkMenuChord(this, mirrorSystem, event)) {
            if (mirrorActive.get() && !menuVisible) {
                sendReverseCommand(TvProjectionProtocol.CMD_TOGGLE_PAUSE_MENU)
            } else if (currentRom != null && !menuVisible) {
                showTvPauseMenu()
            }
            return true
        }

        if (!menuVisible && mirrorActive.get()) {
            val action = event.action
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_INFO) {
                    showMirrorSettingsMenu()
                    return true
                }
            }

            if (mirrorInMenu) {
                if (isSystemAudioOrPowerKey(event.keyCode) || event.keyCode == KeyEvent.KEYCODE_BACK) {
                    return super.dispatchKeyEvent(event)
                }
                if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
                    sendReverseKey(action, event.keyCode, 0)
                    return true
                }
            } else {
                val isPad = HardwareControllerConfig.isRealControllerDevice(event.device) ||
                    KeyEvent.isGamepadButton(event.keyCode)
                if (!isPad && action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                    (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        event.keyCode == KeyEvent.KEYCODE_ENTER ||
                        event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                ) {
                    toggleDaisyQuickMenu()
                    return true
                }
                if (isPad) {
                    val handled = RetroHostHelper.handleHardwareKeyCallback(
                        context = this,
                        system = mirrorSystem,
                        event = event,
                        onKey = { a, kc, port -> sendReverseKey(a, kc, port) },
                        onPauseCombo = { sendReverseCommand(TvProjectionProtocol.CMD_TOGGLE_PAUSE_MENU) }
                    )
                    if (handled) return true
                }
            }
        } else if (!menuVisible && currentRom != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    event.keyCode == KeyEvent.KEYCODE_ENTER ||
                    event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                ) {
                    toggleDaisyQuickMenu()
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                    showTvPauseMenu()
                    return true
                }
            }
            val rom = currentRom
            if (rom != null && RetroHostHelper.handleHardwareKey(this, retroView, rom.system, event) { showTvPauseMenu() }) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (mirrorActive.get() && !menuVisible && !daisyMenu.isShowing) {
            if (mirrorInMenu) {
                if (HardwareControllerConfig.isRealControllerDevice(event.device) &&
                    ((event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
                        (event.source and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD)
                ) {
                    val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
                    val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
                    val lx = event.getAxisValue(MotionEvent.AXIS_X)
                    val ly = event.getAxisValue(MotionEvent.AXIS_Y)
                    val rawX = if (abs(hatX) > 0.35f) hatX else lx
                    val rawY = if (abs(hatY) > 0.35f) hatY else ly
                    val dirX = when {
                        rawX < -0.55f -> -1
                        rawX > 0.55f -> 1
                        else -> 0
                    }
                    val dirY = when {
                        rawY < -0.55f -> -1
                        rawY > 0.55f -> 1
                        else -> 0
                    }
                    if (dirX != menuHatDirX) {
                        if (menuHatDirX == -1) sendReverseKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT, 0)
                        if (menuHatDirX == 1) sendReverseKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, 0)
                        if (dirX == -1) sendReverseKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, 0)
                        if (dirX == 1) sendReverseKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0)
                        menuHatDirX = dirX
                    }
                    if (dirY != menuHatDirY) {
                        if (menuHatDirY == -1) sendReverseKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP, 0)
                        if (menuHatDirY == 1) sendReverseKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN, 0)
                        if (dirY == -1) sendReverseKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, 0)
                        if (dirY == 1) sendReverseKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0)
                        menuHatDirY = dirY
                    }
                    return true
                }
            } else {
                if (RetroHostHelper.handleHardwareMotionCallback(
                        context = this,
                        system = mirrorSystem,
                        event = event,
                        dualShockMode = true,
                        onMotion = { s, x, y, p -> sendReverseMotion(p, s, x, y) },
                        onKey = { a, kc, p -> sendReverseKey(a, kc, p) },
                        onPauseCombo = { sendReverseCommand(TvProjectionProtocol.CMD_TOGGLE_PAUSE_MENU) }
                    )
                ) {
                    return true
                }
            }
        }
        val rom = currentRom
        if (rom != null && !menuVisible && !daisyMenu.isShowing &&
            RetroHostHelper.handleHardwareMotion(this, retroView, rom.system, event) { showTvPauseMenu() }
        ) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun showMirrorSettingsMenu() {
        if (menuVisible) return
        menuVisible = true
        daisyMenu.hide()
        var openingSub = false
        val sessionTitle = mirrorTitle.ifBlank { activeMirrorSession?.title ?: "Стрим с телефона" }
        val opts = listOf(
            RetroHostHelper.DarkMenuOption("Продолжить", accentHex = UiKit.EMERALD) {},
            RetroHostHelper.DarkMenuOption(
                "Открыть меню консоли (Окно №2 / Пауза)",
                subtitle = "Быстрый переход к выбору игр, консолей и настройкам",
                accentHex = UiKit.EMERALD
            ) {
                sendReverseCommand(TvProjectionProtocol.CMD_TOGGLE_PAUSE_MENU)
            },
            RetroHostHelper.DarkMenuOption(
                "Открыть «Ромашку» (OK)",
                subtitle = "▲▼ Фильтр картинки · ◀▶ Формат: ${aspectMode.label}",
                accentHex = UiKit.AMBER
            ) {
                menuVisible = false
                toggleDaisyQuickMenu()
            },
            RetroHostHelper.DarkMenuOption(
                "Формат экрана: ${aspectMode.label}",
                subtitle = "Авто / 4:3 / 3:4 / 16:9 / Заполнить",
                accentHex = UiKit.SEGA_BLUE
            ) {
                aspectMode = aspectMode.step(+1)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_ASPECT, aspectMode.id).apply()
                updateMirrorSurfaceBounds()
                Toast.makeText(this, "Формат: ${aspectMode.label}", Toast.LENGTH_SHORT).show()
            },
            RetroHostHelper.DarkMenuOption(
                "Переключить фильтр: $mirrorFilterLabel",
                subtitle = "Меняет фильтр прямо на сервере телефона",
                accentHex = UiKit.AMBER
            ) {
                sendReverseCommand(TvProjectionProtocol.CMD_CYCLE_SHADER, 1)
            },
            RetroHostHelper.DarkMenuOption("Сохранить на телефоне (Слот 1)", accentHex = UiKit.EMERALD) {
                sendReverseCommand(TvProjectionProtocol.CMD_SAVE_STATE_1)
                Toast.makeText(this, "Запрос сохранения отправлен на телефон", Toast.LENGTH_SHORT).show()
            },
            RetroHostHelper.DarkMenuOption("Загрузить с телефона (Слот 1)", accentHex = UiKit.SEGA_BLUE) {
                sendReverseCommand(TvProjectionProtocol.CMD_LOAD_STATE_1)
                Toast.makeText(this, "Запрос загрузки отправлен на телефон", Toast.LENGTH_SHORT).show()
            },
            RetroHostHelper.DarkMenuOption("Сбросить приставку (Reset)") {
                sendReverseCommand(TvProjectionProtocol.CMD_RESET_CONSOLE)
            },
            RetroHostHelper.DarkMenuOption("Отключиться (экран ожидания)", accentHex = UiKit.NES_RED) {
                stopCurrentMirrorSession()
            }
        )
        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = "$sessionTitle · Настройки ТВ",
            subtitle = "Телефон = Сервер (${mirrorSystem.badge}) · Единая сессия без разрывов",
            accentHex = mirrorSystem.accentHex,
            options = opts,
            onDismiss = { if (!openingSub) menuVisible = false }
        )
    }

    private fun showTvPauseMenu() {
        val rom = currentRom ?: return
        if (menuVisible) return
        menuVisible = true
        daisyMenu.hide()
        if (!sramSavedThisPause) {
            RetroHostHelper.persistSramSafe(retroView, repo, rom.id)
            sramSavedThisPause = true
        }
        retroView?.onPause()

        var openingSubDialog = false
        val resumeGame = {
            menuVisible = false
            sramSavedThisPause = false
            retroView?.onResume()
            RetroHostHelper.enableImmersiveFullscreen(this)
        }

        val options = listOf(
            RetroHostHelper.DarkMenuOption("Продолжить игру", selected = true) { resumeGame() },
            RetroHostHelper.DarkMenuOption(
                "Открыть «Ромашку» (Фильтр + Экран)",
                accentHex = UiKit.AMBER
            ) {
                resumeGame()
                toggleDaisyQuickMenu()
            },
            RetroHostHelper.DarkMenuOption(
                "Формат экрана: ${aspectMode.label}",
                subtitle = "Авто / 4:3 / 3:4 / 16:9 / Заполнить"
            ) {
                aspectMode = aspectMode.step(+1)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_ASPECT, aspectMode.id).apply()
                updateVideoBounds()
                resumeGame()
            },
            RetroHostHelper.DarkMenuOption(
                "Фильтр картинки: ${shaderPreset.label.substringBefore(" (")}",
                subtitle = shaderPreset.description
            ) {
                openingSubDialog = true
                RetroHostHelper.showShaderPickerDialog(
                    context = this,
                    title = "Фильтр для ТВ",
                    current = shaderPreset,
                    isTv = true,
                    onChosen = { chosen ->
                        shaderPreset = chosen
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_SHADER, chosen.id).apply()
                        RetroHostHelper.applyShaderPreset(retroView, chosen, rom.system)
                    },
                    onDismiss = { resumeGame() }
                )
            },
            RetroHostHelper.DarkMenuOption(
                HardwareControllerConfig.getPort1Priority(this).label,
                accentHex = UiKit.AMBER
            ) {
                openingSubDialog = true
                ControllerRemapDialog.show(this, rom.system) { resumeGame() }
            },
            RetroHostHelper.DarkMenuOption("Сохранить игру (Слот 1)") {
                runCatching {
                    retroView?.serializeState()?.let { repo.getStateFile(rom.id, 1).writeBytes(it) }
                    Toast.makeText(this, "Сохранено в слот 1", Toast.LENGTH_SHORT).show()
                }
                resumeGame()
            },
            RetroHostHelper.DarkMenuOption("Загрузить игру (Слот 1)") {
                val file = repo.getStateFile(rom.id, 1)
                if (file.exists()) {
                    retroView?.unserializeState(file.readBytes())
                    Toast.makeText(this, "Загружен слот 1", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Слот 1 пуст", Toast.LENGTH_SHORT).show()
                }
                resumeGame()
            },
            RetroHostHelper.DarkMenuOption("Перезагрузить приставку") {
                retroView?.reset()
                resumeGame()
            },
            RetroHostHelper.DarkMenuOption("Отключиться (экран ожидания)", accentHex = UiKit.NES_RED) {
                menuVisible = false
                sramSavedThisPause = false
                retroView?.let { old ->
                    lifecycle.removeObserver(old)
                    videoContainer.removeView(old)
                }
                retroView = null
                currentRom = null
                hudBadge.visibility = View.GONE
                waitingLayout.visibility = View.VISIBLE
                refreshIpBanner()
            }
        )

        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = "${rom.title} · Настройки ТВ",
            subtitle = "OK — «Ромашка» · Назад — меню",
            accentHex = rom.system.accentHex,
            options = options,
            initialFocusIndex = 0,
            onDismiss = {
                if (!openingSubDialog && menuVisible && !isFinishing && !isDestroyed) {
                    resumeGame()
                }
            }
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onResume() {
        super.onResume()
        sramSavedThisPause = false
        refreshIpBanner()
        RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onPause() {
        if (!sramSavedThisPause) {
            currentRom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(hideHudRunnable)
        stopCurrentMirrorSession()
        runCatching { reverseUdpSocket?.close() }
        reverseUdpSocket = null
        stopNetworkReceivers()
        runCatching { reverseTxExecutor.shutdownNow() }
        runCatching { multicastLock?.release() }
        super.onDestroy()
    }
}
