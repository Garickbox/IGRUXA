package com.garickbox.igruxa.rom

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.garickbox.igruxa.core.ConsoleSystem
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

data class RomEntry(
    val id: String,
    val title: String,
    val fileName: String,
    val filePath: String,
    val system: ConsoleSystem,
    val sizeBytes: Long,
    val lastPlayedAt: Long,
    val addedAt: Long
)

class RomRepository(private val context: Context) {

    private val romsDir = File(context.filesDir, "roms").apply { mkdirs() }
    private val savesDir = File(context.filesDir, "saves").apply { mkdirs() }
    private val statesDir = File(context.filesDir, "states").apply { mkdirs() }
    private val systemDir = File(context.filesDir, "system").apply { mkdirs() }
    private val indexFile = File(romsDir, "library.json")

    fun getSystemDirectory(): File = systemDir
    fun getSavesDirectory(): File = savesDir

    fun getSramFile(romId: String): File = File(savesDir, "$romId.sram")
    fun getStateFile(romId: String, slot: Int): File = File(statesDir, "${romId}_slot${slot}.state")

    @Synchronized
    fun listRoms(): List<RomEntry> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val raw = indexFile.readText()
            val arr = JSONArray(raw)
            val result = mutableListOf<RomEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val path = obj.getString("filePath")
                if (!File(path).exists()) continue
                result += RomEntry(
                    id = obj.getString("id"),
                    title = obj.getString("title"),
                    fileName = obj.getString("fileName"),
                    filePath = path,
                    system = ConsoleSystem.fromId(obj.optString("system")),
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    lastPlayedAt = obj.optLong("lastPlayedAt", 0L),
                    addedAt = obj.optLong("addedAt", 0L)
                )
            }
            result.sortedWith(
                compareByDescending<RomEntry> { it.lastPlayedAt }
                    .thenByDescending { it.addedAt }
            )
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun markPlayed(romId: String) {
        val current = listRoms().toMutableList()
        val now = System.currentTimeMillis()
        val idx = current.indexOfFirst { it.id == romId }
        if (idx >= 0) {
            current[idx] = current[idx].copy(lastPlayedAt = now)
            saveIndex(current)
        }
    }

    @Synchronized
    fun deleteRom(romId: String) {
        val current = listRoms().toMutableList()
        val removed = current.firstOrNull { it.id == romId }
        if (removed != null) {
            runCatching { File(removed.filePath).delete() }
            current.removeAll { it.id == romId }
            saveIndex(current)
        }
    }

    fun importFromUri(uri: Uri): Result<RomEntry> = runCatching {
        val list = importAllFromUri(uri)
        list.firstOrNull() ?: error("Не найдено поддерживаемых ROM-файлов")
    }

    fun importAllFromUri(uri: Uri): List<RomEntry> {
        val displayName = resolveDisplayName(uri) ?: "game.nes"
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val input = context.contentResolver.openInputStream(uri)
            ?: error("Не удалось открыть выбранный файл")

        return input.use { stream ->
            if (ext == "zip") {
                extractAllSupportedRomsFromZipStream(stream)
            } else {
                val system = ConsoleSystem.fromExtension(ext)
                    ?: error("Неподдерживаемый формат .$ext")
                val bytes = stream.readBytes()
                if (bytes.isEmpty()) error("Файл пуст")
                persistBatch(listOf(Triple(displayName, bytes, system)))
            }
        }
    }

    fun importMultipleUris(uris: List<Uri>): Int {
        var count = 0
        for (uri in uris) {
            runCatching {
                count += importAllFromUri(uri).size
            }
        }
        return count
    }

    fun importFolderTree(treeUri: Uri): Int {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val queue = ArrayDeque<String>()
        queue.add(rootDocId)
        var count = 0
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        var visitedDirs = 0
        while (queue.isNotEmpty() && visitedDirs < 64) {
            visitedDirs++
            val dirId = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (cursor.moveToNext()) {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx) else ""
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            queue.add(docId)
                        } else {
                            val ext = name.substringAfterLast('.', "").lowercase()
                            if (ext == "zip" || ConsoleSystem.fromExtension(ext) != null) {
                                val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                runCatching { count += importAllFromUri(fileUri).size }
                            }
                        }
                    }
                }
            }
        }
        return count
    }

    fun importFromFile(
        fileName: String,
        file: File,
        preferredTitle: String? = null
    ): Result<List<RomEntry>> = runCatching {
        if (!file.exists() || file.length() == 0L) error("Пустой файл")
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext == "zip") {
            extractAllSupportedRomsFromZipFile(file)
        } else {
            val system = ConsoleSystem.fromExtension(ext)
                ?: error("Неизвестное расширение ROM: .$ext")
            persistBatch(listOf(Triple(fileName, file.readBytes(), system)), preferredTitle = preferredTitle)
        }
    }

    fun importBytes(fileName: String, bytes: ByteArray): Result<RomEntry> = runCatching {
        if (bytes.isEmpty()) error("Пустой ROM")
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext == "zip") {
            extractAllSupportedRomsFromZipStream(bytes.inputStream()).first()
        } else {
            val system = ConsoleSystem.fromExtension(ext)
                ?: error("Неизвестное расширение ROM: .$ext")
            persistBatch(listOf(Triple(fileName, bytes, system))).first()
        }
    }

    private fun extractAllSupportedRomsFromZipFile(zipFile: File): List<RomEntry> {
        // Use ISO_8859_1 on API 24+ so CP866 Russian folder/txt names inside ZIPs never crash ZipFile
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val batch = mutableListOf<Triple<String, ByteArray, ConsoleSystem>>()
            ZipFile(zipFile, Charsets.ISO_8859_1).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || entry.name.startsWith("__MACOSX")) continue
                    val baseName = entry.name.substringAfterLast('/')
                    val entryExt = baseName.substringAfterLast('.', "").lowercase()
                    val system = ConsoleSystem.fromExtension(entryExt) ?: continue
                    val romBytes = zf.getInputStream(entry).use { it.readBytes() }
                    if (romBytes.isNotEmpty()) {
                        batch += Triple(baseName, romBytes, system)
                    }
                }
            }
            if (batch.isEmpty()) {
                error("В архиве .zip не найдено ROM-файлов (.nes, .md, .gen, .bin, .sms, .gg)")
            }
            return persistBatch(batch)
        }
        return BufferedInputStream(FileInputStream(zipFile), 64 * 1024).use {
            extractAllSupportedRomsFromZipStream(it)
        }
    }

    private fun extractAllSupportedRomsFromZipStream(rawStream: InputStream): List<RomEntry> {
        val batch = mutableListOf<Triple<String, ByteArray, ConsoleSystem>>()
        val zis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ZipInputStream(BufferedInputStream(rawStream, 64 * 1024), Charsets.ISO_8859_1)
        } else {
            ZipInputStream(BufferedInputStream(rawStream, 64 * 1024))
        }
        zis.use { stream ->
            while (true) {
                val entry = try {
                    stream.nextEntry
                } catch (_: IllegalArgumentException) {
                    if (batch.isNotEmpty()) break else error("Неподдерживаемая кодировка имён внутри ZIP")
                } ?: break

                if (!entry.isDirectory && !entry.name.startsWith("__MACOSX")) {
                    val baseName = entry.name.substringAfterLast('/')
                    val entryExt = baseName.substringAfterLast('.', "").lowercase()
                    val system = ConsoleSystem.fromExtension(entryExt)
                    if (system != null) {
                        val buffer = ByteArrayOutputStream()
                        val chunk = ByteArray(16 * 1024)
                        var read: Int
                        while (stream.read(chunk).also { read = it } != -1) {
                            buffer.write(chunk, 0, read)
                        }
                        val romBytes = buffer.toByteArray()
                        if (romBytes.isNotEmpty()) {
                            batch += Triple(baseName, romBytes, system)
                        }
                    }
                }
                stream.closeEntry()
            }
        }
        if (batch.isEmpty()) {
            error("В архиве .zip не найдено ROM-файлов (.nes, .md, .gen, .bin, .sms, .gg)")
        }
        return persistBatch(batch)
    }

    @Synchronized
    private fun persistBatch(
        items: List<Triple<String, ByteArray, ConsoleSystem>>,
        preferredTitle: String? = null
    ): List<RomEntry> {
        val now = System.currentTimeMillis()
        val imported = mutableListOf<RomEntry>()
        val current = listRoms().toMutableList()

        for ((idx, item) in items.withIndex()) {
            val (originalName, bytes, system) = item
            val safeName = originalName.replace(Regex("[^a-zA-Z0-9._()\\- \\[\\]а-яА-ЯёЁ]"), "_")
            val hash = sha1Short(bytes)
            val id = "${system.id}_$hash"
            val ext = safeName.substringAfterLast('.', system.id)
            val outFile = File(romsDir, "$id.$ext")
            if (!outFile.exists() || outFile.length() != bytes.size.toLong()) {
                outFile.writeBytes(bytes)
            }

            val cleanTitle = preferredTitle?.takeIf { it.isNotBlank() }
                ?: resolveCleanTitle(safeName, bytes, system)
            val stamp = now - idx // keep stable archive order
            val entry = RomEntry(
                id = id,
                title = cleanTitle,
                fileName = safeName,
                filePath = outFile.absolutePath,
                system = system,
                sizeBytes = bytes.size.toLong(),
                lastPlayedAt = if (items.size == 1) now else 0L,
                addedAt = stamp
            )
            current.removeAll { it.id == id }
            imported += entry
        }

        // Put newly imported games at the top of recently added
        val merged = imported + current
        saveIndex(merged)
        return imported
    }

    private fun resolveCleanTitle(safeName: String, bytes: ByteArray, system: ConsoleSystem): String {
        val rawStem = safeName.substringBeforeLast('.').trim()
        // Numeric Sega files like 24308.gen / 63.gen -> read official ROM header title
        if (system == ConsoleSystem.SEGA_MD && rawStem.all { it.isDigit() } && bytes.size >= 0x180) {
            val headerTitle = readSegaHeaderTitle(bytes)
            if (headerTitle != null) return headerTitle
        }

        var title = rawStem
            .replace(Regex("^(?:\\d{1,12}_)+"), "")
            .replace(Regex("_?onlain-igrok\\.rf_?", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("_?playes\\.ru_?", RegexOption.IGNORE_CASE), " ")
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s{2,}"), " ")
            .trim()

        if (title.all { it.isDigit() } && system == ConsoleSystem.SEGA_MD && bytes.size >= 0x180) {
            readSegaHeaderTitle(bytes)?.let { return it }
        }
        if (title.all { it.isDigit() } || title.isBlank()) {
            return if (rawStem.isNotBlank()) "Retro Game ($rawStem)" else "Retro Game"
        }
        return title.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    private fun readSegaHeaderTitle(bytes: ByteArray): String? {
        fun decodeRange(start: Int, end: Int): String? {
            if (bytes.size < end) return null
            val raw = bytes.copyOfRange(start, end)
                .map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else ' ' }
                .joinToString("")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
            val letters = raw.count { it.isLetter() }
            if (letters < 4) return null
            return raw.lowercase().split(' ').filter { it.isNotEmpty() }.joinToString(" ") { w ->
                if (w == "ii" || w == "iii" || w == "iv" || w == "3d") w.uppercase()
                else w.replaceFirstChar { it.titlecase() }
            }
        }
        return decodeRange(0x150, 0x180) ?: decodeRange(0x120, 0x150)
    }

    private fun saveIndex(list: List<RomEntry>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("fileName", item.fileName)
                    put("filePath", item.filePath)
                    put("system", item.system.id)
                    put("sizeBytes", item.sizeBytes)
                    put("lastPlayedAt", item.lastPlayedAt)
                    put("addedAt", item.addedAt)
                }
            )
        }
        indexFile.writeText(arr.toString())
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (col >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(col)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun sha1Short(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(bytes)
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
