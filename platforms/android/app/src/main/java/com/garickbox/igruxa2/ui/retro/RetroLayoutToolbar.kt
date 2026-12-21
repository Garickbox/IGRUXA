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

// igruxa_ui_v12: proper dp scaling across all screens and DPIs.
class RetroLayoutToolbar(
    context: Context,
    private val onScaleDelta: (Float) -> Unit,
    private val onReset: () -> Unit,
    private val onCancel: () -> Unit,
    private val onSave: () -> Unit,
) : HorizontalScrollView(context) {

    private val infoLabel: TextView

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    init {
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
        background = GradientDrawable().apply {
            setColor(Color.argb(240, 15, 23, 42))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1).coerceAtLeast(2), Color.parseColor("#38BDF8"))
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        infoLabel = TextView(context).apply {
            text = "МАКЕТ: тащите"
            textSize = 11f
            setTextColor(Color.parseColor("#E0F2FE"))
            setPadding(dp(4), 0, dp(8), 0)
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
            setPadding(dp(10), dp(6), dp(10), dp(6))
            maxLines = 1
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = dp(9).toFloat()
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(4) }
        }
}
