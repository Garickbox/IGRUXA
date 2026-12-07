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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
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
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Ultra-lightweight TV Client:
 * - Zero catalog/ROM bloat on TV; Phone acts as the Server!
 * - Displays TV IP cleanly ("Мой IP: ..., жду подключения!")
 * - Decodes 60 FPS H.264 video + AudioTrack PCM stream from Phone (NES, Sega MD, PS1)
 * - OK button opens "Ромашка" (UP/DOWN = Filter live on phone, LEFT/RIGHT = Aspect Авто/4:3/3:4/16:9/Заполнить)
 * - BACK opens Settings Menu (Save/Load on Phone, Reset, Aspect/Filter, Disconnect)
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
    private var surfaceReady = false
    @Volatile
    private var surfaceLatch = CountDownLatch(1)
    private var mirrorAspectW = 4
    private var mirrorAspectH = 3
    private var mirrorSystem = ConsoleSystem.PS1
    private var mirrorFilterLabel = "xBR 2×"
    private val uiHandler = Handler(Looper.getMainLooper())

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
            setOnClickListener { toggleDaisyQuickMenu() }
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
                text = "Все игры, сохранения и геймпады — на телефоне.\n" +
                    "Открой IGRUXA на смартфоне в этой же Wi-Fi сети и нажми «НА ТВ».\n\n" +
                    "Во время игры на ТВ:\n" +
                    "OK — «Ромашка» (▲▼ Фильтр картинки · ◀▶ Формат экрана)\n" +
                    "Назад — меню настроек и сохранений"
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

    private fun handleMirrorStream(session: MirrorStreamSession) {
        stopCurrentMirrorSession()
        activeMirrorSession = session
        mirrorActive.set(true)
        mirrorAspectW = if (session.width > 0) session.width else 4
        mirrorAspectH = if (session.height > 0) session.height else 3
        mirrorSystem = ConsoleSystem.fromId(session.systemId)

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
            hudBadge.text = "${mirrorSystem.badge} · ${session.title} · OK — Ромашка"
            hudBadge.visibility = View.VISIBLE
            updateMirrorSurfaceBounds()
            uiHandler.postDelayed({
                if (mirrorActive.get() && !daisyMenu.isShowing) hudBadge.visibility = View.GONE
            }, 4500L)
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
        var decoderStarted = false
        var audioTrack: AudioTrack? = null
        var drainThread: Thread? = null
        val lastFrameArrivedMs = AtomicLong(0L)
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

            fun ensureDecoderConfigured(csd: ByteArray?): MediaCodec {
                decoder?.let { if (decoderStarted) return it }
                val dec = decoder ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
                    decoder = it
                }
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, session.width, session.height).apply {
                    if (csd != null && csd.isNotEmpty()) {
                        setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                    }
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
                try {
                    dec.configure(fmt, surface, null, 0)
                } catch (_: Throwable) {
                    val safeFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, session.width, session.height).apply {
                        if (csd != null && csd.isNotEmpty()) {
                            setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                        }
                    }
                    dec.configure(safeFmt, surface, null, 0)
                }
                dec.start()
                decoderStarted = true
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
                                        outIdx = newerIdx
                                    } else {
                                        break
                                    }
                                }
                                dec.releaseOutputBuffer(outIdx, true)
                                val arrived = lastFrameArrivedMs.get()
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
            while (mirrorActive.get()) {
                when (inp.readByte()) {
                    TvProjectionProtocol.PKT_VIDEO_CONFIG -> {
                        val len = inp.readInt().coerceIn(0, 1024 * 1024)
                        val cfg = ByteArray(len)
                        if (len > 0) inp.readFully(cfg)
                        if (!decoderStarted) {
                            ensureDecoderConfigured(cfg)
                        } else if (cfg.isNotEmpty()) {
                            val dec = decoder ?: continue
                            val idx = dec.dequeueInputBuffer(15_000L)
                            if (idx >= 0) {
                                dec.getInputBuffer(idx)?.apply {
                                    clear()
                                    put(cfg)
                                }
                                dec.queueInputBuffer(idx, 0, cfg.size, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                            }
                        }
                    }
                    TvProjectionProtocol.PKT_VIDEO_FRAME -> {
                        val flags = inp.readInt()
                        val ptsUs = inp.readLong()
                        val len = inp.readInt().coerceIn(0, 8 * 1024 * 1024)
                        val frame = ByteArray(len)
                        if (len > 0) inp.readFully(frame)
                        lastFrameArrivedMs.set(System.currentTimeMillis())
                        val dec = ensureDecoderConfigured(null)
                        val idx = dec.dequeueInputBuffer(18_000L)
                        if (idx >= 0) {
                            val buf = dec.getInputBuffer(idx)
                            if (buf != null && buf.capacity() >= len) {
                                buf.clear()
                                buf.put(frame)
                                dec.queueInputBuffer(idx, 0, len, ptsUs, flags)
                            } else {
                                dec.queueInputBuffer(idx, 0, 0, ptsUs, 0)
                            }
                        } else {
                            skippedFramesWindow.incrementAndGet()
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
                    TvProjectionProtocol.PKT_STATE_INFO -> {
                        val sysId = inp.readUTF()
                        val shaderId = inp.readUTF()
                        val shortLabel = inp.readUTF()
                        inp.readInt() // discCount
                        inp.readInt() // curDisc
                        inp.readBoolean() // dualShockMode
                        mirrorSystem = ConsoleSystem.fromId(sysId)
                        shaderPreset = ShaderPreset.fromId(shaderId, shaderPreset)
                        mirrorFilterLabel = shortLabel.ifBlank {
                            DaisyQuickMenuOverlay.shortFilterName(shaderPreset, mirrorSystem)
                        }
                        runOnUiThread {
                            if (daisyMenu.isShowing) {
                                daisyMenu.updateState(mirrorFilterLabel, aspectMode.label)
                            }
                        }
                    }
                    TvProjectionProtocol.PKT_STOP -> break
                }
            }
        } catch (_: Throwable) {
        } finally {
            mirrorActive.set(false)
            runCatching { drainThread?.interrupt() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            runCatching { session.socket.close() }
            if (activeMirrorSession === session) {
                activeMirrorSession = null
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed && retroView == null) {
                    daisyMenu.hide()
                    hudBadge.visibility = View.GONE
                    mirrorContainer.visibility = View.GONE
                    waitingLayout.visibility = View.VISIBLE
                    refreshIpBanner()
                }
            }
        }
    }

    private fun sendReverseCommand(cmd: Byte, arg: Byte? = null) {
        val session = activeMirrorSession ?: return
        Thread {
            runCatching {
                synchronized(session.output) {
                    session.output.writeByte(cmd.toInt())
                    if (arg != null) session.output.writeByte(arg.toInt())
                    session.output.flush()
                }
            }
        }.start()
    }

    private fun stopCurrentMirrorSession() {
        mirrorActive.set(false)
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
        val newView = RetroHostHelper.createRetroView(
            context = this,
            repo = repo,
            rom = rom,
            shaderPreset = shaderPreset,
            sixButtonSega = true,
            dualShockMode = true,
            scope = lifecycleScope
        )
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (daisyMenu.isShowing && daisyMenu.handleKeyEvent(event)) {
            return true
        }
        if (!menuVisible && (mirrorActive.get() || currentRom != null)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    event.keyCode == KeyEvent.KEYCODE_ENTER ||
                    event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                ) {
                    toggleDaisyQuickMenu()
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                    if (mirrorActive.get()) showMirrorSettingsMenu() else showTvPauseMenu()
                    return true
                }
            }
            val rom = currentRom
            if (rom != null && !mirrorActive.get()) {
                if (RetroHostHelper.handleHardwareKey(this, retroView, rom.system, event) { showTvPauseMenu() }) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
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
        val sessionTitle = activeMirrorSession?.title ?: "Стрим с телефона"
        val opts = listOf(
            RetroHostHelper.DarkMenuOption("Продолжить просмотр", accentHex = UiKit.EMERALD) {},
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
            subtitle = "Телефон = Сервер (${mirrorSystem.badge}) · Лёгкий клиент ТВ",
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
        stopCurrentMirrorSession()
        stopNetworkReceivers()
        runCatching { multicastLock?.release() }
        super.onDestroy()
    }
}
