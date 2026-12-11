package com.garickbox.igruxa.ui

import android.app.Presentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.core.Ps1Buttons
import com.garickbox.igruxa.core.UpscaleNativeBridge
import com.garickbox.igruxa.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa.gamepad.Ps1MultiTouchGamepadView
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.LibretroDroid
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.system.exitProcess

class EmulationActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROM_ID = "extra_rom_id"
        private val exitGeneration = AtomicLong(0L)
        private val exitHandler = Handler(Looper.getMainLooper())
        private const val PREFS = "igruxa_prefs"
        private const val KEY_SHADER = "phone_shader_preset_v2"
        private const val KEY_PS2_SHADER = "ps2_shader_preset_v1"
        private const val KEY_TV_SHADER = "tv_shader_preset_v4"
        private const val KEY_TV_RENDER_SCALE = "tv_render_scale_v2"
        private const val KEY_ASPECT = "phone_aspect_mode_v1"
        private const val KEY_TV_ASPECT = "tv_aspect_mode_v1"
        private const val KEY_SEGA_6BTN = "sega_6btn"
        private const val KEY_HAPTICS_LVL = "haptics_level"
        private const val KEY_ALPHA = "pad_alpha"
        private const val KEY_LOCK_LANDSCAPE = "lock_landscape"
        private const val KEY_USE_EXTERNAL_PAD = "use_external_pad_v1"
        private const val KEY_USE_EXTERNAL_PAD_TV = "tv_use_external_pad_v2"
        private const val KEY_HIDE_TOUCH_WITH_PAD = "hide_touch_with_pad_v1"
        private const val KEY_SHOW_PERF_HUD = "show_perf_hud_v1"
    }

    private lateinit var repo: RomRepository
    private var rom: RomEntry? = null
    private var retroView: GLRetroView? = null

    private lateinit var rootFrame: FrameLayout
    private lateinit var phoneLayoutShell: LinearLayout
    private lateinit var videoContainer: FrameLayout
    private lateinit var portraitPadHost: FrameLayout
    private lateinit var landscapePadHost: FrameLayout

    private var classicGamepad: MultiTouchGamepadView? = null
    private var ps1Gamepad: Ps1MultiTouchGamepadView? = null
    private lateinit var daisyMenu: DaisyQuickMenuOverlay
    private lateinit var daisyTriggerBadge: TextView
    private lateinit var perfHudBadge: TextView
    private val perfHudHandler = Handler(Looper.getMainLooper())

    private lateinit var editToolbar: LinearLayout
    private lateinit var editSelectedText: TextView
    private lateinit var editAlphaBtn: TextView
    private lateinit var pauseOverlay: FrameLayout
    private lateinit var pauseButtonsContainer: LinearLayout
    private lateinit var pauseTitleText: TextView
    private lateinit var pauseSubtitleText: TextView

    private var displayManager: DisplayManager? = null
    private var tvPresentation: Presentation? = null
    private var activeExternalDisplayId: Int? = null

    private var isTvDevice = false
    private var editToolbarAtTop = false
    private var shaderPreset = ShaderPreset.CUT3
    private var tvShaderPreset = ShaderPreset.XBR2
    private var tvRenderScale = TvRenderScale.NATIVE
    private var aspectMode = AspectMode.AUTO
    private var tvAspectMode = AspectMode.AUTO
    private var sixButtonSega = true
    private var dualShockMode = true
    private var hapticsLevel = 2
    private var padAlpha = 0.78f
    private var lockLandscape = true
    private var useExternalPad = true
    private var hideTouchWithPad = false
    private var fastForward = false
    private var menuVisible = false
    private var ps2Renderer = "Auto"
    private var ps2ResScale = "auto"
    private var ps2SpeedMode = "auto"
    private var ps2Filter = "Bilinear (PS2)"
    private var ps2Widescreen = false
    private var showPerfHud = false
    private var perfLogActive = false
    private var perfLogTicksLeft = 0
    private var perfLogStartMs = 0L
    private val perfLogLines = ArrayList<String>(40)
    private var lastSavedPerfLog = ""
    private var sramSavedThisPause = false
    private var ps2BootConfirmed = false
    private var ps2BootConfirmedAtMs = 0L
    private var ps2AutoGovLevel = 0
    private var ps2AutoLowStreak = 0
    private var ps2AutoHighStreak = 0
    private var prevPs1TouchMask = 0

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshExternalDisplay()
        override fun onDisplayRemoved(displayId: Int) = refreshExternalDisplay()
        override fun onDisplayChanged(displayId: Int) = refreshExternalDisplay()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        exitGeneration.incrementAndGet()
        exitHandler.removeCallbacksAndMessages(null)
        super.onCreate(savedInstanceState)

        repo = RomRepository(this)
        val romId = intent.getStringExtra(EXTRA_ROM_ID)
        rom = repo.listRoms().firstOrNull { it.id == romId }
        val activeRom = rom
        if (activeRom == null) {
            Toast.makeText(this, "Игра не найдена", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        repo.markPlayed(activeRom.id)

        HardwareControllerConfig.resetActivePorts()
        isTvDevice = RetroHostHelper.isTelevisionDevice(this)

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val defaultPhoneShader = when (activeRom.system) {
            ConsoleSystem.PS2 -> ShaderPreset.SHARP
            ConsoleSystem.PS1 -> ShaderPreset.XBR2
            else -> ShaderPreset.CUT3
        }
        val shaderPrefKey = if (activeRom.system == ConsoleSystem.PS2) KEY_PS2_SHADER else KEY_SHADER
        shaderPreset = ShaderPreset.fromId(prefs.getString(shaderPrefKey, defaultPhoneShader.id), defaultPhoneShader)
        tvShaderPreset = ShaderPreset.fromId(prefs.getString(KEY_TV_SHADER, ShaderPreset.XBR2.id), ShaderPreset.XBR2)
        tvRenderScale = TvRenderScale.fromId(prefs.getString(KEY_TV_RENDER_SCALE, TvRenderScale.NATIVE.id), TvRenderScale.NATIVE)
        aspectMode = AspectMode.fromId(prefs.getString(KEY_ASPECT, AspectMode.AUTO.id))
        tvAspectMode = AspectMode.fromId(prefs.getString(KEY_TV_ASPECT, AspectMode.AUTO.id))
        sixButtonSega = prefs.getBoolean(KEY_SEGA_6BTN, true)
        dualShockMode = HardwareControllerConfig.isPs1DualShockEnabled(this)
        hapticsLevel = prefs.getInt(KEY_HAPTICS_LVL, 2).coerceIn(0, 3)
        padAlpha = prefs.getFloat(KEY_ALPHA, 0.78f)
        lockLandscape = prefs.getBoolean(KEY_LOCK_LANDSCAPE, true)
        useExternalPad = if (isTvDevice) {
            prefs.getBoolean(KEY_USE_EXTERNAL_PAD_TV, true)
        } else {
            prefs.getBoolean(KEY_USE_EXTERNAL_PAD, true)
        }
        hideTouchWithPad = prefs.getBoolean(KEY_HIDE_TOUCH_WITH_PAD, false)
        ps2Renderer = RetroHostHelper.getPs2Renderer(this)
        ps2ResScale = RetroHostHelper.getPs2ResScale(this)
        ps2SpeedMode = RetroHostHelper.getPs2SpeedMode(this)
        ps2Filter = RetroHostHelper.getPs2Filter(this)
        ps2Widescreen = RetroHostHelper.isPs2Widescreen(this)
        showPerfHud = if (prefs.contains(KEY_SHOW_PERF_HUD)) {
            prefs.getBoolean(KEY_SHOW_PERF_HUD, activeRom.system == ConsoleSystem.PS2)
        } else {
            activeRom.system == ConsoleSystem.PS2
        }

        if (!isTvDevice) {
            requestedOrientation = if (lockLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            }
        }

        RetroHostHelper.prepareCutoutFullscreen(this)

        rootFrame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        phoneLayoutShell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        videoContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateVideoBounds() }
        }
        portraitPadHost = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG_CHASSIS))
            visibility = View.GONE
        }
        landscapePadHost = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        phoneLayoutShell.addView(
            videoContainer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        phoneLayoutShell.addView(
            portraitPadHost,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0f)
        )
        rootFrame.addView(
            phoneLayoutShell,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        rootFrame.addView(
            landscapePadHost,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        createGamepadForSystem(activeRom.system)
        syncTouchControlsVisibility()

        val initialShader = if (isTvDevice) tvShaderPreset else shaderPreset
        val view = try {
            RetroHostHelper.createRetroView(
                context = this,
                repo = repo,
                rom = activeRom,
                shaderPreset = initialShader,
                sixButtonSega = sixButtonSega,
                dualShockMode = dualShockMode,
                scope = lifecycleScope,
                onCoreError = { msg ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this@EmulationActivity, msg, Toast.LENGTH_LONG).show()
                            finish()
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            Toast.makeText(this, t.message ?: "Не удалось запустить ${activeRom.title}", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        retroView = view
        lifecycle.addObserver(view)
        RetroHostHelper.attachSurfaceScaleListener(view) {
            if (isTvDevice || tvPresentation != null) tvRenderScale else null
        }
        videoContainer.addView(
            view,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )

        daisyTriggerBadge = UiKit.makeHardwareButton(
            this, "◈ Экран",
            fillHex = "#880F172A", strokeHex = activeRom.system.accentHex, textHex = UiKit.TEXT_MAIN,
            textSizeSp = 10f, padH = 9, padV = 5
        ).apply {
            isFocusable = false
            visibility = if (isTvDevice) View.GONE else View.VISIBLE
            setOnClickListener { toggleDaisyMenu() }
        }
        rootFrame.addView(
            daisyTriggerBadge,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = UiKit.dp(this@EmulationActivity, 8)
                marginEnd = UiKit.dp(this@EmulationActivity, 10)
            }
        )
        perfHudBadge = TextView(this).apply {
            text = "${activeRom.system.badge} · старт..."
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            background = UiKit.makeCardDrawable(
                this@EmulationActivity,
                fillHex = "#B3070B14",
                accentHex = activeRom.system.accentHex,
                radiusDp = 6
            )
            setPadding(UiKit.dp(context, 8), UiKit.dp(context, 4), UiKit.dp(context, 8), UiKit.dp(context, 4))
            isFocusable = false
            isClickable = false
            visibility = if (showPerfHud) View.VISIBLE else View.GONE
        }
        rootFrame.addView(
            perfHudBadge,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                topMargin = UiKit.dp(this@EmulationActivity, 8)
                marginStart = UiKit.dp(this@EmulationActivity, 10)
            }
        )

        editToolbar = buildEditToolbar()
        rootFrame.addView(
            editToolbar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = UiKit.dp(this@EmulationActivity, 10) }
        )

        daisyMenu = DaisyQuickMenuOverlay(this, activeRom.system.accentHex).apply {
            onCycleFilter = { delta ->
                val useTv = isTvDevice || tvPresentation != null
                val next = (if (useTv) tvShaderPreset else shaderPreset).step(delta, isTv = useTv)
                if (useTv) {
                    tvShaderPreset = next
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_SHADER, next.id).apply()
                } else {
                    shaderPreset = next
                    val key = if (activeRom.system == ConsoleSystem.PS2) KEY_PS2_SHADER else KEY_SHADER
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(key, next.id).apply()
                }
                RetroHostHelper.applyShaderPreset(retroView, next, activeRom.system)
                val activeAspect = if (useTv) tvAspectMode else aspectMode
                updateState(DaisyQuickMenuOverlay.shortFilterName(next, activeRom.system), activeAspect.label)
            }
            onCycleAspect = { delta ->
                val useTv = isTvDevice || tvPresentation != null
                val nextAspect = (if (useTv) tvAspectMode else aspectMode).step(delta)
                if (useTv) {
                    tvAspectMode = nextAspect
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_ASPECT, nextAspect.id).apply()
                } else {
                    aspectMode = nextAspect
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_ASPECT, nextAspect.id).apply()
                }
                updateVideoBounds()
                val activeFilter = if (useTv) tvShaderPreset else shaderPreset
                updateState(DaisyQuickMenuOverlay.shortFilterName(activeFilter, activeRom.system), nextAspect.label)
            }
        }
        rootFrame.addView(
            daisyMenu,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        pauseOverlay = buildPauseOverlay(activeRom)
        rootFrame.addView(
            pauseOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        setContentView(rootFrame)
        RetroHostHelper.enableImmersiveFullscreen(this)
        applyLayoutMode(resources.configuration.orientation)

        displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        displayManager?.registerDisplayListener(displayListener, null)
        refreshExternalDisplay()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isAnyPadInEditMode() -> stopEditMode(save = true)
                    daisyMenu.isShowing -> daisyMenu.hide()
                    menuVisible -> hidePauseMenu()
                    else -> showPauseMenu()
                }
            }
        })
    }

    private fun createGamepadForSystem(system: ConsoleSystem) {
        if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
            classicGamepad = null
            ps1Gamepad = Ps1MultiTouchGamepadView(this).apply {
                analogVisible = dualShockMode
                hapticsLevel = this@EmulationActivity.hapticsLevel
                overlayAlpha = this@EmulationActivity.padAlpha
                onButtonsChanged = { mask ->
                    val port = HardwareControllerConfig.resolveTouchPort(this@EmulationActivity)
                    val diff = prevPs1TouchMask xor mask
                    if (diff != 0) {
                        for ((bit, keyCode) in Ps1Buttons.ALL_BITS) {
                            if ((diff and bit) != 0) {
                                val down = (mask and bit) != 0
                                retroView?.sendKeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode, port)
                            }
                        }
                    }
                    prevPs1TouchMask = mask
                }
                onAnalogChanged = { lx, ly, rx, ry ->
                    val port = HardwareControllerConfig.resolveTouchPort(this@EmulationActivity)
                    retroView?.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, lx, ly, port)
                    retroView?.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rx, ry, port)
                }
                onAnalogTogglePressed = {
                    togglePs1DualShock()
                }
                onMenuPressed = { showPauseMenu() }
                onEditRequested = { startEditMode() }
                onHiddenScreenTapped = {
                    if (hideTouchWithPad) {
                        hideTouchWithPad = false
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_HIDE_TOUCH_WITH_PAD, false).apply()
                        syncTouchControlsVisibility()
                    }
                }
                onEditSelectionChanged = { label, scale ->
                    editSelectedText.text = "$label · ${(scale * 100).toInt()}%"
                }
            }
        } else {
            ps1Gamepad = null
            classicGamepad = MultiTouchGamepadView(this).apply {
                setSystem(system, sixButtonSega)
                hapticsLevel = this@EmulationActivity.hapticsLevel
                overlayAlpha = this@EmulationActivity.padAlpha
                onBitmaskChanged = { prev, next ->
                    val port = HardwareControllerConfig.resolveTouchPort(this@EmulationActivity)
                    PadButtons.dispatchDelta(prev, next) { action, keyCode ->
                        retroView?.sendKeyEvent(action, keyCode, port)
                    }
                }
                onMenuRequested = { showPauseMenu() }
                onEditRequested = { startEditMode() }
                onHiddenScreenTapped = {
                    if (hideTouchWithPad) {
                        hideTouchWithPad = false
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_HIDE_TOUCH_WITH_PAD, false).apply()
                        syncTouchControlsVisibility()
                    }
                }
                onEditSelectionChanged = { label, scale ->
                    editSelectedText.text = "$label · ${(scale * 100).toInt()}%"
                }
            }
        }
    }

    private fun activeGamepadView(): View = ps1Gamepad ?: classicGamepad!!

    private fun isAnyPadInEditMode(): Boolean =
        classicGamepad?.editMode == true || ps1Gamepad?.editMode == true

    private fun resetAllTouchInputState() {
        classicGamepad?.resetInputState()
        ps1Gamepad?.resetInputState()
        prevPs1TouchMask = 0
    }

    private fun updateVideoBounds() {
        val rv = retroView ?: return
        if (tvPresentation != null) return
        val cw = videoContainer.width
        val ch = videoContainer.height
        if (cw <= 0 || ch <= 0) return
        val mode = if (isTvDevice) tvAspectMode else aspectMode
        RetroHostHelper.applyAspectBounds(
            targetView = rv,
            containerW = cw,
            containerH = ch,
            aspectMode = mode,
            nativeW = 4,
            nativeH = 3
        )
    }

    private fun toggleDaisyMenu() {
        val activeRom = rom ?: return
        if (menuVisible || isAnyPadInEditMode()) return
        if (daisyMenu.isShowing) {
            daisyMenu.hide()
        } else {
            val useTv = isTvDevice || tvPresentation != null
            val activeFilter = if (useTv) tvShaderPreset else shaderPreset
            val activeAspect = if (useTv) tvAspectMode else aspectMode
            daisyMenu.show(DaisyQuickMenuOverlay.shortFilterName(activeFilter, activeRom.system), activeAspect.label)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        RetroHostHelper.enableImmersiveFullscreen(this)
        applyLayoutMode(newConfig.orientation)
    }

    private fun refreshExternalDisplay() {
        val dm = displayManager ?: return
        val ext = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull()
        val sys = rom?.system ?: ConsoleSystem.NES

        if (ext != null) {
            if (activeExternalDisplayId != ext.displayId) {
                activeExternalDisplayId = ext.displayId
                attachRetroViewToPresentation(ext)
                RetroHostHelper.applyShaderPreset(retroView, tvShaderPreset, sys)
                RetroHostHelper.applySurfaceResolution(retroView, tvRenderScale)
                applyLayoutMode(resources.configuration.orientation)
            }
        } else if (activeExternalDisplayId != null) {
            activeExternalDisplayId = null
            detachPresentation()
            RetroHostHelper.applyShaderPreset(retroView, if (isTvDevice) tvShaderPreset else shaderPreset, sys)
            RetroHostHelper.applySurfaceResolution(retroView, if (isTvDevice) tvRenderScale else null)
            applyLayoutMode(resources.configuration.orientation)
            updateVideoBounds()
        }
    }

    private fun attachRetroViewToPresentation(display: Display) {
        detachPresentation()
        val rv = retroView ?: return
        (rv.parent as? ViewGroup)?.removeView(rv)

        val presContainer = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        presContainer.addView(
            rv,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )

        val pres = object : Presentation(this, display) {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                setContentView(presContainer)
            }
        }
        runCatching {
            pres.show()
            tvPresentation = pres
            Toast.makeText(this, "HDMI ТВ (${display.name}): телефон в режиме геймпада", Toast.LENGTH_SHORT).show()
        }.onFailure {
            activeExternalDisplayId = null
            presContainer.removeView(rv)
            if (rv.parent == null) {
                videoContainer.addView(
                    rv,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
                )
            }
        }
    }

    private fun detachPresentation() {
        val rv = retroView
        if (rv != null && tvPresentation != null) {
            (rv.parent as? ViewGroup)?.removeView(rv)
            if (!isFinishing && !isDestroyed) {
                videoContainer.addView(
                    rv,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
                )
            }
        }
        runCatching { tvPresentation?.dismiss() }
        tvPresentation = null
    }

    private fun applyLayoutMode(orientation: Int) {
        val projectingToExternalScreen = tvPresentation != null
        val bannerText = if (projectingToExternalScreen) "HDMI НА ТВ · ТЕЛЕФОН В РОЛИ ГЕЙМПАДА" else null
        classicGamepad?.statusBanner = bannerText
        ps1Gamepad?.statusBanner = bannerText

        if (projectingToExternalScreen) {
            classicGamepad?.fullPadMode = true
            portraitPadHost.visibility = View.GONE
            landscapePadHost.visibility = View.VISIBLE
            moveGamepadTo(landscapePadHost)
            return
        }

        val isPortrait = !isTvDevice && orientation == Configuration.ORIENTATION_PORTRAIT
        if (isPortrait) {
            classicGamepad?.fullPadMode = true
            (videoContainer.layoutParams as LinearLayout.LayoutParams).weight = 0.44f
            (portraitPadHost.layoutParams as LinearLayout.LayoutParams).weight = 0.56f
            portraitPadHost.visibility = View.VISIBLE
            landscapePadHost.visibility = View.GONE
            phoneLayoutShell.requestLayout()
            moveGamepadTo(portraitPadHost)
        } else {
            classicGamepad?.fullPadMode = false
            (videoContainer.layoutParams as LinearLayout.LayoutParams).weight = 1f
            (portraitPadHost.layoutParams as LinearLayout.LayoutParams).weight = 0f
            portraitPadHost.visibility = View.GONE
            landscapePadHost.visibility = View.VISIBLE
            phoneLayoutShell.requestLayout()
            moveGamepadTo(landscapePadHost)
        }
    }

    private fun moveGamepadTo(target: FrameLayout) {
        val pad = activeGamepadView()
        val parent = pad.parent as? ViewGroup
        if (parent !== target) {
            parent?.removeView(pad)
            target.addView(
                pad,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
    }

    private fun buildEditToolbar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = UiKit.makeCardDrawable(this@EmulationActivity, accentHex = UiKit.AMBER)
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
                classicGamepad?.adjustSelectedScale(-0.08f)
                ps1Gamepad?.adjustSelectedScale(-0.08f)
            }
        }
        val growBtn = UiKit.makeHardwareButton(this, "+", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener {
                classicGamepad?.adjustSelectedScale(+0.08f)
                ps1Gamepad?.adjustSelectedScale(+0.08f)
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
                classicGamepad?.resetCustomLayout()
                ps1Gamepad?.resetCustomLayout()
                Toast.makeText(this@EmulationActivity, "Раскладка сброшена", Toast.LENGTH_SHORT).show()
            }
        }
        val flipBtn = UiKit.makeHardwareButton(
            this, "⇅",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.AMBER, padH = 10, padV = 6, textSizeSp = 13f
        ).apply {
            setOnClickListener { toggleEditToolbarPosition() }
        }
        val doneBtn = UiKit.makeHardwareButton(
            this, "Готово",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0", padH = 12, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener { stopEditMode(save = true) }
        }

        bar.addView(editSelectedText)
        bar.addView(shrinkBtn)
        bar.addView(growBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 5) })
        bar.addView(editAlphaBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 6) })
        bar.addView(resetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 6) })
        bar.addView(flipBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 5) })
        bar.addView(doneBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 6) })
        return bar
    }

    private fun toggleEditToolbarPosition() {
        editToolbarAtTop = !editToolbarAtTop
        val lp = (editToolbar.layoutParams as? FrameLayout.LayoutParams) ?: return
        lp.gravity = (if (editToolbarAtTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        lp.topMargin = if (editToolbarAtTop) UiKit.dp(this, 10) else 0
        lp.bottomMargin = if (editToolbarAtTop) 0 else UiKit.dp(this, 10)
        editToolbar.layoutParams = lp
    }

    private fun buildPauseOverlay(activeRom: RomEntry): FrameLayout {
        val backdrop = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#B805070B"))
            visibility = View.GONE
            isClickable = !isTvDevice
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            if (!isTvDevice) setOnClickListener { hidePauseMenu() }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(
                this@EmulationActivity,
                accentHex = activeRom.system.accentHex,
                fillHex = UiKit.SURFACE_PANEL,
                strokeHex = UiKit.BORDER_ACTIVE,
                radiusDp = 10
            )
            setPadding(UiKit.dp(context, 18), UiKit.dp(context, 14), UiKit.dp(context, 18), UiKit.dp(context, 14))
            isClickable = true
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        pauseTitleText = TextView(this).apply {
            text = activeRom.title
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        }
        pauseSubtitleText = TextView(this).apply {
            text = "${activeRom.system.displayName} · МЕНЮ НАСТРОЕК"
            textSize = 11f
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            setPadding(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 10))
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
            FrameLayout.LayoutParams(UiKit.dp(this, 440), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER).apply {
                topMargin = UiKit.dp(this@EmulationActivity, 14)
                bottomMargin = UiKit.dp(this@EmulationActivity, 14)
            }
        )
        return backdrop
    }

    private fun showPauseMenu() {
        val activeRom = rom ?: return
        if (menuVisible) return
        menuVisible = true
        daisyMenu.hide()
        resetAllTouchInputState()
        if (!sramSavedThisPause && activeRom.system != ConsoleSystem.PS2) {
            RetroHostHelper.persistSramSafe(retroView, repo, activeRom.id)
            sramSavedThisPause = true
        }
        retroView?.onPause()
        pauseOverlay.visibility = View.VISIBLE
        rebuildPauseButtons(activeRom, focusTag = "resume")
    }

    private fun hidePauseMenu() {
        if (!menuVisible) return
        menuVisible = false
        pauseOverlay.visibility = View.GONE
        sramSavedThisPause = false
        retroView?.onResume()
        RetroHostHelper.enableImmersiveFullscreen(this)
    }

    private fun startEditMode() {
        menuVisible = false
        pauseOverlay.visibility = View.GONE
        daisyMenu.hide()
        if (!sramSavedThisPause && rom?.system != ConsoleSystem.PS2) {
            rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        retroView?.onPause()
        val pad = activeGamepadView()
        pad.visibility = View.VISIBLE
        editToolbar.visibility = View.VISIBLE
        classicGamepad?.enterEditMode()
        ps1Gamepad?.enterEditMode()
        Toast.makeText(this, "Перетаскивай кнопки · +/− размер", Toast.LENGTH_SHORT).show()
    }

    private fun stopEditMode(save: Boolean) {
        classicGamepad?.exitEditMode(save)
        ps1Gamepad?.exitEditMode(save)
        editToolbar.visibility = View.GONE
        syncTouchControlsVisibility()
        sramSavedThisPause = false
        retroView?.onResume()
        RetroHostHelper.enableImmersiveFullscreen(this)
    }

    private fun hapticsLabel(level: Int): String = when (level) {
        0 -> "Выкл"
        1 -> "Слабая"
        2 -> "Средняя"
        else -> "Сильная"
    }

    private fun rebuildPauseButtons(activeRom: RomEntry, focusTag: String? = null) {
        pauseButtonsContainer.removeAllViews()
        val gap = UiKit.dp(this, 7)

        val resumeBtn = UiKit.makeHardwareButton(
            this, "Продолжить игру",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5"
        ).apply {
            tag = "resume"
            setOnClickListener { hidePauseMenu() }
        }
        pauseButtonsContainer.addView(resumeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        val slRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val saveBtn = UiKit.makeHardwareButton(this, "Сохранить слот 1").apply {
            tag = "save1"
            setOnClickListener { hidePauseMenu(); saveState(1) }
        }
        val loadBtn = UiKit.makeHardwareButton(this, "Загрузить слот 1").apply {
            tag = "load1"
            setOnClickListener { hidePauseMenu(); loadState(1) }
        }
        slRow.addView(saveBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        slRow.addView(loadBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
        pauseButtonsContainer.addView(slRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        // Port 1 & Controller setup right inside pause menu
        val portMode = HardwareControllerConfig.getPort1Priority(this)
        val portBtn = UiKit.makeHardwareButton(
            this, portMode.shortLabel + " (Настроить)",
            fillHex = "#132924", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0"
        ).apply {
            tag = "port1"
            setOnClickListener {
                ControllerRemapDialog.show(this@EmulationActivity, activeRom.system) {
                    rebuildPauseButtons(activeRom, focusTag = "port1")
                    RetroHostHelper.enableImmersiveFullscreen(this@EmulationActivity)
                }
            }
        }
        pauseButtonsContainer.addView(portBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        if (!isTvDevice) {
            val ctrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val editBtn = UiKit.makeHardwareButton(
                this, "Макет кнопок",
                fillHex = "#1E2536", strokeHex = UiKit.AMBER, textHex = "#FDE68A"
            ).apply {
                tag = "edit"
                setOnClickListener { startEditMode() }
            }
            val hideTouchBtn = UiKit.makeHardwareButton(
                this,
                if (hideTouchWithPad) "Сенсор: Скрыт" else "Сенсор: Показан"
            ).apply {
                tag = "hide_touch"
                setOnClickListener {
                    toggleHideTouchWithPad()
                    rebuildPauseButtons(activeRom, focusTag = "hide_touch")
                }
            }
            ctrlRow.addView(editBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            ctrlRow.addView(hideTouchBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
            pauseButtonsContainer.addView(ctrlRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })

            val alphaAndVibRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val alphaBtn = UiKit.makeHardwareButton(
                this, "Прозрачность: ${(padAlpha * 100).roundToInt()}%",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE"
            ).apply {
                tag = "pad_alpha"
                setOnClickListener {
                    cyclePadAlpha()
                    rebuildPauseButtons(activeRom, focusTag = "pad_alpha")
                }
            }
            val vibBtn = UiKit.makeHardwareButton(this, "Вибро: ${hapticsLabel(hapticsLevel)}").apply {
                tag = "haptics"
                setOnClickListener {
                    cycleHaptics()
                    rebuildPauseButtons(activeRom, focusTag = "haptics")
                }
            }
            alphaAndVibRow.addView(alphaBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f))
            alphaAndVibRow.addView(vibBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { marginStart = gap })
            pauseButtonsContainer.addView(alphaAndVibRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })
        }

        // Filter & Aspect / Daisy trigger
        val useTvDisp = isTvDevice || tvPresentation != null
        val activeShader = if (useTvDisp) tvShaderPreset else shaderPreset
        val activeAspect = if (useTvDisp) tvAspectMode else aspectMode

        val dispRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val shaderBtn = UiKit.makeHardwareButton(
            this, "Фильтр: ${DaisyQuickMenuOverlay.shortFilterName(activeShader, activeRom.system)}"
        ).apply {
            tag = "shader"
            setOnClickListener { showShaderPicker(activeRom) }
        }
        val aspectBtn = UiKit.makeHardwareButton(
            this, "Экран: ${activeAspect.label}",
            fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5"
        ).apply {
            tag = "aspect"
            setOnClickListener {
                val nextAspect = activeAspect.step(+1)
                if (useTvDisp) {
                    tvAspectMode = nextAspect
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_ASPECT, nextAspect.id).apply()
                } else {
                    aspectMode = nextAspect
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_ASPECT, nextAspect.id).apply()
                }
                updateVideoBounds()
                rebuildPauseButtons(activeRom, focusTag = "aspect")
            }
        }
        dispRow.addView(shaderBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f))
        dispRow.addView(aspectBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { marginStart = gap })
        pauseButtonsContainer.addView(dispRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        val daisyBtn = UiKit.makeHardwareButton(
            this, "Открыть «Ромашку» (OK · Фильтр / Соотношение)",
            fillHex = "#241D10", strokeHex = UiKit.AMBER, textHex = "#FDE68A"
        ).apply {
            tag = "daisy"
            setOnClickListener {
                hidePauseMenu()
                toggleDaisyMenu()
            }
        }
        pauseButtonsContainer.addView(daisyBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        val miscRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (!isTvDevice) {
            val orientBtn = UiKit.makeHardwareButton(
                this, if (lockLandscape) "Ориентация: Альбом" else "Ориентация: Авто"
            ).apply {
                tag = "orient"
                setOnClickListener {
                    toggleOrientationLock()
                    rebuildPauseButtons(activeRom, focusTag = "orient")
                }
            }
            miscRow.addView(orientBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val speedBtn = UiKit.makeHardwareButton(
            this, "Скорость: ${if (fastForward) "2x" else "1x"}"
        ).apply {
            tag = "speed"
            setOnClickListener {
                toggleFastForward()
                rebuildPauseButtons(activeRom, focusTag = "speed")
            }
        }
        miscRow.addView(speedBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f).apply {
            if (!isTvDevice) marginStart = gap
        })

        when (activeRom.system) {
            ConsoleSystem.SEGA_MD -> {
                val segaBtn = UiKit.makeHardwareButton(this, if (sixButtonSega) "6 кн." else "3 кн.").apply {
                    tag = "sega_btn"
                    setOnClickListener {
                        toggleSegaButtons()
                        rebuildPauseButtons(activeRom, focusTag = "sega_btn")
                    }
                }
                miscRow.addView(segaBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.65f).apply { marginStart = gap })
            }
            ConsoleSystem.PS1, ConsoleSystem.PS2 -> {
                val dsBtn = UiKit.makeHardwareButton(this, if (dualShockMode) "DualShock" else "Digital").apply {
                    tag = "ps1_ds"
                    setOnClickListener {
                        togglePs1DualShock()
                        rebuildPauseButtons(activeRom, focusTag = "ps1_ds")
                    }
                }
                miscRow.addView(dsBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply { marginStart = gap })
            }
            ConsoleSystem.NES -> Unit
        }
        val hudBtn = UiKit.makeHardwareButton(
            this,
            if (showPerfHud) "FPS/GPU: Вкл" else "FPS/GPU: Выкл",
            fillHex = if (showPerfHud) "#132924" else UiKit.SURFACE_KEY_ALT,
            strokeHex = if (showPerfHud) UiKit.EMERALD else UiKit.BORDER_SUBTLE,
            textHex = if (showPerfHud) "#A7F3D0" else UiKit.TEXT_MUTED
        ).apply {
            tag = "perf_hud"
            setOnClickListener {
                showPerfHud = !showPerfHud
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SHOW_PERF_HUD, showPerfHud).apply()
                perfHudBadge.visibility = if (showPerfHud || perfLogActive) View.VISIBLE else View.GONE
                if (showPerfHud || perfLogActive) schedulePerfHudTick() else perfHudHandler.removeCallbacks(perfHudTickRunnable)
                rebuildPauseButtons(activeRom, focusTag = "perf_hud")
            }
        }
        miscRow.addView(hudBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { marginStart = gap })
        pauseButtonsContainer.addView(miscRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        if (activeRom.system == ConsoleSystem.PS2) {
            val ps2Row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val rendererBtn = UiKit.makeHardwareButton(
                this,
                "Рендер: ${RetroHostHelper.shortPs2RendererLabel(ps2Renderer, this@EmulationActivity)}",
                fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD"
            ).apply {
                tag = "ps2_renderer"
                setOnClickListener {
                    ps2Renderer = RetroHostHelper.nextPs2Renderer(ps2Renderer)
                    RetroHostHelper.setPs2Renderer(this@EmulationActivity, ps2Renderer)
                    Toast.makeText(
                        this@EmulationActivity,
                        "PS2 рендер: ${RetroHostHelper.shortPs2RendererLabel(ps2Renderer, this@EmulationActivity)} — перезапуск ядра...",
                        Toast.LENGTH_SHORT
                    ).show()
                    recreate()
                }
            }
            val resBtn = UiKit.makeHardwareButton(
                this,
                "Разреш.: ${RetroHostHelper.shortPs2ResLabel(ps2ResScale, this@EmulationActivity)}",
                fillHex = "#0E2235", strokeHex = UiKit.PS2_CYAN, textHex = "#BAE6FD"
            ).apply {
                tag = "ps2_res"
                setOnClickListener {
                    var chosenFlag = false
                    RetroHostHelper.showPs2ResPickerDialog(
                        context = this@EmulationActivity,
                        current = ps2ResScale,
                        onChosen = { chosen ->
                            chosenFlag = true
                            if (chosen != RetroHostHelper.normalizePs2ResScale(ps2ResScale)) {
                                ps2ResScale = chosen
                                RetroHostHelper.setPs2ResScale(this@EmulationActivity, chosen)
                                Toast.makeText(
                                    this@EmulationActivity,
                                    "PS2: ${RetroHostHelper.shortPs2ResLabel(chosen, this@EmulationActivity)} — перезапуск ядра...",
                                    Toast.LENGTH_SHORT
                                ).show()
                                recreate()
                            } else {
                                rebuildPauseButtons(activeRom, focusTag = "ps2_res")
                                RetroHostHelper.enableImmersiveFullscreen(this@EmulationActivity)
                            }
                        },
                        onDismiss = {
                            if (!chosenFlag) {
                                RetroHostHelper.enableImmersiveFullscreen(this@EmulationActivity)
                            }
                        }
                    )
                }
            }
            ps2Row1.addView(rendererBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f))
            ps2Row1.addView(resBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply { marginStart = gap })
            pauseButtonsContainer.addView(ps2Row1, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })

            val ps2Row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val speedModeBtn = UiKit.makeHardwareButton(
                this,
                "Режим: ${RetroHostHelper.shortPs2SpeedLabel(ps2SpeedMode)}",
                fillHex = when (ps2SpeedMode) {
                    "auto" -> "#0E2D24"
                    "fast" -> "#2A1F0D"
                    "accurate" -> UiKit.SURFACE_KEY_ALT
                    else -> "#0F2922"
                },
                strokeHex = when (ps2SpeedMode) {
                    "auto" -> UiKit.PS2_CYAN
                    "fast" -> UiKit.AMBER
                    "accurate" -> UiKit.BORDER_SUBTLE
                    else -> UiKit.EMERALD
                },
                textHex = when (ps2SpeedMode) {
                    "auto" -> "#CFFAFE"
                    "fast" -> "#FDE68A"
                    "accurate" -> UiKit.TEXT_MUTED
                    else -> "#A7F3D0"
                }
            ).apply {
                tag = "ps2_speed_mode"
                setOnClickListener {
                    ps2SpeedMode = RetroHostHelper.nextPs2SpeedMode(ps2SpeedMode)
                    ps2AutoGovLevel = 0
                    ps2AutoLowStreak = 0
                    ps2AutoHighStreak = 0
                    RetroHostHelper.setPs2SpeedMode(this@EmulationActivity, ps2SpeedMode)
                    RetroHostHelper.applyPs2RuntimeOptions(
                        this@EmulationActivity,
                        retroView,
                        ps2SpeedMode,
                        ps2Filter,
                        ps2ResScale,
                        ps2AutoGovLevel
                    )
                    if (ps2SpeedMode == "auto" && ps2BootConfirmed) {
                        schedulePs2AutoGov(1500L)
                    } else {
                        perfHudHandler.removeCallbacks(ps2AutoGovRunnable)
                    }
                    rebuildPauseButtons(activeRom, focusTag = "ps2_speed_mode")
                }
            }
            val filterBtn = UiKit.makeHardwareButton(
                this,
                "Текстуры: ${RetroHostHelper.shortPs2FilterLabel(ps2Filter)}",
                fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN
            ).apply {
                tag = "ps2_filter"
                setOnClickListener {
                    ps2Filter = RetroHostHelper.nextPs2Filter(ps2Filter)
                    RetroHostHelper.setPs2Filter(this@EmulationActivity, ps2Filter)
                    RetroHostHelper.applyPs2RuntimeOptions(
                        this@EmulationActivity,
                        retroView,
                        ps2SpeedMode,
                        ps2Filter,
                        ps2ResScale,
                        ps2AutoGovLevel
                    )
                    rebuildPauseButtons(activeRom, focusTag = "ps2_filter")
                }
            }
            val wsBtn = UiKit.makeHardwareButton(
                this,
                if (ps2Widescreen) "16:9: Вкл" else "16:9: Выкл",
                fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.BORDER_ACTIVE, textHex = UiKit.TEXT_MAIN
            ).apply {
                tag = "ps2_ws"
                setOnClickListener {
                    ps2Widescreen = !ps2Widescreen
                    RetroHostHelper.setPs2Widescreen(this@EmulationActivity, ps2Widescreen)
                    Toast.makeText(this@EmulationActivity, "PS2 16:9: перезапуск ядра...", Toast.LENGTH_SHORT).show()
                    recreate()
                }
            }
            val logBtn = UiKit.makeHardwareButton(
                this,
                if (perfLogActive) "Стоп (${(perfLogTicksLeft + 1) / 2}с)" else "Лог 15с",
                fillHex = if (perfLogActive) "#3A171C" else "#162033",
                strokeHex = if (perfLogActive) "#F87171" else UiKit.PS2_CYAN,
                textHex = if (perfLogActive) "#FECACA" else "#E0F2FE"
            ).apply {
                tag = "ps2_log"
                setOnClickListener {
                    if (perfLogActive) {
                        finishPerfLogCapture(stoppedEarly = true)
                        rebuildPauseButtons(activeRom, focusTag = "ps2_log")
                    } else {
                        startPerfLogCapture(activeRom)
                        hidePauseMenu()
                    }
                }
            }
            ps2Row2.addView(speedModeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f))
            ps2Row2.addView(filterBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply { marginStart = gap })
            ps2Row2.addView(wsBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.78f).apply { marginStart = gap })
            pauseButtonsContainer.addView(ps2Row2, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })

            val ps2DiagRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            ps2DiagRow.addView(logBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (lastSavedPerfLog.isNotBlank() && !perfLogActive) {
                val copyLogBtn = UiKit.makeHardwareButton(
                    this,
                    "Копир.",
                    fillHex = "#132924", strokeHex = UiKit.EMERALD, textHex = "#A7F3D0"
                ).apply {
                    tag = "ps2_copy_log"
                    setOnClickListener {
                        copyTextToClipboard("igruxa_ps2_perf", lastSavedPerfLog)
                        Toast.makeText(this@EmulationActivity, "Лог скопирован в буфер", Toast.LENGTH_SHORT).show()
                    }
                }
                ps2DiagRow.addView(copyLogBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f).apply { marginStart = gap })
            }
            pauseButtonsContainer.addView(ps2DiagRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })
        }

        if (activeRom.system == ConsoleSystem.PS1 && activeRom.discCount > 1) {
            val discBtn = UiKit.makeHardwareButton(
                this, "Сменить диск PS1 (${activeRom.discCount} дисков)",
                fillHex = "#1E1B4B", strokeHex = UiKit.PS_INDIGO, textHex = "#E0E7FF"
            ).apply {
                tag = "disc"
                setOnClickListener { showDiscPicker(activeRom) }
            }
            pauseButtonsContainer.addView(discBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })
        }

        val exitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val resetBtn = UiKit.makeHardwareButton(this, "Сбросить").apply {
            tag = "reset"
            setOnClickListener {
                retroView?.reset()
                hidePauseMenu()
            }
        }
        val exitBtn = UiKit.makeHardwareButton(
            this, "В каталог / меню",
            fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA"
        ).apply {
            tag = "exit"
            setOnClickListener { exitGameSafely() }
        }
        exitRow.addView(resetBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        exitRow.addView(exitBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply { marginStart = gap })
        pauseButtonsContainer.addView(exitRow)

        if (focusTag != null) {
            val focusTarget = pauseButtonsContainer.findViewWithTag<View>(focusTag) ?: resumeBtn
            focusTarget.post { focusTarget.requestFocus() }
        }
    }

    private fun showDiscPicker(activeRom: RomEntry) {
        val currentDisc = runCatching { LibretroDroid.currentDisk() + 1 }.getOrDefault(1)
        val total = runCatching { LibretroDroid.availableDisks() }.getOrDefault(activeRom.discCount).coerceAtLeast(activeRom.discCount)
        val opts = (1..total).map { num ->
            RetroHostHelper.DarkMenuOption("Диск $num", selected = num == currentDisc) {
                runCatching { retroView?.changeDisk(num - 1) }
                hidePauseMenu()
            }
        }
        RetroHostHelper.showDarkActionDialog(
            context = this,
            title = "Выбор диска PS1",
            accentHex = UiKit.PS_INDIGO,
            options = opts
        )
    }

    private fun exitGameSafely() {
        menuVisible = false
        pauseOverlay.visibility = View.GONE
        if (!sramSavedThisPause && rom?.system != ConsoleSystem.PS2) {
            rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        finish()
    }

    private fun copyTextToClipboard(label: String, text: String) {
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        }
    }

    private fun savePerfLogToDownloads(text: String) {
        val fileName = "igruxa_ps2_perf.txt"
        runCatching { java.io.File(filesDir, fileName).writeText(text) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val resolver = contentResolver
                val where = "${MediaStore.Downloads.DISPLAY_NAME}=?"
                resolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, where, arrayOf(fileName))
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    }
                }
            }
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                java.io.File(dir, fileName).writeText(text)
            }
        }
    }

    private fun startPerfLogCapture(activeRom: RomEntry) {
        perfLogLines.clear()
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val gpu = UpscaleNativeBridge.getRendererName().ifBlank { "?" }
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "?"
        perfLogLines.add("# IGRUXA PCSX2 PERF ($stamp) | ${Build.MANUFACTURER} ${Build.MODEL} | SDK ${Build.VERSION.SDK_INT} $abi")
        perfLogLines.add("# Game: ${activeRom.title} | rend=$ps2Renderer | res=$ps2ResScale | speed=$ps2SpeedMode | filt=$ps2Filter | 16:9=$ps2Widescreen | GPU=$gpu")
        perfLogLines.add("# Columns: T+s | live perf & /proc thread-CPU snapshot")
        perfLogActive = true
        perfLogTicksLeft = 30
        perfLogStartMs = System.currentTimeMillis()
        perfHudBadge.visibility = View.VISIBLE
        schedulePerfHudTick()
        Toast.makeText(this, "Запись лога 15с: играйте в тяжёлой 3D-сцене", Toast.LENGTH_LONG).show()
    }

    private fun finishPerfLogCapture(stoppedEarly: Boolean) {
        if (!perfLogActive) return
        perfLogActive = false
        perfLogTicksLeft = 0
        perfHudBadge.visibility = if (showPerfHud) View.VISIBLE else View.GONE
        val footer = if (stoppedEarly) "# Stopped early" else "# Finished 15s capture"
        perfLogLines.add(footer)
        val fullText = perfLogLines.joinToString("\n")
        lastSavedPerfLog = fullText
        copyTextToClipboard("igruxa_ps2_perf", fullText)
        savePerfLogToDownloads(fullText)
        Toast.makeText(
            this,
            "Лог готов (${perfLogLines.size} стр): скопирован в буфер и Downloads/igruxa_ps2_perf.txt",
            Toast.LENGTH_LONG
        ).show()
    }

    private val perfHudTickRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || (!showPerfHud && !perfLogActive)) return
            val stats = UpscaleNativeBridge.getPerfStats()
            val sys = rom?.system ?: ConsoleSystem.NES
            if (stats != null) {
                val gpu = UpscaleNativeBridge.getRendererName()
                    .replace("Adreno (TM) ", "Adreno ")
                    .replace("ARM Mali-", "Mali-")
                    .take(18)
                val bottleneck = when {
                    stats.fps >= 54f -> "Норма"
                    stats.emuAvgMs >= 13f && stats.emuAvgMs >= stats.glAvgMs * 1.4f -> "Упор: CPU/EE+GS"
                    stats.glAvgMs >= 10f -> "Упор: GPU/GLES"
                    else -> "Упор: 3D/VRAM"
                }
                if (perfLogActive) {
                    val elapsedSec = ((System.currentTimeMillis() - perfLogStartMs) / 100L) / 10f
                    val snap = UpscaleNativeBridge.getDebugSnapshot()
                    val line = if (snap.isNotBlank()) {
                        String.format(java.util.Locale.US, "T+%.1fs | %s", elapsedSec, snap)
                    } else {
                        String.format(
                            java.util.Locale.US,
                            "T+%.1fs | fps=%.1f hz=%.1f wall=%.1f cpu=%.1f pre=%.1f gpu=%.1f vk=%d ahb=%d",
                            elapsedSec, stats.fps, stats.runHz, stats.emuAvgMs, stats.threadCpuAvgMs,
                            stats.prePresentAvgMs, stats.glAvgMs,
                            if (stats.vulkanActive) 1 else 0,
                            if (stats.ahbZeroCopy) 1 else 0
                        )
                    }
                    perfLogLines.add(line)
                    perfLogTicksLeft -= 1
                    if (perfLogTicksLeft <= 0) {
                        finishPerfLogCapture(stoppedEarly = false)
                    }
                }
                if (showPerfHud || perfLogActive) {
                    val backendTag = when {
                        sys != ConsoleSystem.PS2 -> ""
                        stats.vulkanActive && stats.ahbZeroCopy -> " · VK-AHB"
                        stats.vulkanActive -> " · VK-RB"
                        stats.hwActive -> " · GL3"
                        else -> " · SW"
                    }
                    val sb = StringBuilder()
                    if (perfLogActive) {
                        sb.append("● LOG ").append((perfLogTicksLeft + 1) / 2).append("с · ")
                    }
                    sb.append(
                        String.format(
                            java.util.Locale.US,
                            "%s%s %.1f FPS · Emu %.1f (CPU %.1f) · пик %.1f",
                            sys.badge, backendTag, stats.fps, stats.emuAvgMs, stats.threadCpuAvgMs, stats.emuMaxMs
                        )
                    )
                    if (stats.hwActive || stats.glAvgMs >= 0.4f) {
                        sb.append(String.format(java.util.Locale.US, " · GPU %.1fмс", stats.glAvgMs))
                    }
                    if (stats.cpuPinned) {
                        sb.append(" · PIN✓")
                    }
                    if (sys == ConsoleSystem.PS2 && ps2SpeedMode == "auto") {
                        val govSuffix = when (ps2AutoGovLevel) {
                            1 -> " · Адапт -25%"
                            2 -> " · Адапт -25%+"
                            3 -> " · Адапт -40%"
                            else -> " · Адапт"
                        }
                        sb.append(govSuffix)
                    }
                    if (gpu.isNotBlank()) sb.append("\n").append(gpu) else sb.append("\n")
                    sb.append(if (gpu.isNotBlank()) " · " else "").append(bottleneck)
                    perfHudBadge.text = sb.toString()
                }
            }
            if (showPerfHud || perfLogActive) {
                perfHudHandler.postDelayed(this, 500L)
            }
        }
    }

    private val ps2WatchdogRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || ps2BootConfirmed || rom?.system != ConsoleSystem.PS2) return
            val stats = UpscaleNativeBridge.getPerfStats()
            if (stats != null && (stats.fps > 0.5f || stats.runHz > 0.5f)) {
                ps2BootConfirmed = true
                ps2BootConfirmedAtMs = System.currentTimeMillis()
                RetroHostHelper.markPs2BootSucceeded(this@EmulationActivity)
                if (ps2SpeedMode == "auto") {
                    schedulePs2AutoGov(4000L)
                }
                return
            }
            perfHudHandler.postDelayed(this, 400L)
        }
    }

    private val ps2AutoGovRunnable: Runnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || rom?.system != ConsoleSystem.PS2 || ps2SpeedMode != "auto" || !ps2BootConfirmed) {
                return
            }
            if (!menuVisible && !isAnyPadInEditMode() && !fastForward &&
                System.currentTimeMillis() - ps2BootConfirmedAtMs >= 4000L
            ) {
                val stats = UpscaleNativeBridge.getPerfStats()
                if (stats != null && stats.fps > 1f) {
                    if (stats.fps in 8f..47f && stats.emuAvgMs >= 15.5f) {
                        ps2AutoLowStreak++
                        ps2AutoHighStreak = 0
                        if (ps2AutoLowStreak >= 2 && ps2AutoGovLevel < 3) {
                            ps2AutoGovLevel++
                            ps2AutoLowStreak = 0
                            RetroHostHelper.applyPs2AutoGovernorLevel(retroView, ps2AutoGovLevel)
                        }
                    } else if (stats.fps >= 55f && stats.emuAvgMs <= 12.5f) {
                        ps2AutoHighStreak++
                        ps2AutoLowStreak = 0
                        if (ps2AutoHighStreak >= 4 && ps2AutoGovLevel > 0) {
                            ps2AutoGovLevel--
                            ps2AutoHighStreak = 0
                            RetroHostHelper.applyPs2AutoGovernorLevel(retroView, ps2AutoGovLevel)
                        }
                    } else {
                        ps2AutoLowStreak = 0
                        ps2AutoHighStreak = 0
                    }
                }
            }
            perfHudHandler.postDelayed(this, 1500L)
        }
    }

    private fun schedulePs2AutoGov(delayMs: Long = 1500L) {
        perfHudHandler.removeCallbacks(ps2AutoGovRunnable)
        if (!isFinishing && !isDestroyed && rom?.system == ConsoleSystem.PS2 && ps2SpeedMode == "auto" && ps2BootConfirmed) {
            perfHudHandler.postDelayed(ps2AutoGovRunnable, delayMs)
        }
    }

    private fun schedulePerfHudTick() {
        perfHudHandler.removeCallbacks(perfHudTickRunnable)
        if (showPerfHud || perfLogActive) perfHudHandler.post(perfHudTickRunnable)
    }

    override fun onResume() {
        super.onResume()
        sramSavedThisPause = false
        RetroHostHelper.enableImmersiveFullscreen(this)
        if (showPerfHud || perfLogActive) schedulePerfHudTick()
        if (rom?.system == ConsoleSystem.PS2) {
            if (!ps2BootConfirmed) {
                perfHudHandler.removeCallbacks(ps2WatchdogRunnable)
                perfHudHandler.postDelayed(ps2WatchdogRunnable, 400L)
            } else if (ps2SpeedMode == "auto") {
                schedulePs2AutoGov(1500L)
            }
        }
    }

    override fun onPause() {
        perfHudHandler.removeCallbacks(perfHudTickRunnable)
        perfHudHandler.removeCallbacks(ps2WatchdogRunnable)
        perfHudHandler.removeCallbacks(ps2AutoGovRunnable)
        if (perfLogActive && perfLogLines.size >= 4) {
            finishPerfLogCapture(stoppedEarly = true)
        }
        resetAllTouchInputState()
        if (!sramSavedThisPause && rom?.system != ConsoleSystem.PS2) {
            rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        super.onPause()
    }

    override fun onDestroy() {
        perfHudHandler.removeCallbacks(ps2WatchdogRunnable)
        perfHudHandler.removeCallbacks(ps2AutoGovRunnable)
        displayManager?.unregisterDisplayListener(displayListener)
        detachPresentation()
        val terminateGameProcess = isFinishing && !isChangingConfigurations
        val exitGen = exitGeneration.get()
        super.onDestroy()
        if (terminateGameProcess) {
            exitHandler.postDelayed({
                if (exitGen == exitGeneration.get()) {
                    exitProcess(0)
                }
            }, 180L)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val activeRom = rom
        if (HardwareControllerConfig.isDedicatedPsOrModeKey(event)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !isAnyPadInEditMode()) {
                if (menuVisible) hidePauseMenu() else showPauseMenu()
            }
            return true
        }
        if (activeRom != null && HardwareControllerConfig.checkMenuChord(this, activeRom.system, event)) {
            if (!isAnyPadInEditMode()) {
                if (menuVisible) hidePauseMenu() else showPauseMenu()
            }
            return true
        }
        if (daisyMenu.isShowing && daisyMenu.handleKeyEvent(event)) {
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_MENU && !isAnyPadInEditMode()) {
                if (menuVisible) hidePauseMenu() else showPauseMenu()
                return true
            }
            if ((event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    event.keyCode == KeyEvent.KEYCODE_ENTER ||
                    event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                !menuVisible && !isAnyPadInEditMode()
            ) {
                toggleDaisyMenu()
                return true
            }
        }
        if (useExternalPad && activeRom != null && !menuVisible && !isAnyPadInEditMode()) {
            val handled = RetroHostHelper.handleHardwareKey(this, retroView, activeRom.system, event) {
                showPauseMenu()
            }
            if (handled) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val activeRom = rom
        if (useExternalPad && activeRom != null && !menuVisible && !isAnyPadInEditMode() && !daisyMenu.isShowing &&
            RetroHostHelper.handleHardwareMotion(this, retroView, activeRom.system, event, dualShockMode) {
                showPauseMenu()
            }
        ) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun syncTouchControlsVisibility() {
        val pad = activeGamepadView()
        if (isTvDevice) {
            pad.visibility = if (isAnyPadInEditMode()) View.VISIBLE else View.GONE
            classicGamepad?.hideTouchControls = false
            ps1Gamepad?.hideTouchControls = false
        } else {
            pad.visibility = View.VISIBLE
            val shouldHide = useExternalPad && hideTouchWithPad
            classicGamepad?.hideTouchControls = shouldHide
            ps1Gamepad?.hideTouchControls = shouldHide
        }
    }

    private fun toggleHideTouchWithPad() {
        hideTouchWithPad = !hideTouchWithPad
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_HIDE_TOUCH_WITH_PAD, hideTouchWithPad).apply()
        syncTouchControlsVisibility()
    }

    private fun showShaderPicker(activeRom: RomEntry) {
        val useTv = isTvDevice || tvPresentation != null
        val current = if (useTv) tvShaderPreset else shaderPreset
        RetroHostHelper.showShaderPickerDialog(
            context = this,
            title = if (useTv) "Фильтр для ТВ-экрана" else "Фильтр изображения",
            current = current,
            isTv = useTv,
            onChosen = { chosen ->
                if (useTv) {
                    tvShaderPreset = chosen
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_SHADER, chosen.id).apply()
                } else {
                    shaderPreset = chosen
                    val key = if (activeRom.system == ConsoleSystem.PS2) KEY_PS2_SHADER else KEY_SHADER
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(key, chosen.id).apply()
                }
                RetroHostHelper.applyShaderPreset(retroView, chosen, activeRom.system)
                rebuildPauseButtons(activeRom, focusTag = "shader")
            },
            onDismiss = {
                RetroHostHelper.enableImmersiveFullscreen(this)
            }
        )
    }

    private fun saveState(slot: Int) {
        val activeRom = rom ?: return
        val rv = retroView ?: return
        runCatching {
            val bytes = rv.serializeState()
            repo.getStateFile(activeRom.id, slot).writeBytes(bytes)
            if (activeRom.system != ConsoleSystem.PS2) {
                RetroHostHelper.persistSramSafe(rv, repo, activeRom.id)
            }
            Toast.makeText(this, "Сохранено в слот $slot", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Ошибка сохранения: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadState(slot: Int) {
        val activeRom = rom ?: return
        val rv = retroView ?: return
        val file = repo.getStateFile(activeRom.id, slot)
        if (!file.exists()) {
            Toast.makeText(this, "Слот $slot пуст", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val ok = rv.unserializeState(file.readBytes())
            Toast.makeText(this, if (ok) "Загружен слот $slot" else "Не удалось загрузить", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleFastForward() {
        fastForward = !fastForward
        retroView?.frameSpeed = if (fastForward) 2 else 1
    }

    private fun toggleOrientationLock() {
        lockLandscape = !lockLandscape
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_LOCK_LANDSCAPE, lockLandscape).apply()
        requestedOrientation = if (lockLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    private fun toggleSegaButtons() {
        sixButtonSega = !sixButtonSega
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SEGA_6BTN, sixButtonSega).apply()
        rom?.let { classicGamepad?.setSystem(it.system, sixButtonSega) }
        RetroHostHelper.applyControllerMode(retroView, ConsoleSystem.SEGA_MD, sixButtonSega, dualShockMode)
    }

    private fun togglePs1DualShock() {
        dualShockMode = !dualShockMode
        HardwareControllerConfig.setPs1DualShockEnabled(this, dualShockMode)
        ps1Gamepad?.analogVisible = dualShockMode
        val sys = rom?.system ?: ConsoleSystem.PS1
        val targetSys = if (sys == ConsoleSystem.PS2) ConsoleSystem.PS2 else ConsoleSystem.PS1
        RetroHostHelper.applyControllerMode(retroView, targetSys, sixButtonSega, dualShockMode)
        val label = when {
            targetSys == ConsoleSystem.PS2 && dualShockMode -> "DualShock 2 Analog ✓"
            targetSys == ConsoleSystem.PS2 -> "PS2 Digital ✓"
            dualShockMode -> "DualShock Analog ✓"
            else -> "PS1 Digital ✓"
        }
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
    }

    private fun cycleHaptics() {
        hapticsLevel = (hapticsLevel + 1) % 4
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_HAPTICS_LVL, hapticsLevel).apply()
        classicGamepad?.hapticsLevel = hapticsLevel
        ps1Gamepad?.hapticsLevel = hapticsLevel
    }

    private fun cyclePadAlpha() {
        val steps = floatArrayOf(0.25f, 0.40f, 0.55f, 0.70f, 0.85f, 1.0f)
        val curPct = (padAlpha * 100).roundToInt()
        val next = steps.firstOrNull { (it * 100).roundToInt() > curPct + 3 } ?: steps.first()
        padAlpha = next
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat(KEY_ALPHA, padAlpha).apply()
        classicGamepad?.overlayAlpha = padAlpha
        ps1Gamepad?.overlayAlpha = padAlpha
        if (::editAlphaBtn.isInitialized) {
            editAlphaBtn.text = "Прозр: ${(padAlpha * 100).roundToInt()}%"
        }
    }

}
