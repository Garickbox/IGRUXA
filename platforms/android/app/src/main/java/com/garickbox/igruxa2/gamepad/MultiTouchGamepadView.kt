package com.garickbox.igruxa2.gamepad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.PadButtons
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

class MultiTouchGamepadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class ControllerMode {
        
        NES,
        SEGA_3BTN,
        SEGA_6BTN,
        SNES,
        GBA,
        N64,
        NDS,
        PSP,
        ARCADE,
        PS2
    
    }

    private data class ControlOverride(
        var nx: Float,
        var ny: Float,
        var scale: Float
    )

    private data class ButtonZone(
        val id: String,
        val label: String,
        val bits: Int,
        val defaultNx: Float,
        val defaultNy: Float,
        val baseRadius: Float,
        val scale: Float,
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val hitRadius: Float,
        val ringHex: Int,
        val centerHex: Int,
        val edgeHex: Int,
        val glowHex: Int,
        val isPill: Boolean = false,
        val pillWidth: Float = 0f,
        val pillHeight: Float = 0f,
        val idleShader: Shader? = null,
        val pressedShader: Shader? = null
    )

    companion object {
        private const val LAYOUT_PREFS = "igruxa_pad_layout_v2"
        private const val DPAD_ID = "DPAD"
    }

    var onBitmaskChanged: ((prevMask: Int, newMask: Int) -> Unit)? = null
    var onMenuRequested: (() -> Unit)? = null
    var onEditRequested: (() -> Unit)? = null
    var onHiddenScreenTapped: (() -> Unit)? = null
    var onEditSelectionChanged: ((label: String, scale: Float) -> Unit)? = null

    var controllerMode: ControllerMode = ControllerMode.NES
        set(value) {
            if (field != value) {
                field = value
                rebuildLayout()
                invalidate()
            }
        }

    var fullPadMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var overlayAlpha: Float = 0.78f
        set(value) {
            field = value.coerceIn(0.25f, 1.0f)
            invalidate()
        }

    /** 0 = Выкл, 1 = Слабая, 2 = Средняя, 3 = Сильная */
    var hapticsLevel: Int = 2
        set(value) {
            field = value.coerceIn(0, 3)
        }

    var hapticsEnabled: Boolean
        get() = hapticsLevel > 0
        set(value) {
            hapticsLevel = if (value) (if (hapticsLevel == 0) 2 else hapticsLevel) else 0
        }

    var editMode: Boolean = false
        private set

    /** When true (physical PS5/Bluetooth controller connected), keeps only the subtle ПАУЗА pill */
    // igruxa_ui_v12: allow host Activity to own the single cutout-safe menu pill.
    var showMenuPill: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var hideTouchControls: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                resetInputState()
                invalidate()
            }
        }

    var statusBanner: String? = null
        set(value) {
            field = value
            invalidate()
        }

    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    private val activePointers = SparseArray<PointF>()
    private val overrides = mutableMapOf<String, ControlOverride>()
    private var dpadCenter = PointF()
    private var dpadBaseRadius = 0f
    private var dpadScale = 1.0f
    private var dpadRadius = 0f
    private var dpadWellShader: Shader? = null
    private var dpadCrossShader: Shader? = null

    private val buttons = mutableListOf<ButtonZone>()
    private var currentMask: Int = 0
    private var menuLatch = false
    private var editLatch = false

    // Edit mode tracking
    private var selectedControlId: String = DPAD_ID
    private var draggingControlId: String? = null
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    private var pinchStartDist = 0f
    private var pinchStartScale = 1f

    // Reusable Paints (zero per-frame allocations)
    private val bgShellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bezelWellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dpadRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dpadCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dpadCrossEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dpadDimplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dpadArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dpadActiveLedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val btnWellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val btnDomePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val btnRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val btnSpecPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textAlign = Paint.Align.CENTER
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 148, 163, 184)
        strokeWidth = 1.5f
    }
    private val editRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.STROKE
        strokeWidth = 4f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private val crossPath = Path()
    private val arrowPath = Path()
    private val pillRect = RectF()

    fun setSystem(system: ConsoleSystem, sixButtonSega: Boolean = true) {
        controllerMode = when (system) {
            ConsoleSystem.NES -> ControllerMode.NES
            ConsoleSystem.SEGA_MD -> if (sixButtonSega) ControllerMode.SEGA_6BTN else ControllerMode.SEGA_3BTN
            ConsoleSystem.PS1 -> ControllerMode.SEGA_6BTN
            ConsoleSystem.SNES -> ControllerMode.SNES
            ConsoleSystem.GBA -> ControllerMode.GBA
            ConsoleSystem.N64 -> ControllerMode.N64
            ConsoleSystem.NDS -> ControllerMode.NDS
            ConsoleSystem.PSP -> ControllerMode.PSP
            ConsoleSystem.ARCADE -> ControllerMode.ARCADE
            ConsoleSystem.PS2 -> ControllerMode.PS2
        }
    }

    fun getCurrentMask(): Int = currentMask

    fun resetInputState() {
        activePointers.clear()
        val prev = currentMask
        currentMask = 0
        menuLatch = false
        editLatch = false
        if (prev != 0) {
            onBitmaskChanged?.invoke(prev, 0)
        }
        invalidate()
    }

    fun enterEditMode() {
        resetInputState()
        editMode = true
        selectedControlId = DPAD_ID
        draggingControlId = null
        notifySelection()
        invalidate()
    }

    fun exitEditMode(save: Boolean) {
        if (!editMode) return
        editMode = false
        draggingControlId = null
        if (save) {
            saveOverridesToPrefs()
        } else {
            loadOverridesFromPrefs()
            rebuildLayout()
        }
        invalidate()
    }

    fun adjustSelectedScale(delta: Float) {
        val current = overrides[selectedControlId] ?: createDefaultOverride(selectedControlId) ?: return
        current.scale = (current.scale + delta).coerceIn(0.65f, 1.55f)
        overrides[selectedControlId] = current
        rebuildLayout(skipPrefLoad = true)
        saveOverridesToPrefs()
        notifySelection()
        invalidate()
    }

    fun resetCustomLayout() {
        overrides.clear()
        clearPrefsForCurrentMode()
        rebuildLayout(skipPrefLoad = true)
        notifySelection()
        invalidate()
    }

    private fun layoutPrefsKeyPrefix(): String {
        val orient = if (height > width * 0.92f) "port" else "land"
        return "${controllerMode.name}_$orient"
    }

    private fun loadOverridesFromPrefs() {
        overrides.clear()
        if (width <= 0 || height <= 0) return
        val prefs = context.getSharedPreferences(LAYOUT_PREFS, Context.MODE_PRIVATE)
        val prefix = layoutPrefsKeyPrefix()
        for ((k, v) in prefs.all) {
            if (!k.startsWith("${prefix}_") || v !is String) continue
            val id = k.removePrefix("${prefix}_")
            val parts = v.split(',')
            if (parts.size == 3) {
                val nx = parts[0].toFloatOrNull()
                val ny = parts[1].toFloatOrNull()
                val sc = parts[2].toFloatOrNull()
                if (nx != null && ny != null && sc != null) {
                    overrides[id] = ControlOverride(
                        nx = nx.coerceIn(0.05f, 0.95f),
                        ny = ny.coerceIn(0.05f, 0.95f),
                        scale = sc.coerceIn(0.65f, 1.55f)
                    )
                }
            }
        }
    }

    private fun saveOverridesToPrefs() {
        if (width <= 0 || height <= 0) return
        val prefs = context.getSharedPreferences(LAYOUT_PREFS, Context.MODE_PRIVATE)
        val prefix = layoutPrefsKeyPrefix()
        val editor = prefs.edit()
        for ((id, ov) in overrides) {
            editor.putString("${prefix}_$id", "${ov.nx},${ov.ny},${ov.scale}")
        }
        editor.apply()
    }

    private fun clearPrefsForCurrentMode() {
        if (width <= 0 || height <= 0) return
        val prefs = context.getSharedPreferences(LAYOUT_PREFS, Context.MODE_PRIVATE)
        val prefix = layoutPrefsKeyPrefix()
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("${prefix}_") }.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun notifySelection() {
        val label = when (selectedControlId) {
            DPAD_ID -> "Крестовина"
            else -> buttons.firstOrNull { it.id == selectedControlId }?.label ?: selectedControlId
        }
        val sc = overrides[selectedControlId]?.scale
            ?: if (selectedControlId == DPAD_ID) dpadScale
            else buttons.firstOrNull { it.id == selectedControlId }?.scale ?: 1.0f
        onEditSelectionChanged?.invoke(label, sc)
    }

    private fun createDefaultOverride(id: String): ControlOverride? {
        if (width <= 0 || height <= 0) return null
        if (id == DPAD_ID) {
            return ControlOverride(dpadCenter.x / width.toFloat(), dpadCenter.y / height.toFloat(), dpadScale)
        }
        val btn = buttons.firstOrNull { it.id == id } ?: return null
        return ControlOverride(btn.defaultNx, btn.defaultNy, btn.scale)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
    }

    private fun rebuildLayout(skipPrefLoad: Boolean = false) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (!skipPrefLoad) {
            loadOverridesFromPrefs()
        }

        buttons.clear()
        val isPortrait = h > w * 0.92f
        val baseUnit = min(w, h)

        dpadBaseRadius = if (isPortrait) {
            min(w * 0.19f, h * 0.24f)
        } else {
            min(h * 0.21f, w * 0.132f)
        }

        val padBottomMargin = if (isPortrait) h * 0.14f else h * 0.11f
        val defaultDpadCx = if (isPortrait) dpadBaseRadius * 1.32f else dpadBaseRadius * 1.48f
        val defaultDpadCy = h - dpadBaseRadius - padBottomMargin

        val dpadOv = overrides[DPAD_ID]
        dpadScale = dpadOv?.scale ?: 1.0f
        dpadRadius = dpadBaseRadius * dpadScale
        val dpadCx = if (dpadOv != null) dpadOv.nx * w else defaultDpadCx
        val dpadCy = if (dpadOv != null) dpadOv.ny * h else defaultDpadCy
        dpadCenter.set(dpadCx, dpadCy)

        dpadWellShader = RadialGradient(
            dpadCx, dpadCy, dpadRadius * 1.18f,
            intArrayOf(Color.parseColor("#0A0D13"), Color.parseColor("#131823"), Color.parseColor("#232B3D")),
            floatArrayOf(0f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        dpadCrossShader = LinearGradient(
            dpadCx - dpadRadius, dpadCy - dpadRadius,
            dpadCx + dpadRadius, dpadCy + dpadRadius,
            Color.parseColor("#2E3647"),
            Color.parseColor("#161B24"),
            Shader.TileMode.CLAMP
        )

        val actionR = dpadBaseRadius * 0.39f
        val clusterRight = w - dpadBaseRadius * 0.50f
        val clusterBottom = h - padBottomMargin

        when (controllerMode) {
            ControllerMode.NES -> {
                val bCx = clusterRight - actionR * 3.15f
                val bCy = clusterBottom - actionR * 1.15f
                val aCx = clusterRight - actionR * 0.95f
                val aCy = clusterBottom - actionR * 1.65f
                val comboCx = (bCx + aCx) * 0.5f
                val comboCy = (bCy + aCy) * 0.5f - actionR * 1.62f

                addHardwareCircleButton(
                    id = "B", label = "B", bits = PadButtons.BIT_PRIMARY_B,
                    defCx = bCx, defCy = bCy, baseR = actionR,
                    ringHex = Color.parseColor("#475569"),
                    centerHex = Color.parseColor("#991B1B"),
                    edgeHex = Color.parseColor("#DC2626"),
                    glowHex = Color.parseColor("#FF5545")
                )
                addHardwareCircleButton(
                    id = "A", label = "A", bits = PadButtons.BIT_PRIMARY_A,
                    defCx = aCx, defCy = aCy, baseR = actionR,
                    ringHex = Color.parseColor("#475569"),
                    centerHex = Color.parseColor("#991B1B"),
                    edgeHex = Color.parseColor("#DC2626"),
                    glowHex = Color.parseColor("#FF5545")
                )
                addHardwareCircleButton(
                    id = "AB", label = "A+B", bits = PadButtons.BIT_PRIMARY_A or PadButtons.BIT_PRIMARY_B,
                    defCx = comboCx, defCy = comboCy, baseR = actionR * 0.76f,
                    ringHex = Color.parseColor("#78350F"),
                    centerHex = Color.parseColor("#7C2D12"),
                    edgeHex = Color.parseColor("#C2410C"),
                    glowHex = Color.parseColor("#F59E0B")
                )
                val turboR = actionR * 0.62f
                addHardwareCircleButton(
                    id = "TB", label = "TB", bits = PadButtons.BIT_EXTRA_1,
                    defCx = bCx - actionR * 0.35f, defCy = bCy - actionR * 2.55f, baseR = turboR,
                    ringHex = Color.parseColor("#334155"),
                    centerHex = Color.parseColor("#181E2A"),
                    edgeHex = Color.parseColor("#2A3346"),
                    glowHex = Color.parseColor("#F59E0B")
                )
                addHardwareCircleButton(
                    id = "TA", label = "TA", bits = PadButtons.BIT_EXTRA_3,
                    defCx = aCx + actionR * 0.15f, defCy = aCy - actionR * 2.55f, baseR = turboR,
                    ringHex = Color.parseColor("#334155"),
                    centerHex = Color.parseColor("#181E2A"),
                    edgeHex = Color.parseColor("#2A3346"),
                    glowHex = Color.parseColor("#F59E0B")
                )
            }

            ControllerMode.SEGA_3BTN, ControllerMode.SEGA_6BTN,
            ControllerMode.SNES, ControllerMode.GBA, ControllerMode.N64,
            ControllerMode.NDS, ControllerMode.PSP, ControllerMode.ARCADE,
            ControllerMode.PS2 -> {
                val segaR = actionR * 0.89f
                val aCx = clusterRight - segaR * 4.35f
                val aCy = clusterBottom - segaR * 1.05f
                val bCx = clusterRight - segaR * 2.60f
                val bCy = clusterBottom - segaR * 1.65f
                val cCx = clusterRight - segaR * 0.85f
                val cCy = clusterBottom - segaR * 2.15f

                addHardwareCircleButton(
                    id = "SA", label = "A", bits = PadButtons.BIT_EXTRA_1,
                    defCx = aCx, defCy = aCy, baseR = segaR,
                    ringHex = Color.parseColor("#2563EB"),
                    centerHex = Color.parseColor("#111622"),
                    edgeHex = Color.parseColor("#222C3F"),
                    glowHex = Color.parseColor("#38BDF8")
                )
                addHardwareCircleButton(
                    id = "SB", label = "B", bits = PadButtons.BIT_PRIMARY_B,
                    defCx = bCx, defCy = bCy, baseR = segaR,
                    ringHex = Color.parseColor("#2563EB"),
                    centerHex = Color.parseColor("#111622"),
                    edgeHex = Color.parseColor("#222C3F"),
                    glowHex = Color.parseColor("#38BDF8")
                )
                addHardwareCircleButton(
                    id = "SC", label = "C", bits = PadButtons.BIT_PRIMARY_A,
                    defCx = cCx, defCy = cCy, baseR = segaR,
                    ringHex = Color.parseColor("#2563EB"),
                    centerHex = Color.parseColor("#111622"),
                    edgeHex = Color.parseColor("#222C3F"),
                    glowHex = Color.parseColor("#38BDF8")
                )

                if (controllerMode == ControllerMode.SEGA_6BTN) {
                    val topR = segaR * 0.78f
                    val offsetY = segaR * 2.15f
                    addHardwareCircleButton(
                        id = "SX", label = "X", bits = PadButtons.BIT_EXTRA_2,
                        defCx = aCx - segaR * 0.15f, defCy = aCy - offsetY, baseR = topR,
                        ringHex = Color.parseColor("#475569"),
                        centerHex = Color.parseColor("#0D111A"),
                        edgeHex = Color.parseColor("#1C2333"),
                        glowHex = Color.parseColor("#60A5FA")
                    )
                    addHardwareCircleButton(
                        id = "SY", label = "Y", bits = PadButtons.BIT_EXTRA_3,
                        defCx = bCx - segaR * 0.10f, defCy = bCy - offsetY, baseR = topR,
                        ringHex = Color.parseColor("#475569"),
                        centerHex = Color.parseColor("#0D111A"),
                        edgeHex = Color.parseColor("#1C2333"),
                        glowHex = Color.parseColor("#60A5FA")
                    )
                    addHardwareCircleButton(
                        id = "SZ", label = "Z", bits = PadButtons.BIT_EXTRA_4,
                        defCx = cCx - segaR * 0.05f, defCy = cCy - offsetY, baseR = topR,
                        ringHex = Color.parseColor("#475569"),
                        centerHex = Color.parseColor("#0D111A"),
                        edgeHex = Color.parseColor("#1C2333"),
                        glowHex = Color.parseColor("#60A5FA")
                    )
                }
            }
        }

        // Rubberized hardware capsules: SELECT/MODE, ПАУЗА, МАКЕТ, START
        val pillW = min(w * 0.110f, baseUnit * 0.175f)
        val pillH = min(h * 0.074f, baseUnit * 0.090f).coerceAtLeast(34f)
        val topRowY = pillH * 1.15f
        val step = pillW * 1.18f

        addHardwarePillButton(
            id = "SELECT",
            label = if (controllerMode == ControllerMode.NES) "SELECT" else "MODE",
            bits = PadButtons.BIT_SELECT,
            defCx = w * 0.5f - step * 1.5f,
            defCy = topRowY,
            pillW = pillW,
            pillH = pillH,
            accentHex = Color.parseColor("#94A3B8")
        )
        addHardwarePillButton(
            id = "MENU",
            label = "ПАУЗА",
            bits = PadButtons.BIT_MENU,
            defCx = w * 0.5f - step * 0.5f,
            defCy = topRowY,
            pillW = pillW * 0.94f,
            pillH = pillH,
            accentHex = Color.parseColor("#F59E0B")
        )
        addHardwarePillButton(
            id = "EDIT",
            label = "МАКЕТ",
            bits = PadButtons.BIT_EDIT,
            defCx = w * 0.5f + step * 0.5f,
            defCy = topRowY,
            pillW = pillW * 0.94f,
            pillH = pillH,
            accentHex = Color.parseColor("#38BDF8")
        )
        addHardwarePillButton(
            id = "START",
            label = "START",
            bits = PadButtons.BIT_START,
            defCx = w * 0.5f + step * 1.5f,
            defCy = topRowY,
            pillW = pillW,
            pillH = pillH,
            accentHex = Color.parseColor("#10B981")
        )
    }

    private fun addHardwareCircleButton(
        id: String,
        label: String,
        bits: Int,
        defCx: Float,
        defCy: Float,
        baseR: Float,
        ringHex: Int,
        centerHex: Int,
        edgeHex: Int,
        glowHex: Int
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val defNx = defCx / w
        val defNy = defCy / h
        val ov = overrides[id]
        val sc = ov?.scale ?: 1.0f
        val cx = if (ov != null) ov.nx * w else defCx
        val cy = if (ov != null) ov.ny * h else defCy
        val r = (baseR * sc).coerceAtLeast(18f)

        val idleShader = RadialGradient(
            cx - r * 0.14f, cy - r * 0.14f, r * 1.05f,
            intArrayOf(centerHex, edgeHex),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        val pressedShader = RadialGradient(
            cx, cy, r,
            intArrayOf(glowHex, edgeHex),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        buttons += ButtonZone(
            id = id,
            label = label,
            bits = bits,
            defaultNx = defNx,
            defaultNy = defNy,
            baseRadius = baseR,
            scale = sc,
            cx = cx,
            cy = cy,
            radius = r,
            hitRadius = r * 1.24f,
            ringHex = ringHex,
            centerHex = centerHex,
            edgeHex = edgeHex,
            glowHex = glowHex,
            isPill = false,
            idleShader = idleShader,
            pressedShader = pressedShader
        )
    }

    private fun addHardwarePillButton(
        id: String,
        label: String,
        bits: Int,
        defCx: Float,
        defCy: Float,
        pillW: Float,
        pillH: Float,
        accentHex: Int
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val defNx = defCx / w
        val defNy = defCy / h
        val ov = overrides[id]
        val sc = ov?.scale ?: 1.0f
        val cx = if (ov != null) ov.nx * w else defCx
        val cy = if (ov != null) ov.ny * h else defCy
        val pw = pillW * sc
        val ph = pillH * sc

        buttons += ButtonZone(
            id = id,
            label = label,
            bits = bits,
            defaultNx = defNx,
            defaultNy = defNy,
            baseRadius = ph * 0.5f,
            scale = sc,
            cx = cx,
            cy = cy,
            radius = ph * 0.5f,
            hitRadius = ph * 0.9f,
            ringHex = Color.parseColor("#333C50"),
            centerHex = Color.parseColor("#181D29"),
            edgeHex = Color.parseColor("#10141C"),
            glowHex = accentHex,
            isPill = true,
            pillWidth = pw,
            pillHeight = ph
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editMode) {
            return handleEditTouch(event)
        }

        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex

        when (actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val pointerId = event.getPointerId(actionIndex)
                activePointers.put(
                    pointerId,
                    PointF(event.getX(actionIndex), event.getY(actionIndex))
                )
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pointerId = event.getPointerId(i)
                    val pt = activePointers.get(pointerId)
                    if (pt != null) {
                        pt.set(event.getX(i), event.getY(i))
                    } else {
                        activePointers.put(pointerId, PointF(event.getX(i), event.getY(i)))
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pointerId = event.getPointerId(actionIndex)
                activePointers.remove(pointerId)
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                activePointers.clear()
            }
        }

        recomputeBitmask()
        invalidate()
        return true
    }

    private fun handleEditTouch(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val y = event.y
                val hitId = findControlAt(x, y)
                if (hitId != null) {
                    selectedControlId = hitId
                    draggingControlId = hitId
                    val pos = getControlCenter(hitId)
                    dragOffsetX = pos.x - x
                    dragOffsetY = pos.y - y
                    triggerHapticClick(strong = false)
                    notifySelection()
                    invalidate()
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    pinchStartDist = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0)).coerceAtLeast(20f)
                    val ov = overrides[selectedControlId] ?: createDefaultOverride(selectedControlId)
                    pinchStartScale = ov?.scale ?: 1f
                    draggingControlId = null
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && pinchStartDist > 0f) {
                    val dist = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))
                    val ratio = dist / pinchStartDist
                    val ov = overrides[selectedControlId] ?: createDefaultOverride(selectedControlId)
                    if (ov != null) {
                        ov.scale = (pinchStartScale * ratio).coerceIn(0.65f, 1.55f)
                        overrides[selectedControlId] = ov
                        rebuildLayout(skipPrefLoad = true)
                        notifySelection()
                        invalidate()
                    }
                } else {
                    val dragId = draggingControlId
                    if (dragId != null) {
                        val nx = ((event.x + dragOffsetX) / w).coerceIn(0.05f, 0.95f)
                        val ny = ((event.y + dragOffsetY) / h).coerceIn(0.05f, 0.95f)
                        val ov = overrides[dragId] ?: createDefaultOverride(dragId)
                        if (ov != null) {
                            ov.nx = nx
                            ov.ny = ny
                            overrides[dragId] = ov
                            rebuildLayout(skipPrefLoad = true)
                            invalidate()
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                draggingControlId = null
                pinchStartDist = 0f
                saveOverridesToPrefs()
            }
        }
        return true
    }

    private fun findControlAt(x: Float, y: Float): String? {
        for (btn in buttons.asReversed()) {
            val hit = if (btn.isPill) {
                abs(x - btn.cx) <= btn.pillWidth * 0.72f &&
                    abs(y - btn.cy) <= btn.pillHeight * 0.95f
            } else {
                hypot(x - btn.cx, y - btn.cy) <= btn.hitRadius
            }
            if (hit) return btn.id
        }
        if (hypot(x - dpadCenter.x, y - dpadCenter.y) <= dpadRadius * 1.25f) {
            return DPAD_ID
        }
        return null
    }

    private fun getControlCenter(id: String): PointF {
        if (id == DPAD_ID) return dpadCenter
        val b = buttons.firstOrNull { it.id == id }
        return if (b != null) PointF(b.cx, b.cy) else dpadCenter
    }

    private fun recomputeBitmask() {
        var nextMask = 0
        val dpadCaptureR = dpadRadius * 1.48f
        val dpadDeadzone = dpadRadius * 0.18f

        for (i in 0 until activePointers.size()) {
            val pt = activePointers.valueAt(i)

            if (hideTouchControls) {
                val menuBtn = if (showMenuPill) buttons.firstOrNull { it.id == "MENU" } else null
                if (menuBtn != null &&
                    abs(pt.x - menuBtn.cx) <= menuBtn.pillWidth * 0.8f &&
                    abs(pt.y - menuBtn.cy) <= menuBtn.pillHeight * 1.1f
                ) {
                    nextMask = nextMask or PadButtons.BIT_MENU
                } else {
                    onHiddenScreenTapped?.invoke()
                }
                continue
            }

            val dx = pt.x - dpadCenter.x
            val dy = pt.y - dpadCenter.y
            val dist = hypot(dx, dy)

            if (dist <= dpadCaptureR && dist >= dpadDeadzone) {
                val nx = dx / dist
                val ny = dy / dist
                if (nx < -0.38f) nextMask = nextMask or PadButtons.BIT_LEFT
                if (nx > 0.38f) nextMask = nextMask or PadButtons.BIT_RIGHT
                if (ny < -0.38f) nextMask = nextMask or PadButtons.BIT_UP
                if (ny > 0.38f) nextMask = nextMask or PadButtons.BIT_DOWN
            }

            for (btn in buttons) {
                if (!showMenuPill && btn.id == "MENU") continue
                val hit = if (btn.isPill) {
                    abs(pt.x - btn.cx) <= btn.pillWidth * 0.62f &&
                        abs(pt.y - btn.cy) <= btn.pillHeight * 0.85f
                } else {
                    hypot(pt.x - btn.cx, pt.y - btn.cy) <= btn.hitRadius
                }
                if (hit) {
                    nextMask = nextMask or btn.bits
                }
            }
        }

        val menuPressedNow = (nextMask and PadButtons.BIT_MENU) != 0
        if (menuPressedNow && !menuLatch) {
            menuLatch = true
            triggerHapticClick(strong = true)
            onMenuRequested?.invoke()
        } else if (!menuPressedNow) {
            menuLatch = false
        }

        val editPressedNow = (nextMask and PadButtons.BIT_EDIT) != 0
        if (editPressedNow && !editLatch) {
            editLatch = true
            triggerHapticClick(strong = true)
            onEditRequested?.invoke()
        } else if (!editPressedNow) {
            editLatch = false
        }

        val gameMaskOnly = nextMask and (PadButtons.BIT_MENU or PadButtons.BIT_EDIT).inv()
        val prevMask = currentMask
        if (gameMaskOnly != prevMask) {
            val newlyPressed = (prevMask.inv() and gameMaskOnly) != 0
            if (newlyPressed) {
                val isFaceButton = ((prevMask.inv() and gameMaskOnly) and
                    (PadButtons.BIT_PRIMARY_A or PadButtons.BIT_PRIMARY_B or PadButtons.BIT_EXTRA_1 or
                        PadButtons.BIT_EXTRA_2 or PadButtons.BIT_EXTRA_3 or PadButtons.BIT_EXTRA_4)) != 0
                triggerHapticClick(strong = isFaceButton)
            }
            currentMask = gameMaskOnly
            onBitmaskChanged?.invoke(prevMask, gameMaskOnly)
        }
    }

    private fun triggerHapticClick(strong: Boolean) {
        val level = hapticsLevel
        if (level <= 0) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val durationMs = when (level) {
            1 -> if (strong) 12L else 8L
            2 -> if (strong) 18L else 13L
            else -> if (strong) 26L else 19L
        }
        val amp = when (level) {
            1 -> 95
            2 -> if (strong) 190 else 145
            else -> 255
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val finalAmp = if (vib.hasAmplitudeControl()) amp else VibrationEffect.DEFAULT_AMPLITUDE
                vib.vibrate(VibrationEffect.createOneShot(durationMs, finalAmp))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(durationMs)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val alphaInt = when {
            editMode -> (overlayAlpha * 255).toInt().coerceIn(95, 255)
            else -> (overlayAlpha * 255).toInt().coerceIn(55, 255)
        }

        if (fullPadMode) {
            bgShellPaint.color = Color.parseColor("#0B0D12")
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgShellPaint)
        }

        if (editMode) {
            drawAlignmentGrid(canvas)
            subLabelPaint.textSize = (min(width, height) * 0.030f).coerceIn(20f, 28f)
            subLabelPaint.alpha = 215
            canvas.drawText("ТЯНИ ЛЮБУЮ КНОПКУ ПАЛЬЦЕМ · ДВА ПАЛЬЦА — РАЗМЕР", width * 0.5f, height * 0.23f, subLabelPaint)
        } else {
            statusBanner?.let { banner ->
                subLabelPaint.textSize = (min(width, height) * 0.032f).coerceIn(20f, 32f)
                subLabelPaint.alpha = alphaInt
                canvas.drawText(banner, width * 0.5f, height - 20f, subLabelPaint)
            }
        }

        if (!hideTouchControls || editMode) {
            drawDpad(canvas, alphaInt)
        }
        drawButtons(canvas, alphaInt)

        if (editMode) {
            drawEditSelectionReticle(canvas)
        }
    }

    private fun drawAlignmentGrid(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cols = 8
        val rows = 5
        for (c in 1 until cols) {
            val x = w * c / cols
            canvas.drawLine(x, 0f, x, h, gridPaint)
        }
        for (r in 1 until rows) {
            val y = h * r / rows
            canvas.drawLine(0f, y, w, y, gridPaint)
        }
    }

    private fun drawEditSelectionReticle(canvas: Canvas) {
        if (selectedControlId == DPAD_ID) {
            canvas.drawCircle(dpadCenter.x, dpadCenter.y, dpadRadius * 1.24f, editRingPaint)
            return
        }
        val b = buttons.firstOrNull { it.id == selectedControlId } ?: return
        if (b.isPill) {
            val hw = b.pillWidth * 0.56f
            val hh = b.pillHeight * 0.65f
            pillRect.set(b.cx - hw, b.cy - hh, b.cx + hw, b.cy + hh)
            canvas.drawRoundRect(pillRect, hh, hh, editRingPaint)
        } else {
            canvas.drawCircle(b.cx, b.cy, b.radius * 1.22f, editRingPaint)
        }
    }

    private fun drawDpad(canvas: Canvas, alphaInt: Int) {
        val cx = dpadCenter.x
        val cy = dpadCenter.y
        val r = dpadRadius

        // Recessed hardware well
        bezelWellPaint.shader = dpadWellShader
        bezelWellPaint.alpha = (alphaInt * 0.72f).toInt()
        canvas.drawCircle(cx, cy, r * 1.15f, bezelWellPaint)

        dpadRimPaint.color = Color.argb((alphaInt * 0.65f).toInt(), 58, 70, 97)
        dpadRimPaint.strokeWidth = 2.5f
        canvas.drawCircle(cx, cy, r * 1.15f, dpadRimPaint)

        // Sculpted cross D-pad path
        val armW = r * 0.33f
        val armL = r * 0.94f
        crossPath.reset()
        crossPath.moveTo(cx - armW, cy - armL)
        crossPath.lineTo(cx + armW, cy - armL)
        crossPath.lineTo(cx + armW, cy - armW)
        crossPath.lineTo(cx + armL, cy - armW)
        crossPath.lineTo(cx + armL, cy + armW)
        crossPath.lineTo(cx + armW, cy + armW)
        crossPath.lineTo(cx + armW, cy + armL)
        crossPath.lineTo(cx - armW, cy + armL)
        crossPath.lineTo(cx - armW, cy + armW)
        crossPath.lineTo(cx - armL, cy + armW)
        crossPath.lineTo(cx - armL, cy - armW)
        crossPath.lineTo(cx - armW, cy - armW)
        crossPath.close()

        dpadCrossPaint.shader = dpadCrossShader
        dpadCrossPaint.alpha = (alphaInt * 0.94f).toInt()
        canvas.drawPath(crossPath, dpadCrossPaint)

        dpadCrossEdgePaint.color = Color.argb((alphaInt * 0.85f).toInt(), 82, 95, 122)
        dpadCrossEdgePaint.strokeWidth = 2.5f
        canvas.drawPath(crossPath, dpadCrossEdgePaint)

        val ledRgb = if (controllerMode == ControllerMode.NES) {
            Color.rgb(224, 62, 45)
        } else {
            Color.rgb(59, 130, 246)
        }
        val upOn = (currentMask and PadButtons.BIT_UP) != 0
        val downOn = (currentMask and PadButtons.BIT_DOWN) != 0
        val leftOn = (currentMask and PadButtons.BIT_LEFT) != 0
        val rightOn = (currentMask and PadButtons.BIT_RIGHT) != 0

        // Active directional highlight pads + etched directional arrows
        drawDirectionArm(canvas, cx, cy - armL * 0.66f, armW * 0.45f, 0, upOn, ledRgb, alphaInt)
        drawDirectionArm(canvas, cx, cy + armL * 0.66f, armW * 0.45f, 1, downOn, ledRgb, alphaInt)
        drawDirectionArm(canvas, cx - armL * 0.66f, cy, armW * 0.45f, 2, leftOn, ledRgb, alphaInt)
        drawDirectionArm(canvas, cx + armL * 0.66f, cy, armW * 0.45f, 3, rightOn, ledRgb, alphaInt)

        // Central concave thumb pivot
        dpadDimplePaint.color = Color.argb((alphaInt * 0.88f).toInt(), 15, 19, 28)
        canvas.drawCircle(cx, cy, armW * 0.62f, dpadDimplePaint)
        dpadRimPaint.color = Color.argb((alphaInt * 0.45f).toInt(), 90, 104, 132)
        dpadRimPaint.strokeWidth = 1.8f
        canvas.drawCircle(cx, cy, armW * 0.62f, dpadRimPaint)
    }

    private fun drawDirectionArm(
        canvas: Canvas,
        tx: Float,
        ty: Float,
        size: Float,
        dir: Int, // 0=up, 1=down, 2=left, 3=right
        active: Boolean,
        ledColor: Int,
        alphaInt: Int
    ) {
        if (active) {
            dpadActiveLedPaint.color = Color.argb(alphaInt, Color.red(ledColor), Color.green(ledColor), Color.blue(ledColor))
            canvas.drawCircle(tx, ty, size * 1.45f, dpadActiveLedPaint)
        }
        dpadArrowPaint.color = if (active) {
            Color.argb(255, 255, 255, 255)
        } else {
            Color.argb((alphaInt * 0.55f).toInt(), 138, 152, 178)
        }
        arrowPath.reset()
        when (dir) {
            0 -> {
                arrowPath.moveTo(tx, ty - size * 0.72f)
                arrowPath.lineTo(tx - size * 0.65f, ty + size * 0.45f)
                arrowPath.lineTo(tx + size * 0.65f, ty + size * 0.45f)
            }
            1 -> {
                arrowPath.moveTo(tx, ty + size * 0.72f)
                arrowPath.lineTo(tx - size * 0.65f, ty - size * 0.45f)
                arrowPath.lineTo(tx + size * 0.65f, ty - size * 0.45f)
            }
            2 -> {
                arrowPath.moveTo(tx - size * 0.72f, ty)
                arrowPath.lineTo(tx + size * 0.45f, ty - size * 0.65f)
                arrowPath.lineTo(tx + size * 0.45f, ty + size * 0.65f)
            }
            else -> {
                arrowPath.moveTo(tx + size * 0.72f, ty)
                arrowPath.lineTo(tx - size * 0.45f, ty - size * 0.65f)
                arrowPath.lineTo(tx - size * 0.45f, ty + size * 0.65f)
            }
        }
        arrowPath.close()
        canvas.drawPath(arrowPath, dpadArrowPaint)
    }

    private fun drawButtons(canvas: Canvas, alphaInt: Int) {
        val activeTotal = currentMask or (if (menuLatch) PadButtons.BIT_MENU else 0) or (if (editLatch) PadButtons.BIT_EDIT else 0)
        for (btn in buttons) {
            if (!showMenuPill && btn.id == "MENU") continue
            if (hideTouchControls && !editMode && btn.id != "MENU") continue
            val isPressed = !editMode && (activeTotal and btn.bits) == btn.bits

            if (btn.isPill) {
                val hw = btn.pillWidth * 0.5f
                val hh = btn.pillHeight * 0.5f
                pillRect.set(btn.cx - hw, btn.cy - hh, btn.cx + hw, btn.cy + hh)

                btnWellPaint.color = Color.argb((alphaInt * 0.90f).toInt(), 18, 23, 34)
                canvas.drawRoundRect(pillRect, hh, hh, btnWellPaint)

                btnRingPaint.color = if (isPressed) {
                    Color.argb(255, Color.red(btn.glowHex), Color.green(btn.glowHex), Color.blue(btn.glowHex))
                } else {
                    Color.argb((alphaInt * 0.80f).toInt(), 58, 70, 97)
                }
                btnRingPaint.strokeWidth = if (isPressed) 3.5f else 2f
                canvas.drawRoundRect(pillRect, hh, hh, btnRingPaint)

                labelPaint.textSize = btn.pillHeight * 0.40f
                labelPaint.alpha = if (isPressed) 255 else alphaInt
                val textY = btn.cy - (labelPaint.descent() + labelPaint.ascent()) * 0.5f
                canvas.drawText(btn.label, btn.cx, textY, labelPaint)
            } else {
                val r = btn.radius * if (isPressed) 0.94f else 1.0f

                // Outer recessed bezel socket
                btnWellPaint.color = Color.argb((alphaInt * 0.62f).toInt(), 9, 12, 18)
                canvas.drawCircle(btn.cx, btn.cy, btn.radius * 1.12f, btnWellPaint)

                // Sculpted radial hardware dome
                btnDomePaint.shader = if (isPressed) btn.pressedShader else btn.idleShader
                btnDomePaint.alpha = if (isPressed) 248 else (alphaInt * 0.92f).toInt()
                canvas.drawCircle(btn.cx, btn.cy, r, btnDomePaint)

                // Rim ring
                val rim = if (isPressed) btn.glowHex else btn.ringHex
                btnRingPaint.color = Color.argb(
                    if (isPressed) 255 else (alphaInt * 0.82f).toInt(),
                    Color.red(rim),
                    Color.green(rim),
                    Color.blue(rim)
                )
                btnRingPaint.strokeWidth = if (isPressed) 4f else 2.2f
                canvas.drawCircle(btn.cx, btn.cy, r, btnRingPaint)

                // Subtle top inner specular crescent
                btnSpecPaint.color = Color.argb((alphaInt * 0.25f).toInt(), 255, 255, 255)
                btnSpecPaint.strokeWidth = 2f
                pillRect.set(btn.cx - r * 0.78f, btn.cy - r * 0.78f, btn.cx + r * 0.78f, btn.cy + r * 0.78f)
                canvas.drawArc(pillRect, -145f, 110f, false, btnSpecPaint)

                labelPaint.textSize = if (btn.label.length > 2) r * 0.56f else r * 0.76f
                labelPaint.alpha = if (isPressed) 255 else (alphaInt * 0.95f).toInt()
                val textY = btn.cy - (labelPaint.descent() + labelPaint.ascent()) * 0.5f
                canvas.drawText(btn.label, btn.cx, textY, labelPaint)
            }
        }
    }
}
