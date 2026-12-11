package com.garickbox.igruxa.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.garickbox.igruxa.catalog.CatalogGame
import com.garickbox.igruxa.catalog.CatalogSource
import com.garickbox.igruxa.catalog.GameCatalogClient
import com.garickbox.igruxa.core.BiosManager
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.core.Ps1Buttons
import com.garickbox.igruxa.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa.gamepad.Ps1MultiTouchGamepadView
import com.garickbox.igruxa.net.DiscoveredTv
import com.garickbox.igruxa.net.TvProjectionProtocol
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.garickbox.igruxa.service.ConsoleMirrorHostService
import com.garickbox.igruxa.service.MirrorHostStatus
import com.garickbox.igruxa.service.MirrorRemoteHostListener
import com.swordfish.libretrodroid.GLRetroView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Persistent TV Host Activity (runs in :game process alongside ConsoleMirrorHostService):
 * - Connects ONCE to TvReceiverActivity (optional single audio consent).
 * - Mirrors Window №2 (Dendy / Sega / PS1 picker), Console Shell (My Games / Catalog / BIOS / Controller Setup),
 *   Pause Menu, and Active Games onto TV without EVER disconnecting when switching games or consoles.
 * - Zero "Play Locally" buttons; TV Remote, TV Gamepad, Phone Gamepad, and Phone Touch all control it.
 */
class TvServerActivity : AppCompatActivity(), MirrorRemoteHostListener {

    companion object {
        const val EXTRA_HOST_IP = "extra_host_ip"
        const val EXTRA_HOST_PORT = "extra_host_port"
        const val EXTRA_HOST_NAME = "extra_host_name"
        const val EXTRA_OPEN_SYSTEM_ID = "extra_open_system_id"
        const val EXTRA_LAUNCH_ROM_ID = "extra_launch_rom_id"
        private const val TV_PREFS = "igruxa_tv_prefs"
        private const val KEY_LAST_IP = "last_tv_ip"
        private const val KEY_LAST_NAME = "last_tv_name"
        private const val KEY_STREAM_QUALITY = "tv_stream_quality_v1"
    }

    private enum class ShellTab {
        MY_GAMES,
        CATALOG
    }

    private lateinit var repo: RomRepository
    private lateinit var rootFrame: FrameLayout

    // 1) Mirrorable UI container (scaled cleanly to 4:3 inside screen and captured into 640x480 H.264 stream)
    private lateinit var mirrorHostContainer: FrameLayout
    private lateinit var mirrorUiRoot: FrameLayout

    // Window №2 inside mirrorUiRoot
    private lateinit var pickerScreen: ScrollView
    private lateinit var pickerStatsText: TextView
    private lateinit var nesCardMeta: TextView
    private lateinit var segaCardMeta: TextView
    private lateinit var ps1CardMeta: TextView
    private lateinit var ps2CardMeta: TextView
    private lateinit var pickerGamepadStatus: TextView
    private lateinit var firstConsoleCard: LinearLayout

    // Console Shell inside mirrorUiRoot
    private lateinit var shellScreen: LinearLayout
    private lateinit var shellConsoleBadge: TextView
    private lateinit var shellConsoleTitle: TextView
    private lateinit var shellStatsBadge: TextView
    private lateinit var shellBiosBtn: TextView
    private lateinit var ps2ConfigRow: LinearLayout
    private lateinit var ps2RendererBtn: TextView
    private lateinit var ps2PrefsBtn: TextView
    private lateinit var port1CycleBtn: TextView
    private lateinit var dualShockBtn: TextView
    private lateinit var padRemapBtn: TextView
    private lateinit var padStatusText: TextView
    private lateinit var navMyGames: TextView
    private lateinit var navCatalog: TextView
    private lateinit var catalogBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var catalogStatusText: TextView
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyStateDesc: TextView
    private lateinit var emptyBiosBtn: TextView
    private lateinit var recyclerView: RecyclerView

    // In-tree Pause & Modal Overlays inside mirrorUiRoot (always streamed to TV!)
    private lateinit var pauseOverlay: FrameLayout
    private lateinit var pauseTitleText: TextView
    private lateinit var pauseSubtitleText: TextView
    private lateinit var pauseButtonsContainer: LinearLayout

    private lateinit var modalBackdrop: FrameLayout
    private lateinit var modalCard: LinearLayout
    private lateinit var modalTitle: TextView
    private lateinit var modalSubtitle: TextView
    private lateinit var modalContentContainer: LinearLayout
    private var modalCloseListener: (() -> Unit)? = null

    // 2) Gameplay Touch & Status container (not captured as UI bitmap; game GL core renders straight to TV!)
    private lateinit var playControllerContainer: FrameLayout
    private lateinit var padHolder: FrameLayout
    private lateinit var topPanel: LinearLayout
    private lateinit var titleBadge: TextView
    private lateinit var statsBadge: TextView
    private lateinit var padStatusBadge: TextView
    private lateinit var editToolbar: LinearLayout
    private lateinit var editSelectedText: TextView
    private lateinit var editAlphaBtn: TextView
    private lateinit var chargerOverlay: FrameLayout
    private lateinit var chargerStatsView: TextView

    // 3) Connect overlay (before TV connection is active)
    private lateinit var connectOverlay: LinearLayout
    private lateinit var tvListContainer: LinearLayout
    private lateinit var connectStatusText: TextView
    private lateinit var connectChoicesContainer: LinearLayout
    private var manualIpInput: EditText? = null

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val hint = selectedConsole
            Toast.makeText(this, "Импорт файлов (${uris.size})...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { repo.importMultipleWithOutcome(uris, hintSystem = hint) }
                }
                res.onSuccess { out ->
                    refreshLibrary()
                    val targetSys = out.entries.firstOrNull()?.system ?: out.biosSystem
                    if (targetSys != null && selectedConsole != targetSys) {
                        enterConsoleShell(targetSys)
                    } else {
                        switchShellTab(ShellTab.MY_GAMES)
                    }
                    val msg = when {
                        out.entries.isNotEmpty() && out.biosMessages.isNotEmpty() ->
                            "Добавлено игр: ${out.entries.size} · ${out.biosMessages.joinToString("; ")}"
                        out.biosMessages.isNotEmpty() ->
                            out.biosMessages.joinToString("\n")
                        else ->
                            "Добавлено игр: ${out.entries.size}"
                    }
                    Toast.makeText(this@TvServerActivity, msg, Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(this@TvServerActivity, "Ошибка импорта: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            val hint = selectedConsole
            Toast.makeText(this, "Сборка папки / ISO...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { repo.importFolderTree(treeUri, hintSystem = hint) }
                }
                res.onSuccess { cnt ->
                    refreshLibrary()
                    switchShellTab(ShellTab.MY_GAMES)
                    Toast.makeText(this@TvServerActivity, "Добавлено из папки: $cnt", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(this@TvServerActivity, "Ошибка папки: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private lateinit var localAdapter: TvRomAdapter
    private lateinit var catalogAdapter: TvCatalogAdapter

    private var classicPad: MultiTouchGamepadView? = null
    private var ps1Pad: Ps1MultiTouchGamepadView? = null
    private var mountedPadSystem: ConsoleSystem? = null

    private var allLocalRoms: List<RomEntry> = emptyList()
    private var allCatalogGames: List<CatalogGame> = emptyList()
    private var selectedConsole: ConsoleSystem? = null
    private var currentTab = ShellTab.MY_GAMES
    private var searchQuery = ""
    private var downloadingId: String? = null
    private var downloadPercent = 0

    private var pendingTv: DiscoveredTv? = null
    private var pendingOpenRomId: String? = null
    private var currentStatus = MirrorHostStatus()
    private var streamQuality = TvStreamQuality.BALANCED
    private var currentShader = ShaderPreset.XBR2
    private var padAlpha = 0.78f
    private var sixButtonSega = true
    private var dualShockMode = true
    private var oledChargerMode = false
    private var editToolbarAtTop = false
    private var prevTouchMask = 0
    private var prevPs1Mask = 0
    private var disconnectToastShown = false

    // Remap in-tree live hooks
    private var remapModalActive = false
    private var remapSys = ConsoleSystem.NES
    private var awaitingBindSlotId: String? = null
    private var remapDiagTextView: TextView? = null
    private var remapRebuilder: (() -> Unit)? = null

    // Event-driven 640x480 capture bitmap for menu mirror (throttled ~24 FPS on UI changes + 1s keepalive)
    private val uiHandler = Handler(Looper.getMainLooper())
    private var menuCaptureBitmap: Bitmap? = null
    private var menuCaptureCanvas: Canvas? = null
    private var lastMenuCaptureMs = 0L
    private var captureDispatchQueued = false
    private var drawListenerAttached = false
    private val captureDispatchRunnable = Runnable {
        captureDispatchQueued = false
        if (shouldCaptureMenuMirror()) {
            lastMenuCaptureMs = android.os.SystemClock.uptimeMillis()
            captureMirrorFrame()
        }
    }
    private val idleKeepaliveRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (shouldCaptureMenuMirror()) {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastMenuCaptureMs >= 900L && !captureDispatchQueued) {
                    lastMenuCaptureMs = now
                    captureMirrorFrame()
                }
                uiHandler.postDelayed(this, 1000L)
            }
        }
    }
    private val mirrorDrawListener = ViewTreeObserver.OnDrawListener {
        if (shouldCaptureMenuMirror()) {
            scheduleMirrorCapture(immediate = false)
        }
    }

    private val audioProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val tv = pendingTv ?: run {
            val tvPrefs = getSharedPreferences(TV_PREFS, MODE_PRIVATE)
            val savedIp = tvPrefs.getString(KEY_LAST_IP, null)
            val savedName = tvPrefs.getString(KEY_LAST_NAME, "Android TV") ?: "Android TV"
            if (!savedIp.isNullOrBlank()) DiscoveredTv(savedIp, savedName) else null
        } ?: return@registerForActivityResult
        startMirrorConnection(tv, res.resultCode, res.data)
    }

    private val pickBiosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val preferred = selectedConsole
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    BiosManager.importAnyFromUri(this@TvServerActivity, uri, preferredSystem = preferred)
                }
                res.onSuccess { installed ->
                    Toast.makeText(this@TvServerActivity, installed.message, Toast.LENGTH_LONG).show()
                    if (selectedConsole != null && selectedConsole != installed.system) {
                        enterConsoleShell(installed.system)
                    } else {
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                    }
                    if (modalBackdrop.visibility == View.VISIBLE) {
                        showInTreeBiosModal(installed.system)
                    }
                }.onFailure { err ->
                    Toast.makeText(this@TvServerActivity, "Ошибка BIOS: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RomRepository(this)
        ConsoleMirrorHostService.remoteListener = this

        val prefs = getSharedPreferences("igruxa_prefs", MODE_PRIVATE)
        currentShader = ShaderPreset.fromId(prefs.getString("tv_shader_preset_v4", ShaderPreset.XBR2.id), ShaderPreset.XBR2)
        streamQuality = TvStreamQuality.fromId(prefs.getString(KEY_STREAM_QUALITY, TvStreamQuality.BALANCED.id))
        padAlpha = prefs.getFloat("pad_alpha", 0.78f).coerceIn(0.25f, 1.0f)
        sixButtonSega = prefs.getBoolean("sega_6btn", true)
        dualShockMode = HardwareControllerConfig.isPs1DualShockEnabled(this)

        HardwareControllerConfig.resetActivePorts()
        RetroHostHelper.prepareCutoutFullscreen(this)

        buildRootUi()
        setContentView(rootFrame)
        RetroHostHelper.enableImmersiveFullscreen(this)

        lifecycleScope.launch(Dispatchers.IO) {
            BiosManager.ensureBiosReady(this@TvServerActivity)
            BiosManager.ensurePs2BiosReady(this@TvServerActivity)
            withContext(Dispatchers.Main) {
                updateConsolePickerCounts()
                updateShellHeaderAndControllers()
            }
        }

        lifecycleScope.launch {
            ConsoleMirrorHostService.status.collectLatest { st ->
                val prevLoaded = currentStatus.gameLoaded
                val prevPaused = currentStatus.gamePaused
                currentStatus = st
                dualShockMode = st.dualShockMode
                sixButtonSega = st.sixButtonSega
                currentShader = st.shaderPreset

                applyStatusToViews(st, prevLoaded, prevPaused)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleLocalOrRemoteBack()
            }
        })

        refreshLibrary()
        loadCatalog()
        handleIncomingIntent(intent)
        startMirrorCaptureLoop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshLibrary()
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(src: Intent?) {
        val openSys = src?.getStringExtra(EXTRA_OPEN_SYSTEM_ID)?.let { ConsoleSystem.fromId(it) }
        val launchRomId = src?.getStringExtra(EXTRA_LAUNCH_ROM_ID)
        val launchRom = if (!launchRomId.isNullOrBlank()) allLocalRoms.firstOrNull { it.id == launchRomId } else null

        if (launchRom != null) {
            pendingOpenRomId = launchRom.id
            enterConsoleShell(launchRom.system)
        } else if (openSys != null) {
            enterConsoleShell(openSys)
        } else if (selectedConsole == null) {
            showWindow2Picker()
        }

        if (ConsoleMirrorHostService.isCurrentlyRunning()) {
            connectOverlay.visibility = View.GONE
            syncFocusContainment()
            if (launchRom != null) {
                pendingOpenRomId = null
                launchGameOnMirror(launchRom)
            }
            syncHostMenuContext()
            return
        }

        val hostIp = src?.getStringExtra(EXTRA_HOST_IP).orEmpty()
        if (hostIp.isNotBlank()) {
            val port = src?.getIntExtra(EXTRA_HOST_PORT, TvProjectionProtocol.TCP_CONTROL_PORT)
                ?: TvProjectionProtocol.TCP_CONTROL_PORT
            val name = src?.getStringExtra(EXTRA_HOST_NAME) ?: "Android TV"
            startMirrorConnection(DiscoveredTv(hostIp, name, port), Activity.RESULT_CANCELED, null)
        } else {
            connectOverlay.visibility = View.VISIBLE
            mirrorHostContainer.visibility = View.VISIBLE
            playControllerContainer.visibility = View.GONE
            syncFocusContainment()
            scanForTvs()
        }
    }

    private fun applyStatusToViews(st: MirrorHostStatus, prevLoaded: Boolean, prevPaused: Boolean) {
        val audioTag = if (st.hasAudio) "Звук ТВ ✓" else "Видео"
        val pingTag = if (st.rttMs > 0) " · ${st.rttMs} мс" else ""
        val netText = if (st.fps > 0) {
            "${st.hostName}: ${st.fps} FPS · ${String.format("%.1f", st.kbps / 1000.0)} Мбит$pingTag · $audioTag"
        } else {
            st.statusText
        }

        pickerStatsText.text = netText
        shellStatsBadge.text = if (st.fps > 0) "${st.fps} FPS$pingTag · $audioTag" else st.statusText
        if (st.title.isNotBlank()) {
            titleBadge.text = "${st.system.badge} · ${st.title} → ${st.hostName}"
        }
        statsBadge.text = if (st.fps > 0) {
            "${st.fps} FPS · ${String.format("%.1f", st.kbps / 1000.0)} Мбит$pingTag · $audioTag"
        } else {
            st.statusText
        }
        chargerStatsView.text =
            "РЕЖИМ ЗАРЯДКИ (OLED 0%)\n\n" +
                "${st.title.ifBlank { "IGRUXA Стрим" }} → ${st.hostName}\n" +
                "${if (st.fps > 0) "${st.fps} FPS$pingTag · " else ""}$audioTag\n\n" +
                "Геймпад и кнопка PS активны · Home не прервёт игру\n" +
                "Двойной тап по экрану — вернуть пульт"

        if (st.connected) {
            if (connectOverlay.visibility == View.VISIBLE) {
                connectOverlay.visibility = View.GONE
                syncFocusContainment()
                if (mirrorHostContainer.visibility == View.VISIBLE &&
                    pauseOverlay.visibility != View.VISIBLE &&
                    modalBackdrop.visibility != View.VISIBLE &&
                    selectedConsole == null
                ) {
                    firstConsoleCard.post { firstConsoleCard.requestFocus() }
                }
            }
            disconnectToastShown = false
        }

        if (st.gameLoaded && (!prevLoaded || prevPaused != st.gamePaused)) {
            if (!st.gamePaused && pauseOverlay.visibility != View.VISIBLE && modalBackdrop.visibility != View.VISIBLE) {
                switchToGameplayController(st.system)
            }
        } else if (!st.gameLoaded && prevLoaded) {
            pauseOverlay.visibility = View.GONE
            switchToMirrorMenu()
        }

        if (st.errorMessage != null && !st.running && !disconnectToastShown) {
            disconnectToastShown = true
            connectOverlay.visibility = View.VISIBLE
            mirrorHostContainer.visibility = View.VISIBLE
            playControllerContainer.visibility = View.GONE
            pauseOverlay.visibility = View.GONE
            syncFocusContainment()
            connectStatusText.text = "⚠ ${st.errorMessage}"
            Toast.makeText(this, st.errorMessage, Toast.LENGTH_LONG).show()
        }
    }

    private fun buildRootUi() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
        }

        // Mirror host container constrained cleanly to ~4:3 landscape so 640x480 TV mirror looks crisp and proportional
        mirrorHostContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
            addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                val availW = right - left
                val availH = bottom - top
                if (availW > 0 && availH > 0 && ::mirrorUiRoot.isInitialized) {
                    val targetW = (availH * 1.48f).roundToInt().coerceIn(480, availW)
                    val lp = mirrorUiRoot.layoutParams as? FrameLayout.LayoutParams ?: return@addOnLayoutChangeListener
                    if (lp.width != targetW || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                        mirrorUiRoot.post {
                            if (isFinishing || isDestroyed) return@post
                            val curLp = mirrorUiRoot.layoutParams as? FrameLayout.LayoutParams ?: return@post
                            if (curLp.width != targetW || curLp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                                curLp.width = targetW
                                curLp.height = ViewGroup.LayoutParams.MATCH_PARENT
                                curLp.gravity = Gravity.CENTER
                                mirrorUiRoot.layoutParams = curLp
                            }
                        }
                    }
                }
            }
        }

        mirrorUiRoot = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
            setPadding(UiKit.dp(context, 14), UiKit.dp(context, 8), UiKit.dp(context, 14), UiKit.dp(context, 8))
        }

        pickerScreen = buildWindow2PickerScreen()
        shellScreen = buildConsoleShellScreen()
        pauseOverlay = buildInTreePauseOverlay()
        modalBackdrop = buildInTreeModalBackdrop()

        mirrorUiRoot.addView(pickerScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mirrorUiRoot.addView(shellScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mirrorUiRoot.addView(pauseOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mirrorUiRoot.addView(modalBackdrop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        mirrorHostContainer.addView(
            mirrorUiRoot,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
        rootFrame.addView(
            mirrorHostContainer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        playControllerContainer = buildPlayControllerUi()
        playControllerContainer.visibility = View.GONE
        rootFrame.addView(
            playControllerContainer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        connectOverlay = buildTvConnectOverlay()
        rootFrame.addView(
            connectOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    // -------------------------------------------------------------------------
    // WINDOW №2: MIRRORED CONSOLE PICKER (DENDY / SEGA / PS1 / PS2)
    // -------------------------------------------------------------------------
    private fun buildWindow2PickerScreen(): ScrollView {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 8))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(context, 8))
        }
        val brandCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brandCol.addView(TextView(this).apply {
            text = "IGRUXA · НА ЭКРАНЕ (ТВ)"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        })
        pickerStatsText = TextView(this).apply {
            text = "Ожидание ТВ..."
            setTextColor(Color.parseColor(UiKit.EMERALD))
            textSize = 11f
            typeface = Typeface.MONOSPACE
        }
        brandCol.addView(pickerStatsText)

        val disconnectBtn = UiKit.makeHardwareButton(
            this, "Отключить ТВ",
            fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA",
            textSizeSp = 11f, padH = 10, padV = 7
        ).apply {
            setOnClickListener { disconnectAndExit() }
        }
        header.addView(brandCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(disconnectBtn)
        content.addView(header)

        val rowGap = UiKit.dp(this, 8)
        val colGap = UiKit.dp(this, 8)

        val (nesCard, nesMeta) = buildConsoleCard(
            ConsoleSystem.NES, UiKit.NES_RED, "8-BIT",
            "DENDY", "8-бит классика · xBR 2× / 3×"
        ) { enterConsoleShell(ConsoleSystem.NES) }
        firstConsoleCard = nesCard
        nesCardMeta = nesMeta

        val (segaCard, segaMeta) = buildConsoleCard(
            ConsoleSystem.SEGA_MD, UiKit.SEGA_BLUE, "16-BIT",
            "SEGA MD", "6 кнопок · Mortal Kombat / Hollow Knight"
        ) { enterConsoleShell(ConsoleSystem.SEGA_MD) }
        segaCardMeta = segaMeta

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            addView(nesCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = colGap
            })
            addView(segaCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        content.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = rowGap
        })

        val (ps1Card, ps1Meta) = buildConsoleCard(
            ConsoleSystem.PS1, UiKit.PS_INDIGO, "PS1",
            "PS1", "DualShock · 2× NEON · .chd / .cue"
        ) { enterConsoleShell(ConsoleSystem.PS1) }
        ps1CardMeta = ps1Meta

        val (ps2Card, ps2Meta) = buildConsoleCard(
            ConsoleSystem.PS2, UiKit.PS2_CYAN, "PS2",
            "PS2", "PCSX2 · .iso / .chd / .zso"
        ) { enterConsoleShell(ConsoleSystem.PS2) }
        ps2CardMeta = ps2Meta

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            addView(ps1Card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = colGap
            })
            addView(ps2Card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        content.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = rowGap
        })

        val footerCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = UiKit.EMERALD, radiusDp = 10)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 12), UiKit.dp(context, 10))
        }
        pickerGamepadStatus = TextView(this).apply {
            text = "Геймпад и Порт 1: проверка..."
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
        }
        val remapShortcutBtn = UiKit.makeHardwareButton(
            this, "Порт 1 / Кнопки",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF",
            textSizeSp = 11f, padH = 10, padV = 7
        ).apply {
            setOnClickListener { showInTreeControllerConfigModal(ConsoleSystem.PS1) }
        }
        footerCard.addView(pickerGamepadStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        footerCard.addView(remapShortcutBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@TvServerActivity, 8) })
        content.addView(footerCard)

        scroll.addView(content)
        return scroll
    }

    private fun buildConsoleCard(
        system: ConsoleSystem,
        accentHex: String,
        badgeText: String,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): Pair<LinearLayout, TextView> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = accentHex, radiusDp = 10, focusRing = true)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 10), UiKit.dp(context, 10))
            setOnClickListener { onClick() }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(this).apply {
            text = badgeText
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 10f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(UiKit.dp(context, 7), UiKit.dp(context, 3), UiKit.dp(context, 7), UiKit.dp(context, 3))
            background = makeSystemTagBg(context, system)
        }
        val titleTv = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 13f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            setPadding(UiKit.dp(context, 7), 0, 0, 0)
        }
        top.addView(badge)
        top.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(top)
        val metaTv = TextView(this).apply {
            text = "Моих: 0"
            setTextColor(Color.parseColor(accentHex))
            textSize = 10f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(0, UiKit.dp(context, 5), 0, 0)
        }
        card.addView(metaTv)
        card.addView(TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 10f
            setPadding(0, UiKit.dp(context, 2), 0, 0)
        })
        return card to metaTv
    }

    // -------------------------------------------------------------------------
    // CONSOLE SHELL (TV LIBRARY + CATALOG, ZERO LOCAL BUTTONS)
    // -------------------------------------------------------------------------
    private fun buildConsoleShellScreen(): LinearLayout {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(context, 5))
        }
        val backBtn = UiKit.makeHardwareButton(
            this, "← Приставки",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 11f, padH = 9, padV = 6
        ).apply {
            setOnClickListener { showWindow2Picker() }
        }
        shellConsoleBadge = TextView(this).apply {
            textSize = 10f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            setPadding(UiKit.dp(context, 6), UiKit.dp(context, 2), UiKit.dp(context, 6), UiKit.dp(context, 2))
        }
        shellConsoleTitle = TextView(this).apply {
            text = "IGRUXA"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(UiKit.dp(context, 6), 0, UiKit.dp(context, 4), 0)
        }
        shellStatsBadge = TextView(this).apply {
            text = "ТВ ✓"
            textSize = 10f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor(UiKit.EMERALD))
            setPadding(UiKit.dp(context, 4), 0, UiKit.dp(context, 6), 0)
        }
        val tvOffBtn = UiKit.makeHardwareButton(
            this, "Стоп ТВ",
            fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA",
            textSizeSp = 10f, padH = 8, padV = 6
        ).apply {
            setOnClickListener { disconnectAndExit() }
        }
        topBar.addView(backBtn)
        topBar.addView(shellConsoleBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 6)
        })
        topBar.addView(shellConsoleTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(shellStatsBadge)
        topBar.addView(tvOffBtn)
        shell.addView(topBar)

        val shellActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val addFileBtn = UiKit.makeHardwareButton(
            this, "+ ФАЙЛ",
            fillHex = "#10241D", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0",
            textSizeSp = 10f, padH = 8, padV = 6
        ).apply {
            setOnClickListener { pickFilesLauncher.launch(arrayOf("*/*")) }
        }
        val addFolderBtn = UiKit.makeHardwareButton(
            this, "+ ПАПКА",
            fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD",
            textSizeSp = 10f, padH = 8, padV = 6
        ).apply {
            setOnClickListener { pickFolderLauncher.launch(null) }
        }
        shellBiosBtn = UiKit.makeHardwareButton(
            this, "BIOS",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#C7D2FE",
            textSizeSp = 10f, padH = 8, padV = 6
        ).apply {
            setOnClickListener { showInTreeBiosModal() }
        }
        shellActionsRow.addView(addFileBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        shellActionsRow.addView(addFolderBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 5)
        })
        shellActionsRow.addView(shellBiosBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 5)
        })
        shell.addView(shellActionsRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@TvServerActivity, 5) })

        ps2ConfigRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        ps2RendererBtn = UiKit.makeHardwareButton(
            this, "Видео: Vulkan",
            fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD",
            textSizeSp = 10f, padH = 8, padV = 6
        ).apply {
            setOnClickListener { showInTreePs2RendererModal() }
        }
        ps2PrefsBtn = UiKit.makeHardwareButton(
            this, "PS2: 1× · Быстрый",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 10f, padH = 8, padV = 6
        ).apply {
            setOnClickListener { showInTreePs2SettingsModal() }
        }
        ps2ConfigRow.addView(ps2RendererBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ps2ConfigRow.addView(ps2PrefsBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 5)
        })
        shell.addView(ps2ConfigRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@TvServerActivity, 5) })

        val padCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_PANEL, accentHex = UiKit.BORDER_ACTIVE, radiusDp = 8)
            setPadding(UiKit.dp(context, 8), UiKit.dp(context, 6), UiKit.dp(context, 8), UiKit.dp(context, 6))
        }
        padStatusText = TextView(this).apply {
            text = "Порт 1: проверка..."
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 10f
            isSingleLine = true
        }
        port1CycleBtn = UiKit.makeHardwareButton(
            this, "Порт 1",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
            textSizeSp = 10f, padH = 8, padV = 5
        ).apply {
            setOnClickListener {
                val next = HardwareControllerConfig.getPort1Priority(this@TvServerActivity).next()
                HardwareControllerConfig.setPort1Priority(this@TvServerActivity, next)
                Toast.makeText(this@TvServerActivity, next.label, Toast.LENGTH_SHORT).show()
                updateShellHeaderAndControllers()
            }
        }
        dualShockBtn = UiKit.makeHardwareButton(
            this, "DualShock",
            fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF",
            textSizeSp = 10f, padH = 8, padV = 5
        ).apply {
            setOnClickListener {
                val next = !HardwareControllerConfig.isPs1DualShockEnabled(this@TvServerActivity)
                HardwareControllerConfig.setPs1DualShockEnabled(this@TvServerActivity, next)
                updateShellHeaderAndControllers()
            }
        }
        padRemapBtn = UiKit.makeHardwareButton(
            this, "Кнопки / Тест",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 10f, padH = 8, padV = 5
        ).apply {
            setOnClickListener {
                showInTreeControllerConfigModal(selectedConsole ?: ConsoleSystem.NES)
            }
        }
        padCard.addView(padStatusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        padCard.addView(port1CycleBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 6)
        })
        padCard.addView(dualShockBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 5)
        })
        padCard.addView(padRemapBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 5)
        })
        shell.addView(padCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@TvServerActivity, 6) })

        val mainTabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = UiKit.makeCardDrawable(this@TvServerActivity, fillHex = UiKit.SURFACE_KEY_ALT, radiusDp = 8)
            setPadding(UiKit.dp(context, 3), UiKit.dp(context, 3), UiKit.dp(context, 3), UiKit.dp(context, 3))
        }
        navMyGames = UiKit.makeHardwareButton(this, "МОИ ИГРЫ", textSizeSp = 11f, padV = 7).apply {
            setOnClickListener { switchShellTab(ShellTab.MY_GAMES) }
        }
        navCatalog = UiKit.makeHardwareButton(this, "КАТАЛОГ ИГР", textSizeSp = 11f, padV = 7).apply {
            setOnClickListener { switchShellTab(ShellTab.CATALOG) }
        }
        mainTabsRow.addView(navMyGames, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        mainTabsRow.addView(navCatalog, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 4)
        })
        shell.addView(mainTabsRow)

        catalogBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, UiKit.dp(this@TvServerActivity, 6), 0, UiKit.dp(this@TvServerActivity, 4))
        }
        searchInput = EditText(this).apply {
            hint = "Поиск игры..."
            setHintTextColor(Color.parseColor("#5B657A"))
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            background = UiKit.makeCardDrawable(this@TvServerActivity, fillHex = UiKit.SURFACE_PANEL, radiusDp = 6)
            setPadding(UiKit.dp(this@TvServerActivity, 10), UiKit.dp(this@TvServerActivity, 7), UiKit.dp(this@TvServerActivity, 10), UiKit.dp(this@TvServerActivity, 7))
            textSize = 12f
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    renderActiveList()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        catalogStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor(UiKit.AMBER))
            textSize = 10f
            setPadding(UiKit.dp(this@TvServerActivity, 8), 0, 0, 0)
        }
        catalogBar.addView(searchInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        catalogBar.addView(catalogStatusText)
        shell.addView(catalogBar)

        emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(this@TvServerActivity, accentHex = UiKit.AMBER)
            setPadding(UiKit.dp(this@TvServerActivity, 14), UiKit.dp(this@TvServerActivity, 12), UiKit.dp(this@TvServerActivity, 14), UiKit.dp(this@TvServerActivity, 12))
            addView(TextView(context).apply {
                text = "Для этой приставки пока нет игр"
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
            })
            emptyStateDesc = TextView(context).apply {
                text = "Открой «КАТАЛОГ ИГР» и скачай игру сразу с запуском на ТВ."
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                textSize = 11f
                setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 10))
            }
            addView(emptyStateDesc)
            addView(UiKit.makeHardwareButton(
                context, "Открыть каталог игр",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE", textSizeSp = 12f, padV = 8
            ).apply {
                setOnClickListener { switchShellTab(ShellTab.CATALOG) }
            })
            emptyBiosBtn = UiKit.makeHardwareButton(
                context, "Выбрать PS2 BIOS (.bin / .rom / .zip)",
                fillHex = "#2E1518", strokeHex = UiKit.AMBER, textHex = "#FDE68A", textSizeSp = 11f, padV = 8
            ).apply {
                visibility = View.GONE
                setOnClickListener { showInTreeBiosModal(selectedConsole ?: ConsoleSystem.PS2) }
            }
            addView(emptyBiosBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(context, 6) })
        }
        shell.addView(emptyState, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = UiKit.dp(this@TvServerActivity, 6) })

        localAdapter = TvRomAdapter(
            onLaunchTv = { rom -> launchGameOnMirror(rom) },
            onDelete = { rom -> showInTreeDeleteModal(rom) }
        )
        catalogAdapter = TvCatalogAdapter(
            isDownloaded = { game -> findDownloadedMatch(game) != null },
            isDownloading = { game -> downloadingId == game.id },
            getProgress = { downloadPercent },
            onLaunchOrDownloadTv = { game -> handleCatalogLaunchOnTv(game) }
        )

        recyclerView = RecyclerView(this).apply {
            id = View.generateViewId()
            layoutManager = LinearLayoutManager(this@TvServerActivity)
            adapter = localAdapter
            itemAnimator = null
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            setPadding(0, UiKit.dp(this@TvServerActivity, 4), 0, UiKit.dp(this@TvServerActivity, 6))
            clipToPadding = false
        }
        searchInput.nextFocusDownId = recyclerView.id
        shell.addView(recyclerView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return shell
    }

    // -------------------------------------------------------------------------
    // IN-TREE PAUSE MENU + SUB-MODALS (STREAMED TO TV!)
    // -------------------------------------------------------------------------
    private fun buildInTreePauseOverlay(): FrameLayout {
        val backdrop = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#D907090E"))
            visibility = View.GONE
            isClickable = true
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(
                this@TvServerActivity, accentHex = UiKit.EMERALD,
                fillHex = UiKit.SURFACE_PANEL, strokeHex = UiKit.BORDER_ACTIVE, radiusDp = 10
            )
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 12), UiKit.dp(context, 16), UiKit.dp(context, 12))
            isClickable = true
        }
        pauseTitleText = TextView(this).apply {
            text = "Меню консоли"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        }
        pauseSubtitleText = TextView(this).apply {
            text = "Единая сессия на ТВ · Без разрыва соединения"
            textSize = 10f
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            setPadding(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 8))
        }
        panel.addView(pauseTitleText)
        panel.addView(pauseSubtitleText)

        pauseButtonsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val scroll = ScrollView(this).apply {
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(pauseButtonsContainer)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        backdrop.addView(
            panel,
            FrameLayout.LayoutParams(UiKit.dp(this, 430), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER).apply {
                topMargin = UiKit.dp(this@TvServerActivity, 10)
                bottomMargin = UiKit.dp(this@TvServerActivity, 10)
            }
        )
        return backdrop
    }

    private fun openPauseMenu() {
        val st = currentStatus
        if (!st.gameLoaded) {
            showWindow2Picker()
            return
        }
        ConsoleMirrorHostService.activeHost?.setGamePaused(true)
        pauseOverlay.visibility = View.VISIBLE
        mirrorHostContainer.visibility = View.VISIBLE
        playControllerContainer.visibility = View.GONE
        pauseTitleText.text = st.title.ifBlank { "Меню консоли" }
        pauseSubtitleText.text = "${st.system.badge} → ${st.hostName} · Кнопка PS = Назад в игру"
        rebuildPauseButtons(focusTag = "resume")
        syncHostMenuContext()
    }

    private fun closePauseMenuAndResumeGame() {
        pauseOverlay.visibility = View.GONE
        modalBackdrop.visibility = View.GONE
        remapModalActive = false
        awaitingBindSlotId = null
        ConsoleMirrorHostService.activeHost?.setGamePaused(false)
        if (currentStatus.gameLoaded) {
            switchToGameplayController(currentStatus.system)
        } else {
            switchToMirrorMenu()
        }
    }

    private fun rebuildPauseButtons(focusTag: String? = null) {
        pauseButtonsContainer.removeAllViews()
        val host = ConsoleMirrorHostService.activeHost
        val st = currentStatus
        val sys = st.system
        val gap = UiKit.dp(this, 6)

        val resumeBtn = UiKit.makeHardwareButton(
            this, "Продолжить игру",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", textSizeSp = 12f, padV = 8
        ).apply {
            tag = "resume"
            setOnClickListener { closePauseMenuAndResumeGame() }
        }
        pauseButtonsContainer.addView(resumeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        val slRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        slRow.addView(UiKit.makeHardwareButton(this, "Сохранить (1–3)", textSizeSp = 11f, padV = 8).apply {
            setOnClickListener { showInTreeSlotModal(isSave = true) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        slRow.addView(UiKit.makeHardwareButton(this, "Загрузить (1–3)", textSizeSp = 11f, padV = 8).apply {
            setOnClickListener { showInTreeSlotModal(isSave = false) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
        pauseButtonsContainer.addView(slRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        val switchWindowBtn = UiKit.makeHardwareButton(
            this, "Выбрать другую игру / приставку (Окно №2)",
            fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE", textSizeSp = 12f, padV = 8
        ).apply {
            setOnClickListener {
                pauseOverlay.visibility = View.GONE
                host?.returnToMenuShell()
                showWindow2Picker()
            }
        }
        pauseButtonsContainer.addView(switchWindowBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        val fRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fRow.addView(UiKit.makeHardwareButton(
            this, "Фильтр: ${DaisyQuickMenuOverlay.shortFilterName(currentShader, sys)}",
            fillHex = "#241D10", strokeHex = UiKit.AMBER, textHex = "#FDE68A", textSizeSp = 11f, padV = 8
        ).apply {
            setOnClickListener { showInTreeShaderModal() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pauseButtonsContainer.addView(UiKit.makeHardwareButton(
            this, "Стрим ТВ: ${streamQuality.shortLabel} (60 FPS)",
            fillHex = "#10241D", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0", textSizeSp = 11f, padV = 8
        ).apply {
            setOnClickListener {
                streamQuality = streamQuality.next()
                getSharedPreferences("igruxa_prefs", MODE_PRIVATE).edit()
                    .putString(KEY_STREAM_QUALITY, streamQuality.id).apply()
                Toast.makeText(
                    this@TvServerActivity,
                    "${streamQuality.shortLabel}: переподключи ТВ для нового разрешения",
                    Toast.LENGTH_SHORT
                ).show()
                rebuildPauseButtons()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = gap
        })

        fRow.addView(UiKit.makeHardwareButton(
            this, "OLED 0% экран",
            fillHex = "#090D16", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0", textSizeSp = 11f, padV = 8
        ).apply {
            setOnClickListener {
                closePauseMenuAndResumeGame()
                setOledChargerMode(true)
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply { marginStart = gap })
        pauseButtonsContainer.addView(fRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        val padRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        padRow.addView(UiKit.makeHardwareButton(this, "Порт 1 / Кнопки", textSizeSp = 11f, padV = 8).apply {
            setOnClickListener { showInTreeControllerConfigModal(sys) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        padRow.addView(UiKit.makeHardwareButton(this, "Макет кнопок", textSizeSp = 11f, padV = 8).apply {
            setOnClickListener {
                closePauseMenuAndResumeGame()
                startEditMode()
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
        pauseButtonsContainer.addView(padRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        if (sys == ConsoleSystem.PS1 || sys == ConsoleSystem.PS2) {
            val psRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            psRow.addView(UiKit.makeHardwareButton(
                this, if (dualShockMode) "DualShock ✓" else "PS1 Digital", textSizeSp = 11f, padV = 8
            ).apply {
                setOnClickListener {
                    val ds = host?.toggleDualShockMode() ?: !dualShockMode
                    dualShockMode = ds
                    ps1Pad?.analogVisible = ds
                    rebuildPauseButtons()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (st.discCount > 1) {
                psRow.addView(UiKit.makeHardwareButton(
                    this, "Диск (${st.currentDisc}/${st.discCount})",
                    fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF", textSizeSp = 11f, padV = 8
                ).apply {
                    setOnClickListener { showInTreeDiscModal() }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
            }
            pauseButtonsContainer.addView(psRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })
            if (sys == ConsoleSystem.PS2) {
                val renderer = RetroHostHelper.getPs2Renderer(this)
                val resScale = RetroHostHelper.getPs2ResScale(this)
                val speedMode = RetroHostHelper.getPs2SpeedMode(this)
                val filter = RetroHostHelper.getPs2Filter(this)
                val ws = RetroHostHelper.isPs2Widescreen(this)

                val ps2RendRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                ps2RendRow.addView(UiKit.makeHardwareButton(
                    this,
                    "Рендер: ${RetroHostHelper.shortPs2RendererLabel(renderer, this@TvServerActivity)}",
                    fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD", textSizeSp = 10f, padV = 8
                ).apply {
                    setOnClickListener {
                        val next = RetroHostHelper.nextPs2Renderer(renderer)
                        RetroHostHelper.setPs2Renderer(this@TvServerActivity, next)
                        Toast.makeText(
                            this@TvServerActivity,
                            "PS2 рендер: ${RetroHostHelper.shortPs2RendererLabel(next, this@TvServerActivity)} (перезапуск на ТВ)",
                            Toast.LENGTH_SHORT
                        ).show()
                        host?.reloadCurrentGame()
                        closePauseMenuAndResumeGame()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f))
                ps2RendRow.addView(UiKit.makeHardwareButton(
                    this,
                    "Разреш.: ${RetroHostHelper.shortPs2ResLabel(resScale, this@TvServerActivity)}",
                    fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD", textSizeSp = 10f, padV = 8
                ).apply {
                    setOnClickListener {
                        showInTreePs2ResModal(fromPauseMenu = true)
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply { marginStart = gap })
                pauseButtonsContainer.addView(ps2RendRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap })

                val ps2CfgRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                ps2CfgRow.addView(UiKit.makeHardwareButton(
                    this,
                    "Режим: ${RetroHostHelper.shortPs2SpeedLabel(speedMode)}",
                    fillHex = "#0F2922", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0", textSizeSp = 10f, padV = 8
                ).apply {
                    setOnClickListener {
                        val next = RetroHostHelper.nextPs2SpeedMode(speedMode)
                        RetroHostHelper.setPs2SpeedMode(this@TvServerActivity, next)
                        host?.applyPs2RuntimeOptions(next, filter, resScale)
                        rebuildPauseButtons()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f))
                ps2CfgRow.addView(UiKit.makeHardwareButton(
                    this,
                    "Текстуры: ${RetroHostHelper.shortPs2FilterLabel(filter)}",
                    textSizeSp = 10f, padV = 8
                ).apply {
                    setOnClickListener {
                        val next = RetroHostHelper.nextPs2Filter(filter)
                        RetroHostHelper.setPs2Filter(this@TvServerActivity, next)
                        host?.applyPs2RuntimeOptions(speedMode, next, resScale)
                        rebuildPauseButtons()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply { marginStart = gap })
                ps2CfgRow.addView(UiKit.makeHardwareButton(
                    this,
                    if (ws) "16:9: Вкл" else "16:9: Выкл",
                    textSizeSp = 10f, padV = 8
                ).apply {
                    setOnClickListener {
                        RetroHostHelper.setPs2Widescreen(this@TvServerActivity, !ws)
                        host?.reloadCurrentGame()
                        closePauseMenuAndResumeGame()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.78f).apply { marginStart = gap })
                pauseButtonsContainer.addView(ps2CfgRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap })
            }
        } else if (sys == ConsoleSystem.SEGA_MD) {
            pauseButtonsContainer.addView(UiKit.makeHardwareButton(
                this, if (sixButtonSega) "Sega Геймпад: 6 кнопок ✓" else "Sega Геймпад: 3 кнопки ✓",
                textSizeSp = 11f, padV = 8
            ).apply {
                setOnClickListener {
                    val six = host?.toggleSegaButtons() ?: !sixButtonSega
                    sixButtonSega = six
                    classicPad?.setSystem(ConsoleSystem.SEGA_MD, six)
                    rebuildPauseButtons()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = gap
            })
        }

        val endRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        endRow.addView(UiKit.makeHardwareButton(this, "Reset", textSizeSp = 11f, padV = 8).apply {
            setOnClickListener {
                host?.resetConsole()
                closePauseMenuAndResumeGame()
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f))
        endRow.addView(UiKit.makeHardwareButton(
            this, "Отключить ТВ",
            fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA", textSizeSp = 11f, padV = 8
        ).apply {
            setOnClickListener { disconnectAndExit() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply { marginStart = gap })
        pauseButtonsContainer.addView(endRow)

        val f = focusTag?.let { pauseButtonsContainer.findViewWithTag<View>(it) } ?: resumeBtn
        f.post { f.requestFocus() }
    }

    private fun buildInTreeModalBackdrop(): FrameLayout {
        val bg = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#E005070B"))
            visibility = View.GONE
            isClickable = true
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        modalCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(
                this@TvServerActivity, accentHex = UiKit.AMBER,
                fillHex = UiKit.SURFACE_PANEL, strokeHex = UiKit.BORDER_ACTIVE, radiusDp = 10
            )
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 12), UiKit.dp(context, 16), UiKit.dp(context, 12))
            isClickable = true
        }
        modalTitle = TextView(this).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        }
        modalSubtitle = TextView(this).apply {
            textSize = 10f
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            setPadding(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 8))
        }
        modalCard.addView(modalTitle)
        modalCard.addView(modalSubtitle)

        modalContentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val scroll = ScrollView(this).apply {
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(modalContentContainer)
        }
        modalCard.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        modalCard.addView(UiKit.makeHardwareButton(
            this, "Закрыть",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED, textSizeSp = 11f, padV = 7
        ).apply {
            setOnClickListener { closeInTreeModal() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@TvServerActivity, 6)
        })

        bg.addView(
            modalCard,
            FrameLayout.LayoutParams(UiKit.dp(this, 440), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER).apply {
                topMargin = UiKit.dp(this@TvServerActivity, 10)
                bottomMargin = UiKit.dp(this@TvServerActivity, 10)
            }
        )
        return bg
    }

    private fun openInTreeModal(
        title: String,
        subtitle: String,
        accentHex: String,
        onClose: (() -> Unit)? = null,
        builder: (LinearLayout) -> Unit
    ) {
        remapModalActive = false
        awaitingBindSlotId = null
        remapDiagTextView = null
        remapRebuilder = null
        modalCloseListener = onClose
        modalCard.background = UiKit.makeCardDrawable(
            this, accentHex = accentHex, fillHex = UiKit.SURFACE_PANEL,
            strokeHex = UiKit.BORDER_ACTIVE, radiusDp = 10
        )
        modalTitle.text = title
        modalSubtitle.text = subtitle
        modalContentContainer.removeAllViews()
        builder(modalContentContainer)
        modalBackdrop.visibility = View.VISIBLE
        syncFocusContainment()
        syncHostMenuContext()
        modalContentContainer.post {
            if (!modalContentContainer.requestFocus(View.FOCUS_DOWN)) {
                modalBackdrop.requestFocus(View.FOCUS_DOWN)
            }
        }
    }

    private fun closeInTreeModal() {
        modalBackdrop.visibility = View.GONE
        remapModalActive = false
        awaitingBindSlotId = null
        remapDiagTextView = null
        remapRebuilder = null
        val cb = modalCloseListener
        modalCloseListener = null
        cb?.invoke()
        syncFocusContainment()
        syncHostMenuContext()
        when {
            pauseOverlay.visibility == View.VISIBLE -> pauseButtonsContainer.post { pauseButtonsContainer.requestFocus(View.FOCUS_DOWN) }
            shellScreen.visibility == View.VISIBLE -> recyclerView.post { recyclerView.requestFocus(View.FOCUS_DOWN) }
            pickerScreen.visibility == View.VISIBLE -> firstConsoleCard.post { firstConsoleCard.requestFocus() }
        }
    }

    private fun showInTreeSlotModal(isSave: Boolean) {
        val host = ConsoleMirrorHostService.activeHost
        val gap = UiKit.dp(this, 6)
        openInTreeModal(
            title = if (isSave) "Сохранить на телефоне" else "Загрузить с телефона",
            subtitle = "Слоты сохраняются на сервере телефона",
            accentHex = if (isSave) UiKit.EMERALD else UiKit.SEGA_BLUE
        ) { col ->
            (1..3).forEachIndexed { idx, slot ->
                val b = UiKit.makeHardwareButton(
                    this, if (isSave) "Сохранить в Слот $slot" else "Загрузить Слот $slot",
                    fillHex = UiKit.SURFACE_KEY, strokeHex = if (isSave) UiKit.EMERALD else UiKit.SEGA_BLUE,
                    textSizeSp = 12f, padV = 9
                ).apply {
                    setOnClickListener {
                        if (isSave) {
                            host?.saveStateSlot(slot) { ok ->
                                runOnUiThread {
                                    Toast.makeText(this@TvServerActivity, if (ok) "Сохранено в слот $slot" else "Ошибка сохранения", Toast.LENGTH_SHORT).show()
                                    closeInTreeModal()
                                    closePauseMenuAndResumeGame()
                                }
                            }
                        } else {
                            host?.loadStateSlot(slot) { ok ->
                                runOnUiThread {
                                    Toast.makeText(this@TvServerActivity, if (ok) "Загружен слот $slot" else "Слот $slot пуст", Toast.LENGTH_SHORT).show()
                                    closeInTreeModal()
                                    closePauseMenuAndResumeGame()
                                }
                            }
                        }
                    }
                }
                col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                })
                if (idx == 0) b.post { b.requestFocus() }
            }
        }
    }

    private fun showInTreeShaderModal() {
        val host = ConsoleMirrorHostService.activeHost
        val gap = UiKit.dp(this, 6)
        openInTreeModal(
            title = "Фильтр картинки на ТВ",
            subtitle = "По умолчанию: xBR 2× / 2× NEON HD (60 FPS)",
            accentHex = UiKit.AMBER
        ) { col ->
            var focusTarget: View? = null
            for (preset in ShaderPreset.forDevice(isTv = true)) {
                val sel = preset == currentShader
                val b = UiKit.makeHardwareButton(
                    this, if (sel) "✓ ${preset.label}" else preset.label,
                    fillHex = if (sel) "#133528" else UiKit.SURFACE_KEY,
                    strokeHex = if (sel) UiKit.EMERALD else UiKit.BORDER_SUBTLE,
                    textHex = if (sel) "#D1FAE5" else UiKit.TEXT_MAIN,
                    textSizeSp = 12f, padV = 8
                ).apply {
                    setOnClickListener {
                        currentShader = preset
                        host?.applyShaderPreset(preset)
                        closeInTreeModal()
                        rebuildPauseButtons()
                    }
                }
                if (sel) focusTarget = b
                col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                })
            }
            (focusTarget ?: col.getChildAt(0))?.let { v -> v.post { v.requestFocus() } }
        }
    }

    private fun showInTreeDiscModal() {
        val host = ConsoleMirrorHostService.activeHost
        val st = currentStatus
        val gap = UiKit.dp(this, 6)
        openInTreeModal(
            title = "Выбор диска PS1",
            subtitle = "Всего дисков: ${st.discCount}",
            accentHex = UiKit.PS_INDIGO
        ) { col ->
            for (num in 1..st.discCount.coerceAtLeast(1)) {
                val sel = num == st.currentDisc
                val b = UiKit.makeHardwareButton(
                    this, if (sel) "✓ Диск $num" else "Диск $num",
                    fillHex = if (sel) "#1E1B4B" else UiKit.SURFACE_KEY,
                    strokeHex = if (sel) UiKit.PS_INDIGO else UiKit.BORDER_SUBTLE,
                    textSizeSp = 12f, padV = 9
                ).apply {
                    setOnClickListener {
                        host?.changeDisk(num - 1)
                        closeInTreeModal()
                        closePauseMenuAndResumeGame()
                    }
                }
                col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                })
            }
        }
    }

    private fun showInTreeDeleteModal(rom: RomEntry) {
        val gap = UiKit.dp(this, 8)
        openInTreeModal(
            title = "Удалить «${rom.title}»?",
            subtitle = "${rom.system.displayName} · ${rom.formattedSize()}",
            accentHex = UiKit.NES_RED
        ) { col ->
            val delBtn = UiKit.makeHardwareButton(
                this, "Удалить ROM",
                fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA",
                textSizeSp = 12f, padV = 9
            ).apply {
                setOnClickListener {
                    repo.deleteRom(rom.id)
                    refreshLibrary()
                    closeInTreeModal()
                }
            }
            col.addView(delBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = gap
            })
            delBtn.post { delBtn.requestFocus() }
        }
    }

    private fun showInTreeBiosModal(targetSys: ConsoleSystem = selectedConsole ?: ConsoleSystem.PS1) {
        val gap = UiKit.dp(this, 6)
        if (targetSys == ConsoleSystem.PS2) {
            val status = BiosManager.getPs2Status(this)
            val info = "Папка: pcsx2/bios · ${if (status.hasBios) status.files.joinToString(", ") else "PS2 BIOS не установлен (.bin / .rom 4–8 МБ)"}"
            openInTreeModal(
                title = "PS2 (PCSX2) BIOS Менеджер",
                subtitle = info,
                accentHex = UiKit.PS2_CYAN
            ) { col ->
                val b0 = UiKit.makeHardwareButton(this, "Автопоиск PS2 BIOS в Download / PCSX2", textSizeSp = 12f, padV = 8).apply {
                    setOnClickListener {
                        lifecycleScope.launch(Dispatchers.IO) {
                            val st = BiosManager.ensurePs2BiosReady(this@TvServerActivity)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@TvServerActivity, st.lastAutoMessage ?: st.shortLabel(), Toast.LENGTH_LONG).show()
                                updateShellHeaderAndControllers()
                                updateConsolePickerCounts()
                                showInTreeBiosModal(ConsoleSystem.PS2)
                            }
                        }
                    }
                }
                col.addView(b0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
                col.addView(UiKit.makeHardwareButton(this, "Выбрать .bin / .rom / .zip PS2 BIOS на телефоне", textSizeSp = 12f, padV = 8).apply {
                    setOnClickListener { pickBiosLauncher.launch(arrayOf("*/*")) }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
                col.addView(UiKit.makeHardwareButton(
                    this, "Очистить PS2 BIOS",
                    fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA", textSizeSp = 12f, padV = 8
                ).apply {
                    setOnClickListener {
                        BiosManager.clearPs2Bios(this@TvServerActivity)
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                        showInTreeBiosModal(ConsoleSystem.PS2)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                b0.post { b0.requestFocus() }
            }
            return
        }
        val status = BiosManager.getStatus(this)
        val info = "Состояние: ${if (status.hasRealBios) status.files.joinToString(", ") else "внешний BIOS не установлен"} · " +
            "Режим: ${if (status.preferHle || !status.hasRealBios) "Встроенный HLE" else "Sony BIOS ✓"}"
        openInTreeModal(
            title = "PS1 BIOS Менеджер",
            subtitle = info,
            accentHex = UiKit.PS_INDIGO
        ) { col ->
            val b0 = UiKit.makeHardwareButton(this, "Автопоиск BIOS в Download", textSizeSp = 12f, padV = 8).apply {
                setOnClickListener {
                    lifecycleScope.launch(Dispatchers.IO) {
                        val st = BiosManager.ensureBiosReady(this@TvServerActivity)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@TvServerActivity, st.lastAutoMessage ?: st.shortLabel(), Toast.LENGTH_LONG).show()
                            updateShellHeaderAndControllers()
                            updateConsolePickerCounts()
                            showInTreeBiosModal(ConsoleSystem.PS1)
                        }
                    }
                }
            }
            col.addView(b0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
            col.addView(UiKit.makeHardwareButton(this, "Выбрать .bin / .zip BIOS на телефоне", textSizeSp = 12f, padV = 8).apply {
                setOnClickListener { pickBiosLauncher.launch(arrayOf("*/*")) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
            col.addView(UiKit.makeHardwareButton(
                this,
                if (status.preferHle) "Использовать оригинальный BIOS" else "Переключить на встроенный HLE",
                textSizeSp = 12f, padV = 8
            ).apply {
                setOnClickListener {
                    BiosManager.setPreferHle(this@TvServerActivity, !status.preferHle)
                    updateShellHeaderAndControllers()
                    showInTreeBiosModal(ConsoleSystem.PS1)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
            col.addView(UiKit.makeHardwareButton(
                this, "Очистить внешний BIOS",
                fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA", textSizeSp = 12f, padV = 8
            ).apply {
                setOnClickListener {
                    BiosManager.clearCustomBios(this@TvServerActivity)
                    updateShellHeaderAndControllers()
                    updateConsolePickerCounts()
                    showInTreeBiosModal(ConsoleSystem.PS1)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            b0.post { b0.requestFocus() }
        }
    }

    private fun showInTreePs2RendererModal() {
        val current = RetroHostHelper.getPs2Renderer(this)
        val profile = RetroHostHelper.getPs2DeviceProfile(this)
        val recLabel = RetroHostHelper.shortPs2RendererLabel(profile.recommendedRenderer)
        val gap = UiKit.dp(this, 6)
        openInTreeModal(
            title = "Видеодвижок PS2 (до запуска)",
            subtitle = "Профиль: ${RetroHostHelper.formatPs2ProfileSummary(this)}",
            accentHex = UiKit.PS2_CYAN
        ) { col ->
            val items = listOf(
                Triple("Auto", "Авто (Реком. $recLabel · под устройство)", UiKit.PS2_CYAN),
                Triple("Vulkan", "Vulkan (Быстрый на GPU)", UiKit.PS2_CYAN),
                Triple("OpenGL", "OpenGL (Стабильный аппаратный)", UiKit.EMERALD),
                Triple("Software (SW)", "Software (Безопасный CPU)", UiKit.AMBER)
            )
            var focusTarget: View? = null
            for ((value, label, accent) in items) {
                val sel = current == value || (value == "Software (SW)" && current == "Software (HW)")
                val b = UiKit.makeHardwareButton(
                    this,
                    if (sel) "✓ $label" else label,
                    fillHex = if (sel) "#0E2235" else UiKit.SURFACE_KEY,
                    strokeHex = if (sel) accent else UiKit.BORDER_SUBTLE,
                    textHex = if (sel) "#E0F2FE" else UiKit.TEXT_MAIN,
                    textSizeSp = 12f,
                    padV = 9
                ).apply {
                    setOnClickListener {
                        RetroHostHelper.setPs2Renderer(this@TvServerActivity, value)
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                        closeInTreeModal()
                        Toast.makeText(
                            this@TvServerActivity,
                            "PS2 видео: ${RetroHostHelper.shortPs2RendererLabel(value, this@TvServerActivity)}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                if (sel) focusTarget = b
                col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                })
            }
            (focusTarget ?: col.getChildAt(0))?.let { v -> v.post { v.requestFocus() } }
        }
    }

    private fun showInTreePs2ResModal(fromPauseMenu: Boolean) {
        val current = RetroHostHelper.getPs2ResScale(this)
        val effTag = RetroHostHelper.ps2ResMultiplierTag(
            RetroHostHelper.getPs2DeviceProfile(this).recommendedResScale
        )
        val gap = UiKit.dp(this, 6)
        var selectionMade = false
        openInTreeModal(
            title = "Разрешение PS2 (PCSX2)",
            subtitle = "База PS2 ~640×448 (480p) · Выбор от 1× до 4× (2K) / 8× (5K)",
            accentHex = UiKit.PS2_CYAN,
            onClose = {
                if (!selectionMade && !fromPauseMenu) {
                    modalBackdrop.post { showInTreePs2SettingsModal() }
                }
            }
        ) { col ->
            var focusTarget: View? = null
            for (opt in RetroHostHelper.PS2_RES_OPTIONS) {
                val sel = current == opt.value
                val title = if (opt.value == "auto") "Авто (под устройство · $effTag)" else opt.title
                val b = UiKit.makeHardwareButton(
                    this,
                    if (sel) "✓ $title" else title,
                    fillHex = if (sel) "#0E2235" else UiKit.SURFACE_KEY,
                    strokeHex = if (sel) opt.accentHex else UiKit.BORDER_SUBTLE,
                    textHex = if (sel) "#E0F2FE" else UiKit.TEXT_MAIN,
                    textSizeSp = 11f,
                    padV = 8
                ).apply {
                    setOnClickListener {
                        selectionMade = true
                        RetroHostHelper.setPs2ResScale(this@TvServerActivity, opt.value)
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                        if (fromPauseMenu) {
                            closeInTreeModal()
                            if (opt.value != current) {
                                Toast.makeText(
                                    this@TvServerActivity,
                                    "PS2: ${RetroHostHelper.shortPs2ResLabel(opt.value, this@TvServerActivity)} (перезапуск на ТВ)",
                                    Toast.LENGTH_SHORT
                                ).show()
                                ConsoleMirrorHostService.activeHost?.reloadCurrentGame()
                                closePauseMenuAndResumeGame()
                            } else {
                                rebuildPauseButtons()
                            }
                        } else {
                            showInTreePs2SettingsModal()
                        }
                    }
                }
                if (sel) focusTarget = b
                col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                })
            }
            (focusTarget ?: col.getChildAt(0))?.let { v -> v.post { v.requestFocus() } }
        }
    }

    private fun showInTreePs2SettingsModal() {
        val gap = UiKit.dp(this, 6)
        val curRes = RetroHostHelper.getPs2ResScale(this)
        val curSpeed = RetroHostHelper.getPs2SpeedMode(this)
        val curFilter = RetroHostHelper.getPs2Filter(this)
        val curWs = RetroHostHelper.isPs2Widescreen(this)
        openInTreeModal(
            title = "Настройки PS2 (PCSX2)",
            subtitle = "Профиль: ${RetroHostHelper.formatPs2ProfileSummary(this)}",
            accentHex = UiKit.PS2_CYAN
        ) { col ->
            val b0 = UiKit.makeHardwareButton(
                this, "Разрешение: ${RetroHostHelper.shortPs2ResLabel(curRes, this)}",
                fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD", textSizeSp = 12f, padV = 9
            ).apply {
                setOnClickListener {
                    showInTreePs2ResModal(fromPauseMenu = false)
                }
            }
            col.addView(b0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })

            col.addView(UiKit.makeHardwareButton(
                this, "Режим: ${RetroHostHelper.shortPs2SpeedLabel(curSpeed)}",
                fillHex = "#0F2922", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0", textSizeSp = 12f, padV = 9
            ).apply {
                setOnClickListener {
                    RetroHostHelper.setPs2SpeedMode(this@TvServerActivity, RetroHostHelper.nextPs2SpeedMode(curSpeed))
                    updateShellHeaderAndControllers()
                    showInTreePs2SettingsModal()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })

            col.addView(UiKit.makeHardwareButton(
                this, "Текстуры: ${RetroHostHelper.shortPs2FilterLabel(curFilter)}",
                textSizeSp = 12f, padV = 9
            ).apply {
                setOnClickListener {
                    RetroHostHelper.setPs2Filter(this@TvServerActivity, RetroHostHelper.nextPs2Filter(curFilter))
                    updateShellHeaderAndControllers()
                    showInTreePs2SettingsModal()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })

            col.addView(UiKit.makeHardwareButton(
                this, if (curWs) "Широкий экран 16:9: Вкл ✓" else "Широкий экран 16:9: Выкл",
                textSizeSp = 12f, padV = 9
            ).apply {
                setOnClickListener {
                    RetroHostHelper.setPs2Widescreen(this@TvServerActivity, !curWs)
                    updateShellHeaderAndControllers()
                    showInTreePs2SettingsModal()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            b0.post { b0.requestFocus() }
        }
    }

    private fun showInTreeControllerConfigModal(initialSys: ConsoleSystem) {
        remapSys = initialSys
        awaitingBindSlotId = null
        val pads = HardwareControllerConfig.getConnectedControllers()
        val connText = if (pads.isEmpty()) "Геймпады на телефоне: не обнаружены (геймпады с ТВ тоже работают)" else "Подключено: ${pads.joinToString(", ")}"
        val gap = UiKit.dp(this, 6)

        openInTreeModal(
            title = "Геймпад, Порт 1 и кнопки",
            subtitle = connText,
            accentHex = remapSys.accentHex,
            onClose = {
                updateShellHeaderAndControllers()
                updateConsolePickerCounts()
                refreshGamepadBadge()
            }
        ) { col ->
            val portBtn = UiKit.makeHardwareButton(
                this, HardwareControllerConfig.getPort1Priority(this).label,
                fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", textSizeSp = 10f, padV = 8
            )
            portBtn.setOnClickListener {
                val next = HardwareControllerConfig.getPort1Priority(this).next()
                HardwareControllerConfig.setPort1Priority(this, next)
                portBtn.text = next.label
                Toast.makeText(this, next.description, Toast.LENGTH_SHORT).show()
            }
            col.addView(portBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = gap
            })

            val diag = TextView(this).apply {
                text = "Нажми любую кнопку на геймпаде для теста порта и кода"
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.parseColor(UiKit.AMBER))
                background = UiKit.makeCardDrawable(context, fillHex = UiKit.SURFACE_KEY_ALT, radiusDp = 6)
                setPadding(UiKit.dp(context, 8), UiKit.dp(context, 6), UiKit.dp(context, 8), UiKit.dp(context, 6))
            }
            remapDiagTextView = diag
            col.addView(diag, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = gap
            })

            val sysTabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val tabBtns = mutableMapOf<ConsoleSystem, TextView>()
            val slotsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

            fun rebuildSlots() {
                tabBtns.forEach { (s, b) ->
                    UiKit.styleHardwareButton(
                        b, s == remapSys, accentFill = UiKit.SURFACE_KEY,
                        accentStroke = s.accentHex, accentText = UiKit.TEXT_MAIN,
                        idleFill = UiKit.SURFACE_KEY_ALT, idleStroke = UiKit.SURFACE_KEY_ALT
                    )
                }
                slotsBox.removeAllViews()
                for (slot in HardwareControllerConfig.slotsFor(remapSys)) {
                    val bound = HardwareControllerConfig.getBoundPhysicalKey(this, remapSys, slot)
                    val waiting = awaitingBindSlotId == slot.id
                    val label = if (waiting) {
                        "${slot.title} → НАЖМИ КНОПКУ НА ГЕЙМПАДЕ..."
                    } else {
                        "${slot.title} · ${HardwareControllerConfig.formatKeyName(bound)}"
                    }
                    val rowBtn = UiKit.makeHardwareButton(
                        this, label,
                        fillHex = if (waiting) "#2A2010" else UiKit.SURFACE_KEY,
                        strokeHex = if (waiting) UiKit.AMBER else UiKit.BORDER_SUBTLE,
                        textHex = if (waiting) "#FDE68A" else UiKit.TEXT_MAIN,
                        textSizeSp = 11f, padV = 7
                    ).apply {
                        setOnClickListener {
                            awaitingBindSlotId = if (awaitingBindSlotId == slot.id) null else slot.id
                            rebuildSlots()
                        }
                    }
                    slotsBox.addView(rowBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = UiKit.dp(this@TvServerActivity, 5)
                    })
                }
            }
            remapRebuilder = { rebuildSlots() }

            ConsoleSystem.entries.forEachIndexed { idx, s ->
                val tb = UiKit.makeHardwareButton(this, s.shortTitle, textSizeSp = 10f, padV = 6).apply {
                    setOnClickListener {
                        remapSys = s
                        awaitingBindSlotId = null
                        rebuildSlots()
                    }
                }
                tabBtns[s] = tb
                sysTabs.addView(tb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = gap
                })
            }
            col.addView(sysTabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = gap
            })
            col.addView(slotsBox)
            col.addView(UiKit.makeHardwareButton(
                this, "Сбросить кнопки по умолчанию (${remapSys.shortTitle})",
                fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA", textSizeSp = 11f, padV = 7
            ).apply {
                setOnClickListener {
                    HardwareControllerConfig.resetBindings(this@TvServerActivity, remapSys)
                    awaitingBindSlotId = null
                    rebuildSlots()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = gap
            })
            rebuildSlots()
            remapModalActive = true
            portBtn.post { portBtn.requestFocus() }
        }
    }

    // -------------------------------------------------------------------------
    // PLAY CONTROLLER UI (TOUCH PAD + OLED + EDIT TOOLBAR)
    // -------------------------------------------------------------------------
    private fun buildPlayControllerUi(): FrameLayout {
        val container = FrameLayout(this).apply { setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS)) }
        padHolder = FrameLayout(this).apply { setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS)) }
        container.addView(padHolder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        topPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 4), UiKit.dp(context, 12), UiKit.dp(context, 4))
        }
        val infoCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBadge = TextView(this).apply {
            text = "IGRUXA Сервер"
            textSize = 12f
            isSingleLine = true
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        }
        statsBadge = TextView(this).apply {
            text = "Трансляция..."
            textSize = 10f
            isSingleLine = true
            setTextColor(Color.parseColor(UiKit.EMERALD))
        }
        padStatusBadge = TextView(this).apply {
            text = ""
            textSize = 10f
            isSingleLine = true
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
        }
        infoCol.addView(titleBadge)
        infoCol.addView(statsBadge)
        infoCol.addView(padStatusBadge)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        val gap = UiKit.dp(this, 6)
        btnRow.addView(
            UiKit.makeHardwareButton(this, "OLED", "#090D16", UiKit.EMERALD, textSizeSp = 10f, padH = 9, padV = 5).apply {
                setOnClickListener { setOledChargerMode(true) }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap }
        )
        btnRow.addView(
            UiKit.makeHardwareButton(this, "Меню (PS)", UiKit.SURFACE_KEY, UiKit.AMBER, textSizeSp = 10f, padH = 10, padV = 5).apply {
                setOnClickListener { openPauseMenu() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap }
        )
        btnRow.addView(
            UiKit.makeHardwareButton(this, "Окно №2", "#142038", UiKit.SEGA_BLUE, textSizeSp = 10f, padH = 9, padV = 5).apply {
                setOnClickListener {
                    ConsoleMirrorHostService.activeHost?.returnToMenuShell()
                    showWindow2Picker()
                }
            }
        )
        topPanel.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topPanel.addView(btnRow)
        container.addView(topPanel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        editToolbar = buildEditToolbar()
        container.addView(
            editToolbar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                .apply { bottomMargin = UiKit.dp(this@TvServerActivity, 10) }
        )

        chargerOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
        }
        chargerStatsView = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#475569"))
            setPadding(UiKit.dp(context, 24), UiKit.dp(context, 24), UiKit.dp(context, 24), UiKit.dp(context, 24))
        }
        chargerOverlay.addView(
            chargerStatsView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        val doubleTapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                setOledChargerMode(false)
                return true
            }
        })
        chargerOverlay.setOnTouchListener { _, ev ->
            doubleTapDetector.onTouchEvent(ev)
            true
        }
        container.addView(chargerOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mountGamepadForSystem(ConsoleSystem.NES)
        return container
    }

    private fun mountGamepadForSystem(system: ConsoleSystem) {
        if (mountedPadSystem == system && (classicPad != null || ps1Pad != null)) {
            classicPad?.setSystem(system, sixButtonSega)
            ps1Pad?.analogVisible = dualShockMode
            return
        }
        mountedPadSystem = system
        padHolder.removeAllViews()
        val hapticsLvl = getSharedPreferences("igruxa_prefs", MODE_PRIVATE).getInt("haptics_level", 2).coerceIn(0, 3)
        if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
            classicPad = null
            ps1Pad = Ps1MultiTouchGamepadView(this).apply {
                hapticsLevel = hapticsLvl
                overlayAlpha = padAlpha
                analogVisible = dualShockMode
                onButtonsChanged = { mask ->
                    val host = ConsoleMirrorHostService.activeHost
                    val port = HardwareControllerConfig.resolveTouchPort(this@TvServerActivity)
                    val diff = prevPs1Mask xor mask
                    if (diff != 0 && host != null) {
                        for ((bit, keyCode) in Ps1Buttons.ALL_BITS) {
                            if ((diff and bit) != 0) {
                                val down = (mask and bit) != 0
                                host.sendKeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode, port)
                            }
                        }
                    }
                    prevPs1Mask = mask
                }
                onAnalogChanged = { lx, ly, rx, ry ->
                    val port = HardwareControllerConfig.resolveTouchPort(this@TvServerActivity)
                    ConsoleMirrorHostService.activeHost?.let { host ->
                        host.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, lx, ly, port)
                        host.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rx, ry, port)
                    }
                }
                onAnalogTogglePressed = {
                    val ds = ConsoleMirrorHostService.activeHost?.toggleDualShockMode() ?: !dualShockMode
                    dualShockMode = ds
                    analogVisible = ds
                    Toast.makeText(this@TvServerActivity, if (ds) "DualShock (Аналог)" else "PS1 Digital", Toast.LENGTH_SHORT).show()
                }
                onMenuPressed = { openPauseMenu() }
                onEditRequested = { startEditMode() }
                onEditSelectionChanged = { label, scale ->
                    editSelectedText.text = "$label · ${(scale * 100).toInt()}%"
                }
            }.also { view ->
                padHolder.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        } else {
            ps1Pad = null
            classicPad = MultiTouchGamepadView(this).apply {
                fullPadMode = true
                hapticsLevel = hapticsLvl
                overlayAlpha = padAlpha
                setSystem(system, sixButtonSega)
                onBitmaskChanged = { prev, next ->
                    val host = ConsoleMirrorHostService.activeHost
                    if (host != null) {
                        val port = HardwareControllerConfig.resolveTouchPort(this@TvServerActivity)
                        PadButtons.dispatchDelta(prev, next) { action, keyCode ->
                            host.sendKeyEvent(action, keyCode, port)
                        }
                    }
                }
                onMenuRequested = { openPauseMenu() }
                onEditRequested = { startEditMode() }
                onEditSelectionChanged = { label, scale ->
                    editSelectedText.text = "$label · ${(scale * 100).toInt()}%"
                }
            }.also { view ->
                padHolder.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        refreshGamepadBadge()
    }

    private fun buildEditToolbar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = UiKit.makeCardDrawable(this@TvServerActivity, accentHex = UiKit.AMBER)
            setPadding(UiKit.dp(context, 12), UiKit.dp(context, 6), UiKit.dp(context, 10), UiKit.dp(context, 6))
        }
        editSelectedText = TextView(this).apply {
            text = "D-PAD · 100%"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            setPadding(UiKit.dp(context, 6), 0, UiKit.dp(context, 10), 0)
        }
        val shrinkBtn = UiKit.makeHardwareButton(this, "−", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener {
                classicPad?.adjustSelectedScale(-0.08f)
                ps1Pad?.adjustSelectedScale(-0.08f)
            }
        }
        val growBtn = UiKit.makeHardwareButton(this, "+", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener {
                classicPad?.adjustSelectedScale(+0.08f)
                ps1Pad?.adjustSelectedScale(+0.08f)
            }
        }
        editAlphaBtn = UiKit.makeHardwareButton(
            this, "Прозр: ${(padAlpha * 100).roundToInt()}%",
            fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE", padH = 9, padV = 6, textSizeSp = 11f
        ).apply {
            setOnClickListener { cyclePadAlpha() }
        }
        val resetBtn = UiKit.makeHardwareButton(
            this, "Сброс",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED, padH = 10, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener {
                classicPad?.resetCustomLayout()
                ps1Pad?.resetCustomLayout()
            }
        }
        val flipBtn = UiKit.makeHardwareButton(
            this, "⇅",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.AMBER, padH = 10, padV = 6, textSizeSp = 13f
        ).apply {
            setOnClickListener {
                editToolbarAtTop = !editToolbarAtTop
                val lp = (editToolbar.layoutParams as? FrameLayout.LayoutParams) ?: return@setOnClickListener
                lp.gravity = (if (editToolbarAtTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
                lp.topMargin = if (editToolbarAtTop) UiKit.dp(this@TvServerActivity, 10) else 0
                lp.bottomMargin = if (editToolbarAtTop) 0 else UiKit.dp(this@TvServerActivity, 10)
                editToolbar.layoutParams = lp
            }
        }
        val doneBtn = UiKit.makeHardwareButton(
            this, "Готово",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0", padH = 12, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener { stopEditMode(save = true) }
        }
        bar.addView(editSelectedText)
        bar.addView(shrinkBtn)
        bar.addView(growBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 5)
        })
        bar.addView(editAlphaBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 6)
        })
        bar.addView(resetBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 6)
        })
        bar.addView(flipBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 5)
        })
        bar.addView(doneBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 6)
        })
        return bar
    }

    // -------------------------------------------------------------------------
    // TV CONNECTION OVERLAY (SINGLE CONNECTION FLOW)
    // -------------------------------------------------------------------------
    private fun buildTvConnectOverlay(): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F0080A10"))
            setPadding(UiKit.dp(context, 24), UiKit.dp(context, 16), UiKit.dp(context, 24), UiKit.dp(context, 16))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(this@TvServerActivity, accentHex = UiKit.EMERALD)
            setPadding(UiKit.dp(context, 18), UiKit.dp(context, 14), UiKit.dp(context, 18), UiKit.dp(context, 14))
        }
        card.addView(TextView(this).apply {
            text = "Подключение к телевизору (IGRUXA)"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        connectStatusText = TextView(this).apply {
            text = "Поиск телевизора в Wi-Fi сети..."
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            textSize = 12f
            setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 10))
        }
        card.addView(connectStatusText)

        tvListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(tvListContainer)

        connectChoicesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, UiKit.dp(context, 6), 0, 0)
        }
        card.addView(connectChoicesContainer)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(context, 10), 0, 0)
        }
        btnRow.addView(UiKit.makeHardwareButton(this, "Обновить").apply {
            setOnClickListener { scanForTvs() }
        })
        btnRow.addView(UiKit.makeHardwareButton(this, "Ввести IP").apply {
            setOnClickListener { toggleManualIpRow() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 8)
        })
        btnRow.addView(UiKit.makeHardwareButton(
            this, "Назад (Окно №1)", fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED
        ).apply {
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = UiKit.dp(this@TvServerActivity, 8)
        })
        card.addView(btnRow)

        wrapper.addView(card, LinearLayout.LayoutParams(UiKit.dp(this, 500), ViewGroup.LayoutParams.WRAP_CONTENT))
        return wrapper
    }

    private fun scanForTvs() {
        connectChoicesContainer.visibility = View.GONE
        connectChoicesContainer.removeAllViews()
        connectStatusText.text = "Ищем телевизор по Wi-Fi (UDP + mDNS + скан подсети)..."
        tvListContainer.removeAllViews()
        val lastIp = getSharedPreferences(TV_PREFS, MODE_PRIVATE).getString(KEY_LAST_IP, null)
        val lastName = getSharedPreferences(TV_PREFS, MODE_PRIVATE).getString(KEY_LAST_NAME, "Android TV") ?: "Android TV"

        lifecycleScope.launch {
            val found = TvProjectionProtocol.discoverTvs(
                context = this@TvServerActivity,
                lastKnownIp = lastIp,
                timeoutMs = 2200
            )
            tvListContainer.removeAllViews()
            if (found.isEmpty()) {
                val myIps = TvProjectionProtocol.getLocalIpv4Addresses().joinToString(", ").ifBlank { "нет Wi-Fi" }
                connectStatusText.text = "ТВ не найден (Wi-Fi телефона: $myIps). Открой IGRUXA на ТВ или введи IP."
                if (!lastIp.isNullOrBlank()) {
                    addTvCandidate(DiscoveredTv(lastIp, "Прошлый ТВ: $lastName"))
                }
            } else {
                connectStatusText.text = "Найдено ТВ: ${found.size}. Выбери экран:"
                for (tv in found) {
                    addTvCandidate(tv)
                }
            }
        }
    }

    private fun addTvCandidate(tv: DiscoveredTv) {
        val btn = UiKit.makeHardwareButton(
            this,
            "${tv.deviceName} (${tv.hostIp}) · Подключить",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", padV = 10
        ).apply {
            setOnClickListener { onTvSelected(tv) }
        }
        tvListContainer.addView(
            btn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = UiKit.dp(this@TvServerActivity, 8) }
        )
    }

    private fun toggleManualIpRow() {
        connectChoicesContainer.removeAllViews()
        connectChoicesContainer.visibility = View.VISIBLE
        val lastIp = getSharedPreferences(TV_PREFS, MODE_PRIVATE).getString(KEY_LAST_IP, "192.168.1.")
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(lastIp)
            hint = "IP адрес ТВ (например 192.168.1.45)"
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            setHintTextColor(Color.parseColor("#5B657A"))
            background = UiKit.makeCardDrawable(this@TvServerActivity, fillHex = UiKit.SURFACE_KEY, radiusDp = 6)
            setPadding(UiKit.dp(context, 10), UiKit.dp(context, 8), UiKit.dp(context, 10), UiKit.dp(context, 8))
        }
        manualIpInput = input
        connectChoicesContainer.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = UiKit.dp(this@TvServerActivity, 6)
        })
        connectChoicesContainer.addView(UiKit.makeHardwareButton(
            this, "Подключиться по IP", fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", padV = 9
        ).apply {
            setOnClickListener {
                val ip = input.text.toString().trim()
                if (ip.isNotEmpty()) {
                    lifecycleScope.launch {
                        val tv = TvProjectionProtocol.pingTvTcp(ip, TvProjectionProtocol.TCP_CONTROL_PORT, 1500)
                            ?: DiscoveredTv(ip, "Android TV ($ip)")
                        onTvSelected(tv)
                    }
                }
            }
        })
    }

    private fun onTvSelected(tv: DiscoveredTv) {
        getSharedPreferences(TV_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_LAST_IP, tv.hostIp)
            .putString(KEY_LAST_NAME, tv.deviceName)
            .apply()

        pendingTv = tv
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            connectStatusText.text = "ТВ: ${tv.deviceName} (${tv.hostIp}) · Выбери режим звука:"
            connectChoicesContainer.removeAllViews()
            connectChoicesContainer.visibility = View.VISIBLE
            val gap = UiKit.dp(this, 8)
            connectChoicesContainer.addView(UiKit.makeHardwareButton(
                this, "Подключиться: Видео + Звук на ТВ ★",
                fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5", textSizeSp = 12f, padV = 10
            ).apply {
                setOnClickListener {
                    val mpm = getSystemService(MediaProjectionManager::class.java)
                    if (mpm != null) {
                        audioProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                    } else {
                        startMirrorConnection(tv, Activity.RESULT_CANCELED, null)
                    }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })

            connectChoicesContainer.addView(UiKit.makeHardwareButton(
                this, "Подключиться (Только видео, быстрый старт)",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE", textSizeSp = 12f, padV = 9
            ).apply {
                setOnClickListener {
                    startMirrorConnection(tv, Activity.RESULT_CANCELED, null)
                }
            })
        } else {
            startMirrorConnection(tv, Activity.RESULT_CANCELED, null)
        }
    }

    private fun startMirrorConnection(tv: DiscoveredTv, projCode: Int, projData: Intent?) {
        connectOverlay.visibility = View.GONE
        connectChoicesContainer.visibility = View.GONE
        disconnectToastShown = false
        connectStatusText.text = "Подключение к ${tv.deviceName}..."

        val svcIntent = Intent(this, ConsoleMirrorHostService::class.java).apply {
            action = ConsoleMirrorHostService.ACTION_START
            putExtra(ConsoleMirrorHostService.EXTRA_HOST_IP, tv.hostIp)
            putExtra(ConsoleMirrorHostService.EXTRA_HOST_PORT, tv.tcpPort)
            putExtra(ConsoleMirrorHostService.EXTRA_HOST_NAME, tv.deviceName)
            putExtra(ConsoleMirrorHostService.EXTRA_STREAM_WIDTH, streamQuality.width)
            putExtra(ConsoleMirrorHostService.EXTRA_STREAM_HEIGHT, streamQuality.height)
            putExtra(ConsoleMirrorHostService.EXTRA_INITIAL_BITRATE, streamQuality.bitrateBps)
            pendingOpenRomId?.let { putExtra(ConsoleMirrorHostService.EXTRA_ROM_ID, it) }
            pendingOpenRomId = null
            putExtra(ConsoleMirrorHostService.EXTRA_PROJ_CODE, projCode)
            if (projData != null) {
                putExtra(ConsoleMirrorHostService.EXTRA_PROJ_DATA, projData)
            }
        }
        ContextCompat.startForegroundService(this, svcIntent)
        syncHostMenuContext()
    }

    // -------------------------------------------------------------------------
    // NAVIGATION + GAME SWITCHING HELPERS
    // -------------------------------------------------------------------------
    private fun showWindow2Picker() {
        selectedConsole = null
        pickerScreen.visibility = View.VISIBLE
        shellScreen.visibility = View.GONE
        pauseOverlay.visibility = View.GONE
        modalBackdrop.visibility = View.GONE
        switchToMirrorMenu()
        updateConsolePickerCounts()
        syncFocusContainment()
        firstConsoleCard.post { firstConsoleCard.requestFocus() }
    }

    private fun enterConsoleShell(system: ConsoleSystem) {
        selectedConsole = system
        pickerScreen.visibility = View.GONE
        shellScreen.visibility = View.VISIBLE
        pauseOverlay.visibility = View.GONE
        searchQuery = ""
        searchInput.setText("")
        updateShellHeaderAndControllers()
        val hasLocal = allLocalRoms.any { it.system == system }
        switchShellTab(if (hasLocal) ShellTab.MY_GAMES else ShellTab.CATALOG)
        syncHostMenuContext()
    }

    private fun switchShellTab(tab: ShellTab) {
        currentTab = tab
        catalogBar.visibility = if (tab == ShellTab.CATALOG) View.VISIBLE else View.GONE
        recyclerView.adapter = if (tab == ShellTab.MY_GAMES) localAdapter else catalogAdapter
        updateNavStyles()
        renderActiveList()
        if (tab == ShellTab.CATALOG && allCatalogGames.isEmpty()) {
            loadCatalog()
        }
    }

    private fun switchToMirrorMenu() {
        mirrorHostContainer.visibility = View.VISIBLE
        playControllerContainer.visibility = View.GONE
        syncHostMenuContext()
        startMirrorCaptureLoop()
        scheduleMirrorCapture(immediate = true)
    }

    private fun switchToGameplayController(system: ConsoleSystem) {
        mountGamepadForSystem(system)
        mirrorHostContainer.visibility = View.GONE
        pauseOverlay.visibility = View.GONE
        modalBackdrop.visibility = View.GONE
        playControllerContainer.visibility = View.VISIBLE
        stopMirrorCaptureLoop()
        syncHostMenuContext()
    }

    private fun syncFocusContainment() {
        val hasConnect = connectOverlay.visibility == View.VISIBLE
        val hasCharger = chargerOverlay.visibility == View.VISIBLE
        val hasModal = modalBackdrop.visibility == View.VISIBLE
        val hasPause = pauseOverlay.visibility == View.VISIBLE
        val inPlayPad = playControllerContainer.visibility == View.VISIBLE

        mirrorHostContainer.descendantFocusability = if (hasConnect || hasCharger || inPlayPad) {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        playControllerContainer.descendantFocusability = if (hasConnect || hasCharger || !inPlayPad) {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        connectOverlay.descendantFocusability = if (hasConnect && !hasCharger) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        modalBackdrop.descendantFocusability = if (hasModal && !hasConnect && !hasCharger) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        pauseOverlay.descendantFocusability = if (hasPause && !hasModal && !hasConnect && !hasCharger) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        val bgBlocked = hasConnect || hasCharger || hasModal || hasPause || inPlayPad
        pickerScreen.descendantFocusability = if (!bgBlocked && pickerScreen.visibility == View.VISIBLE) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        shellScreen.descendantFocusability = if (!bgBlocked && shellScreen.visibility == View.VISIBLE) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    private fun syncHostMenuContext() {
        syncFocusContainment()
        val host = ConsoleMirrorHostService.activeHost ?: return
        val inMenu = mirrorHostContainer.visibility == View.VISIBLE ||
            !currentStatus.gameLoaded ||
            currentStatus.gamePaused ||
            pauseOverlay.visibility == View.VISIBLE ||
            modalBackdrop.visibility == View.VISIBLE
        val sys = selectedConsole ?: currentStatus.system
        val title = when {
            pauseOverlay.visibility == View.VISIBLE -> currentStatus.title
            selectedConsole != null -> selectedConsole!!.displayName
            else -> "Меню IGRUXA · Окно №2"
        }
        host.updateMenuContext(sys, title, inMenu)
        if (inMenu) {
            startMirrorCaptureLoop()
            scheduleMirrorCapture(immediate = true)
        } else {
            stopMirrorCaptureLoop()
        }
    }

    private fun shouldCaptureMenuMirror(): Boolean {
        return !isFinishing && !isDestroyed &&
            ::mirrorUiRoot.isInitialized && mirrorUiRoot.isAttachedToWindow &&
            mirrorHostContainer.visibility == View.VISIBLE &&
            ConsoleMirrorHostService.isCurrentlyRunning()
    }

    private fun startMirrorCaptureLoop() {
        if (!::mirrorUiRoot.isInitialized || isFinishing || isDestroyed) return
        if (!drawListenerAttached) {
            runCatching {
                mirrorUiRoot.viewTreeObserver.addOnDrawListener(mirrorDrawListener)
                drawListenerAttached = true
            }
        }
        uiHandler.removeCallbacks(idleKeepaliveRunnable)
        if (mirrorHostContainer.visibility == View.VISIBLE) {
            uiHandler.postDelayed(idleKeepaliveRunnable, 1000L)
            scheduleMirrorCapture(immediate = true)
        }
    }

    private fun stopMirrorCaptureLoop() {
        uiHandler.removeCallbacks(captureDispatchRunnable)
        uiHandler.removeCallbacks(idleKeepaliveRunnable)
        captureDispatchQueued = false
        if (drawListenerAttached && ::mirrorUiRoot.isInitialized) {
            runCatching {
                if (mirrorUiRoot.viewTreeObserver.isAlive) {
                    mirrorUiRoot.viewTreeObserver.removeOnDrawListener(mirrorDrawListener)
                }
            }
            drawListenerAttached = false
        }
    }

    private fun scheduleMirrorCapture(immediate: Boolean = false) {
        if (!shouldCaptureMenuMirror()) return
        val now = android.os.SystemClock.uptimeMillis()
        val minIntervalMs = 42L // ~24 FPS cap during menu animations/scrolling; 0% CPU when static
        if (immediate) {
            uiHandler.removeCallbacks(captureDispatchRunnable)
            captureDispatchQueued = true
            uiHandler.post(captureDispatchRunnable)
            return
        }
        if (captureDispatchQueued) return
        val elapsed = now - lastMenuCaptureMs
        val delay = if (elapsed >= minIntervalMs) 0L else (minIntervalMs - elapsed)
        captureDispatchQueued = true
        uiHandler.postDelayed(captureDispatchRunnable, delay)
    }

    private fun captureMirrorFrame() {
        if (isFinishing || isDestroyed || !mirrorUiRoot.isAttachedToWindow) return
        val w = mirrorUiRoot.width
        val h = mirrorUiRoot.height
        if (w <= 0 || h <= 0) return
        val cw = streamQuality.width
        val ch = streamQuality.height
        val existing = menuCaptureBitmap
        val bmp = if (existing != null && !existing.isRecycled && existing.width == cw && existing.height == ch) {
            existing
        } else {
            menuCaptureCanvas = null
            existing?.recycle()
            Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also {
                menuCaptureBitmap = it
                menuCaptureCanvas = Canvas(it)
            }
        }
        val c = menuCaptureCanvas ?: return
        c.drawColor(Color.parseColor(UiKit.BG_CHASSIS))
        c.save()
        c.scale(cw.toFloat() / w.toFloat(), ch.toFloat() / h.toFloat())
        runCatching { mirrorUiRoot.draw(c) }
        c.restore()
        ConsoleMirrorHostService.activeHost?.submitMenuFrame(bmp)
    }

    private fun launchGameOnMirror(rom: RomEntry) {
        val host = ConsoleMirrorHostService.activeHost
        if (host == null || !ConsoleMirrorHostService.isCurrentlyRunning()) {
            pendingOpenRomId = rom.id
            connectOverlay.visibility = View.VISIBLE
            scanForTvs()
            return
        }
        if (rom.system == ConsoleSystem.PS2) {
            RetroHostHelper.consumePendingPs2CrashFallback(this)?.let { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                updateShellHeaderAndControllers()
                updateConsolePickerCounts()
            }
            lifecycleScope.launch {
                val st = withContext(Dispatchers.IO) { BiosManager.ensurePs2BiosReady(this@TvServerActivity) }
                if (!st.hasBios) {
                    Toast.makeText(
                        this@TvServerActivity,
                        "Для PS2 (PCSX2) нужен файл BIOS (.bin / .rom 4 МБ)",
                        Toast.LENGTH_LONG
                    ).show()
                    showInTreeBiosModal(ConsoleSystem.PS2)
                    return@launch
                }
                repo.markPlayed(rom.id)
                pauseOverlay.visibility = View.GONE
                modalBackdrop.visibility = View.GONE
                mountGamepadForSystem(rom.system)
                host.loadGame(rom)
                switchToGameplayController(rom.system)
            }
            return
        }
        repo.markPlayed(rom.id)
        pauseOverlay.visibility = View.GONE
        modalBackdrop.visibility = View.GONE
        mountGamepadForSystem(rom.system)
        host.loadGame(rom)
        switchToGameplayController(rom.system)
    }

    private fun handleCatalogLaunchOnTv(game: CatalogGame) {
        if (game.category != "bios") {
            val existing = findDownloadedMatch(game)
            if (existing != null) {
                launchGameOnMirror(existing)
                return
            }
        }
        if (downloadingId != null) {
            Toast.makeText(this, "Дождись окончания текущей загрузки", Toast.LENGTH_SHORT).show()
            return
        }
        val expectedBytes = game.sizeBytes
        if (expectedBytes > 0L) {
            val required = if (game.fileName.lowercase().endsWith(".zip")) {
                expectedBytes * 2L + 96L * 1024L * 1024L
            } else {
                expectedBytes + 96L * 1024L * 1024L
            }
            val spaceErr = runCatching { repo.checkFreeSpaceForBytes(required) }.exceptionOrNull()
            if (spaceErr != null) {
                catalogStatusText.text = spaceErr.message
                Toast.makeText(this, spaceErr.message, Toast.LENGTH_LONG).show()
                return
            }
        }

        downloadingId = game.id
        downloadPercent = 0
        catalogAdapter.notifyProgress(game.id)
        catalogStatusText.text = "Скачивание ${game.title}..."

        lifecycleScope.launch {
            val tmpFile = File(cacheDir, "dl_tv_${game.id}_${System.currentTimeMillis()}.tmp")
            val dlRes = GameCatalogClient.downloadToFile(game.downloadUrl, tmpFile) { pct, _, _ ->
                runOnUiThread {
                    if (downloadPercent != pct) {
                        downloadPercent = pct
                        catalogStatusText.text = "$pct%"
                        catalogAdapter.notifyProgress(game.id)
                    }
                }
            }
            dlRes.onSuccess { downloadedFile ->
                if (game.category == "bios") {
                    val biosRes = withContext(Dispatchers.IO) {
                        try {
                            if (game.system == ConsoleSystem.PS2) {
                                BiosManager.installPs2FromFile(this@TvServerActivity, downloadedFile)
                            } else {
                                BiosManager.installFromFile(this@TvServerActivity, downloadedFile)
                            }
                        } finally { downloadedFile.delete() }
                    }
                    val finishedId = downloadingId
                    downloadingId = null
                    catalogAdapter.notifyProgress(finishedId)
                    biosRes.onSuccess { msg ->
                        catalogStatusText.text = msg
                        Toast.makeText(this@TvServerActivity, msg, Toast.LENGTH_LONG).show()
                        updateShellHeaderAndControllers()
                        updateConsolePickerCounts()
                    }.onFailure { err ->
                        catalogStatusText.text = "Ошибка BIOS: ${err.message}"
                    }
                    return@onSuccess
                }

                catalogStatusText.text = "Импорт..."
                val importRes = withContext(Dispatchers.IO) {
                    try {
                        repo.importFromFile(game.fileName, downloadedFile, game.title, game.system)
                    } finally {
                        downloadedFile.delete()
                    }
                }
                importRes.onSuccess { entries ->
                    downloadingId = null
                    refreshLibrary()
                    val entry = entries.first()
                    catalogStatusText.text = "Запуск ${entry.title}"
                    launchGameOnMirror(entry)
                }.onFailure { err ->
                    val failedId = downloadingId
                    downloadingId = null
                    catalogAdapter.notifyProgress(failedId)
                    catalogStatusText.text = "Ошибка: ${err.message}"
                }
            }.onFailure { err ->
                tmpFile.delete()
                val failedId = downloadingId
                downloadingId = null
                catalogAdapter.notifyProgress(failedId)
                catalogStatusText.text = "Сеть: ${err.message}"
            }
        }
    }

    private fun refreshLibrary() {
        allLocalRoms = repo.listRoms()
        updateConsolePickerCounts()
        updateShellHeaderAndControllers()
        renderActiveList()
    }

    private fun loadCatalog() {
        if (::catalogStatusText.isInitialized) catalogStatusText.text = "Загрузка..."
        lifecycleScope.launch {
            val res = GameCatalogClient.fetchCatalog(this@TvServerActivity, CatalogSource.GITHUB_CATALOG, null)
            res.onSuccess { list ->
                allCatalogGames = list
                updateConsolePickerCounts()
                updateShellHeaderAndControllers()
                if (::catalogStatusText.isInitialized) catalogStatusText.text = ""
                renderActiveList()
            }.onFailure { err ->
                if (::catalogStatusText.isInitialized) catalogStatusText.text = "Ошибка сети: ${err.message}"
            }
        }
    }

    private fun updateConsolePickerCounts() {
        if (!::nesCardMeta.isInitialized) return
        val nesLocal = allLocalRoms.count { it.system == ConsoleSystem.NES }
        val mdLocal = allLocalRoms.count { it.system == ConsoleSystem.SEGA_MD }
        val ps1Local = allLocalRoms.count { it.system == ConsoleSystem.PS1 }
        val ps2Local = allLocalRoms.count { it.system == ConsoleSystem.PS2 }
        val nesCat = allCatalogGames.count { it.system == ConsoleSystem.NES }
        val mdCat = allCatalogGames.count { it.system == ConsoleSystem.SEGA_MD }
        val ps1Cat = allCatalogGames.count { it.system == ConsoleSystem.PS1 }
        val ps2Cat = allCatalogGames.count { it.system == ConsoleSystem.PS2 }
        nesCardMeta.text = "Моих: $nesLocal · Каталог: ${if (nesCat > 0) nesCat else 69}"
        segaCardMeta.text = "Моих: $mdLocal · Каталог: ${if (mdCat > 0) mdCat else 105}"
        val bios = BiosManager.getStatus(this)
        val effPs1Cat = if (ps1Cat > 0) ps1Cat else 73
        ps1CardMeta.text = "Моих: $ps1Local · Каталог: $effPs1Cat · ${bios.shortLabel()}"
        if (::ps2CardMeta.isInitialized) {
            val effPs2Cat = if (ps2Cat > 0) ps2Cat else 37
            val ps2Bios = BiosManager.getPs2Status(this)
            val rend = RetroHostHelper.shortPs2RendererLabel(RetroHostHelper.getPs2Renderer(this), this)
            val biosTag = if (ps2Bios.hasBios) "BIOS ✓" else "нужен BIOS"
            ps2CardMeta.text = "Моих: $ps2Local · Каталог: $effPs2Cat · $rend · $biosTag"
        }

        val pads = HardwareControllerConfig.getConnectedControllers()
        val p1 = HardwareControllerConfig.getPort1Priority(this)
        pickerGamepadStatus.text = if (pads.isNotEmpty()) {
            "Геймпад: ${pads.joinToString(", ")} · ${p1.shortLabel}"
        } else {
            "${p1.shortLabel} · Управление с телефона и пульта/геймпада ТВ"
        }
    }

    private fun updateShellHeaderAndControllers() {
        val sys = selectedConsole ?: return
        shellConsoleBadge.text = sys.badge
        shellConsoleBadge.background = makeSystemTagBg(this, sys)
        shellConsoleTitle.text = sys.displayName

        if (sys == ConsoleSystem.PS1 || sys == ConsoleSystem.PS2) {
            shellBiosBtn.visibility = View.VISIBLE
            if (sys == ConsoleSystem.PS2) {
                val st = BiosManager.getPs2Status(this)
                shellBiosBtn.text = st.compactLabel()
                UiKit.styleHardwareButton(
                    shellBiosBtn, st.hasBios,
                    accentFill = "#0E2235", accentStroke = UiKit.PS2_CYAN, accentText = "#BAE6FD",
                    idleFill = "#2E1518", idleStroke = UiKit.AMBER, idleText = "#FDE68A"
                )
            } else {
                shellBiosBtn.text = BiosManager.getStatus(this).shortLabel()
                UiKit.styleHardwareButton(shellBiosBtn, true, "#1E1B4B", UiKit.PS_INDIGO, "#C7D2FE")
            }
            dualShockBtn.visibility = View.VISIBLE
            val ds = HardwareControllerConfig.isPs1DualShockEnabled(this)
            dualShockBtn.text = if (ds) "DualShock ✓" else "Digital"
            UiKit.styleHardwareButton(dualShockBtn, ds, "#1E1B4B", UiKit.PS_INDIGO, "#E0E7FF")
        } else {
            shellBiosBtn.visibility = View.GONE
            dualShockBtn.visibility = View.GONE
        }

        if (sys == ConsoleSystem.PS2) {
            ps2ConfigRow.visibility = View.VISIBLE
            val rend = RetroHostHelper.getPs2Renderer(this)
            val resScale = RetroHostHelper.getPs2ResScale(this)
            val speedMode = RetroHostHelper.getPs2SpeedMode(this)
            ps2RendererBtn.text = "Видео: ${RetroHostHelper.shortPs2RendererLabel(rend, this)}"
            val resBadge = RetroHostHelper.compactPs2ResBadge(resScale, this)
            ps2PrefsBtn.text = "PS2: $resBadge · ${RetroHostHelper.shortPs2SpeedLabel(speedMode)}"
            if (::emptyBiosBtn.isInitialized) {
                val ps2HasBios = BiosManager.getPs2Status(this).hasBios
                emptyBiosBtn.visibility = if (ps2HasBios) View.GONE else View.VISIBLE
            }
        } else {
            ps2ConfigRow.visibility = View.GONE
            if (::emptyBiosBtn.isInitialized) {
                emptyBiosBtn.visibility = View.GONE
            }
        }

        val p1 = HardwareControllerConfig.getPort1Priority(this)
        port1CycleBtn.text = p1.shortLabel
        val pads = HardwareControllerConfig.getConnectedControllers()
        padStatusText.text = if (pads.isNotEmpty()) {
            "Пады: ${pads.joinToString(", ")}"
        } else {
            p1.shortLabel
        }

        val localCount = allLocalRoms.count { it.system == sys }
        val catCount = allCatalogGames.count { it.system == sys }
        navMyGames.text = "МОИ ИГРЫ ($localCount)"
        navCatalog.text = "КАТАЛОГ ($catCount)"
        updateNavStyles()
    }

    private fun updateNavStyles() {
        if (!::navMyGames.isInitialized) return
        val activeStroke = when (selectedConsole) {
            ConsoleSystem.NES -> UiKit.NES_RED
            ConsoleSystem.PS1 -> UiKit.PS_INDIGO
            ConsoleSystem.PS2 -> UiKit.PS2_CYAN
            else -> UiKit.SEGA_BLUE
        }
        UiKit.styleHardwareButton(
            navMyGames, currentTab == ShellTab.MY_GAMES,
            accentFill = UiKit.SURFACE_KEY, accentStroke = activeStroke, accentText = UiKit.TEXT_MAIN,
            idleFill = UiKit.SURFACE_KEY_ALT, idleStroke = UiKit.SURFACE_KEY_ALT
        )
        UiKit.styleHardwareButton(
            navCatalog, currentTab == ShellTab.CATALOG,
            accentFill = UiKit.SURFACE_KEY, accentStroke = activeStroke, accentText = UiKit.TEXT_MAIN,
            idleFill = UiKit.SURFACE_KEY_ALT, idleStroke = UiKit.SURFACE_KEY_ALT
        )
    }

    private fun renderActiveList() {
        val sys = selectedConsole ?: return
        if (currentTab == ShellTab.MY_GAMES) {
            val filtered = allLocalRoms.filter { it.system == sys }
            localAdapter.submitList(filtered)
            emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            recyclerView.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
        } else {
            emptyState.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            val q = searchQuery.lowercase()
            val filtered = allCatalogGames.filter { game ->
                val matchesSys = game.system == sys
                val matchesQuery = q.isEmpty() ||
                    game.title.lowercase().contains(q) ||
                    game.genre.lowercase().contains(q) ||
                    game.fileName.lowercase().contains(q)
                matchesSys && matchesQuery
            }
            catalogAdapter.submitList(filtered)
        }
    }

    private fun findDownloadedMatch(game: CatalogGame): RomEntry? {
        if (game.category == "bios") return null
        val targetBase = game.fileName.substringBeforeLast('.').lowercase()
        return allLocalRoms.firstOrNull { rom ->
            rom.system == game.system &&
                (rom.fileName.equals(game.fileName, ignoreCase = true) ||
                    rom.fileName.substringBeforeLast('.').equals(targetBase, ignoreCase = true) ||
                    rom.title.equals(game.title, ignoreCase = true))
        }
    }

    // -------------------------------------------------------------------------
    // REMOTE HOST LISTENER + HARDWARE KEY & PS INTERCEPT
    // -------------------------------------------------------------------------
    override fun onRemoteMenuKey(action: Int, keyCode: Int) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_BACK) {
                handleLocalOrRemoteBack()
                return@runOnUiThread
            }
            val mapped = when (keyCode) {
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> KeyEvent.KEYCODE_DPAD_CENTER
                KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BACK
                else -> keyCode
            }
            if (action == KeyEvent.ACTION_DOWN && mapped == KeyEvent.KEYCODE_BACK) {
                handleLocalOrRemoteBack()
                return@runOnUiThread
            }
            val now = System.currentTimeMillis()
            val ev = KeyEvent(now, now, action, mapped, 0)
            super.dispatchKeyEvent(ev)
        }
    }

    override fun onRemoteTogglePauseMenu() {
        runOnUiThread { handleTogglePauseFromHardware() }
    }

    override fun onMirrorDisconnected(reason: String?) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            pauseOverlay.visibility = View.GONE
            modalBackdrop.visibility = View.GONE
            switchToMirrorMenu()
            connectOverlay.visibility = View.VISIBLE
            if (!reason.isNullOrBlank()) {
                connectStatusText.text = "⚠ $reason"
            } else {
                scanForTvs()
            }
        }
    }

    private fun handleTogglePauseFromHardware() {
        if (classicPad?.editMode == true || ps1Pad?.editMode == true) {
            stopEditMode(save = true)
            return
        }
        if (oledChargerMode) {
            setOledChargerMode(false)
        }
        when {
            modalBackdrop.visibility == View.VISIBLE -> closeInTreeModal()
            pauseOverlay.visibility == View.VISIBLE -> closePauseMenuAndResumeGame()
            currentStatus.gameLoaded -> openPauseMenu()
            selectedConsole != null -> showWindow2Picker()
            else -> firstConsoleCard.requestFocus()
        }
    }

    private fun handleLocalOrRemoteBack() {
        when {
            classicPad?.editMode == true || ps1Pad?.editMode == true -> stopEditMode(save = true)
            oledChargerMode -> setOledChargerMode(false)
            modalBackdrop.visibility == View.VISIBLE -> closeInTreeModal()
            pauseOverlay.visibility == View.VISIBLE -> closePauseMenuAndResumeGame()
            connectOverlay.visibility == View.VISIBLE -> disconnectAndExit()
            currentStatus.gameLoaded && mirrorHostContainer.visibility == View.GONE -> openPauseMenu()
            selectedConsole != null -> showWindow2Picker()
            else -> disconnectAndExit()
        }
    }

    private fun handleRemapModalKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return false
        val isCtrl = HardwareControllerConfig.isRealControllerDevice(event.device) ||
            KeyEvent.isGamepadButton(event.keyCode)
        if (!isCtrl) return false

        val tok = HardwareControllerConfig.eventToBindToken(event.keyCode, event.scanCode)
        val slotId = awaitingBindSlotId
        if (slotId != null && tok != 0) {
            HardwareControllerConfig.setBinding(this, remapSys, slotId, tok)
            awaitingBindSlotId = null
            remapRebuilder?.invoke()
            remapDiagTextView?.text = "Назначено: ${HardwareControllerConfig.formatKeyName(tok)}"
            return true
        }
        val mapped = HardwareControllerConfig.resolveKey(this, remapSys, event.keyCode, event.scanCode)
        val mappedLabel = when (mapped) {
            null -> "не назначена"
            HardwareControllerConfig.KEY_MENU_ACTION -> "ПАУЗА / МЕНЮ"
            else -> HardwareControllerConfig.formatKeyName(mapped)
        }
        val port = HardwareControllerConfig.resolvePlayerPort(this, event.device) + 1
        val devName = event.device?.name ?: "BT/USB"
        remapDiagTextView?.text = "${HardwareControllerConfig.formatKeyName(tok)} -> $mappedLabel · Порт $port [$devName]"
        return false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val sys = selectedConsole ?: currentStatus.system
        if (HardwareControllerConfig.isDedicatedPsOrModeKey(event)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                handleTogglePauseFromHardware()
            }
            return true
        }
        if (HardwareControllerConfig.checkMenuChord(this, sys, event)) {
            handleTogglePauseFromHardware()
            return true
        }
        if (remapModalActive && handleRemapModalKey(event)) {
            return true
        }
        val inActiveGame = currentStatus.gameLoaded &&
            !currentStatus.gamePaused &&
            mirrorHostContainer.visibility == View.GONE &&
            pauseOverlay.visibility == View.GONE &&
            modalBackdrop.visibility == View.GONE &&
            classicPad?.editMode != true &&
            ps1Pad?.editMode != true
        val host = ConsoleMirrorHostService.activeHost
        if (inActiveGame && host != null) {
            if (RetroHostHelper.handleHardwareKeyCallback(
                    context = this,
                    system = currentStatus.system,
                    event = event,
                    onKey = { action, code, port -> host.sendKeyEvent(action, code, port) },
                    onPauseCombo = { openPauseMenu() }
                )
            ) {
                return true
            }
        }
        if (mirrorHostContainer.visibility == View.VISIBLE &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_BUTTON_B
        ) {
            handleLocalOrRemoteBack()
            return true
        }
        if (mirrorHostContainer.visibility == View.VISIBLE &&
            (event.keyCode == KeyEvent.KEYCODE_BUTTON_A)
        ) {
            val now = System.currentTimeMillis()
            return super.dispatchKeyEvent(KeyEvent(now, now, event.action, KeyEvent.KEYCODE_DPAD_CENTER, event.repeatCount))
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val inActiveGame = currentStatus.gameLoaded &&
            !currentStatus.gamePaused &&
            mirrorHostContainer.visibility == View.GONE &&
            pauseOverlay.visibility == View.GONE &&
            modalBackdrop.visibility == View.GONE
        val host = ConsoleMirrorHostService.activeHost
        if (inActiveGame && host != null) {
            if (RetroHostHelper.handleHardwareMotionCallback(
                    context = this,
                    system = currentStatus.system,
                    event = event,
                    dualShockMode = dualShockMode,
                    onMotion = { src, x, y, port -> host.sendMotionEvent(src, x, y, port) },
                    onKey = { action, code, port -> host.sendKeyEvent(action, code, port) },
                    onPauseCombo = { openPauseMenu() }
                )
            ) {
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    private fun cyclePadAlpha() {
        val steps = floatArrayOf(0.25f, 0.40f, 0.55f, 0.70f, 0.85f, 1.0f)
        val curPct = (padAlpha * 100).roundToInt()
        val next = steps.firstOrNull { (it * 100).roundToInt() > curPct + 3 } ?: steps.first()
        padAlpha = next
        getSharedPreferences("igruxa_prefs", MODE_PRIVATE).edit().putFloat("pad_alpha", padAlpha).apply()
        classicPad?.overlayAlpha = padAlpha
        ps1Pad?.overlayAlpha = padAlpha
        if (::editAlphaBtn.isInitialized) {
            editAlphaBtn.text = "Прозр: ${(padAlpha * 100).roundToInt()}%"
        }
    }

    private fun startEditMode() {
        topPanel.visibility = View.GONE
        editToolbar.visibility = View.VISIBLE
        classicPad?.enterEditMode()
        ps1Pad?.enterEditMode()
        Toast.makeText(this, "Перетаскивай кнопки · два пальца или +/− размер", Toast.LENGTH_SHORT).show()
    }

    private fun stopEditMode(save: Boolean) {
        classicPad?.exitEditMode(save)
        ps1Pad?.exitEditMode(save)
        editToolbar.visibility = View.GONE
        topPanel.visibility = View.VISIBLE
    }

    private fun setOledChargerMode(enable: Boolean) {
        oledChargerMode = enable
        chargerOverlay.visibility = if (enable) View.VISIBLE else View.GONE
        syncFocusContainment()
        window.attributes = window.attributes.apply {
            screenBrightness = if (enable) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        if (enable) {
            Toast.makeText(this, "OLED 0%: 2× тап чтобы вернуть экран", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshGamepadBadge() {
        if (!::padStatusBadge.isInitialized) return
        val pads = HardwareControllerConfig.getConnectedControllers()
        val portMode = HardwareControllerConfig.getPort1Priority(this).shortLabel
        if (pads.isNotEmpty()) {
            padStatusBadge.text = "Пады (${pads.size}): ${pads.joinToString(", ")} · $portMode"
            padStatusBadge.setTextColor(Color.parseColor(UiKit.EMERALD))
        } else {
            padStatusBadge.text = "Сенсор · $portMode"
            padStatusBadge.setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
        }
        classicPad?.overlayAlpha = padAlpha
        ps1Pad?.overlayAlpha = padAlpha
    }

    private fun disconnectAndExit() {
        ConsoleMirrorHostService.remoteListener = null
        ConsoleMirrorHostService.activeHost?.stopMirrorAndDisconnect()
        finish()
    }

    override fun onResume() {
        super.onResume()
        if (!currentStatus.gameLoaded) {
            RetroHostHelper.consumePendingPs2CrashFallback(this)?.let { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
        refreshGamepadBadge()
        refreshLibrary()
        RetroHostHelper.enableImmersiveFullscreen(this)
        startMirrorCaptureLoop()
    }

    override fun onPause() {
        stopMirrorCaptureLoop()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onDestroy() {
        stopMirrorCaptureLoop()
        if (ConsoleMirrorHostService.remoteListener === this) {
            ConsoleMirrorHostService.remoteListener = null
        }
        menuCaptureCanvas = null
        menuCaptureBitmap?.recycle()
        menuCaptureBitmap = null
        super.onDestroy()
    }

    private fun accentFor(sys: ConsoleSystem): String = when (sys) {
        ConsoleSystem.NES -> UiKit.NES_RED
        ConsoleSystem.SEGA_MD -> UiKit.SEGA_BLUE
        ConsoleSystem.PS1 -> UiKit.PS_INDIGO
        ConsoleSystem.PS2 -> UiKit.PS2_CYAN
    }

    private fun fillFor(sys: ConsoleSystem): String = when (sys) {
        ConsoleSystem.NES -> "#2C1416"
        ConsoleSystem.SEGA_MD -> "#132038"
        ConsoleSystem.PS1 -> "#1E1B4B"
        ConsoleSystem.PS2 -> "#0B293D"
    }

    private fun makeSystemTagBg(ctx: android.content.Context, sys: ConsoleSystem): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiKit.dp(ctx, 4).toFloat()
            setColor(Color.parseColor(fillFor(sys)))
            setStroke(UiKit.dp(ctx, 1).coerceAtLeast(1), Color.parseColor(accentFor(sys)))
        }
    }

    private inner class TvRomAdapter(
        private val onLaunchTv: (RomEntry) -> Unit,
        private val onDelete: (RomEntry) -> Unit
    ) : RecyclerView.Adapter<TvRomAdapter.Holder>() {

        private var items: List<RomEntry> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        fun submitList(newItems: List<RomEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(
            val card: LinearLayout,
            val badge: TextView,
            val title: TextView,
            val subtitle: TextView,
            val launchBtn: TextView,
            val delBtn: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 9), UiKit.dp(ctx, 12), UiKit.dp(ctx, 9))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiKit.dp(ctx, 7) }
            }
            val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val badge = TextView(ctx).apply {
                textSize = 9f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 2), UiKit.dp(ctx, 6), UiKit.dp(ctx, 2))
            }
            val title = TextView(ctx).apply {
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 8), 0, 0, 0)
            }
            top.addView(badge)
            top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(top)

            val subtitle = TextView(ctx).apply {
                textSize = 10f
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                setPadding(0, UiKit.dp(ctx, 3), 0, UiKit.dp(ctx, 7))
            }
            card.addView(subtitle)

            val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val launchBtn = UiKit.makeHardwareButton(
                ctx, "ЗАПУСТИТЬ НА ТВ ▶",
                fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
                textSizeSp = 11f, padV = 7
            )
            val delBtn = UiKit.makeHardwareButton(
                ctx, "×",
                fillHex = UiKit.SURFACE_KEY_ALT, strokeHex = UiKit.BORDER_SUBTLE, textHex = UiKit.TEXT_MUTED,
                textSizeSp = 13f, padH = 0, padV = 6
            )
            btnRow.addView(launchBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            btnRow.addView(delBtn, LinearLayout.LayoutParams(UiKit.dp(ctx, 38), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(ctx, 6)
            })
            card.addView(btnRow)
            return Holder(card, badge, title, subtitle, launchBtn, delBtn)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.card.background = UiKit.makeCardDrawable(holder.card.context, accentHex = accentFor(item.system))
            holder.badge.text = item.system.badge
            holder.badge.background = makeSystemTagBg(holder.badge.context, item.system)
            holder.title.text = item.title
            val discText = if (item.discCount > 1) " · ${item.discCount} дисков" else ""
            holder.subtitle.text = "${item.formattedSize()}$discText · ${item.fileName}"
            holder.launchBtn.setOnClickListener { onLaunchTv(item) }
            holder.delBtn.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    private inner class TvCatalogAdapter(
        private val isDownloaded: (CatalogGame) -> Boolean,
        private val isDownloading: (CatalogGame) -> Boolean,
        private val getProgress: () -> Int,
        private val onLaunchOrDownloadTv: (CatalogGame) -> Unit
    ) : RecyclerView.Adapter<TvCatalogAdapter.Holder>() {

        private var items: List<CatalogGame> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        fun notifyProgress(gameId: String?) {
            if (gameId == null) return
            recyclerView.post {
                if (isFinishing || isDestroyed || recyclerView.isComputingLayout) return@post
                val idx = items.indexOfFirst { it.id == gameId }
                if (idx >= 0) runCatching { notifyItemChanged(idx, "progress") }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.contains("progress")) {
                bindActionState(holder, items[position])
                return
            }
            super.onBindViewHolder(holder, position, payloads)
        }

        private fun bindActionState(holder: Holder, game: CatalogGame) {
            val downloaded = isDownloaded(game)
            val loading = isDownloading(game)
            val isBios = game.category == "bios"
            when {
                loading -> {
                    val p = getProgress()
                    holder.actionBtn.text = if (p > 0) "ЗАГРУЗКА $p%" else "ЗАГРУЗКА..."
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#2A2010", UiKit.AMBER, "#FDE68A")
                }
                isBios -> {
                    holder.actionBtn.text = "УСТАНОВИТЬ BIOS"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#1E1B4B", UiKit.PS_INDIGO, "#E0E7FF")
                }
                downloaded -> {
                    holder.actionBtn.text = "ЗАПУСТИТЬ НА ТВ ▶"
                    UiKit.styleHardwareButton(holder.actionBtn, true, "#133528", UiKit.EMERALD, "#D1FAE5")
                }
                else -> {
                    holder.actionBtn.text = "СКАЧАТЬ И ЗАПУСТИТЬ НА ТВ"
                    UiKit.styleHardwareButton(holder.actionBtn, true, UiKit.SURFACE_KEY, UiKit.BORDER_ACTIVE, UiKit.TEXT_MAIN)
                }
            }
        }

        fun submitList(newItems: List<CatalogGame>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(
            val card: LinearLayout,
            val badge: TextView,
            val title: TextView,
            val meta: TextView,
            val desc: TextView,
            val actionBtn: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 9), UiKit.dp(ctx, 12), UiKit.dp(ctx, 9))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiKit.dp(ctx, 7) }
            }
            val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val badge = TextView(ctx).apply {
                textSize = 9f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 2), UiKit.dp(ctx, 6), UiKit.dp(ctx, 2))
            }
            val title = TextView(ctx).apply {
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
                setPadding(UiKit.dp(ctx, 8), 0, UiKit.dp(ctx, 6), 0)
            }
            val meta = TextView(ctx).apply {
                textSize = 9f
                setTextColor(Color.parseColor(UiKit.AMBER))
            }
            top.addView(badge)
            top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(meta)
            card.addView(top)

            val desc = TextView(ctx).apply {
                textSize = 11f
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                setPadding(0, UiKit.dp(ctx, 3), 0, UiKit.dp(ctx, 7))
            }
            card.addView(desc)

            val actionBtn = UiKit.makeHardwareButton(ctx, "СКАЧАТЬ НА ТВ", textSizeSp = 11f, padV = 7)
            card.addView(actionBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return Holder(card, badge, title, meta, desc, actionBtn)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val game = items[position]
            val downloaded = isDownloaded(game)
            val loading = isDownloading(game)
            val isBios = game.category == "bios"

            holder.card.background = UiKit.makeCardDrawable(holder.card.context, accentHex = accentFor(game.system))
            holder.badge.text = if (isBios) "BIOS" else game.system.badge
            holder.badge.background = makeSystemTagBg(holder.badge.context, game.system)
            holder.title.text = game.title
            holder.meta.text = game.sizeLabel()
            holder.desc.text = if (game.description.isNotBlank()) "${game.genre} · ${game.description}" else game.genre

            bindActionState(holder, game)
            holder.actionBtn.setOnClickListener { onLaunchOrDownloadTv(game) }
        }

        override fun getItemCount(): Int = items.size
    }
}
