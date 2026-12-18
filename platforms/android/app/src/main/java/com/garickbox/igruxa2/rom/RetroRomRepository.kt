package com.garickbox.igruxa2.rom

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.ConsoleSystem
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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
            val entry = arr.optJSONObject(i)?.let(RomEntry::fromJson) ?: continue
            if (entry.fileExists()) list += entry
        }
        return list.sortedWith(compareByDescending<RomEntry> { it.lastPlayedAt }.thenByDescending { it.addedAt })
    }

    @Synchronized
    fun markPlayed(romId: String) {
        saveIndex(listRoms().map { if (it.id == romId) it.copy(lastPlayedAt = System.currentTimeMillis()) else it })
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

    fun copyUriToFile(uri: Uri, target: File): Result<File> = runCatching {
        openUriStream(uri)?.use { input ->
            FileOutputStream(target).use { out -> input.copyTo(out, 65536) }
        } ?: error("Не удалось открыть поток файла")
        target
    }

    @Synchronized
    fun importPayloads(
        payloads: List<Pair<String, ByteArray>>,
        preferredTitle: String? = null,
        hintSystem: ConsoleSystem? = null,
    ): List<RomEntry> {
        if (payloads.isEmpty()) return emptyList()
        val tmpDir = File(context.cacheDir, "rom_mem_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val files = payloads.map { (raw, bytes) ->
                File(tmpDir, sanitizeName(raw)).also { it.writeBytes(bytes) }
            }
            val boot = pickBootFile(files) ?: files.first()
            return listOf(importFilesFolder(files, boot, preferredTitle, hintSystem))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    fun importFile(
        sourceFile: File,
        preferredTitle: String? = null,
        hintSystem: ConsoleSystem? = null,
    ): Result<RomEntry> = runCatching {
        require(sourceFile.isFile && sourceFile.length() > 0L) { "Файл пуст или отсутствует: ${sourceFile.name}" }
        val isZip = isZipArchive(sourceFile)
        if (!isZip) {
            return@runCatching importFilesFolder(listOf(sourceFile), sourceFile, preferredTitle, hintSystem)
        }
        val extractDir = File(context.cacheDir, "rom_zip_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val extracted = extractZipStreaming(sourceFile, extractDir)
            require(extracted.isNotEmpty()) { "В архиве не найдены поддерживаемые образы" }
            val boot = pickBootFile(extracted) ?: extracted.first()
            importFilesFolder(extracted, boot, preferredTitle ?: cleanTitle(sourceFile.name), hintSystem)
        } finally {
            extractDir.deleteRecursively()
        }
    }

    fun importExternalUri(uri: Uri, hintSystem: ConsoleSystem? = null): Result<RomEntry> = runCatching {
        val rawName = resolveDisplayName(uri) ?: "game.bin"
        val sizeHint = resolveSizeBytes(uri)
        listRoms().firstOrNull {
            it.fileName.equals(rawName, ignoreCase = true) && (sizeHint <= 0L || it.sizeBytes == sizeHint)
        }?.let { return@runCatching it }

        val tmp = File(context.cacheDir, "import_${System.currentTimeMillis()}_${sanitizeName(rawName)}")
        try {
            copyUriToFile(uri, tmp).getOrThrow()
            importFile(tmp, preferredTitle = cleanTitle(rawName), hintSystem = hintSystem).getOrThrow()
        } finally {
            tmp.delete()
        }
    }

    @Synchronized
    private fun importFilesFolder(
        sources: List<File>,
        bootSource: File,
        preferredTitle: String?,
        hintSystem: ConsoleSystem?,
    ): RomEntry {
        val now = System.currentTimeMillis()
        val safeName = sanitizeName(bootSource.name)
        val ext = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val totalSrc = sources.sumOf { it.length() }
        val sys = hintSystem ?: ConsoleSystem.fromExtension(ext, totalSrc) ?: ConsoleSystem.NES
        val slug = sha1Short(safeName.toByteArray() + now.toString().toByteArray())
        val folder = File(romsDir, "${sys.id}_$slug").apply { mkdirs() }
        var bootFile = File(folder, safeName)
        var totalSize = 0L
        for (src in sources) {
            val dst = File(folder, sanitizeName(src.name))
            FileInputStream(src).use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out, 65536) } }
            totalSize += dst.length()
            if (src.absolutePath == bootSource.absolutePath) bootFile = dst
        }
        val title = preferredTitle?.takeIf { it.isNotBlank() } ?: cleanTitle(safeName)
        val id = "${sys.id}_${sha1Short(bootFile.absolutePath.toByteArray())}"
        val entry = RomEntry(id, title, bootFile.name, sys, bootFile.absolutePath, totalSize, now, now)
        saveIndex(listRoms().filterNot { it.id == id } + entry)
        return entry
    }

    private fun extractZipStreaming(zipFile: File, dstDir: File): List<File> {
        val outFiles = mutableListOf<File>()
        val buf = ByteArray(65536)
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (!e.isDirectory) {
                    val name = sanitizeName(File(e.name).name)
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val known = ConsoleSystem.isRetroExternalExtension(ext, e.size.coerceAtLeast(0L)) != null ||
                        ext in setOf("bin", "img", "sub", "cue", "m3u")
                    if (known) {
                        val outFile = File(dstDir, name)
                        FileOutputStream(outFile).use { out ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                        outFiles += outFile
                    }
                }
                zis.closeEntry()
            }
        }
        return outFiles
    }

    private fun isZipArchive(file: File): Boolean {
        if (file.name.lowercase(Locale.ROOT).endsWith(".zip")) return true
        return runCatching {
            FileInputStream(file).use {
                val h = ByteArray(2)
                it.read(h) == 2 && h[0] == 0x50.toByte() && h[1] == 0x4B.toByte()
            }
        }.getOrDefault(false)
    }

    private fun pickBootFile(files: List<File>): File? {
        val priority = listOf("m3u", "cue", "pbp", "chd", "nes", "fds", "md", "gen", "sfc", "smc", "gba", "gb", "gbc", "n64", "z64", "nds", "cso", "iso", "img", "bin")
        for (ext in priority) {
            files.firstOrNull { it.extension.equals(ext, ignoreCase = true) }?.let { return it }
        }
        return files.maxByOrNull { it.length() }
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
