package com.garickbox.igruxa.rom

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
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
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    fun availableStorageBytes(): Long = runCatching {
        val st = StatFs(romsDir.absolutePath)
        st.availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    fun checkFreeSpaceForBytes(requiredBytes: Long) {
        if (requiredBytes <= 0L) return
        val avail = availableStorageBytes()
        if (avail < requiredBytes) {
            error("Недостаточно памяти: нужно ~${formatBytes(requiredBytes)}, свободно ${formatBytes(avail)}")
        }
    }

    private enum class HeaderKind {
        HTML_OR_TEXT,
        ARCHIVE_RAR,
        ARCHIVE_7Z,
        ARCHIVE_GZIP,
        ZIP,
        CHD,
        CSO,
        ISZ,
        ELF,
        ISO9660_DISC,
        UDF_DISC,
        NES,
        SEGA_MD,
        UNKNOWN
    }

    private fun sniffHeaderKind(head: ByteArray, len: Int): HeaderKind {
        if (len <= 0) return HeaderKind.UNKNOWN
        if (len >= 8 &&
            head[0] == 'M'.code.toByte() && head[1] == 'C'.code.toByte() &&
            head[2] == 'o'.code.toByte() && head[3] == 'm'.code.toByte() &&
            head[4] == 'p'.code.toByte() && head[5] == 'r'.code.toByte() &&
            head[6] == 'H'.code.toByte() && head[7] == 'D'.code.toByte()
        ) return HeaderKind.CHD

        if (len >= 4) {
            if (head[0] == 'C'.code.toByte() && head[1] == 'I'.code.toByte() &&
                head[2] == 'S'.code.toByte() && head[3] == 'O'.code.toByte()
            ) return HeaderKind.CSO
            if (head[0] == 'I'.code.toByte() && head[1] == 's'.code.toByte() &&
                head[2] == 'Z'.code.toByte() && head[3] == '!'.code.toByte()
            ) return HeaderKind.ISZ
            if (head[0] == 0x7F.toByte() && head[1] == 'E'.code.toByte() &&
                head[2] == 'L'.code.toByte() && head[3] == 'F'.code.toByte()
            ) return HeaderKind.ELF
            if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
                ((head[2] == 0x03.toByte() && head[3] == 0x04.toByte()) ||
                    (head[2] == 0x05.toByte() && head[3] == 0x06.toByte()))
            ) return HeaderKind.ZIP
            if (head[0] == 'R'.code.toByte() && head[1] == 'a'.code.toByte() &&
                head[2] == 'r'.code.toByte() && head[3] == '!'.code.toByte()
            ) return HeaderKind.ARCHIVE_RAR
            if (head[0] == 'N'.code.toByte() && head[1] == 'E'.code.toByte() &&
                head[2] == 'S'.code.toByte() && head[3] == 0x1A.toByte()
            ) return HeaderKind.NES
        }
        if (len >= 6 &&
            head[0] == '7'.code.toByte() && head[1] == 'z'.code.toByte() &&
            head[2] == 0xBC.toByte() && head[3] == 0xAF.toByte() &&
            head[4] == 0x27.toByte() && head[5] == 0x1C.toByte()
        ) return HeaderKind.ARCHIVE_7Z

        if (len >= 2 && head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte()) {
            return HeaderKind.ARCHIVE_GZIP
        }

        if (matchesAsciiAt(head, len, 0x8001, "CD001") ||
            matchesAsciiAt(head, len, 0x9319, "CD001")
        ) return HeaderKind.ISO9660_DISC

        if (matchesAsciiAt(head, len, 0x8001, "BEA01") ||
            matchesAsciiAt(head, len, 0x8801, "NSR02") ||
            matchesAsciiAt(head, len, 0x8801, "NSR03") ||
            matchesAsciiAt(head, len, 0x9001, "NSR02") ||
            matchesAsciiAt(head, len, 0x9001, "NSR03")
        ) return HeaderKind.UDF_DISC

        if (len >= 0x104 && matchesAsciiAt(head, len, 0x100, "SEGA")) {
            return HeaderKind.SEGA_MD
        }

        val prefixText = String(head, 0, minOf(len, 256), Charsets.UTF_8).trimStart().lowercase()
        if (prefixText.startsWith("<!doctype") ||
            prefixText.startsWith("<html") ||
            prefixText.startsWith("<?xml") ||
            prefixText.startsWith("<error")
        ) {
            return HeaderKind.HTML_OR_TEXT
        }
        return HeaderKind.UNKNOWN
    }

    private fun matchesAsciiAt(buf: ByteArray, len: Int, offset: Int, ascii: String): Boolean {
        if (offset < 0 || offset + ascii.length > len) return false
        for (i in ascii.indices) {
            if (buf[offset + i].toInt().toChar() != ascii[i]) return false
        }
        return true
    }

    private fun rejectInvalidHeaderOrArchive(kind: HeaderKind) {
        when (kind) {
            HeaderKind.HTML_OR_TEXT -> error("Файл является HTML-страницей сайта, а не образом игры. Скачай прямой .iso / .chd / .zip файл.")
            HeaderKind.ARCHIVE_RAR -> error("Формат .rar не поддерживается напрямую — сначала распакуй архив в .iso или .chd")
            HeaderKind.ARCHIVE_7Z -> error("Формат .7z не поддерживается напрямую — сначала распакуй архив в .iso или .chd")
            HeaderKind.ARCHIVE_GZIP -> error("Сжатый .gz файл сначала нужно распаковать в .iso или .chd")
            else -> Unit
        }
    }

    private fun normalizeDiscFileName(rawName: String, kind: HeaderKind): String {
        val safe = sanitizeFileName(rawName)
        val ext = safe.substringAfterLast('.', "").lowercase()
        val detectedExt = when (kind) {
            HeaderKind.CHD -> "chd"
            HeaderKind.CSO -> "cso"
            HeaderKind.ISZ -> "isz"
            HeaderKind.ELF -> "elf"
            HeaderKind.ZIP -> "zip"
            HeaderKind.ISO9660_DISC, HeaderKind.UDF_DISC -> "iso"
            else -> null
        } ?: return safe
        val supportedDisc = ext in setOf("iso", "chd", "cso", "isz", "elf", "zip", "cue", "bin", "img", "pbp", "ccd", "m3u")
        if (supportedDisc && !(ext == "bin" && detectedExt == "iso") && !(ext == "bin" && detectedExt == "chd")) {
            return safe
        }
        val stem = if (ext.isNotEmpty() && ext.length <= 8) safe.substringBeforeLast('.') else safe
        return "$stem.$detectedExt"
    }

    private fun readUpTo(input: InputStream, maxBytes: Int): Pair<ByteArray, Int> {
        val buf = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, total, maxBytes - total)
            if (n <= 0) break
            total += n
        }
        return buf to total
    }

    private fun moveOrCopyFile(src: File, dest: File) {
        if (src.absolutePath == dest.absolutePath) return
        if (dest.exists()) dest.delete()
        if (src.renameTo(dest)) return
        src.copyTo(dest, overwrite = true)
    }

    @Synchronized
    fun listRoms(): List<RomEntry> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val raw = indexFile.readText()
            val arr = JSONArray(raw)
            val result = mutableListOf<RomEntry>()
            var migrated = false
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val path = obj.getString("filePath")
                val fileObj = File(path)
                if (!fileObj.exists()) continue
                var sys = ConsoleSystem.fromId(obj.optString("system"))
                val sz = obj.optLong("sizeBytes", fileObj.length())
                val ext = fileObj.extension.lowercase()
                if (sys == ConsoleSystem.PS1) {
                    val shouldBePs2 = ext in setOf("cso", "isz", "elf") ||
                        ((ext == "iso" || ext == "chd") && (sz > 760L * 1024L * 1024L || fileObj.length() > 760L * 1024L * 1024L)) ||
                        (ext == "iso" && probeIsoForBoot2(fileObj) == true)
                    if (shouldBePs2) {
                        sys = ConsoleSystem.PS2
                        migrated = true
                    }
                }
                result += RomEntry(
                    id = obj.getString("id"),
                    title = obj.getString("title"),
                    fileName = obj.optString("fileName", fileObj.name),
                    filePath = path,
                    system = sys,
                    dirPath = obj.optString("dirPath", fileObj.parent.orEmpty()),
                    discCount = obj.optInt("discCount", 1).coerceAtLeast(1),
                    sizeBytes = sz,
                    lastPlayedAt = obj.optLong("lastPlayedAt", 0L),
                    addedAt = obj.optLong("addedAt", 0L)
                )
            }
            if (migrated) {
                saveIndex(result)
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
        importUriWithOutcome(uri, hintSystem = null, allowBiosInstall = true)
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
        return when (val res = importUriWithOutcome(uri, hintSystem, allowBiosInstall = false)) {
            is ViewImportOutcome.Games -> res.entries
            is ViewImportOutcome.BiosInstalled -> error(res.message)
        }
    }

    private fun importUriWithOutcome(
        uri: Uri,
        hintSystem: ConsoleSystem?,
        allowBiosInstall: Boolean
    ): ViewImportOutcome {
        val rawName = sanitizeFileName(resolveDisplayName(uri) ?: "game.bin")
        val declaredSize = resolveSizeBytes(uri)
        if (declaredSize > 0L) {
            val needed = if (rawName.lowercase().endsWith(".zip")) {
                declaredSize * 2L + 64L * 1024L * 1024L
            } else {
                declaredSize + 48L * 1024L * 1024L
            }
            checkFreeSpaceForBytes(needed)
        }

        context.contentResolver.openInputStream(uri)?.use { rawInp ->
            val inp = BufferedInputStream(rawInp, 65536)
            val (head, headLen) = readUpTo(inp, 65536)
            if (headLen <= 0) error("Файл пуст")

            val kind = sniffHeaderKind(head, headLen)
            rejectInvalidHeaderOrArchive(kind)

            val effectiveName = normalizeDiscFileName(rawName, kind)
            val ext = effectiveName.substringAfterLast('.', "").lowercase()
            val extraByte = inp.read()

            if (extraByte == -1) {
                val exactBytes = if (headLen == head.size) head else head.copyOf(headLen)
                if (ext == "zip" || kind == HeaderKind.ZIP) {
                    val tmpZip = File(context.cacheDir, "imp_${System.currentTimeMillis()}.zip")
                    try {
                        tmpZip.writeBytes(exactBytes)
                        return ViewImportOutcome.Games(importFromFile(effectiveName, tmpZip, hintSystem = hintSystem).getOrThrow())
                    } finally {
                        tmpZip.delete()
                    }
                }
                val system = when {
                    kind == HeaderKind.ELF -> ConsoleSystem.PS2
                    kind == HeaderKind.NES -> ConsoleSystem.NES
                    kind == HeaderKind.SEGA_MD -> ConsoleSystem.SEGA_MD
                    else -> hintSystem ?: ConsoleSystem.fromExtension(ext, exactBytes.size.toLong())
                } ?: error("Формат .$ext не поддерживается")

                if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
                    val idPrefix = if (system == ConsoleSystem.PS2) "ps2_" else "ps1_"
                    val id = idPrefix + UUID.randomUUID().toString().take(8)
                    val gameDir = File(romsDir, id).apply { mkdirs() }
                    val entry = try {
                        File(gameDir, effectiveName).writeBytes(exactBytes)
                        finalizePs1Directory(id, gameDir, cleanTitle(effectiveName), effectiveName, system)
                    } catch (t: Throwable) {
                        gameDir.deleteRecursively()
                        throw t
                    }
                    return ViewImportOutcome.Games(listOf(entry))
                }
                return ViewImportOutcome.Games(persistCartridgeBatch(listOf(Triple(effectiveName, exactBytes, system))))
            }

            // Stream (> 64 KB) directly to disk — never read unbounded giant files into RAM!
            if (ext == "zip" || kind == HeaderKind.ZIP) {
                val tmpZip = File(context.cacheDir, "imp_${System.currentTimeMillis()}.zip")
                try {
                    FileOutputStream(tmpZip).use { out ->
                        out.write(head, 0, headLen)
                        out.write(extraByte)
                        inp.copyTo(out, 131072)
                    }
                    return ViewImportOutcome.Games(importFromFile(effectiveName, tmpZip, hintSystem = hintSystem).getOrThrow())
                } finally {
                    tmpZip.delete()
                }
            }

            val isDiscHeader = kind in setOf(
                HeaderKind.ISO9660_DISC, HeaderKind.UDF_DISC, HeaderKind.CHD,
                HeaderKind.CSO, HeaderKind.ISZ, HeaderKind.ELF
            )
            val isDiscLike = isDiscHeader ||
                hintSystem == ConsoleSystem.PS1 ||
                hintSystem == ConsoleSystem.PS2 ||
                ext in ConsoleSystem.PS1.extensions ||
                ext in ConsoleSystem.PS2.extensions ||
                declaredSize > 8L * 1024L * 1024L

            if (isDiscLike) {
                val ps2Likely = hintSystem == ConsoleSystem.PS2 ||
                    kind in setOf(HeaderKind.CSO, HeaderKind.ISZ, HeaderKind.ELF, HeaderKind.UDF_DISC) ||
                    ext in setOf("cso", "isz", "elf") ||
                    declaredSize > 760L * 1024L * 1024L
                val idPrefix = if (ps2Likely) "ps2_" else "ps1_"
                val id = idPrefix + UUID.randomUUID().toString().take(8)
                val gameDir = File(romsDir, id).apply { mkdirs() }
                val destFile = File(gameDir, effectiveName)
                val entry = try {
                    FileOutputStream(destFile).use { out ->
                        out.write(head, 0, headLen)
                        out.write(extraByte)
                        inp.copyTo(out, 131072)
                    }
                    finalizePs1Directory(id, gameDir, cleanTitle(effectiveName), effectiveName, hintSystem)
                } catch (t: Throwable) {
                    gameDir.deleteRecursively()
                    throw t
                }
                return ViewImportOutcome.Games(listOf(entry))
            }

            // Cartridge or BIOS stream capped safely at 32 MB; overflows promote cleanly to disk
            val capBytes = 32 * 1024 * 1024
            val baos = ByteArrayOutputStream(minOf(capBytes, (declaredSize.coerceAtLeast(131072L)).toInt()))
            baos.write(head, 0, headLen)
            baos.write(extraByte)
            val buf = ByteArray(65536)
            var overflowed = false
            var tmpLargeFile: File? = null
            var tmpLargeOut: FileOutputStream? = null
            try {
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    if (!overflowed && baos.size() + n <= capBytes) {
                        baos.write(buf, 0, n)
                    } else {
                        if (!overflowed) {
                            overflowed = true
                            tmpLargeFile = File(context.cacheDir, "big_${System.currentTimeMillis()}_$effectiveName")
                            tmpLargeOut = FileOutputStream(tmpLargeFile).apply {
                                write(baos.toByteArray())
                            }
                        }
                        tmpLargeOut?.write(buf, 0, n)
                    }
                }
            } finally {
                runCatching { tmpLargeOut?.close() }
            }

            val large = tmpLargeFile
            if (large != null) {
                try {
                    return ViewImportOutcome.Games(importFromFile(effectiveName, large, hintSystem = hintSystem).getOrThrow())
                } finally {
                    large.delete()
                }
            }

            val bytes = baos.toByteArray()
            if ((ext == "bin" || ext == "rom") && (bytes.size == 524288 || bytes.size == 4194304)) {
                if (BiosManager.inspectBiosBytes(bytes, effectiveName) != null) {
                    val installed = BiosManager.installBiosBytes(context, bytes, effectiveName).getOrThrow()
                    val msg = "Установлен BIOS: ${installed.canonicalName} (${installed.regionLabel})"
                    if (allowBiosInstall) return ViewImportOutcome.BiosInstalled(msg)
                    error(msg)
                }
            }

            val system = when {
                kind == HeaderKind.NES -> ConsoleSystem.NES
                kind == HeaderKind.SEGA_MD -> ConsoleSystem.SEGA_MD
                else -> hintSystem ?: ConsoleSystem.fromExtension(ext, bytes.size.toLong())
            } ?: error("Формат .$ext не поддерживается")

            if (system == ConsoleSystem.PS1 || system == ConsoleSystem.PS2) {
                val idPrefix = if (system == ConsoleSystem.PS2) "ps2_" else "ps1_"
                val id = idPrefix + UUID.randomUUID().toString().take(8)
                val gameDir = File(romsDir, id).apply { mkdirs() }
                val entry = try {
                    File(gameDir, effectiveName).writeBytes(bytes)
                    finalizePs1Directory(id, gameDir, cleanTitle(effectiveName), effectiveName, system)
                } catch (t: Throwable) {
                    gameDir.deleteRecursively()
                    throw t
                }
                return ViewImportOutcome.Games(listOf(entry))
            }
            return ViewImportOutcome.Games(persistCartridgeBatch(listOf(Triple(effectiveName, bytes, system))))
        } ?: error("Не удалось открыть файл")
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
        val (head, headLen) = FileInputStream(file).use { readUpTo(it, 65536) }
        val kind = sniffHeaderKind(head, headLen)
        rejectInvalidHeaderOrArchive(kind)

        val effectiveName = normalizeDiscFileName(fileName, kind)
        val ext = effectiveName.substringAfterLast('.', "").lowercase()

        if (ext == "zip" || kind == HeaderKind.ZIP) {
            val isPs1Archive = hintSystem == ConsoleSystem.PS1 || hintSystem == ConsoleSystem.PS2 || zipLooksLikePs1(file)
            if (isPs1Archive) {
                checkFreeSpaceForBytes(file.length() + 48L * 1024L * 1024L)
                val idPrefix = if (hintSystem == ConsoleSystem.PS2) "ps2_" else "ps1_"
                val id = idPrefix + UUID.randomUUID().toString().take(8)
                val gameDir = File(romsDir, id).apply { mkdirs() }
                return@runCatching try {
                    extractZipIntoDirectory(FileInputStream(file), gameDir)
                    listOf(finalizePs1Directory(id, gameDir, preferredTitle, effectiveName, hintSystem))
                } catch (t: Throwable) {
                    gameDir.deleteRecursively()
                    throw t
                }
            }
            return@runCatching extractCartridgesFromZipFile(file, preferredTitle)
        }

        val isDiscHeader = kind in setOf(
            HeaderKind.ISO9660_DISC, HeaderKind.UDF_DISC, HeaderKind.CHD,
            HeaderKind.CSO, HeaderKind.ISZ, HeaderKind.ELF
        )
        if (isDiscHeader ||
            hintSystem == ConsoleSystem.PS1 ||
            hintSystem == ConsoleSystem.PS2 ||
            ext in ConsoleSystem.PS1.extensions ||
            ext in ConsoleSystem.PS2.extensions ||
            (ext == "bin" && file.length() > 8L * 1024L * 1024L)
        ) {
            val ps2Likely = hintSystem == ConsoleSystem.PS2 ||
                kind in setOf(HeaderKind.CSO, HeaderKind.ISZ, HeaderKind.ELF, HeaderKind.UDF_DISC) ||
                ext in setOf("cso", "isz", "elf") ||
                file.length() > 760L * 1024L * 1024L
            val idPrefix = if (ps2Likely) "ps2_" else "ps1_"
            val id = idPrefix + UUID.randomUUID().toString().take(8)
            val gameDir = File(romsDir, id).apply { mkdirs() }
            return@runCatching try {
                moveOrCopyFile(file, File(gameDir, effectiveName))
                listOf(finalizePs1Directory(id, gameDir, preferredTitle, effectiveName, hintSystem))
            } catch (t: Throwable) {
                gameDir.deleteRecursively()
                throw t
            }
        }

        val system = hintSystem ?: ConsoleSystem.fromExtension(ext, file.length())
            ?: error("Неизвестное расширение ROM: .$ext")
        persistCartridgeBatch(
            listOf(Triple(effectiveName, file.readBytes(), system)),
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

    private fun readChdLogicalBytes(file: File): Long {
        if (file.length() < 40L) return 0L
        return runCatching {
            val hdr = ByteArray(40)
            FileInputStream(file).use { if (it.read(hdr) < 40) return 0L }
            if (!matchesAsciiAt(hdr, 40, 0, "MComprHD")) return 0L
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
            val version = bb.getInt(12)
            when (version) {
                3, 4 -> bb.getLong(28)
                5 -> bb.getLong(32)
                else -> 0L
            }
        }.getOrDefault(0L)
    }

    private fun probeIsoForBoot2(file: File): Boolean? {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 0x8100L) return null
                val pvd = ByteArray(2048)
                raf.seek(0x8000L)
                raf.readFully(pvd)
                if (matchesAsciiAt(pvd, 2048, 1, "CD001") && (pvd[0].toInt() and 0xFF) == 1) {
                    val bb = ByteBuffer.wrap(pvd).order(ByteOrder.LITTLE_ENDIAN)
                    val rootLba = bb.getInt(156 + 2).toLong() and 0xFFFFFFFFL
                    val rootLen = (bb.getInt(156 + 10).toLong() and 0xFFFFFFFFL).coerceIn(2048L, 131072L)
                    if (rootLba > 0L && rootLba * 2048L + rootLen <= raf.length()) {
                        val rootBuf = ByteArray(rootLen.toInt())
                        raf.seek(rootLba * 2048L)
                        raf.readFully(rootBuf)
                        var off = 0
                        while (off + 34 <= rootBuf.size) {
                            val recLen = rootBuf[off].toInt() and 0xFF
                            if (recLen == 0) {
                                off = ((off / 2048) + 1) * 2048
                                continue
                            }
                            if (off + recLen > rootBuf.size) break
                            val nameLen = rootBuf[off + 32].toInt() and 0xFF
                            if (nameLen > 0 && off + 33 + nameLen <= off + recLen) {
                                val entryName = String(rootBuf, off + 33, nameLen, Charsets.ISO_8859_1)
                                    .substringBefore(';').uppercase()
                                if (entryName == "SYSTEM.CNF") {
                                    val recBb = ByteBuffer.wrap(rootBuf, off, recLen).order(ByteOrder.LITTLE_ENDIAN)
                                    val cnfLba = recBb.getInt(2).toLong() and 0xFFFFFFFFL
                                    val cnfLen = (recBb.getInt(10).toLong() and 0xFFFFFFFFL).coerceIn(1L, 8192L)
                                    if (cnfLba > 0L && cnfLba * 2048L + cnfLen <= raf.length()) {
                                        val cnfBuf = ByteArray(cnfLen.toInt())
                                        raf.seek(cnfLba * 2048L)
                                        raf.readFully(cnfBuf)
                                        val text = String(cnfBuf, Charsets.ISO_8859_1).uppercase()
                                        if ("BOOT2" in text) return true
                                        if ("BOOT" in text) return false
                                    }
                                }
                            }
                            off += recLen
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    private fun detectDiscSystem(files: List<File>, hintSystem: ConsoleSystem?): ConsoleSystem {
        if (hintSystem == ConsoleSystem.PS2) return ConsoleSystem.PS2
        if (hintSystem == ConsoleSystem.PS1) return ConsoleSystem.PS1
        if (files.any { it.extension.lowercase() in setOf("cso", "isz", "elf") }) {
            return ConsoleSystem.PS2
        }
        val chdFiles = files.filter { it.extension.equals("chd", ignoreCase = true) }
        for (chd in chdFiles) {
            if (readChdLogicalBytes(chd) > 820L * 1024L * 1024L) {
                return ConsoleSystem.PS2
            }
        }
        val probeFiles = files.filter { it.extension.lowercase() in setOf("iso", "bin", "img") }
        for (f in probeFiles) {
            if (f.extension.equals("iso", ignoreCase = true) || f.extension.equals("img", ignoreCase = true)) {
                val hdr = runCatching {
                    FileInputStream(f).use { inp ->
                        val (h, hl) = readUpTo(inp, 65536)
                        sniffHeaderKind(h, hl)
                    }
                }.getOrDefault(HeaderKind.UNKNOWN)
                if (hdr == HeaderKind.UDF_DISC) {
                    return ConsoleSystem.PS2
                }
            }
            if (f.extension.equals("iso", ignoreCase = true)) {
                probeIsoForBoot2(f)?.let { isPs2 ->
                    return if (isPs2) ConsoleSystem.PS2 else ConsoleSystem.PS1
                }
            }
        }
        val totalDiscBytes = files.sumOf { it.length() }
        if (totalDiscBytes > 760L * 1024L * 1024L) {
            return ConsoleSystem.PS2
        }
        val buf = ByteArray(131072)
        for (f in probeFiles) {
            val isPs2 = runCatching {
                FileInputStream(f).use { inp ->
                    var scanned = 0L
                    var hit = false
                    while (scanned < 16L * 1024L * 1024L) {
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

    fun inspectPs2IsoReadiness(file: File): String? {
        if (!file.exists() || file.length() < 64L * 1024L) {
            return "Файл .iso пуст или недокачан (меньше 64 КБ)"
        }
        val (head, headLen) = runCatching {
            FileInputStream(file).use { readUpTo(it, 65536) }
        }.getOrElse {
            return "Не удалось прочитать .iso файл: ${it.message}"
        }
        val kind = sniffHeaderKind(head, headLen)
        when (kind) {
            HeaderKind.HTML_OR_TEXT -> return "Файл является HTML-страницей сайта, а не образом игры. Скачай прямой .iso / .chd файл."
            HeaderKind.ARCHIVE_RAR -> return "Файл является архивом .rar — сначала распакуй его в .iso"
            HeaderKind.ARCHIVE_7Z -> return "Файл является архивом .7z — сначала распакуй его в .iso"
            HeaderKind.ARCHIVE_GZIP -> return "Файл сжат .gz — сначала распакуй его в .iso"
            HeaderKind.ZIP -> return "Файл является архивом .zip — сначала распакуй .iso из архива"
            else -> Unit
        }
        val hasIso9660At2048 = matchesAsciiAt(head, headLen, 0x8001, "CD001")
        val hasIso9660At2352 = matchesAsciiAt(head, headLen, 0x9319, "CD001")
        if (!hasIso9660At2048 && !hasIso9660At2352) {
            if (kind == HeaderKind.UDF_DISC) {
                return "Этот .iso записан только в UDF без ISO9660 (CD001) — ядро PS2 (Play!) требует стандартный ISO9660 / UDF-Bridge образ."
            }
            return "Файл .iso не содержит файловую систему диска PS2 (ISO9660 CD001) — возможно, образ повреждён или недокачан."
        }
        if (hasIso9660At2048) {
            val boot2Check = probeIsoForBoot2(file)
            if (boot2Check == false) {
                return "В SYSTEM.CNF этого образа указан запуск PS1 (BOOT=), а не PS2 (BOOT2=)."
            }
        }
        return null
    }

    private fun validateDiscImageFile(bootFile: File, system: ConsoleSystem) {
        if (!bootFile.exists() || bootFile.length() == 0L) {
            error("Файл образа диска пуст")
        }
        val (head, headLen) = FileInputStream(bootFile).use { readUpTo(it, 65536) }
        val kind = sniffHeaderKind(head, headLen)
        rejectInvalidHeaderOrArchive(kind)

        val ext = bootFile.extension.lowercase()
        if (ext == "chd" && kind != HeaderKind.CHD) {
            error("Файл .chd повреждён (отсутствует заголовок MComprHD)")
        }
        if (ext == "cso" && kind != HeaderKind.CSO) {
            error("Файл .cso повреждён (отсутствует заголовок CISO)")
        }
        if (ext == "isz" && kind != HeaderKind.ISZ) {
            error("Файл .isz повреждён (отсутствует заголовок IsZ!)")
        }
        if (ext == "elf" && kind != HeaderKind.ELF) {
            error("Файл .elf повреждён (неверный заголовок ELF)")
        }
        if (system == ConsoleSystem.PS2 && ext == "iso") {
            inspectPs2IsoReadiness(bootFile)?.let { msg -> error(msg) }
        }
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
        if (files.isEmpty()) error("Внутри архива нет файлов игры")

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
            error("Не найдены поддерживаемые файлы образа (.chd, .iso, .cso, .pbp, .cue, .bin)")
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
        validateDiscImageFile(bootFile, resolvedSystem)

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
        fun formatBytes(bytes: Long): String {
            val mb = bytes / (1024.0 * 1024.0)
            return when {
                mb >= 1024.0 -> String.format("%.2f ГБ", mb / 1024.0)
                mb >= 1.0 -> String.format("%.1f МБ", mb)
                else -> "${(bytes / 1024L).coerceAtLeast(1L)} КБ"
            }
        }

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
