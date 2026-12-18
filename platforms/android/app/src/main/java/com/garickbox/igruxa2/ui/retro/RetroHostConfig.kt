package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import java.util.Locale
import kotlin.concurrent.thread

object RetroHostConfig {
    val shaders = listOf(
        "CUT3 (HD)" to ShaderConfig.CUT3(),
        "Sharp 1×" to ShaderConfig.Sharp,
        "CRT 90-х" to ShaderConfig.CRT,
        "Стандарт" to ShaderConfig.Default,
    )

    fun coreVariables(context: Context, system: ConsoleSystem): Array<Variable> = when (system) {
        ConsoleSystem.NES -> arrayOf(
            Variable("fceumm_nospritelimit", "enabled"),
            Variable("fceumm_overclocking", "2x-Postrender"),
        )
        ConsoleSystem.SEGA_MD -> arrayOf(
            Variable("genesis_plus_gx_audio_filter", "low-pass"),
            Variable("genesis_plus_gx_blargg_ntsc_filter", "disabled"),
        )
        ConsoleSystem.PS1 -> arrayOf(
            Variable("pcsx_rearmed_bios", if (Ps1BiosManager.isPreferHle(context)) "HLE" else "auto"),
            Variable("pcsx_rearmed_neon_interlace_enable", "disabled"),
            Variable("pcsx_rearmed_dithering", "enabled"),
            Variable("pcsx_rearmed_spu_interpolation", "gaussian"),
        )
        else -> emptyArray()
    }

    fun buildData(context: Context, repo: RetroRomRepository, rom: RomEntry, shaderIdx: Int): GLRetroViewData =
        GLRetroViewData(context).apply {
            coreFilePath = rom.system.coreSoName
            gameFilePath = rom.filePath
            systemDirectory = repo.getSystemDirectory().absolutePath
            savesDirectory = repo.getSavesDirectory().absolutePath
            saveRAMState = repo.loadSram(rom.id)
            shader = shaders[shaderIdx.coerceIn(shaders.indices)].second
            variables = coreVariables(context, rom.system)
            preferLowLatencyAudio = true
            rumbleEventsEnabled = rom.system in setOf(ConsoleSystem.PS1, ConsoleSystem.N64, ConsoleSystem.GBA)
        }

    /**
     * Intercepts system file associations (ACTION_VIEW) for retro extensions and ZIP archives.
     * Returns true when handled by RetroEmulationActivity (or rejected with Toast), false for PS2 discs.
     */
    fun tryLaunchExternalUri(context: Context, uri: Uri): Boolean {
        val repo = RetroRomRepository(context)
        val name = repo.resolveDisplayName(uri) ?: uri.lastPathSegment ?: return false
        val size = repo.resolveSizeBytes(uri)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val sys = ConsoleSystem.isRetroExternalExtension(ext, size)
        if (sys == null && ext != "zip") return false

        if (sys != null && !sys.coreAvailable(context)) {
            Toast.makeText(
                context,
                "Движок ${sys.displayName} (${sys.coreSoName}) не вшит в этот APK",
                Toast.LENGTH_LONG,
            ).show()
            return true
        }

        val main = Handler(Looper.getMainLooper())
        Toast.makeText(context, "Запуск $name...", Toast.LENGTH_SHORT).show()
        thread(name = "retro-import", isDaemon = true) {
            val res = repo.importExternalUri(uri, sys)
            main.post {
                res.onSuccess { entry ->
                    if (!entry.system.coreAvailable(context)) {
                        Toast.makeText(
                            context,
                            "Движок ${entry.system.displayName} (${entry.system.coreSoName}) отсутствует",
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        RetroEmulationActivity.launch(context, entry.id)
                    }
                }.onFailure { err ->
                    Toast.makeText(context, "Ошибка открытия файла: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        return true
    }
}
