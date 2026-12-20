package com.garickbox.igruxa2.ui.retro

import android.Manifest
import android.app.UiModeManager
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import com.garickbox.igruxa2.input.Port1Mode
import com.garickbox.igruxa2.input.Port1Priority
import com.garickbox.igruxa2.remoteplay.RetroCaptureService
import com.garickbox.igruxa2.remoteplay.RetroTvStreamer
import com.garickbox.igruxa2.remoteplay.TvStreamQuality
import com.garickbox.igruxa2.ui.remoteplay.PhoneScreenMode
import com.garickbox.igruxa2.ui.remoteplay.PhoneStreamState
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.LibretroDroid
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

class RetroEmulationActivity : ComponentActivity() {
    private lateinit var repo: RetroRomRepository
    private var rootView: FrameLayout? = null
    private var rom: RomEntry? = null
    private var retroView: GLRetroView? = null
    private var touchBridge: RetroTouchBridge? = null
    private var quickMenu: RetroQuickMenu? = null
    private var layoutToolbar: RetroLayoutToolbar? = null
    private var ffActive = false
    private var muted = false
    private var exiting = false
    private var launchedCore: Ps1CoreChoice = Ps1CoreChoice.PCSX_REARMED
    private var renderedFrames = 0
    private var windowFrames = 0
    private var windowStartMs = 0L
    private var tvStreamer: RetroTvStreamer? = null
    private var tvQrOverlay: RetroTvQrOverlay? = null
    private var tvStatusLabel = "На ТВ"
    private var tvAudioStatus = "Звук на ТВ: не включён"
    private var gamepadCurtain: View? = null
    private var oledCurtain: View? = null
    private val swanCheckHandler = Handler(Looper.getMainLooper())
    private var swanWatchdogStarted = false
    private var swanBlackHits = 0
    private var swanCheckDone = false
    private var menuPaused = false
    private var lastMeasuredFps = 0f
    private val previewPulseHandler = Handler(Looper.getMainLooper())
    private val endPulseRunnable = Runnable {
        if (menuPaused && !exiting) retroView?.frameSpeed = 0
    }
    private var calibrationStartMs = 0L
    private var pendingHotStateBytes: ByteArray? = null
    private var hotStateRestored = false
    private val aspectRealignHandler = Handler(Looper.getMainLooper())
    private val shaderDebounceHandler = Handler(Looper.getMainLooper())
    private var pendingShaderRunnable: Runnable? = null

    private fun hotStateFile(romId: String): java.io.File =
        java.io.File(cacheDir, "igruxa_hot_state_${romId.replace(Regex("[^A-Za-z0-9._-]"), "_")}.bin")

    private fun isSwanActive(activeRom: RomEntry?): Boolean =
        activeRom?.system == ConsoleSystem.PS1 && Ps1AutoTune.effectiveCore(this, activeRom.id) == Ps1CoreChoice.SWANSTATION

    private fun currentContentRatio(activeRom: RomEntry?): Float {
        if (isSwanActive(activeRom)) {
            val eff = Ps1AutoTune.resolveSwan(this, activeRom!!.id, tvStreamer?.isRunning == true)
            if (eff.widescreen) return 16f / 9f
        }
        return 4f / 3f
    }

    private fun scheduleAspectRealign(rv: GLRetroView, force: Boolean = true) {
        val activeRom = rom
        val mode = RetroDisplayController.getAspect(this)
        val contentRatio = currentContentRatio(activeRom)
        val isSwan = isSwanActive(activeRom)
        fun applyOnce(f: Boolean) {
            if (exiting || isFinishing) return
            rootView?.let { root ->
                if (root.width > 0 && root.height > 0) {
                    RetroDisplayController.applyAspectLayout(
                        rv, root.width, root.height, mode,
                        force = f, contentRatio = contentRatio, isSwanCore = isSwan,
                    )
                }
            }
        }
        aspectRealignHandler.removeCallbacksAndMessages(null)
        applyOnce(force)
        aspectRealignHandler.postDelayed({ applyOnce(true) }, 240L)
        aspectRealignHandler.postDelayed({ applyOnce(true) }, 600L)
    }

    private fun performHotReload(rv: GLRetroView, activeRom: RomEntry, toastText: String) {
        val state = runCatching { rv.serializeState() }.getOrNull()
        val file = hotStateFile(activeRom.id)
        if (state != null && state.isNotEmpty()) {
            runCatching { file.writeBytes(state) }
                .onSuccess {
                    LibrarySystemDirs.appendLaunchLog(this, "HotReload save-state OK (${state.size} B)")
                }
                .onFailure {
                    runCatching { file.delete() }
                }
        } else {
            runCatching { file.delete() }
        }
        Toast.makeText(this, toastText, Toast.LENGTH_SHORT).show()
        quickMenu?.hide()
        saveSram()
        recreate()
    }

    private fun tryRestoreHotState(rv: GLRetroView, activeRom: RomEntry) {
        if (hotStateRestored) return
        val bytes = pendingHotStateBytes ?: return
        hotStateRestored = true
        pendingHotStateBytes = null
        runCatching {
            val ok = rv.unserializeState(bytes)
            LibrarySystemDirs.appendLaunchLog(this, "HotReload restore: ok=$ok (${bytes.size} B)")
        }.onFailure { err ->
            LibrarySystemDirs.appendLaunchLog(this, "HotReload restore err: ${err.message}")
        }
        scheduleAspectRealign(rv, force = true)
    }

    private fun applyShaderDebounced(rv: GLRetroView, mode: RetroShaderMode, delayMs: Long = 160L) {
        pendingShaderRunnable?.let { shaderDebounceHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!exiting && !isFinishing) {
                RetroDisplayController.applyShaderLive(rv, mode)
                pulsePreviewFrames(140L)
            }
        }
        pendingShaderRunnable = r
        shaderDebounceHandler.postDelayed(r, delayMs)
    }

    private val audioPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchMediaProjectionPrompt()
        else {
            tvAudioStatus = "Без звука: нет разрешения записи"
            refreshTvQr()
        }
    }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == RESULT_OK && data != null) {
            RetroCaptureService.startAndAwait(this) {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val proj = runCatching { mpm?.getMediaProjection(res.resultCode, data) }.getOrNull()
                if (proj != null) {
                    tvAudioStatus = "Звук на ТВ: 48 kHz стерео (захват игры)"
                    tvStreamer?.attachAudioProjection(proj)
                } else {
                    tvAudioStatus = "Без звука: захват недоступен"
                }
                refreshTvQr()
            }
        } else {
            tvAudioStatus = "Без звука: захват экрана отклонён"
            refreshTvQr()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = RetroRomRepository(this)
        val activeRom = repo.listRoms().firstOrNull { it.id == intent.getStringExtra(EXTRA_ROM_ID) }
        if (activeRom == null) {
            Toast.makeText(this, "ROM не найден в библиотеке", Toast.LENGTH_LONG).show()
            exitToAppHome(); return
        }
        val issue = RetroDiagnostics.validateBeforeLaunch(this, activeRom)
        if (issue != null) {
            Toast.makeText(this, issue, Toast.LENGTH_LONG).show()
            exitToAppHome(); return
        }
        RetroPlayerRouter.reset()
        rom = activeRom
        repo.markPlayed(activeRom.id)
        if (activeRom.system == ConsoleSystem.PS1) {
            runCatching { Ps1BiosManager.syncFromExternalDirs(this) }
            val autoRec = Ps1AutoTune.ensureApplied(this, activeRom.id)
            launchedCore = Ps1AutoTune.effectiveCore(this, activeRom.id)
            if (!autoRec.manualDisabled && autoRec.changes.isNotEmpty()) {
                Toast.makeText(this, "PS1 Авто: ${autoRec.tierLabel} · ур.${autoRec.qualityLevel}", Toast.LENGTH_SHORT).show()
            }
        } else {
            Ps1BiosManager.ensureRegionFallbacks(repo.getSystemDirectory())
        }
        applyFullscreen()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
        }.also { rootView = it }
        runCatching {
            val hf = hotStateFile(activeRom.id)
            if (hf.isFile && hf.length() > 0L) {
                pendingHotStateBytes = hf.readBytes()
                hotStateRestored = false
                hf.delete()
            } else {
                pendingHotStateBytes = null
                hotStateRestored = true
            }
        }
        val rv = GLRetroView(this, RetroHostConfig.buildData(this, repo, activeRom)).also {
            retroView = it
            lifecycle.addObserver(it)
        }
        observeStreams(rv, activeRom)
        root.addView(rv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        root.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            RetroDisplayController.applyAspectLayout(
                rv, r - l, b - t, RetroDisplayController.getAspect(this),
                contentRatio = currentContentRatio(activeRom), isSwanCore = isSwanActive(activeRom),
            )
        }

        val padBg = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = false
        }.also { gamepadCurtain = it }
        root.addView(padBg, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val isTv = (getSystemService(UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val toolbar = RetroLayoutToolbar(
            context = this,
            onScaleDelta = { touchBridge?.scaleSelected(it) },
            onReset = { touchBridge?.resetLayout() },
            onCancel = { touchBridge?.exitEditMode(save = false) },
            onSave = { touchBridge?.exitEditMode(save = true) },
        ).also { layoutToolbar = it }

        if (!isTv) {
            val bridge = RetroTouchBridge(
                context = this,
                rv = rv,
                system = activeRom.system,
                onMenu = { quickMenu?.toggle() },
                onEditStateChanged = { editing -> toolbar.visibility = if (editing) View.VISIBLE else View.GONE },
                onSelectionChanged = { label, scale -> toolbar.updateSelection(label, scale) },
            ).also { touchBridge = it }
            root.addView(bridge.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        val menu = RetroQuickMenu(
            context = this,
            title = activeRom.title,
            showPs1CoreSwitch = activeRom.system == ConsoleSystem.PS1 && Ps1CoreChoice.entries.count { it.available(this) } > 1,
            showPs1AutoTune = activeRom.system == ConsoleSystem.PS1,
            onAction = { handleMenuAction(it) },
            onVisibilityChanged = { open -> setMenuPaused(open) },
            onDropdownSelected = { key, value -> handleDropdownSelected(key, value) },
            optionsProvider = { key -> buildDropdownOptions(key) },
        ).also { quickMenu = it }
        refreshMenuLabels()

        val curtain = TextView(this).apply {
            setBackgroundColor(Color.BLACK)
            setTextColor(Color.argb(110, 148, 163, 184))
            gravity = Gravity.CENTER
            textSize = 14f
            text = "📺 Идёт стрим на ТВ\nНажмите, чтобы показать экран"
            visibility = View.GONE
            isClickable = true
            setOnClickListener { applyPhoneScreenMode(PhoneScreenMode.NORMAL) }
        }.also { oledCurtain = it }
        root.addView(curtain, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val toolbarLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = 16; leftMargin = 24; rightMargin = 24 }
        root.addView(toolbar, toolbarLp)
        ViewCompat.setOnApplyWindowInsetsListener(toolbar) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            (v.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = bars.top.coerceAtLeast(12)
                lp.leftMargin = bars.left.coerceAtLeast(18)
                lp.rightMargin = bars.right.coerceAtLeast(18)
                v.layoutParams = lp
            }
            insets
        }
        val tvOverlay = RetroTvQrOverlay(
            context = this,
            onQualityChanged = { preset, fps, buf ->
                val s = tvStreamer
                if (s != null) s.applyLiveQuality(preset, fps, buf)
                else {
                    TvStreamQuality.setPreset(this, preset)
                    TvStreamQuality.setFps(this, fps)
                    TvStreamQuality.setBufferMode(this, buf)
                }
                refreshTvQr()
            },
            onPhoneModeChanged = { mode -> applyPhoneScreenMode(mode) },
            onRequestAudio = { requestTvAudioCapture() },
            onStop = {
                tvStreamer?.stop()
                tvStreamer = null
                tvStatusLabel = "На ТВ"
                tvAudioStatus = "Звук на ТВ: не включён"
                if (activeRom.system == ConsoleSystem.PS1) {
                    rv.updateVariables(*RetroHostConfig.coreVariables(this, activeRom.system, activeRom.id, tvStreaming = false))
                    RetroDisplayController.applyShaderLive(rv, Ps1AutoTune.effectiveShader(this, activeRom.id, tvStreaming = false))
                }
                applyPhoneScreenMode(PhoneScreenMode.NORMAL)
                refreshMenuLabels()
            },
        ).also { tvQrOverlay = it }
        root.addView(menu, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(tvOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(
            TextView(this).apply {
                text = "✿ Меню"; textSize = 12f; setTextColor(Color.WHITE)
                setBackgroundColor(Color.argb(175, 15, 23, 42)); setPadding(24, 12, 24, 12)
                setOnClickListener { quickMenu?.toggle() }
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = 18; marginEnd = 18 },
        )

        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    tvQrOverlay?.visibility == View.VISIBLE -> tvQrOverlay?.hide()
                    layoutToolbar?.visibility == View.VISIBLE -> touchBridge?.exitEditMode(save = true)
                    else -> quickMenu?.toggle()
                }
            }
        })
    }

    private fun observeStreams(rv: GLRetroView, activeRom: RomEntry) {
        renderedFrames = 0
        windowFrames = 0
        val launchMs = android.os.SystemClock.elapsedRealtime()
        calibrationStartMs = launchMs + Ps1AutoTune.WARMUP_MS
        windowStartMs = calibrationStartMs
        if (activeRom.system == ConsoleSystem.PS1) Ps1AutoTune.beginSession(activeRom.id, launchMs)
        // Donor live-only contract: never recreate() the console during Auto-Tune.
        lifecycleScope.launch {
            rv.getGLRetroEvents().collectLatest { ev ->
                when (ev) {
                    is GLRetroView.GLRetroEvents.SurfaceCreated -> {
                        runOnUiThread {
                            val startShader = if (activeRom.system == ConsoleSystem.PS1) Ps1AutoTune.effectiveShader(this@RetroEmulationActivity, activeRom.id, tvStreamer?.isRunning == true) else RetroDisplayController.getShader(this@RetroEmulationActivity)
                            RetroDisplayController.applyShaderLive(rv, startShader)
                            scheduleAspectRealign(rv, force = true)
                            if (activeRom.system == ConsoleSystem.PS1 && launchedCore == Ps1CoreChoice.SWANSTATION && Ps1AutoTune.effectiveSwanRenderer(this@RetroEmulationActivity, activeRom.id) == "OpenGL") {
                                startSwanBlackScreenWatchdog(rv, activeRom)
                            }
                        }
                    }
                    is GLRetroView.GLRetroEvents.FrameRendered -> {
                        renderedFrames++
                        if (!hotStateRestored && renderedFrames >= 2) {
                            val isSwanGl = activeRom.system == ConsoleSystem.PS1 &&
                                launchedCore == Ps1CoreChoice.SWANSTATION &&
                                Ps1AutoTune.effectiveSwanRenderer(this@RetroEmulationActivity, activeRom.id) == "OpenGL"
                            if (!isSwanGl) {
                                runOnUiThread { tryRestoreHotState(rv, activeRom) }
                            }
                        }
                        if (activeRom.system == ConsoleSystem.PS1 && !exiting) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            val pausedOrTurbo = menuPaused || ffActive || quickMenu?.visibility == View.VISIBLE || tvQrOverlay?.visibility == View.VISIBLE
                            if (now < windowStartMs || pausedOrTurbo) {
                                if (pausedOrTurbo && now >= windowStartMs) {
                                    windowFrames = 0
                                    windowStartMs = now
                                }
                            } else {
                                windowFrames++
                                val elapsed = now - windowStartMs
                                val calElapsed = (now - calibrationStartMs).coerceAtLeast(0L)
                                val targetWindowMs = Ps1AutoTune.windowMsForElapsed(calElapsed)
                                if (elapsed >= targetWindowMs) {
                                    val fps = windowFrames * 1000f / elapsed.toFloat()
                                    lastMeasuredFps = fps
                                    windowFrames = 0
                                    windowStartMs = now
                                    val casting = tvStreamer?.isRunning == true
                                    val calNote = if (calElapsed < Ps1AutoTune.CALIBRATION_DURATION_MS) {
                                        "калибр. ${(calElapsed / 1000L).coerceAtMost(120L)}с/120с"
                                    } else ""
                                    runOnUiThread { quickMenu?.updateFps(fps) }
                                    val step = Ps1AutoTune.evaluateWindow(this@RetroEmulationActivity, activeRom.id, fps, casting, now, calNote)
                                    if (calElapsed >= Ps1AutoTune.CALIBRATION_DURATION_MS &&
                                        !Ps1AutoTune.isLocked(this@RetroEmulationActivity, activeRom.id) &&
                                        step is Ps1AutoTune.StepDecision.None
                                    ) {
                                        if (Ps1AutoTune.autoFreezeAfterCalibration(this@RetroEmulationActivity, activeRom.id)) {
                                            runOnUiThread {
                                                refreshMenuLabels()
                                                Toast.makeText(this@RetroEmulationActivity, "🔒 Настройки зафиксированы (${fps.toInt()} fps)", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                    when (step) {
                                        is Ps1AutoTune.StepDecision.None -> Unit
                                        is Ps1AutoTune.StepDecision.UpdateLive -> {
                                            runOnUiThread {
                                                val isSwanGl = launchedCore == Ps1CoreChoice.SWANSTATION &&
                                                    Ps1AutoTune.effectiveSwanRenderer(this@RetroEmulationActivity, activeRom.id) == "OpenGL"
                                                if (!isSwanGl) {
                                                    rv.updateVariables(*RetroHostConfig.coreVariables(this@RetroEmulationActivity, activeRom.system, activeRom.id, casting))
                                                    RetroDisplayController.applyShaderLive(rv, step.shader)
                                                } else {
                                                    // Live-safe update without jarring engine recreate() mid-game!
                                                    rv.updateVariables(*RetroHostConfig.coreVariables(this@RetroEmulationActivity, activeRom.system, activeRom.id, casting))
                                                    RetroDisplayController.applyShaderLive(rv, step.shader)
                                                }
                                                refreshMenuLabels()
                                                Toast.makeText(this@RetroEmulationActivity, step.message, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        is Ps1AutoTune.StepDecision.Warning -> {
                                            runOnUiThread {
                                                Toast.makeText(this@RetroEmulationActivity, step.message, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            rv.getGLRetroErrors().collectLatest { code ->
                runOnUiThread {
                    val coreName = if (activeRom.system == ConsoleSystem.PS1) launchedCore.soName else RetroDiagnostics.resolveCoreSoName(this@RetroEmulationActivity, activeRom.system)
                    val msg = when (code) {
                        LibretroDroid.ERROR_LOAD_LIBRARY -> "Не удалось загрузить ядро $coreName"
                        LibretroDroid.ERROR_LOAD_GAME -> "Ошибка чтения ${activeRom.title}. Для PS1 проверьте .chd/.pbp или .bin рядом с .cue."
                        else -> "Ошибка эмуляции ($coreName, код $code)"
                    }
                    LibrarySystemDirs.appendLaunchLog(this@RetroEmulationActivity, "ERROR code=$code core=$coreName msg=$msg")
                    if (activeRom.system == ConsoleSystem.PS1 && launchedCore == Ps1CoreChoice.SWANSTATION && !swanCheckDone && Ps1AutoTune.effectiveSwanRenderer(this@RetroEmulationActivity, activeRom.id) == "OpenGL") {
                        swanCheckDone = true
                        swanCheckHandler.removeCallbacksAndMessages(null)
                        Ps1AutoTune.markSwanOpenGlFailed(this@RetroEmulationActivity, activeRom.id, "GL error=$code")
                        Toast.makeText(this@RetroEmulationActivity, "DuckStation OpenGL не стартовал → авто-откат на Software HD", Toast.LENGTH_LONG).show()
                        saveSram(); recreate()
                    } else {
                        Toast.makeText(this@RetroEmulationActivity, msg, Toast.LENGTH_LONG).show()
                        exitToAppHome()
                    }
                }
            }
        }
    }

    private fun handleMenuAction(action: RetroQuickMenu.Action) {
        val rv = retroView ?: return
        val active = rom ?: return
        when (action) {
            RetroQuickMenu.Action.SAVE -> {
                rv.serializeState().let { if (it.isNotEmpty()) repo.saveStateBytes(active.id, 0, it) }
                Toast.makeText(this, "Сохранено в слот 1", Toast.LENGTH_SHORT).show()
            }
            RetroQuickMenu.Action.LOAD -> {
                val bytes = repo.loadStateBytes(active.id, 0)
                if (bytes != null) rv.unserializeState(bytes)
                else Toast.makeText(this, "Слот 1 пуст", Toast.LENGTH_SHORT).show()
            }
            RetroQuickMenu.Action.SHADER -> {
                val next = RetroDisplayController.getShader(this).next()
                if (active.system == ConsoleSystem.PS1) Ps1AutoTune.markManualOverride(this, active.id)
                RetroDisplayController.setShader(this, next)
                RetroDisplayController.applyShaderLive(rv, next)
                refreshMenuLabels()
                Toast.makeText(this, "Фильтр: ${next.label}", Toast.LENGTH_SHORT).show()
            }
            RetroQuickMenu.Action.ASPECT -> {
                val next = RetroDisplayController.getAspect(this).next()
                RetroDisplayController.setAspect(this, next)
                val activeRom = rom
                if (activeRom != null && isSwanActive(activeRom)) {
                    rv.updateVariables(*RetroHostConfig.coreVariables(this, activeRom.system, activeRom.id, tvStreamer?.isRunning == true))
                }
                scheduleAspectRealign(rv, force = true)
                refreshMenuLabels()
                Toast.makeText(this, "Экран: ${next.label}", Toast.LENGTH_SHORT).show()
            }
            RetroQuickMenu.Action.PRESET -> {
                val next = RetroDisplayController.getPreset(this).next()
                if (active.system == ConsoleSystem.PS1) Ps1AutoTune.markManualOverride(this, active.id)
                RetroDisplayController.applyPresetToRetro(this, next)
                RetroDisplayController.applyShaderLive(rv, RetroDisplayController.getShader(this))
                rv.updateVariables(*RetroHostConfig.coreVariables(this, active.system, active.id, tvStreamer?.isRunning == true))
                refreshMenuLabels()
                Toast.makeText(this, "Режим: ${next.label}", Toast.LENGTH_SHORT).show()
            }
            RetroQuickMenu.Action.TURBO -> {
                ffActive = !ffActive; if (!menuPaused) rv.frameSpeed = if (ffActive) 2 else 1; refreshMenuLabels()
            }
            RetroQuickMenu.Action.MUTE -> {
                muted = !muted; if (!menuPaused) rv.audioEnabled = !muted; refreshMenuLabels()
            }
            RetroQuickMenu.Action.EDIT_LAYOUT -> touchBridge?.enterEditMode()
            RetroQuickMenu.Action.AUTO_HIDE_PAD -> {
                val on = RetroPlayerRouter.toggleAutoHide(this)
                if (!on) touchBridge?.showTouchControls()
                refreshMenuLabels()
                Toast.makeText(this, if (on) "Автоскрытие макета: ВКЛ" else "Автоскрытие макета: ВЫКЛ", Toast.LENGTH_SHORT).show()
            }
            RetroQuickMenu.Action.TV_STREAM -> {
                var s = tvStreamer
                if (s == null || !s.isRunning) {
                    s = RetroTvStreamer(
                        context = this,
                        surfaceView = rv,
                        gameTitle = active.title,
                        onStateChanged = { running, status ->
                            runOnUiThread {
                                tvStatusLabel = if (running) status.removePrefix("ТВ стрим: ") else "На ТВ"
                                if (active.system == ConsoleSystem.PS1 && !exiting) {
                                    rv.updateVariables(*RetroHostConfig.coreVariables(this@RetroEmulationActivity, active.system, active.id, tvStreaming = running))
                                    RetroDisplayController.applyShaderLive(rv, Ps1AutoTune.effectiveShader(this@RetroEmulationActivity, active.id, tvStreaming = running))
                                }
                                refreshMenuLabels()
                                refreshTvQr()
                            }
                        },
                        onAudioStatus = { msg ->
                            runOnUiThread {
                                tvAudioStatus = msg
                                refreshTvQr()
                            }
                        },
                    )
                    tvStreamer = s
                    tvStatusLabel = s.start().removePrefix("ТВ стрим: ")
                    requestTvAudioCapture()
                }
                if (active.system == ConsoleSystem.PS1) {
                    rv.updateVariables(*RetroHostConfig.coreVariables(this, active.system, active.id, tvStreaming = true))
                    RetroDisplayController.applyShaderLive(rv, Ps1AutoTune.effectiveShader(this, active.id, tvStreaming = true))
                }
                tvQrOverlay?.show(s.pairingUri, tvStatusLabel, tvAudioStatus)
                refreshMenuLabels()
            }
            RetroQuickMenu.Action.SWAP_PLAYERS -> {
                RetroPlayerRouter.swapPlayers()
                refreshMenuLabels()
                Toast.makeText(this, "Игроки: ${RetroPlayerRouter.playersLabel()}", Toast.LENGTH_SHORT).show()
            }
            RetroQuickMenu.Action.CORE_SWITCH -> {
                val cur = Ps1AutoTune.effectiveCore(this, active.id)
                val next = if (cur == Ps1CoreChoice.PCSX_REARMED) Ps1CoreChoice.SWANSTATION else Ps1CoreChoice.PCSX_REARMED
                Ps1AutoTune.switchCore(this, active.id, next)
                Toast.makeText(this, "Запуск ${next.label} (свой Автотюн v6 ВКЛ)...", Toast.LENGTH_SHORT).show()
                saveSram(); recreate()
            }
            RetroQuickMenu.Action.AUTO_TUNE -> {
                val info = Ps1AutoTune.describe(this, active.id)
                if (Ps1AutoTune.reset(this, active.id)) {
                    Toast.makeText(this, "Авто-настройка сброшена ($info). Перезапуск...", Toast.LENGTH_LONG).show()
                    saveSram(); recreate()
                } else {
                    Ps1AutoTune.ensureApplied(this, active.id)
                    Toast.makeText(this, Ps1AutoTune.describe(this, active.id), Toast.LENGTH_LONG).show()
                    refreshMenuLabels()
                }
            }
            RetroQuickMenu.Action.RESUME -> Unit
            RetroQuickMenu.Action.EXIT -> exitToAppHome()
        }
    }

    private fun exitToAppHome() {
        if (exiting) return
        exiting = true
        runCatching { tvStreamer?.stop() }; tvStreamer = null
        RetroCaptureService.stop(this)
        runCatching { retroView?.audioEnabled = false }
        runCatching { retroView?.frameSpeed = 0 }
        saveSram()
        if (isTaskRoot || intent.getBooleanExtra(EXTRA_RETURN_HOME, false)) {
            runCatching {
                val mainCls = Class.forName("com.garickbox.igruxa2.Main")
                startActivity(Intent(this, mainCls).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        finish()
    }

    private fun requestTvAudioCapture() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            tvAudioStatus = "Без звука: нужен Android 10+"
            refreshTvQr()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            launchMediaProjectionPrompt()
        }
    }

    private fun launchMediaProjectionPrompt() {
        val mpm = getSystemService(MediaProjectionManager::class.java) ?: return
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun applyPhoneScreenMode(mode: PhoneScreenMode) {
        PhoneStreamState.mode.value = mode
        val attrs = window.attributes
        when (mode) {
            PhoneScreenMode.NORMAL -> {
                gamepadCurtain?.visibility = View.GONE
                oledCurtain?.visibility = View.GONE
                attrs.screenBrightness = -1f
            }
            PhoneScreenMode.GAMEPAD_ONLY -> {
                gamepadCurtain?.visibility = View.VISIBLE
                oledCurtain?.visibility = View.GONE
                touchBridge?.showTouchControls()
                attrs.screenBrightness = -1f
            }
            PhoneScreenMode.BLACK_OFF -> {
                gamepadCurtain?.visibility = View.GONE
                oledCurtain?.visibility = View.VISIBLE
                attrs.screenBrightness = 0.01f
            }
        }
        window.attributes = attrs
    }

    private fun refreshTvQr() {
        val s = tvStreamer
        tvQrOverlay?.update(s?.pairingUri, tvStatusLabel, tvAudioStatus)
    }

    private fun setMenuPaused(paused: Boolean) {
        menuPaused = paused
        val rv = retroView ?: return
        previewPulseHandler.removeCallbacks(endPulseRunnable)
        if (paused) {
            rv.audioEnabled = false
            rv.frameSpeed = 0
            quickMenu?.updateFps(lastMeasuredFps)
            refreshMenuLabels()
        } else if (!exiting) {
            rv.frameSpeed = if (ffActive) 2 else 1
            rv.audioEnabled = !muted
        }
    }

    private fun pulsePreviewFrames(durationMs: Long = 140L) {
        val rv = retroView ?: return
        if (!menuPaused || exiting) return
        previewPulseHandler.removeCallbacks(endPulseRunnable)
        rv.frameSpeed = 1
        previewPulseHandler.postDelayed(endPulseRunnable, durationMs)
    }

    private fun buildDropdownOptions(key: String): Pair<String?, List<Pair<String?, String>>> {
        val active = rom ?: return null to emptyList()
        val isPs1 = active.system == ConsoleSystem.PS1
        val casting = tvStreamer?.isRunning == true
        return when (key) {
            "autoMode" -> {
                val cur = Ps1AutoTune.getAutoMode(this, active.id)
                cur to listOf(
                    Ps1AutoTune.MODE_BALANCED to "Баланс (720p · 60 FPS)",
                    Ps1AutoTune.MODE_HD to "Красота (HD+ · без лимита)",
                    Ps1AutoTune.MODE_COMPACT to "Плавность (макс. FPS)",
                )
            }
            "core" -> {
                val cur = Ps1AutoTune.effectiveCore(this, active.id).id
                cur to Ps1CoreChoice.entries.filter { it.available(this) }.map { it.id to it.label }
            }
            "aspect" -> {
                val cur = RetroDisplayController.getAspect(this).id
                cur to RetroAspectMode.entries.map { it.id to it.label }
            }
            "preset" -> {
                val cur = RetroDisplayController.getPreset(this).id
                cur to EnginePreset.entries.map { it.id to it.label }
            }
            Ps1AutoTune.PIN_SHADER -> {
                val cur = if (isPs1) Ps1AutoTune.getPin(this, active.id, key) else RetroDisplayController.getShader(this).id
                val items = buildList {
                    if (isPs1) add(null to "Авто")
                    RetroShaderMode.entries.forEach { add(it.id to it.label) }
                }
                cur to items
            }
            Ps1AutoTune.PIN_RES_SCALE -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(
                    null to "Авто",
                    "1" to "1× (240p оригинал)",
                    "2" to "2× (480p баланс)",
                    "3" to "3× (720p HD)",
                    "4" to "4× (960–1080p)",
                    "5" to "5× (1200p)",
                    "6" to "6× (2K+ флагман)",
                )
            }
            Ps1AutoTune.PIN_TEX_FILTER -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(
                    null to "Авто",
                    "Nearest" to "Nearest (чётки пиксели)",
                    "Bilinear" to "Bilinear (мягко)",
                    "BilinearBinAlpha" to "BilinearBinAlpha (быстрый топ)",
                    "JINC2" to "JINC2 (тяжёлый)",
                    "JINC2BinAlpha" to "JINC2BinAlpha (тяжёлый топ)",
                    "xBR" to "xBR (сглаживание краёв)",
                    "xBRBinAlpha" to "xBRBinAlpha",
                )
            }
            Ps1AutoTune.PIN_PGXP -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(
                    null to "Авто",
                    "off" to "Выкл",
                    "std" to "Стандарт (без дрожания)",
                    "ultra" to "Ультра (+Color +ProjFP)",
                )
            }
            Ps1AutoTune.PIN_MSAA -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "1" to "Выкл", "2" to "2× MSAA", "4" to "4× MSAA")
            }
            Ps1AutoTune.PIN_TRUE_COLOR -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "true" to "TrueColor (24-bit)", "false" to "16-bit (оригинал)")
            }
            Ps1AutoTune.PIN_CHROMA -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "true" to "Вкл (FMV глаже)", "false" to "Выкл")
            }
            Ps1AutoTune.PIN_WIDESCREEN -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "true" to "Вкл (16:9 в 3D)", "false" to "Выкл")
            }
            Ps1AutoTune.PIN_CROP_MODE -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто (Overscan)", "Overscan" to "Overscan (чисто)", "Borders" to "Borders (убрать поля)", "None" to "None (сырой кадр)")
            }
            Ps1AutoTune.PIN_PCSX_ENH -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "1x" to "1× (240p)", "2x_fast" to "2× NEON лёгкий", "2x_full" to "2× NEON полный")
            }
            Ps1AutoTune.PIN_PCSX_SKIP -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "disabled" to "Выкл", "auto" to "Auto (по FPS)")
            }
            Ps1AutoTune.PIN_PCSX_DITHER -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "enabled" to "Вкл", "disabled" to "Выкл")
            }
            Ps1AutoTune.PIN_PCSX_CLOCK -> {
                val cur = Ps1AutoTune.getPin(this, active.id, key)
                cur to listOf(null to "Авто", "auto" to "Auto", "85" to "85%", "100" to "100%")
            }
            else -> null to emptyList()
        }
    }

    private fun handleDropdownSelected(key: String, value: String?) {
        val rv = retroView ?: return
        val active = rom ?: return
        val isPs1 = active.system == ConsoleSystem.PS1
        val casting = tvStreamer?.isRunning == true
        when (key) {
            "toggleLock" -> if (isPs1) {
                val nowLocked = Ps1AutoTune.toggleLocked(this, active.id)
                if (!nowLocked) {
                    calibrationStartMs = android.os.SystemClock.elapsedRealtime()
                    windowStartMs = calibrationStartMs
                    windowFrames = 0
                }
                Toast.makeText(
                    this,
                    if (nowLocked) "🔒 Настройки заморожены" else "🔓 Разморожено (авто-подбор 2 мин)",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            "autoMode" -> if (isPs1 && value != null) {
                Ps1AutoTune.setAutoMode(this, active.id, value)
                calibrationStartMs = android.os.SystemClock.elapsedRealtime()
                windowStartMs = calibrationStartMs
                windowFrames = 0
                rv.updateVariables(*RetroHostConfig.coreVariables(this, active.system, active.id, casting))
                applyShaderDebounced(rv, Ps1AutoTune.effectiveShader(this, active.id, casting), 120L)
                pulsePreviewFrames(200L)
                Toast.makeText(this, "Режим: ${Ps1AutoTune.autoModeLabel(value)}", Toast.LENGTH_SHORT).show()
            }
            "resetPins" -> if (isPs1) {
                Ps1AutoTune.clearAllOverrides(this, active.id)
                calibrationStartMs = android.os.SystemClock.elapsedRealtime()
                windowStartMs = calibrationStartMs
                windowFrames = 0
                rv.updateVariables(*RetroHostConfig.coreVariables(this, active.system, active.id, casting))
                applyShaderDebounced(rv, Ps1AutoTune.effectiveShader(this, active.id, casting), 120L)
                pulsePreviewFrames(200L)
                Toast.makeText(this, "Сброс в Авто (калибровка 2 мин)", Toast.LENGTH_SHORT).show()
            }
            "core" -> if (isPs1 && value != null) {
                val next = Ps1CoreChoice.fromId(value)
                if (next != Ps1AutoTune.effectiveCore(this, active.id)) {
                    Ps1AutoTune.switchCore(this, active.id, next)
                    Toast.makeText(this, "Запуск ${next.label}...", Toast.LENGTH_SHORT).show()
                    quickMenu?.hide()
                    saveSram(); recreate()
                    return
                }
            }
            "aspect" -> if (value != null) {
                val mode = RetroAspectMode.fromId(value)
                RetroDisplayController.setAspect(this, mode)
                if (isSwanActive(active)) {
                    rv.updateVariables(*RetroHostConfig.coreVariables(this, active.system, active.id, casting))
                }
                scheduleAspectRealign(rv, force = true)
                pulsePreviewFrames(120L)
            }
            "preset" -> if (value != null) {
                val preset = EnginePreset.fromId(value)
                RetroDisplayController.applyPresetToRetro(this, preset)
                RetroDisplayController.applyShaderLive(rv, RetroDisplayController.getShader(this))
                rv.updateVariables(*RetroHostConfig.coreVariables(this, active.system, active.id, casting))
                pulsePreviewFrames(160L)
            }
            Ps1AutoTune.PIN_SHADER -> {
                if (isPs1) {
                    Ps1AutoTune.setOverride(this, active.id, Ps1AutoTune.PIN_SHADER, value)
                    applyShaderDebounced(rv, Ps1AutoTune.effectiveShader(this, active.id, casting), 160L)
                } else if (value != null) {
                    val sh = RetroShaderMode.fromId(value)
                    RetroDisplayController.setShader(this, sh)
                    applyShaderDebounced(rv, sh, 160L)
                }
            }
            else -> if (isPs1) {
                Ps1AutoTune.setOverride(this, active.id, key, value)
                calibrationStartMs = android.os.SystemClock.elapsedRealtime()
                windowStartMs = calibrationStartMs
                windowFrames = 0
                // Apply instantly without resetting the game engine!
                rv.updateVariables(*RetroHostConfig.coreVariables(this, active.system, active.id, casting))
                scheduleAspectRealign(rv, force = true)
                pulsePreviewFrames(200L)
            }
        }
        refreshMenuLabels()
    }

    private fun refreshMenuLabels() {
        val activeId = rom?.id
        val isPs1 = rom?.system == ConsoleSystem.PS1
        val casting = tvStreamer?.isRunning == true
        val core = if (isPs1) Ps1AutoTune.effectiveCore(this, activeId) else Ps1CoreChoice.PCSX_REARMED
        val isSwan = isPs1 && core == Ps1CoreChoice.SWANSTATION
        val rec = if (isPs1 && !activeId.isNullOrBlank()) Ps1AutoTune.load(this, activeId) else null
        val pins = rec?.pins?.keys ?: emptySet()
        val swan = if (isSwan) Ps1AutoTune.resolveSwan(this, activeId, casting) else null
        val pcsx = if (isPs1 && !isSwan) Ps1AutoTune.resolvePcsx(this, activeId, casting) else null
        val pgxpTxt = when (swan?.pgxp) {
            "ultra" -> "Ультра"
            "std" -> "Стандарт"
            else -> "Выкл"
        }
        val enhTxt = when (pcsx?.enh) {
            "2x_full" -> "2× полный"
            "2x_fast" -> "2× лёгкий"
            else -> "1×"
        }
        quickMenu?.updateState(
            shader = (if (isPs1) Ps1AutoTune.effectiveShader(this, activeId, casting) else RetroDisplayController.getShader(this)).label,
            aspect = RetroDisplayController.getAspect(this).label,
            preset = (if (isPs1) Ps1AutoTune.effectivePreset(this, activeId) else RetroDisplayController.getPreset(this)).shortLabel,
            turbo = ffActive,
            muted = muted,
            core = if (isPs1) core.label else "",
            autoHide = RetroPlayerRouter.isAutoHideEnabled(this),
            players = RetroPlayerRouter.playersLabel(),
            tvStreaming = casting,
            tvStatus = tvStatusLabel,
            autoTune = if (isPs1) Ps1AutoTune.shortLabel(this, activeId) else "Авто",
            isSwan = isSwan,
            autoMode = if (isPs1) Ps1AutoTune.autoModeLabel(Ps1AutoTune.getAutoMode(this, activeId)) else "Авто",
            res = if (swan != null) (if (swan.renderer == "Software") "1× SW" else "${swan.scale}×") else "Авто",
            filter = swan?.texFilter ?: "Авто",
            pgxp = pgxpTxt,
            msaa = if (swan?.msaa == "1" || swan == null) "Выкл" else "${swan.msaa}×",
            trueColor = if (swan?.trueColor == true) "24-bit" else "16-bit",
            chroma = if (swan?.chroma == true) "Вкл" else "Выкл",
            wide = if (swan?.widescreen == true) "Вкл" else "Выкл",
            crop = swan?.cropMode ?: "Авто",
            pcsxEnh = enhTxt,
            pcsxSkip = if (pcsx?.skip == "auto") "Auto" else "Выкл",
            pcsxDither = if (pcsx?.dither == "enabled") "Вкл" else "Выкл",
            pcsxClock = pcsx?.clock ?: "Auto",
            pins = pins,
            locked = if (isPs1) Ps1AutoTune.isLocked(this, activeId) else false,
        )
    }

    private fun applyFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun saveSram() {
        val active = rom ?: return
        runCatching {
            retroView?.serializeSRAM()?.let { if (it.isNotEmpty()) repo.saveSram(active.id, it) }
        }
    }

    override fun onPause() {
        if (!isChangingConfigurations) saveSram()
        super.onPause()
    }

    private fun startSwanBlackScreenWatchdog(rv: GLRetroView, activeRom: RomEntry) {
        if (swanWatchdogStarted || swanCheckDone) return
        swanWatchdogStarted = true
        swanBlackHits = 0
        fun scheduleProbe(delayMs: Long) {
            swanCheckHandler.postDelayed({
                if (exiting || isChangingConfigurations || isFinishing || swanCheckDone) return@postDelayed
                if (quickMenu?.visibility == View.VISIBLE || tvQrOverlay?.visibility == View.VISIBLE) {
                    scheduleProbe(2_500L)
                    return@postDelayed
                }
                if (rv.holder.surface?.isValid != true || renderedFrames == 0) {
                    scheduleProbe(3_000L)
                    return@postDelayed
                }
                val bmp = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888)
                runCatching {
                    PixelCopy.request(rv, bmp, { code ->
                        try {
                            if (exiting || isChangingConfigurations || isFinishing || swanCheckDone) return@request
                            if (code == PixelCopy.SUCCESS) {
                                var nonBlack = false
                                var maxLuma = 0
                                val px = IntArray(32 * 18)
                                bmp.getPixels(px, 0, 32, 0, 0, 32, 18)
                                for (c in px) {
                                    val r = (c shr 16) and 0xFF
                                    val g = (c shr 8) and 0xFF
                                    val b = c and 0xFF
                                    val l = maxOf(r, maxOf(g, b))
                                    if (l > maxLuma) maxLuma = l
                                    if (r > 6 || g > 6 || b > 6) {
                                        nonBlack = true
                                    }
                                }
                                if (nonBlack) {
                                    swanCheckDone = true
                                    Ps1AutoTune.markSwanOpenGlOk(this, activeRom.id)
                                    val casting = tvStreamer?.isRunning == true
                                    val effWarm = Ps1AutoTune.resolveSwan(this, activeRom.id, casting, warmupSafeFilter = true)
                                    val eff = Ps1AutoTune.resolveSwan(this, activeRom.id, casting, warmupSafeFilter = false)
                                    if (effWarm.texFilter != eff.texFilter) {
                                        rv.updateVariables(*RetroHostConfig.coreVariables(this, activeRom.system, activeRom.id, casting, warmupSafeFilter = false))
                                    }
                                    tryRestoreHotState(rv, activeRom)
                                    scheduleAspectRealign(rv, force = true)
                                    LibrarySystemDirs.appendLaunchLog(this, "DuckStation/Swan OpenGL: кадр ОК (maxLuma=$maxLuma, frames=$renderedFrames, ${eff.scale}× ${eff.texFilter}, ${eff.shader.label})")
                                } else {
                                    swanBlackHits++
                                    LibrarySystemDirs.appendLaunchLog(this, "DuckStation/Swan OpenGL: чёрный кадр #$swanBlackHits/3 (maxLuma=$maxLuma, frames=$renderedFrames)")
                                    if (swanBlackHits >= 3) {
                                        swanCheckDone = true
                                        Ps1AutoTune.markSwanOpenGlFailed(this, activeRom.id, "чёрный экран 3 пробы (frames=$renderedFrames, maxLuma=$maxLuma)")
                                        Toast.makeText(this, "DuckStation OpenGL: чёрный экран → Software HD", Toast.LENGTH_LONG).show()
                                        saveSram(); recreate()
                                    } else {
                                        scheduleProbe(5_000L)
                                    }
                                }
                            } else {
                                LibrarySystemDirs.appendLaunchLog(this, "DuckStation/Swan OpenGL: PixelCopy code=$code (frames=$renderedFrames)")
                                scheduleProbe(5_000L)
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }, swanCheckHandler)
                }.onFailure {
                    bmp.recycle()
                    scheduleProbe(5_000L)
                }
            }, delayMs)
        }
        scheduleProbe(14_000L)
    }

    override fun onDestroy() {
        swanCheckHandler.removeCallbacksAndMessages(null)
        previewPulseHandler.removeCallbacksAndMessages(null)
        aspectRealignHandler.removeCallbacksAndMessages(null)
        shaderDebounceHandler.removeCallbacksAndMessages(null)
        runCatching { tvStreamer?.stop() }; tvStreamer = null
        RetroCaptureService.stop(this)
        if (!exiting && !isChangingConfigurations) saveSram()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (tvQrOverlay?.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN && tvQrOverlay?.handlePadKey(event.keyCode) == true) return true
            return super.dispatchKeyEvent(event)
        }
        if (quickMenu?.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN && quickMenu?.handlePadKey(event.keyCode) == true) return true
            return super.dispatchKeyEvent(event)
        }
        val rv = retroView ?: return super.dispatchKeyEvent(event)
        val isPad = event.isFromSource(InputDevice.SOURCE_GAMEPAD) || event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.isFromSource(InputDevice.SOURCE_DPAD)
        if (isPad && (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)) {
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE && event.action == KeyEvent.ACTION_DOWN) { quickMenu?.toggle(); return true }
            if (event.action == KeyEvent.ACTION_DOWN) touchBridge?.hideForGamepad()
            val port = RetroPlayerRouter.portForDevice(event.deviceId)
            rv.sendKeyEvent(event.action, event.keyCode, port)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val rv = retroView ?: return super.dispatchGenericMotionEvent(ev)
        val isPad = ev.isFromSource(InputDevice.SOURCE_JOYSTICK) || ev.isFromSource(InputDevice.SOURCE_GAMEPAD)
        if (isPad && ev.action == MotionEvent.ACTION_MOVE && quickMenu?.visibility != View.VISIBLE && tvQrOverlay?.visibility != View.VISIBLE) {
            val hx = ev.getAxisValue(MotionEvent.AXIS_HAT_X); val hy = ev.getAxisValue(MotionEvent.AXIS_HAT_Y)
            val moved = abs(hx) > 0.4f || abs(hy) > 0.4f || abs(ev.getAxisValue(MotionEvent.AXIS_X)) > 0.35f || abs(ev.getAxisValue(MotionEvent.AXIS_Y)) > 0.35f
            if (moved) touchBridge?.hideForGamepad()
            val port = RetroPlayerRouter.portForDevice(ev.deviceId)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, if (abs(hx) > 0.4f) hx else 0f, if (abs(hy) > 0.4f) hy else 0f, port)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, ev.getAxisValue(MotionEvent.AXIS_X), ev.getAxisValue(MotionEvent.AXIS_Y), port)
            rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, ev.getAxisValue(MotionEvent.AXIS_Z), ev.getAxisValue(MotionEvent.AXIS_RZ), port)
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    companion object {
        private const val EXTRA_ROM_ID = "rom_id"
        private const val EXTRA_RETURN_HOME = "return_home"
        fun launch(context: Context, romId: String, returnHomeOnExit: Boolean = false) {
            val intent = Intent(context, RetroEmulationActivity::class.java)
                .putExtra(EXTRA_ROM_ID, romId)
                .putExtra(EXTRA_RETURN_HOME, returnHomeOnExit)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
