package com.garickbox.igruxa2.ui.tv

import android.view.KeyEvent

object TvInputHandler {
    enum class Action { OPEN_HUD, CLOSE_HUD, CYCLE_ASPECT, NONE }

    fun resolve(keyCode: Int, hudVisible: Boolean): Action {
        if (hudVisible) {
            return when (keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> Action.CLOSE_HUD
                else -> Action.NONE
            }
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> Action.OPEN_HUD
            KeyEvent.KEYCODE_MEDIA_TOP_MENU, KeyEvent.KEYCODE_GUIDE -> Action.CYCLE_ASPECT
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> Action.OPEN_HUD
            else -> Action.NONE
        }
    }
}
