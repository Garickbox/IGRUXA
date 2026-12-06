package com.garickbox.igruxa.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.garickbox.igruxa.core.ConsoleSystem
import kotlin.math.roundToInt

enum class AspectMode(
    val id: String,
    val label: String,
    val ratioW: Float,
    val ratioH: Float
) {
    AUTO("auto", "Авто", 4f, 3f),
    RATIO_4_3("4_3", "4:3", 4f, 3f),
    RATIO_3_4("3_4", "3:4", 3f, 4f),
    RATIO_16_9("16_9", "16:9", 16f, 9f),
    STRETCH("stretch", "Растянуть", 0f, 0f),
    FILL("fill", "Заполнить", -1f, -1f);

    fun step(delta: Int): AspectMode {
        val list = entries
        val idx = (list.indexOf(this) + delta).mod(list.size)
        return list[idx]
    }

    companion object {
        fun fromId(id: String?): AspectMode =
            entries.firstOrNull { it.id == id } ?: AUTO

        fun computeLayoutBounds(
            mode: AspectMode,
            containerW: Int,
            containerH: Int,
            nativeW: Int = 4,
            nativeH: Int = 3
        ): Pair<Int, Int> {
            if (containerW <= 0 || containerH <= 0) return containerW to containerH
            val srcAspect = if (nativeW > 0 && nativeH > 0) nativeW.toFloat() / nativeH.toFloat() else (4f / 3f)
            return when (mode) {
                STRETCH -> containerW to containerH
                FILL -> {
                    val cAspect = containerW.toFloat() / containerH.toFloat()
                    if (cAspect > srcAspect) {
                        containerW to (containerW / srcAspect).roundToInt().coerceAtLeast(containerH)
                    } else {
                        (containerH * srcAspect).roundToInt().coerceAtLeast(containerW) to containerH
                    }
                }
                AUTO -> fitInside(containerW, containerH, srcAspect)
                RATIO_4_3 -> fitInside(containerW, containerH, 4f / 3f)
                RATIO_3_4 -> fitInside(containerW, containerH, 3f / 4f)
                RATIO_16_9 -> fitInside(containerW, containerH, 16f / 9f)
            }
        }

        private fun fitInside(cw: Int, ch: Int, aspect: Float): Pair<Int, Int> {
            val cAspect = cw.toFloat() / ch.toFloat()
            return if (cAspect > aspect) {
                (ch * aspect).roundToInt().coerceAtMost(cw) to ch
            } else {
                cw to (cw / aspect).roundToInt().coerceAtMost(ch)
            }
        }
    }
}

/**
 * Floating "Ромашка" quick HUD triggered by OK (DPAD_CENTER / ENTER):
 *  - UP / DOWN: live-cycles Image Filter (ShaderPreset)
 *  - LEFT / RIGHT: live-cycles Screen Aspect (Авто, 4:3, 3:4, 16:9, Растянуть, Заполнить)
 *  - OK or BACK: closes the HUD (or tap any petal on touch screens)
 */
class DaisyQuickMenuOverlay(
    context: Context,
    private val accentHex: String = UiKit.PS_INDIGO
) : FrameLayout(context) {

    var onCycleFilter: ((delta: Int) -> Unit)? = null
    var onCycleAspect: ((delta: Int) -> Unit)? = null
    var onDismissed: (() -> Unit)? = null

    private val upPetal: TextView
    private val downPetal: TextView
    private val leftPetal: TextView
    private val rightPetal: TextView
    private val centerTitle: TextView
    private val centerFilterText: TextView
    private val centerAspectText: TextView

    init {
        setBackgroundColor(Color.parseColor("#8805070B"))
        visibility = View.GONE
        isClickable = true
        isFocusable = false
        setOnClickListener { hide() }

        val crossContainer = FrameLayout(context).apply {
            isClickable = true
            setOnClickListener { /* absorb inside taps */ }
        }

        val petalW = UiKit.dp(context, 148)
        val petalH = UiKit.dp(context, 52)
        val centerW = UiKit.dp(context, 210)
        val centerH = UiKit.dp(context, 108)
        val totalW = UiKit.dp(context, 540)
        val totalH = UiKit.dp(context, 270)

        upPetal = UiKit.makeHardwareButton(
            context, "▲  Фильтр",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.AMBER, textHex = "#FDE68A",
            textSizeSp = 13f, radiusDp = 12, padH = 12, padV = 10
        ).apply {
            isFocusable = false
            setOnClickListener { onCycleFilter?.invoke(-1) }
        }
        downPetal = UiKit.makeHardwareButton(
            context, "▼  Фильтр",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.AMBER, textHex = "#FDE68A",
            textSizeSp = 13f, radiusDp = 12, padH = 12, padV = 10
        ).apply {
            isFocusable = false
            setOnClickListener { onCycleFilter?.invoke(+1) }
        }
        leftPetal = UiKit.makeHardwareButton(
            context, "◀  Формат",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
            textSizeSp = 13f, radiusDp = 12, padH = 12, padV = 10
        ).apply {
            isFocusable = false
            setOnClickListener { onCycleAspect?.invoke(-1) }
        }
        rightPetal = UiKit.makeHardwareButton(
            context, "Формат  ▶",
            fillHex = UiKit.SURFACE_KEY, strokeHex = UiKit.EMERALD, textHex = "#D1FAE5",
            textSizeSp = 13f, radiusDp = 12, padH = 12, padV = 10
        ).apply {
            isFocusable = false
            setOnClickListener { onCycleAspect?.invoke(+1) }
        }

        val centerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = UiKit.makeCardDrawable(
                context,
                accentHex = accentHex,
                fillHex = "#F2111622",
                strokeHex = accentHex,
                radiusDp = 14
            )
            setPadding(UiKit.dp(context, 14), UiKit.dp(context, 10), UiKit.dp(context, 14), UiKit.dp(context, 10))
            setOnClickListener { hide() }
        }

        centerTitle = TextView(context).apply {
            text = "РОМАШКА ЭКРАНА"
            textSize = 10f
            letterSpacing = 0.08f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            gravity = Gravity.CENTER
        }
        centerFilterText = TextView(context).apply {
            text = "Фильтр: xBR 2×"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDE68A"))
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 2))
        }
        centerAspectText = TextView(context).apply {
            text = "Экран: Авто"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#A7F3D0"))
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(0, 0, 0, UiKit.dp(context, 4))
        }
        val hintText = TextView(context).apply {
            text = "OK / Назад — закрыть"
            textSize = 10f
            setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
            gravity = Gravity.CENTER
        }

        centerCard.addView(centerTitle)
        centerCard.addView(centerFilterText)
        centerCard.addView(centerAspectText)
        centerCard.addView(hintText)

        crossContainer.addView(upPetal, LayoutParams(petalW, petalH, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        crossContainer.addView(downPetal, LayoutParams(petalW, petalH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        crossContainer.addView(leftPetal, LayoutParams(petalW, petalH, Gravity.START or Gravity.CENTER_VERTICAL))
        crossContainer.addView(rightPetal, LayoutParams(petalW, petalH, Gravity.END or Gravity.CENTER_VERTICAL))
        crossContainer.addView(centerCard, LayoutParams(centerW, centerH, Gravity.CENTER))

        addView(crossContainer, LayoutParams(totalW, totalH, Gravity.CENTER))
    }

    val isShowing: Boolean
        get() = visibility == View.VISIBLE

    fun show(filterLabel: String, aspectLabel: String) {
        updateState(filterLabel, aspectLabel)
        visibility = View.VISIBLE
    }

    fun updateState(filterLabel: String, aspectLabel: String) {
        centerFilterText.text = "Фильтр: $filterLabel"
        centerAspectText.text = "Экран: $aspectLabel"
    }

    fun hide() {
        if (visibility != View.VISIBLE) return
        visibility = View.GONE
        onDismissed?.invoke()
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!isShowing) return false
        if (event.action != KeyEvent.ACTION_DOWN) {
            return event.keyCode in setOf(
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK
            )
        }
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                onCycleFilter?.invoke(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                onCycleFilter?.invoke(+1)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                onCycleAspect?.invoke(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                onCycleAspect?.invoke(+1)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK -> {
                hide()
                true
            }
            else -> false
        }
    }

    companion object {
        fun shortFilterName(preset: ShaderPreset, system: ConsoleSystem): String {
            return if (system == ConsoleSystem.PS1) {
                when (preset) {
                    ShaderPreset.XBR2, ShaderPreset.XBR3 -> "2× NEON + Чёткий"
                    ShaderPreset.CUT3 -> "2× NEON + CUT3"
                    ShaderPreset.CRT -> "Кинескоп CRT"
                    ShaderPreset.SHARP -> "PS1 1× Sharp"
                    ShaderPreset.DEFAULT -> "Мягкий 2×"
                }
            } else {
                preset.label.substringBefore(" (")
            }
        }
    }
}
