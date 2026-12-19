package com.garickbox.igruxa2.input

import android.content.Context
import android.view.InputDevice
import androidx.compose.runtime.mutableStateOf
import java.util.concurrent.ConcurrentHashMap

enum class Port1Mode(
    val id: String,
    val shortLabel: String,
    val label: String,
    val description: String,
) {
    PHYSICAL_1P(
        id = "physical_1p",
        shortLabel = "Порт 1 и 2: Физические ✓",
        label = "Физические геймпады = Порт 1 и Порт 2 (Рекомендуется)",
        description = "1-й BT/USB геймпад = Игрок 1, 2-й BT/USB геймпад = Игрок 2.",
    ),
    PHYSICAL_P1_TOUCH_P2(
        id = "phys1_touch2",
        shortLabel = "Порт 1: BT · Порт 2: Экран",
        label = "Физический = Порт 1 · Экранный = Порт 2",
        description = "1-й внешний геймпад — Игрок 1, экранные кнопки / 2-й геймпад — Игрок 2.",
    ),
    TOUCH_P1_PHYSICAL_P2(
        id = "touch1_phys2",
        shortLabel = "Порт 1: Экран · Порт 2: BT",
        label = "Экранный = Порт 1 · Физический = Порт 2",
        description = "Экранный геймпад занимает Порт 1, внешний физический играет за Игрока 2.",
    ),
    SWAP_PHYSICAL(
        id = "swap_phys",
        shortLabel = "Порт 1: 2-й геймпад ↔",
        label = "Поменять 2 физических геймпада (№2 = Порт 1)",
        description = "Второй подключённый физический геймпад становится Игроком 1.",
    );

    fun next(): Port1Mode {
        val list = entries
        return list[(list.indexOf(this) + 1) % list.size]
    }

    companion object {
        fun fromId(id: String?): Port1Mode = entries.firstOrNull { it.id == id } ?: PHYSICAL_1P
    }
}

object Port1Priority {
    private const val PREF_KEY = "igruxa_port1_mode_v2"
    private val physicalPadCache = ConcurrentHashMap<Int, Boolean>()
    val current = mutableStateOf(Port1Mode.PHYSICAL_1P)

    fun load(context: Context) {
        val prefs = com.garickbox.igruxa2.runtime.MainActivityRuntime.prefs
        val raw = runCatching { prefs.getString(PREF_KEY, null) }.getOrNull()
        current.value = Port1Mode.fromId(raw)
    }

    fun set(mode: Port1Mode) {
        current.value = mode
        runCatching {
            com.garickbox.igruxa2.runtime.MainActivityRuntime.prefs.edit()
                .putString(PREF_KEY, mode.id)
                .apply()
        }
        PadRouter.reset()
    }

    fun cycle(): Port1Mode {
        val next = current.value.next()
        set(next)
        return next
    }

    fun isTouchPrimary(): Boolean = current.value == Port1Mode.TOUCH_P1_PHYSICAL_P2

    /** Maps raw slot (0..7) according to selected 4-mode Port1Priority. */
    fun applyToSlot(rawSlot: Int, isPhysical: Boolean): Int {
        return when (current.value) {
            Port1Mode.PHYSICAL_1P, Port1Mode.PHYSICAL_P1_TOUCH_P2 -> rawSlot
            Port1Mode.TOUCH_P1_PHYSICAL_P2 -> if (isPhysical && rawSlot < 7) rawSlot + 1 else rawSlot
            Port1Mode.SWAP_PHYSICAL -> when (rawSlot) {
                0 -> 1
                1 -> 0
                else -> rawSlot
            }
        }
    }

    fun clearDeviceCache() {
        physicalPadCache.clear()
    }

    fun forgetCachedDevice(deviceId: Int) {
        physicalPadCache.remove(deviceId)
    }

    fun isPhysicalPadCached(deviceId: Int): Boolean {
        if (deviceId < 0) return false
        return physicalPadCache[deviceId] ?: isPhysicalPad(deviceId).also { physicalPadCache[deviceId] = it }
    }

    fun isPhysicalPad(deviceId: Int): Boolean {
        if (deviceId < 0) return false
        val dev = InputDevice.getDevice(deviceId) ?: return false
        if (dev.isVirtual) return false
        val src = dev.sources
        return (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }
}
