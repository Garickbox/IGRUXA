package com.garickbox.igruxa.rom

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.garickbox.igruxa.core.ConsoleSystem
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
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
                extractAllSupportedRomsFromZip(stream)
            } else {
                val system = ConsoleSystem.fromExtension(ext)
                    ?: error("Неподдерживаемый формат .$ext")
                val bytes = stream.readBytes()
                if (bytes.isEmpty()) error("Файл пуст")
                listOf(persistRomBytes(displayName, bytes, system))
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

    fun importBytes(fileName: String, bytes: ByteArray): Result<RomEntry> = runCatching {
        if (bytes.isEmpty()) error("Пустой ROM")
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext == "zip") {
            extractAllSupportedRomsFromZip(bytes.inputStream()).first()
        } else {
            val system = ConsoleSystem.fromExtension(ext)
                ?: error("Неизвестное расширение ROM: .$ext")
            persistRomBytes(fileName, bytes, system)
        }
    }

    private fun extractAllSupportedRomsFromZip(rawStream: InputStream): List<RomEntry> {
        val imported = mutableListOf<RomEntry>()
        ZipInputStream(rawStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && !entry.name.startsWith("__MACOSX")) {
                    val baseName = entry.name.substringAfterLast('/')
                    val entryExt = baseName.substringAfterLast('.', "").lowercase()
                    val system = ConsoleSystem.fromExtension(entryExt)
                    if (system != null) {
                        val buffer = ByteArrayOutputStream()
                        val chunk = ByteArray(16 * 1024)
                        var read: Int
                        while (zis.read(chunk).also { read = it } != -1) {
                            buffer.write(chunk, 0, read)
                        }
                        val romBytes = buffer.toByteArray()
                        if (romBytes.isNotEmpty()) {
                            imported += persistRomBytes(baseName, romBytes, system)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        if (imported.isEmpty()) {
            error("В архиве .zip не найдено ROM-файлов (.nes, .md, .gen, .bin, .sms, .gg)")
        }
        return imported
    }

    @Synchronized
    private fun persistRomBytes(
        originalName: String,
        bytes: ByteArray,
        system: ConsoleSystem
    ): RomEntry {
        val safeName = originalName.replace(Regex("[^a-zA-Z0-9._()\\- \\[\\]а-яА-ЯёЁ]"), "_")
        val hash = sha1Short(bytes)
        val id = "${system.id}_$hash"
        val ext = safeName.substringAfterLast('.', system.id)
        val outFile = File(romsDir, "$id.$ext")
        if (!outFile.exists() || outFile.length() != bytes.size.toLong()) {
            outFile.writeBytes(bytes)
        }

        val cleanTitle = safeName.substringBeforeLast('.').ifBlank { "Retro Game" }
        val now = System.currentTimeMillis()
        val entry = RomEntry(
            id = id,
            title = cleanTitle,
            fileName = safeName,
            filePath = outFile.absolutePath,
            system = system,
            sizeBytes = bytes.size.toLong(),
            lastPlayedAt = now,
            addedAt = now
        )

        val list = listRoms().filterNot { it.id == id }.toMutableList()
        list.add(0, entry)
        saveIndex(list)
        return entry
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
