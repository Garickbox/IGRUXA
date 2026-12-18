package com.garickbox.igruxa2.rgpack

import android.content.Context
import org.json.JSONArray
import java.io.File

class RgPackStore(context: Context) {
    private val dir = File(context.filesDir, "retro/rgpacks").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")

    fun packFolder(id: String): File = File(dir, safeId(id)).apply { mkdirs() }

    @Synchronized
    fun listPacks(): List<InstalledRgPack> {
        if (!indexFile.isFile) return emptyList()
        val arr = runCatching { JSONArray(indexFile.readText()) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<InstalledRgPack>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i)?.let(InstalledRgPack::fromJson) ?: continue
            out += item
        }
        return out.sortedByDescending { it.installedAt }
    }

    @Synchronized
    fun upsert(pack: InstalledRgPack) {
        val next = listPacks().filterNot { it.id == pack.id } + pack
        writeIndex(next)
    }

    @Synchronized
    fun remove(packId: String) {
        val folder = File(dir, safeId(packId))
        if (folder.exists()) folder.deleteRecursively()
        writeIndex(listPacks().filterNot { it.id == packId })
    }

    private fun writeIndex(items: List<InstalledRgPack>) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        indexFile.writeText(arr.toString())
    }

    private fun safeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "pack" }
}
