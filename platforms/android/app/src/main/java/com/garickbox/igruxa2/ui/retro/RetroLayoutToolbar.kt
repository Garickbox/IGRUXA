package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

class RetroLayoutToolbar(
    context: Context,
    private val onScaleDelta: (Float) -> Unit,
    private val onReset: () -> Unit,
    private val onCancel: () -> Unit,
    private val onSave: () -> Unit,
) : HorizontalScrollView(context) {

    private val infoLabel: TextView

    init {
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
        background = GradientDrawable().apply {
            setColor(Color.argb(240, 15, 23, 42))
            cornerRadius = 24f
            setStroke(2, Color.parseColor("#38BDF8"))
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
        }

        infoLabel = TextView(context).apply {
            text = "МАКЕТ: тащите"
            textSize = 11f
            setTextColor(Color.parseColor("#E0F2FE"))
            setPadding(6, 0, 10, 0)
            maxLines = 1
        }
        row.addView(infoLabel)
        row.addView(makeBtn("−", "#334155") { onScaleDelta(-0.10f) })
        row.addView(makeBtn("+", "#334155") { onScaleDelta(+0.10f) })
        row.addView(makeBtn("Сброс", "#7C2D12") { onReset() })
        row.addView(makeBtn("Отмена", "#475569") { onCancel() })
        row.addView(makeBtn("✓ Готово", "#0284C7") { onSave() })
        addView(row)
    }

    fun updateSelection(label: String, scale: Float) {
        val pct = (scale * 100f).roundToInt()
        infoLabel.text = "$label $pct%"
    }

    private fun makeBtn(label: String, hexColor: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(16, 10, 16, 10)
            maxLines = 1
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = 14f
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = 6 }
        }
}
