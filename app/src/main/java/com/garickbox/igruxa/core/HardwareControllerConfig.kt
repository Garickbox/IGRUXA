package com.garickbox.igruxa.core

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs

enum class Port1Priority(
    val id: String,
    val shortLabel: String,
    val label: String,
    val description: String
) {
    PHYSICAL_1P(
        id = "physical_1p",
        shortLabel = "Порт 1 и 2: Физические ✓",
        label = "Физические геймпады = Порт 1 и Порт 2 (Рекомендуется)",
        description = "1-й BT/USB геймпад = Игрок 1, 2-й BT/USB геймпад = Игрок 2. Можно играть вдвоём на двух геймпадах!"
    ),
    PHYSICAL_P1_TOUCH_P2(
        id = "phys1_touch2",
        shortLabel = "Порт 1: BT · Порт 2: Экран",
        label = "Физический = Порт 1 · Экранный = Порт 2",
        description = "1-й внешний геймпад — Игрок 1, экранные кнопки (или 2-й BT геймпад) — Игрок 2."
    ),
    TOUCH_P1_PHYSICAL_P2(
        id = "touch1_phys2",
        shortLabel = "Порт 1: Экран · Порт 2: BT",
        label = "Экранный = Порт 1 · Физический = Порт 2",
        description = "Телефонный/экранный геймпад занимает Порт 1, внешний геймпад подключается как Игрок 2."
    ),
    SWAP_PHYSICAL(
        id = "swap_phys",
        shortLabel = "Порт 1: 2-й геймпад ↔",
        label = "Поменять 2 физических геймпада (№2 = Порт 1)",
        description = "Если подключено два физических геймпада по BT/USB — второй становится Игроком 1."
    );

    fun next(): Port1Priority {
        val list = entries
        return list[(list.indexOf(this) + 1) % list.size]
    }

    companion object {
        fun fromId(id: String?): Port1Priority =
            entries.firstOrNull { it.id == id } ?: PHYSICAL_1P
    }
}

data class GamepadSlot(
    val id: String,
    val title: String,
    val hint: String,
    val targetRetroKey: Int,
    val defaultPhysicalKey: Int
)

object HardwareControllerConfig {

    private const val PREFS = "igruxa_hw_pad_map"
    private const val PORT_PREF_KEY = "port1_priority_mode_v2"
    private const val PS1_DUALSHOCK_PREF_KEY = "ps1_dualshock_enabled_v1"
    const val KEY_MENU_ACTION = -999
    private const val SCAN_TOKEN_OFFSET = 10000

    // Tracks verified real physical controllers in order of actual input so virtual/custom/CEC devices never steal Port 0.
    private val activeControllerKeys = mutableListOf<String>()

    @Volatile
    private var selectDown = false
    @Volatile
    private var startDown = false

    fun resetActivePorts() {
        synchronized(activeControllerKeys) {
            activeControllerKeys.clear()
        }
        resetMenuChord()
    }

    fun resetMenuChord() {
        selectDown = false
        startDown = false
    }

    fun isDedicatedPsOrModeKey(event: KeyEvent): Boolean {
        return event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE ||
            event.keyCode == KeyEvent.KEYCODE_BUTTON_13 ||
            event.scanCode == 316
    }

    fun checkMenuChord(context: Context, system: ConsoleSystem, event: KeyEvent): Boolean {
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false
        val isCtrl = isRealControllerDevice(event.device) || KeyEvent.isGamepadButton(event.keyCode)
        if (!isCtrl) return false

        val resolved = resolveKey(context, system, event.keyCode, event.scanCode)
        val isSelect = event.keyCode == KeyEvent.KEYCODE_BUTTON_SELECT ||
            event.scanCode == 314 ||
            resolved == KeyEvent.KEYCODE_BUTTON_SELECT
        val isStart = event.keyCode == KeyEvent.KEYCODE_BUTTON_START ||
            event.scanCode == 315 ||
            resolved == KeyEvent.KEYCODE_BUTTON_START

        val down = action == KeyEvent.ACTION_DOWN
        if (isSelect) selectDown = down
        if (isStart) startDown = down
        return down && event.repeatCount == 0 && (isSelect || isStart) && selectDown && startDown
    }

    fun getPort1Priority(context: Context): Port1Priority {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PORT_PREF_KEY, null)
        return Port1Priority.fromId(raw)
    }

    fun setPort1Priority(context: Context, mode: Port1Priority) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(PORT_PREF_KEY, mode.id).apply()
        resetActivePorts()
    }

    fun isPs1DualShockEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PS1_DUALSHOCK_PREF_KEY, true)

    fun setPs1DualShockEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(PS1_DUALSHOCK_PREF_KEY, enabled).apply()
    }

    fun resolveTouchPort(context: Context): Int = when (getPort1Priority(context)) {
        Port1Priority.PHYSICAL_P1_TOUCH_P2 -> 1
        Port1Priority.PHYSICAL_1P,
        Port1Priority.TOUCH_P1_PHYSICAL_P2,
        Port1Priority.SWAP_PHYSICAL -> 0
    }

    fun scanCodeToToken(scanCode: Int): Int = -(scanCode + SCAN_TOKEN_OFFSET)

    fun eventToBindToken(keyCode: Int, scanCode: Int): Int =
        if (keyCode != KeyEvent.KEYCODE_UNKNOWN) keyCode else if (scanCode > 0) scanCodeToToken(scanCode) else 0

    val NES_SLOTS = listOf(
        GamepadSlot("nes_a", "A (Прыжок)", "По умолчанию: Крест (✕)", KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_A),
        GamepadSlot("nes_b", "B (Удар / Огонь)", "По умолчанию: Квадрат (□)", KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X),
        GamepadSlot("nes_tb", "Turbo B (Автоогонь B)", "По умолчанию: L1", KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1),
        GamepadSlot("nes_ta", "Turbo A (Автопрыжок A)", "По умолчанию: Треугольник (△)", KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y),
        GamepadSlot("nes_b_alt", "Дубль B (Круг ○)", "По умолчанию: Круг (○)", KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_B),
        GamepadSlot("nes_start", "START", "По умолчанию: Options / Start", KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_START),
        GamepadSlot("nes_select", "SELECT", "По умолчанию: Create / Select / L2", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_SELECT),
        GamepadSlot("nes_menu", "Пауза / Меню", "По умолчанию: PS / R3 / Select+Start", KEY_MENU_ACTION, KeyEvent.KEYCODE_BUTTON_THUMBR),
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
        GamepadSlot("md_menu", "Пауза / Меню", "По умолчанию: PS / R3 / Select+Start", KEY_MENU_ACTION, KeyEvent.KEYCODE_BUTTON_THUMBR),
        GamepadSlot("md_up", "Крестовина Вверх", "Доп. кнопка (крестовина/стик работают сами)", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP),
        GamepadSlot("md_down", "Крестовина Вниз", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN),
        GamepadSlot("md_left", "Крестовина Влево", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT),
        GamepadSlot("md_right", "Крестовина Вправо", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
    )

    val PS1_SLOTS = listOf(
        GamepadSlot("ps1_cross", "✕ Крест (Cross)", "По умолчанию: Юг / A (✕)", KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_A),
        GamepadSlot("ps1_circle", "○ Круг (Circle)", "По умолчанию: Восток / B (○)", KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B),
        GamepadSlot("ps1_square", "□ Квадрат (Square)", "По умолчанию: Запад / X (□)", KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_X),
        GamepadSlot("ps1_triangle", "△ Треугольник (Triangle)", "По умолчанию: Север / Y (△)", KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y),
        GamepadSlot("ps1_l1", "L1", "По умолчанию: L1", KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L1),
        GamepadSlot("ps1_r1", "R1", "По умолчанию: R1", KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R1),
        GamepadSlot("ps1_l2", "L2", "По умолчанию: L2", KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_L2),
        GamepadSlot("ps1_r2", "R2", "По умолчанию: R2", KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_R2),
        GamepadSlot("ps1_l3", "L3 (Левый стик)", "По умолчанию: L3", KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBL),
        GamepadSlot("ps1_r3", "R3 (Правый стик)", "По умолчанию: R3", KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_THUMBR),
        GamepadSlot("ps1_start", "START", "По умолчанию: Options / Start", KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_START),
        GamepadSlot("ps1_select", "SELECT", "По умолчанию: Create / Select", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_SELECT),
        GamepadSlot("ps1_menu", "Пауза / Меню", "По умолчанию: PS / Mode", KEY_MENU_ACTION, KeyEvent.KEYCODE_BUTTON_MODE),
        GamepadSlot("ps1_up", "Крестовина Вверх", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP),
        GamepadSlot("ps1_down", "Крестовина Вниз", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN),
        GamepadSlot("ps1_left", "Крестовина Влево", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT),
        GamepadSlot("ps1_right", "Крестовина Вправо", "Доп. кнопка", KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
    )

    val PS2_SLOTS = PS1_SLOTS.map { slot ->
        slot.copy(id = slot.id.replaceFirst("ps1_", "ps2_"))
    }

    fun slotsFor(system: ConsoleSystem): List<GamepadSlot> = when (system) {
        ConsoleSystem.NES -> NES_SLOTS
        ConsoleSystem.SEGA_MD -> SEGA_SLOTS
        ConsoleSystem.PS1 -> PS1_SLOTS
        ConsoleSystem.PS2 -> PS2_SLOTS
    }

    fun getBoundPhysicalKey(context: Context, system: ConsoleSystem, slot: GamepadSlot): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt("${system.id}_${slot.id}", slot.defaultPhysicalKey)
    }

    fun setBinding(context: Context, system: ConsoleSystem, slotId: String, physicalToken: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt("${system.id}_$slotId", physicalToken)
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

    fun resolveKey(
        context: Context,
        system: ConsoleSystem,
        physicalKeyCode: Int,
        scanCode: Int = 0
    ): Int? {
        val slots = slotsFor(system)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val scanTok = if (scanCode > 0) scanCodeToToken(scanCode) else 0

        for (slot in slots) {
            val bound = prefs.getInt("${system.id}_${slot.id}", slot.defaultPhysicalKey)
            if (physicalKeyCode != KeyEvent.KEYCODE_UNKNOWN && bound == physicalKeyCode) {
                return slot.targetRetroKey
            }
            if (scanTok != 0 && bound == scanTok) {
                return slot.targetRetroKey
            }
        }

        if (physicalKeyCode != KeyEvent.KEYCODE_UNKNOWN) {
            resolveStandardKeyFallback(system, physicalKeyCode)?.let { return it }
        }
        if (scanCode > 0) {
            resolveScanCodeFallback(system, scanCode)?.let { return it }
        }
        return null
    }

    private fun resolveStandardKeyFallback(system: ConsoleSystem, keyCode: Int): Int? {
        if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> KeyEvent.KEYCODE_DPAD_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
                KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B // Android A -> PS Cross (RetroPad South=B)
                KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A // Android B -> PS Circle (RetroPad East=A)
                KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y // Android X -> PS Square (RetroPad West=Y)
                KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X // Android Y -> PS Triangle (RetroPad North=X)
                KeyEvent.KEYCODE_BUTTON_L1 -> KeyEvent.KEYCODE_BUTTON_L1
                KeyEvent.KEYCODE_BUTTON_R1 -> KeyEvent.KEYCODE_BUTTON_R1
                KeyEvent.KEYCODE_BUTTON_L2 -> KeyEvent.KEYCODE_BUTTON_L2
                KeyEvent.KEYCODE_BUTTON_R2 -> KeyEvent.KEYCODE_BUTTON_R2
                KeyEvent.KEYCODE_BUTTON_THUMBL -> KeyEvent.KEYCODE_BUTTON_THUMBL
                KeyEvent.KEYCODE_BUTTON_THUMBR -> KeyEvent.KEYCODE_BUTTON_THUMBR
                KeyEvent.KEYCODE_BUTTON_START -> KeyEvent.KEYCODE_BUTTON_START
                KeyEvent.KEYCODE_BUTTON_SELECT -> KeyEvent.KEYCODE_BUTTON_SELECT
                KeyEvent.KEYCODE_BUTTON_MODE -> KEY_MENU_ACTION
                KeyEvent.KEYCODE_BUTTON_1 -> KeyEvent.KEYCODE_BUTTON_Y
                KeyEvent.KEYCODE_BUTTON_2 -> KeyEvent.KEYCODE_BUTTON_B
                KeyEvent.KEYCODE_BUTTON_3 -> KeyEvent.KEYCODE_BUTTON_A
                KeyEvent.KEYCODE_BUTTON_4 -> KeyEvent.KEYCODE_BUTTON_X
                KeyEvent.KEYCODE_BUTTON_5 -> KeyEvent.KEYCODE_BUTTON_L1
                KeyEvent.KEYCODE_BUTTON_6 -> KeyEvent.KEYCODE_BUTTON_R1
                KeyEvent.KEYCODE_BUTTON_7 -> KeyEvent.KEYCODE_BUTTON_L2
                KeyEvent.KEYCODE_BUTTON_8 -> KeyEvent.KEYCODE_BUTTON_R2
                KeyEvent.KEYCODE_BUTTON_9 -> KeyEvent.KEYCODE_BUTTON_SELECT
                KeyEvent.KEYCODE_BUTTON_10 -> KeyEvent.KEYCODE_BUTTON_START
                KeyEvent.KEYCODE_BUTTON_11 -> KeyEvent.KEYCODE_BUTTON_THUMBL
                KeyEvent.KEYCODE_BUTTON_12 -> KeyEvent.KEYCODE_BUTTON_THUMBR
                KeyEvent.KEYCODE_BUTTON_13 -> KEY_MENU_ACTION
                else -> null
            }
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_L2 -> KeyEvent.KEYCODE_BUTTON_SELECT
            KeyEvent.KEYCODE_BUTTON_R2 -> KeyEvent.KEYCODE_BUTTON_START
            KeyEvent.KEYCODE_BUTTON_MODE -> KEY_MENU_ACTION
            KeyEvent.KEYCODE_BUTTON_C -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_Z -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_START else KeyEvent.KEYCODE_BUTTON_R1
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
            KeyEvent.KEYCODE_BUTTON_12,
            KeyEvent.KEYCODE_BUTTON_13,
            KeyEvent.KEYCODE_BUTTON_14 -> KEY_MENU_ACTION
            KeyEvent.KEYCODE_BUTTON_15 -> KeyEvent.KEYCODE_BUTTON_SELECT
            KeyEvent.KEYCODE_BUTTON_16 -> KeyEvent.KEYCODE_BUTTON_START
            else -> null
        }
    }

    private fun resolveScanCodeFallback(system: ConsoleSystem, scanCode: Int): Int? {
        if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
            return when (scanCode) {
                304 -> KeyEvent.KEYCODE_BUTTON_B // Cross
                305 -> KeyEvent.KEYCODE_BUTTON_A // Circle
                307 -> KeyEvent.KEYCODE_BUTTON_X // Triangle
                308 -> KeyEvent.KEYCODE_BUTTON_Y // Square
                310 -> KeyEvent.KEYCODE_BUTTON_L1
                311 -> KeyEvent.KEYCODE_BUTTON_R1
                312 -> KeyEvent.KEYCODE_BUTTON_L2
                313 -> KeyEvent.KEYCODE_BUTTON_R2
                314 -> KeyEvent.KEYCODE_BUTTON_SELECT
                315 -> KeyEvent.KEYCODE_BUTTON_START
                316 -> KEY_MENU_ACTION
                317 -> KeyEvent.KEYCODE_BUTTON_THUMBL
                318 -> KeyEvent.KEYCODE_BUTTON_THUMBR
                else -> null
            }
        }
        return when (scanCode) {
            304 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_Y
            305 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_B
            306 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A
            307 -> KeyEvent.KEYCODE_BUTTON_X
            308 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_Y else KeyEvent.KEYCODE_BUTTON_L1
            309 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_START else KeyEvent.KEYCODE_BUTTON_R1
            310 -> KeyEvent.KEYCODE_BUTTON_SELECT
            311 -> KeyEvent.KEYCODE_BUTTON_START
            312 -> KeyEvent.KEYCODE_BUTTON_SELECT
            313 -> KeyEvent.KEYCODE_BUTTON_START
            314 -> KeyEvent.KEYCODE_BUTTON_SELECT
            315 -> KeyEvent.KEYCODE_BUTTON_START
            316 -> KEY_MENU_ACTION
            317 -> KeyEvent.KEYCODE_BUTTON_SELECT
            318 -> KEY_MENU_ACTION
            288 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_Y
            289 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_B
            290 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A
            291 -> KeyEvent.KEYCODE_BUTTON_X
            292 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_Y else KeyEvent.KEYCODE_BUTTON_L1
            293 -> if (system == ConsoleSystem.NES) KeyEvent.KEYCODE_BUTTON_START else KeyEvent.KEYCODE_BUTTON_R1
            294 -> KeyEvent.KEYCODE_BUTTON_SELECT
            295 -> KeyEvent.KEYCODE_BUTTON_START
            296 -> KeyEvent.KEYCODE_BUTTON_SELECT
            297 -> KeyEvent.KEYCODE_BUTTON_START
            298 -> KeyEvent.KEYCODE_BUTTON_SELECT
            299, 300, 301 -> KEY_MENU_ACTION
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
            nameLower.contains("imu") ||
            nameLower.contains("touchpad") ||
            nameLower.contains("touchscreen") ||
            nameLower.contains("hdmi") ||
            nameLower.contains("cec") ||
            nameLower.contains("remote") ||
            nameLower.contains("ir_") ||
            nameLower.contains("keypad") ||
            nameLower.contains("custom") ||
            nameLower.contains("virtual") ||
            nameLower.contains("qwerty") ||
            nameLower.contains("mouse")
        ) {
            return false
        }
        if (hasGamepad) return true
        return dev.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
            dev.motionRanges.any {
                it.axis == MotionEvent.AXIS_X ||
                    it.axis == MotionEvent.AXIS_HAT_X ||
                    abs(it.max - it.min) > 0f
            }
    }

    /**
     * Resolves player port (0 = Player 1, 1 = Player 2) according to Port1Priority.
     * Only verified real BT/USB controllers are registered in order so virtual/custom/CEC sub-devices
     * never steal Port 0, while a 2nd real gamepad cleanly receives Port 1 (Player 2).
     */
    fun resolvePlayerPort(context: Context, dev: InputDevice?): Int {
        val mode = getPort1Priority(context)
        if (dev == null || !isRealControllerDevice(dev)) {
            return if (mode == Port1Priority.TOUCH_P1_PHYSICAL_P2) 1 else 0
        }
        val identity = dev.descriptor?.takeIf { it.isNotBlank() }
            ?: "${dev.id}:${dev.vendorId}:${dev.productId}:${dev.name}"
        val idx = synchronized(activeControllerKeys) {
            val existing = activeControllerKeys.indexOf(identity)
            if (existing >= 0) {
                existing.coerceIn(0, 1)
            } else if (activeControllerKeys.size < 2) {
                activeControllerKeys.add(identity)
                (activeControllerKeys.size - 1).coerceIn(0, 1)
            } else {
                // Keep extra unknown input routing on Port 1 rather than overwriting Player 1
                1
            }
        }
        return when (mode) {
            Port1Priority.PHYSICAL_1P -> idx
            Port1Priority.PHYSICAL_P1_TOUCH_P2 -> idx
            Port1Priority.TOUCH_P1_PHYSICAL_P2 -> 1
            Port1Priority.SWAP_PHYSICAL -> if (activeControllerKeys.size >= 2) (1 - idx) else 0
        }
    }

    fun getConnectedControllers(): List<String> {
        val names = mutableListOf<String>()
        val seenIds = mutableSetOf<Int>()
        for (id in InputDevice.getDeviceIds()) {
            if (!seenIds.add(id)) continue
            val dev = InputDevice.getDevice(id) ?: continue
            if (isRealControllerDevice(dev)) {
                val baseName = dev.name?.trim().orEmpty()
                if (baseName.isNotEmpty()) {
                    val sameCount = names.count { it == baseName || it.startsWith("$baseName (#") }
                    names += if (sameCount == 0) baseName else "$baseName (#${sameCount + 1})"
                }
            }
        }
        return names
    }

    fun formatKeyName(token: Int): String {
        if (token <= -SCAN_TOKEN_OFFSET) {
            val scan = -token - SCAN_TOKEN_OFFSET
            return "Скан-код $scan (0x${scan.toString(16)})"
        }
        return when (token) {
            KeyEvent.KEYCODE_BUTTON_A -> "Кнопка A / ✕"
            KeyEvent.KEYCODE_BUTTON_B -> "Кнопка B / ○"
            KeyEvent.KEYCODE_BUTTON_X -> "Кнопка X / □"
            KeyEvent.KEYCODE_BUTTON_Y -> "Кнопка Y / △"
            KeyEvent.KEYCODE_BUTTON_C -> "Кнопка C"
            KeyEvent.KEYCODE_BUTTON_Z -> "Кнопка Z"
            KeyEvent.KEYCODE_BUTTON_L1 -> "L1"
            KeyEvent.KEYCODE_BUTTON_R1 -> "R1"
            KeyEvent.KEYCODE_BUTTON_L2 -> "L2"
            KeyEvent.KEYCODE_BUTTON_R2 -> "R2"
            KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3 (Левый стик)"
            KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3 (Правый стик)"
            KeyEvent.KEYCODE_BUTTON_START -> "Start / Options"
            KeyEvent.KEYCODE_BUTTON_SELECT -> "Select / Create"
            KeyEvent.KEYCODE_BUTTON_MODE -> "Mode / PS / Home"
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
            KeyEvent.KEYCODE_BUTTON_13 -> "HID Кнопка 13 (PS)"
            KeyEvent.KEYCODE_BUTTON_14 -> "HID Кнопка 14 (Тачпад)"
            KeyEvent.KEYCODE_BUTTON_15 -> "HID Кнопка 15"
            KeyEvent.KEYCODE_BUTTON_16 -> "HID Кнопка 16"
            KeyEvent.KEYCODE_DPAD_UP -> "Крестовина Вверх"
            KeyEvent.KEYCODE_DPAD_DOWN -> "Крестовина Вниз"
            KeyEvent.KEYCODE_DPAD_LEFT -> "Крестовина Влево"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "Крестовина Вправо"
            KeyEvent.KEYCODE_DPAD_CENTER -> "Центр крестовины / OK"
            else -> KeyEvent.keyCodeToString(token).removePrefix("KEYCODE_")
        }
    }
}
