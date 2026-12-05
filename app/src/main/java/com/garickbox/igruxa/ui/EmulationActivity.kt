package com.garickbox.igruxa.ui

import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Bundle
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
import com.garickbox.igruxa.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView

class EmulationActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROM_ID = "extra_rom_id"
        private const val PREFS = "igruxa_prefs"
        private const val KEY_SHADER = "phone_shader_preset_v2"
        private const val KEY_TV_SHADER = "tv_shader_preset_v2"
        private const val KEY_TV_RENDER_SCALE = "tv_render_scale_v1"
        private const val KEY_SEGA_6BTN = "sega_6btn"
        private const val KEY_HAPTICS_LVL = "haptics_level"
        private const val KEY_ALPHA = "pad_alpha"
        private const val KEY_LOCK_LANDSCAPE = "lock_landscape"
        private const val KEY_USE_EXTERNAL_PAD = "use_external_pad_v1"
        private const val KEY_USE_EXTERNAL_PAD_TV = "tv_use_external_pad_v2"
        private const val KEY_HIDE_TOUCH_WITH_PAD = "hide_touch_with_pad_v1"
    }

    private lateinit var repo: RomRepository
    private var rom: RomEntry? = null
    private var retroView: GLRetroView? = null

    private lateinit var rootFrame: FrameLayout
    private lateinit var phoneLayoutShell: LinearLayout
    private lateinit var videoContainer: FrameLayout
    private lateinit var portraitPadHost: FrameLayout
    private lateinit var landscapePadHost: FrameLayout
    private lateinit var gamepadView: MultiTouchGamepadView

    private lateinit var editToolbar: LinearLayout
    private lateinit var editSelectedText: TextView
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
    private var tvShaderPreset = ShaderPreset.DEFAULT
    private var tvRenderScale = TvRenderScale.P720
    private var sixButtonSega = true
    private var hapticsLevel = 2
    private var padAlpha = 0.78f
    private var lockLandscape = true
    private var useExternalPad = false
    private var hideTouchWithPad = false
    private var fastForward = false
    private var menuVisible = false
    private var sramSavedThisPause = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshExternalDisplay()
        override fun onDisplayRemoved(displayId: Int) = refreshExternalDisplay()
        override fun onDisplayChanged(displayId: Int) = refreshExternalDisplay()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        repo = RomRepository(this)
        val romId = intent.getStringExtra(EXTRA_ROM_ID)
        rom = repo.listRoms().firstOrNull { it.id == romId }
        val activeRom = rom
        if (activeRom == null) {
            Toast.makeText(this, "ROM не найден", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        repo.markPlayed(activeRom.id)

        HardwareControllerConfig.resetActivePorts()
        isTvDevice = RetroHostHelper.isTelevisionDevice(this)

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        shaderPreset = ShaderPreset.fromId(prefs.getString(KEY_SHADER, ShaderPreset.CUT3.id), ShaderPreset.CUT3)
        tvShaderPreset = ShaderPreset.fromId(prefs.getString(KEY_TV_SHADER, ShaderPreset.DEFAULT.id), ShaderPreset.DEFAULT)
        tvRenderScale = TvRenderScale.fromId(prefs.getString(KEY_TV_RENDER_SCALE, TvRenderScale.P720.id), TvRenderScale.P720)
        sixButtonSega = prefs.getBoolean(KEY_SEGA_6BTN, true)
        hapticsLevel = prefs.getInt(KEY_HAPTICS_LVL, 2).coerceIn(0, 3)
        padAlpha = prefs.getFloat(KEY_ALPHA, 0.78f)
        lockLandscape = prefs.getBoolean(KEY_LOCK_LANDSCAPE, true)
        useExternalPad = if (isTvDevice) {
            prefs.getBoolean(KEY_USE_EXTERNAL_PAD_TV, true)
        } else {
            prefs.getBoolean(KEY_USE_EXTERNAL_PAD, false)
        }
        hideTouchWithPad = prefs.getBoolean(KEY_HIDE_TOUCH_WITH_PAD, false)

        if (!isTvDevice) {
            requestedOrientation = if (lockLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            }
        }

        RetroHostHelper.prepareCutoutFullscreen(this)

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        phoneLayoutShell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        videoContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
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

        gamepadView = MultiTouchGamepadView(this).apply {
            setSystem(activeRom.system, sixButtonSega)
            this.hapticsLevel = this@EmulationActivity.hapticsLevel
            overlayAlpha = this@EmulationActivity.padAlpha
            onBitmaskChanged = { prev, next ->
                PadButtons.dispatchDelta(prev, next) { action, keyCode ->
                    retroView?.sendKeyEvent(action, keyCode, 0)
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
        syncTouchControlsVisibility()

        val view = RetroHostHelper.createRetroView(
            context = this,
            repo = repo,
            rom = activeRom,
            shaderPreset = if (isTvDevice) tvShaderPreset else shaderPreset,
            sixButtonSega = sixButtonSega,
            scope = lifecycleScope
        )
        retroView = view
        lifecycle.addObserver(view)
        RetroHostHelper.attachSurfaceScaleListener(view) {
            if (isTvDevice || tvPresentation != null) tvRenderScale else null
        }
        // Attach GLRetroView ONCE to videoContainer; never detach/re-attach during phone rotation!
        videoContainer.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        editToolbar = buildEditToolbar()
        rootFrame.addView(
            editToolbar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = UiKit.dp(this@EmulationActivity, 10)
            }
        )

        pauseOverlay = buildPauseOverlay(activeRom)
        rootFrame.addView(
            pauseOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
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
                    gamepadView.editMode -> stopEditMode(save = true)
                    menuVisible -> hidePauseMenu()
                    else -> showPauseMenu()
                }
            }
        })
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            RetroHostHelper.enableImmersiveFullscreen(this)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        RetroHostHelper.enableImmersiveFullscreen(this)
        applyLayoutMode(newConfig.orientation)
    }

    private fun refreshExternalDisplay() {
        val dm = displayManager ?: return
        val externalDisplays = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        val ext = externalDisplays.firstOrNull()

        if (ext != null) {
            if (activeExternalDisplayId != ext.displayId) {
                activeExternalDisplayId = ext.displayId
                attachRetroViewToPresentation(ext)
                retroView?.shader = tvShaderPreset.toConfig()
                RetroHostHelper.applySurfaceResolution(retroView, tvRenderScale)
                applyLayoutMode(resources.configuration.orientation)
            }
        } else if (activeExternalDisplayId != null) {
            activeExternalDisplayId = null
            detachPresentation()
            retroView?.shader = (if (isTvDevice) tvShaderPreset else shaderPreset).toConfig()
            RetroHostHelper.applySurfaceResolution(retroView, if (isTvDevice) tvRenderScale else null)
            applyLayoutMode(resources.configuration.orientation)
        }
    }

    private fun attachRetroViewToPresentation(display: Display) {
        detachPresentation()
        val rv = retroView ?: return
        (rv.parent as? ViewGroup)?.removeView(rv)

        val presContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        presContainer.addView(
            rv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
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
            Toast.makeText(
                this,
                "ТВ-экран (${display.name}): телефон в режиме геймпада",
                Toast.LENGTH_SHORT
            ).show()
        }.onFailure {
            activeExternalDisplayId = null
            presContainer.removeView(rv)
            if (rv.parent == null) {
                videoContainer.addView(
                    rv,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER
                    )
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
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER
                    )
                )
            }
        }
        runCatching { tvPresentation?.dismiss() }
        tvPresentation = null
    }

    /**
     * Switches ONLY the lightweight Gamepad overlay container & container weights.
     * NEVER detaches or re-attaches GLRetroView so OpenGL rendering stays intact on rotation!
     */
    private fun applyLayoutMode(orientation: Int) {
        val projectingToExternalScreen = tvPresentation != null

        if (projectingToExternalScreen) {
            gamepadView.fullPadMode = true
            gamepadView.statusBanner = "ТРАНСЛЯЦИЯ НА ТВ · ТЕЛЕФОН В РОЛИ ГЕЙМПАДА"
            portraitPadHost.visibility = View.GONE
            landscapePadHost.visibility = View.VISIBLE
            moveGamepadTo(landscapePadHost)
            return
        }

        gamepadView.statusBanner = null
        val isPortrait = !isTvDevice && orientation == Configuration.ORIENTATION_PORTRAIT

        if (isPortrait) {
            gamepadView.fullPadMode = true
            (videoContainer.layoutParams as LinearLayout.LayoutParams).weight = 0.44f
            (portraitPadHost.layoutParams as LinearLayout.LayoutParams).weight = 0.56f
            portraitPadHost.visibility = View.VISIBLE
            landscapePadHost.visibility = View.GONE
            phoneLayoutShell.requestLayout()
            moveGamepadTo(portraitPadHost)
        } else {
            gamepadView.fullPadMode = false
            (videoContainer.layoutParams as LinearLayout.LayoutParams).weight = 1f
            (portraitPadHost.layoutParams as LinearLayout.LayoutParams).weight = 0f
            portraitPadHost.visibility = View.GONE
            landscapePadHost.visibility = View.VISIBLE
            phoneLayoutShell.requestLayout()
            moveGamepadTo(landscapePadHost)
        }
    }

    private fun moveGamepadTo(target: FrameLayout) {
        val parent = gamepadView.parent as? ViewGroup
        if (parent !== target) {
            parent?.removeView(gamepadView)
            target.addView(
                gamepadView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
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
            text = "Крестовина · 100%"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
            setPadding(UiKit.dp(context, 6), 0, UiKit.dp(context, 10), 0)
        }
        val shrinkBtn = UiKit.makeHardwareButton(this, "−", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener { gamepadView.adjustSelectedScale(-0.08f) }
        }
        val growBtn = UiKit.makeHardwareButton(this, "+", padH = 12, padV = 6, textSizeSp = 14f).apply {
            setOnClickListener { gamepadView.adjustSelectedScale(+0.08f) }
        }
        val resetBtn = UiKit.makeHardwareButton(
            this, "Сброс",
            fillHex = UiKit.SURFACE_KEY_ALT,
            textHex = UiKit.TEXT_MUTED,
            padH = 10, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener {
                gamepadView.resetCustomLayout()
                Toast.makeText(this@EmulationActivity, "Раскладка сброшена", Toast.LENGTH_SHORT).show()
            }
        }
        val flipBtn = UiKit.makeHardwareButton(
            this, "⇅",
            fillHex = UiKit.SURFACE_KEY_ALT,
            textHex = UiKit.AMBER,
            padH = 10, padV = 6, textSizeSp = 13f
        ).apply {
            setOnClickListener { toggleEditToolbarPosition() }
        }
        val doneBtn = UiKit.makeHardwareButton(
            this, "Готово",
            fillHex = "#133528",
            strokeHex = UiKit.EMERALD,
            textHex = "#A7F3D0",
            padH = 12, padV = 6, textSizeSp = 12f
        ).apply {
            setOnClickListener { stopEditMode(save = true) }
        }

        bar.addView(editSelectedText)
        bar.addView(shrinkBtn)
        bar.addView(growBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 6) })
        bar.addView(resetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 8) })
        bar.addView(flipBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = UiKit.dp(this@EmulationActivity, 6) })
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
            if (!isTvDevice) {
                setOnClickListener { hidePauseMenu() }
            }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(
                this@EmulationActivity,
                accentHex = if (activeRom.system == ConsoleSystem.NES) UiKit.NES_RED else UiKit.SEGA_BLUE,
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
            text = "${activeRom.system.displayName} · ПАУЗА"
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
            FrameLayout.LayoutParams(
                UiKit.dp(this, 430),
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            ).apply {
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
        gamepadView.resetInputState()
        if (!sramSavedThisPause) {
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
        if (!sramSavedThisPause) {
            rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        retroView?.onPause()
        gamepadView.visibility = View.VISIBLE
        editToolbar.visibility = View.VISIBLE
        gamepadView.enterEditMode()
        Toast.makeText(this, "Перетаскивай кнопки пальцем · Два пальца или +/− — размер", Toast.LENGTH_SHORT).show()
    }

    private fun stopEditMode(save: Boolean) {
        gamepadView.exitEditMode(save)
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

        // Resume primary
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

        // Save / Load row
        val slRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val saveBtn = UiKit.makeHardwareButton(this, "Сохранить слот 1").apply {
            tag = "save1"
            setOnClickListener {
                hidePauseMenu()
                saveState(1)
            }
        }
        val loadBtn = UiKit.makeHardwareButton(this, "Загрузить слот 1").apply {
            tag = "load1"
            setOnClickListener {
                hidePauseMenu()
                loadState(1)
            }
        }
        slRow.addView(saveBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        slRow.addView(loadBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = gap
        })
        pauseButtonsContainer.addView(slRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        if (isTvDevice) {
            // TV-optimized gamepad & remap row (no touch layout clutter)
            val tvPadRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val hwPadBtn = UiKit.makeHardwareButton(
                this,
                "Геймпад BT: ${if (useExternalPad) "Вкл" else "Выкл"}",
                fillHex = if (useExternalPad) "#133528" else UiKit.SURFACE_KEY,
                strokeHex = if (useExternalPad) UiKit.EMERALD else UiKit.BORDER_SUBTLE,
                textHex = if (useExternalPad) "#D1FAE5" else UiKit.TEXT_MAIN
            ).apply {
                tag = "hw_pad"
                setOnClickListener {
                    toggleExternalPad()
                    rebuildPauseButtons(activeRom, focusTag = "hw_pad")
                }
            }
            val remapBtn = UiKit.makeHardwareButton(
                this, "Назначить кнопки BT",
                fillHex = "#1E2536", strokeHex = UiKit.AMBER, textHex = "#FDE68A"
            ).apply {
                tag = "remap"
                setOnClickListener {
                    ControllerRemapDialog.show(this@EmulationActivity, activeRom.system) {
                        RetroHostHelper.enableImmersiveFullscreen(this@EmulationActivity)
                    }
                }
            }
            tvPadRow.addView(hwPadBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tvPadRow.addView(remapBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
                marginStart = gap
            })
            pauseButtonsContainer.addView(tvPadRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })
        } else {
            // Phone: Customize touch buttons + Optional external gamepad toggle
            val ctrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val editBtn = UiKit.makeHardwareButton(
                this, "Макет кнопок (свапом)",
                fillHex = "#1E2536", strokeHex = UiKit.AMBER, textHex = "#FDE68A"
            ).apply {
                tag = "edit"
                setOnClickListener { startEditMode() }
            }
            val hwPadBtn = UiKit.makeHardwareButton(
                this,
                "Геймпад BT: ${if (useExternalPad) "Вкл" else "Выкл"}",
                fillHex = if (useExternalPad) "#133528" else UiKit.SURFACE_KEY,
                strokeHex = if (useExternalPad) UiKit.EMERALD else UiKit.BORDER_SUBTLE,
                textHex = if (useExternalPad) "#D1FAE5" else UiKit.TEXT_MAIN
            ).apply {
                tag = "hw_pad"
                setOnClickListener {
                    toggleExternalPad()
                    rebuildPauseButtons(activeRom, focusTag = "hw_pad")
                }
            }
            ctrlRow.addView(editBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            ctrlRow.addView(hwPadBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = gap
            })
            pauseButtonsContainer.addView(ctrlRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })

            // Optional remap & screen visibility row (only shown when External Gamepad is enabled)
            if (useExternalPad) {
                val extRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val remapBtn = UiKit.makeHardwareButton(this, "Назначить кнопки BT").apply {
                    tag = "remap"
                    setOnClickListener {
                        ControllerRemapDialog.show(this@EmulationActivity, activeRom.system) {
                            RetroHostHelper.enableImmersiveFullscreen(this@EmulationActivity)
                        }
                    }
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
                extRow.addView(remapBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                extRow.addView(hideTouchBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = gap
                })
                pauseButtonsContainer.addView(extRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap })
            }

            // Vibrator row (phone only)
            val vibBtn = UiKit.makeHardwareButton(this, "Виброотклик: ${hapticsLabel(hapticsLevel)}").apply {
                tag = "haptics"
                setOnClickListener {
                    cycleHaptics()
                    rebuildPauseButtons(activeRom, focusTag = "haptics")
                }
            }
            pauseButtonsContainer.addView(vibBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })
        }

        // Shader Picker + Alpha / TV Render Scale row
        val dispRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val useTvDisp = isTvDevice || tvPresentation != null
        val activeShader = if (useTvDisp) tvShaderPreset else shaderPreset
        val shaderBtn = UiKit.makeHardwareButton(
            this, "Фильтр: ${activeShader.label.substringBefore(" (")}"
        ).apply {
            tag = "shader"
            setOnClickListener {
                showShaderPicker(activeRom)
            }
        }
        dispRow.addView(shaderBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f))
        if (useTvDisp) {
            val scaleBtn = UiKit.makeHardwareButton(
                this, "Рендер: ${tvRenderScale.shortLabel}",
                fillHex = "#133528", strokeHex = UiKit.EMERALD, textHex = "#D1FAE5"
            ).apply {
                tag = "tv_scale"
                setOnClickListener {
                    showTvScalePicker(activeRom)
                }
            }
            dispRow.addView(scaleBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginStart = gap
            })
        } else {
            val alphaBtn = UiKit.makeHardwareButton(this, "Прозрачность: ${(padAlpha * 100).toInt()}%").apply {
                tag = "alpha"
                setOnClickListener {
                    cycleAlpha()
                    rebuildPauseButtons(activeRom, focusTag = "alpha")
                }
            }
            dispRow.addView(alphaBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginStart = gap
            })
        }
        pauseButtonsContainer.addView(dispRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        // Orientation (phone only) + Speed + Sega 3/6 toggle
        val miscRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (!isTvDevice) {
            val orientBtn = UiKit.makeHardwareButton(
                this,
                if (lockLandscape) "Экран: Альбом" else "Экран: Авто"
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
        miscRow.addView(speedBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            if (!isTvDevice) marginStart = gap
        })

        if (activeRom.system == ConsoleSystem.SEGA_MD) {
            val segaBtn = UiKit.makeHardwareButton(
                this, "${if (sixButtonSega) "6 кн." else "3 кн."}"
            ).apply {
                tag = "sega_btn"
                setOnClickListener {
                    toggleSegaButtons()
                    rebuildPauseButtons(activeRom, focusTag = "sega_btn")
                }
            }
            miscRow.addView(segaBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f).apply {
                marginStart = gap
            })
        }
        pauseButtonsContainer.addView(miscRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = gap })

        // TV mode (phone only)
        if (!isTvDevice) {
            val tvBtn = UiKit.makeHardwareButton(
                this, "Отправить игру на ТВ (Wi-Fi геймпад)",
                fillHex = "#142038", strokeHex = UiKit.SEGA_BLUE, textHex = "#DBEAFE"
            ).apply {
                tag = "tv_cast"
                setOnClickListener { projectCurrentToTv(activeRom) }
            }
            pauseButtonsContainer.addView(tvBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = gap })
        }

        // Reset + Safe Exit
        val exitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val resetBtn = UiKit.makeHardwareButton(this, "Сбросить приставку").apply {
            tag = "reset"
            setOnClickListener {
                retroView?.reset()
                hidePauseMenu()
            }
        }
        val exitBtn = UiKit.makeHardwareButton(
            this, "Выйти в меню",
            fillHex = "#2E1518", strokeHex = UiKit.NES_RED, textHex = "#FECACA"
        ).apply {
            tag = "exit"
            setOnClickListener { exitGameSafely() }
        }
        exitRow.addView(resetBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        exitRow.addView(exitBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = gap
        })
        pauseButtonsContainer.addView(exitRow)

        if (focusTag != null) {
            val focusTarget = pauseButtonsContainer.findViewWithTag<View>(focusTag) ?: resumeBtn
            focusTarget.post { focusTarget.requestFocus() }
        }
    }

    private fun exitGameSafely() {
        menuVisible = false
        pauseOverlay.visibility = View.GONE
        if (!sramSavedThisPause) {
            rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        finish()
    }

    override fun onResume() {
        super.onResume()
        sramSavedThisPause = false
        RetroHostHelper.enableImmersiveFullscreen(this)
    }

    override fun onPause() {
        gamepadView.resetInputState()
        if (!sramSavedThisPause) {
            rom?.let { RetroHostHelper.persistSramSafe(retroView, repo, it.id) }
            sramSavedThisPause = true
        }
        super.onPause()
    }

    override fun onDestroy() {
        displayManager?.unregisterDisplayListener(displayListener)
        detachPresentation()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val activeRom = rom
        if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (!gamepadView.editMode) {
                if (menuVisible) hidePauseMenu() else showPauseMenu()
                return true
            }
        }
        if (useExternalPad && activeRom != null && !menuVisible && !gamepadView.editMode) {
            val handled = RetroHostHelper.handleHardwareKey(this, retroView, activeRom.system, event) {
                showPauseMenu()
            }
            if (handled) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val activeRom = rom
        if (useExternalPad && activeRom != null && !menuVisible && !gamepadView.editMode &&
            RetroHostHelper.handleHardwareMotion(this, retroView, activeRom.system, event) {
                showPauseMenu()
            }
        ) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun syncTouchControlsVisibility() {
        if (isTvDevice) {
            gamepadView.visibility = if (gamepadView.editMode) View.VISIBLE else View.GONE
            gamepadView.hideTouchControls = false
        } else {
            gamepadView.visibility = View.VISIBLE
            gamepadView.hideTouchControls = useExternalPad && hideTouchWithPad
        }
    }

    private fun toggleExternalPad() {
        useExternalPad = !useExternalPad
        val padKey = if (isTvDevice) KEY_USE_EXTERNAL_PAD_TV else KEY_USE_EXTERNAL_PAD
        if (!useExternalPad) {
            hideTouchWithPad = false
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(padKey, false)
                .putBoolean(KEY_HIDE_TOUCH_WITH_PAD, false)
                .apply()
        } else {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(padKey, true)
                .apply()
        }
        syncTouchControlsVisibility()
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
            onChosen = { chosen ->
                if (useTv) {
                    tvShaderPreset = chosen
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_SHADER, chosen.id).apply()
                } else {
                    shaderPreset = chosen
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_SHADER, chosen.id).apply()
                }
                retroView?.shader = chosen.toConfig()
                rebuildPauseButtons(activeRom, focusTag = "shader")
            },
            onDismiss = {
                RetroHostHelper.enableImmersiveFullscreen(this)
            }
        )
    }

    private fun showTvScalePicker(activeRom: RomEntry) {
        RetroHostHelper.showTvScalePickerDialog(
            context = this,
            current = tvRenderScale,
            onChosen = { chosen ->
                tvRenderScale = chosen
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TV_RENDER_SCALE, chosen.id).apply()
                RetroHostHelper.applySurfaceResolution(retroView, chosen)
                rebuildPauseButtons(activeRom, focusTag = "tv_scale")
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
            RetroHostHelper.persistSramSafe(rv, repo, activeRom.id)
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
            Toast.makeText(
                this,
                if (ok) "Загружен слот $slot" else "Не удалось загрузить",
                Toast.LENGTH_SHORT
            ).show()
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
        rom?.let { gamepadView.setSystem(it.system, sixButtonSega) }
        retroView?.setControllerType(
            0,
            if (sixButtonSega) PadButtons.RETRO_DEVICE_MDPAD_6B else PadButtons.RETRO_DEVICE_MDPAD_3B
        )
    }

    private fun cycleAlpha() {
        padAlpha = when {
            padAlpha < 0.50f -> 0.65f
            padAlpha < 0.72f -> 0.80f
            padAlpha < 0.90f -> 0.95f
            else -> 0.40f
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat(KEY_ALPHA, padAlpha).apply()
        gamepadView.overlayAlpha = padAlpha
    }

    private fun cycleHaptics() {
        hapticsLevel = (hapticsLevel + 1) % 4
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_HAPTICS_LVL, hapticsLevel).apply()
        gamepadView.hapticsLevel = hapticsLevel
    }

    private fun projectCurrentToTv(activeRom: RomEntry) {
        if (!sramSavedThisPause) {
            RetroHostHelper.persistSramSafe(retroView, repo, activeRom.id)
            sramSavedThisPause = true
        }
        startActivity(
            Intent(this, TvRemoteControllerActivity::class.java)
                .putExtra(TvRemoteControllerActivity.EXTRA_ROM_ID, activeRom.id)
        )
        finish()
    }
}
