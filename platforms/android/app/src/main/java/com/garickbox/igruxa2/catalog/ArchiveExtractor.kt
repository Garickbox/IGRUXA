package com.garickbox.igruxa2.catalog

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

object ArchiveExtractor {
    enum class Kind { ZIP, SEVEN_Z, NONE }

    private val VALID_EXTS = setOf(
        "nes", "fds", "unf", "unif",
        "md", "gen", "bin", "smd", "sms", "gg", "sg",
        "sfc", "smc",
        "gba", "gb", "gbc",
        "n64", "z64", "v64",
        "nds", "cso", "iso", "img", "cue", "ccd", "mdf", "toc", "m3u", "chd", "pbp", "exe",
        "rom", "bios",
    )

    fun detect(file: File): Kind {
        if (!file.isFile || file.length() < 6L) return Kind.NONE
        val magic = ByteArray(6)
        val n = runCatching { FileInputStream(file).use { it.read(magic) } }.getOrDefault(0)
        if (n >= 4 && magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
            magic[2] == 0x03.toByte() && magic[3] == 0x04.toByte()
        ) return Kind.ZIP
        if (n >= 6 &&
            magic[0] == 0x37.toByte() && magic[1] == 0x7A.toByte() &&
            magic[2] == 0xBC.toByte() && magic[3] == 0xAF.toByte() &&
            magic[4] == 0x27.toByte() && magic[5] == 0x1C.toByte()
        ) return Kind.SEVEN_Z
        return when (file.extension.lowercase(Locale.ROOT)) {
            "zip" -> Kind.ZIP
            "7z" -> Kind.SEVEN_Z
            else -> Kind.NONE
        }
    }

    /**
     * Extracts .7z or .zip into [targetDir].
     * Deletes [archive] ONLY if extraction succeeds AND produces at least 1 non-empty file.
     */
    fun extractAndMaybeDelete(
        archive: File,
        targetDir: File,
        onStatus: (String) -> Unit = {},
    ): Result<List<File>> = runCatching {
        val kind = detect(archive)
        require(kind != Kind.NONE) { "Неизвестный формат архива: ${archive.name}" }
        targetDir.mkdirs()
        val canonicalRoot = targetDir.canonicalPath + File.separator
        val extracted = mutableListOf<File>()
        val buf = ByteArray(65536)

        when (kind) {
            Kind.ZIP -> {
                onStatus("Распаковка ZIP...")
                ZipInputStream(BufferedInputStream(FileInputStream(archive), 65536)).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (entry.isDirectory) { zis.closeEntry(); continue }
                        val safeName = sanitizeRelativeName(entry.name) ?: continue
                        val outFile = File(targetDir, safeName)
                        if (!outFile.canonicalPath.startsWith(canonicalRoot)) continue
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val r = zis.read(buf)
                                if (r <= 0) break
                                fos.write(buf, 0, r)
                            }
                        }
                        if (outFile.length() > 0L) extracted += outFile
                        zis.closeEntry()
                    }
                }
            }
            Kind.SEVEN_Z -> {
                onStatus("Распаковка 7z...")
                SevenZFile.builder().setFile(archive).get().use { sz ->
                    while (true) {
                        val entry = sz.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val safeName = sanitizeRelativeName(entry.name) ?: continue
                        val outFile = File(targetDir, safeName)
                        if (!outFile.canonicalPath.startsWith(canonicalRoot)) continue
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val r = sz.read(buf)
                                if (r <= 0) break
                                fos.write(buf, 0, r)
                            }
                        }
                        if (outFile.length() > 0L) extracted += outFile
                    }
                }
            }
            Kind.NONE -> Unit
        }

        val gameFiles = extracted.filter { f ->
            val ext = f.extension.lowercase(Locale.ROOT)
            ext in VALID_EXTS || ConsoleSystem.isRetroExternalExtension(ext, f.length()) != null
        }
        val finalFiles = if (gameFiles.isNotEmpty()) gameFiles else extracted
        require(finalFiles.isNotEmpty()) { "В архиве нет поддерживаемых файлов" }
        // Safe auto-delete ONLY after verified non-empty extraction.
        runCatching { archive.delete() }
        finalFiles
    }

    fun pickBootFile(files: List<File>): File {
        val priority = listOf(
            "m3u", "cue", "pbp", "chd", "iso", "cso",
            "nes", "fds", "md", "gen", "sfc", "smc",
            "gba", "gb", "gbc", "n64", "z64", "nds", "img", "bin",
        )
        for (ext in priority) {
            files.firstOrNull { it.extension.equals(ext, ignoreCase = true) }?.let { return it }
        }
        return files.maxByOrNull { it.length() } ?: files.first()
    }

    private fun sanitizeRelativeName(raw: String): String? {
        val leaf = raw.replace('\\', '/').substringAfterLast('/').trim()
        if (leaf.isBlank() || leaf == "." || leaf == "..") return null
        return leaf.replace(Regex("[^a-zA-Z0-9._ -]"), "_")
    }
}
