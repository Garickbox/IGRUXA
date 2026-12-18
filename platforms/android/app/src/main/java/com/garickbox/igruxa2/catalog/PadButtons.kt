package com.garickbox.igruxa2.catalog

import android.view.KeyEvent

object PadButtons {
    const val BIT_UP = 1 shl 0
    const val BIT_DOWN = 1 shl 1
    const val BIT_LEFT = 1 shl 2
    const val BIT_RIGHT = 1 shl 3
    const val BIT_PRIMARY_B = 1 shl 4
    const val BIT_PRIMARY_A = 1 shl 5
    const val BIT_EXTRA_1 = 1 shl 6
    const val BIT_EXTRA_2 = 1 shl 7
    const val BIT_EXTRA_3 = 1 shl 8
    const val BIT_EXTRA_4 = 1 shl 9
    const val BIT_START = 1 shl 10
    const val BIT_SELECT = 1 shl 11
    const val BIT_MENU = 1 shl 12
    const val BIT_EDIT = 1 shl 13
    const val RETRO_DEVICE_MDPAD_3B = 257
    const val RETRO_DEVICE_MDPAD_6B = 513

    private val BIT_TO_ANDROID_KEY = arrayOf(
        BIT_UP to KeyEvent.KEYCODE_DPAD_UP,
        BIT_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
        BIT_LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
        BIT_RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        BIT_PRIMARY_B to KeyEvent.KEYCODE_BUTTON_B,
        BIT_PRIMARY_A to KeyEvent.KEYCODE_BUTTON_A,
        BIT_EXTRA_1 to KeyEvent.KEYCODE_BUTTON_Y,
        BIT_EXTRA_2 to KeyEvent.KEYCODE_BUTTON_L1,
        BIT_EXTRA_3 to KeyEvent.KEYCODE_BUTTON_X,
        BIT_EXTRA_4 to KeyEvent.KEYCODE_BUTTON_R1,
        BIT_START to KeyEvent.KEYCODE_BUTTON_START,
        BIT_SELECT to KeyEvent.KEYCODE_BUTTON_SELECT,
    )

    fun dispatchDelta(prevMask: Int, newMask: Int, sendKey: (action: Int, keyCode: Int) -> Unit) {
        val diff = prevMask xor newMask
        if (diff == 0) return
        for ((bit, key) in BIT_TO_ANDROID_KEY) {
            if ((diff and bit) != 0) {
                sendKey(if ((newMask and bit) != 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, key)
            }
        }
    }
}

object Ps1Buttons {
    const val BIT_UP = 1 shl 0
    const val BIT_DOWN = 1 shl 1
    const val BIT_LEFT = 1 shl 2
    const val BIT_RIGHT = 1 shl 3
    const val BIT_CROSS = 1 shl 4
    const val BIT_CIRCLE = 1 shl 5
    const val BIT_SQUARE = 1 shl 6
    const val BIT_TRIANGLE = 1 shl 7
    const val BIT_L1 = 1 shl 8
    const val BIT_R1 = 1 shl 9
    const val BIT_L2 = 1 shl 10
    const val BIT_R2 = 1 shl 11
    const val BIT_SELECT = 1 shl 12
    const val BIT_START = 1 shl 13
    const val BIT_L3 = 1 shl 14
    const val BIT_R3 = 1 shl 15
    const val RETRO_DEVICE_PS1_ANALOG = 261
    const val RETRO_DEVICE_PS1_DUALSHOCK = 517

    val ALL_BITS: List<Pair<Int, Int>> = listOf(
        BIT_UP to KeyEvent.KEYCODE_DPAD_UP,
        BIT_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
        BIT_LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
        BIT_RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        BIT_CROSS to KeyEvent.KEYCODE_BUTTON_B,
        BIT_CIRCLE to KeyEvent.KEYCODE_BUTTON_A,
        BIT_SQUARE to KeyEvent.KEYCODE_BUTTON_Y,
        BIT_TRIANGLE to KeyEvent.KEYCODE_BUTTON_X,
        BIT_L1 to KeyEvent.KEYCODE_BUTTON_L1,
        BIT_R1 to KeyEvent.KEYCODE_BUTTON_R1,
        BIT_L2 to KeyEvent.KEYCODE_BUTTON_L2,
        BIT_R2 to KeyEvent.KEYCODE_BUTTON_R2,
        BIT_SELECT to KeyEvent.KEYCODE_BUTTON_SELECT,
        BIT_START to KeyEvent.KEYCODE_BUTTON_START,
        BIT_L3 to KeyEvent.KEYCODE_BUTTON_THUMBL,
        BIT_R3 to KeyEvent.KEYCODE_BUTTON_THUMBR,
    )
}
