package com.garickbox.igruxa2.ui.retro

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import com.garickbox.igruxa2.rgpack.RgPackInstaller
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.Variable
import java.util.Locale
import kotlin.concurrent.thread

object RetroHostConfig {
    fun coreVariables(context: Context, system: ConsoleSystem, romId: String? = null, tvStreaming: Boolean = false, warmupSafeFilter: Boolean = false): Array<Variable> = when (system) {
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
            val level = Ps1AutoTune.effectiveQualityLevel(context, romId, tvStreaming)
            val useHle = Ps1BiosManager.isPreferHle(context) || !Ps1BiosManager.hasValidBios(context)
            if (core == Ps1CoreChoice.SWANSTATION) {
                val renderer = Ps1AutoTune.effectiveSwanRenderer(context, romId)
                val isSoftware = renderer == "Software"
                val scale = Ps1AutoTune.swanResolutionScale(context, renderer, level).toString()
                val pgxp = if (!isSoftware && level >= 3) "true" else "false"
                val pgxpUltra = if (!isSoftware && level >= 4) "true" else "false"
                val texFilter = when {
                    isSoftware -> "Nearest"
                    level >= 3 -> if (warmupSafeFilter) "BilinearBinAlpha" else "JINC2BinAlpha"
                    level >= 2 -> "BilinearBinAlpha"
                    else -> "Nearest"
                }
                val msaa = if (!isSoftware && level >= 4 && !tvStreaming && com.garickbox.igruxa2.DeviceTier.coreCount() >= 8 && !com.garickbox.igruxa2.DeviceTier.isLowEnd(context)) "2" else "1"
                val useThread = if (isSoftware) "true" else "false"
                arrayOf(
                    Variable("swanstation_BIOS_PatchFastBoot", "true"),
                    Variable("swanstation_Main_ApplyGameSettings", "true"),
                    Variable("swanstation_CPU_ExecutionMode", "Recompiler"),
                    Variable("swanstation_CPU_RecompilerBlockLinking", "true"),
                    Variable("swanstation_CPU_FastmemMode", "LUT"),
                    Variable("swanstation_CDROM_ReadThread", "true"),
                    Variable("swanstation_CDROM_ReadaheadSectors", "8"),
                    Variable("swanstation_GPU_Renderer", renderer),
                    Variable("swanstation_GPU_ShaderPrecompile", "Lazy"),
                    Variable("swanstation_GPU_ResolutionScale", scale),
                    Variable("swanstation_GPU_UseThread", useThread),
                    Variable("swanstation_GPU_TrueColor", if (level >= 2) "true" else "false"),
                    Variable("swanstation_GPU_ScaledDithering", "true"),
                    Variable("swanstation_GPU_DisableInterlacing", "true"),
                    Variable("swanstation_GPU_ChromaSmoothing24Bit", if (level >= 2) "true" else "false"),
                    Variable("swanstation_GPU_TextureFilter", texFilter),
                    Variable("swanstation_GPU_MSAA", msaa),
                    Variable("swanstation_GPU_PGXPEnable", pgxp),
                    Variable("swanstation_GPU_PGXPCulling", pgxp),
                    Variable("swanstation_GPU_PGXPTextureCorrection", pgxp),
                    Variable("swanstation_GPU_PGXPColorCorrection", pgxpUltra),
                    Variable("swanstation_GPU_PGXPPreserveProjFP", pgxpUltra),
                    Variable("swanstation_Display_CropMode", "Borders"),
                )
            } else {
                // Full verified PCSX-ReARMed options (libretro/pcsx_rearmed):
                // NEON 2x + no_main, multi-threaded DRC/GPU/SPU, psxclock,
                // smart frameskip_type=auto, SPU cubic + reverb, interlace_v2.
                val skipType = if (level <= 0) "auto" else "disabled"
                val neonEnh = if (level >= 2) "enabled" else "disabled"
                val neonNoMain = if (level == 2) "enabled" else "disabled"
                val gpuThread = if (level >= 2) "enabled" else "auto"
                val drcThread = if (level >= 1) "enabled" else "auto"
                val spuThread = if (level >= 2) "enabled" else "disabled"
                val dither = if (level <= 0 || level >= 4) "disabled" else "enabled"
                val psxClock = when {
                    level >= 4 -> "100"
                    level == 3 -> "85"
                    else -> "auto"
                }
                val spuInterp = if (level >= 3) "cubic" else "gaussian"
                val spuReverb = if (level >= 3) "enabled" else "disabled"
                arrayOf(
                    Variable("pcsx_rearmed_bios", if (useHle) "HLE" else "auto"),
                    Variable("pcsx_rearmed_drc", "enabled"),
                    Variable("pcsx_rearmed_drc_thread", drcThread),
                    Variable("pcsx_rearmed_gpu_thread_rendering", gpuThread),
                    Variable("pcsx_rearmed_spu_thread", spuThread),
                    Variable("pcsx_rearmed_frameskip_type", skipType),
                    Variable("pcsx_rearmed_frameskip_threshold", "33"),
                    Variable("pcsx_rearmed_neon_enhancement_enable", neonEnh),
                    Variable("pcsx_rearmed_neon_enhancement_no_main", neonNoMain),
                    Variable("pcsx_rearmed_neon_interlace_enable_v2", "auto"),
                    Variable("pcsx_rearmed_dithering", dither),
                    Variable("pcsx_rearmed_psxclock", psxClock),
                    Variable("pcsx_rearmed_spu_interpolation", spuInterp),
                    Variable("pcsx_rearmed_spu_reverb", spuReverb),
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

    fun buildData(context: Context, repo: RetroRomRepository, rom: RomEntry, tvStreaming: Boolean = false): GLRetroViewData {
        val coreFile = if (rom.system == ConsoleSystem.PS1) {
            val autoCore = Ps1AutoTune.effectiveCore(context, rom.id)
            java.io.File(context.applicationInfo.nativeLibraryDir, autoCore.soName)
        } else {
            RetroDiagnostics.resolveCoreFile(context, rom.system)
        }
        val useWarmup = rom.system == ConsoleSystem.PS1 && Ps1AutoTune.effectiveCore(context, rom.id) == Ps1CoreChoice.SWANSTATION && Ps1AutoTune.effectiveSwanRenderer(context, rom.id) == "OpenGL"
        val vars = coreVariables(context, rom.system, rom.id, tvStreaming, warmupSafeFilter = useWarmup)
        val biosStatus = if (rom.system == ConsoleSystem.PS1) Ps1BiosManager.getStatus(context) else null
        LibrarySystemDirs.writeLaunchLog(
            context,
            buildList {
                add("game=${rom.title} (${rom.system.id})")
                add("romPath=${rom.filePath}")
                add("core=${coreFile.name} exists=${coreFile.isFile}")
                add("savesDir=${repo.getSavesDirectory().absolutePath}")
                add("internalSystemDir=${repo.getSystemDirectory().absolutePath}")
                add("externalBiosDir=${LibrarySystemDirs.displayBiosPath(context)}")
                if (biosStatus != null) {
                    add("biosValid=${biosStatus.hasValidBios} md5Ok=${biosStatus.hasMd5VerifiedBios} preferHle=${biosStatus.preferHle} best=${biosStatus.bestFileName}")
                    add("autoTune=${Ps1AutoTune.describe(context, rom.id)}")
                }
                add("tvStreaming=$tvStreaming tvPreset=${com.garickbox.igruxa2.remoteplay.TvStreamQuality.summary()}")
                add("vars=${vars.joinToString("; ") { "${it.key}=${it.value}" }}")
            },
        )
        val shaderMode = if (rom.system == ConsoleSystem.PS1) Ps1AutoTune.effectiveShader(context, rom.id, tvStreaming) else RetroDisplayController.getShader(context)
        return GLRetroViewData(context).apply {
            coreFilePath = coreFile.absolutePath
            gameFilePath = rom.filePath
            systemDirectory = repo.getSystemDirectory().absolutePath
            savesDirectory = repo.getSavesDirectory().absolutePath
            saveRAMState = repo.loadSram(rom.id)
            shader = shaderMode.toConfig()
            variables = vars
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
