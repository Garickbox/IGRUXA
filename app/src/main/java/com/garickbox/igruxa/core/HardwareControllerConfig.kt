package com.garickbox.igruxa.core

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

data class GamepadSlot(
    val id: String,
    val title: String,
    val hint: String,
    val targetRetroKey: Int,
    val defaultPhysicalKey: Int
)

object HardwareControllerConfig {

    private const val PREFS = "igruxa_hw_pad_map"
    const val KEY_MENU_ACTION = -999

    val NES_SLOTS = listOf(
        GamepadSlot("nes_a", "A (Прыжок)", "По умолчанию: Крест (✕)", KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_A),
        GamepadSlot("nes_b", "B (Удар / Огонь)", "По умолчанию: Квадрат (□)", KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X),
        GamepadSlot("nes_tb", "Turbo B (Автоогонь B)", "По умолчанию: L1", KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1),
        GamepadSlot("nes_ta", "Turbo A (Автопрыжок A)", "По умолчанию: Треугольник (△)", KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y),
        GamepadSlot("nes_b_alt", "Дубль B (Круг ○)", "По умолчанию: Круг (○)", KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_B),
        GamepadSlot("nes_start", "START", "По умолчанию: Options / Start", KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_START),
        GamepadSlot("nes_select", "SELECT", "По умолчанию: Create / Select / L2", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_SELECT),
        GamepadSlot("nes_menu", "Пауза / Меню", "По умолчанию: Правый стик (R3) или PS", KEY_MENU_ACTION, KeyEvent.KEYCODE_BUTTON_THUMBR),
        GamepadSlot("nes_up", "Крестовина Вверх", "Доп. кнопка (крестовина/стик работают сами)", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP),
        GamepadSlot("nes_down", "Крестовина Вниз", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN),
        GamepadSlot("nes_left", "Крестовина Влево", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT),
        GamepadSlot("nes_right", "Крестовина Вправо", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
    )

    val SEGA_SLOTS = listOf(
        GamepadSlot("md_a", "Sega A", "По умолчанию: Квадрат (□)", KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_X),
        GamepadSlot("md_b", "Sega B", "По умолчанию: Крест (✕)", KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_A),
        GamepadSlot("md_c", "Sega C", "По умолчанию: Круг (○)", KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B),
        GamepadSlot("md_x", "Sega X (6-btn)", "По умолчанию: L1", KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L1),
        GamepadSlot("md_y", "Sega Y (6-btn)", "По умолчанию: Треугольник (△)", KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y),
        GamepadSlot("md_z", "Sega Z (6-btn)", "По умолчанию: R1", KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R1),
        GamepadSlot("md_start", "START", "По умолчанию: Options / Start", KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_START),
        GamepadSlot("md_mode", "MODE", "По умолчанию: Create / Select", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_SELECT),
        GamepadSlot("md_menu", "Пауза / Меню", "По умолчанию: Правый стик (R3) или PS", KEY_MENU_ACTION, KeyEvent.KEYCODE_BUTTON_THUMBR),
        GamepadSlot("md_up", "Крестовина Вверх", "Доп. кнопка (крестовина/стик работают сами)", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP),
        GamepadSlot("md_down", "Крестовина Вниз", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN),
        GamepadSlot("md_left", "Крестовина Влево", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT),
        GamepadSlot("md_right", "Крестовина Вправо", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
    )

    fun slotsFor(system: ConsoleSystem): List<GamepadSlot> =
        if (system == ConsoleSystem.NES) NES_SLOTS else SEGA_SLOTS

    fun getBoundPhysicalKey(context: Context, system: ConsoleSystem, slot: GamepadSlot): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt("${system.id}_${slot.id}", slot.defaultPhysicalKey)
    }

    fun setBinding(context: Context, system: ConsoleSystem, slotId: String, physicalKeyCode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt("${system.id}_$slotId", physicalKeyCode)
            .apply()
    }

    fun resetBindings(context: Context, system: ConsoleSystem) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ed = prefs.edit()
        for (s in slotsFor(system)) {
            ed.remove("${system.id}_${s.id}")
        }
        ed.apply()
    }

    fun resolveKey(context: Context, system: ConsoleSystem, physicalKeyCode: Int): Int? {
        val slots = slotsFor(system)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (slot in slots) {
            val bound = prefs.getInt("${system.id}_${slot.id}", slot.defaultPhysicalKey)
            if (bound == physicalKeyCode) {
                return slot.targetRetroKey
            }
        }
        // Fallback for triggers, Mode/PS, C/Z, and Android TV Generic.kl BUTTON_1..13 mappings
        return when (physicalKeyCode) {
            KeyEvent.KEYCODE_BUTTON_L2 -> KeyEvent.KEYCODE_BUTTON_SELECT
            KeyEvent.KEYCODE_BUTTON_R2 -> KeyEvent.KEYCODE_BUTTON_START
            KeyEvent.KEYCODE_BUTTON_MODE -> KEY_MENU_ACTION
            KeyEvent.KEYCODE_BUTTON_C -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_Z -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_START else KeyEvent.KEYCODE_BUTTON_R1

            // Generic.kl numbered HID buttons (common on Android 9/10/11 TV boxes for DualShock/DualSense/USB pads)
            KeyEvent.KEYCODE_BUTTON_1 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_2 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_3 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_4 -> KeyEvent.KEYCODE_BUTTON_X
            KeyEvent.KEYCODE_BUTTON_5 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_Y else KeyEvent.KEYCODE_BUTTON_L1
            KeyEvent.KEYCODE_BUTTON_6 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_START else KeyEvent.KEYCODE_BUTTON_R1
            KeyEvent.KEYCODE_BUTTON_7 -> KeyEvent.KEYCODE_BUTTON_SELECT
            KeyEvent.KEYCODE_BUTTON_8 -> KeyEvent.KEYCODE_BUTTON_START
            KeyEvent.KEYCODE_BUTTON_9 -> KeyEvent.KEYCODE_BUTTON_SELECT
            KeyEvent.KEYCODE_BUTTON_10 -> KeyEvent.KEYCODE_BUTTON_START
            KeyEvent.KEYCODE_BUTTON_11 -> KeyEvent.KEYCODE_BUTTON_SELECT
            KeyEvent.KEYCODE_BUTTON_12, KeyEvent.KEYCODE_BUTTON_13 -> KEY_MENU_ACTION
            else -> null
        }
    }

    fun isRealControllerDevice(dev: InputDevice?): Boolean {
        if (dev == null || dev.isVirtual) return false
        val src = dev.sources
        val hasGamepad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        val hasJoystick = (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (!hasGamepad && !hasJoystick) return false
        val nameLower = dev.name?.lowercase().orEmpty()
        if (nameLower.contains("fingerprint") ||
            nameLower.contains("uinput") ||
            nameLower.contains("gpio") ||
            nameLower.contains("sensor") ||
            nameLower.contains("touchpad") ||
            nameLower.contains("touchscreen") ||
            nameLower.contains("hdmi") ||
            nameLower.contains("cec")
        ) {
            return false
        }
        if (hasGamepad) return true
        return dev.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
            dev.motionRanges.any { it.axis == MotionEvent.AXIS_X || it.axis == MotionEvent.AXIS_HAT_X }
    }

    fun resolvePlayerPort(dev: InputDevice?): Int {
        if (dev == null) return 0
        val padIds = InputDevice.getDeviceIds().filter { id ->
            isRealControllerDevice(InputDevice.getDevice(id))
        }
        if (padIds.size <= 1) return 0
        val idx = padIds.indexOf(dev.id)
        return if (idx >= 0) idx.coerceIn(0, 1) else ((dev.controllerNumber - 1).coerceIn(0, 1))
    }

    fun getConnectedControllers(): List<String> {
        val names = mutableListOf<String>()
        for (id in InputDevice.getDeviceIds()) {
            val dev = InputDevice.getDevice(id) ?: continue
            if (isRealControllerDevice(dev)) {
                val n = dev.name?.trim().orEmpty()
                if (n.isNotEmpty() && n !in names) {
                    names += n
                }
            }
        }
        return names
    }

    fun formatKeyName(keyCode: Int): String = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> "Кнопка A / ✕"
        KeyEvent.KEYCODE_BUTTON_B -> "Кнопка B / ○"
        KeyEvent.KEYCODE_BUTTON_X -> "Кнопка X / □"
        KeyEvent.KEYCODE_BUTTON_Y -> "Кнопка Y / △"
        KeyEvent.KEYCODE_BUTTON_L1 -> "L1"
        KeyEvent.KEYCODE_BUTTON_R1 -> "R1"
        KeyEvent.KEYCODE_BUTTON_L2 -> "L2"
        KeyEvent.KEYCODE_BUTTON_R2 -> "R2"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3 (Левый стик)"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3 (Правый стик)"
        KeyEvent.KEYCODE_BUTTON_START -> "Start / Options"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "Select / Share"
        KeyEvent.KEYCODE_BUTTON_MODE -> "Mode / Home"
        KeyEvent.KEYCODE_BUTTON_1 -> "HID Кнопка 1 (□)"
        KeyEvent.KEYCODE_BUTTON_2 -> "HID Кнопка 2 (✕)"
        KeyEvent.KEYCODE_BUTTON_3 -> "HID Кнопка 3 (○)"
        KeyEvent.KEYCODE_BUTTON_4 -> "HID Кнопка 4 (△)"
        KeyEvent.KEYCODE_BUTTON_5 -> "HID Кнопка 5 (L1)"
        KeyEvent.KEYCODE_BUTTON_6 -> "HID Кнопка 6 (R1)"
        KeyEvent.KEYCODE_BUTTON_7 -> "HID Кнопка 7 (L2)"
        KeyEvent.KEYCODE_BUTTON_8 -> "HID Кнопка 8 (R2)"
        KeyEvent.KEYCODE_BUTTON_9 -> "HID Кнопка 9 (Select)"
        KeyEvent.KEYCODE_BUTTON_10 -> "HID Кнопка 10 (Start)"
        KeyEvent.KEYCODE_BUTTON_11 -> "HID Кнопка 11 (L3)"
        KeyEvent.KEYCODE_BUTTON_12 -> "HID Кнопка 12 (R3)"
        KeyEvent.KEYCODE_BUTTON_13 -> "HID Кнопка 13 (Меню)"
        KeyEvent.KEYCODE_DPAD_UP -> "Крестовина Вверх"
        KeyEvent.KEYCODE_DPAD_DOWN -> "Крестовина Вниз"
        KeyEvent.KEYCODE_DPAD_LEFT -> "Крестовина Влево"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "Крестовина Вправо"
        else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
    }
}
