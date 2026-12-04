package com.garickbox.igruxa.gamepad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.util.SparseArray
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.PadButtons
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
        SEGA_6BTN
    }

    private data class ButtonZone(
        val id: String,
        val label: String,
        val bits: Int,
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val hitRadius: Float,
        val fillColor: Int,
        val activeColor: Int,
        val isPill: Boolean = false,
        val pillWidth: Float = 0f,
        val pillHeight: Float = 0f
    )

    var onBitmaskChanged: ((prevMask: Int, newMask: Int) -> Unit)? = null
    var onMenuRequested: (() -> Unit)? = null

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

    var hapticsEnabled: Boolean = true

    var statusBanner: String? = null
        set(value) {
            field = value
            invalidate()
        }

    private val activePointers = SparseArray<PointF>()
    private var dpadCenter = PointF()
    private var dpadRadius = 0f
    private val buttons = mutableListOf<ButtonZone>()
    private var currentMask: Int = 0
    private var menuLatch = false

    private val bgShellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dpadBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dpadStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val dpadCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dpadHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val btnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val btnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textAlign = Paint.Align.CENTER
    }
    private val touchDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 245, 158, 11)
        style = Paint.Style.FILL
    }

    private val crossPath = Path()
    private val pillRect = RectF()

    fun setSystem(system: ConsoleSystem, sixButtonSega: Boolean = true) {
        controllerMode = when (system) {
            ConsoleSystem.NES -> ControllerMode.NES
            ConsoleSystem.SEGA_MD -> if (sixButtonSega) ControllerMode.SEGA_6BTN else ControllerMode.SEGA_3BTN
        }
    }

    fun getCurrentMask(): Int = currentMask

    fun resetInputState() {
        activePointers.clear()
        val prev = currentMask
        currentMask = 0
        menuLatch = false
        if (prev != 0) {
            onBitmaskChanged?.invoke(prev, 0)
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
    }

    private fun rebuildLayout() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        buttons.clear()
        val isPortrait = h > w * 0.92f
        val baseUnit = min(w, h)

        dpadRadius = if (isPortrait) {
            min(w * 0.19f, h * 0.25f)
        } else {
            min(h * 0.22f, w * 0.135f)
        }

        val padBottomMargin = if (isPortrait) h * 0.14f else h * 0.11f
        val dpadCx = if (isPortrait) dpadRadius * 1.32f else dpadRadius * 1.48f
        val dpadCy = h - dpadRadius - padBottomMargin
        dpadCenter.set(dpadCx, dpadCy)

        // Action cluster geometry anchored symmetrically on right side
        val actionR = dpadRadius * 0.38f
        val clusterRight = w - dpadRadius * 0.52f
        val clusterBottom = h - padBottomMargin

        when (controllerMode) {
            ControllerMode.NES -> {
                val bCx = clusterRight - actionR * 3.15f
                val bCy = clusterBottom - actionR * 1.15f
                val aCx = clusterRight - actionR * 0.95f
                val aCy = clusterBottom - actionR * 1.65f
                val comboCx = (bCx + aCx) * 0.5f
                val comboCy = (bCy + aCy) * 0.5f - actionR * 1.55f

                // Main B & A
                buttons += ButtonZone(
                    id = "B",
                    label = "B",
                    bits = PadButtons.BIT_PRIMARY_B,
                    cx = bCx,
                    cy = bCy,
                    radius = actionR,
                    hitRadius = actionR * 1.28f,
                    fillColor = Color.parseColor("#DC2626"),
                    activeColor = Color.parseColor("#FF5C4D")
                )
                buttons += ButtonZone(
                    id = "A",
                    label = "A",
                    bits = PadButtons.BIT_PRIMARY_A,
                    cx = aCx,
                    cy = aCy,
                    radius = actionR,
                    hitRadius = actionR * 1.28f,
                    fillColor = Color.parseColor("#DC2626"),
                    activeColor = Color.parseColor("#FF5C4D")
                )
                // Dedicated Simultaneous A+B Bridge Button
                buttons += ButtonZone(
                    id = "AB",
                    label = "A+B",
                    bits = PadButtons.BIT_PRIMARY_A or PadButtons.BIT_PRIMARY_B,
                    cx = comboCx,
                    cy = comboCy,
                    radius = actionR * 0.78f,
                    hitRadius = actionR * 1.05f,
                    fillColor = Color.parseColor("#B45309"),
                    activeColor = Color.parseColor("#F59E0B")
                )
                // Native fceumm Turbo B & Turbo A
                val turboR = actionR * 0.62f
                buttons += ButtonZone(
                    id = "TB",
                    label = "TB",
                    bits = PadButtons.BIT_EXTRA_1,
                    cx = bCx - actionR * 0.35f,
                    cy = bCy - actionR * 2.55f,
                    radius = turboR,
                    hitRadius = turboR * 1.32f,
                    fillColor = Color.parseColor("#334155"),
                    activeColor = Color.parseColor("#F97316")
                )
                buttons += ButtonZone(
                    id = "TA",
                    label = "TA",
                    bits = PadButtons.BIT_EXTRA_3,
                    cx = aCx + actionR * 0.15f,
                    cy = aCy - actionR * 2.55f,
                    radius = turboR,
                    hitRadius = turboR * 1.32f,
                    fillColor = Color.parseColor("#334155"),
                    activeColor = Color.parseColor("#F97316")
                )
            }

            ControllerMode.SEGA_3BTN, ControllerMode.SEGA_6BTN -> {
                val segaR = actionR * 0.88f
                val aCx = clusterRight - segaR * 4.35f
                val aCy = clusterBottom - segaR * 1.05f
                val bCx = clusterRight - segaR * 2.60f
                val bCy = clusterBottom - segaR * 1.65f
                val cCx = clusterRight - segaR * 0.85f
                val cCy = clusterBottom - segaR * 2.15f

                buttons += ButtonZone(
                    id = "SA",
                    label = "A",
                    bits = PadButtons.BIT_EXTRA_1,
                    cx = aCx,
                    cy = aCy,
                    radius = segaR,
                    hitRadius = segaR * 1.24f,
                    fillColor = Color.parseColor("#1E293B"),
                    activeColor = Color.parseColor("#3B82F6")
                )
                buttons += ButtonZone(
                    id = "SB",
                    label = "B",
                    bits = PadButtons.BIT_PRIMARY_B,
                    cx = bCx,
                    cy = bCy,
                    radius = segaR,
                    hitRadius = segaR * 1.24f,
                    fillColor = Color.parseColor("#1E293B"),
                    activeColor = Color.parseColor("#3B82F6")
                )
                buttons += ButtonZone(
                    id = "SC",
                    label = "C",
                    bits = PadButtons.BIT_PRIMARY_A,
                    cx = cCx,
                    cy = cCy,
                    radius = segaR,
                    hitRadius = segaR * 1.24f,
                    fillColor = Color.parseColor("#1E293B"),
                    activeColor = Color.parseColor("#3B82F6")
                )

                if (controllerMode == ControllerMode.SEGA_6BTN) {
                    val topR = segaR * 0.78f
                    val offsetY = segaR * 2.10f
                    buttons += ButtonZone(
                        id = "SX",
                        label = "X",
                        bits = PadButtons.BIT_EXTRA_2,
                        cx = aCx - segaR * 0.15f,
                        cy = aCy - offsetY,
                        radius = topR,
                        hitRadius = topR * 1.25f,
                        fillColor = Color.parseColor("#0F172A"),
                        activeColor = Color.parseColor("#6366F1")
                    )
                    buttons += ButtonZone(
                        id = "SY",
                        label = "Y",
                        bits = PadButtons.BIT_EXTRA_3,
                        cx = bCx - segaR * 0.10f,
                        cy = bCy - offsetY,
                        radius = topR,
                        hitRadius = topR * 1.25f,
                        fillColor = Color.parseColor("#0F172A"),
                        activeColor = Color.parseColor("#6366F1")
                    )
                    buttons += ButtonZone(
                        id = "SZ",
                        label = "Z",
                        bits = PadButtons.BIT_EXTRA_4,
                        cx = cCx - segaR * 0.05f,
                        cy = cCy - offsetY,
                        radius = topR,
                        hitRadius = topR * 1.25f,
                        fillColor = Color.parseColor("#0F172A"),
                        activeColor = Color.parseColor("#6366F1")
                    )
                }
            }
        }

        // System / Meta buttons (Select/Mode, Menu, Start)
        val pillW = min(w * 0.145f, baseUnit * 0.22f)
        val pillH = min(h * 0.085f, baseUnit * 0.10f).coerceAtLeast(36f)
        val topRowY = if (isPortrait) pillH * 1.05f else pillH * 1.05f
        val gap = pillW * 0.22f

        val selectLabel = if (controllerMode == ControllerMode.NES) "SELECT" else "MODE"
        buttons += ButtonZone(
            id = "SELECT",
            label = selectLabel,
            bits = PadButtons.BIT_SELECT,
            cx = w * 0.5f - pillW - gap,
            cy = topRowY,
            radius = pillH * 0.6f,
            hitRadius = pillH * 0.9f,
            fillColor = Color.parseColor("#1E293B"),
            activeColor = Color.parseColor("#475569"),
            isPill = true,
            pillWidth = pillW,
            pillHeight = pillH
        )
        buttons += ButtonZone(
            id = "MENU",
            label = "МЕНЮ",
            bits = PadButtons.BIT_MENU,
            cx = w * 0.5f,
            cy = topRowY,
            radius = pillH * 0.6f,
            hitRadius = pillH * 0.9f,
            fillColor = Color.parseColor("#27272A"),
            activeColor = Color.parseColor("#F59E0B"),
            isPill = true,
            pillWidth = pillW * 0.92f,
            pillHeight = pillH
        )
        buttons += ButtonZone(
            id = "START",
            label = "START",
            bits = PadButtons.BIT_START,
            cx = w * 0.5f + pillW + gap,
            cy = topRowY,
            radius = pillH * 0.6f,
            hitRadius = pillH * 0.9f,
            fillColor = Color.parseColor("#1E293B"),
            activeColor = Color.parseColor("#10B981"),
            isPill = true,
            pillWidth = pillW,
            pillHeight = pillH
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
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

    private fun recomputeBitmask() {
        var nextMask = 0
        val dpadCaptureR = dpadRadius * 1.48f
        val dpadDeadzone = dpadRadius * 0.18f

        for (i in 0 until activePointers.size()) {
            val pt = activePointers.valueAt(i)
            val dx = pt.x - dpadCenter.x
            val dy = pt.y - dpadCenter.y
            val dist = hypot(dx, dy)

            if (dist <= dpadCaptureR && dist >= dpadDeadzone) {
                val nx = dx / dist
                val ny = dy / dist
                // Smooth 8-way threshold (~22.5 degrees per cardinal sector)
                if (nx < -0.38f) nextMask = nextMask or PadButtons.BIT_LEFT
                if (nx > 0.38f) nextMask = nextMask or PadButtons.BIT_RIGHT
                if (ny < -0.38f) nextMask = nextMask or PadButtons.BIT_UP
                if (ny > 0.38f) nextMask = nextMask or PadButtons.BIT_DOWN
            }

            for (btn in buttons) {
                val hit = if (btn.isPill) {
                    abs(pt.x - btn.cx) <= btn.pillWidth * 0.62f &&
                        abs(pt.y - btn.cy) <= btn.pillHeight * 0.80f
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
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onMenuRequested?.invoke()
        } else if (!menuPressedNow) {
            menuLatch = false
        }

        val gameMaskOnly = nextMask and PadButtons.BIT_MENU.inv()
        val prevMask = currentMask
        if (gameMaskOnly != prevMask) {
            val newlyPressed = (prevMask.inv() and gameMaskOnly) != 0
            if (hapticsEnabled && newlyPressed) {
                performHapticFeedback(
                    HapticFeedbackConstants.KEYBOARD_TAP,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                )
            }
            currentMask = gameMaskOnly
            onBitmaskChanged?.invoke(prevMask, gameMaskOnly)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val alphaInt = if (fullPadMode) 255 else (overlayAlpha * 255).toInt().coerceIn(50, 255)

        if (fullPadMode) {
            bgShellPaint.color = Color.parseColor("#0B0E17")
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgShellPaint)
        }

        statusBanner?.let { banner ->
            subLabelPaint.textSize = (min(width, height) * 0.036f).coerceIn(22f, 36f)
            subLabelPaint.alpha = alphaInt
            canvas.drawText(banner, width * 0.5f, height - 22f, subLabelPaint)
        }

        drawDpad(canvas, alphaInt)
        drawButtons(canvas, alphaInt)

        // Subtle multi-touch indicator dots in fullPadMode
        if (fullPadMode) {
            for (i in 0 until activePointers.size()) {
                val pt = activePointers.valueAt(i)
                canvas.drawCircle(pt.x, pt.y, 18f, touchDotPaint)
            }
        }
    }

    private fun drawDpad(canvas: Canvas, alphaInt: Int) {
        val cx = dpadCenter.x
        val cy = dpadCenter.y
        val r = dpadRadius

        dpadBasePaint.color = Color.argb((alphaInt * 0.45f).toInt(), 18, 24, 38)
        canvas.drawCircle(cx, cy, r * 1.12f, dpadBasePaint)

        dpadStrokePaint.color = Color.argb((alphaInt * 0.55f).toInt(), 148, 163, 184)
        dpadStrokePaint.strokeWidth = 3f
        canvas.drawCircle(cx, cy, r * 1.12f, dpadStrokePaint)

        val armW = r * 0.34f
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

        dpadCrossPaint.color = Color.argb((alphaInt * 0.85f).toInt(), 30, 41, 59)
        canvas.drawPath(crossPath, dpadCrossPaint)
        dpadStrokePaint.color = Color.argb((alphaInt * 0.8f).toInt(), 100, 116, 139)
        canvas.drawPath(crossPath, dpadStrokePaint)

        dpadHighlightPaint.color = Color.argb(alphaInt, 245, 158, 11)
        if ((currentMask and PadButtons.BIT_UP) != 0) {
            canvas.drawRoundRect(cx - armW + 4f, cy - armL + 4f, cx + armW - 4f, cy - armW * 0.4f, 10f, 10f, dpadHighlightPaint)
        }
        if ((currentMask and PadButtons.BIT_DOWN) != 0) {
            canvas.drawRoundRect(cx - armW + 4f, cy + armW * 0.4f, cx + armW - 4f, cy + armL - 4f, 10f, 10f, dpadHighlightPaint)
        }
        if ((currentMask and PadButtons.BIT_LEFT) != 0) {
            canvas.drawRoundRect(cx - armL + 4f, cy - armW + 4f, cx - armW * 0.4f, cy + armW - 4f, 10f, 10f, dpadHighlightPaint)
        }
        if ((currentMask and PadButtons.BIT_RIGHT) != 0) {
            canvas.drawRoundRect(cx + armW * 0.4f, cy - armW + 4f, cx + armL - 4f, cy + armW - 4f, 10f, 10f, dpadHighlightPaint)
        }
    }

    private fun drawButtons(canvas: Canvas, alphaInt: Int) {
        val activeTotal = currentMask or (if (menuLatch) PadButtons.BIT_MENU else 0)
        for (btn in buttons) {
            val isPressed = (activeTotal and btn.bits) == btn.bits
            val baseColor = if (isPressed) btn.activeColor else btn.fillColor
            btnFillPaint.color = Color.argb(
                if (isPressed) 245 else (alphaInt * 0.88f).toInt(),
                Color.red(baseColor),
                Color.green(baseColor),
                Color.blue(baseColor)
            )
            btnStrokePaint.color = Color.argb(
                if (isPressed) 255 else (alphaInt * 0.75f).toInt(),
                255,
                255,
                255
            )
            btnStrokePaint.strokeWidth = if (isPressed) 4f else 2.5f

            if (btn.isPill) {
                val hw = btn.pillWidth * 0.5f
                val hh = btn.pillHeight * 0.5f
                pillRect.set(btn.cx - hw, btn.cy - hh, btn.cx + hw, btn.cy + hh)
                canvas.drawRoundRect(pillRect, hh, hh, btnFillPaint)
                canvas.drawRoundRect(pillRect, hh, hh, btnStrokePaint)
                labelPaint.textSize = btn.pillHeight * 0.42f
                labelPaint.alpha = alphaInt
                val textY = btn.cy - (labelPaint.descent() + labelPaint.ascent()) * 0.5f
                canvas.drawText(btn.label, btn.cx, textY, labelPaint)
            } else {
                val scale = if (isPressed) 0.94f else 1.0f
                val r = btn.radius * scale
                canvas.drawCircle(btn.cx, btn.cy, r, btnFillPaint)
                canvas.drawCircle(btn.cx, btn.cy, r, btnStrokePaint)
                labelPaint.textSize = if (btn.label.length > 2) r * 0.62f else r * 0.80f
                labelPaint.alpha = if (isPressed) 255 else alphaInt
                val textY = btn.cy - (labelPaint.descent() + labelPaint.ascent()) * 0.5f
                canvas.drawText(btn.label, btn.cx, textY, labelPaint)
            }
        }
    }
}
