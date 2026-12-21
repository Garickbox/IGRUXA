package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.PadButtons
import com.garickbox.igruxa2.catalog.Ps1Buttons
import com.garickbox.igruxa2.gamepad.MultiTouchGamepadView
import com.garickbox.igruxa2.gamepad.Ps1MultiTouchGamepadView
import com.garickbox.igruxa2.input.Port1Mode
import com.garickbox.igruxa2.input.Port1Priority
import com.swordfish.libretrodroid.GLRetroView

class RetroTouchBridge(
    private val context: Context,
    private val rv: GLRetroView,
    system: ConsoleSystem,
    private val onMenu: () -> Unit,
    private val onEditStateChanged: (Boolean) -> Unit,
    private val onSelectionChanged: (String, Float) -> Unit,
) {
    val view: View
    private var prevMask = 0
    private var ps1Pad: Ps1MultiTouchGamepadView? = null
    private var classicPad: MultiTouchGamepadView? = null

    init {
        val isPs1Style = system in setOf(ConsoleSystem.PS1, ConsoleSystem.N64, ConsoleSystem.PSP)
        if (isPs1Style) {
            // igruxa_ui_v12: single cutout-safe menu pill lives in RetroEmulationActivity.
            val pad = Ps1MultiTouchGamepadView(context).apply {
                showMenuPill = false
                onButtonsChanged = { mask ->
                    val port = touchPort()
                    val diff = prevMask xor mask
                    for ((bit, key) in Ps1Buttons.ALL_BITS) {
                        if ((diff and bit) != 0) {
                            rv.sendKeyEvent(if ((mask and bit) != 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, key, port)
                        }
                    }
                    prevMask = mask
                }
                onAnalogChanged = { lx, ly, rx, ry ->
                    val port = touchPort()
                    rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, lx, ly, port)
                    rv.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rx, ry, port)
                }
                onMenuPressed = onMenu
                onEditRequested = { enterEditMode() }
                onEditSelectionChanged = onSelectionChanged
                onAnalogTogglePressed = {
                    val msg = if (toggleAnalog()) "Аналоговые стики: ВКЛ" else "Аналоговые стики: ВЫКЛ"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
                onHiddenScreenTapped = {
                    hideTouchControls = false
                    invalidate()
                }
            }
            ps1Pad = pad
            view = pad
        } else {
            val pad = MultiTouchGamepadView(context).apply {
                showMenuPill = false
                controllerMode = if (system in setOf(ConsoleSystem.SEGA_MD, ConsoleSystem.SNES, ConsoleSystem.ARCADE)) {
                    MultiTouchGamepadView.ControllerMode.SEGA_6BTN
                } else {
                    MultiTouchGamepadView.ControllerMode.NES
                }
                onBitmaskChanged = { prev, next ->
                    val port = touchPort()
                    PadButtons.dispatchDelta(prev, next) { a, k -> rv.sendKeyEvent(a, k, port) }
                }
                onMenuRequested = onMenu
                onEditRequested = { enterEditMode() }
                onEditSelectionChanged = onSelectionChanged
                onHiddenScreenTapped = {
                    hideTouchControls = false
                    invalidate()
                }
            }
            classicPad = pad
            view = pad
        }
    }

    fun enterEditMode() {
        ps1Pad?.enterEditMode()
        classicPad?.enterEditMode()
        onEditStateChanged(true)
        Toast.makeText(context, "Перетаскивайте кнопки; двумя пальцами — размер", Toast.LENGTH_SHORT).show()
    }

    fun exitEditMode(save: Boolean) {
        ps1Pad?.exitEditMode(save)
        classicPad?.exitEditMode(save)
        onEditStateChanged(false)
        Toast.makeText(context, if (save) "Макет сохранён" else "Изменения отменены", Toast.LENGTH_SHORT).show()
    }

    fun scaleSelected(delta: Float) {
        ps1Pad?.adjustSelectedScale(delta)
        classicPad?.adjustSelectedScale(delta)
    }

    fun resetLayout() {
        ps1Pad?.resetCustomLayout()
        classicPad?.resetCustomLayout()
        Toast.makeText(context, "Макет сброшен по умолчанию", Toast.LENGTH_SHORT).show()
    }

    private fun Ps1MultiTouchGamepadView.toggleAnalog(): Boolean {
        val next = !analogVisible
        analogVisible = next
        invalidate()
        return next
    }

    fun hideForGamepad() {
        if (!RetroPlayerRouter.isAutoHideEnabled(context)) return
        ps1Pad?.let { pad ->
            if (!pad.hideTouchControls) {
                pad.hideTouchControls = true
                pad.invalidate()
            }
        }
        classicPad?.let { pad ->
            if (!pad.hideTouchControls) {
                pad.hideTouchControls = true
                pad.invalidate()
            }
        }
    }

    fun showTouchControls() {
        ps1Pad?.let { pad -> pad.hideTouchControls = false; pad.invalidate() }
        classicPad?.let { pad -> pad.hideTouchControls = false; pad.invalidate() }
    }

    private fun touchPort(): Int = RetroPlayerRouter.touchPort()
}
