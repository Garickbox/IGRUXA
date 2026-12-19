package com.garickbox.igruxa2.catalog

import android.content.Context
import java.io.File

enum class ConsoleSystem(
    val id: String,
    val displayName: String,
    val shortTitle: String,
    val badge: String,
    val coreSoName: String,
    val accentHex: String,
    val extensions: Set<String>,
) {
    NES(
        id = "nes",
        displayName = "8-Bit Dendy / NES",
        shortTitle = "8-BIT",
        badge = "8-BIT",
        coreSoName = "libfceumm.so",
        accentHex = "#E03E2D",
        extensions = setOf("nes", "fds", "unf", "unif"),
    ),
    SEGA_MD(
        id = "md",
        displayName = "16-Bit Sega Mega Drive",
        shortTitle = "16-BIT",
        badge = "16-BIT",
        coreSoName = "libgenesis_plus_gx.so",
        accentHex = "#3B82F6",
        extensions = setOf("md", "gen", "bin", "smd", "sms", "gg", "sg"),
    ),
    PS1(
        id = "ps1",
        displayName = "PlayStation 1 (PSX)",
        shortTitle = "PS1",
        badge = "PS1",
        coreSoName = "libpcsx_rearmed.so",
        accentHex = "#6366F1",
        extensions = setOf("chd", "pbp", "cue", "iso", "img", "ccd", "mdf", "toc", "m3u", "exe"),
    ),
    SNES(
        id = "snes",
        displayName = "Super Nintendo (SNES)",
        shortTitle = "SNES",
        badge = "SNES",
        coreSoName = "libsnes9x.so",
        accentHex = "#8B5CF6",
        extensions = setOf("sfc", "smc"),
    ),
    GBA(
        id = "gba",
        displayName = "Game Boy / Advance",
        shortTitle = "GBA",
        badge = "GBA",
        coreSoName = "libmgba.so",
        accentHex = "#EC4899",
        extensions = setOf("gba", "gb", "gbc"),
    ),
    N64(
        id = "n64",
        displayName = "Nintendo 64",
        shortTitle = "N64",
        badge = "N64",
        coreSoName = "libmupen64plus_next.so",
        accentHex = "#10B981",
        extensions = setOf("n64", "z64", "v64"),
    ),
    NDS(
        id = "nds",
        displayName = "Nintendo DS",
        shortTitle = "NDS",
        badge = "NDS",
        coreSoName = "libmelonds.so",
        accentHex = "#06B6D4",
        extensions = setOf("nds"),
    ),
    PSP(
        id = "psp",
        displayName = "PlayStation Portable",
        shortTitle = "PSP",
        badge = "PSP",
        coreSoName = "libppsspp.so",
        accentHex = "#F59E0B",
        extensions = setOf("cso"),
    ),
    ARCADE(
        id = "arcade",
        displayName = "Arcade (FBNeo)",
        shortTitle = "ARC",
        badge = "ARC",
        coreSoName = "libfbneo.so",
        accentHex = "#EF4444",
        extensions = setOf("acgame"),
    ),
    PS2(
        id = "ps2",
        displayName = "PlayStation 2 (ARMSX2)",
        shortTitle = "PS2",
        badge = "PS2",
        coreSoName = "",
        accentHex = "#0EA5E9",
        extensions = setOf("chd", "iso", "cso", "zso", "gz", "elf", "mdf"),
    );

    fun coreAvailable(context: Context): Boolean {
        if (this == PS2 || coreSoName.isEmpty()) return true
        val dir = context.applicationInfo.nativeLibraryDir
        if (this == PS1) {
            return File(dir, "libpcsx_rearmed.so").isFile || File(dir, "libswanstation.so").isFile
        }
        return File(dir, coreSoName).isFile
    }

    companion object {
        fun fromId(id: String?): ConsoleSystem = when (id?.lowercase()) {
            "nes", "dendy" -> NES
            "md", "sega", "sega_md", "genesis" -> SEGA_MD
            "ps1", "psx" -> PS1
            "snes", "sfc" -> SNES
            "gba", "gb", "gbc" -> GBA
            "n64" -> N64
            "nds" -> NDS
            "psp" -> PSP
            "arcade", "fbneo" -> ARCADE
            "ps2" -> PS2
            else -> NES
        }

        fun fromExtension(ext: String, sizeBytes: Long = 0L): ConsoleSystem? {
            val clean = ext.lowercase().trimStart('.')
            if (clean in setOf("zso", "gz", "elf")) return PS2
            if (clean == "bin") return if (sizeBytes > 8L * 1024L * 1024L) PS1 else SEGA_MD
            if (clean in setOf("iso", "chd", "img", "mdf")) {
                if (sizeBytes > 700L * 1024L * 1024L) return PS2
                return PS1
            }
            if (clean == "cso") return if (sizeBytes > 1_900L * 1024L * 1024L) PS2 else PSP
            return entries.firstOrNull { it != PS2 && clean in it.extensions }
        }

        fun isRetroExternalExtension(ext: String, sizeBytes: Long = 0L): ConsoleSystem? {
            val resolved = fromExtension(ext, sizeBytes) ?: return null
            return if (resolved == PS2) null else resolved
        }
    }
}
