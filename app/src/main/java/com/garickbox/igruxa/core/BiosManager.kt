package com.garickbox.igruxa.core

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class BiosStatus(
    val hasRealBios: Boolean,
    val preferHle: Boolean,
    val files: List<String>,
    val lastAutoMessage: String? = null
) {
    fun shortLabel(): String = when {
        hasRealBios && !preferHle -> "BIOS ✓ (${files.firstOrNull() ?: "PS1"})"
        hasRealBios && preferHle -> "BIOS: HLE (режим)"
        else -> "BIOS: Встроенный HLE"
    }
}

data class Ps2BiosStatus(
    val hasBios: Boolean,
    val files: List<String>,
    val lastAutoMessage: String? = null
) {
    fun shortLabel(): String = if (hasBios) {
        "PS2 BIOS ✓ (${files.firstOrNull() ?: "OK"})"
    } else {
        "PS2 BIOS не установлен"
    }

    fun compactLabel(): String = if (hasBios) {
        "BIOS: ✓ OK"
    } else {
        "BIOS: Выбрать!"
    }
}

data class AnyBiosInstallResult(
    val message: String,
    val system: ConsoleSystem
)

data class BiosValidation(
    val canonicalName: String,
    val regionLabel: String,
    val md5: String,
    val sizeBytes: Long
)

object BiosManager {
    private const val PREFS = "igruxa_ps1_bios_prefs"
    private const val PREFS_PS2 = "igruxa_ps2_bios_prefs"
    private const val KEY_PREFER_HLE = "prefer_hle"
    private const val KEY_LAST_MSG = "last_msg"
    private const val KEY_CUSTOM_BIOS_URL = "custom_bios_url"

    val STANDARD_BIOS_FILES = listOf(
        "scph5501.bin",
        "scph5500.bin",
        "scph5502.bin",
        "scph1001.bin",
        "scph7502.bin",
        "psxonpsp660.bin"
    )

    private val KNOWN_MD5 = mapOf(
        "490f666e1afb15b7362b406ed1cea246" to ("scph5501.bin" to "NTSC-U (USA)"),
        "8dd7d5296a650fac7319bce665a6a53c" to ("scph5500.bin" to "NTSC-J (Japan)"),
        "32736f17079d0b2b7024407c39bd3050" to ("scph5502.bin" to "PAL (Europe)"),
        "924e392ed05558ffdb115408c263dccf" to ("scph1001.bin" to "NTSC-U v2.2"),
        "b9d9a0286c33dc6b7237bb13cd46fdee" to ("scph5501.bin" to "PS1 BIOS"),
        "c53ca5908936d412331790f4426c6c33" to ("psxonpsp660.bin" to "PSP 6.60 PSX BIOS")
    )

    fun getSystemDir(context: Context): File = File(context.filesDir, "system").apply { mkdirs() }

    fun getPs2BiosDir(context: Context): File =
        File(File(getSystemDir(context), "pcsx2"), "bios").apply { mkdirs() }

    fun getPreferHle(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PREFER_HLE, false)

    fun setPreferHle(context: Context, preferHle: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PREFER_HLE, preferHle).apply()
    }

    fun getCustomBiosUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_BIOS_URL, "")
            .orEmpty()

    fun getPs2CustomBiosUrl(context: Context): String =
        context.getSharedPreferences(PREFS_PS2, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_BIOS_URL, "")
            .orEmpty()

    private fun setCustomBiosUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CUSTOM_BIOS_URL, url).apply()
    }

    private fun setPs2CustomBiosUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS_PS2, Context.MODE_PRIVATE)
            .edit().putString(KEY_CUSTOM_BIOS_URL, url).apply()
    }

    private fun setLastMessage(context: Context, msg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_MSG, msg).apply()
    }

    private fun setPs2LastMessage(context: Context, msg: String) {
        context.getSharedPreferences(PREFS_PS2, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_MSG, msg).apply()
    }

    fun getStatus(context: Context): BiosStatus {
        val sysDir = getSystemDir(context)
        val present = sysDir.listFiles()
            ?.filter { it.isFile && (it.length() == 524288L || it.length() == 4194304L) }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        val msg = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_MSG, null)
        return BiosStatus(
            hasRealBios = present.isNotEmpty(),
            preferHle = getPreferHle(context),
            files = present,
            lastAutoMessage = msg
        )
    }

    fun getPs2Status(context: Context): Ps2BiosStatus {
        val dir = getPs2BiosDir(context)
        val present = dir.listFiles()
            ?.filter { f ->
                f.isFile &&
                    f.length() in (4L * 1024L * 1024L)..(8L * 1024L * 1024L) &&
                    !f.name.lowercase().endsWith(".mec") &&
                    !f.name.lowercase().endsWith(".nvm") &&
                    runCatching {
                        val b = f.readBytes()
                        looksLikePs2Bios(b)
                    }.getOrDefault(false)
            }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        val msg = context.getSharedPreferences(PREFS_PS2, Context.MODE_PRIVATE).getString(KEY_LAST_MSG, null)
        return Ps2BiosStatus(
            hasBios = present.isNotEmpty(),
            files = present,
            lastAutoMessage = msg
        )
    }

    fun ensureBiosReady(context: Context): BiosStatus {
        val sysDir = getSystemDir(context)
        val existing = getStatus(context)
        if (existing.hasRealBios) {
            ensureRegionFallbacks(sysDir)
            return getStatus(context)
        }

        val scanDirs = buildList {
            add(File(context.filesDir, "roms"))
            add(context.filesDir)
            context.getExternalFilesDir(null)?.let { add(it) }
            runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/Download") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/RetroArch/system") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/DuckStation/bios") }.getOrNull()?.let { add(it) }
        }

        for (dir in scanDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val candidates = dir.listFiles()?.filter {
                it.isFile && (it.length() == 524288L || it.length() == 4194304L) &&
                    (it.name.lowercase().endsWith(".bin") || it.name.lowercase().endsWith(".rom"))
            }.orEmpty()
            for (cand in candidates) {
                val bytes = runCatching { cand.readBytes() }.getOrNull() ?: continue
                if (looksLikePs2Bios(bytes)) continue
                val valid = inspectBiosBytes(bytes, cand.name)
                if (valid != null) {
                    installBiosBytes(context, bytes, cand.name)
                    setLastMessage(context, "Автоподключён BIOS: ${valid.canonicalName} (${valid.regionLabel})")
                    return getStatus(context)
                }
            }
        }
        return getStatus(context)
    }

    fun ensurePs2BiosReady(context: Context): Ps2BiosStatus {
        val existing = getPs2Status(context)
        if (existing.hasBios) return existing

        val scanDirs = buildList {
            add(File(context.filesDir, "roms"))
            add(context.filesDir)
            context.getExternalFilesDir(null)?.let { add(it) }
            runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/Download") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/Download/bios") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/PCSX2/bios") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/AetherSX2/bios") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/NetherSX2/bios") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/ARMSX2/bios") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/RetroArch/system/pcsx2/bios") }.getOrNull()?.let { add(it) }
            runCatching { File("/sdcard/RetroArch/system") }.getOrNull()?.let { add(it) }
        }

        for (dir in scanDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val candidates = dir.listFiles()?.filter {
                it.isFile &&
                    it.length() in (4L * 1024L * 1024L)..(8L * 1024L * 1024L) &&
                    (it.name.lowercase().endsWith(".bin") || it.name.lowercase().endsWith(".rom"))
            }.orEmpty()
            for (cand in candidates) {
                val bytes = runCatching { cand.readBytes() }.getOrNull() ?: continue
                val valid = inspectPs2BiosBytes(bytes, cand.name)
                if (valid != null) {
                    installPs2BiosBytes(context, bytes, cand.name)
                    // Copy matching .mec / .nvm if sitting alongside
                    val stem = cand.nameWithoutExtension
                    for (ext in listOf(".mec", ".nvm", ".MEC", ".NVM")) {
                        val aux = File(dir, "$stem$ext")
                        if (aux.exists() && aux.isFile && aux.length() <= 65536L) {
                            runCatching { aux.copyTo(File(getPs2BiosDir(context), aux.name), overwrite = true) }
                        }
                    }
                    setPs2LastMessage(context, "Автоподключён PS2 BIOS: ${valid.canonicalName} (${valid.regionLabel})")
                    return getPs2Status(context)
                }
            }
        }
        return getPs2Status(context)
    }

    private fun ensureRegionFallbacks(sysDir: File) {
        val anyBios = STANDARD_BIOS_FILES.firstNotNullOfOrNull { name ->
            File(sysDir, name).takeIf { it.exists() && it.length() >= 524288L }
        } ?: sysDir.listFiles()?.firstOrNull {
            it.isFile && (it.length() == 524288L || it.length() == 4194304L)
        } ?: return

        val bytes = runCatching { anyBios.readBytes() }.getOrNull() ?: return
        if (!looksLikePs1Bios(bytes)) return

        for (alias in listOf("scph5501.bin", "scph5500.bin", "scph5502.bin")) {
            val f = File(sysDir, alias)
            if (!f.exists()) {
                runCatching { f.writeBytes(bytes) }
            }
        }
    }

    fun inspectBiosBytes(bytes: ByteArray, fileNameHint: String = ""): BiosValidation? {
        val len = bytes.size.toLong()
        if (len != 524288L && len != 4194304L) return null
        if (len == 4194304L && looksLikePs2Bios(bytes)) return null
        if (!looksLikePs1Bios(bytes)) return null
        val md5 = md5Hex(bytes)
        val known = KNOWN_MD5[md5]
        if (known != null) {
            return BiosValidation(known.first, known.second, md5, len)
        }
        val lower = fileNameHint.lowercase()
        val guessedName = when {
            len == 4194304L -> "psxonpsp660.bin"
            "5500" in lower || "jp" in lower -> "scph5500.bin"
            "5502" in lower || "7502" in lower || "eu" in lower || "pal" in lower -> "scph5502.bin"
            "1001" in lower -> "scph1001.bin"
            else -> when (if (bytes.size > 0x7ff51) bytes[0x7ff51].toInt() else 0) {
                0x45 -> "scph5502.bin"
                0x4a -> "scph5500.bin"
                else -> "scph5501.bin"
            }
        }
        val regionLabel = when (guessedName) {
            "scph5500.bin" -> "NTSC-J"
            "scph5502.bin" -> "PAL"
            "psxonpsp660.bin" -> "PSP PSX 6.60"
            else -> "NTSC-U / Universal"
        }
        return BiosValidation(guessedName, regionLabel, md5, len)
    }

    fun inspectPs2BiosBytes(bytes: ByteArray, fileNameHint: String = ""): BiosValidation? {
        val len = bytes.size.toLong()
        if (len < 4L * 1024L * 1024L || len > 8L * 1024L * 1024L) return null
        if (!looksLikePs2Bios(bytes)) return null
        val md5 = md5Hex(bytes)
        val rawName = File(fileNameHint.ifBlank { "ps2_bios.bin" }).name
        val cleanName = if (rawName.lowercase().endsWith(".bin") || rawName.lowercase().endsWith(".rom")) {
            rawName
        } else {
            "${rawName.substringBeforeLast('.')}.bin"
        }
        val regionLabel = detectPs2BiosVersionAndRegion(bytes)
        return BiosValidation(cleanName, regionLabel, md5, len)
    }

    private fun looksLikePs1Bios(bytes: ByteArray): Boolean {
        if (bytes.size < 0x200) return false
        if (bytes.size == 4194304 && looksLikePs2Bios(bytes)) return false
        val hasResetHeader = bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x08.toByte() &&
            bytes[3] == 0x3C.toByte() &&
            bytes[4] == 0x3F.toByte()
        if (hasResetHeader) return true
        val slice = String(bytes, 0, minOf(bytes.size, 0x300), Charsets.ISO_8859_1)
        if ("PS compatible" in slice || "Sony Computer Entertainment" in slice || "CEX-" in slice) {
            return true
        }
        if (bytes.size == 4194304) {
            val pspHeader = String(bytes, 0, 64, Charsets.ISO_8859_1)
            return "SCE" in pspHeader || "PSX" in pspHeader
        }
        return false
    }

    fun looksLikePs2Bios(bytes: ByteArray): Boolean {
        if (bytes.size < 4 * 1024 * 1024 || bytes.size > 8 * 1024 * 1024) return false
        // PS2 BIOS ROMs contain ROMDIR entries ("RESET", "ROMVER", and OSDSYS/IOPBTCONF/EXTINFO).
        val resetPattern = byteArrayOf('R'.code.toByte(), 'E'.code.toByte(), 'S'.code.toByte(), 'E'.code.toByte(), 'T'.code.toByte(), 0, 0, 0, 0, 0)
        val romverPattern = byteArrayOf('R'.code.toByte(), 'O'.code.toByte(), 'M'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(), 'R'.code.toByte(), 0, 0, 0, 0)
        val hasReset = indexOfPattern(bytes, resetPattern, 0, bytes.size) >= 0
        val hasRomver = indexOfPattern(bytes, romverPattern, 0, bytes.size) >= 0
        if (hasReset && hasRomver) return true
        // Fallback: check PS2-specific ROM strings in up to first 2 MB
        val headText = String(bytes, 0, minOf(bytes.size, 2 * 1024 * 1024), Charsets.ISO_8859_1)
        return ("ROMVER" in headText && ("OSDSYS" in headText || "IOPBTCONF" in headText || "PS2LOGO" in headText))
    }

    private fun detectPs2BiosVersionAndRegion(bytes: ByteArray): String {
        val romverPattern = byteArrayOf('R'.code.toByte(), 'O'.code.toByte(), 'M'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(), 'R'.code.toByte(), 0, 0, 0, 0)
        val romdirPos = indexOfPattern(bytes, romverPattern, 0, bytes.size)
        val scanStr = String(bytes, 0, minOf(bytes.size, 2 * 1024 * 1024), Charsets.ISO_8859_1)
        val m = Regex("(\\d{4})([AEJUC])C(20\\d{2}|199\\d)").find(scanStr)
        if (m != null) {
            val verNum = m.groupValues[1]
            val verFmt = if (verNum.length == 4) "${verNum.substring(0, 2).toIntOrNull() ?: 0}.${verNum.substring(2)}" else verNum
            val reg = when (m.groupValues[2]) {
                "A", "U" -> "USA"
                "E" -> "Europe"
                "J" -> "Japan"
                "C" -> "China"
                else -> "Global"
            }
            return "PS2 v$verFmt ($reg)"
        }
        if (romdirPos >= 0) return "PS2 ROM (4 МБ)"
        return "PS2 BIOS"
    }

    private fun indexOfPattern(haystack: ByteArray, needle: ByteArray, start: Int, end: Int): Int {
        val limit = minOf(end, haystack.size) - needle.size
        if (limit < start) return -1
        outer@ for (i in start..limit) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    fun installBiosBytes(context: Context, bytes: ByteArray, fileNameHint: String): Result<BiosValidation> {
        val v = inspectBiosBytes(bytes, fileNameHint)
            ?: return Result.failure(IllegalArgumentException("Файл не похож на BIOS PS1 (нужен 512 КБ .bin или 4 МБ psxonpsp660.bin)"))
        val sysDir = getSystemDir(context)
        File(sysDir, v.canonicalName).writeBytes(bytes)
        ensureRegionFallbacks(sysDir)
        setPreferHle(context, false)
        setLastMessage(context, "Установлен ${v.canonicalName} (${v.regionLabel})")
        return Result.success(v)
    }

    fun installPs2BiosBytes(context: Context, bytes: ByteArray, fileNameHint: String): Result<BiosValidation> {
        val v = inspectPs2BiosBytes(bytes, fileNameHint)
            ?: return Result.failure(IllegalArgumentException("Файл не похож на BIOS PlayStation 2 (нужен .bin/.rom 4–8 МБ с PS2 ROMDIR)"))
        val dir = getPs2BiosDir(context)
        File(dir, v.canonicalName).writeBytes(bytes)
        setPs2LastMessage(context, "Установлен PS2 BIOS: ${v.canonicalName} (${v.regionLabel})")
        return Result.success(v)
    }

    fun tryInstallAnyBiosBytes(context: Context, bytes: ByteArray, fileNameHint: String): AnyBiosInstallResult? {
        inspectPs2BiosBytes(bytes, fileNameHint)?.let { v ->
            installPs2BiosBytes(context, bytes, fileNameHint).getOrThrow()
            return AnyBiosInstallResult("Установлен PS2 BIOS: ${v.canonicalName} (${v.regionLabel})", ConsoleSystem.PS2)
        }
        inspectBiosBytes(bytes, fileNameHint)?.let { v ->
            installBiosBytes(context, bytes, fileNameHint).getOrThrow()
            return AnyBiosInstallResult("Установлен PS1 BIOS: ${v.canonicalName} (${v.regionLabel})", ConsoleSystem.PS1)
        }
        return null
    }

    fun importAnyFromUri(context: Context, uri: Uri, preferredSystem: ConsoleSystem? = null): Result<AnyBiosInstallResult> {
        val displayName = resolveDisplayName(context, uri) ?: "bios.bin"
        return runCatching {
            val maxBytes = 32L * 1024L * 1024L
            val raw = context.contentResolver.openInputStream(uri)?.use { readBounded(it, -1L, maxBytes) {} }
                ?: error("Не удалось прочитать файл BIOS")
            installAnyFromBytesOrZip(context, raw, displayName, preferredSystem)
        }
    }

    fun installAnyFromBytesOrZip(
        context: Context,
        raw: ByteArray,
        nameHint: String,
        preferredSystem: ConsoleSystem? = null
    ): AnyBiosInstallResult {
        val lower = nameHint.lowercase()
        val isZip = lower.endsWith(".zip") || (raw.size > 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte())
        if (isZip) {
            val ps2Names = mutableListOf<String>()
            val ps1Names = mutableListOf<String>()
            val auxFiles = mutableListOf<Pair<String, ByteArray>>()
            ZipInputStream(raw.inputStream()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory || entry.name.startsWith("__MACOSX")) {
                        zis.closeEntry()
                        continue
                    }
                    val entryName = File(entry.name.replace('\\', '/')).name
                    val ext = entryName.substringAfterLast('.', "").lowercase()
                    if (entry.size > 16L * 1024L * 1024L) {
                        zis.closeEntry()
                        continue
                    }
                    val entryBytes = runCatching { readBounded(zis, entry.size, 16L * 1024L * 1024L) {} }.getOrNull()
                    if (entryBytes != null) {
                        if (ext in setOf("mec", "nvm") && entryBytes.size <= 65536) {
                            auxFiles += entryName to entryBytes
                        } else if (entryBytes.size in 524288..(8 * 1024 * 1024)) {
                            if (inspectPs2BiosBytes(entryBytes, entryName) != null) {
                                val res = installPs2BiosBytes(context, entryBytes, entryName)
                                if (res.isSuccess) ps2Names += res.getOrThrow().canonicalName
                            } else if (inspectBiosBytes(entryBytes, entryName) != null) {
                                val res = installBiosBytes(context, entryBytes, entryName)
                                if (res.isSuccess) ps1Names += res.getOrThrow().canonicalName
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
            if (ps2Names.isNotEmpty()) {
                val dir = getPs2BiosDir(context)
                for ((auxName, auxBytes) in auxFiles) {
                    runCatching { File(dir, auxName).writeBytes(auxBytes) }
                }
            }
            return when {
                preferredSystem == ConsoleSystem.PS1 && ps1Names.isNotEmpty() ->
                    AnyBiosInstallResult("Установлен PS1 BIOS из ZIP: ${ps1Names.distinct().joinToString(", ")}", ConsoleSystem.PS1)
                ps2Names.isNotEmpty() ->
                    AnyBiosInstallResult("Установлен PS2 BIOS из ZIP: ${ps2Names.distinct().joinToString(", ")}", ConsoleSystem.PS2)
                ps1Names.isNotEmpty() ->
                    AnyBiosInstallResult("Установлен PS1 BIOS из ZIP: ${ps1Names.distinct().joinToString(", ")}", ConsoleSystem.PS1)
                else -> error("В архиве $nameHint не найден BIOS PS2 (.bin/.rom 4–8 МБ) или PS1 (512 КБ)")
            }
        }
        return tryInstallAnyBiosBytes(context, raw, nameHint)
            ?: error("Файл $nameHint не похож на BIOS PS2 (.bin/.rom 4–8 МБ) или PS1 (512 КБ)")
    }

    fun importFromUri(context: Context, uri: Uri): Result<String> {
        val displayName = resolveDisplayName(context, uri) ?: "bios.bin"
        return runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Не удалось прочитать файл BIOS")
            installFromBytesOrZip(context, raw, displayName)
        }
    }

    fun importPs2FromUri(context: Context, uri: Uri): Result<String> {
        val displayName = resolveDisplayName(context, uri) ?: "scph39001.bin"
        return runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Не удалось прочитать файл PS2 BIOS")
            installPs2FromBytesOrZip(context, raw, displayName)
        }
    }

    fun installFromFile(context: Context, file: File): Result<String> {
        return runCatching {
            installFromBytesOrZip(context, file.readBytes(), file.name)
        }
    }

    fun installPs2FromFile(context: Context, file: File): Result<String> {
        return runCatching {
            installPs2FromBytesOrZip(context, file.readBytes(), file.name)
        }
    }

    fun installFromBytesOrZip(context: Context, raw: ByteArray, nameHint: String): String {
        val lower = nameHint.lowercase()
        if (lower.endsWith(".zip") || (raw.size > 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte())) {
            val installed = mutableListOf<String>()
            ZipInputStream(raw.inputStream()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val entryName = File(entry.name).name
                    val entryBytes = zis.readBytes()
                    val res = installBiosBytes(context, entryBytes, entryName)
                    if (res.isSuccess) {
                        installed.add(res.getOrThrow().canonicalName)
                    }
                    zis.closeEntry()
                }
            }
            if (installed.isEmpty()) {
                error("В архиве $nameHint не найден валидный PS1 BIOS (.bin 512 КБ)")
            }
            return "Установлено из ZIP: ${installed.distinct().joinToString(", ")}"
        }
        val res = installBiosBytes(context, raw, nameHint).getOrThrow()
        return "Установлен BIOS: ${res.canonicalName} (${res.regionLabel})"
    }

    fun installPs2FromBytesOrZip(context: Context, raw: ByteArray, nameHint: String): String {
        val lower = nameHint.lowercase()
        if (lower.endsWith(".zip") || (raw.size > 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte())) {
            val installed = mutableListOf<String>()
            val auxFiles = mutableListOf<Pair<String, ByteArray>>()
            ZipInputStream(raw.inputStream()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val entryName = File(entry.name).name
                    val entryBytes = zis.readBytes()
                    val ext = entryName.substringAfterLast('.', "").lowercase()
                    if (ext in setOf("mec", "nvm") && entryBytes.size <= 65536) {
                        auxFiles += entryName to entryBytes
                    } else {
                        val res = installPs2BiosBytes(context, entryBytes, entryName)
                        if (res.isSuccess) {
                            installed.add(res.getOrThrow().canonicalName)
                        }
                    }
                    zis.closeEntry()
                }
            }
            if (installed.isEmpty()) {
                error("В архиве $nameHint не найден валидный PS2 BIOS (.bin/.rom 4–8 МБ)")
            }
            val dir = getPs2BiosDir(context)
            for ((auxName, auxBytes) in auxFiles) {
                runCatching { File(dir, auxName).writeBytes(auxBytes) }
            }
            return "Установлен PS2 BIOS из ZIP: ${installed.distinct().joinToString(", ")}"
        }
        val res = installPs2BiosBytes(context, raw, nameHint).getOrThrow()
        return "Установлен PS2 BIOS: ${res.canonicalName} (${res.regionLabel})"
    }

    fun downloadBiosFromUrl(
        context: Context,
        rawUrl: String,
        onProgress: (Int) -> Unit = {}
    ): Result<String> {
        val cleanUrl = rawUrl.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("Укажите http:// или https:// ссылку на .bin или .zip"))
        }
        return runCatching {
            val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 60000
                setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                error("HTTP $code при загрузке BIOS")
            }
            val total = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: conn.contentLength.toLong()
            val maxBytes = 16L * 1024L * 1024L
            if (total > maxBytes) {
                conn.disconnect()
                error("Файл слишком большой для BIOS (>16 МБ)")
            }
            val bytes = try {
                conn.inputStream.use { input -> readBounded(input, total, maxBytes, onProgress) }
            } finally {
                conn.disconnect()
            }
            val nameHint = cleanUrl.substringAfterLast('/').substringBefore('?').ifBlank { "scph5501.bin" }
            setCustomBiosUrl(context, cleanUrl)
            installFromBytesOrZip(context, bytes, nameHint)
        }
    }

    fun downloadPs2BiosFromUrl(
        context: Context,
        rawUrl: String,
        onProgress: (Int) -> Unit = {}
    ): Result<String> {
        val cleanUrl = rawUrl.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("Укажите http:// или https:// ссылку на .bin, .rom или .zip"))
        }
        return runCatching {
            val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 60000
                setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                error("HTTP $code при загрузке PS2 BIOS")
            }
            val total = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: conn.contentLength.toLong()
            val maxBytes = 32L * 1024L * 1024L
            if (total > maxBytes) {
                conn.disconnect()
                error("Файл слишком большой для PS2 BIOS (>32 МБ)")
            }
            val bytes = try {
                conn.inputStream.use { input -> readBounded(input, total, maxBytes, onProgress) }
            } finally {
                conn.disconnect()
            }
            val nameHint = cleanUrl.substringAfterLast('/').substringBefore('?').ifBlank { "scph39001.bin" }
            setPs2CustomBiosUrl(context, cleanUrl)
            installPs2FromBytesOrZip(context, bytes, nameHint)
        }
    }

    fun clearCustomBios(context: Context) {
        getSystemDir(context).listFiles()?.forEach {
            if (it.isFile && (it.name.lowercase().endsWith(".bin") || it.name.lowercase().endsWith(".rom"))) {
                it.delete()
            }
        }
        setLastMessage(context, "Внешний BIOS очищен · работает встроенный HLE")
    }

    fun clearPs2Bios(context: Context) {
        getPs2BiosDir(context).listFiles()?.forEach {
            if (it.isFile) it.delete()
        }
        setPs2LastMessage(context, "PS2 BIOS очищен")
    }

    private fun readBounded(
        input: InputStream,
        total: Long,
        maxBytes: Long,
        onProgress: (Int) -> Unit
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var readTotal = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            readTotal += n
            if (readTotal > maxBytes) error("Файл превышает ${maxBytes / (1024L * 1024L)} МБ")
            out.write(buf, 0, n)
            if (total > 0) {
                onProgress(((readTotal * 100) / total).toInt().coerceIn(0, 100))
            }
        }
        return out.toByteArray()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment
    }

    private fun md5Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
