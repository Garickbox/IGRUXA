package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.rom.CueHelper
import com.garickbox.igruxa2.rom.RomEntry
import java.io.File
import java.util.Locale

enum class Ps1CoreChoice(val id: String, val label: String, val soName: String) {
    PCSX_REARMED("pcsx_rearmed", "PCSX-ReARMed (быстро)", "libpcsx_rearmed.so"),
    SWANSTATION("swanstation", "DuckStation / Swan (HD)", "libswanstation.so");

    fun available(context: Context): Boolean =
        File(context.applicationInfo.nativeLibraryDir, soName).isFile

    companion object {
        fun fromId(id: String?): Ps1CoreChoice =
            entries.firstOrNull { it.id == id } ?: PCSX_REARMED
    }
}

object RetroDiagnostics {
    private const val PREFS = "igruxa_retro_prefs"
    private const val KEY_PS1_CORE = "ps1_core"

    fun getPs1CoreChoice(context: Context): Ps1CoreChoice {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PS1_CORE, null)
        val preferred = Ps1CoreChoice.fromId(raw)
        if (preferred.available(context)) return preferred
        return Ps1CoreChoice.entries.firstOrNull { it.available(context) } ?: Ps1CoreChoice.PCSX_REARMED
    }

    fun setPs1CoreChoice(context: Context, choice: Ps1CoreChoice) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_PS1_CORE, choice.id).apply()
    }

    fun resolveCoreSoName(context: Context, system: ConsoleSystem): String =
        if (system == ConsoleSystem.PS1) getPs1CoreChoice(context).soName else system.coreSoName

    fun resolveCoreFile(context: Context, system: ConsoleSystem): File =
        File(context.applicationInfo.nativeLibraryDir, resolveCoreSoName(context, system))

    fun validateBeforeLaunch(context: Context, rom: RomEntry): String? {
        val coreFile = resolveCoreFile(context, rom.system)
        if (!coreFile.isFile || coreFile.length() == 0L) {
            return "Отсутствует ядро ${coreFile.name} для ${rom.system.displayName}"
        }
        val romFile = File(rom.filePath)
        if (!romFile.isFile || romFile.length() == 0L) {
            return "Файл образа не найден или пуст: ${rom.fileName}"
        }
        if (romFile.extension.lowercase(Locale.ROOT) == "cue") {
            val missing = CueHelper.missingTracks(romFile)
            if (missing.isNotEmpty()) {
                return "Для .cue не найдены дорожки: ${missing.joinToString(", ")}. Держите .bin в той же папке или используйте .chd/.pbp."
            }
        }
        return null
    }

    fun missingCueTracks(cueFile: File): List<String> = CueHelper.missingTracks(cueFile)
}
