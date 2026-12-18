package com.garickbox.igruxa2.rgpack

import com.garickbox.igruxa2.catalog.ConsoleSystem
import org.json.JSONArray
import org.json.JSONObject

data class RgPackGame(
    val id: String,
    val title: String,
    val system: ConsoleSystem,
    val fileName: String,
    val entry: String,
    val url: String,
    val genre: String,
    val description: String,
    val sizeBytes: Long,
)

data class RgPackBios(
    val fileName: String,
    val entry: String,
    val url: String,
    val system: String,
)

data class RgPackManifest(
    val schema: Int,
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val author: String,
    val games: List<RgPackGame>,
    val bios: List<RgPackBios>,
) {
    companion object {
        const val SUPPORTED_SCHEMA = 1

        fun fromJson(raw: String, fallbackName: String): RgPackManifest {
            val obj = JSONObject(raw)
            val schema = obj.optInt("schema", SUPPORTED_SCHEMA)
            if (schema != SUPPORTED_SCHEMA) {
                error("Unsupported .rgpack schema: $schema (поддерживается v$SUPPORTED_SCHEMA)")
            }
            val packName = obj.optString("name").ifBlank { fallbackName }
            val packId = obj.optString("id").ifBlank {
                packName.lowercase().replace(Regex("[^a-z0-9._-]"), "_").ifBlank { "pack" }
            }
            val gamesArr = obj.optJSONArray("games") ?: JSONArray()
            val games = mutableListOf<RgPackGame>()
            for (i in 0 until gamesArr.length()) {
                val g = gamesArr.optJSONObject(i) ?: continue
                val sys = ConsoleSystem.fromId(g.optString("system"))
                val entry = g.optString("entry").trim()
                val url = g.optString("url").trim()
                val fileName = g.optString("fileName")
                    .ifBlank { entry.substringAfterLast('/') }
                    .ifBlank { url.substringAfterLast('/').substringBefore('?') }
                    .ifBlank { "${sys.id}_$i.bin" }
                games += RgPackGame(
                    id = g.optString("id", "${packId}_$i"),
                    title = g.optString("title", fileName.substringBeforeLast('.')),
                    system = sys,
                    fileName = fileName,
                    entry = entry,
                    url = url,
                    genre = g.optString("genre", sys.badge),
                    description = g.optString("description", packName),
                    sizeBytes = g.optLong("sizeBytes", 0L),
                )
            }
            val biosArr = obj.optJSONArray("bios") ?: JSONArray()
            val bios = mutableListOf<RgPackBios>()
            for (i in 0 until biosArr.length()) {
                val b = biosArr.optJSONObject(i) ?: continue
                val entry = b.optString("entry").trim()
                val url = b.optString("url").trim()
                if (entry.isEmpty() && url.isEmpty()) continue
                val fileName = b.optString("fileName")
                    .ifBlank { entry.substringAfterLast('/') }
                    .ifBlank { url.substringAfterLast('/').substringBefore('?') }
                    .ifBlank { "scph5501.bin" }
                bios += RgPackBios(
                    fileName = fileName,
                    entry = entry,
                    url = url,
                    system = b.optString("system", "ps1"),
                )
            }
            return RgPackManifest(
                schema = schema,
                id = packId,
                name = packName,
                version = obj.optString("version", "1.0"),
                description = obj.optString("description", ""),
                author = obj.optString("author", ""),
                games = games,
                bios = bios,
            )
        }
    }
}

data class InstalledRgPack(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val gameCount: Int,
    val installedRomCount: Int,
    val installedAt: Long,
    val sourceLabel: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("version", version)
        .put("description", description)
        .put("gameCount", gameCount)
        .put("installedRomCount", installedRomCount)
        .put("installedAt", installedAt)
        .put("sourceLabel", sourceLabel)

    companion object {
        fun fromJson(obj: JSONObject): InstalledRgPack? {
            val id = obj.optString("id").trim()
            if (id.isEmpty()) return null
            return InstalledRgPack(
                id = id,
                name = obj.optString("name", id),
                version = obj.optString("version", "1.0"),
                description = obj.optString("description", ""),
                gameCount = obj.optInt("gameCount", 0),
                installedRomCount = obj.optInt("installedRomCount", 0),
                installedAt = obj.optLong("installedAt", 0L),
                sourceLabel = obj.optString("sourceLabel", ""),
            )
        }
    }
}
