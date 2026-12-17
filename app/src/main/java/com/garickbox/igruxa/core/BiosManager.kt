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


data class BiosValidation(
    val canonicalName: String,
    val regionLabel: String,
    val md5: String,
    val sizeBytes: Long
)

data class AnyBiosInstallResult(
    val message: String,
    val system: ConsoleSystem = ConsoleSystem.PS1
)

object BiosManager {
    private const val PREFS = "igruxa_ps1_bios_prefs"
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


    private fun setCustomBiosUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CUSTOM_BIOS_URL, url).apply()
    }

    private fun setLastMessage(context: Context, msg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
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

    private fun looksLikePs1Bios(bytes: ByteArray): Boolean {
        if (bytes.size < 0x200) return false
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

    fun tryInstallAnyBiosBytes(context: Context, bytes: ByteArray, fileNameHint: String): AnyBiosInstallResult? {
        inspectBiosBytes(bytes, fileNameHint)?.let { v ->
            installBiosBytes(context, bytes, fileNameHint).getOrThrow()
            return AnyBiosInstallResult("Установлен PS1 BIOS: ${v.canonicalName} (${v.regionLabel})", ConsoleSystem.PS1)
        }
        return null
    }

    fun importAnyFromUri(context: Context, uri: Uri, preferredSystem: ConsoleSystem? = null): Result<AnyBiosInstallResult> {
        val displayName = resolveDisplayName(context, uri) ?: "bios.bin"
        return runCatching {
            val maxBytes = 16L * 1024L * 1024L
            val raw = context.contentResolver.openInputStream(uri)?.use { readBounded(it, -1L, maxBytes) {} }
                ?: error("Не удалось прочитать файл BIOS")
            installAnyFromBytesOrZip(context, raw, displayName, preferredSystem)
        }
    }

    fun installAnyFromBytesOrZip(
        context: Context,
        raw: ByteArray,
        nameHint: String,
        @Suppress("UNUSED_PARAMETER") preferredSystem: ConsoleSystem? = null
    ): AnyBiosInstallResult {
        val lower = nameHint.lowercase()
        val isZip = lower.endsWith(".zip") || (raw.size > 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte())
        if (isZip) {
            val msg = installFromBytesOrZip(context, raw, nameHint)
            return AnyBiosInstallResult(msg, ConsoleSystem.PS1)
        }
        return tryInstallAnyBiosBytes(context, raw, nameHint)
            ?: error("Файл $nameHint не похож на BIOS PS1 (.bin 512 КБ или 4 МБ psxonpsp660.bin)")
    }

    fun importFromUri(context: Context, uri: Uri): Result<String> {
        val displayName = resolveDisplayName(context, uri) ?: "bios.bin"
        return runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Не удалось прочитать файл BIOS")
            installFromBytesOrZip(context, raw, displayName)
        }
    }

    fun installFromFile(context: Context, file: File): Result<String> {
        return runCatching {
            installFromBytesOrZip(context, file.readBytes(), file.name)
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

    fun clearCustomBios(context: Context) {
        getSystemDir(context).listFiles()?.forEach {
            if (it.isFile && (it.name.lowercase().endsWith(".bin") || it.name.lowercase().endsWith(".rom"))) {
                it.delete()
            }
        }
        setLastMessage(context, "Внешний BIOS очищен · работает встроенный HLE")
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
