package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.rgpack.RgPackInstaller
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.Variable
import java.util.Locale
import kotlin.concurrent.thread

object RetroHostConfig {
    fun coreVariables(context: Context, system: ConsoleSystem, romId: String? = null): Array<Variable> = when (system) {
        ConsoleSystem.NES -> arrayOf(
            Variable("fceumm_nospritelimit", "enabled"),
            Variable("fceumm_overclocking", "2x-Postrender"),
        )
        ConsoleSystem.SEGA_MD -> arrayOf(
            Variable("genesis_plus_gx_audio_filter", "low-pass"),
            Variable("genesis_plus_gx_blargg_ntsc_filter", "disabled"),
        )
        ConsoleSystem.PS1 -> {
            val core = Ps1AutoTune.effectiveCore(context, romId)
            val preset = Ps1AutoTune.effectivePreset(context, romId)
            val useHle = Ps1BiosManager.isPreferHle(context) || !Ps1BiosManager.hasValidBios(context)
            if (core == Ps1CoreChoice.SWANSTATION) {
                val scale = when (preset) {
                    EnginePreset.GRAPHICS -> "2"
                    EnginePreset.BALANCED -> "1"
                    EnginePreset.PERFORMANCE -> "1"
                }
                val pgxp = if (preset == EnginePreset.GRAPHICS) "true" else "false"
                arrayOf(
                    Variable("duckstation_BIOS.PatchFastBoot", "true"),
                    Variable("duckstation_GPU.ResolutionScale", scale),
                    Variable("duckstation_GPU.PGXPEnable", pgxp),
                    Variable("duckstation_GPU.Renderer", "OpenGL"),
                )
            } else {
                val frameSkip = if (preset == EnginePreset.PERFORMANCE) "1" else "0"
                val neonEnh = if (preset == EnginePreset.GRAPHICS) "enabled" else "disabled"
                val dither = if (preset == EnginePreset.PERFORMANCE) "disabled" else "enabled"
                arrayOf(
                    Variable("pcsx_rearmed_bios", if (useHle) "HLE" else "auto"),
                    Variable("pcsx_rearmed_drc", "enabled"),
                    Variable("pcsx_rearmed_frameskip", frameSkip),
                    Variable("pcsx_rearmed_neon_enhancement_enable", neonEnh),
                    Variable("pcsx_rearmed_neon_interlace_enable", "disabled"),
                    Variable("pcsx_rearmed_dithering", dither),
                    Variable("pcsx_rearmed_spu_interpolation", "gaussian"),
                )
            }
        }
        ConsoleSystem.SNES -> arrayOf(Variable("snes9x_overclock_superfx", "100%"))
        ConsoleSystem.GBA -> arrayOf(Variable("mgba_solar_sensor_level", "0"))
        ConsoleSystem.N64 -> arrayOf(Variable("mupen64plus-rdp-plugin", "gliden64"))
        ConsoleSystem.NDS -> arrayOf(Variable("melonds_touch_mode", "Touch"))
        ConsoleSystem.PSP -> arrayOf(Variable("ppsspp_rendering_mode", "buffered"))
        ConsoleSystem.ARCADE -> arrayOf(Variable("fbneo-cpu-speed-adjust", "100%"))
        ConsoleSystem.PS2 -> emptyArray()
    }

    fun buildData(context: Context, repo: RetroRomRepository, rom: RomEntry): GLRetroViewData {
        val coreFile = if (rom.system == ConsoleSystem.PS1) {
            val autoCore = Ps1AutoTune.effectiveCore(context, rom.id)
            java.io.File(context.applicationInfo.nativeLibraryDir, autoCore.soName)
        } else {
            RetroDiagnostics.resolveCoreFile(context, rom.system)
        }
        val shaderMode = RetroDisplayController.getShader(context)
        return GLRetroViewData(context).apply {
            coreFilePath = coreFile.absolutePath
            gameFilePath = rom.filePath
            systemDirectory = repo.getSystemDirectory().absolutePath
            savesDirectory = repo.getSavesDirectory().absolutePath
            saveRAMState = repo.loadSram(rom.id)
            shader = shaderMode.toConfig()
            variables = coreVariables(context, rom.system, rom.id)
            preferLowLatencyAudio = true
            rumbleEventsEnabled = rom.system in setOf(ConsoleSystem.PS1, ConsoleSystem.N64, ConsoleSystem.GBA)
        }
    }

    fun tryLaunchExternalUri(context: Context, uri: Uri): Boolean {
        val repo = RetroRomRepository(context)
        val name = repo.resolveDisplayName(uri) ?: uri.lastPathSegment ?: return false
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val main = Handler(Looper.getMainLooper())

        if (ext == "rgpack") {
            Toast.makeText(context, "Установка пакета $name...", Toast.LENGTH_SHORT).show()
            thread(name = "rgpack-import", isDaemon = true) {
                val res = RgPackInstaller.installFromUri(context, uri)
                main.post {
                    res.onSuccess { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                        .onFailure { Toast.makeText(context, "Ошибка .rgpack: ${it.message}", Toast.LENGTH_LONG).show() }
                }
            }
            return true
        }

        val size = repo.resolveSizeBytes(uri)
        val sys = ConsoleSystem.isRetroExternalExtension(ext, size)
        if (sys == null && ext != "zip") return false
        if (sys != null && !RetroDiagnostics.resolveCoreFile(context, sys).isFile) {
            Toast.makeText(context, "Движок ${sys.displayName} (${sys.coreSoName}) не вшит в APK", Toast.LENGTH_LONG).show()
            return true
        }

        Toast.makeText(context, "Открытие $name...", Toast.LENGTH_SHORT).show()
        thread(name = "retro-import", isDaemon = true) {
            val res = repo.importExternalUri(uri, sys)
            main.post {
                res.onSuccess { entry ->
                    val err = RetroDiagnostics.validateBeforeLaunch(context, entry)
                    if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                    else RetroEmulationActivity.launch(context, entry.id, returnHomeOnExit = true)
                }.onFailure { err ->
                    Toast.makeText(context, "Ошибка открытия файла: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        return true
    }
}
