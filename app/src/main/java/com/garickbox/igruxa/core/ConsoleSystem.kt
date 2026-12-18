package com.garickbox.igruxa.core

import android.view.KeyEvent

enum class ConsoleSystem(
    val id: String,
    val displayName: String,
    val shortTitle: String,
    val badge: String,
    val coreSoName: String,
    val accentHex: String,
    val extensions: Set<String>
) {
    NES(
        id = "nes",
        displayName = "8-Bit Dendy / NES",
        shortTitle = "8-BIT",
        badge = "8-BIT",
        coreSoName = "libfceumm.so",
        accentHex = "#E03E2D",
        extensions = setOf("nes", "fds", "unf", "unif")
    ),
    SEGA_MD(
        id = "md",
        displayName = "16-Bit Sega Mega Drive",
        shortTitle = "16-BIT",
        badge = "16-BIT",
        coreSoName = "libgenesis_plus_gx.so",
        accentHex = "#3B82F6",
        extensions = setOf("md", "gen", "bin", "smd", "sms", "gg", "sg")
    ),
    PS1(
        id = "ps1",
        displayName = "PlayStation 1 (PSX)",
        shortTitle = "PS1",
        badge = "PS1",
        coreSoName = "libpcsx_rearmed.so",
        accentHex = "#6366F1",
        extensions = setOf("chd", "pbp", "cue", "iso", "img", "ccd", "mdf", "toc", "m3u", "exe")
    ),
    PS2(
        id = "ps2",
        displayName = "PlayStation 2 (PS2)",
        shortTitle = "PS2",
        badge = "PS2",
        coreSoName = "libpcsx2.so",
        accentHex = "#0EA5E9",
        extensions = setOf("cso", "zso", "elf", "iso", "chd", "cue", "m3u", "gz", "bin", "img", "isz", "mds", "mdf")
    );

    companion object {
        fun fromId(id: String?): ConsoleSystem = when (id?.lowercase()) {
            "nes", "dendy" -> NES
            "md", "sega", "sega_md", "genesis" -> SEGA_MD
            "ps1", "psx", "psp" -> PS1
            "ps2", "playstation2", "play", "pcsx2" -> PS2
            else -> NES
        }

        fun fromExtension(ext: String, sizeBytes: Long = 0L): ConsoleSystem? {
            val clean = ext.lowercase().trimStart('.')
            if (clean in setOf("cso", "zso", "isz", "elf")) return PS2
            if (clean == "bin") {
                return when {
                    sizeBytes > 760L * 1024L * 1024L -> PS2
                    sizeBytes > 8L * 1024L * 1024L -> PS1
                    else -> SEGA_MD
                }
            }
            if ((clean == "iso" || clean == "chd" || clean == "img" || clean == "mds" || clean == "mdf") &&
                sizeBytes > 760L * 1024L * 1024L
            ) {
                return PS2
            }
            if (clean == "mds") return PS2
            return entries.firstOrNull { clean in it.extensions }
        }

        val allSupportedExtensions: Set<String> =
            entries.flatMap { it.extensions }.toSet()
    }
}

object PadButtons {
    const val BIT_UP = 1 shl 0
    const val BIT_DOWN = 1 shl 1
    const val BIT_LEFT = 1 shl 2
    const val BIT_RIGHT = 1 shl 3

    // NES: B & A | Sega: B & C
    const val BIT_PRIMARY_B = 1 shl 4
    const val BIT_PRIMARY_A = 1 shl 5

    // Sega A (RetroPad Y) / NES Turbo B (fceumm)
    const val BIT_EXTRA_1 = 1 shl 6
    // Sega X (RetroPad L1)
    const val BIT_EXTRA_2 = 1 shl 7
    // Sega Y (RetroPad X) / NES Turbo A (fceumm)
    const val BIT_EXTRA_3 = 1 shl 8
    // Sega Z (RetroPad R1)
    const val BIT_EXTRA_4 = 1 shl 9

    const val BIT_START = 1 shl 10
    const val BIT_SELECT = 1 shl 11 // Sega MODE / NES SELECT
    const val BIT_MENU = 1 shl 12
    const val BIT_EDIT = 1 shl 13

    // Sega Mega Drive libretro subclass IDs: RETRO_DEVICE_SUBCLASS(1, 0) = 257, (1, 1) = 513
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
        BIT_SELECT to KeyEvent.KEYCODE_BUTTON_SELECT
    )

    fun bitForRetroKey(retroKeyCode: Int): Int = when (retroKeyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> BIT_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> BIT_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> BIT_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> BIT_RIGHT
        KeyEvent.KEYCODE_BUTTON_B -> BIT_PRIMARY_B
        KeyEvent.KEYCODE_BUTTON_A -> BIT_PRIMARY_A
        KeyEvent.KEYCODE_BUTTON_Y -> BIT_EXTRA_1
        KeyEvent.KEYCODE_BUTTON_L1 -> BIT_EXTRA_2
        KeyEvent.KEYCODE_BUTTON_X -> BIT_EXTRA_3
        KeyEvent.KEYCODE_BUTTON_R1 -> BIT_EXTRA_4
        KeyEvent.KEYCODE_BUTTON_START -> BIT_START
        KeyEvent.KEYCODE_BUTTON_SELECT -> BIT_SELECT
        else -> 0
    }

    fun dispatchDelta(
        prevMask: Int,
        newMask: Int,
        sendKey: (action: Int, keyCode: Int) -> Unit
    ) {
        val diff = prevMask xor newMask
        if (diff == 0) return
        for (i in BIT_TO_ANDROID_KEY.indices) {
            val bit = BIT_TO_ANDROID_KEY[i].first
            if ((diff and bit) != 0) {
                val action = if ((newMask and bit) != 0) {
                    KeyEvent.ACTION_DOWN
                } else {
                    KeyEvent.ACTION_UP
                }
                sendKey(action, BIT_TO_ANDROID_KEY[i].second)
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

    const val RETRO_DEVICE_PS1_DIGITAL = 1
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
        BIT_R3 to KeyEvent.KEYCODE_BUTTON_THUMBR
    )
}
