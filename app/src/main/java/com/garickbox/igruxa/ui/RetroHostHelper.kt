package com.garickbox.igruxa.ui

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

enum class ShaderPreset(
    val id: String,
    val label: String,
    val description: String
) {
    SHARP(
        id = "sharp",
        label = "Чёткий пиксель (Sharp)",
        description = "Резкие пиксели 1:1 — идеально для экрана телефона"
    ),
    CUT3(
        id = "cut3",
        label = "HD Апскейл Ultra (CUT3 · Телефон)",
        description = "Максимум качества: сглаживает «лесенку» пикселей без мыла (тяжёлый для ТВ)"
    ),
    CUT3_TV(
        id = "cut3_tv",
        label = "HD Апскейл Lite (CUT3-TV · для ТВ)",
        description = "Облегчённый CUT3 (без динамик-бленда и короче поиск граней) — лучше в 720p/540p"
    ),
    CUT2(
        id = "cut2",
        label = "HD Апскейл (CUT2)",
        description = "Двухпроходный апскейл 60 FPS — средний по нагрузке на GPU"
    ),
    CUT_TV(
        id = "cut_tv",
        label = "Апскейл Быстрый (CUT-TV · для ТВ)",
        description = "Быстрый однопроходный апскейл без тяжёлых вычислений — 60 FPS даже на слабом ТВ"
    ),
    CUT1(
        id = "cut1",
        label = "Апскейл Базовый (CUT1)",
        description = "Классический 1-проходный CUT с динамическим сглаживанием"
    ),
    CRT(
        id = "crt",
        label = "Кинескоп 90-х (CRT)",
        description = "Тёплые сканлайны старого телевизора — отлично скрывает крупные пиксели на ТВ"
    ),
    LCD(
        id = "lcd",
        label = "Экран консоли (LCD)",
        description = "Тонкая пиксельная сетка в стиле портативных консолей"
    ),
    DEFAULT(
        id = "default",
        label = "Мягкое сглаживание",
        description = "Классическая линейная фильтрация изображения (почти 0% нагрузки на GPU)"
    );

    fun toConfig(): ShaderConfig = when (this) {
        SHARP -> ShaderConfig.Sharp
        CUT3 -> ShaderConfig.CUT3()
        CUT3_TV -> ShaderConfig.CUT3(
            useDynamicBlend = false,
            staticSharpness = 0.72f,
            edgeUseFastLuma = true,
            softEdgesSharpening = false,
            hardEdgesSearchMaxDistance = 2
        )
        CUT2 -> ShaderConfig.CUT2()
        CUT_TV -> ShaderConfig.CUT(
            useDynamicBlend = false,
            staticSharpness = 0.80f,
            edgeUseFastLuma = true,
            edgeMinValue = 0.04f,
            edgeMinContrast = 1.85f
        )
        CUT1 -> ShaderConfig.CUT()
        CRT -> ShaderConfig.CRT
        LCD -> ShaderConfig.LCD
        DEFAULT -> ShaderConfig.Default
    }

    companion object {
        fun fromId(id: String?, fallback: ShaderPreset = SHARP): ShaderPreset =
            entries.firstOrNull { it.id == id } ?: fallback
    }
}

enum class TvRenderScale(
    val id: String,
    val maxHeight: Int,
    val shortLabel: String,
    val label: String,
    val description: String
) {
    P720(
        id = "720p",
        maxHeight = 720,
        shortLabel = "720p (Турбо)",
        label = "720p · Турбо-режим для ТВ (рекомендуется)",
        description = "Шейдер рисуется в 1280×720, ТВ сам тянет на 1080p/4K — видеочип разгружен в 2–9 раз"
    ),
    P540(
        id = "540p",
        maxHeight = 540,
        shortLabel = "540p (Макс. FPS)",
        label = "540p · Максимум FPS (тянет CUT3-TV на ТВ)",
        description = "Буфер ~960×540 (всё ещё в 2.4× чётче 224p игры) — минимум нагрузки на слабый GPU"
    ),
    NATIVE(
        id = "native",
        maxHeight = 0,
        shortLabel = "Авто (1080p/4K)",
        label = "Полное разрешение ТВ (1080p / 4K)",
        description = "Без уменьшения буфера — чёткая сетка CRT/LCD, но тяжёлые шейдеры будут тормозить"
    );

    companion object {
        fun fromId(id: String?, fallback: TvRenderScale = P720): TvRenderScale =
            entries.firstOrNull { it.id == id } ?: fallback
    }
}

object RetroHostHelper {

    fun isTelevisionDevice(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION) return true
        return !context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    fun createRetroView(
        context: Context,
        repo: RomRepository,
        rom: RomEntry,
        shaderPreset: ShaderPreset,
        sixButtonSega: Boolean,
        scope: CoroutineScope
    ): GLRetroView {
        val sramFile = repo.getSramFile(rom.id)
        val savedSram = if (sramFile.exists()) runCatching { sramFile.readBytes() }.getOrNull() else null

        val variables = when (rom.system) {
            ConsoleSystem.NES -> arrayOf(
                Variable("fceumm_nospritelimit", "enabled"),
                Variable("fceumm_overclocking", "disabled")
            )
            ConsoleSystem.SEGA_MD -> arrayOf(
                Variable("genesis_plus_gx_pad_type", if (sixButtonSega) "6button" else "3button")
            )
        }

        val data = GLRetroViewData(context).apply {
            coreFilePath = rom.system.coreSoName
            gameFilePath = rom.filePath
            systemDirectory = repo.getSystemDirectory().absolutePath
            savesDirectory = repo.getSavesDirectory().absolutePath
            saveRAMState = savedSram
            shader = shaderPreset.toConfig()
            this.variables = variables
            preferLowLatencyAudio = true
            rumbleEventsEnabled = false
        }

        val retroView = GLRetroView(context, data)
        scope.launch {
            retroView.getGLRetroEvents().collectLatest { evt ->
                if (evt is GLRetroView.GLRetroEvents.SurfaceCreated && rom.system == ConsoleSystem.SEGA_MD) {
                    runCatching {
                        retroView.setControllerType(
                            0,
                            if (sixButtonSega) PadButtons.RETRO_DEVICE_MDPAD_6B else PadButtons.RETRO_DEVICE_MDPAD_3B
                        )
                    }
                }
            }
        }
        return retroView
    }

    private val appliedSurfaceSizes = java.util.WeakHashMap<GLRetroView, Pair<Int, Int>>()

    fun attachSurfaceScaleListener(
        retroView: GLRetroView,
        scaleProvider: () -> TvRenderScale?
    ) {
        retroView.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            if (right - left > 0 && bottom - top > 0) {
                applySurfaceResolution(retroView, scaleProvider())
            }
        }
        retroView.post {
            applySurfaceResolution(retroView, scaleProvider())
        }
    }

    fun applySurfaceResolution(retroView: GLRetroView?, scale: TvRenderScale?) {
        val rv = retroView ?: return
        val vw = rv.width
        val vh = rv.height
        if (vw <= 0 || vh <= 0) {
            rv.post { applySurfaceResolution(rv, scale) }
            return
        }
        if (scale == null || scale.maxHeight <= 0 || vh <= scale.maxHeight) {
            if (appliedSurfaceSizes[rv] != (0 to 0)) {
                appliedSurfaceSizes[rv] = 0 to 0
                runCatching { rv.holder.setSizeFromLayout() }
            }
            return
        }
        val targetH = (scale.maxHeight / 2) * 2
        val rawW = kotlin.math.round(vw.toFloat() * targetH / vh.toFloat()).toInt().coerceAtLeast(320)
        val targetW = (rawW / 2) * 2
        if (appliedSurfaceSizes[rv] != (targetW to targetH)) {
            appliedSurfaceSizes[rv] = targetW to targetH
            runCatching { rv.holder.setFixedSize(targetW, targetH) }
        }
    }

    /**
     * MUST only be called BEFORE super.onPause() / before GL thread stops or core is destroyed.
     */
    fun persistSramSafe(retroView: GLRetroView?, repo: RomRepository, romId: String) {
        val rv = retroView ?: return
        if (!rv.isAttachedToWindow) return
        runCatching {
            val bytes = rv.serializeSRAM()
            if (bytes.isNotEmpty()) {
                repo.getSramFile(romId).writeBytes(bytes)
            }
        }
    }

    fun prepareCutoutFullscreen(activity: Activity) {
        val win = activity.window ?: return
        runCatching {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            win.statusBarColor = Color.TRANSPARENT
            win.navigationBarColor = Color.TRANSPARENT
            win.setBackgroundDrawable(ColorDrawable(Color.BLACK))
            WindowCompat.setDecorFitsSystemWindows(win, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                win.attributes = win.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
        }
    }

    fun enableImmersiveFullscreen(activity: Activity) {
        val win = activity.window ?: return
        prepareCutoutFullscreen(activity)
        val decor = win.decorView
        val hideAction = {
            runCatching {
                val controller = WindowCompat.getInsetsController(win, decor)
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        decor.post { hideAction() }
        decor.postDelayed({ hideAction() }, 180L)
    }

    private val triggerL2Pressed = BooleanArray(2)
    private val triggerR2Pressed = BooleanArray(2)

    fun handleHardwareKey(
        context: Context,
        retroView: GLRetroView?,
        system: ConsoleSystem,
        event: KeyEvent,
        onPauseCombo: (() -> Unit)? = null
    ): Boolean {
        if (retroView == null) return false
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false

        val isRealPad = HardwareControllerConfig.isRealControllerDevice(event.device) ||
            KeyEvent.isGamepadButton(event.keyCode)
        if (!isRealPad) return false

        val actionTarget = HardwareControllerConfig.resolveKey(
            context = context,
            system = system,
            physicalKeyCode = event.keyCode,
            scanCode = event.scanCode
        ) ?: return false

        if (actionTarget == HardwareControllerConfig.KEY_MENU_ACTION) {
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                onPauseCombo?.invoke()
            }
            return true
        }

        val port = HardwareControllerConfig.resolvePlayerPort(event.device)
        retroView.sendKeyEvent(action, actionTarget, port)
        return true
    }

    fun handleHardwareMotion(
        context: Context,
        retroView: GLRetroView?,
        system: ConsoleSystem,
        event: MotionEvent,
        onPauseCombo: (() -> Unit)? = null
    ): Boolean {
        if (retroView == null) return false
        if (!HardwareControllerConfig.isRealControllerDevice(event.device)) return false
        if ((event.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK &&
            (event.source and InputDevice.SOURCE_DPAD) != InputDevice.SOURCE_DPAD
        ) {
            return false
        }
        val port = HardwareControllerConfig.resolvePlayerPort(event.device)
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val stickX = event.getAxisValue(MotionEvent.AXIS_X)
        val stickY = event.getAxisValue(MotionEvent.AXIS_Y)

        val fx = when {
            abs(hatX) > 0.35f -> hatX
            abs(stickX) > 0.35f -> stickX
            else -> 0f
        }
        val fy = when {
            abs(hatY) > 0.35f -> hatY
            abs(stickY) > 0.35f -> stickY
            else -> 0f
        }
        val finalX = when {
            fx < -0.35f -> -1f
            fx > 0.35f -> 1f
            else -> 0f
        }
        val finalY = when {
            fy < -0.35f -> -1f
            fy > 0.35f -> 1f
            else -> 0f
        }
        retroView.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, finalX, finalY, port)

        // DualSense L2 / R2 analog triggers on Android TV
        val l2Val = maxOf(
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_BRAKE)
        )
        val r2Val = maxOf(
            event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_GAS)
        )
        syncAnalogTrigger(context, retroView, system, port, triggerL2Pressed, l2Val > 0.45f, KeyEvent.KEYCODE_BUTTON_L2, onPauseCombo)
        syncAnalogTrigger(context, retroView, system, port, triggerR2Pressed, r2Val > 0.45f, KeyEvent.KEYCODE_BUTTON_R2, onPauseCombo)

        return finalX != 0f || finalY != 0f || l2Val > 0.45f || r2Val > 0.45f
    }

    private fun syncAnalogTrigger(
        context: Context,
        retroView: GLRetroView,
        system: ConsoleSystem,
        port: Int,
        stateArr: BooleanArray,
        nowPressed: Boolean,
        androidKeyCode: Int,
        onPauseCombo: (() -> Unit)?
    ) {
        if (port !in 0..1) return
        val wasPressed = stateArr[port]
        if (nowPressed == wasPressed) return
        stateArr[port] = nowPressed
        val resolved = HardwareControllerConfig.resolveKey(context, system, androidKeyCode, 0) ?: return
        if (resolved == HardwareControllerConfig.KEY_MENU_ACTION) {
            if (nowPressed) onPauseCombo?.invoke()
            return
        }
        retroView.sendKeyEvent(if (nowPressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, resolved, port)
    }

    data class DarkMenuOption(
        val label: String,
        val subtitle: String? = null,
        val accentHex: String? = null,
        val selected: Boolean = false,
        val onClick: () -> Unit
    )

    fun showDarkActionDialog(
        context: Context,
        title: String,
        subtitle: String? = null,
        accentHex: String = UiKit.SEGA_BLUE,
        options: List<DarkMenuOption>,
        initialFocusIndex: Int = 0,
        onDismiss: (() -> Unit)? = null
    ) {
        val dialog = android.app.Dialog(context)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val container = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(
                context,
                accentHex = accentHex,
                fillHex = UiKit.SURFACE_PANEL,
                strokeHex = UiKit.BORDER_ACTIVE,
                radiusDp = 10
            )
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 14), UiKit.dp(context, 16), UiKit.dp(context, 14))
        }

        container.addView(android.widget.TextView(context).apply {
            text = title
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        })

        if (!subtitle.isNullOrBlank()) {
            container.addView(android.widget.TextView(context).apply {
                text = subtitle
                textSize = 11f
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                setPadding(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 8))
            })
        } else {
            container.addView(android.view.View(context), android.widget.LinearLayout.LayoutParams(1, UiKit.dp(context, 8)))
        }

        val listCol = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        val scroll = android.widget.ScrollView(context).apply {
            isFocusable = false
            descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(listCol)
        }
        container.addView(
            scroll,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val gap = UiKit.dp(context, 6)
        var targetFocusView: android.view.View? = null

        options.forEachIndexed { idx, opt ->
            val row = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                val fill = when {
                    opt.selected -> "#133528"
                    opt.accentHex == UiKit.NES_RED -> "#2E1518"
                    opt.accentHex == UiKit.AMBER -> "#241D10"
                    else -> UiKit.SURFACE_KEY
                }
                val stroke = when {
                    opt.selected -> UiKit.EMERALD
                    opt.accentHex != null -> opt.accentHex
                    else -> UiKit.BORDER_SUBTLE
                }
                background = UiKit.makeKeyDrawable(context, fillHex = fill, strokeHex = stroke, radiusDp = 7)
                setPadding(UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 12), UiKit.dp(context, 10))
                setOnClickListener {
                    dialog.dismiss()
                    opt.onClick()
                }
            }
            row.addView(android.widget.TextView(context).apply {
                text = if (opt.selected) "✓ ${opt.label}" else opt.label
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor(if (opt.selected) "#D1FAE5" else UiKit.TEXT_MAIN))
            })
            if (!opt.subtitle.isNullOrBlank()) {
                row.addView(android.widget.TextView(context).apply {
                    text = opt.subtitle
                    textSize = 11f
                    setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                    setPadding(0, UiKit.dp(context, 2), 0, 0)
                })
            }
            if (idx == initialFocusIndex) {
                targetFocusView = row
            }
            listCol.addView(
                row,
                android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            )
        }

        val closeBtn = UiKit.makeHardwareButton(
            context, "Закрыть",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED, textSizeSp = 12f
        ).apply {
            setOnClickListener { dialog.dismiss() }
        }
        container.addView(
            closeBtn,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(context, 6) }
        )

        dialog.setContentView(container)
        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.88f).toInt().coerceAtMost(UiKit.dp(context, 500))
        val h = (dm.heightPixels * 0.84f).toInt().coerceAtMost(UiKit.dp(context, 560))
        dialog.window?.setLayout(w, h)
        dialog.setOnDismissListener { onDismiss?.invoke() }
        dialog.show()
        targetFocusView?.let { v -> v.post { v.requestFocus() } }
    }

    fun showShaderPickerDialog(
        context: Context,
        title: String,
        current: ShaderPreset,
        onChosen: (ShaderPreset) -> Unit,
        onDismiss: (() -> Unit)? = null
    ) {
        val all = ShaderPreset.entries
        val currentIdx = all.indexOf(current).coerceAtLeast(0)
        val opts = all.map { preset ->
            DarkMenuOption(
                label = preset.label,
                subtitle = preset.description,
                selected = preset == current,
                onClick = { onChosen(preset) }
            )
        }
        showDarkActionDialog(
            context = context,
            title = title,
            subtitle = "Для ТВ лучше всего: CUT-TV или CUT3-TV + рендер 720p/540p · Для телефона — CUT3",
            accentHex = UiKit.AMBER,
            options = opts,
            initialFocusIndex = currentIdx,
            onDismiss = onDismiss
        )
    }

    fun showTvScalePickerDialog(
        context: Context,
        current: TvRenderScale,
        onChosen: (TvRenderScale) -> Unit,
        onDismiss: (() -> Unit)? = null
    ) {
        val all = TvRenderScale.entries
        val currentIdx = all.indexOf(current).coerceAtLeast(0)
        val opts = all.map { scale ->
            DarkMenuOption(
                label = scale.label,
                subtitle = scale.description,
                selected = scale == current,
                onClick = { onChosen(scale) }
            )
        }
        showDarkActionDialog(
            context = context,
            title = "Разрешение рендера на ТВ",
            subtitle = "Уменьшение буфера до 720p/540p резко снижает нагрузку на видеочип ТВ почти без потери чёткости",
            accentHex = UiKit.EMERALD,
            options = opts,
            initialFocusIndex = currentIdx,
            onDismiss = onDismiss
        )
    }
}
