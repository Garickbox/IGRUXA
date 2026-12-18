package com.garickbox.igruxa2.rom

import com.garickbox.igruxa2.catalog.ConsoleSystem
import org.json.JSONObject
import java.io.File

data class RomEntry(
    val id: String,
    val title: String,
    val fileName: String,
    val system: ConsoleSystem,
    val filePath: String,
    val sizeBytes: Long,
    val addedAt: Long,
    val lastPlayedAt: Long = 0L,
) {
    fun fileExists(): Boolean = File(filePath).exists()

    fun formattedSize(): String = RetroRomRepository.formatBytes(sizeBytes)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("fileName", fileName)
        .put("system", system.id)
        .put("filePath", filePath)
        .put("sizeBytes", sizeBytes)
        .put("addedAt", addedAt)
        .put("lastPlayedAt", lastPlayedAt)

    companion object {
        fun fromJson(obj: JSONObject): RomEntry? {
            val id = obj.optString("id").trim()
            val path = obj.optString("filePath").trim()
            if (id.isEmpty() || path.isEmpty()) return null
            val fileName = obj.optString("fileName").ifBlank { File(path).name }
            return RomEntry(
                id = id,
                title = obj.optString("title").ifBlank { RetroRomRepository.cleanTitle(fileName) },
                fileName = fileName,
                system = ConsoleSystem.fromId(obj.optString("system")),
                filePath = path,
                sizeBytes = obj.optLong("sizeBytes", 0L),
                addedAt = obj.optLong("addedAt", 0L),
                lastPlayedAt = obj.optLong("lastPlayedAt", 0L),
            )
        }
    }
}
