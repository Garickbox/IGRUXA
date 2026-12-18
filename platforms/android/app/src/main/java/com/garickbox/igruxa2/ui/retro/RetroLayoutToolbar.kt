package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

class RetroLayoutToolbar(
    context: Context,
    private val onScaleDelta: (Float) -> Unit,
    private val onReset: () -> Unit,
    private val onCancel: () -> Unit,
    private val onSave: () -> Unit,
) : LinearLayout(context) {

    private val infoLabel: TextView

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(20, 14, 20, 14)
        visibility = View.GONE
        background = GradientDrawable().apply {
            setColor(Color.argb(235, 15, 23, 42))
            cornerRadius = 28f
            setStroke(2, Color.parseColor("#38BDF8"))
        }

        infoLabel = TextView(context).apply {
            text = "МАКЕТ: перетащите кнопку"
            textSize = 12f
            setTextColor(Color.parseColor("#E0F2FE"))
            setPadding(8, 0, 18, 0)
        }
        addView(infoLabel)
        addView(makeBtn("−", "#334155") { onScaleDelta(-0.10f) })
        addView(makeBtn("+", "#334155") { onScaleDelta(+0.10f) })
        addView(makeBtn("Сброс", "#7C2D12") { onReset() })
        addView(makeBtn("Отмена", "#475569") { onCancel() })
        addView(makeBtn("Сохранить", "#0284C7") { onSave() })
    }

    fun updateSelection(label: String, scale: Float) {
        val pct = (scale * 100f).roundToInt()
        infoLabel.text = "МАКЕТ · $label ($pct%)"
    }

    private fun makeBtn(label: String, hexColor: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(22, 12, 22, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = 18f
            }
            setOnClickListener { onClick() }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = 8
            }
        }
}
