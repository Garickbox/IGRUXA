package com.garickbox.igruxa2.bios

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.garickbox.igruxa2.catalog.LibrarySystemDirs
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class Ps1BiosEntry(
    val fileName: String,
    val regionLabel: String,
    val valid: Boolean,
    val md5Verified: Boolean,
    val isRecommended: Boolean,
    val sizeBytes: Long,
    val md5: String,
)

data class Ps1BiosStatus(
    val hasValidBios: Boolean,
    val hasMd5VerifiedBios: Boolean,
    val preferHle: Boolean,
    val entries: List<Ps1BiosEntry>,
    val bestFileName: String?,
    val activeLabel: String,
    val biosFolderLabel: String,
    val lastMessage: String,
    val customUrl: String,
)

object Ps1BiosManager {
    private const val PREFS = "igruxa_bios_prefs"
    private const val KEY_PREFER_HLE = "prefer_hle"
    private const val KEY_LAST_MESSAGE = "last_message"
    private const val KEY_CUSTOM_URL = "custom_bios_url"

    private val KNOWN_MD5 = mapOf(
        "924e392ed05558ffdb115408c263dccf" to ("scph1001.bin" to "USA (SCPH-1001)"),
        "8dd7d5296a650fac7319bce665a6a53c" to ("scph5500.bin" to "Japan (SCPH-5500)"),
        "490f666e1afb15b7362b406ed1cea246" to ("scph5501.bin" to "USA (SCPH-5501)"),
        "32736f17079d0b2b7024407c39bd3050" to ("scph5502.bin" to "Europe (SCPH-5502)"),
        "1e68c231d0896b7eadcad1d7d8e76129" to ("scph7001.bin" to "USA (SCPH-7001)"),
        "b9d9a0286c33dc6b7237bb13cd46fdee" to ("scph1001.bin" to "USA Alt (SCPH-1001)"),
        "c53ca5908936d412331790f4426c6c33" to ("psxonpsp660.bin" to "PSP PS1 Official"),
    )

    // Best compatibility ranking: official PSP dump first, then 550x series, then 7001/1001.
    private val PRIORITY_ORDER = listOf(
        "psxonpsp660.bin",
        "scph5501.bin",
        "scph5502.bin",
        "scph5500.bin",
        "scph7001.bin",
        "scph7502.bin",
        "scph9002.bin",
        "scph1001.bin",
    )

    private val CANONICAL_NAMES = mapOf(
        "scph1001.bin" to "USA (SCPH-1001)",
        "scph5500.bin" to "Japan (SCPH-5500)",
        "scph5501.bin" to "USA (SCPH-5501)",
        "scph5502.bin" to "Europe (SCPH-5502)",
        "scph7001.bin" to "USA (SCPH-7001)",
        "scph7502.bin" to "Europe (SCPH-7502)",
        "scph9002.bin" to "Europe (SCPH-9002)",
        "psxonpsp660.bin" to "PSP 6.60 PS1 BIOS",
    )

    fun getSystemDir(context: Context): File =
        File(context.filesDir, "retro/system").apply { mkdirs() }

    /**
     * Scans `<romsDir>/system/bios/` (plus `BIOS/` and `bios/`) and copies any valid
     * PS1 BIOS files into the internal Libretro system dir, returning a concise report.
     */
    fun syncFromExternalDirs(context: Context): String {
        val sysDir = getSystemDir(context)
        val extBiosDir = LibrarySystemDirs.biosDir()
        var imported = 0
        val foundNames = mutableListOf<String>()
        for (dir in LibrarySystemDirs.biosSearchDirs(context)) {
            if (dir.canonicalPathSafe() == sysDir.canonicalPathSafe()) continue
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                val size = f.length()
                if (size != 524288L && size != 4194304L) continue
                val lower = f.name.lowercase()
                if (!(lower.endsWith(".bin") || lower.endsWith(".rom") || lower.startsWith("scph"))) continue
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
                if (!looksLikePs1Bios(bytes)) continue
                val md5 = md5Hex(bytes)
                val canonical = KNOWN_MD5[md5]?.first
                    ?: CANONICAL_NAMES.keys.firstOrNull { it == lower }
                    ?: lower
                val dst = File(sysDir, canonical)
                if (!dst.exists() || dst.length() != size || md5Hex(dst.readBytes()) != md5) {
                    runCatching { dst.writeBytes(bytes) }
                    imported++
                }
                if (canonical !in foundNames) foundNames += canonical
            }
        }
        ensureRegionFallbacks(sysDir)
        // Mirror internal best BIOS into `<romsDir>/system/bios/` so the user can inspect it in Termux.
        if (extBiosDir != null) {
            sysDir.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                val lower = f.name.lowercase()
                if (lower in PRIORITY_ORDER) {
                    val mirror = File(extBiosDir, f.name)
                    if (!mirror.exists() || mirror.length() != f.length()) {
                        runCatching { f.copyTo(mirror, overwrite = true) }
                    }
                }
            }
        }
        val best = pickBestEntry(context)
        val msg = when {
            best != null && imported > 0 ->
                "Найдено и обновлено ($imported): лучший ${best.fileName} (${if (best.md5Verified) "MD5 OK" else "размер/заголовок OK"})"
            best != null ->
                "Актуальный BIOS подтверждён: ${best.fileName} (${if (best.md5Verified) "MD5 OK" else "OK"})"
            else ->
                "Валидный PS1 BIOS не найден в ${LibrarySystemDirs.displayBiosPath(context)}"
        }
        setLastMessage(context, msg)
        return msg
    }

    fun ensureRegionFallbacks(sysDir: File) {
        val primary = PRIORITY_ORDER.map { File(sysDir, it) }
            .firstOrNull { it.exists() && (it.length() == 524288L || it.length() == 4194304L) }
            ?: return
        for (target in listOf("scph5500.bin", "scph5501.bin", "scph5502.bin", "scph1001.bin")) {
            val dst = File(sysDir, target)
            if (!dst.exists() || dst.length() < 524288L) {
                runCatching { primary.copyTo(dst, overwrite = true) }
            }
        }
    }

    fun hasValidBios(context: Context): Boolean =
        getSystemDir(context).listFiles()?.any { f ->
            f.isFile && (f.length() == 524288L || f.length() == 4194304L) &&
                runCatching { looksLikePs1Bios(f.readBytes()) }.getOrDefault(false)
        } == true

    fun pickBestEntry(context: Context): Ps1BiosEntry? {
        val entries = scanEntries(getSystemDir(context)).filter { it.valid }
        return entries.minWithOrNull(
            compareBy<Ps1BiosEntry>(
                { if (it.md5Verified) 0 else 1 },
                {
                    val idx = PRIORITY_ORDER.indexOf(it.fileName.lowercase())
                    if (idx >= 0) idx else 999
                },
            ),
        )
    }

    fun isPreferHle(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PREFER_HLE, false)

    fun setPreferHle(context: Context, preferHle: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PREFER_HLE, preferHle).apply()
    }

    fun getLastMessage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_MESSAGE, "").orEmpty()

    private fun setLastMessage(context: Context, msg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_MESSAGE, msg).apply()
    }

    fun getCustomUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM_URL, "").orEmpty()

    fun getStatus(context: Context): Ps1BiosStatus {
        val sysDir = getSystemDir(context)
        val rawEntries = scanEntries(sysDir)
        val best = rawEntries.filter { it.valid }.minWithOrNull(
            compareBy<Ps1BiosEntry>(
                { if (it.md5Verified) 0 else 1 },
                {
                    val idx = PRIORITY_ORDER.indexOf(it.fileName.lowercase())
                    if (idx >= 0) idx else 999
                },
            ),
        )
        val entries = rawEntries.map { e ->
            e.copy(isRecommended = best != null && e.fileName.equals(best.fileName, ignoreCase = true))
        }.sortedWith(compareByDescending<Ps1BiosEntry> { it.isRecommended }.thenByDescending { it.md5Verified }.thenBy { it.fileName.lowercase() })
        val hasValid = entries.any { it.valid }
        val hasMd5 = entries.any { it.md5Verified }
        val preferHle = isPreferHle(context)
        val activeLabel = when {
            preferHle -> "Встроенный HLE (внешний BIOS отключён — SwanStation не запустится)"
            best != null && best.md5Verified -> "Подтверждён лучший BIOS: ${best.fileName} · ${best.regionLabel} (MD5 OK)"
            best != null -> "Активен: ${best.fileName} · ${best.regionLabel} (заголовок OK, MD5 не в базе)"
            else -> "Авто-HLE (файл scph5501.bin не найден)"
        }
        return Ps1BiosStatus(
            hasValidBios = hasValid,
            hasMd5VerifiedBios = hasMd5,
            preferHle = preferHle,
            entries = entries,
            bestFileName = best?.fileName,
            activeLabel = activeLabel,
            biosFolderLabel = LibrarySystemDirs.displayBiosPath(context),
            lastMessage = getLastMessage(context),
            customUrl = getCustomUrl(context),
        )
    }

    private fun scanEntries(sysDir: File): List<Ps1BiosEntry> {
        val entries = mutableListOf<Ps1BiosEntry>()
        sysDir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { f ->
            if (!f.isFile) return@forEach
            val lower = f.name.lowercase()
            if (lower in CANONICAL_NAMES || lower.startsWith("scph") || lower.endsWith(".bin")) {
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@forEach
                val md5 = md5Hex(bytes)
                val known = KNOWN_MD5[md5]
                val valid = (bytes.size == 524288 || bytes.size == 4194304) && looksLikePs1Bios(bytes)
                val region = known?.second ?: CANONICAL_NAMES[lower] ?: if (valid) "PS1 BIOS" else "Неизвестно"
                entries += Ps1BiosEntry(
                    fileName = f.name,
                    regionLabel = region,
                    valid = valid,
                    md5Verified = known != null,
                    isRecommended = false,
                    sizeBytes = f.length(),
                    md5 = md5,
                )
            }
        }
        return entries
    }

    private fun looksLikePs1Bios(bytes: ByteArray): Boolean {
        if (bytes.size < 0x200) return false
        val hasResetHeader = bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x08.toByte() &&
            bytes[3] == 0x3C.toByte() &&
            (bytes[0] == 0x1F.toByte() || bytes[0] == 0x10.toByte() || bytes[0] == 0x00.toByte())
        if (hasResetHeader) return true
        if (md5Hex(bytes) in KNOWN_MD5) return true
        val slice = String(bytes, 0, minOf(bytes.size, 0x300), Charsets.ISO_8859_1)
        if ("PS compatible" in slice || "Sony Computer Entertainment" in slice || "CEX-" in slice) return true
        if (bytes.size == 4194304) {
            val pspHeader = String(bytes, 0, 64, Charsets.ISO_8859_1)
            return "SCE" in pspHeader || "PSX" in pspHeader
        }
        return false
    }

    fun installFromBytesOrZip(context: Context, raw: ByteArray, nameHint: String): String {
        val lower = nameHint.lowercase()
        val isZip = lower.endsWith(".zip") || (raw.size > 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte())
        val sysDir = getSystemDir(context)
        if (isZip) {
            val installed = mutableListOf<String>()
            ZipInputStream(raw.inputStream()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val b = zis.readBytes()
                        installSingle(context, sysDir, b, File(entry.name).name)?.let { installed += it }
                    }
                    zis.closeEntry()
                }
            }
            if (installed.isEmpty()) error("В архиве $nameHint не найден валидный PS1 BIOS (512 КБ .bin)")
            mirrorToExternalBiosDir(sysDir)
            val msg = "PS1 BIOS установлен из ZIP: ${installed.distinct().joinToString(", ")}"
            setLastMessage(context, msg)
            return msg
        }
        val name = installSingle(context, sysDir, raw, nameHint)
            ?: error("Файл $nameHint не является PS1 BIOS (ожидается 512 КБ .bin или 4 МБ psxonpsp660.bin)")
        mirrorToExternalBiosDir(sysDir)
        val msg = "Установлен PS1 BIOS: $name"
        setLastMessage(context, msg)
        return msg
    }

    private fun mirrorToExternalBiosDir(sysDir: File) {
        val extBiosDir = LibrarySystemDirs.biosDir() ?: return
        sysDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.lowercase() in PRIORITY_ORDER) {
                runCatching { f.copyTo(File(extBiosDir, f.name), overwrite = true) }
            }
        }
    }

    private fun installSingle(context: Context, sysDir: File, bytes: ByteArray, nameHint: String): String? {
        if ((bytes.size != 524288 && bytes.size != 4194304) || !looksLikePs1Bios(bytes)) return null
        val md5 = md5Hex(bytes)
        val canonical = KNOWN_MD5[md5]?.first ?: CANONICAL_NAMES.keys.firstOrNull { it == nameHint.lowercase() } ?: "scph5501.bin"
        File(sysDir, canonical).writeBytes(bytes)
        ensureRegionFallbacks(sysDir)
        setPreferHle(context, false)
        return canonical
    }

    fun importFromUri(context: Context, uri: Uri): Result<String> = runCatching {
        val name = resolveDisplayName(context, uri) ?: "scph5501.bin"
        val raw = context.contentResolver.openInputStream(uri)?.use { readBounded(it, -1L, 16L * 1024L * 1024L) }
            ?: error("Не удалось открыть файл")
        installFromBytesOrZip(context, raw, name)
    }

    fun downloadFromUrl(context: Context, rawUrl: String): Result<String> = runCatching {
        val clean = rawUrl.trim()
        require(clean.startsWith("http://") || clean.startsWith("https://")) { "Укажите http:// или https://" }
        val conn = (URL(clean).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 45000
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            val raw = conn.inputStream.use { readBounded(it, conn.contentLengthLong, 16L * 1024L * 1024L) }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CUSTOM_URL, clean).apply()
            val name = clean.substringAfterLast('/').substringBefore('?').ifBlank { "scph5501.bin" }
            installFromBytesOrZip(context, raw, name)
        } finally {
            conn.disconnect()
        }
    }

    fun clearAll(context: Context) {
        getSystemDir(context).listFiles()?.forEach {
            if (it.isFile && (it.name.endsWith(".bin", true) || it.name.endsWith(".rom", true))) it.delete()
        }
        setLastMessage(context, "PS1 BIOS удалён · включён HLE")
    }

    private fun File.canonicalPathSafe(): String =
        runCatching { canonicalPath }.getOrDefault(absolutePath)

    private fun readBounded(input: InputStream, total: Long, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var acc = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            acc += n
            if (acc > maxBytes) error("Файл слишком большой (>16 МБ)")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return uri.lastPathSegment
    }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
