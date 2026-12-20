package com.garickbox.igruxa2.ui.retro

import android.content.Context
import com.garickbox.igruxa2.DeviceTier
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-game PS1 Auto-Tune modeled after the donor's AutoTuneStore contract:
 * - Probes hardware using the donor's [DeviceTier] (RAM, cores, low-RAM flag, SoC).
 * - Records every lever it changed alongside its previous value.
 * - Any manual override by the player disables Auto-Tune for that game.
 * - One-tap [reset] restores all recorded previous values and forgets the entry.
 */
object Ps1AutoTune {
    private const val PREFS = "igruxa_ps1_autotune"
    private const val KEY_PREFIX = "game_"

    data class Record(
        val enabled: Boolean,
        val manualDisabled: Boolean,
        val tierLabel: String,
        val previousCore: String?,
        val appliedCore: String?,
        val previousPreset: String?,
        val appliedPreset: String?,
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
            .put("changes", JSONArray(changes))

        companion object {
            fun fromJson(o: JSONObject): Record {
                val arr = o.optJSONArray("changes") ?: JSONArray()
                val list = buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i))
                }.filter { it.isNotBlank() }
                return Record(
                    enabled = o.optBoolean("enabled", true),
                    manualDisabled = o.optBoolean("manualDisabled", false),
                    tierLabel = o.optString("tierLabel", ""),
                    previousCore = if (o.isNull("previousCore")) null else o.optString("previousCore").takeIf { it.isNotBlank() },
                    appliedCore = if (o.isNull("appliedCore")) null else o.optString("appliedCore").takeIf { it.isNotBlank() },
                    previousPreset = if (o.isNull("previousPreset")) null else o.optString("previousPreset").takeIf { it.isNotBlank() },
                    appliedPreset = if (o.isNull("appliedPreset")) null else o.optString("appliedPreset").takeIf { it.isNotBlank() },
                    changes = list,
                )
            }
        }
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
    }

    private data class Plan(
        val core: Ps1CoreChoice,
        val preset: EnginePreset,
        val tierLabel: String,
        val changes: List<String>,
    )

    /**
     * Seeds optimal PS1 levers for [romId] on first launch (or when re-enabled after reset)
     * without ever overriding a game the player tuned manually.
     */
    fun ensureApplied(context: Context, romId: String): Record {
        load(context, romId)?.let { existing ->
            return existing
        }
        val lowEnd = DeviceTier.isLowEnd(context)
        val cores = DeviceTier.coreCount()
        val soc = DeviceTier.socModel()
        val swanOk = Ps1CoreChoice.SWANSTATION.available(context)
        val prevCore = RetroDiagnostics.getPs1CoreChoice(context)
        val prevPreset = RetroDisplayController.getPreset(context)

        val plan = if (lowEnd) {
            Plan(
                core = Ps1CoreChoice.PCSX_REARMED,
                preset = EnginePreset.PERFORMANCE,
                tierLabel = "Эконом ($cores ядер · $soc)",
                changes = listOf("ядро → PCSX-ReARMed", "режим → Скорость", "frameskip → 1", "dithering → выкл"),
            )
        } else if (swanOk && cores >= 8) {
            Plan(
                core = Ps1CoreChoice.SWANSTATION,
                preset = EnginePreset.GRAPHICS,
                tierLabel = "Флагман ($cores ядер · $soc)",
                changes = listOf("ядро → SwanStation HD", "масштаб → 2×", "PGXP → вкл"),
            )
        } else {
            Plan(
                core = Ps1CoreChoice.PCSX_REARMED,
                preset = EnginePreset.BALANCED,
                tierLabel = "Баланс ($cores ядер · $soc)",
                changes = listOf("ядро → PCSX-ReARMed", "режим → Баланс", "frameskip → 0"),
            )
        }

        val record = Record(
            enabled = true,
            manualDisabled = false,
            tierLabel = plan.tierLabel,
            previousCore = prevCore.id,
            appliedCore = plan.core.id,
            previousPreset = prevPreset.id,
            appliedPreset = plan.preset.id,
            changes = plan.changes,
        )
        save(context, romId, record)
        return record
    }

    /** Returns the effective PS1 core for [romId] (respecting manual override if disabled). */
    fun effectiveCore(context: Context, romId: String?): Ps1CoreChoice {
        if (romId.isNullOrBlank()) return RetroDiagnostics.getPs1CoreChoice(context)
        val rec = load(context, romId)
        if (rec != null && rec.enabled && !rec.manualDisabled) {
            val wanted = Ps1CoreChoice.fromId(rec.appliedCore)
            if (wanted.available(context)) return wanted
        }
        return RetroDiagnostics.getPs1CoreChoice(context)
    }

    /** Returns the effective preset for [romId] (respecting manual override if disabled). */
    fun effectivePreset(context: Context, romId: String?): EnginePreset {
        if (romId.isNullOrBlank()) return RetroDisplayController.getPreset(context)
        val rec = load(context, romId)
        if (rec != null && rec.enabled && !rec.manualDisabled && rec.appliedPreset != null) {
            return EnginePreset.fromId(rec.appliedPreset)
        }
        return RetroDisplayController.getPreset(context)
    }

    /**
     * Mirrors AutoTuneStore.withAutoTuneOffForManualChange: once the player
     * adjusts a lever manually for this game, Auto-Tune steps aside until reset.
     */
    fun markManualOverride(context: Context, romId: String) {
        val rec = load(context, romId) ?: return
        if (!rec.manualDisabled) {
            save(context, romId, rec.copy(enabled = false, manualDisabled = true))
        }
    }

    /** Restores recorded previous global core/preset if any and clears the game record. */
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
        return if (rec.manualDisabled) "Авто: ручной" else "Авто: сброс"
    }

    fun describe(context: Context, romId: String): String {
        val rec = load(context, romId) ?: return "Авто-подбор не применялся"
        if (rec.manualDisabled) return "Выкл (ручные настройки приоритетны)"
        return "${rec.tierLabel}: ${rec.changes.joinToString(", ")}"
    }
}
