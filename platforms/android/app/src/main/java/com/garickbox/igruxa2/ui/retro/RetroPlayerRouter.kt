package com.garickbox.igruxa2.ui.retro

import android.content.Context
import androidx.core.content.edit
import com.garickbox.igruxa2.input.Port1Mode
import com.garickbox.igruxa2.input.Port1Priority

object RetroPlayerRouter {
    private const val PREFS = "igruxa_retro_input"
    private const val KEY_AUTO_HIDE = "auto_hide_touch_on_pad"

    private val padOrder = mutableListOf<Int>()
    private var swapped = false

    fun reset() {
        padOrder.clear()
        swapped = false
    }

    fun isAutoHideEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_HIDE, true)

    fun toggleAutoHide(context: Context): Boolean {
        val next = !isAutoHideEnabled(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(KEY_AUTO_HIDE, next)
        }
        return next
    }

    fun swapPlayers(): Boolean {
        swapped = !swapped
        return swapped
    }

    fun isSwapped(): Boolean = swapped

    fun playersLabel(): String = when {
        Port1Priority.current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2 ->
            if (swapped) "Экран=И2 / Пад=И1" else "Экран=И1 / Пад=И2"
        swapped -> "И1 ↔ И2 (смена)"
        else -> "Авто (И1 / И2)"
    }

    fun touchPort(): Int {
        val base = if (Port1Priority.current.value == Port1Mode.PHYSICAL_P1_TOUCH_P2) 1 else 0
        return if (swapped) 1 - base else base
    }

    fun portForDevice(deviceId: Int): Int {
        if (Port1Priority.current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2) {
            return if (swapped) 0 else 1
        }
        val idx = padOrder.indexOf(deviceId).let { existing ->
            if (existing >= 0) existing
            else {
                padOrder.add(deviceId)
                padOrder.lastIndex
            }
        }
        val basePort = (idx % 2)
        return if (swapped) 1 - basePort else basePort
    }

    fun connectedPadCount(): Int = padOrder.size
}
