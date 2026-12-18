package com.garickbox.igruxa2.ui.tv

import android.view.KeyEvent

object TvInputHandler {
    enum class Action { TOGGLE_HUD, CYCLE_ASPECT, DISCONNECT, NONE }

    fun resolve(keyCode: Int): Action = when (keyCode) {
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_DPAD_CENTER -> Action.TOGGLE_HUD
        KeyEvent.KEYCODE_MEDIA_TOP_MENU, KeyEvent.KEYCODE_GUIDE -> Action.CYCLE_ASPECT
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> Action.DISCONNECT
        else -> Action.NONE
    }
}
