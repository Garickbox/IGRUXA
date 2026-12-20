package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.DeviceTier
import com.garickbox.igruxa2.Thermals
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bidirectional PS1 Auto-Tune v2 aligned with donor levers ([DeviceTier], [Thermals]):
 * - Gates SwanStation behind a real verified PS1 BIOS (prevents black screen on HLE).
 * - Walks a beauty-first quality ladder (0..4) upward when FPS & temps have headroom,
 *   rolls back 1 step on drop, and stores a ceiling to prevent sawtooth oscillation.
 * - Keeps a separate TV streaming profile (leaves encoder headroom, caps scale at 2x).
 * - Escalates SwanStation black screens: Auto (HW GLES) -> Software -> PCSX-ReARMed.
 * - Mirrors all per-game records into `<romsDir>/system/config/ps1_autotune.json`.
 */
object Ps1AutoTune {
    private const val PREFS = "igruxa_ps1_autotune"
    private const val KEY_PREFIX = "game_"
    private const val CONFIG_FILE = "ps1_autotune.json"

    // Quality ladder levels:
    // 0 = PCSX-ReARMed Performance (frameskip 1, no dither — last resort)
    // 1 = PCSX-ReARMed Clean 1x (frameskip 0, dither on)
    // 2 = PCSX-ReARMed NEON HD (enhanced resolution, frameskip 0)
    // 3 = SwanStation 2x (true color, scaled dither)
    // 4 = SwanStation 3x + PGXP (capped at level 3 while casting to TV)
    const val MIN_LEVEL = 0
    const val MAX_LEVEL = 4
    const val MAX_TV_LEVEL = 3
    private const val OVERHEAT_CPU_C = 72f
    private const val OVERHEAT_BAT_C = 42f

    data class Record(
        val enabled: Boolean,
        val manualDisabled: Boolean,
        val tierLabel: String,
        val previousCore: String?,
        val appliedCore: String?,
        val previousPreset: String?,
        val appliedPreset: String?,
        val qualityLevel: Int,
        val maxSafeLevel: Int,
        val tvMaxLevel: Int,
        val swanRenderer: String, // "Auto" | "Software"
        val swanFailed: Boolean,
        val goodStreak: Int,
        val changes: List<String>,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("enabled", enabled)
            .put("manualDisabled", manualDisabled)
            .put("tierLabel", tierLabel)
            .put("previousCore", previousCore ?: JSONObject.NULL)
            .put("appliedCore", appliedCore ?: JSONObject.NULL)
            .put("previousPreset", previousPreset ?: JSONObject.NULL)
            .put("appliedPreset", appliedPreset ?: JSONObject.NULL)
            .put("qualityLevel", qualityLevel)
            .put("maxSafeLevel", maxSafeLevel)
            .put("tvMaxLevel", tvMaxLevel)
            .put("swanRenderer", swanRenderer)
            .put("swanFailed", swanFailed)
            .put("goodStreak", goodStreak)
            .put("changes", JSONArray(changes))

        companion object {
            fun fromJson(o: JSONObject): Record {
                val arr = o.optJSONArray("changes") ?: JSONArray()
                val list = buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i))
                }.filter { it.isNotBlank() }
                val lvl = o.optInt("qualityLevel", 2).coerceIn(MIN_LEVEL, MAX_LEVEL)
                return Record(
                    enabled = o.optBoolean("enabled", true),
                    manualDisabled = o.optBoolean("manualDisabled", false),
                    tierLabel = o.optString("tierLabel", ""),
                    previousCore = if (o.isNull("previousCore")) null else o.optString("previousCore").takeIf { it.isNotBlank() },
                    appliedCore = if (o.isNull("appliedCore")) null else o.optString("appliedCore").takeIf { it.isNotBlank() },
                    previousPreset = if (o.isNull("previousPreset")) null else o.optString("previousPreset").takeIf { it.isNotBlank() },
                    appliedPreset = if (o.isNull("appliedPreset")) null else o.optString("appliedPreset").takeIf { it.isNotBlank() },
                    qualityLevel = lvl,
                    maxSafeLevel = o.optInt("maxSafeLevel", MAX_LEVEL).coerceIn(MIN_LEVEL, MAX_LEVEL),
                    tvMaxLevel = o.optInt("tvMaxLevel", MAX_TV_LEVEL).coerceIn(MIN_LEVEL, MAX_TV_LEVEL),
                    swanRenderer = o.optString("swanRenderer", "Auto").ifBlank { "Auto" },
                    swanFailed = o.optBoolean("swanFailed", false),
                    goodStreak = o.optInt("goodStreak", 0),
                    changes = list,
                )
            }
        }
    }

    sealed class StepDecision {
        data object None : StepDecision()
        data class UpdateLive(val message: String, val level: Int) : StepDecision()
        data class Restart(val message: String) : StepDecision()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context, romId: String): Record? {
        val raw = prefs(context).getString(KEY_PREFIX + romId, null) ?: return null
        return runCatching { Record.fromJson(JSONObject(raw)) }.getOrNull()
    }

    private fun save(context: Context, romId: String, record: Record?) {
        prefs(context).edit().apply {
            if (record == null) remove(KEY_PREFIX + romId) else putString(KEY_PREFIX + romId, record.toJson().toString())
        }.apply()
        mirrorAllToDisk(context)
    }

    private fun mirrorAllToDisk(context: Context) {
        val all = prefs(context).all
        val root = JSONObject()
        all.entries.sortedBy { it.key }.forEach { (k, v) ->
            if (k.startsWith(KEY_PREFIX) && v is String) {
                runCatching { root.put(k.removePrefix(KEY_PREFIX), JSONObject(v)) }
            }
        }
        LibrarySystemDirs.writeConfigJson(context, CONFIG_FILE, root.toString(2))
    }

    private fun canUseSwanStation(context: Context, swanFailed: Boolean): Boolean {
        if (swanFailed) return false
        if (!Ps1CoreChoice.SWANSTATION.available(context)) return false
        if (Ps1BiosManager.isPreferHle(context)) return false
        return Ps1BiosManager.hasValidBios(context)
    }

    private fun coreForLevel(context: Context, level: Int, swanFailed: Boolean): Ps1CoreChoice =
        if (level >= 3 && canUseSwanStation(context, swanFailed)) Ps1CoreChoice.SWANSTATION
        else Ps1CoreChoice.PCSX_REARMED

    private fun presetForLevel(level: Int): EnginePreset = when {
        level <= 0 -> EnginePreset.PERFORMANCE
        level == 1 -> EnginePreset.BALANCED
        else -> EnginePreset.GRAPHICS
    }

    private fun changesFor(level: Int, core: Ps1CoreChoice, renderer: String, biosOk: Boolean): List<String> =
        if (core == Ps1CoreChoice.SWANSTATION) {
            val scale = if (level >= 4) 3 else 2
            val pgxp = if (level >= 4) "вкл" else "выкл"
            listOf("ядро → SwanStation ($renderer)", "масштаб → ${scale}×", "PGXP → $pgxp", "TrueColor → вкл")
        } else when {
            level <= 0 -> listOf("ядро → PCSX-ReARMed", "режим → Скорость", "frameskip → 1", "dither → выкл")
            level == 1 -> listOf("ядро → PCSX-ReARMed", "режим → Баланс", "frameskip → 0", "dither → вкл")
            else -> buildList {
                add("ядро → PCSX-ReARMed")
                add("NEON HD → вкл")
                add("frameskip → 0")
                if (!biosOk) add("SwanStation пропущен (нет PS1 BIOS)")
            }
        }

    fun ensureApplied(context: Context, romId: String): Record {
        load(context, romId)?.let { existing ->
            // Re-validate BIOS gate for existing Auto-Tune records so stale SwanStation records never black-screen.
            if (existing.enabled && !existing.manualDisabled && existing.appliedCore == Ps1CoreChoice.SWANSTATION.id && !canUseSwanStation(context, existing.swanFailed)) {
                val fixedLevel = existing.qualityLevel.coerceAtMost(2)
                val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
                val fixed = existing.copy(
                    appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                    appliedPreset = presetForLevel(fixedLevel).id,
                    qualityLevel = fixedLevel,
                    changes = changesFor(fixedLevel, Ps1CoreChoice.PCSX_REARMED, existing.swanRenderer, biosOk),
                )
                save(context, romId, fixed)
                LibrarySystemDirs.appendLaunchLog(context, "AutoTune: откат с SwanStation на PCSX-ReARMed (нет валидного PS1 BIOS или включён HLE)")
                return fixed
            }
            return existing
        }

        val lowEnd = DeviceTier.isLowEnd(context)
        val cores = DeviceTier.coreCount()
        val soc = DeviceTier.socModel()
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val swanOk = canUseSwanStation(context, swanFailed = false)
        val prevCore = RetroDiagnostics.getPs1CoreChoice(context)
        val prevPreset = RetroDisplayController.getPreset(context)

        val startLevel = when {
            lowEnd -> 0
            swanOk && cores >= 8 -> 3 // Start safely at 2x; live ladder can climb to 3x+PGXP
            cores >= 6 -> 2
            else -> 1
        }
        val core = coreForLevel(context, startLevel, swanFailed = false)
        val tierLabel = when {
            lowEnd -> "Эконом ($cores ядер · $soc)"
            startLevel >= 3 -> "Флагман ($cores ядер · $soc)"
            startLevel == 2 -> "HD ($cores ядер · $soc)"
            else -> "Баланс ($cores ядер · $soc)"
        }
        val record = Record(
            enabled = true,
            manualDisabled = false,
            tierLabel = tierLabel,
            previousCore = prevCore.id,
            appliedCore = core.id,
            previousPreset = prevPreset.id,
            appliedPreset = presetForLevel(startLevel).id,
            qualityLevel = startLevel,
            maxSafeLevel = if (swanOk) MAX_LEVEL else 2,
            tvMaxLevel = if (swanOk) MAX_TV_LEVEL else 2,
            swanRenderer = "Auto",
            swanFailed = false,
            goodStreak = 0,
            changes = changesFor(startLevel, core, "Auto", biosOk),
        )
        save(context, romId, record)
        return record
    }

    fun effectiveCore(context: Context, romId: String?): Ps1CoreChoice {
        if (romId.isNullOrBlank()) return RetroDiagnostics.getPs1CoreChoice(context)
        val rec = load(context, romId)
        if (rec != null && rec.enabled && !rec.manualDisabled) {
            val wanted = Ps1CoreChoice.fromId(rec.appliedCore)
            if (wanted == Ps1CoreChoice.SWANSTATION && !canUseSwanStation(context, rec.swanFailed)) {
                return Ps1CoreChoice.PCSX_REARMED
            }
            if (wanted.available(context)) return wanted
        }
        return RetroDiagnostics.getPs1CoreChoice(context)
    }

    fun effectivePreset(context: Context, romId: String?): EnginePreset {
        if (romId.isNullOrBlank()) return RetroDisplayController.getPreset(context)
        val rec = load(context, romId)
        if (rec != null && rec.enabled && !rec.manualDisabled && rec.appliedPreset != null) {
            return EnginePreset.fromId(rec.appliedPreset)
        }
        return RetroDisplayController.getPreset(context)
    }

    fun effectiveQualityLevel(context: Context, romId: String?, tvStreaming: Boolean): Int {
        if (romId.isNullOrBlank()) {
            return when (RetroDisplayController.getPreset(context)) {
                EnginePreset.PERFORMANCE -> 0
                EnginePreset.BALANCED -> 1
                EnginePreset.GRAPHICS -> 2
            }
        }
        val rec = load(context, romId) ?: return 2
        if (!rec.enabled || rec.manualDisabled) {
            return when (RetroDisplayController.getPreset(context)) {
                EnginePreset.PERFORMANCE -> 0
                EnginePreset.BALANCED -> 1
                EnginePreset.GRAPHICS -> if (effectiveCore(context, romId) == Ps1CoreChoice.SWANSTATION) 3 else 2
            }
        }
        val cap = if (tvStreaming) rec.tvMaxLevel else rec.maxSafeLevel
        return rec.qualityLevel.coerceIn(MIN_LEVEL, cap)
    }

    fun effectiveSwanRenderer(context: Context, romId: String?): String {
        if (romId.isNullOrBlank()) return "Auto"
        return load(context, romId)?.swanRenderer ?: "Auto"
    }

    /**
     * Evaluates a rolling frame-rate window (~4s) together with donor [Thermals].
     * Climbs upward when cool & steady, steps down 1 level on frame drop (recording ceiling).
     */
    fun evaluateWindow(context: Context, romId: String, measuredFps: Float, tvStreaming: Boolean): StepDecision {
        val rec = load(context, romId) ?: return StepDecision.None
        if (!rec.enabled || rec.manualDisabled) return StepDecision.None

        Thermals.poll(context, 4000L)
        val overheated = (Thermals.cpu != Thermals.NONE && Thermals.cpu >= OVERHEAT_CPU_C) ||
            (Thermals.battery != Thermals.NONE && Thermals.battery >= OVERHEAT_BAT_C)
        val currentCore = effectiveCore(context, romId)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        val canSwan = canUseSwanStation(context, rec.swanFailed)
        val hardCap = when {
            tvStreaming && canSwan -> rec.tvMaxLevel.coerceAtMost(MAX_TV_LEVEL)
            tvStreaming -> 2
            canSwan -> rec.maxSafeLevel
            else -> 2
        }
        val cur = rec.qualityLevel.coerceIn(MIN_LEVEL, hardCap)
        val dropThreshold = if (tvStreaming) 54f else 50f
        val climbThreshold = if (tvStreaming) 58.5f else 57f

        if (measuredFps < dropThreshold || (overheated && cur > 1)) {
            if (cur <= MIN_LEVEL) return StepDecision.None
            val nextLevel = cur - 1
            val nextCore = coreForLevel(context, nextLevel, rec.swanFailed)
            val newCeil = (cur - 1).coerceAtLeast(MIN_LEVEL)
            val updated = rec.copy(
                qualityLevel = nextLevel,
                maxSafeLevel = if (tvStreaming) rec.maxSafeLevel else minOf(rec.maxSafeLevel, newCeil),
                tvMaxLevel = if (tvStreaming) minOf(rec.tvMaxLevel, newCeil) else rec.tvMaxLevel,
                appliedCore = nextCore.id,
                appliedPreset = presetForLevel(nextLevel).id,
                goodStreak = 0,
                changes = changesFor(nextLevel, nextCore, rec.swanRenderer, biosOk),
            )
            save(context, romId, updated)
            val reason = if (overheated) "нагрев" else "${measuredFps.toInt()} fps"
            val tag = if (tvStreaming) "ТВ-авто" else "Авто"
            LibrarySystemDirs.appendLaunchLog(context, "$tag: шаг вниз $cur→$nextLevel ($reason)")
            return if (nextCore != currentCore) {
                StepDecision.Restart("$tag: $reason → откат на ${nextCore.label}")
            } else {
                StepDecision.UpdateLive("$tag: $reason → ступень $nextLevel", nextLevel)
            }
        }

        if (measuredFps >= climbThreshold && !overheated && cur < hardCap) {
            val streak = rec.goodStreak + 1
            if (streak < 3) {
                save(context, romId, rec.copy(goodStreak = streak))
                return StepDecision.None
            }
            val nextLevel = cur + 1
            val nextCore = coreForLevel(context, nextLevel, rec.swanFailed)
            val updated = rec.copy(
                qualityLevel = nextLevel,
                appliedCore = nextCore.id,
                appliedPreset = presetForLevel(nextLevel).id,
                goodStreak = 0,
                changes = changesFor(nextLevel, nextCore, rec.swanRenderer, biosOk),
            )
            save(context, romId, updated)
            val tag = if (tvStreaming) "ТВ-авто" else "Авто"
            LibrarySystemDirs.appendLaunchLog(context, "$tag: шаг вверх $cur→$nextLevel (${measuredFps.toInt()} fps)")
            return if (nextCore != currentCore) {
                StepDecision.Restart("$tag: запас FPS → пробуем ${nextCore.label}")
            } else {
                StepDecision.UpdateLive("$tag: выше качество → ступень $nextLevel", nextLevel)
            }
        }
        return StepDecision.None
    }

    /**
     * Black-screen watchdog for SwanStation:
     * 1) Auto (HW GLES) -> Software renderer
     * 2) Software renderer -> PCSX-ReARMed (guaranteed picture)
     */
    fun recordSwanBlackScreen(context: Context, romId: String): String {
        val base = ensureApplied(context, romId)
        val biosOk = Ps1BiosManager.hasValidBios(context) && !Ps1BiosManager.isPreferHle(context)
        return if (base.swanRenderer != "Software") {
            val updated = base.copy(
                swanRenderer = "Software",
                qualityLevel = base.qualityLevel.coerceIn(2, 3),
                changes = changesFor(base.qualityLevel.coerceIn(2, 3), Ps1CoreChoice.SWANSTATION, "Software", biosOk),
            )
            save(context, romId, updated)
            LibrarySystemDirs.appendLaunchLog(context, "Watchdog: SwanStation (Auto/GL) 0 кадров за 3.5с → повтор через Software")
            "SwanStation (GL) не дал картинку → пробуем Software"
        } else {
            val fallbackLevel = 2
            val updated = base.copy(
                swanFailed = true,
                appliedCore = Ps1CoreChoice.PCSX_REARMED.id,
                appliedPreset = EnginePreset.GRAPHICS.id,
                qualityLevel = fallbackLevel,
                maxSafeLevel = 2,
                tvMaxLevel = 2,
                changes = changesFor(fallbackLevel, Ps1CoreChoice.PCSX_REARMED, "Software", biosOk),
            )
            save(context, romId, updated)
            LibrarySystemDirs.appendLaunchLog(context, "Watchdog: SwanStation (Software) 0 кадров за 3.5с → откат на PCSX-ReARMed HD")
            "SwanStation не дал картинку → откат на PCSX-ReARMed"
        }
    }

    fun markManualOverride(context: Context, romId: String) {
        val rec = load(context, romId) ?: return
        if (!rec.manualDisabled) {
            save(context, romId, rec.copy(enabled = false, manualDisabled = true))
        }
    }

    fun reset(context: Context, romId: String): Boolean {
        val rec = load(context, romId) ?: return false
        rec.previousCore?.let { prev ->
            val choice = Ps1CoreChoice.fromId(prev)
            if (choice.available(context)) RetroDiagnostics.setPs1CoreChoice(context, choice)
        }
        rec.previousPreset?.let { prev ->
            RetroDisplayController.setPreset(context, EnginePreset.fromId(prev))
        }
        save(context, romId, null)
        return true
    }

    fun shortLabel(context: Context, romId: String?): String {
        if (romId.isNullOrBlank()) return "Авто"
        val rec = load(context, romId) ?: return "Авто"
        return if (rec.manualDisabled) "Авто: ручной" else "Авто: ур.${rec.qualityLevel}"
    }

    fun describe(context: Context, romId: String): String {
        val rec = load(context, romId) ?: return "Авто-подбор не применялся"
        if (rec.manualDisabled) return "Выкл (ручные настройки приоритетны)"
        return "${rec.tierLabel} [ур.${rec.qualityLevel}/${rec.maxSafeLevel}]: ${rec.changes.joinToString(", ")}"
    }
}
