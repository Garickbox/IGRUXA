package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class RetroQuickMenu(
    context: Context,
    private val title: String,
    private val showPs1CoreSwitch: Boolean,
    private val showPs1AutoTune: Boolean = false,
    private val onAction: (Action) -> Unit,
) : FrameLayout(context) {

    enum class Action {
        SAVE, LOAD, SHADER, ASPECT, PRESET, TURBO, MUTE,
        EDIT_LAYOUT, AUTO_HIDE_PAD, SWAP_PLAYERS, TV_STREAM,
        CORE_SWITCH, AUTO_TUNE, RESUME, EXIT
    }

    private data class Item(val action: Action, val icon: String, val label: String)

    private val buttons = mutableListOf<TextView>()
    private var selectedIndex = 0
    private var shaderLabel = "Sharp"
    private var aspectLabel = "Растянуть"
    private var presetLabel = "Баланс"
    private var turboOn = false
    private var muted = false
    private var coreLabel = "PCSX-ReARMed"
    private var autoTuneLabel = "Авто"
    private var autoHideOn = true
    private var playersLabel = "Авто (И1 / И2)"
    private var tvActive = false
    private var tvLabel = "На ТВ"
    private val grid: GridLayout
    private val cols = 4

    init {
        setBackgroundColor(Color.argb(190, 2, 6, 23))
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        setOnClickListener { hide() }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 16, 22, 16)
            background = GradientDrawable().apply {
                setColor(Color.argb(246, 15, 23, 42))
                cornerRadius = 28f
                setStroke(3, Color.argb(160, 56, 189, 248))
            }
            isClickable = true
        }

        card.addView(TextView(context).apply {
            text = "✿ $title"
            textSize = 14f
            setTextColor(Color.parseColor("#E0F2FE"))
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, 0, 0, 10)
        })

        grid = GridLayout(context).apply {
            columnCount = cols
            useDefaultMargins = false
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(grid)
        }
        card.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(card, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            setMargins(24, 16, 24, 16)
        })
        rebuildItems()
    }

    fun updateState(
        shader: String,
        aspect: String,
        preset: String,
        turbo: Boolean,
        muted: Boolean,
        core: String,
        autoHide: Boolean = autoHideOn,
        players: String = playersLabel,
        tvStreaming: Boolean = tvActive,
        tvStatus: String = tvLabel,
        autoTune: String = autoTuneLabel,
    ) {
        shaderLabel = shader
        aspectLabel = aspect
        presetLabel = preset
        turboOn = turbo
        this.muted = muted
        coreLabel = core
        autoHideOn = autoHide
        playersLabel = players
        tvActive = tvStreaming
        tvLabel = tvStatus
        autoTuneLabel = autoTune
        rebuildItems()
    }

    fun show() {
        visibility = View.VISIBLE
        selectedIndex = 0
        highlightSelection()
        requestFocus()
    }

    fun hide() { visibility = View.GONE }
    fun toggle() { if (visibility == View.VISIBLE) hide() else show() }

    fun handlePadKey(keyCode: Int): Boolean {
        if (visibility != View.VISIBLE) return false
        val total = buttons.size
        if (total == 0) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> selectedIndex = (selectedIndex + 1) % total
            KeyEvent.KEYCODE_DPAD_LEFT -> selectedIndex = (selectedIndex - 1 + total) % total
            KeyEvent.KEYCODE_DPAD_DOWN -> selectedIndex = (selectedIndex + cols).coerceAtMost(total - 1)
            KeyEvent.KEYCODE_DPAD_UP -> selectedIndex = (selectedIndex - cols).coerceAtLeast(0)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                buttons[selectedIndex].performClick(); return true
            }
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> { hide(); return true }
            else -> return false
        }
        highlightSelection()
        return true
    }

    private fun rebuildItems() {
        val items = buildList {
            add(Item(Action.SAVE, "💾", "Сохранить"))
            add(Item(Action.LOAD, "📂", "Загрузить"))
            add(Item(Action.PRESET, "⚡", presetLabel))
            add(Item(Action.SHADER, "🎨", shaderLabel))
            add(Item(Action.ASPECT, "📐", aspectLabel))
            add(Item(Action.TURBO, "⏩", if (turboOn) "Турбо 2×" else "Турбо"))
            add(Item(Action.MUTE, if (muted) "🔇" else "🔊", if (muted) "Звук ВЫКЛ" else "Звук ВКЛ"))
            add(Item(Action.TV_STREAM, "📺", if (tvActive) "ТВ ВКЛ\n$tvLabel" else "На ТВ"))
            add(Item(Action.EDIT_LAYOUT, "🎛", "Макет"))
            add(Item(Action.AUTO_HIDE_PAD, "👻", if (autoHideOn) "Автоскрытие" else "Тач всегда"))
            add(Item(Action.SWAP_PLAYERS, "🎮", playersLabel))
            if (showPs1CoreSwitch) add(Item(Action.CORE_SWITCH, "⚙", coreLabel))
            if (showPs1AutoTune) add(Item(Action.AUTO_TUNE, "🤖", autoTuneLabel))
            add(Item(Action.RESUME, "▶", "Играть"))
            add(Item(Action.EXIT, "■", "На главную"))
        }
        grid.removeAllViews()
        buttons.clear()
        val dm = context.resources.displayMetrics
        val cellW = (dm.widthPixels / 5.4f).toInt().coerceIn(150, 225)
        val cellH = (dm.heightPixels / 5.2f).toInt().coerceIn(82, 118)
        items.forEach { item ->
            val tv = TextView(context).apply {
                text = "${item.icon}\n${item.label}"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(10, 8, 10, 8)
                width = cellW
                minHeight = cellH
                maxLines = 3
                setOnClickListener {
                    val keepOpen = item.action in setOf(
                        Action.SHADER, Action.ASPECT, Action.PRESET,
                        Action.TURBO, Action.MUTE, Action.AUTO_HIDE_PAD,
                        Action.SWAP_PLAYERS,
                    )
                    if (!keepOpen) hide()
                    onAction(item.action)
                }
            }
            grid.addView(tv, GridLayout.LayoutParams().apply { setMargins(6, 6, 6, 6) })
            buttons += tv
        }
        if (selectedIndex >= buttons.size) selectedIndex = 0
        highlightSelection()
    }

    private fun highlightSelection() {
        buttons.forEachIndexed { i, tv ->
            val active = i == selectedIndex
            tv.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#0284C7") else Color.parseColor("#1E293B"))
                cornerRadius = 16f
                setStroke(if (active) 3 else 1, if (active) Color.parseColor("#BAE6FD") else Color.parseColor("#475569"))
            }
        }
    }
}
