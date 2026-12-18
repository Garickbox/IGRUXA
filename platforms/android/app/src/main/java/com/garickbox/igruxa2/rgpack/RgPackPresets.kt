package com.garickbox.igruxa2.rgpack

import com.garickbox.igruxa2.catalog.ConsoleSystem

data class BuiltInRgLibrary(
    val id: String,
    val title: String,
    val badge: String,
    val subtitle: String,
    val filterSystem: ConsoleSystem?,
)

object RgPackPresets {
    val ALL_THREE = listOf(
        BuiltInRgLibrary(
            id = "lib_ps1",
            title = "PS1 Библиотека",
            badge = "PS1",
            subtitle = "73 образа · Auto-HLE / SwanStation",
            filterSystem = ConsoleSystem.PS1,
        ),
        BuiltInRgLibrary(
            id = "lib_ps2",
            title = "PS2 Библиотека",
            badge = "PS2",
            subtitle = "37 образов ISO · ARMSX2",
            filterSystem = ConsoleSystem.PS2,
        ),
        BuiltInRgLibrary(
            id = "lib_retro",
            title = "Dendy & Sega",
            badge = "8/16",
            subtitle = "174 игры · включая Hollow Knight 16-bit",
            filterSystem = ConsoleSystem.SEGA_MD,
        ),
    )
}
