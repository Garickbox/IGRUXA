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
            val useHle = Ps1BiosManager.isPreferHle(context) || !Ps1BiosManager.hasValidBios(context)
            if (core == Ps1CoreChoice.SWANSTATION) {
                val eff = Ps1AutoTune.resolveSwan(context, romId, tvStreaming, warmupSafeFilter)
                val isSoftware = eff.renderer == "Software"
                val pgxpOn = if (!isSoftware && eff.pgxp != "off") "true" else "false"
                val pgxpUltra = if (!isSoftware && eff.pgxp == "ultra") "true" else "false"
                val useThread = if (isSoftware) "true" else "false"
                val aspectMode = RetroDisplayController.getAspect(context)
                val dm = context.resources.displayMetrics
                val scrLong = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
                val scrShort = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
                val scrRatio = (scrLong.toFloat() / scrShort.toFloat()).coerceIn(1.2f, 2.5f)
                // igruxa_ui_v12: keep WidescreenHack consistent with explicit 4:3 / 16:9 aspect modes.
                val effectiveWidescreen = when (aspectMode) {
                    RetroAspectMode.RATIO_4_3 -> false
                    RetroAspectMode.RATIO_16_9 -> true
                    else -> eff.widescreen
                }
                val swanAspect = when {
                    aspectMode == RetroAspectMode.STRETCH -> "Custom"
                    aspectMode == RetroAspectMode.RATIO_16_9 -> "16:9"
                    aspectMode == RetroAspectMode.RATIO_4_3 -> "4:3"
                    effectiveWidescreen -> "16:9"
                    else -> "4:3"
                }
                val customNum = kotlin.math.round(scrRatio * 18f).toInt().coerceIn(18, 50).toString()
                val customDen = "18"
                arrayOf(
                    Variable("swanstation_BIOS_PatchFastBoot", "true"),
                    Variable("swanstation_Main_ApplyGameSettings", "true"),
                    Variable("swanstation_CPU_ExecutionMode", "Recompiler"),
                    Variable("swanstation_CPU_RecompilerBlockLinking", "true"),
                    Variable("swanstation_CPU_FastmemMode", "LUT"),
                    Variable("swanstation_CDROM_ReadThread", "true"),
                    Variable("swanstation_CDROM_ReadaheadSectors", "8"),
                    Variable("swanstation_Audio_FastHook", "true"),
                    Variable("swanstation_GPU_Renderer", eff.renderer),
                    Variable("swanstation_GPU_ShaderPrecompile", "Enabled"),
                    Variable("swanstation_GPU_ResolutionScale", eff.scale.toString()),
                    Variable("swanstation_GPU_DownsampleMode", "Disabled"),
                    Variable("swanstation_GPU_UseThread", useThread),
                    Variable("swanstation_GPU_TrueColor", if (eff.trueColor) "true" else "false"),
                    Variable("swanstation_GPU_ScaledDithering", "true"),
                    Variable("swanstation_GPU_DisableInterlacing", "true"),
                    Variable("swanstation_GPU_ChromaSmoothing24Bit", if (eff.chroma) "true" else "false"),
                    Variable("swanstation_GPU_TextureFilter", eff.texFilter),
                    Variable("swanstation_GPU_MSAA", eff.msaa),
                    Variable("swanstation_GPU_WidescreenHack", if (effectiveWidescreen) "true" else "false"),
                    Variable("swanstation_GPU_PGXPEnable", pgxpOn),
                    Variable("swanstation_GPU_PGXPCulling", pgxpOn),
                    Variable("swanstation_GPU_PGXPTextureCorrection", pgxpOn),
                    Variable("swanstation_GPU_PGXPVertexCache", pgxpOn),
                    Variable("swanstation_GPU_PGXPDepthBuffer", "false"),
                    Variable("swanstation_GPU_PGXPColorCorrection", pgxpUltra),
                    Variable("swanstation_GPU_PGXPPreserveProjFP", pgxpUltra),
                    Variable("swanstation_Display_CropMode", eff.cropMode),
                    Variable("swanstation_Display_AspectRatio", swanAspect),
                    Variable("swanstation_Display_CustomAspectRatioNumerator", customNum),
                    Variable("swanstation_Display_CustomAspectRatioDenominator", customDen),
                )
            } else {
                val eff = Ps1AutoTune.resolvePcsx(context, romId, tvStreaming)
                val neonEnh = if (eff.enh == "1x") "disabled" else "enabled"
                val neonNoMain = if (eff.enh == "2x_fast") "enabled" else "disabled"
                val level = Ps1AutoTune.effectiveQualityLevel(context, romId, tvStreaming)
                val gpuThread = if (level >= 2) "enabled" else "auto"
                val drcThread = if (level >= 1) "enabled" else "auto"
                val spuThread = if (level >= 2) "enabled" else "disabled"
                val spuInterp = if (level >= 3) "cubic" else "gaussian"
                val spuReverb = if (level >= 3) "enabled" else "disabled"
                arrayOf(
                    Variable("pcsx_rearmed_bios", if (useHle) "HLE" else "auto"),
                    Variable("pcsx_rearmed_drc", "enabled"),
                    Variable("pcsx_rearmed_drc_thread", drcThread),
                    Variable("pcsx_rearmed_gpu_thread_rendering", gpuThread),
                    Variable("pcsx_rearmed_spu_thread", spuThread),
                    Variable("pcsx_rearmed_frameskip_type", eff.skip),
                    Variable("pcsx_rearmed_frameskip_threshold", "33"),
                    Variable("pcsx_rearmed_neon_enhancement_enable", neonEnh),
                    Variable("pcsx_rearmed_neon_enhancement_no_main", neonNoMain),
                    Variable("pcsx_rearmed_neon_interlace_enable_v2", "auto"),
                    Variable("pcsx_rearmed_dithering", eff.dither),
                    Variable("pcsx_rearmed_psxclock", eff.clock),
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
            preferLowLatencyAudio = false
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
