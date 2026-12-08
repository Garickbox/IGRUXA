package com.garickbox.igruxa.rom

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.garickbox.igruxa.core.BiosManager
import com.garickbox.igruxa.core.ConsoleSystem
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

data class RomEntry(
    val id: String,
    val title: String,
    val fileName: String,
    val filePath: String,
    val system: ConsoleSystem,
    val dirPath: String = "",
    val discCount: Int = 1,
    val sizeBytes: Long,
    val lastPlayedAt: Long,
    val addedAt: Long
) {
    fun fileExists(): Boolean = File(filePath).exists()

    fun formattedSize(): String {
        val mb = sizeBytes / (1024.0 * 1024.0)
        return when {
            mb >= 1024.0 -> String.format("%.2f ГБ", mb / 1024.0)
            mb >= 1.0 -> String.format("%.1f МБ", mb)
            else -> "${(sizeBytes / 1024L).coerceAtLeast(1L)} КБ"
        }
    }
}

class RomRepository(private val context: Context) {

    private val romsDir = File(context.filesDir, "roms").apply { mkdirs() }
    private val savesDir = File(context.filesDir, "saves").apply { mkdirs() }
    private val statesDir = File(context.filesDir, "states").apply { mkdirs() }
    private val systemDir = BiosManager.getSystemDir(context)
    private val indexFile = File(romsDir, "library.json")

    fun getSystemDirectory(): File = systemDir
    fun getSavesDirectory(): File = savesDir

    fun getSramFile(romId: String): File = File(savesDir, "$romId.sram")
    fun getStateFile(romId: String, slot: Int): File = File(statesDir, "${romId}_slot$slot.state")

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
                    fileName = obj.optString("fileName", File(path).name),
                    filePath = path,
                    system = ConsoleSystem.fromId(obj.optString("system")),
                    dirPath = obj.optString("dirPath", File(path).parent.orEmpty()),
                    discCount = obj.optInt("discCount", 1).coerceAtLeast(1),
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
        val victim = current.firstOrNull { it.id == romId }
        if (victim != null) {
            val ps1SubDir = if (victim.dirPath.isNotBlank()) File(victim.dirPath) else null
            if ((victim.system == ConsoleSystem.PS1 || victim.system == ConsoleSystem.PS2) &&
                ps1SubDir != null &&
                ps1SubDir.exists() &&
                ps1SubDir.canonicalPath != romsDir.canonicalPath &&
                ps1SubDir.canonicalPath.startsWith(romsDir.canonicalPath)
            ) {
                ps1SubDir.deleteRecursively()
            } else {
                runCatching { File(victim.filePath).delete() }
            }
            current.removeAll { it.id == romId }
            saveIndex(current)
        }
    }

    sealed class ViewImportOutcome {
        data class Games(val entries: List<RomEntry>) : ViewImportOutcome()
        data class BiosInstalled(val message: String) : ViewImportOutcome()
    }

    fun importFromUri(uri: Uri): Result<RomEntry> = runCatching {
        importMultipleOrPs1(listOf(uri)).firstOrNull()
            ?: error("Не найдено поддерживаемых ROM-файлов")
    }

    fun importFromViewUri(uri: Uri): Result<ViewImportOutcome> = runCatching {
        val displayName = sanitizeFileName(resolveDisplayName(uri) ?: "game.bin")
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val declaredSize = resolveSizeBytes(uri)

        val isDiscExt = ext in ConsoleSystem.PS1.extensions || ext in ConsoleSystem.PS2.extensions
        if (ext != "zip" && !isDiscExt && ConsoleSystem.fromExtension(ext, declaredSize) == null) {
            if (!((ext == "bin" || ext == "rom") && (declaredSize == 524288L || declaredSize == 4194304L))) {
                error("Формат .$ext не поддерживается")
            }
        }
        if (ext == "zip") {
            val entries = importSingleUri(uri, hintSystem = null)
            return@runCatching ViewImportOutcome.Games(entries)
        }
        if (isDiscExt || (ext == "bin" && declaredSize > 8L * 1024L * 1024L)) {
            val viewHint = when {
                ext in setOf("cso", "isz", "elf") -> ConsoleSystem.PS2
                declaredSize > 760L * 1024L * 1024L -> ConsoleSystem.PS2
                else -> null
            }
            val entries = importSingleUri(uri, hintSystem = viewHint)
            return@runCatching ViewImportOutcome.Games(entries)
        }

        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Не удалось прочитать файл")
        if (bytes.isEmpty()) error("Файл пуст")

        if ((ext == "bin" || ext == "rom") && (bytes.size == 524288 || bytes.size == 4194304)) {
            if (BiosManager.inspectBiosBytes(bytes, displayName) != null) {
                val installed = BiosManager.installBiosBytes(context, bytes, displayName).getOrThrow()
                return@runCatching ViewImportOutcome.BiosInstalled(
                    "Установлен BIOS: ${installed.canonicalName} (${installed.regionLabel})"
                )
            }
        }

        val system = ConsoleSystem.fromExtension(ext, bytes.size.toLong())
            ?: error("Неподдерживаемый формат .$ext")
        if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
            val idPrefix = if (system == ConsoleSystem.PS2) "ps2_" else "ps1_"
            val id = idPrefix + UUID.randomUUID().toString().take(8)
            val gameDir = File(romsDir, id).apply { mkdirs() }
            val entry = try {
                File(gameDir, displayName).writeBytes(bytes)
                finalizePs1Directory(id, gameDir, cleanTitle(displayName), displayName, system)
            } catch (t: Throwable) {
                gameDir.deleteRecursively()
                throw t
            }
            return@runCatching ViewImportOutcome.Games(listOf(entry))
        }
        val imported = persistCartridgeBatch(listOf(Triple(displayName, bytes, system)))
        ViewImportOutcome.Games(imported)
    }

    fun importBytes(fileName: String, bytes: ByteArray): Result<RomEntry> = runCatching {
        if (bytes.isEmpty()) error("Пустой файл")
        val safeName = sanitizeFileName(fileName)
        val tmpFile = File(context.cacheDir, "rx_${System.currentTimeMillis()}_$safeName")
        try {
            tmpFile.writeBytes(bytes)
            importFromFile(safeName, tmpFile).getOrThrow().firstOrNull()
                ?: error("Не найдено поддерживаемых ROM-файлов")
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    fun importMultipleUris(uris: List<Uri>, hintSystem: ConsoleSystem? = null): Int =
        importMultipleOrPs1(uris, hintSystem).size

    private fun importMultipleOrPs1(uris: List<Uri>, hintSystem: ConsoleSystem? = null): List<RomEntry> {
        if (uris.isEmpty()) return emptyList()
        val names = uris.map { resolveDisplayName(it) ?: "game" }
        val looksLikePs1Set = hintSystem == ConsoleSystem.PS1 ||
            hintSystem == ConsoleSystem.PS2 ||
            (uris.size > 1 && names.any { n ->
                val ext = n.substringAfterLast('.', "").lowercase()
                ext in setOf("cue", "ccd", "m3u", "chd", "pbp", "iso", "img", "cso", "isz", "elf")
            })
        if (looksLikePs1Set) {
            val idPrefix = if (hintSystem == ConsoleSystem.PS2) "ps2_" else "ps1_"
            val id = idPrefix + UUID.randomUUID().toString().take(8)
            val gameDir = File(romsDir, id).apply { mkdirs() }
            try {
                for (uri in uris) {
                    val name = sanitizeFileName(resolveDisplayName(uri) ?: "disc.bin")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        if (name.lowercase().endsWith(".zip")) {
                            extractZipIntoDirectory(input, gameDir)
                        } else {
                            FileOutputStream(File(gameDir, name)).use { out ->
                                input.copyTo(out, 65536)
                            }
                        }
                    } ?: error("Не удалось открыть $name")
                }
                val entry = finalizePs1Directory(id, gameDir, null, cleanTitle(names.first()), hintSystem)
                return listOf(entry)
            } catch (t: Throwable) {
                gameDir.deleteRecursively()
                throw t
            }
        }

        val imported = mutableListOf<RomEntry>()
        for (uri in uris) {
            runCatching {
                imported += importSingleUri(uri, hintSystem)
            }
        }
        return imported
    }

    private fun importSingleUri(uri: Uri, hintSystem: ConsoleSystem? = null): List<RomEntry> {
        val displayName = sanitizeFileName(resolveDisplayName(uri) ?: "game.nes")
        val ext = displayName.substringAfterLast('.', "").lowercase()

        if (ext == "zip") {
            val tmpZip = File(context.cacheDir, "imp_${System.currentTimeMillis()}.zip")
            try {
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(tmpZip).use { out -> inp.copyTo(out, 65536) }
                } ?: error("Не удалось прочитать архив")
                return importFromFile(displayName, tmpZip, hintSystem = hintSystem).getOrThrow()
            } finally {
                tmpZip.delete()
            }
        }

        val declaredSize = resolveSizeBytes(uri)
        if (hintSystem == ConsoleSystem.PS1 ||
            hintSystem == ConsoleSystem.PS2 ||
            ext in ConsoleSystem.PS1.extensions ||
            ext in ConsoleSystem.PS2.extensions ||
            (ext == "bin" && declaredSize > 8L * 1024L * 1024L)
        ) {
            val idPrefix = if (hintSystem == ConsoleSystem.PS2 || ext in setOf("cso", "isz", "elf") || declaredSize > 760L * 1024L * 1024L) "ps2_" else "ps1_"
            val id = idPrefix + UUID.randomUUID().toString().take(8)
            val gameDir = File(romsDir, id).apply { mkdirs() }
            return try {
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(File(gameDir, displayName)).use { out -> inp.copyTo(out, 65536) }
                } ?: error("Не удалось прочитать файл образа")
                listOf(finalizePs1Directory(id, gameDir, cleanTitle(displayName), displayName, hintSystem))
            } catch (t: Throwable) {
                gameDir.deleteRecursively()
                throw t
            }
        }

        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Не удалось прочитать файл")
        if (bytes.isEmpty()) error("Файл пуст")

        // Auto-detect PS1 BIOS (.bin 512KB / 4MB)
        if ((ext == "bin" || ext == "rom") && (bytes.size == 524288 || bytes.size == 4194304)) {
            if (BiosManager.inspectBiosBytes(bytes, displayName) != null) {
                BiosManager.installBiosBytes(context, bytes, displayName)
                error("Файл определён как PS1 BIOS и установлен в System/BIOS")
            }
        }

        val system = ConsoleSystem.fromExtension(ext, bytes.size.toLong())
            ?: error("Неподдерживаемый формат .$ext")
        if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
            val idPrefix = if (system == ConsoleSystem.PS2) "ps2_" else "ps1_"
            val id = idPrefix + UUID.randomUUID().toString().take(8)
            val gameDir = File(romsDir, id).apply { mkdirs() }
            return try {
                File(gameDir, displayName).writeBytes(bytes)
                listOf(finalizePs1Directory(id, gameDir, cleanTitle(displayName), displayName, system))
            } catch (t: Throwable) {
                gameDir.deleteRecursively()
                throw t
            }
        }
        return persistCartridgeBatch(listOf(Triple(displayName, bytes, system)))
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
                                runCatching { count += importSingleUri(fileUri).size }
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
        preferredTitle: String? = null,
        hintSystem: ConsoleSystem? = null
    ): Result<List<RomEntry>> = runCatching {
        if (!file.exists() || file.length() == 0L) error("Пустой файл")
        val ext = fileName.substringAfterLast('.', "").lowercase()

        if (ext == "zip") {
            val isPs1Archive = hintSystem == ConsoleSystem.PS1 || hintSystem == ConsoleSystem.PS2 || zipLooksLikePs1(file)
            if (isPs1Archive) {
                val idPrefix = if (hintSystem == ConsoleSystem.PS2) "ps2_" else "ps1_"
                val id = idPrefix + UUID.randomUUID().toString().take(8)
                val gameDir = File(romsDir, id).apply { mkdirs() }
                return@runCatching try {
                    extractZipIntoDirectory(FileInputStream(file), gameDir)
                    listOf(finalizePs1Directory(id, gameDir, preferredTitle, fileName, hintSystem))
                } catch (t: Throwable) {
                    gameDir.deleteRecursively()
                    throw t
                }
            }
            return@runCatching extractCartridgesFromZipFile(file, preferredTitle)
        }

        if (hintSystem == ConsoleSystem.PS1 ||
            hintSystem == ConsoleSystem.PS2 ||
            ext in ConsoleSystem.PS1.extensions ||
            ext in ConsoleSystem.PS2.extensions ||
            (ext == "bin" && file.length() > 8L * 1024L * 1024L)
        ) {
            val idPrefix = if (hintSystem == ConsoleSystem.PS2 || ext in setOf("cso", "isz", "elf") || file.length() > 760L * 1024L * 1024L) "ps2_" else "ps1_"
            val id = idPrefix + UUID.randomUUID().toString().take(8)
            val gameDir = File(romsDir, id).apply { mkdirs() }
            return@runCatching try {
                file.copyTo(File(gameDir, sanitizeFileName(fileName)), overwrite = true)
                listOf(finalizePs1Directory(id, gameDir, preferredTitle, fileName, hintSystem))
            } catch (t: Throwable) {
                gameDir.deleteRecursively()
                throw t
            }
        }

        val system = hintSystem ?: ConsoleSystem.fromExtension(ext, file.length())
            ?: error("Неизвестное расширение ROM: .$ext")
        persistCartridgeBatch(
            listOf(Triple(fileName, file.readBytes(), system)),
            preferredTitle = preferredTitle
        )
    }

    private fun zipLooksLikePs1(zipFile: File): Boolean {
        return runCatching {
            val names = mutableListOf<Pair<String, Long>>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                ZipFile(zipFile, Charsets.ISO_8859_1).use { zf ->
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (!e.isDirectory) names += e.name.lowercase() to e.size
                    }
                }
            } else {
                ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 65536)).use { zis ->
                    while (true) {
                        val e = zis.nextEntry ?: break
                        if (!e.isDirectory) names += e.name.lowercase() to e.size
                        zis.closeEntry()
                    }
                }
            }
            names.any { (n, sz) ->
                val ext = n.substringAfterLast('.', "")
                ext in setOf("cue", "chd", "pbp", "iso", "img", "ccd", "m3u", "cso", "isz", "elf") ||
                    (ext == "bin" && sz > 8L * 1024L * 1024L) ||
                    (ext == "bin" && sz == 524288L)
            }
        }.getOrDefault(false)
    }

    private fun extractZipIntoDirectory(input: InputStream, destDir: File) {
        val canonicalRoot = destDir.canonicalPath
        val zis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ZipInputStream(BufferedInputStream(input, 65536), Charsets.ISO_8859_1)
        } else {
            ZipInputStream(BufferedInputStream(input, 65536))
        }
        zis.use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                if (entry.isDirectory || entry.name.startsWith("__MACOSX")) {
                    stream.closeEntry()
                    continue
                }
                val fileName = sanitizeFileName(File(entry.name.replace('\\', '/')).name)
                if (fileName.isBlank()) {
                    stream.closeEntry()
                    continue
                }
                val outFile = File(destDir, fileName)
                if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                    stream.closeEntry()
                    continue
                }
                FileOutputStream(outFile).use { out ->
                    stream.copyTo(out, 65536)
                }
                val lower = outFile.name.lowercase()
                if ((lower.endsWith(".bin") || lower.endsWith(".rom")) &&
                    (outFile.length() == 524288L || outFile.length() == 4194304L)
                ) {
                    val bytes = runCatching { outFile.readBytes() }.getOrNull()
                    if (bytes != null && BiosManager.inspectBiosBytes(bytes, outFile.name) != null) {
                        BiosManager.installBiosBytes(context, bytes, outFile.name)
                        outFile.delete()
                    }
                }
                stream.closeEntry()
            }
        }
    }

    private fun detectDiscSystem(files: List<File>, hintSystem: ConsoleSystem?): ConsoleSystem {
        if (hintSystem == ConsoleSystem.PS2) return ConsoleSystem.PS2
        if (hintSystem == ConsoleSystem.PS1) return ConsoleSystem.PS1
        if (files.any { it.extension.lowercase() in setOf("cso", "isz", "elf") }) {
            return ConsoleSystem.PS2
        }
        val totalDiscBytes = files.sumOf { it.length() }
        if (totalDiscBytes > 760L * 1024L * 1024L) {
            return ConsoleSystem.PS2
        }
        val probeFiles = files.filter { it.extension.lowercase() in setOf("iso", "bin", "img") }
        val buf = ByteArray(131072)
        for (f in probeFiles) {
            val isPs2 = runCatching {
                FileInputStream(f).use { inp ->
                    var scanned = 0L
                    var hit = false
                    while (scanned < 4L * 1024L * 1024L) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        val chunk = String(buf, 0, n, Charsets.ISO_8859_1)
                        if ("BOOT2" in chunk || "PLAYSTATION2" in chunk) {
                            hit = true
                            break
                        }
                        scanned += n
                    }
                    hit
                }
            }.getOrDefault(false)
            if (isPs2) {
                return ConsoleSystem.PS2
            }
        }
        return ConsoleSystem.PS1
    }

    @Synchronized
    private fun finalizePs1Directory(
        id: String,
        gameDir: File,
        titleHint: String?,
        archiveNameHint: String,
        hintSystem: ConsoleSystem? = null
    ): RomEntry {
        val files = gameDir.listFiles()?.filter { it.isFile }.orEmpty()
        if (files.isEmpty()) error("Внутри архива нет файлов игры PS1")

        if (files.size == 1) {
            val f = files.first()
            if (f.length() == 524288L || f.length() == 4194304L) {
                val bytes = runCatching { f.readBytes() }.getOrNull()
                if (bytes != null && BiosManager.inspectBiosBytes(bytes, f.name) != null) {
                    BiosManager.installBiosBytes(context, bytes, f.name)
                    error("Это файл PS1 BIOS — установлен в System/BIOS!")
                }
            }
        }

        val resolvedSystem = detectDiscSystem(files, hintSystem)
        val cueFiles = files.filter { it.extension.equals("cue", ignoreCase = true) }.sortedBy { it.name }
        val existingCcd = files.filter { it.extension.equals("ccd", ignoreCase = true) }.sortedBy { it.name }
        for (cue in cueFiles) {
            repairCueSheet(cue, files)
        }
        if (resolvedSystem == ConsoleSystem.PS1 && cueFiles.isEmpty() && existingCcd.isEmpty()) {
            val bareImages = files.filter {
                (it.extension.equals("bin", ignoreCase = true) || it.extension.equals("img", ignoreCase = true)) &&
                    it.length() > 1024L * 1024L
            }.sortedBy { it.name }
            for (img in bareImages) {
                val generatedCue = File(gameDir, "${img.nameWithoutExtension}.cue")
                if (!generatedCue.exists()) {
                    generatedCue.writeText(
                        "FILE \"${img.name}\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n"
                    )
                }
            }
        }

        val updatedFiles = gameDir.listFiles()?.filter { it.isFile }.orEmpty()
        val m3uExisting = updatedFiles.firstOrNull { it.extension.equals("m3u", ignoreCase = true) }
        val chdFiles = updatedFiles.filter { it.extension.equals("chd", ignoreCase = true) }.sortedBy { it.name }
        val pbpFiles = updatedFiles.filter { it.extension.equals("pbp", ignoreCase = true) }.sortedBy { it.name }
        val allCues = updatedFiles.filter { it.extension.equals("cue", ignoreCase = true) }.sortedBy { it.name }
        val ccdFiles = updatedFiles.filter { it.extension.equals("ccd", ignoreCase = true) }.sortedBy { it.name }
        val csoFiles = updatedFiles.filter { it.extension.lowercase() in setOf("cso", "isz") }.sortedBy { it.name }
        val isoFiles = updatedFiles.filter { it.extension.equals("iso", ignoreCase = true) }.sortedBy { it.name }
        val elfFiles = updatedFiles.filter { it.extension.equals("elf", ignoreCase = true) }.sortedBy { it.name }
        val exeFiles = updatedFiles.filter { it.extension.equals("exe", ignoreCase = true) }.sortedBy { it.name }
        val discCandidates = when {
            csoFiles.isNotEmpty() -> csoFiles
            chdFiles.isNotEmpty() -> chdFiles
            allCues.isNotEmpty() -> allCues
            pbpFiles.isNotEmpty() -> pbpFiles
            ccdFiles.isNotEmpty() -> ccdFiles
            isoFiles.isNotEmpty() -> isoFiles
            elfFiles.isNotEmpty() -> elfFiles
            else -> updatedFiles.filter {
                val s = ConsoleSystem.fromExtension(it.extension, it.length())
                s == ConsoleSystem.PS1 || s == ConsoleSystem.PS2
            }
        }
        if (discCandidates.isEmpty() && m3uExisting == null && exeFiles.isEmpty()) {
            error("Не найдены поддерживаемые файлы PS1 (.chd, .pbp, .cue, .bin, .iso, .m3u)")
        }

        val bootFile: File
        val discCount: Int
        if (m3uExisting != null && resolvedSystem != ConsoleSystem.PS2) {
            bootFile = m3uExisting
            discCount = m3uExisting.readLines().count { it.trim().isNotEmpty() && !it.trim().startsWith("#") }.coerceAtLeast(1)
        } else if (discCandidates.size > 1 && resolvedSystem != ConsoleSystem.PS2) {
            val autoM3u = File(gameDir, "playlist.m3u")
            autoM3u.writeText(discCandidates.joinToString("\n") { it.name } + "\n")
            bootFile = autoM3u
            discCount = discCandidates.size
        } else {
            bootFile = discCandidates.firstOrNull() ?: exeFiles.first()
            discCount = 1
        }

        val totalSize = updatedFiles.sumOf { it.length() }
        val finalTitle = (titleHint?.takeIf { it.isNotBlank() } ?: cleanTitle(archiveNameHint))
            .replace("playlist", "", ignoreCase = true)
            .trim()
            .ifBlank { cleanTitle(bootFile.name) }

        val now = System.currentTimeMillis()
        val entry = RomEntry(
            id = id,
            title = finalTitle,
            fileName = archiveNameHint,
            filePath = bootFile.absolutePath,
            system = resolvedSystem,
            dirPath = gameDir.absolutePath,
            discCount = discCount,
            sizeBytes = totalSize,
            lastPlayedAt = now,
            addedAt = now
        )
        val current = listRoms().toMutableList()
        current.add(0, entry)
        saveIndex(current)
        return entry
    }

    private fun repairCueSheet(cue: File, allFiles: List<File>) {
        val byLower = allFiles.associateBy { it.name.lowercase() }
        val lines = runCatching { cue.readLines() }.getOrNull() ?: return
        var changed = false
        val fixed = lines.map { line ->
            val m = Regex("^(\\s*FILE\\s+\")([^\"]+)(\".*)$", RegexOption.IGNORE_CASE).find(line)
            if (m != null) {
                val rawRef = m.groupValues[2]
                val baseName = rawRef.substringAfterLast('/').substringAfterLast('\\')
                val matched = byLower[baseName.lowercase()]
                if (matched != null && matched.name != rawRef) {
                    changed = true
                    "${m.groupValues[1]}${matched.name}${m.groupValues[3]}"
                } else {
                    line
                }
            } else {
                line
            }
        }
        if (changed) {
            cue.writeText(fixed.joinToString("\n") + "\n")
        }
    }

    private fun extractCartridgesFromZipFile(zipFile: File, preferredTitle: String? = null): List<RomEntry> {
        val batch = mutableListOf<Triple<String, ByteArray, ConsoleSystem>>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ZipFile(zipFile, Charsets.ISO_8859_1).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || entry.name.startsWith("__MACOSX")) continue
                    val baseName = entry.name.substringAfterLast('/')
                    val entryExt = baseName.substringAfterLast('.', "").lowercase()
                    val romBytes = zf.getInputStream(entry).use { it.readBytes() }
                    if (romBytes.isEmpty()) continue
                    val system = ConsoleSystem.fromExtension(entryExt, romBytes.size.toLong()) ?: continue
                    if (system == ConsoleSystem.NES || system == ConsoleSystem.SEGA_MD) {
                        batch += Triple(baseName, romBytes, system)
                    }
                }
            }
        } else {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 65536)).use { stream ->
                while (true) {
                    val entry = stream.nextEntry ?: break
                    if (!entry.isDirectory && !entry.name.startsWith("__MACOSX")) {
                        val baseName = entry.name.substringAfterLast('/')
                        val entryExt = baseName.substringAfterLast('.', "").lowercase()
                        val romBytes = stream.readBytes()
                        val system = ConsoleSystem.fromExtension(entryExt, romBytes.size.toLong())
                        if (system == ConsoleSystem.NES || system == ConsoleSystem.SEGA_MD) {
                            batch += Triple(baseName, romBytes, system)
                        }
                    }
                    stream.closeEntry()
                }
            }
        }
        if (batch.isEmpty()) {
            error("В архиве .zip не найдено ROM-файлов (.nes, .md, .gen, .bin)")
        }
        return persistCartridgeBatch(batch, preferredTitle = if (batch.size == 1) preferredTitle else null)
    }

    @Synchronized
    private fun persistCartridgeBatch(
        items: List<Triple<String, ByteArray, ConsoleSystem>>,
        preferredTitle: String? = null
    ): List<RomEntry> {
        val now = System.currentTimeMillis()
        val imported = mutableListOf<RomEntry>()
        val current = listRoms().toMutableList()

        for ((idx, item) in items.withIndex()) {
            val (originalName, bytes, system) = item
            val safeName = sanitizeFileName(originalName)
            val hash = sha1Short(bytes)
            val id = "${system.id}_$hash"
            val ext = safeName.substringAfterLast('.', system.id)
            val outFile = File(romsDir, "$id.$ext")
            if (!outFile.exists() || outFile.length() != bytes.size.toLong()) {
                outFile.writeBytes(bytes)
            }

            val finalTitle = preferredTitle?.takeIf { it.isNotBlank() }
                ?: resolveCartridgeTitle(safeName, bytes, system)
            val stamp = now - idx
            val entry = RomEntry(
                id = id,
                title = finalTitle,
                fileName = safeName,
                filePath = outFile.absolutePath,
                system = system,
                dirPath = romsDir.absolutePath,
                discCount = 1,
                sizeBytes = bytes.size.toLong(),
                lastPlayedAt = if (items.size == 1) now else 0L,
                addedAt = stamp
            )
            current.removeAll { it.id == id }
            imported += entry
        }

        val merged = imported + current
        saveIndex(merged)
        return imported
    }

    private fun resolveCartridgeTitle(safeName: String, bytes: ByteArray, system: ConsoleSystem): String {
        val rawStem = safeName.substringBeforeLast('.').trim()
        if (system == ConsoleSystem.SEGA_MD && rawStem.all { it.isDigit() } && bytes.size >= 0x180) {
            readSegaHeaderTitle(bytes)?.let { return it }
        }
        val title = rawStem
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
            if (raw.count { it.isLetter() } < 4) return null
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
                    put("dirPath", item.dirPath)
                    put("discCount", item.discCount)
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

    private fun resolveSizeBytes(uri: Uri): Long {
        if (uri.scheme == "file") {
            uri.path?.let { p ->
                val f = File(p)
                if (f.exists()) return f.length()
            }
        }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val col = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (col >= 0 && cursor.moveToFirst() && !cursor.isNull(col)) {
                    return cursor.getLong(col)
                }
            }
        }
        return 0L
    }

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._()\\- \\[\\]а-яА-ЯёЁ]"), "_").trim().ifBlank { "game.bin" }

    private fun sha1Short(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(bytes)
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    companion object {
        fun cleanTitle(fileName: String): String {
            return fileName.substringBeforeLast('.')
                .replace('_', ' ')
                .replace(Regex("\\[(.*?)\\]"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { "Retro Game" }
        }
    }
}
