package com.garickbox.igruxa.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.garickbox.igruxa.core.BiosManager
import com.garickbox.igruxa.core.ConsoleSystem
import com.garickbox.igruxa.core.HardwareControllerConfig
import com.garickbox.igruxa.core.PadButtons
import com.garickbox.igruxa.core.Ps1Buttons
import com.garickbox.igruxa.core.UpscaleNativeBridge
import com.garickbox.igruxa.rom.RomEntry
import com.garickbox.igruxa.rom.RomRepository
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.LibretroDroid
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

enum class ShaderPreset(
    val id: String,
    val cpuUpscaleVar: String,
    val ps1Neon2x: Boolean,
    val label: String,
    val description: String
) {
    XBR2(
        id = "xbr2",
        cpuUpscaleVar = "2x",
        ps1Neon2x = true,
        label = "Королевский HD (xBR 2× / 2× NEON)",
        description = "Плавный 2× апскейл для 8/16-бит и 2× NEON HD для PS1 — чёткие 60 FPS"
    ),
    XBR3(
        id = "xbr3",
        cpuUpscaleVar = "3x",
        ps1Neon2x = true,
        label = "Королевский HD+ (xBR 3× / 2× NEON)",
        description = "Максимальное сглаживание 3× (8/16-бит) или 2× NEON HD (PS1)"
    ),
    CUT3(
        id = "cut3",
        cpuUpscaleVar = "off",
        ps1Neon2x = true,
        label = "Ultra HD (CUT3 · Телефон)",
        description = "Мощный GPU-шейдер для смартфонов (+ 2× NEON в PS1)"
    ),
    SHARP(
        id = "sharp",
        cpuUpscaleVar = "off",
        ps1Neon2x = false,
        label = "Чёткий пиксель (Sharp 1×)",
        description = "Классические резкие пиксели 1:1 с минимальной нагрузкой"
    ),
    CRT(
        id = "crt",
        cpuUpscaleVar = "off",
        ps1Neon2x = false,
        label = "Кинескоп 90-х (CRT)",
        description = "Тёплые линии старого ЭЛТ-телевизора"
    ),
    DEFAULT(
        id = "default",
        cpuUpscaleVar = "off",
        ps1Neon2x = true,
        label = "Мягкое сглаживание",
        description = "Лёгкая классическая фильтрация (+ 2× NEON для PS1)"
    );

    fun toConfig(): ShaderConfig = when (this) {
        XBR2 -> ShaderConfig.Sharp
        XBR3 -> ShaderConfig.Sharp
        CUT3 -> ShaderConfig.CUT3()
        SHARP -> ShaderConfig.Sharp
        CRT -> ShaderConfig.CRT
        DEFAULT -> ShaderConfig.Default
    }

    fun step(delta: Int, isTv: Boolean): ShaderPreset {
        val list = forDevice(isTv)
        val idx = list.indexOf(this).takeIf { it >= 0 } ?: 0
        return list[(idx + delta).mod(list.size)]
    }

    companion object {
        fun forDevice(isTv: Boolean): List<ShaderPreset> = if (isTv) {
            listOf(XBR2, XBR3, SHARP, CRT, DEFAULT)
        } else {
            entries
        }

        fun fromId(id: String?, fallback: ShaderPreset = SHARP): ShaderPreset {
            entries.firstOrNull { it.id == id }?.let { return it }
            return when (id) {
                "cut3_tv", "cut_tv", "cut2", "cut1", "neon2x_sharp" -> XBR2
                "neon2x_cut3" -> CUT3
                "lcd" -> CRT
                else -> fallback
            }
        }
    }
}

enum class TvStreamQuality(
    val id: String,
    val width: Int,
    val height: Int,
    val bitrateBps: Int,
    val shortLabel: String,
    val description: String
) {
    FAST_LOW_PING(
        id = "fast",
        width = 480,
        height = 360,
        bitrateBps = 1_100_000,
        shortLabel = "480×360 (Мин. пинг)",
        description = "Минимальная задержка и нагрузка на слабый Wi-Fi 2.4 ГГц (60 FPS)"
    ),
    BALANCED(
        id = "balanced",
        width = 640,
        height = 480,
        bitrateBps = 1_800_000,
        shortLabel = "640×480 (Баланс)",
        description = "Оптимально как в Build 23: чёткая картинка и низкий пинг 60 FPS"
    ),
    CRISP(
        id = "crisp",
        width = 800,
        height = 600,
        bitrateBps = 2_600_000,
        shortLabel = "800×600 (Чёткий)",
        description = "Повышенная чёткость (лучше 5 ГГц Wi-Fi или точка доступа)"
    );

    fun next(): TvStreamQuality = when (this) {
        FAST_LOW_PING -> BALANCED
        BALANCED -> CRISP
        CRISP -> FAST_LOW_PING
    }

    companion object {
        fun fromId(id: String?, fallback: TvStreamQuality = BALANCED): TvStreamQuality =
            entries.firstOrNull { it.id == id } ?: fallback
    }
}

enum class TvRenderScale(
    val id: String,
    val maxHeight: Int,
    val shortLabel: String
) {
    NATIVE("native", 0, "Авто (Полный)"),
    P720("720p", 720, "720p (Для 4K ТВ)");

    fun next(): TvRenderScale = if (this == NATIVE) P720 else NATIVE

    companion object {
        fun fromId(id: String?, fallback: TvRenderScale = NATIVE): TvRenderScale =
            entries.firstOrNull { it.id == id } ?: fallback
    }
}

object RetroHostHelper {

    fun isTelevisionDevice(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION) return true
        return !context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    fun getGlesVersion(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val ver = am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0x20000
        return if (ver >= 0x30000) 3 else 2
    }

    fun buildRetroViewData(
        context: Context,
        repo: RomRepository,
        rom: RomEntry,
        shaderPreset: ShaderPreset,
        sixButtonSega: Boolean = true,
        rumbleEnabled: Boolean = true
    ): GLRetroViewData {
        val sramFile = repo.getSramFile(rom.id)
        val savedSram = if (sramFile.exists()) runCatching { sramFile.readBytes() }.getOrNull() else null
        val realCorePath = "${context.applicationInfo.nativeLibraryDir}/${rom.system.coreSoName}"

        val variables = when (rom.system) {
            ConsoleSystem.NES -> arrayOf(
                Variable("igruxa_real_core", realCorePath),
                Variable("igruxa_upscale", shaderPreset.cpuUpscaleVar),
                Variable("fceumm_nospritelimit", "enabled"),
                Variable("fceumm_overclocking", "disabled")
            )
            ConsoleSystem.SEGA_MD -> arrayOf(
                Variable("igruxa_real_core", realCorePath),
                Variable("igruxa_upscale", shaderPreset.cpuUpscaleVar),
                Variable("genesis_plus_gx_pad_type", if (sixButtonSega) "6button" else "3button")
            )
            ConsoleSystem.PS1 -> {
                BiosManager.ensureBiosReady(context)
                val preferHle = BiosManager.getPreferHle(context)
                arrayOf(
                    Variable("pcsx_rearmed_bios", if (preferHle) "hle" else "auto"),
                    Variable("pcsx_rearmed_region", "auto"),
                    Variable("pcsx_rearmed_drc", "enabled"),
                    Variable("pcsx_rearmed_neon_enhancement_enable", if (shaderPreset.ps1Neon2x) "enabled" else "disabled"),
                    Variable("pcsx_rearmed_neon_enhancement_no_main", "disabled"),
                    Variable("pcsx_rearmed_neon_enhancement_tex_adj", "enabled"),
                    Variable("pcsx_rearmed_memcard1", "libretro"),
                    Variable("pcsx_rearmed_dithering", "enabled"),
                    Variable("pcsx_rearmed_cd_readahead", "8"),
                    Variable("pcsx_rearmed_vibration", if (rumbleEnabled) "enabled" else "disabled"),
                    Variable("pcsx_rearmed_spu_reverb", "enabled"),
                    Variable("pcsx_rearmed_spu_interpolation", "gaussian"),
                    Variable("pcsx_rearmed_show_bios_bootlogo", "disabled")
                )
            }
            ConsoleSystem.PS2 -> {
                if (Build.SUPPORTED_64_BIT_ABIS.isEmpty()) {
                    error("Эмуляция PS2 (PCSX2) работает только на 64-битных устройствах (arm64-v8a)")
                }
                if (getGlesVersion(context) < 3) {
                    error("PS2 (PCSX2) требует OpenGL ES 3.0+, на устройстве только GLES 2.0")
                }
                if (!rom.fileExists()) {
                    error("Файл образа PS2 не найден")
                }
                if (rom.filePath.lowercase().endsWith(".iso")) {
                    repo.inspectPs2IsoReadiness(File(rom.filePath))?.let { errMsg ->
                        error(errMsg)
                    }
                }
                val biosStatus = BiosManager.ensurePs2BiosReady(context)
                if (!biosStatus.hasBios) {
                    error(
                        "Не найден BIOS PlayStation 2!\n" +
                            "Нажми кнопку «BIOS» на экране PS2 и выбери файл scph39001.bin / scph70012.bin (4 МБ) или .zip, либо положи его в папку Download."
                    )
                }
                UpscaleNativeBridge.initAssets(context)
                UpscaleNativeBridge.resetPerfStats(context)
                val loaded = runCatching { System.loadLibrary("pcsx2"); true }
                    .getOrElse { runCatching { System.load(realCorePath); true }.getOrDefault(false) }
                if (!loaded) {
                    error("Не удалось загрузить ядро PS2 (libpcsx2.so)")
                }
                preparePcsx2Dirs(repo)
                val vars = buildPcsx2Variables(context, realCorePath, rumbleEnabled)
                markPs2BootStarting(context, resolveEffectivePs2Renderer(context))
                vars
            }
        }
        val resolvedCorePath = when (rom.system) {
            ConsoleSystem.PS1 -> ConsoleSystem.PS1.coreSoName
            ConsoleSystem.NES, ConsoleSystem.SEGA_MD, ConsoleSystem.PS2 -> "libigruxa_upscale.so"
        }
        val safeShader = if (rom.system == ConsoleSystem.PS2 && (shaderPreset == ShaderPreset.CUT3 || shaderPreset == ShaderPreset.XBR3)) {
            ShaderConfig.Sharp
        } else {
            shaderPreset.toConfig()
        }

        return GLRetroViewData(context).apply {
            coreFilePath = resolvedCorePath
            gameFilePath = rom.filePath
            systemDirectory = repo.getSystemDirectory().absolutePath
            savesDirectory = repo.getSavesDirectory().absolutePath
            saveRAMState = if (rom.system == ConsoleSystem.PS2) null else savedSram
            shader = safeShader
            this.variables = variables
            preferLowLatencyAudio = true
            rumbleEventsEnabled = rumbleEnabled && (rom.system == ConsoleSystem.PS1 || rom.system == ConsoleSystem.PS2)
        }
    }

    fun formatRetroErrorCode(errorCode: Int, system: ConsoleSystem): String = when (errorCode) {
        LibretroDroid.ERROR_LOAD_LIBRARY -> "Не удалось загрузить ядро ${system.badge}"
        LibretroDroid.ERROR_LOAD_GAME -> "Не удалось открыть образ игры ${system.badge} (проверь формат .iso / .chd / .zso)"
        LibretroDroid.ERROR_GL_NOT_COMPATIBLE -> "${system.badge}: несовместимый OpenGL ES на устройстве"
        else -> "Сбой запуска игры ${system.badge} (код $errorCode)"
    }

    fun createRetroView(
        context: Context,
        repo: RomRepository,
        rom: RomEntry,
        shaderPreset: ShaderPreset,
        sixButtonSega: Boolean,
        dualShockMode: Boolean,
        scope: CoroutineScope,
        onCoreError: ((String) -> Unit)? = null
    ): GLRetroView {
        val data = buildRetroViewData(
            context = context,
            repo = repo,
            rom = rom,
            shaderPreset = shaderPreset,
            sixButtonSega = sixButtonSega,
            rumbleEnabled = true
        )

        val retroView = GLRetroView(context, data)
        scope.launch {
            retroView.getGLRetroEvents().collectLatest { evt ->
                if (evt is GLRetroView.GLRetroEvents.SurfaceCreated) {
                    applyControllerMode(retroView, rom.system, sixButtonSega, dualShockMode)
                }
            }
        }
        if (onCoreError != null) {
            scope.launch {
                retroView.getGLRetroErrors().collectLatest { code ->
                    val detail = UpscaleNativeBridge.getFormattedLastError()
                    val base = formatRetroErrorCode(code, rom.system)
                    onCoreError(if (detail.isNotBlank()) "$base\n$detail" else base)
                }
            }
        }

        if (rom.system == ConsoleSystem.PS1 || rom.system == ConsoleSystem.PS2) {
            @Suppress("DEPRECATION")
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            var lastRumbleAt = 0L
            scope.launch {
                retroView.getRumbleEvents().collectLatest { r ->
                    val strength = maxOf(r.strengthStrong, r.strengthWeak)
                    val now = System.currentTimeMillis()
                    if (strength > 0.15f && now - lastRumbleAt > 80L) {
                        lastRumbleAt = now
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            val amp = (strength * 200).toInt().coerceIn(20, 220)
                            runCatching { vibrator?.vibrate(VibrationEffect.createOneShot(45L, amp)) }
                        }
                    }
                }
            }
        }
        return retroView
    }

    const val KEY_PS2_RENDERER = "ps2_renderer_v3"
    const val KEY_PS2_RES_SCALE = "ps2_res_scale_v3"
    const val KEY_PS2_SPEED_MODE = "ps2_speed_mode_v3"
    const val KEY_PS2_FILTER = "ps2_filter_v2"
    const val KEY_PS2_WIDESCREEN = "ps2_widescreen_v2"

    private const val KEY_PS2_HW_PROBE_FP = "ps2_hw_probe_fp_v1"
    private const val KEY_PS2_HW_PROBE_RAW = "ps2_hw_probe_raw_v1"

    enum class Ps2GpuTier { HIGH, MID, LOW }

    data class Ps2DeviceProfile(
        val tier: Ps2GpuTier,
        val totalCores: Int,
        val bigCores: Int,
        val maxFreqMhz: Int,
        val ramMb: Int,
        val vkOk: Boolean,
        val vkMajor: Int,
        val vkMinor: Int,
        val gpuName: String,
        val recommendedRenderer: String,
        val recommendedResScale: String,
        val supportsMtvu: Boolean
    )

    @Volatile
    private var cachedPs2Profile: Ps2DeviceProfile? = null

    fun getPs2DeviceProfile(context: Context): Ps2DeviceProfile {
        cachedPs2Profile?.let { return it }
        val prefs = context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
        val fp = Build.FINGERPRINT.orEmpty().ifBlank { "unknown" }
        val cachedFp = prefs.getString(KEY_PS2_HW_PROBE_FP, null)
        val cachedRaw = prefs.getString(KEY_PS2_HW_PROBE_RAW, null)
        val cachedProbe = if (cachedFp == fp && !cachedRaw.isNullOrBlank()) {
            UpscaleNativeBridge.parseHardwareProbeString(cachedRaw)
        } else {
            null
        }
        val probe = cachedProbe ?: run {
            val freshRaw = UpscaleNativeBridge.probeHardwareProfileRaw(context)
            if (freshRaw.isNotBlank()) {
                prefs.edit()
                    .putString(KEY_PS2_HW_PROBE_FP, fp)
                    .putString(KEY_PS2_HW_PROBE_RAW, freshRaw)
                    .apply()
                UpscaleNativeBridge.parseHardwareProbeString(freshRaw)
            } else {
                null
            }
        }

        val totalCores = probe?.totalCores ?: Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val bigCores = probe?.bigCores ?: 1
        val maxFreqMhz = probe?.maxFreqMhz ?: 0
        val vkOk = probe?.vkOk ?: false
        val vkMajor = probe?.vkMajor ?: 0
        val vkMinor = probe?.vkMinor ?: 0
        val gpuName = probe?.gpuName.orEmpty()
        val ramMb = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            (mi.totalMem / (1024L * 1024L)).toInt()
        }.getOrDefault(0)

        val lower = gpuName.lowercase()
            .replace("(tm)", "")
            .replace("qualcomm", "")
            .replace("arm", "")
            .trim()

        val isHighGpu = lower.contains("immortalis") ||
            Regex("""adreno\D*(6[5-9]\d|[789]\d\d)""").containsMatchIn(lower) ||
            Regex("""mali-g(78|61[05]|71[05]|720|9\d\d)""").containsMatchIn(lower) ||
            Regex("""xclipse\s*9\d\d""").containsMatchIn(lower) ||
            lower.contains("nvidia") || lower.contains("tegra") || lower.contains("rdna")

        val isLowGpu = Regex("""adreno\D*(5\d\d|610)""").containsMatchIn(lower) ||
            Regex("""mali-(g31|g51|g52|t\d+)""").containsMatchIn(lower) ||
            lower.contains("powervr ge") || lower.contains("powervr gm") ||
            (ramMb in 1..3199 && !isHighGpu) ||
            !vkOk

        val isMidGpu = !isHighGpu && !isLowGpu && (
            Regex("""adreno\D*(61[1-9]|6[2-4]\d)""").containsMatchIn(lower) ||
                Regex("""mali-g(57|68|76|77)""").containsMatchIn(lower) ||
                Regex("""xclipse\s*5\d\d""").containsMatchIn(lower) ||
                (vkOk && totalCores >= 6 && maxFreqMhz >= 1900)
            )

        val tier = when {
            isHighGpu -> Ps2GpuTier.HIGH
            isMidGpu -> Ps2GpuTier.MID
            else -> Ps2GpuTier.LOW
        }

        val vk11Plus = vkOk && (vkMajor > 1 || (vkMajor == 1 && vkMinor >= 1))
        val vkModernVendor = lower.contains("adreno") ||
            lower.contains("immortalis") ||
            lower.contains("xclipse") ||
            Regex("""mali-g(57|6\d|7[6-9]|71\d|72\d|9\d\d)""").containsMatchIn(lower)

        val recommendedRenderer = if (vk11Plus && (vkModernVendor || tier != Ps2GpuTier.LOW)) {
            "Vulkan"
        } else {
            "OpenGL"
        }
        val recommendedResScale = if (tier == Ps2GpuTier.HIGH) "2x" else "1x (Native)"
        val supportsMtvu = totalCores >= 3

        return Ps2DeviceProfile(
            tier = tier,
            totalCores = totalCores,
            bigCores = bigCores,
            maxFreqMhz = maxFreqMhz,
            ramMb = ramMb,
            vkOk = vkOk,
            vkMajor = vkMajor,
            vkMinor = vkMinor,
            gpuName = gpuName,
            recommendedRenderer = recommendedRenderer,
            recommendedResScale = recommendedResScale,
            supportsMtvu = supportsMtvu
        ).also { cachedPs2Profile = it }
    }

    fun formatPs2ProfileSummary(context: Context): String {
        val p = getPs2DeviceProfile(context)
        val shortGpu = p.gpuName
            .replace("Adreno (TM) ", "Adreno ")
            .replace("ARM Mali-", "Mali-")
            .ifBlank { if (p.vkOk) "Vulkan GPU" else "GLES GPU" }
        val rendShort = shortPs2RendererLabel(p.recommendedRenderer)
        val resShort = ps2ResMultiplierTag(p.recommendedResScale)
        return "$shortGpu · ${p.totalCores} ядер → $rendShort · $resShort · Авто-FPS"
    }

    private const val PS2_CONFIG_FILE = "ps2_config.properties"
    private const val PS2_BOOT_GUARD_FILE = "ps2_boot_guard.txt"
    private val ps2GuardLock = Any()

    private fun readPs2Props(context: Context): java.util.Properties {
        val props = java.util.Properties()
        val f = File(context.filesDir, PS2_CONFIG_FILE)
        if (f.exists()) {
            runCatching { f.inputStream().use { props.load(it) } }
        }
        return props
    }

    private fun writePs2Prop(context: Context, key: String, value: String) {
        synchronized(ps2GuardLock) {
            val props = readPs2Props(context)
            props.setProperty(key, value)
            val f = File(context.filesDir, PS2_CONFIG_FILE)
            runCatching { f.outputStream().use { props.store(it, "IGRUXA PS2 Settings") } }
            context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
                .edit().putString(key, value).commit()
        }
    }

    private fun writePs2BoolProp(context: Context, key: String, value: Boolean) {
        synchronized(ps2GuardLock) {
            val props = readPs2Props(context)
            props.setProperty(key, value.toString())
            val f = File(context.filesDir, PS2_CONFIG_FILE)
            runCatching { f.outputStream().use { props.store(it, "IGRUXA PS2 Settings") } }
            context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean(key, value).commit()
        }
    }

    fun getPs2Renderer(context: Context): String {
        val fromFile = synchronized(ps2GuardLock) { readPs2Props(context).getProperty(KEY_PS2_RENDERER) }
        val raw = fromFile ?: context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
            .getString(KEY_PS2_RENDERER, "Auto")
        val norm = normalizePs2Renderer(raw)
        if (raw == "paraLLEl-GS") {
            setPs2Renderer(context, norm)
        }
        return norm
    }

    fun setPs2Renderer(context: Context, renderer: String) {
        writePs2Prop(context, KEY_PS2_RENDERER, normalizePs2Renderer(renderer))
    }

    fun resolveEffectivePs2Renderer(context: Context): String {
        val configured = getPs2Renderer(context)
        return if (configured == "Auto") getPs2DeviceProfile(context).recommendedRenderer else configured
    }

    fun getPs2ResScale(context: Context): String {
        val fromFile = synchronized(ps2GuardLock) { readPs2Props(context).getProperty(KEY_PS2_RES_SCALE) }
        val raw = fromFile ?: context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
            .getString(KEY_PS2_RES_SCALE, "auto")
        return normalizePs2ResScale(raw)
    }

    fun setPs2ResScale(context: Context, resScale: String) {
        writePs2Prop(context, KEY_PS2_RES_SCALE, normalizePs2ResScale(resScale))
    }

    fun resolveEffectivePs2ResScale(context: Context): String {
        val configured = getPs2ResScale(context)
        return if (configured == "auto") getPs2DeviceProfile(context).recommendedResScale else configured
    }

    fun getPs2SpeedMode(context: Context): String {
        val fromFile = synchronized(ps2GuardLock) { readPs2Props(context).getProperty(KEY_PS2_SPEED_MODE) }
        val raw = fromFile ?: context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
            .getString(KEY_PS2_SPEED_MODE, "auto")
        return normalizePs2SpeedMode(raw)
    }

    fun setPs2SpeedMode(context: Context, speedMode: String) {
        writePs2Prop(context, KEY_PS2_SPEED_MODE, normalizePs2SpeedMode(speedMode))
    }

    fun getPs2Filter(context: Context): String {
        val fromFile = synchronized(ps2GuardLock) { readPs2Props(context).getProperty(KEY_PS2_FILTER) }
        val raw = fromFile ?: context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
            .getString(KEY_PS2_FILTER, "Bilinear (PS2)")
        return normalizePs2Filter(raw)
    }

    fun setPs2Filter(context: Context, filter: String) {
        writePs2Prop(context, KEY_PS2_FILTER, normalizePs2Filter(filter))
    }

    fun isPs2Widescreen(context: Context): Boolean {
        val fromFile = synchronized(ps2GuardLock) { readPs2Props(context).getProperty(KEY_PS2_WIDESCREEN) }
        return fromFile?.toBooleanStrictOrNull()
            ?: context.getSharedPreferences("igruxa_prefs", Context.MODE_PRIVATE)
                .getBoolean(KEY_PS2_WIDESCREEN, false)
    }

    fun setPs2Widescreen(context: Context, enabled: Boolean) {
        writePs2BoolProp(context, KEY_PS2_WIDESCREEN, enabled)
    }

    fun markPs2BootStarting(context: Context, renderer: String) {
        synchronized(ps2GuardLock) {
            runCatching {
                File(context.filesDir, PS2_BOOT_GUARD_FILE).writeText(
                    "${normalizePs2Renderer(renderer)}|${System.currentTimeMillis()}"
                )
            }
        }
    }

    fun markPs2BootSucceeded(context: Context) {
        clearPs2BootGuard(context)
    }

    fun clearPs2BootGuard(context: Context) {
        synchronized(ps2GuardLock) {
            runCatching {
                val f = File(context.filesDir, PS2_BOOT_GUARD_FILE)
                if (f.exists()) f.delete()
            }
        }
    }

    fun consumePendingPs2CrashFallback(context: Context): String? {
        synchronized(ps2GuardLock) {
            val f = File(context.filesDir, PS2_BOOT_GUARD_FILE)
            if (!f.exists()) return null
            val rawText = runCatching { f.readText().trim() }.getOrDefault("")
            runCatching { f.delete() }
            if (rawText.isBlank()) return null
            val failedRaw = rawText.substringBefore('|')
            val current = getPs2Renderer(context)
            val effectiveCurrent = if (current == "Auto") getPs2DeviceProfile(context).recommendedRenderer else current
            // Switch to a safer renderer if the crashed launch used the currently effective backend
            val fallback = when (failedRaw) {
                "paraLLEl-GS" -> "OpenGL"
                "Vulkan" -> "OpenGL"
                "OpenGL" -> "Software (SW)"
                else -> "OpenGL"
            }
            if (effectiveCurrent == failedRaw || failedRaw == "paraLLEl-GS") {
                setPs2Renderer(context, fallback)
                val failedName = if (failedRaw == "paraLLEl-GS") "paraLLEl-GS" else shortPs2RendererLabel(failedRaw)
                return "Сбой запуска PS2 на $failedName — движок переключён на ${shortPs2RendererLabel(fallback)}"
            }
            return null
        }
    }

    fun normalizePs2Renderer(raw: String?): String = when (raw) {
        "Auto", "OpenGL", "Vulkan", "Software (SW)", "Software (HW)" -> raw
        "Software" -> "Software (SW)"
        "paraLLEl-GS" -> "OpenGL"
        else -> "Auto"
    }

    data class Ps2ResScaleOption(
        val value: String,
        val shortLabel: String,
        val title: String,
        val subtitle: String,
        val accentHex: String
    )

    val PS2_RES_OPTIONS: List<Ps2ResScaleOption> = listOf(
        Ps2ResScaleOption(
            value = "auto",
            shortLabel = "Авто",
            title = "Авто (под устройство)",
            subtitle = "Подбирает 1× или 2× HD автоматически под видеочип",
            accentHex = UiKit.EMERALD
        ),
        Ps2ResScaleOption(
            value = "1x (Native)",
            shortLabel = "1× (480p)",
            title = "1× Native · ~480p (640×448)",
            subtitle = "Оригинальное разрешение PS2 — максимальный FPS даже на слабом GPU",
            accentHex = UiKit.AMBER
        ),
        Ps2ResScaleOption(
            value = "2x",
            shortLabel = "2× (720p)",
            title = "2× HD · ~720p (1280×896)",
            subtitle = "Оптимальная чёткость HD при умеренной нагрузке на GPU",
            accentHex = UiKit.EMERALD
        ),
        Ps2ResScaleOption(
            value = "3x",
            shortLabel = "3× (1080p)",
            title = "3× Full HD · ~1080p (1920×1344)",
            subtitle = "Высокая чёткость 1080p для производительных GPU (Vulkan)",
            accentHex = UiKit.PS2_CYAN
        ),
        Ps2ResScaleOption(
            value = "4x",
            shortLabel = "4× (2K)",
            title = "4× 2K QHD · ~1440p (2560×1792)",
            subtitle = "Кристальная 2K картинка (рекомендуется мощный GPU + Vulkan)",
            accentHex = UiKit.PS2_CYAN
        ),
        Ps2ResScaleOption(
            value = "5x",
            shortLabel = "5× (2.5K)",
            title = "5× 2.5K · ~2240p (3200×2240)",
            subtitle = "Сверхвысокое разрешение для флагманских смартфонов",
            accentHex = UiKit.PS_INDIGO
        ),
        Ps2ResScaleOption(
            value = "6x",
            shortLabel = "6× (4K)",
            title = "6× 4K UHD · ~2688p (3840×2688)",
            subtitle = "Ультра 4K (высокая нагрузка на видеочип в 3D-сценах)",
            accentHex = UiKit.PS_INDIGO
        ),
        Ps2ResScaleOption(
            value = "8x",
            shortLabel = "8× (5K)",
            title = "8× Max · ~5K (5120×3584)",
            subtitle = "Максимальный масштаб движка PCSX2 8× (для 2D / тестов)",
            accentHex = UiKit.CORAL_RED
        )
    )

    fun normalizePs2ResScale(raw: String?): String = when (raw?.trim()) {
        "auto", "1x (Native)", "2x", "3x", "4x", "5x", "6x", "8x" -> raw.trim()
        "1x", "1×", "480p", "native" -> "1x (Native)"
        "2x HD", "2×", "720p" -> "2x"
        "3x FHD", "3×", "1080p" -> "3x"
        "4x 2K", "4×", "2k", "1440p" -> "4x"
        "5x", "5×" -> "5x"
        "6x", "6×", "4k", "2160p" -> "6x"
        "8x", "8×", "5k" -> "8x"
        else -> "auto"
    }

    fun normalizePs2SpeedMode(raw: String?): String = when (raw) {
        "auto", "fast", "balanced", "accurate" -> raw
        else -> "auto"
    }

    fun normalizePs2Filter(raw: String?): String = when (raw) {
        "Nearest", "Bilinear (PS2)", "Bilinear (Forced)" -> raw
        else -> "Bilinear (PS2)"
    }

    fun nextPs2Renderer(current: String): String = when (normalizePs2Renderer(current)) {
        "Auto" -> "Vulkan"
        "Vulkan" -> "OpenGL"
        "OpenGL" -> "Software (SW)"
        else -> "Auto"
    }

    fun shortPs2RendererLabel(renderer: String, context: Context? = null): String = when (normalizePs2Renderer(renderer)) {
        "Auto" -> if (context != null) {
            val eff = if (resolveEffectivePs2Renderer(context) == "Vulkan") "VK" else "GL"
            "Авто ($eff)"
        } else {
            "Авто"
        }
        "Vulkan" -> "Vulkan"
        "OpenGL" -> "OpenGL"
        "Software (HW)", "Software (SW)" -> "Software"
        else -> "Авто"
    }

    fun nextPs2ResScale(current: String): String {
        val norm = normalizePs2ResScale(current)
        val idx = PS2_RES_OPTIONS.indexOfFirst { it.value == norm }
        val nextIdx = if (idx < 0) 0 else (idx + 1) % PS2_RES_OPTIONS.size
        return PS2_RES_OPTIONS[nextIdx].value
    }

    fun ps2ResMultiplierTag(resScale: String): String = when (normalizePs2ResScale(resScale)) {
        "1x (Native)" -> "1×"
        "2x" -> "2×"
        "3x" -> "3×"
        "4x" -> "4×"
        "5x" -> "5×"
        "6x" -> "6×"
        "8x" -> "8×"
        else -> "Авто"
    }

    fun shortPs2ResLabel(resScale: String, context: Context? = null): String {
        val norm = normalizePs2ResScale(resScale)
        if (norm == "auto") {
            return if (context != null) {
                "Авто (${ps2ResMultiplierTag(resolveEffectivePs2ResScale(context))})"
            } else {
                "Авто"
            }
        }
        return PS2_RES_OPTIONS.firstOrNull { it.value == norm }?.shortLabel ?: "1× (480p)"
    }

    fun compactPs2ResBadge(resScale: String, context: Context? = null): String {
        val norm = normalizePs2ResScale(resScale)
        if (norm == "auto") {
            return if (context != null) {
                "Авто ${ps2ResMultiplierTag(resolveEffectivePs2ResScale(context))}"
            } else {
                "Авто"
            }
        }
        return PS2_RES_OPTIONS.firstOrNull { it.value == norm }?.shortLabel ?: "1× (480p)"
    }

    fun nextPs2SpeedMode(current: String): String = when (normalizePs2SpeedMode(current)) {
        "auto" -> "fast"
        "fast" -> "balanced"
        "balanced" -> "accurate"
        else -> "auto"
    }

    fun shortPs2SpeedLabel(mode: String): String = when (normalizePs2SpeedMode(mode)) {
        "auto" -> "Авто"
        "fast" -> "Быстрый"
        "balanced" -> "Баланс"
        "accurate" -> "Точный"
        else -> "Авто"
    }

    fun nextPs2Filter(current: String): String = when (normalizePs2Filter(current)) {
        "Bilinear (PS2)" -> "Nearest"
        "Nearest" -> "Bilinear (Forced)"
        else -> "Bilinear (PS2)"
    }

    fun shortPs2FilterLabel(filter: String): String = when (normalizePs2Filter(filter)) {
        "Nearest" -> "Чётко"
        "Bilinear (Forced)" -> "Билин."
        else -> "PS2"
    }

    private fun preparePcsx2Dirs(repo: RomRepository) {
        val pcsx2Sys = File(repo.getSystemDirectory(), "pcsx2").apply { mkdirs() }
        File(pcsx2Sys, "bios").mkdirs()
        File(pcsx2Sys, "cheats").mkdirs()
        File(pcsx2Sys, "cheats_ws").mkdirs()
        val pcsx2Saves = File(repo.getSavesDirectory(), "pcsx2").apply { mkdirs() }
        File(pcsx2Saves, "memcards").mkdirs()
    }

    private fun autoGovEeVars(level: Int): Pair<String, String> = when (level.coerceIn(0, 3)) {
        1 -> "75% (Underclock)" to "disabled"
        2 -> "75% (Underclock)" to "Mild Underclock"
        3 -> "60% (Underclock)" to "Mild Underclock"
        else -> "100% (Normal Speed)" to "disabled"
    }

    private fun speedVarsFor(
        context: Context,
        speedMode: String,
        resScale: String,
        autoGovLevel: Int = 0
    ): Array<Variable> {
        val profile = getPs2DeviceProfile(context)
        val normSpeed = normalizePs2SpeedMode(speedMode)
        val effectiveRes = if (normalizePs2ResScale(resScale) == "auto") {
            profile.recommendedResScale
        } else {
            normalizePs2ResScale(resScale)
        }
        val aniso = if (effectiveRes == "1x (Native)" || (normSpeed == "auto" && profile.tier != Ps2GpuTier.HIGH)) {
            "disabled"
        } else {
            "4x"
        }
        val hwDownload = when (normSpeed) {
            "fast" -> "Disable Readbacks"
            "accurate" -> "Accurate"
            else -> "Unsynchronized"
        }
        val (eeRate, eeSkip) = when (normSpeed) {
            "auto" -> autoGovEeVars(autoGovLevel)
            "fast" -> "75% (Underclock)" to "Mild Underclock"
            else -> "100% (Normal Speed)" to "disabled"
        }
        val blend = when {
            normSpeed == "fast" -> "Minimum"
            normSpeed == "auto" -> if (profile.tier == Ps2GpuTier.HIGH) "Basic" else "Minimum"
            else -> "Basic"
        }
        val dithering = if ((normSpeed == "auto" || normSpeed == "fast") && profile.tier != Ps2GpuTier.HIGH) {
            "disabled"
        } else {
            "Scaled"
        }
        val trilinear = if ((normSpeed == "auto" || normSpeed == "fast") && profile.tier != Ps2GpuTier.HIGH) {
            "disabled"
        } else {
            "Automatic"
        }
        return arrayOf(
            Variable("pcsx2_hw_download_mode", hwDownload),
            Variable("pcsx2_ee_cycle_rate", eeRate),
            Variable("pcsx2_ee_cycle_skip", eeSkip),
            Variable("pcsx2_blending_accuracy", blend),
            Variable("pcsx2_anisotropic_filtering", aniso),
            Variable("pcsx2_dithering", dithering),
            Variable("pcsx2_trilinear_filtering", trilinear)
        )
    }

    private fun buildPcsx2Variables(
        context: Context,
        realCorePath: String,
        rumbleEnabled: Boolean
    ): Array<Variable> {
        val profile = getPs2DeviceProfile(context)
        val renderer = resolveEffectivePs2Renderer(context)
        val resScale = resolveEffectivePs2ResScale(context)
        val speedMode = getPs2SpeedMode(context)
        val filter = getPs2Filter(context)
        val widescreen = isPs2Widescreen(context)
        val mtvu = if (speedMode == "accurate" || !profile.supportsMtvu) "disabled" else "enabled"
        val dsMode = HardwareControllerConfig.isPs1DualShockEnabled(context)

        val list = mutableListOf(
            Variable("igruxa_real_core", realCorePath),
            Variable("igruxa_upscale", "passthrough"),
            Variable("pcsx2_renderer", renderer),
            Variable("pcsx2_upscale_multiplier", resScale),
            Variable("pcsx2_widescreen_hint", if (widescreen) "enabled (16:9)" else "disabled"),
            Variable("pcsx2_texture_filtering", filter),
            Variable("pcsx2_enable_hw_hacks", "disabled"),
            Variable("pcsx2_use_external_gameindex", "disabled"),
            Variable("pcsx2_mtvu", mtvu),
            Variable("pcsx2_instant_vu1", "enabled"),
            Variable("pcsx2_fastboot", "enabled"),
            Variable("pcsx2_fastcdvd", "disabled"),
            Variable("pcsx2_fastmem", "enabled"),
            Variable("pcsx2_disable_shader_cache", "disabled"),
            Variable("pcsx2_deinterlace_mode", "Automatic"),
            Variable("pcsx2_analog_mode1", if (dsMode) "enabled" else "disabled"),
            Variable("pcsx2_analog_mode2", "enabled"),
            Variable("pcsx2_analog_combo1", "L3 + R3"),
            Variable("pcsx2_enable_rumble1", if (rumbleEnabled) "100%" else "disabled"),
            Variable("pcsx2_enable_rumble2", if (rumbleEnabled) "100%" else "disabled")
        )
        list.addAll(speedVarsFor(context, speedMode, resScale, autoGovLevel = 0))
        return list.toTypedArray()
    }

    fun applyPs2RuntimeOptions(
        context: Context,
        retroView: GLRetroView?,
        speedMode: String,
        filter: String,
        resScale: String,
        autoGovLevel: Int = 0
    ) {
        val rv = retroView ?: return
        val vars = mutableListOf(
            Variable("pcsx2_texture_filtering", normalizePs2Filter(filter))
        )
        vars.addAll(speedVarsFor(context, speedMode, resScale, autoGovLevel))
        runCatching { rv.updateVariables(*vars.toTypedArray()) }
    }

    fun applyPs2AutoGovernorLevel(retroView: GLRetroView?, level: Int) {
        val rv = retroView ?: return
        val (eeRate, eeSkip) = autoGovEeVars(level)
        runCatching {
            rv.updateVariables(
                Variable("pcsx2_ee_cycle_rate", eeRate),
                Variable("pcsx2_ee_cycle_skip", eeSkip)
            )
        }
    }

    fun applyPs2AnalogMode(retroView: GLRetroView?, dualShockMode: Boolean) {
        val rv = retroView ?: return
        runCatching {
            rv.updateVariables(
                Variable("pcsx2_analog_mode1", if (dualShockMode) "enabled" else "disabled")
            )
        }
    }

    fun applyControllerMode(
        retroView: GLRetroView?,
        system: ConsoleSystem,
        sixButtonSega: Boolean,
        dualShockMode: Boolean
    ) {
        val rv = retroView ?: return
        runCatching {
            when (system) {
                ConsoleSystem.SEGA_MD -> {
                    val t = if (sixButtonSega) PadButtons.RETRO_DEVICE_MDPAD_6B else PadButtons.RETRO_DEVICE_MDPAD_3B
                    rv.setControllerType(0, t)
                    rv.setControllerType(1, t)
                }
                ConsoleSystem.PS1 -> {
                    val t = if (dualShockMode) Ps1Buttons.RETRO_DEVICE_PS1_DUALSHOCK else Ps1Buttons.RETRO_DEVICE_PS1_DIGITAL
                    rv.setControllerType(0, t)
                    rv.setControllerType(1, t)
                }
                ConsoleSystem.PS2 -> {
                    // PCSX2 libretro only accepts device ID 1 (DualShock 2) for gamepads; ID 5 unplugs the port.
                    rv.setControllerType(0, 1)
                    rv.setControllerType(1, 1)
                    applyPs2AnalogMode(rv, dualShockMode)
                }
                ConsoleSystem.NES -> {
                    rv.setControllerType(0, 1)
                    rv.setControllerType(1, 1)
                }
            }
        }
    }

    fun applyShaderPreset(
        retroView: GLRetroView?,
        preset: ShaderPreset,
        system: ConsoleSystem = ConsoleSystem.NES
    ) {
        val rv = retroView ?: return
        runCatching {
            when (system) {
                ConsoleSystem.PS1 -> {
                    rv.updateVariables(
                        Variable(
                            "pcsx_rearmed_neon_enhancement_enable",
                            if (preset.ps1Neon2x) "enabled" else "disabled"
                        )
                    )
                }
                ConsoleSystem.PS2 -> Unit
                ConsoleSystem.NES, ConsoleSystem.SEGA_MD -> {
                    rv.updateVariables(Variable("igruxa_upscale", preset.cpuUpscaleVar))
                }
            }
        }
        rv.shader = if (system == ConsoleSystem.PS2 && (preset == ShaderPreset.CUT3 || preset == ShaderPreset.XBR3)) ShaderConfig.Sharp else preset.toConfig()
    }

    fun applyAspectBounds(
        targetView: View?,
        containerW: Int,
        containerH: Int,
        aspectMode: AspectMode,
        nativeW: Int = 4,
        nativeH: Int = 3,
        isRawSurfaceStream: Boolean = false
    ) {
        val view = targetView ?: return
        if (containerW <= 0 || containerH <= 0) return
        val (targetW, targetH) = AspectMode.computeLayoutBounds(
            mode = aspectMode,
            containerW = containerW,
            containerH = containerH,
            nativeW = nativeW,
            nativeH = nativeH
        )
        if (isRawSurfaceStream) {
            if (view.scaleX != 1f) view.scaleX = 1f
            if (view.scaleY != 1f) view.scaleY = 1f
            val lp = (view.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER)
            if (lp.width != targetW || lp.height != targetH || lp.gravity != Gravity.CENTER) {
                lp.width = targetW
                lp.height = targetH
                lp.gravity = Gravity.CENTER
                view.layoutParams = lp
            }
            return
        }
        // GLRetroView renders the core's native 4:3 frame inside its own GL viewport,
        // so keeping its layout at native 4:3 fit and applying View scaleX/scaleY makes 3:4, 16:9, and Заполнить fill accurately.
        val (baseW, baseH) = AspectMode.computeLayoutBounds(
            mode = AspectMode.AUTO,
            containerW = containerW,
            containerH = containerH,
            nativeW = nativeW,
            nativeH = nativeH
        )
        val lp = (view.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(baseW, baseH, Gravity.CENTER)
        if (lp.width != baseW || lp.height != baseH || lp.gravity != Gravity.CENTER) {
            lp.width = baseW
            lp.height = baseH
            lp.gravity = Gravity.CENTER
            view.layoutParams = lp
        }
        val sx = (targetW.toFloat() / baseW.coerceAtLeast(1)).coerceIn(0.25f, 3.0f)
        val sy = (targetH.toFloat() / baseH.coerceAtLeast(1)).coerceIn(0.25f, 3.0f)
        if (abs(view.scaleX - sx) > 0.002f) view.scaleX = sx
        if (abs(view.scaleY - sy) > 0.002f) view.scaleY = sy
    }

    private val appliedSurfaceSizes = java.util.WeakHashMap<GLRetroView, Pair<Int, Int>>()

    fun attachSurfaceScaleListener(
        retroView: GLRetroView,
        scaleProvider: () -> TvRenderScale?
    ) {
        retroView.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            if (right - left > 0 && bottom - top > 0) {
                applySurfaceResolution(retroView, scaleProvider())
            }
        }
        retroView.post {
            applySurfaceResolution(retroView, scaleProvider())
        }
    }

    fun applySurfaceResolution(retroView: GLRetroView?, scale: TvRenderScale?) {
        val rv = retroView ?: return
        val vw = rv.width
        val vh = rv.height
        if (vw <= 0 || vh <= 0) {
            rv.post { applySurfaceResolution(rv, scale) }
            return
        }
        if (scale == null || scale.maxHeight <= 0 || vh <= scale.maxHeight) {
            if (appliedSurfaceSizes[rv] != (0 to 0)) {
                appliedSurfaceSizes[rv] = 0 to 0
                runCatching { rv.holder.setSizeFromLayout() }
            }
            return
        }
        val targetH = (scale.maxHeight / 2) * 2
        val rawW = kotlin.math.round(vw.toFloat() * targetH / vh.toFloat()).toInt().coerceAtLeast(320)
        val targetW = (rawW / 2) * 2
        if (appliedSurfaceSizes[rv] != (targetW to targetH)) {
            appliedSurfaceSizes[rv] = targetW to targetH
            runCatching { rv.holder.setFixedSize(targetW, targetH) }
        }
    }

    fun persistSramSafe(retroView: GLRetroView?, repo: RomRepository, romId: String) {
        val rv = retroView ?: return
        if (!rv.isAttachedToWindow) return
        runCatching {
            val bytes = rv.serializeSRAM()
            if (bytes.isNotEmpty()) {
                repo.getSramFile(romId).writeBytes(bytes)
            }
        }
    }

    fun prepareCutoutFullscreen(activity: Activity) {
        val win = activity.window ?: return
        runCatching {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            win.statusBarColor = Color.TRANSPARENT
            win.navigationBarColor = Color.TRANSPARENT
            win.setBackgroundDrawable(ColorDrawable(Color.BLACK))
            WindowCompat.setDecorFitsSystemWindows(win, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                win.attributes = win.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
        }
    }

    fun enableImmersiveFullscreen(activity: Activity) {
        val win = activity.window ?: return
        prepareCutoutFullscreen(activity)
        val decor = win.decorView
        val hideAction = {
            runCatching {
                val controller = WindowCompat.getInsetsController(win, decor)
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        decor.post { hideAction() }
        decor.postDelayed({ hideAction() }, 180L)
    }

    private val triggerL2Pressed = BooleanArray(2)
    private val triggerR2Pressed = BooleanArray(2)
    private val prevDpadX = FloatArray(2) { Float.NaN }
    private val prevDpadY = FloatArray(2) { Float.NaN }
    private val prevLeftX = FloatArray(2) { Float.NaN }
    private val prevLeftY = FloatArray(2) { Float.NaN }
    private val prevRightX = FloatArray(2) { Float.NaN }
    private val prevRightY = FloatArray(2) { Float.NaN }

    private fun shouldEmitMotion(prevArrX: FloatArray, prevArrY: FloatArray, port: Int, x: Float, y: Float): Boolean {
        if (port !in 0..1) return true
        val px = prevArrX[port]
        val py = prevArrY[port]
        if (px.isNaN() || py.isNaN()) {
            prevArrX[port] = x
            prevArrY[port] = y
            return true
        }
        val toZero = (x == 0f && px != 0f) || (y == 0f && py != 0f)
        val changed = toZero || abs(x - px) >= 0.03f || abs(y - py) >= 0.03f
        if (changed) {
            prevArrX[port] = x
            prevArrY[port] = y
        }
        return changed
    }

    fun handleHardwareKey(
        context: Context,
        retroView: GLRetroView?,
        system: ConsoleSystem,
        event: KeyEvent,
        onPauseCombo: (() -> Unit)? = null
    ): Boolean {
        val rv = retroView ?: return false
        return handleHardwareKeyCallback(
            context = context,
            system = system,
            event = event,
            onKey = { action, keyCode, port -> rv.sendKeyEvent(action, keyCode, port) },
            onPauseCombo = onPauseCombo
        )
    }

    fun handleHardwareKeyCallback(
        context: Context,
        system: ConsoleSystem,
        event: KeyEvent,
        onKey: (action: Int, keyCode: Int, port: Int) -> Unit,
        onPauseCombo: (() -> Unit)? = null
    ): Boolean {
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false

        if (HardwareControllerConfig.isDedicatedPsOrModeKey(event)) {
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                onPauseCombo?.invoke()
            }
            return true
        }

        if (HardwareControllerConfig.checkMenuChord(context, system, event)) {
            onPauseCombo?.invoke()
            return true
        }

        val isRealPad = HardwareControllerConfig.isRealControllerDevice(event.device) ||
            KeyEvent.isGamepadButton(event.keyCode)
        if (!isRealPad) return false

        val actionTarget = HardwareControllerConfig.resolveKey(
            context = context,
            system = system,
            physicalKeyCode = event.keyCode,
            scanCode = event.scanCode
        ) ?: return false

        if (actionTarget == HardwareControllerConfig.KEY_MENU_ACTION) {
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                onPauseCombo?.invoke()
            }
            return true
        }

        val port = HardwareControllerConfig.resolvePlayerPort(context, event.device)
        onKey(action, actionTarget, port)
        return true
    }

    fun handleHardwareMotion(
        context: Context,
        retroView: GLRetroView?,
        system: ConsoleSystem,
        event: MotionEvent,
        dualShockMode: Boolean = true,
        onPauseCombo: (() -> Unit)? = null
    ): Boolean {
        val rv = retroView ?: return false
        return handleHardwareMotionCallback(
            context = context,
            system = system,
            event = event,
            dualShockMode = dualShockMode,
            onMotion = { source, x, y, port -> rv.sendMotionEvent(source, x, y, port) },
            onKey = { action, keyCode, port -> rv.sendKeyEvent(action, keyCode, port) },
            onPauseCombo = onPauseCombo
        )
    }

    fun handleHardwareMotionCallback(
        context: Context,
        system: ConsoleSystem,
        event: MotionEvent,
        dualShockMode: Boolean = true,
        onMotion: (source: Int, x: Float, y: Float, port: Int) -> Unit,
        onKey: (action: Int, keyCode: Int, port: Int) -> Unit,
        onPauseCombo: (() -> Unit)? = null
    ): Boolean {
        if (!HardwareControllerConfig.isRealControllerDevice(event.device)) return false
        if ((event.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK &&
            (event.source and InputDevice.SOURCE_DPAD) != InputDevice.SOURCE_DPAD
        ) {
            return false
        }
        val port = HardwareControllerConfig.resolvePlayerPort(context, event.device)
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val lx = deadzone(event.getAxisValue(MotionEvent.AXIS_X), 0.14f)
        val ly = deadzone(event.getAxisValue(MotionEvent.AXIS_Y), 0.14f)
        val rx = deadzone(event.getAxisValue(MotionEvent.AXIS_Z), 0.14f)
        val ry = deadzone(event.getAxisValue(MotionEvent.AXIS_RZ), 0.14f)

        if ((system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) && dualShockMode) {
            val dx = when { hatX < -0.35f -> -1f; hatX > 0.35f -> 1f; else -> 0f }
            val dy = when { hatY < -0.35f -> -1f; hatY > 0.35f -> 1f; else -> 0f }
            if (shouldEmitMotion(prevDpadX, prevDpadY, port, dx, dy)) {
                onMotion(GLRetroView.MOTION_SOURCE_DPAD, dx, dy, port)
            }
            if (shouldEmitMotion(prevLeftX, prevLeftY, port, lx, ly)) {
                onMotion(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, lx, ly, port)
            }
            if (shouldEmitMotion(prevRightX, prevRightY, port, rx, ry)) {
                onMotion(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rx, ry, port)
            }
        } else {
            val fx = when {
                abs(hatX) > 0.35f -> hatX
                abs(lx) > 0.35f -> lx
                else -> 0f
            }
            val fy = when {
                abs(hatY) > 0.35f -> hatY
                abs(ly) > 0.35f -> ly
                else -> 0f
            }
            val finalX = when {
                fx < -0.35f -> -1f
                fx > 0.35f -> 1f
                else -> 0f
            }
            val finalY = when {
                fy < -0.35f -> -1f
                fy > 0.35f -> 1f
                else -> 0f
            }
            if (shouldEmitMotion(prevDpadX, prevDpadY, port, finalX, finalY)) {
                onMotion(GLRetroView.MOTION_SOURCE_DPAD, finalX, finalY, port)
            }
        }

        val l2Val = maxOf(
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_BRAKE)
        )
        val r2Val = maxOf(
            event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_GAS)
        )
        syncAnalogTrigger(context, system, port, triggerL2Pressed, l2Val > 0.45f, KeyEvent.KEYCODE_BUTTON_L2, onKey, onPauseCombo)
        syncAnalogTrigger(context, system, port, triggerR2Pressed, r2Val > 0.45f, KeyEvent.KEYCODE_BUTTON_R2, onKey, onPauseCombo)

        return hatX != 0f || hatY != 0f || lx != 0f || ly != 0f || rx != 0f || ry != 0f || l2Val > 0.45f || r2Val > 0.45f
    }

    private fun deadzone(v: Float, dz: Float): Float = if (abs(v) < dz) 0f else v.coerceIn(-1f, 1f)

    private fun syncAnalogTrigger(
        context: Context,
        system: ConsoleSystem,
        port: Int,
        stateArr: BooleanArray,
        nowPressed: Boolean,
        androidKeyCode: Int,
        onKey: (action: Int, keyCode: Int, port: Int) -> Unit,
        onPauseCombo: (() -> Unit)?
    ) {
        if (port !in 0..1) return
        val wasPressed = stateArr[port]
        if (nowPressed == wasPressed) return
        stateArr[port] = nowPressed
        val resolved = HardwareControllerConfig.resolveKey(context, system, androidKeyCode, 0) ?: return
        if (resolved == HardwareControllerConfig.KEY_MENU_ACTION) {
            if (nowPressed) onPauseCombo?.invoke()
            return
        }
        onKey(if (nowPressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, resolved, port)
    }

    data class DarkMenuOption(
        val label: String,
        val subtitle: String? = null,
        val accentHex: String? = null,
        val selected: Boolean = false,
        val onClick: () -> Unit
    )

    fun showDarkActionDialog(
        context: Context,
        title: String,
        subtitle: String? = null,
        accentHex: String = UiKit.SEGA_BLUE,
        options: List<DarkMenuOption>,
        initialFocusIndex: Int = 0,
        onDismiss: (() -> Unit)? = null
    ) {
        val dialog = android.app.Dialog(context)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val container = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = UiKit.makeCardDrawable(
                context,
                accentHex = accentHex,
                fillHex = UiKit.SURFACE_PANEL,
                strokeHex = UiKit.BORDER_ACTIVE,
                radiusDp = 10
            )
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 14), UiKit.dp(context, 16), UiKit.dp(context, 14))
        }

        container.addView(android.widget.TextView(context).apply {
            text = title
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor(UiKit.TEXT_MAIN))
        })

        if (!subtitle.isNullOrBlank()) {
            container.addView(android.widget.TextView(context).apply {
                text = subtitle
                textSize = 11f
                setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                setPadding(0, UiKit.dp(context, 2), 0, UiKit.dp(context, 8))
            })
        } else {
            container.addView(android.view.View(context), android.widget.LinearLayout.LayoutParams(1, UiKit.dp(context, 8)))
        }

        val listCol = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        val scroll = android.widget.ScrollView(context).apply {
            isFocusable = false
            descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(listCol)
        }
        container.addView(
            scroll,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val gap = UiKit.dp(context, 6)
        var targetFocusView: View? = null

        options.forEachIndexed { idx, opt ->
            val row = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                val fill = when {
                    opt.selected -> "#133528"
                    opt.accentHex == UiKit.NES_RED || opt.accentHex == UiKit.CORAL_RED -> "#2E1518"
                    opt.accentHex == UiKit.AMBER -> "#241D10"
                    else -> UiKit.SURFACE_KEY
                }
                val stroke = when {
                    opt.selected -> UiKit.EMERALD
                    opt.accentHex != null -> opt.accentHex
                    else -> UiKit.BORDER_SUBTLE
                }
                background = UiKit.makeKeyDrawable(context, fillHex = fill, strokeHex = stroke, radiusDp = 7)
                setPadding(UiKit.dp(context, 12), UiKit.dp(context, 10), UiKit.dp(context, 12), UiKit.dp(context, 10))
                setOnClickListener {
                    dialog.dismiss()
                    opt.onClick()
                }
            }
            row.addView(android.widget.TextView(context).apply {
                text = if (opt.selected) "✓ ${opt.label}" else opt.label
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor(if (opt.selected) "#D1FAE5" else UiKit.TEXT_MAIN))
            })
            if (!opt.subtitle.isNullOrBlank()) {
                row.addView(android.widget.TextView(context).apply {
                    text = opt.subtitle
                    textSize = 11f
                    setTextColor(Color.parseColor(UiKit.TEXT_MUTED))
                    setPadding(0, UiKit.dp(context, 2), 0, 0)
                })
            }
            if (idx == initialFocusIndex) {
                targetFocusView = row
            }
            listCol.addView(
                row,
                android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            )
        }

        val closeBtn = UiKit.makeHardwareButton(
            context, "Закрыть",
            fillHex = UiKit.SURFACE_KEY_ALT, textHex = UiKit.TEXT_MUTED, textSizeSp = 12f
        ).apply {
            setOnClickListener { dialog.dismiss() }
        }
        container.addView(
            closeBtn,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(context, 6) }
        )

        dialog.setContentView(container)
        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.88f).toInt().coerceAtMost(UiKit.dp(context, 520))
        val h = (dm.heightPixels * 0.84f).toInt().coerceAtMost(UiKit.dp(context, 580))
        dialog.window?.setLayout(w, h)
        dialog.setOnDismissListener { onDismiss?.invoke() }
        if ((context as? Activity)?.let { it.isFinishing || it.isDestroyed } == true) return
        runCatching { dialog.show() }.onSuccess {
            targetFocusView?.let { v -> v.post { v.requestFocus() } }
        }
    }

    fun showShaderPickerDialog(
        context: Context,
        title: String,
        current: ShaderPreset,
        isTv: Boolean = false,
        onChosen: (ShaderPreset) -> Unit,
        onDismiss: (() -> Unit)? = null
    ) {
        val all = ShaderPreset.forDevice(isTv)
        val currentIdx = all.indexOf(current).coerceAtLeast(0)
        val opts = all.map { preset ->
            DarkMenuOption(
                label = preset.label,
                subtitle = preset.description,
                selected = preset == current,
                onClick = { onChosen(preset) }
            )
        }
        showDarkActionDialog(
            context = context,
            title = title,
            subtitle = if (isTv) {
                "По умолчанию для ТВ: «xBR 2× / 2× NEON» (плавные 60 FPS)"
            } else {
                "Для телефона — CUT3 · Для PS1 — 2× NEON HD"
            },
            accentHex = UiKit.AMBER,
            options = opts,
            initialFocusIndex = currentIdx,
            onDismiss = onDismiss
        )
    }

    fun showPs2ResPickerDialog(
        context: Context,
        current: String,
        onChosen: (String) -> Unit,
        onDismiss: (() -> Unit)? = null
    ) {
        val norm = normalizePs2ResScale(current)
        val effTag = ps2ResMultiplierTag(getPs2DeviceProfile(context).recommendedResScale)
        val currentIdx = PS2_RES_OPTIONS.indexOfFirst { it.value == norm }.coerceAtLeast(0)
        val opts = PS2_RES_OPTIONS.map { opt ->
            val label = if (opt.value == "auto") "Авто (под устройство · $effTag)" else opt.title
            DarkMenuOption(
                label = label,
                subtitle = opt.subtitle,
                accentHex = opt.accentHex,
                selected = opt.value == norm,
                onClick = { onChosen(opt.value) }
            )
        }
        showDarkActionDialog(
            context = context,
            title = "Внутреннее разрешение PS2 (PCSX2)",
            subtitle = "База PS2 ~640×448 (480p) · До 2K/4K/5K (смена перезапустит ядро в игре)",
            accentHex = UiKit.PS2_CYAN,
            options = opts,
            initialFocusIndex = currentIdx,
            onDismiss = onDismiss
        )
    }
}
