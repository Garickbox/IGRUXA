package com.garickbox.igruxa2.rom

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

class RetroRomRepository(private val context: Context) {
    private val baseDir = File(context.filesDir, "retro").apply { mkdirs() }
    private val romsDir = File(baseDir, "roms").apply { mkdirs() }
    private val systemDir = Ps1BiosManager.getSystemDir(context)
    private val savesDir = File(baseDir, "saves").apply { mkdirs() }
    private val statesDir = File(baseDir, "states").apply { mkdirs() }
    private val indexFile = File(baseDir, "index.json")

    fun getSystemDirectory(): File = systemDir
    fun getSavesDirectory(): File = savesDir
    fun getSramFile(romId: String): File = File(savesDir, "$romId.sram")
    fun getStateFile(romId: String, slot: Int): File = File(statesDir, "${romId}_slot$slot.state")

    fun saveSram(romId: String, data: ByteArray) {
        if (data.isNotEmpty()) runCatching { getSramFile(romId).writeBytes(data) }
    }

    fun loadSram(romId: String): ByteArray? =
        getSramFile(romId).takeIf { it.isFile && it.length() > 0L }?.let { runCatching { it.readBytes() }.getOrNull() }

    fun saveStateBytes(romId: String, slot: Int, data: ByteArray) {
        if (data.isNotEmpty()) runCatching { getStateFile(romId, slot).writeBytes(data) }
    }

    fun loadStateBytes(romId: String, slot: Int): ByteArray? =
        getStateFile(romId, slot).takeIf { it.isFile && it.length() > 0L }?.let { runCatching { it.readBytes() }.getOrNull() }

    @Synchronized
    fun listRoms(): List<RomEntry> {
        if (!indexFile.isFile) return emptyList()
        val arr = runCatching { JSONArray(indexFile.readText()) }.getOrNull() ?: return emptyList()
        val list = mutableListOf<RomEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val entry = RomEntry.fromJson(obj) ?: continue
            if (entry.fileExists()) list += entry
        }
        return list.sortedWith(compareByDescending<RomEntry> { it.lastPlayedAt }.thenByDescending { it.addedAt })
    }

    @Synchronized
    fun markPlayed(romId: String) {
        val updated = listRoms().map { if (it.id == romId) it.copy(lastPlayedAt = System.currentTimeMillis()) else it }
        saveIndex(updated)
    }

    @Synchronized
    fun deleteRom(romId: String) {
        val list = listRoms()
        list.firstOrNull { it.id == romId }?.let { target ->
            val f = File(target.filePath)
            val parent = f.parentFile
            if (parent != null && parent != romsDir && parent.parentFile == romsDir) parent.deleteRecursively()
            else f.delete()
            getSramFile(romId).delete()
        }
        saveIndex(list.filterNot { it.id == romId })
    }

    @Synchronized
    fun importPayloads(
        payloads: List<Pair<String, ByteArray>>,
        preferredTitle: String? = null,
        hintSystem: ConsoleSystem? = null,
    ): List<RomEntry> {
        if (payloads.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val boot = pickBootPayload(payloads) ?: payloads.first()
        val safeName = sanitizeName(boot.first)
        val ext = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val sys = hintSystem ?: ConsoleSystem.fromExtension(ext, payloads.sumOf { it.second.size.toLong() }) ?: ConsoleSystem.NES
        val slug = sha1Short(safeName.toByteArray() + now.toString().toByteArray())
        val folder = File(romsDir, "${sys.id}_$slug").apply { mkdirs() }
        var bootFile = File(folder, safeName)
        var totalSize = 0L
        for ((rawName, bytes) in payloads) {
            val clean = sanitizeName(rawName)
            val dst = File(folder, clean)
            dst.writeBytes(bytes)
            totalSize += bytes.size.toLong()
            if (rawName == boot.first) bootFile = dst
        }
        val title = preferredTitle?.takeIf { it.isNotBlank() } ?: cleanTitle(safeName)
        val id = "${sys.id}_${sha1Short(bootFile.absolutePath.toByteArray())}"
        val entry = RomEntry(id, title, bootFile.name, sys, bootFile.absolutePath, totalSize, now, now)
        val merged = listRoms().filterNot { it.id == id } + entry
        saveIndex(merged)
        return listOf(entry)
    }

    fun importExternalUri(uri: Uri, hintSystem: ConsoleSystem? = null): Result<RomEntry> = runCatching {
        val rawName = resolveDisplayName(uri) ?: "game.bin"
        val sizeHint = resolveSizeBytes(uri)
        listRoms().firstOrNull {
            it.fileName.equals(rawName, ignoreCase = true) && (sizeHint <= 0L || it.sizeBytes == sizeHint)
        }?.let { return@runCatching it }

        val bytes = openUriStream(uri)?.use { it.readBytes() } ?: error("Не удалось прочитать файл $rawName")
        val isZip = rawName.lowercase(Locale.ROOT).endsWith(".zip") ||
            (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        val payloads = if (isZip) unpackZip(bytes) else listOf(rawName to bytes)
        require(payloads.isNotEmpty()) { "В архиве не найдены поддерживаемые образы" }
        importPayloads(payloads, preferredTitle = cleanTitle(rawName), hintSystem = hintSystem).firstOrNull()
            ?: error("Не удалось импортировать $rawName")
    }

    private fun unpackZip(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(bytes.inputStream()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (!e.isDirectory) {
                    val name = File(e.name).name
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (ConsoleSystem.isRetroExternalExtension(ext, e.size.coerceAtLeast(0L)) != null) {
                        out += name to zis.readBytes()
                    }
                }
                zis.closeEntry()
            }
        }
        return out
    }

    private fun pickBootPayload(payloads: List<Pair<String, ByteArray>>): Pair<String, ByteArray>? {
        val priority = listOf("m3u", "cue", "pbp", "chd", "nes", "fds", "md", "gen", "sfc", "smc", "gba", "gb", "gbc", "n64", "z64", "nds", "iso", "bin")
        for (ext in priority) {
            payloads.firstOrNull { it.first.substringAfterLast('.', "").equals(ext, ignoreCase = true) }?.let { return it }
        }
        return payloads.maxByOrNull { it.second.size }
    }

    private fun openUriStream(uri: Uri) =
        if (uri.scheme == "file" && uri.path != null) File(uri.path!!).inputStream()
        else context.contentResolver.openInputStream(uri)

    fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return uri.lastPathSegment
    }

    fun resolveSizeBytes(uri: Uri): Long {
        if (uri.scheme == "file" && uri.path != null) return File(uri.path!!).length()
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) return it.getLong(0)
        }
        return 0L
    }

    private fun saveIndex(list: List<RomEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        indexFile.writeText(arr.toString())
    }

    private fun sanitizeName(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "game.bin" }

    private fun sha1Short(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }.take(12)

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "—"
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            return when {
                mb >= 1.0 -> String.format(Locale.US, "%.1f МБ", mb)
                kb >= 1.0 -> String.format(Locale.US, "%.0f КБ", kb)
                else -> "$bytes Б"
            }
        }

        fun cleanTitle(fileName: String): String =
            fileName.substringBeforeLast('.').replace('_', ' ').replace(Regex("\\s+"), " ").trim().ifBlank { fileName }
    }
}
