package com.garickbox.igruxa2.gamepad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.garickbox.igruxa2.catalog.Ps1Buttons
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class Ps1MultiTouchGamepadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class ZoneId(
        val label: String,
        val defaultNx: Float,
        val defaultNy: Float,
        val baseRadiusFraction: Float
    ) {
        DPAD("D-PAD", 0.14f, 0.57f, 0.125f),
        LEFT_STICK("L-STICK", 0.29f, 0.79f, 0.088f),
        RIGHT_STICK("R-STICK", 0.71f, 0.79f, 0.088f),
        FACE("△ ○ ✕ □", 0.86f, 0.57f, 0.125f),
        L1("L1", 0.10f, 0.22f, 0.056f),
        L2("L2", 0.22f, 0.16f, 0.056f),
        R1("R1", 0.90f, 0.22f, 0.056f),
        R2("R2", 0.78f, 0.16f, 0.056f),
        SELECT("SELECT", 0.36f, 0.11f, 0.048f),
        ANALOG("ANALOG", 0.50f, 0.11f, 0.046f),
        START("START", 0.64f, 0.11f, 0.048f),
        MENU("МЕНЮ", 0.42f, 0.22f, 0.042f),
        EDIT("МАКЕТ", 0.50f, 0.20f, 0.042f)
    }

    var onButtonsChanged: ((mask: Int) -> Unit)? = null
    var onAnalogChanged: ((lx: Float, ly: Float, rx: Float, ry: Float) -> Unit)? = null
    var onMenuPressed: (() -> Unit)? = null
    var onEditRequested: (() -> Unit)? = null
    var onAnalogTogglePressed: (() -> Unit)? = null
    var onHiddenScreenTapped: (() -> Unit)? = null
    var onEditSelectionChanged: ((label: String, scale: Float) -> Unit)? = null

    var editMode: Boolean = false
        private set

    var analogVisible: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var overlayAlpha: Float = 0.78f
        set(value) {
            field = value.coerceIn(0.25f, 1.0f)
            invalidate()
        }

    var hapticsLevel: Int = 2
        set(value) {
            field = value.coerceIn(0, 3)
        }

    // igruxa_ui_v12: allow host Activity to own the single cutout-safe menu pill.
    var showMenuPill: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var safeLeftPx = 0f
    private var safeTopPx = 0f
    private var safeRightPx = 0f
    private var safeBottomPx = 0f

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutout = insets.displayCutout
            safeLeftPx = (cutout?.safeInsetLeft ?: 0).toFloat()
            safeTopPx = (cutout?.safeInsetTop ?: 0).toFloat()
            safeRightPx = (cutout?.safeInsetRight ?: 0).toFloat()
            safeBottomPx = (cutout?.safeInsetBottom ?: 0).toFloat()
        }
        invalidate()
        return super.onApplyWindowInsets(insets)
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
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val prefs = context.getSharedPreferences("igruxa_ps1_pad_layout", Context.MODE_PRIVATE)
    private val centers = mutableMapOf<ZoneId, PointF>()
    private val scales = mutableMapOf<ZoneId, Float>()
    private var currentMask = 0
    private var leftStickX = 0f
    private var leftStickY = 0f
    private var rightStickX = 0f
    private var rightStickY = 0f
    private val activePointerZones = mutableMapOf<Int, Pair<ZoneId, Int>>()
    private var dragZone: ZoneId? = null
    private var selectedEditZone: ZoneId = ZoneId.DPAD
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    private var pinchStartDist = 0f
    private var pinchStartScale = 1f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val symbolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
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
    private val editHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textAlign = Paint.Align.CENTER
    }
    private val reticleRect = RectF()
    private val trianglePath = Path()

    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    init {
        isFocusable = false
        isClickable = true
        loadLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!editMode) {
            loadLayout()
        }
    }

    private fun orientPrefix(): String =
        if (height > width * 0.92f) "port_" else "land_"

    fun enterEditMode() {
        editMode = true
        resetInputState()
        dragZone = null
        pinchStartDist = 0f
        selectedEditZone = ZoneId.DPAD
        onEditSelectionChanged?.invoke(selectedEditZone.label, scales[selectedEditZone] ?: 1.0f)
        invalidate()
    }

    fun exitEditMode(save: Boolean) {
        if (save) saveLayout() else loadLayout()
        editMode = false
        dragZone = null
        pinchStartDist = 0f
        invalidate()
    }

    fun adjustSelectedScale(delta: Float) {
        val z = selectedEditZone
        val cur = scales[z] ?: 1.0f
        val next = (cur + delta).coerceIn(0.65f, 1.55f)
        scales[z] = next
        saveLayout()
        onEditSelectionChanged?.invoke(z.label, next)
        invalidate()
    }

    fun resetCustomLayout() {
        val prefix = orientPrefix()
        val e = prefs.edit()
        ZoneId.entries.forEach { z ->
            e.remove("$prefix${z.name}_x")
            e.remove("$prefix${z.name}_y")
            e.remove("$prefix${z.name}_s")
            e.remove("${z.name}_x")
            e.remove("${z.name}_y")
            e.remove("${z.name}_s")
        }
        e.apply()
        loadLayout()
        onEditSelectionChanged?.invoke(selectedEditZone.label, scales[selectedEditZone] ?: 1.0f)
    }

    fun resetInputState() {
        activePointerZones.clear()
        val hadMask = currentMask != 0
        currentMask = 0
        leftStickX = 0f
        leftStickY = 0f
        rightStickX = 0f
        rightStickY = 0f
        if (hadMask) onButtonsChanged?.invoke(0)
        onAnalogChanged?.invoke(0f, 0f, 0f, 0f)
        invalidate()
    }

    fun loadLayout() {
        val prefix = orientPrefix()
        val isPortrait = height > width * 0.92f
        ZoneId.entries.forEach { z ->
            val fallbackNx = z.defaultNx
            val fallbackNy = if (isPortrait) (0.12f + z.defaultNy * 0.80f).coerceIn(0.08f, 0.92f) else z.defaultNy
            val hasScoped = prefs.contains("$prefix${z.name}_x")
            val keyBase = if (hasScoped) "$prefix${z.name}" else z.name
            val nx = prefs.getFloat("${keyBase}_x", fallbackNx).coerceIn(0.05f, 0.95f)
            val ny = prefs.getFloat("${keyBase}_y", fallbackNy).coerceIn(0.06f, 0.94f)
            val sc = prefs.getFloat("${keyBase}_s", 1.0f).coerceIn(0.65f, 1.55f)
            centers[z] = PointF(nx, ny)
            scales[z] = sc
        }
        invalidate()
    }

    fun saveLayout() {
        val prefix = orientPrefix()
        val e = prefs.edit()
        ZoneId.entries.forEach { z ->
            centers[z]?.let {
                e.putFloat("$prefix${z.name}_x", it.x)
                e.putFloat("$prefix${z.name}_y", it.y)
            }
            e.putFloat("$prefix${z.name}_s", scales[z] ?: 1.0f)
        }
        e.apply()
    }

    private fun zoneCenterPx(z: ZoneId): PointF {
        val c = centers[z] ?: PointF(z.defaultNx, z.defaultNy)
        val availW = (max(width, 1) - safeLeftPx - safeRightPx).coerceAtLeast(1f)
        val availH = (max(height, 1) - safeTopPx - safeBottomPx).coerceAtLeast(1f)
        return PointF(safeLeftPx + c.x * availW, safeTopPx + c.y * availH)
    }

    private fun zoneRadiusPx(z: ZoneId): Float {
        val ref = min(max(width, 1), max(height, 1)).toFloat()
        return ref * z.baseRadiusFraction * (scales[z] ?: 1.0f) * 1.45f
    }

    private fun isShoulderZone(z: ZoneId): Boolean =
        z == ZoneId.L1 || z == ZoneId.L2 || z == ZoneId.R1 || z == ZoneId.R2

    private fun isPillZone(z: ZoneId): Boolean =
        z == ZoneId.SELECT || z == ZoneId.ANALOG || z == ZoneId.START || z == ZoneId.MENU || z == ZoneId.EDIT

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val alphaInt = when {
            editMode -> (overlayAlpha * 255).toInt().coerceIn(95, 255)
            else -> (overlayAlpha * 255).toInt().coerceIn(55, 255)
        }

        if (editMode) {
            drawAlignmentGrid(canvas)
            editHintPaint.textSize = (min(width, height) * 0.030f).coerceIn(18f, 28f)
            editHintPaint.alpha = 215
            canvas.drawText(
                "ТЯНИ ЛЮБУЮ КНОПКУ ПАЛЬЦЕМ · ДВА ПАЛЬЦА — РАЗМЕР",
                width * 0.5f,
                height * 0.34f,
                editHintPaint
            )
        } else {
            statusBanner?.takeIf { it.isNotBlank() }?.let { banner ->
                textPaint.color = Color.argb(190, 148, 163, 184)
                textPaint.textSize = min(width, height) * 0.025f
                canvas.drawText(banner, width / 2f, height - safeBottomPx - 12f * resources.displayMetrics.density, textPaint)
            }
        }

        if (hideTouchControls && !editMode) {
            if (showMenuPill) {
                drawPillButton(canvas, ZoneId.MENU, "МЕНЮ", false, "#0EA5E9", alphaInt)
            }
            return
        }

        drawDpad(canvas, alphaInt)
        drawFaceCluster(canvas, alphaInt)
        if (analogVisible || editMode) {
            drawAnalogStick(canvas, ZoneId.LEFT_STICK, leftStickX, leftStickY, alphaInt)
            drawAnalogStick(canvas, ZoneId.RIGHT_STICK, rightStickX, rightStickY, alphaInt)
        }
        drawShoulder(canvas, ZoneId.L1, "L1", Ps1Buttons.BIT_L1, alphaInt)
        drawShoulder(canvas, ZoneId.L2, "L2", Ps1Buttons.BIT_L2, alphaInt)
        drawShoulder(canvas, ZoneId.R1, "R1", Ps1Buttons.BIT_R1, alphaInt)
        drawShoulder(canvas, ZoneId.R2, "R2", Ps1Buttons.BIT_R2, alphaInt)
        drawPillButton(canvas, ZoneId.SELECT, "SELECT", (currentMask and Ps1Buttons.BIT_SELECT) != 0, "#334155", alphaInt)
        drawPillButton(canvas, ZoneId.ANALOG, if (analogVisible) "ANALOG" else "DIGI", analogVisible, "#6366F1", alphaInt)
        drawPillButton(canvas, ZoneId.START, "START", (currentMask and Ps1Buttons.BIT_START) != 0, "#10B981", alphaInt)
        if (showMenuPill) drawPillButton(canvas, ZoneId.MENU, "МЕНЮ", false, "#F59E0B", alphaInt)
        drawPillButton(canvas, ZoneId.EDIT, "МАКЕТ", editMode, "#38BDF8", alphaInt)

        if (editMode) {
            drawSelectionReticle(canvas, selectedEditZone)
        }
    }

    private fun drawAlignmentGrid(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (c in 1 until 8) {
            val x = w * c / 8f
            canvas.drawLine(x, 0f, x, h, gridPaint)
        }
        for (r in 1 until 5) {
            val y = h * r / 5f
            canvas.drawLine(0f, y, w, y, gridPaint)
        }
    }

    private fun drawSelectionReticle(canvas: Canvas, zone: ZoneId) {
        val c = zoneCenterPx(zone)
        val r = zoneRadiusPx(zone)
        when {
            isShoulderZone(zone) -> {
                val hw = r * 1.24f
                val hh = r * 0.62f
                reticleRect.set(c.x - hw, c.y - hh, c.x + hw, c.y + hh)
                canvas.drawRoundRect(reticleRect, r * 0.40f, r * 0.40f, editRingPaint)
            }
            isPillZone(zone) -> {
                val hw = r * 1.44f
                val hh = r * 0.58f
                reticleRect.set(c.x - hw, c.y - hh, c.x + hw, c.y + hh)
                canvas.drawRoundRect(reticleRect, hh, hh, editRingPaint)
            }
            else -> {
                canvas.drawCircle(c.x, c.y, r * 1.14f, editRingPaint)
            }
        }
    }

    private fun drawDpad(canvas: Canvas, alphaInt: Int) {
        val c = zoneCenterPx(ZoneId.DPAD)
        val r = zoneRadiusPx(ZoneId.DPAD)
        bgPaint.color = Color.argb((alphaInt * 0.45f).toInt(), 20, 26, 40)
        canvas.drawCircle(c.x, c.y, r, bgPaint)
        strokePaint.color = Color.argb(alphaInt, 71, 85, 105)
        strokePaint.strokeWidth = 3f
        canvas.drawCircle(c.x, c.y, r, strokePaint)
        val arm = r * 0.62f
        val dirs = listOf(
            Quad(0f, -arm, Ps1Buttons.BIT_UP, "▲"),
            Quad(0f, arm, Ps1Buttons.BIT_DOWN, "▼"),
            Quad(-arm, 0f, Ps1Buttons.BIT_LEFT, "◀"),
            Quad(arm, 0f, Ps1Buttons.BIT_RIGHT, "▶")
        )
        for (d in dirs) {
            val pressed = !editMode && (currentMask and d.bit) != 0
            bgPaint.color = Color.argb(
                if (pressed) alphaInt else (alphaInt * 0.72f).toInt(),
                if (pressed) 99 else 30,
                if (pressed) 102 else 41,
                if (pressed) 241 else 59
            )
            canvas.drawCircle(c.x + d.dx, c.y + d.dy, r * 0.30f, bgPaint)
            textPaint.color = Color.argb(alphaInt, 226, 232, 240)
            textPaint.textSize = r * 0.25f
            canvas.drawText(d.symbol, c.x + d.dx, c.y + d.dy + textPaint.textSize * 0.35f, textPaint)
        }
    }

    private fun drawFaceCluster(canvas: Canvas, alphaInt: Int) {
        val c = zoneCenterPx(ZoneId.FACE)
        val r = zoneRadiusPx(ZoneId.FACE)
        bgPaint.color = Color.argb((alphaInt * 0.35f).toInt(), 18, 22, 34)
        canvas.drawCircle(c.x, c.y, r, bgPaint)
        val d = r * 0.60f
        val br = r * 0.31f
        drawFaceSymbol(canvas, c.x, c.y - d, br, "T", Ps1Buttons.BIT_TRIANGLE, Color.parseColor("#10B981"), alphaInt)
        drawFaceSymbol(canvas, c.x + d, c.y, br, "O", Ps1Buttons.BIT_CIRCLE, Color.parseColor("#EF4444"), alphaInt)
        drawFaceSymbol(canvas, c.x, c.y + d, br, "X", Ps1Buttons.BIT_CROSS, Color.parseColor("#3B82F6"), alphaInt)
        drawFaceSymbol(canvas, c.x - d, c.y, br, "S", Ps1Buttons.BIT_SQUARE, Color.parseColor("#EC4899"), alphaInt)
    }

    private fun drawFaceSymbol(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        kind: String,
        bit: Int,
        color: Int,
        alphaInt: Int
    ) {
        val pressed = !editMode && (currentMask and bit) != 0
        bgPaint.color = Color.argb(if (pressed) alphaInt else (alphaInt * 0.75f).toInt(), 24, 30, 48)
        canvas.drawCircle(cx, cy, radius, bgPaint)
        strokePaint.color = Color.argb(alphaInt, Color.red(color), Color.green(color), Color.blue(color))
        strokePaint.strokeWidth = if (pressed) 5f else 3f
        canvas.drawCircle(cx, cy, radius, strokePaint)
        symbolPaint.color = strokePaint.color
        symbolPaint.strokeWidth = radius * 0.18f
        val s = radius * 0.45f
        when (kind) {
            "O" -> canvas.drawCircle(cx, cy, s, symbolPaint)
            "S" -> canvas.drawRect(cx - s, cy - s, cx + s, cy + s, symbolPaint)
            "X" -> {
                canvas.drawLine(cx - s, cy - s, cx + s, cy + s, symbolPaint)
                canvas.drawLine(cx + s, cy - s, cx - s, cy + s, symbolPaint)
            }
            "T" -> {
                trianglePath.reset()
                trianglePath.moveTo(cx, cy - s)
                trianglePath.lineTo(cx + s, cy + s * 0.85f)
                trianglePath.lineTo(cx - s, cy + s * 0.85f)
                trianglePath.close()
                canvas.drawPath(trianglePath, symbolPaint)
            }
        }
    }

    private fun drawAnalogStick(canvas: Canvas, zone: ZoneId, ax: Float, ay: Float, alphaInt: Int) {
        val c = zoneCenterPx(zone)
        val r = zoneRadiusPx(zone)
        bgPaint.color = Color.argb((alphaInt * 0.50f).toInt(), 15, 23, 42)
        canvas.drawCircle(c.x, c.y, r, bgPaint)
        strokePaint.color = Color.argb(alphaInt, 99, 102, 241)
        strokePaint.strokeWidth = 2.5f
        canvas.drawCircle(c.x, c.y, r, strokePaint)
        val kx = c.x + ax * r * 0.55f
        val ky = c.y + ay * r * 0.55f
        bgPaint.color = Color.argb((alphaInt * 0.88f).toInt(), 51, 65, 85)
        canvas.drawCircle(kx, ky, r * 0.46f, bgPaint)
        strokePaint.color = Color.argb(alphaInt, 148, 163, 184)
        canvas.drawCircle(kx, ky, r * 0.46f, strokePaint)
    }

    private fun drawShoulder(canvas: Canvas, zone: ZoneId, label: String, bit: Int, alphaInt: Int) {
        val c = zoneCenterPx(zone)
        val r = zoneRadiusPx(zone)
        val rect = RectF(c.x - r * 1.15f, c.y - r * 0.52f, c.x + r * 1.15f, c.y + r * 0.52f)
        val pressed = !editMode && (currentMask and bit) != 0
        bgPaint.color = Color.argb(
            if (pressed) alphaInt else (alphaInt * 0.72f).toInt(),
            if (pressed) 99 else 24,
            if (pressed) 102 else 30,
            if (pressed) 241 else 46
        )
        canvas.drawRoundRect(rect, r * 0.35f, r * 0.35f, bgPaint)
        strokePaint.color = Color.argb(alphaInt, 100, 116, 139)
        strokePaint.strokeWidth = 2.5f
        canvas.drawRoundRect(rect, r * 0.35f, r * 0.35f, strokePaint)
        textPaint.color = Color.argb(alphaInt, 241, 245, 249)
        textPaint.textSize = r * 0.46f
        canvas.drawText(label, c.x, c.y + textPaint.textSize * 0.35f, textPaint)
    }

    private fun drawPillButton(
        canvas: Canvas,
        zone: ZoneId,
        label: String,
        active: Boolean,
        hexAccent: String,
        alphaInt: Int
    ) {
        val c = zoneCenterPx(zone)
        val r = zoneRadiusPx(zone)
        val rect = RectF(c.x - r * 1.35f, c.y - r * 0.48f, c.x + r * 1.35f, c.y + r * 0.48f)
        val accent = Color.parseColor(hexAccent)
        bgPaint.color = Color.argb(
            if (active) alphaInt else (alphaInt * 0.65f).toInt(),
            Color.red(accent), Color.green(accent), Color.blue(accent)
        )
        canvas.drawRoundRect(rect, r * 0.45f, r * 0.45f, bgPaint)
        strokePaint.color = Color.argb(alphaInt, 148, 163, 184)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(rect, r * 0.45f, r * 0.45f, strokePaint)
        textPaint.color = Color.argb(alphaInt, 248, 250, 252)
        textPaint.textSize = r * 0.38f
        canvas.drawText(label, c.x, c.y + textPaint.textSize * 0.35f, textPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val idx = event.actionIndex
        if (editMode) {
            return handleEditTouch(event)
        }
        if (hideTouchControls) {
            if (action == MotionEvent.ACTION_DOWN) {
                val hit = hitTestZone(event.x, event.y)
                if (hit == ZoneId.MENU) {
                    pulseHaptic()
                    onMenuPressed?.invoke()
                } else {
                    onHiddenScreenTapped?.invoke()
                }
            }
            return true
        }
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pid = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                val hit = hitTestZone(x, y)
                if (hit == ZoneId.MENU) {
                    pulseHaptic()
                    onMenuPressed?.invoke()
                    return true
                }
                if (hit == ZoneId.EDIT) {
                    pulseHaptic()
                    onEditRequested?.invoke()
                    return true
                }
                if (hit == ZoneId.ANALOG) {
                    pulseHaptic()
                    onAnalogTogglePressed?.invoke()
                    return true
                }
                if (hit != null) {
                    val bit = resolveZoneBit(hit, x, y)
                    activePointerZones[pid] = hit to bit
                    if (hit == ZoneId.LEFT_STICK || hit == ZoneId.RIGHT_STICK) {
                        updateStick(hit, x, y)
                    }
                    pulseHaptic()
                    recomputeAndEmit()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    val x = event.getX(i)
                    val y = event.getY(i)
                    val active = activePointerZones[pid] ?: continue
                    val zone = active.first
                    if (zone == ZoneId.LEFT_STICK || zone == ZoneId.RIGHT_STICK) {
                        updateStick(zone, x, y)
                    } else if (zone == ZoneId.DPAD || zone == ZoneId.FACE) {
                        activePointerZones[pid] = zone to resolveZoneBit(zone, x, y)
                    }
                }
                recomputeAndEmit()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val pid = event.getPointerId(idx)
                val removed = activePointerZones.remove(pid)
                if (removed?.first == ZoneId.LEFT_STICK) {
                    leftStickX = 0f; leftStickY = 0f
                } else if (removed?.first == ZoneId.RIGHT_STICK) {
                    rightStickX = 0f; rightStickY = 0f
                }
                if (action == MotionEvent.ACTION_CANCEL) {
                    activePointerZones.clear()
                    leftStickX = 0f; leftStickY = 0f
                    rightStickX = 0f; rightStickY = 0f
                }
                recomputeAndEmit()
            }
        }
        return true
    }

    private fun handleEditTouch(event: MotionEvent): Boolean {
        val w = max(width, 1).toFloat()
        val h = max(height, 1).toFloat()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = hitTestZone(event.x, event.y)
                if (hit != null) {
                    dragZone = hit
                    selectedEditZone = hit
                    val pos = zoneCenterPx(hit)
                    dragOffsetX = pos.x - event.x
                    dragOffsetY = pos.y - event.y
                    pulseHaptic()
                    onEditSelectionChanged?.invoke(hit.label, scales[hit] ?: 1.0f)
                    invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    pinchStartDist = hypot(
                        event.getX(1) - event.getX(0),
                        event.getY(1) - event.getY(0)
                    ).coerceAtLeast(20f)
                    pinchStartScale = scales[selectedEditZone] ?: 1.0f
                    dragZone = null
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && pinchStartDist > 0f) {
                    val dist = hypot(
                        event.getX(1) - event.getX(0),
                        event.getY(1) - event.getY(0)
                    )
                    val ratio = dist / pinchStartDist
                    val nextScale = (pinchStartScale * ratio).coerceIn(0.65f, 1.55f)
                    scales[selectedEditZone] = nextScale
                    onEditSelectionChanged?.invoke(selectedEditZone.label, nextScale)
                    invalidate()
                } else {
                    val z = dragZone ?: return true
                    val nx = ((event.x + dragOffsetX) / w).coerceIn(0.05f, 0.95f)
                    val ny = ((event.y + dragOffsetY) / h).coerceIn(0.06f, 0.94f)
                    centers[z] = PointF(nx, ny)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragZone != null || pinchStartDist > 0f) saveLayout()
                dragZone = null
                pinchStartDist = 0f
            }
        }
        return true
    }

    private fun hitTestZone(x: Float, y: Float): ZoneId? {
        val ordered = buildList {
            // Check compact pills & shoulders first so large D-pad/Face clusters don't shadow them
            if (showMenuPill) add(ZoneId.MENU)
            add(ZoneId.EDIT)
            add(ZoneId.SELECT)
            add(ZoneId.ANALOG)
            add(ZoneId.START)
            add(ZoneId.L1)
            add(ZoneId.L2)
            add(ZoneId.R1)
            add(ZoneId.R2)
            if (analogVisible || editMode) {
                add(ZoneId.LEFT_STICK)
                add(ZoneId.RIGHT_STICK)
            }
            add(ZoneId.DPAD)
            add(ZoneId.FACE)
        }
        var best: ZoneId? = null
        var bestDist = Float.MAX_VALUE
        for (z in ordered) {
            val c = zoneCenterPx(z)
            val r = zoneRadiusPx(z)
            val hit = when {
                isShoulderZone(z) -> {
                    val hw = r * (if (editMode) 1.38f else 1.28f)
                    val hh = r * (if (editMode) 0.85f else 0.72f)
                    abs(x - c.x) <= hw && abs(y - c.y) <= hh
                }
                isPillZone(z) -> {
                    val hw = r * (if (editMode) 1.55f else 1.45f)
                    val hh = r * (if (editMode) 0.85f else 0.72f)
                    abs(x - c.x) <= hw && abs(y - c.y) <= hh
                }
                else -> {
                    hypot(x - c.x, y - c.y) <= r * 1.22f
                }
            }
            if (hit) {
                // Immediately prioritize rectangular pills/shoulders if inside their bounds
                if (isPillZone(z) || isShoulderZone(z)) return z
                val dist = hypot(x - c.x, y - c.y)
                if (dist < bestDist) {
                    bestDist = dist
                    best = z
                }
            }
        }
        return best
    }

    private fun resolveZoneBit(zone: ZoneId, x: Float, y: Float): Int {
        val c = zoneCenterPx(zone)
        return when (zone) {
            ZoneId.DPAD -> {
                val dx = x - c.x
                val dy = y - c.y
                val thr = zoneRadiusPx(zone) * 0.22f
                var mask = 0
                if (dy < -thr) mask = mask or Ps1Buttons.BIT_UP
                if (dy > thr) mask = mask or Ps1Buttons.BIT_DOWN
                if (dx < -thr) mask = mask or Ps1Buttons.BIT_LEFT
                if (dx > thr) mask = mask or Ps1Buttons.BIT_RIGHT
                mask
            }
            ZoneId.FACE -> {
                val dx = x - c.x
                val dy = y - c.y
                val r = zoneRadiusPx(zone)
                val d = r * 0.60f
                val br = r * 0.42f
                var mask = 0
                if (hypot(dx, dy + d) < br) mask = mask or Ps1Buttons.BIT_TRIANGLE
                if (hypot(dx - d, dy) < br) mask = mask or Ps1Buttons.BIT_CIRCLE
                if (hypot(dx, dy - d) < br) mask = mask or Ps1Buttons.BIT_CROSS
                if (hypot(dx + d, dy) < br) mask = mask or Ps1Buttons.BIT_SQUARE
                if (mask == 0) {
                    mask = if (abs(dx) > abs(dy)) {
                        if (dx > 0) Ps1Buttons.BIT_CIRCLE else Ps1Buttons.BIT_SQUARE
                    } else {
                        if (dy > 0) Ps1Buttons.BIT_CROSS else Ps1Buttons.BIT_TRIANGLE
                    }
                }
                mask
            }
            ZoneId.L1 -> Ps1Buttons.BIT_L1
            ZoneId.L2 -> Ps1Buttons.BIT_L2
            ZoneId.R1 -> Ps1Buttons.BIT_R1
            ZoneId.R2 -> Ps1Buttons.BIT_R2
            ZoneId.SELECT -> Ps1Buttons.BIT_SELECT
            ZoneId.START -> Ps1Buttons.BIT_START
            else -> 0
        }
    }

    private fun updateStick(zone: ZoneId, x: Float, y: Float) {
        val c = zoneCenterPx(zone)
        val r = zoneRadiusPx(zone) * 0.65f
        val dx = ((x - c.x) / max(r, 1f)).coerceIn(-1f, 1f)
        val dy = ((y - c.y) / max(r, 1f)).coerceIn(-1f, 1f)
        val mag = hypot(dx, dy)
        val (nx, ny) = if (mag < 0.12f) 0f to 0f else if (mag > 1f) (dx / mag) to (dy / mag) else dx to dy
        if (zone == ZoneId.LEFT_STICK) {
            leftStickX = nx; leftStickY = ny
        } else {
            rightStickX = nx; rightStickY = ny
        }
    }

    private fun recomputeAndEmit() {
        var newMask = 0
        for ((_, bit) in activePointerZones.values) {
            newMask = newMask or bit
        }
        if (newMask != currentMask) {
            currentMask = newMask
            onButtonsChanged?.invoke(currentMask)
        }
        onAnalogChanged?.invoke(leftStickX, leftStickY, rightStickX, rightStickY)
        invalidate()
    }

    private fun pulseHaptic() {
        if (hapticsLevel <= 0) return
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val amp = when (hapticsLevel) {
            1 -> 90
            2 -> 170
            else -> 240
        }
        val dur = when (hapticsLevel) {
            1 -> 10L
            2 -> 14L
            else -> 20L
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val vib = vibrator ?: return
            runCatching {
                val finalAmp = if (vib.hasAmplitudeControl()) amp else VibrationEffect.DEFAULT_AMPLITUDE
                vib.vibrate(VibrationEffect.createOneShot(dur, finalAmp))
            }
        }
    }

    private data class Quad(val dx: Float, val dy: Float, val bit: Int, val symbol: String)
}
