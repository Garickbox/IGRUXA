package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

// igruxa_ui_v12: maxHeight cap, cutout WindowInsets, scroll preservation, D-Pad auto-scroll,
// dark gamepad-navigable in-place option picker, visible autoTune status badge.
class RetroQuickMenu(
    context: Context,
    private val title: String,
    private val showPs1CoreSwitch: Boolean,
    private val showPs1AutoTune: Boolean = false,
    private val onAction: (Action) -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
    private val onDropdownSelected: (key: String, value: String?) -> Unit = { _, _ -> },
    private val optionsProvider: (key: String) -> Pair<String?, List<Pair<String?, String>>> = { null to emptyList() },
) : FrameLayout(context) {

    enum class Action {
        SAVE, LOAD, SHADER, ASPECT, PRESET, TURBO, MUTE,
        EDIT_LAYOUT, AUTO_HIDE_PAD, SWAP_PLAYERS, TV_STREAM,
        CORE_SWITCH, AUTO_TUNE, RESUME, EXIT
    }

    private data class Cell(
        val label: String,
        val pinned: Boolean = false,
        val accent: Boolean = false,
        val onClick: (View) -> Unit,
    )

    private val buttons = mutableListOf<TextView>()
    private var selectedIndex = 0
    private var dockBottom = false
    private var fpsBadgeText = ""

    private var shaderLabel = "Sharp"
    private var aspectLabel = "Растянуть"
    private var presetLabel = "Баланс"
    private var turboOn = false
    private var muted = false
    private var coreLabel = "PCSX-ReARMed"
    private var isSwanActive = false
    private var autoTuneLabel = "Авто"
    private var autoModeLabel = "Авто · Баланс"
    private var autoHideOn = true
    private var playersLabel = "Авто (И1 / И2)"
    private var tvActive = false
    private var tvLabel = "На ТВ"
    private var resLabel = "Авто"
    private var filterLabel = "Авто"
    private var pgxpLabel = "Авто"
    private var msaaLabel = "Авто"
    private var trueColorLabel = "Авто"
    private var chromaLabel = "Авто"
    private var wideLabel = "Авто"
    private var cropLabel = "Авто"
    private var pcsxEnhLabel = "Авто"
    private var pcsxSkipLabel = "Авто"
    private var pcsxDitherLabel = "Авто"
    private var pcsxClockLabel = "Авто"
    private var pinSet: Set<String> = emptySet()
    private var lockedOn: Boolean = false
    private var showAdvanced: Boolean = false

    private val card: LinearLayout
    private val headerTitle: TextView
    private val anchorBtn: TextView
    private val scroll: ScrollView
    private val body: LinearLayout

    // Dark in-place option picker (replaces system PopupMenu)
    private val pickerScrim: FrameLayout
    private val pickerTitle: TextView
    private val pickerList: LinearLayout
    private val pickerScroll: ScrollView
    private val pickerButtons = mutableListOf<TextView>()
    private var pickerKey: String? = null
    private var pickerItems: List<Pair<String?, String>> = emptyList()
    private var pickerIndex = 0

    init {
        setBackgroundColor(Color.TRANSPARENT)
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        setOnClickListener {
            if (pickerScrim.visibility == View.VISIBLE) closePicker() else hide()
        }

        ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(
                bars.left.coerceAtLeast(dp(10)),
                bars.top.coerceAtLeast(dp(8)),
                bars.right.coerceAtLeast(dp(10)),
                bars.bottom.coerceAtLeast(dp(8)),
            )
            insets
        }

        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(214, 10, 16, 30))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1).coerceAtLeast(2), Color.argb(180, 56, 189, 248))
            }
            isClickable = true
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        headerTitle = TextView(context).apply {
            text = "✿ $title"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E0F2FE"))
            maxLines = 1
        }
        anchorBtn = makeMiniBtn("⬓ Низ") {
            dockBottom = !dockBottom
            updateCardPosition()
        }
        val playBtn = makeMiniBtn("▶ Играть", accent = true) { hide() }
        header.addView(headerTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(anchorBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        header.addView(playBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(header)

        body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(body)
        }
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        addView(card, buildCardParams())

        // In-place dark dropdown overlay
        pickerScrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(135, 2, 6, 23))
            visibility = View.GONE
            isClickable = true
            setOnClickListener { closePicker() }
        }
        val pickerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(248, 15, 23, 42))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1).coerceAtLeast(2), Color.parseColor("#38BDF8"))
            }
            isClickable = true
        }
        val pickerHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        pickerTitle = TextView(context).apply {
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#7DD3FC"))
            maxLines = 1
        }
        val closePickerBtn = makeMiniBtn("✕") { closePicker() }
        pickerHeader.addView(pickerTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pickerHeader.addView(closePickerBtn)
        pickerCard.addView(pickerHeader)

        pickerList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        pickerScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(pickerList)
        }
        pickerCard.addView(pickerScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val dm = context.resources.displayMetrics
        val pickerW = (dm.widthPixels * 0.68f).toInt().coerceIn(dp(250), dp(420))
        val pickerMaxH = (dm.heightPixels * 0.72f).toInt().coerceAtLeast(dp(180))
        pickerScrim.addView(pickerCard, LayoutParams(pickerW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        pickerCard.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.height > pickerMaxH) {
                val lp = v.layoutParams
                lp.height = pickerMaxH
                v.layoutParams = lp
            }
        }
        addView(pickerScrim, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        rebuildItems()
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    private fun buildCardParams(): LayoutParams {
        val dm = context.resources.displayMetrics
        val maxW = (dm.widthPixels * if (dockBottom) 0.90f else 0.74f).toInt().coerceIn(dp(290), dp(580))
        val maxH = (dm.heightPixels * if (dockBottom) 0.58f else 0.80f).toInt().coerceAtLeast(dp(200))
        return LayoutParams(
            maxW,
            maxH,
            if (dockBottom) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.CENTER,
        )
    }

    private fun updateCardPosition() {
        anchorBtn.text = if (dockBottom) "▣ Центр" else "⬓ Низ"
        card.layoutParams = buildCardParams()
        card.requestLayout()
    }

    private fun makeMiniBtn(label: String, accent: Boolean = false, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (accent) Color.parseColor("#082F49") else Color.parseColor("#E2E8F0"))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                setColor(if (accent) Color.parseColor("#38BDF8") else Color.argb(190, 30, 41, 59))
                cornerRadius = dp(9).toFloat()
                if (!accent) setStroke(1, Color.argb(150, 100, 116, 139))
            }
            setOnClickListener { onClick() }
        }

    fun updateFps(fps: Float) {
        fpsBadgeText = if (fps > 0.5f) " · ${fps.toInt()} FPS" else ""
        headerTitle.text = "✿ $title$fpsBadgeText"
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
        isSwan: Boolean = isSwanActive,
        autoMode: String = autoModeLabel,
        res: String = resLabel,
        filter: String = filterLabel,
        pgxp: String = pgxpLabel,
        msaa: String = msaaLabel,
        trueColor: String = trueColorLabel,
        chroma: String = chromaLabel,
        wide: String = wideLabel,
        crop: String = cropLabel,
        pcsxEnh: String = pcsxEnhLabel,
        pcsxSkip: String = pcsxSkipLabel,
        pcsxDither: String = pcsxDitherLabel,
        pcsxClock: String = pcsxClockLabel,
        pins: Set<String> = pinSet,
        locked: Boolean = lockedOn,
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
        isSwanActive = isSwan
        autoModeLabel = autoMode
        resLabel = res
        filterLabel = filter
        pgxpLabel = pgxp
        msaaLabel = msaa
        trueColorLabel = trueColor
        chromaLabel = chroma
        wideLabel = wide
        cropLabel = crop
        pcsxEnhLabel = pcsxEnh
        pcsxSkipLabel = pcsxSkip
        pcsxDitherLabel = pcsxDither
        pcsxClockLabel = pcsxClock
        pinSet = pins
        lockedOn = locked
        headerTitle.text = "✿ $title$fpsBadgeText"
        rebuildItems()
    }

    fun show() {
        if (visibility == View.VISIBLE) return
        closePicker()
        visibility = View.VISIBLE
        selectedIndex = 0
        highlightSelection()
        scrollToSelected()
        requestFocus()
        onVisibilityChanged(true)
    }

    fun hide() {
        if (visibility != View.VISIBLE) return
        closePicker()
        visibility = View.GONE
        onVisibilityChanged(false)
    }

    fun toggle() { if (visibility == View.VISIBLE) hide() else show() }

    fun handlePadKey(keyCode: Int): Boolean {
        if (visibility != View.VISIBLE) return false
        if (pickerScrim.visibility == View.VISIBLE) {
            val total = pickerButtons.size
            if (total == 0) return false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> pickerIndex = (pickerIndex + 1) % total
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> pickerIndex = (pickerIndex - 1 + total) % total
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    pickerButtons[pickerIndex].performClick(); return true
                }
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    closePicker(); return true
                }
                else -> return false
            }
            highlightPicker()
            scrollPickerToSelected()
            return true
        }
        val total = buttons.size
        if (total == 0) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> selectedIndex = (selectedIndex + 1) % total
            KeyEvent.KEYCODE_DPAD_LEFT -> selectedIndex = (selectedIndex - 1 + total) % total
            KeyEvent.KEYCODE_DPAD_DOWN -> selectedIndex = (selectedIndex + 2).coerceAtMost(total - 1)
            KeyEvent.KEYCODE_DPAD_UP -> selectedIndex = (selectedIndex - 2).coerceAtLeast(0)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                buttons[selectedIndex].performClick(); return true
            }
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { hide(); return true }
            else -> return false
        }
        highlightSelection()
        scrollToSelected()
        return true
    }

    private fun openDropdown(anchor: View, key: String, titleText: String) {
        val (current, items) = optionsProvider(key)
        if (items.isEmpty()) return
        pickerKey = key
        pickerItems = items
        pickerTitle.text = titleText
        pickerList.removeAllViews()
        pickerButtons.clear()
        pickerIndex = items.indexOfFirst { it.first == current }.coerceAtLeast(0)

        items.forEachIndexed { idx, (value, text) ->
            val checked = value == current
            val tv = TextView(context).apply {
                this.text = if (checked) "✓  $text" else "    $text"
                textSize = 12f
                setTextColor(Color.WHITE)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                maxLines = 1
                setOnClickListener {
                    val pickedKey = pickerKey ?: return@setOnClickListener
                    closePicker()
                    onDropdownSelected(pickedKey, value)
                }
            }
            pickerList.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
                bottomMargin = dp(2)
            })
            pickerButtons += tv
        }
        pickerScrim.visibility = View.VISIBLE
        highlightPicker()
        scrollPickerToSelected()
    }

    private fun closePicker() {
        pickerScrim.visibility = View.GONE
        pickerKey = null
        pickerItems = emptyList()
        pickerButtons.clear()
    }

    private fun highlightPicker() {
        pickerButtons.forEachIndexed { i, tv ->
            val active = i == pickerIndex
            val isChecked = tv.text.startsWith("✓")
            val bg = when {
                active -> Color.argb(245, 2, 132, 199)
                isChecked -> Color.argb(200, 14, 116, 144)
                else -> Color.argb(180, 30, 41, 59)
            }
            val stroke = if (active) Color.parseColor("#BAE6FD") else Color.argb(100, 71, 85, 105)
            tv.background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dp(9).toFloat()
                setStroke(if (active) 2 else 1, stroke)
            }
        }
    }

    private fun scrollPickerToSelected() {
        val target = pickerButtons.getOrNull(pickerIndex) ?: return
        pickerScroll.post {
            val top = target.top
            val bot = target.bottom
            val cur = pickerScroll.scrollY
            val vis = pickerScroll.height
            if (vis <= 0) return@post
            if (top < cur) pickerScroll.smoothScrollTo(0, top)
            else if (bot > cur + vis) pickerScroll.smoothScrollTo(0, bot - vis)
        }
    }

    private fun scrollToSelected() {
        val target = buttons.getOrNull(selectedIndex) ?: return
        val row = target.parent as? View ?: target
        scroll.post {
            val top = row.top
            val bot = row.bottom
            val cur = scroll.scrollY
            val vis = scroll.height
            if (vis <= 0) return@post
            if (top < cur) scroll.smoothScrollTo(0, top)
            else if (bot > cur + vis) scroll.smoothScrollTo(0, bot - vis)
        }
    }

    private fun addSectionLabel(text: String) {
        body.addView(TextView(context).apply {
            this.text = text
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#7DD3FC"))
            setPadding(dp(4), dp(6), dp(4), dp(2))
        })
    }

    private fun addRow(pair: List<Cell>) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }
        pair.forEachIndexed { idx, cell ->
            val tv = TextView(context).apply {
                text = cell.label
                textSize = 11f
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(Color.WHITE)
                setPadding(dp(9), dp(7), dp(9), dp(7))
                minHeight = dp(36)
                maxLines = 2
                tag = cell
                setOnClickListener { cell.onClick(this) }
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = dp(3)
                bottomMargin = dp(3)
                marginStart = if (idx == 0) 0 else dp(3)
                marginEnd = if (idx == 0 && pair.size > 1) dp(3) else 0
            }
            row.addView(tv, lp)
            buttons += tv
        }
        if (pair.size == 1) {
            row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(3) })
        }
        body.addView(row)
    }

    private fun ddCell(title: String, value: String, key: String): Cell =
        Cell(
            label = "$title: $value ▾",
            pinned = key in pinSet,
            onClick = { v -> openDropdown(v, key, title) },
        )

    private fun rebuildItems() {
        val savedScrollY = scroll.scrollY
        body.removeAllViews()
        buttons.clear()

        val visual = mutableListOf<Cell>()
        if (showPs1AutoTune) {
            visual += Cell("Автотюн: $autoModeLabel ▾", accent = true) { v -> openDropdown(v, "autoMode", "Режим автотюна") }
            visual += Cell(
                label = if (lockedOn) "🔒 Заморожено" else "🔓 Заморозить",
                accent = lockedOn,
                onClick = { onDropdownSelected("toggleLock", null) },
            )
            visual += ddCell("Экран", aspectLabel, "aspect")
            if (isSwanActive) {
                visual += ddCell("Разреш.", resLabel, Ps1AutoTune.PIN_RES_SCALE)
            } else {
                visual += ddCell("Разреш.", pcsxEnhLabel, Ps1AutoTune.PIN_PCSX_ENH)
            }
            visual += ddCell("Шейдер", shaderLabel, Ps1AutoTune.PIN_SHADER)
            if (showPs1CoreSwitch) {
                visual += Cell("Движок: $coreLabel ▾") { v -> openDropdown(v, "core", "Движок PS1") }
            }
            visual += Cell(if (showAdvanced) "⚙ Меньше ▴" else "⚙ Ещё (профи) ▾") {
                showAdvanced = !showAdvanced
                rebuildItems()
            }
            if (showAdvanced) {
                if (isSwanActive) {
                    visual += ddCell("Фильтр", filterLabel, Ps1AutoTune.PIN_TEX_FILTER)
                    visual += ddCell("PGXP", pgxpLabel, Ps1AutoTune.PIN_PGXP)
                    visual += ddCell("MSAA", msaaLabel, Ps1AutoTune.PIN_MSAA)
                    visual += ddCell("Цвет", trueColorLabel, Ps1AutoTune.PIN_TRUE_COLOR)
                    visual += ddCell("Chroma", chromaLabel, Ps1AutoTune.PIN_CHROMA)
                    visual += ddCell("16:9 Hack", wideLabel, Ps1AutoTune.PIN_WIDESCREEN)
                    visual += ddCell("Края", cropLabel, Ps1AutoTune.PIN_CROP_MODE)
                } else {
                    visual += ddCell("Skip", pcsxSkipLabel, Ps1AutoTune.PIN_PCSX_SKIP)
                    visual += ddCell("Dither", pcsxDitherLabel, Ps1AutoTune.PIN_PCSX_DITHER)
                    visual += ddCell("Clock", pcsxClockLabel, Ps1AutoTune.PIN_PCSX_CLOCK)
                }
            }
            addSectionLabel("КАРТИНКА · $autoTuneLabel")
        } else {
            visual += ddCell("Экран", aspectLabel, "aspect")
            visual += ddCell("Шейдер", shaderLabel, "shader")
            visual += ddCell("Режим", presetLabel, "preset")
            addSectionLabel("КАРТИНКА")
        }
        visual.chunked(2).forEach { addRow(it) }

        addSectionLabel("УПРАВЛЕНИЕ И ТВ")
        val actions = buildList {
            add(Cell("💾 Сохранить") { hide(); onAction(Action.SAVE) })
            add(Cell("📂 Загрузить") { hide(); onAction(Action.LOAD) })
            add(Cell(if (tvActive) "📺 ТВ ВКЛ ($tvLabel)" else "📺 На ТВ (QR)", accent = tvActive) { hide(); onAction(Action.TV_STREAM) })
            add(Cell("🎛 Макет тача") { hide(); onAction(Action.EDIT_LAYOUT) })
            add(Cell(if (turboOn) "⏩ Турбо 2×" else "⏩ Турбо") { onAction(Action.TURBO) })
            add(Cell(if (muted) "🔇 Звук ВЫКЛ" else "🔊 Звук ВКЛ") { onAction(Action.MUTE) })
            add(Cell(if (autoHideOn) "👻 Автоскрытие" else "👻 Тач всегда") { onAction(Action.AUTO_HIDE_PAD) })
            add(Cell("🎮 $playersLabel") { onAction(Action.SWAP_PLAYERS) })
            if (showPs1AutoTune && (pinSet.isNotEmpty() || lockedOn)) {
                add(Cell("↺ Сброс в Авто") { onDropdownSelected("resetPins", null) })
            }
            add(Cell("■ На главную") { hide(); onAction(Action.EXIT) })
        }
        actions.chunked(2).forEach { addRow(it) }

        if (selectedIndex >= buttons.size) selectedIndex = 0
        highlightSelection()
        if (savedScrollY > 0) {
            scroll.post { scroll.scrollTo(0, savedScrollY) }
        }
    }

    private fun highlightSelection() {
        buttons.forEachIndexed { i, tv ->
            val cell = tv.tag as? Cell
            val active = i == selectedIndex
            val bgColor = when {
                active -> Color.argb(235, 2, 132, 199)
                cell?.accent == true -> Color.argb(200, 14, 116, 144)
                cell?.pinned == true -> Color.argb(205, 88, 28, 135)
                else -> Color.argb(185, 22, 33, 52)
            }
            val strokeColor = when {
                active -> Color.parseColor("#BAE6FD")
                cell?.pinned == true -> Color.parseColor("#C084FC")
                else -> Color.argb(140, 71, 85, 105)
            }
            tv.background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(9).toFloat()
                setStroke(if (active) 2 else 1, strokeColor)
            }
        }
    }
}
