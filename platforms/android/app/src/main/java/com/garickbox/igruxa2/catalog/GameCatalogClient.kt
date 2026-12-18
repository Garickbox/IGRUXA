package com.garickbox.igruxa2.catalog

import android.content.Context
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class CatalogGame(
    val id: String,
    val title: String,
    val system: ConsoleSystem,
    val category: String,
    val genre: String,
    val sizeBytes: Long,
    val description: String,
    val fileName: String,
    val downloadUrl: String,
)

data class CatalogInstallResult(
    val installedRom: RomEntry? = null,
    val installedMessage: String,
)

object GameCatalogClient {
    private const val REMOTE_JSON_URL =
        "https://raw.githubusercontent.com/Garickbox/IGRUXA/main/igruxa2/platforms/android/app/src/main/assets/games.json"

    fun fetchCatalog(context: Context): List<CatalogGame> {
        val raw = runCatching { httpGetText(REMOTE_JSON_URL) }.getOrNull()
            ?: runCatching { context.assets.open("games.json").bufferedReader().use { it.readText() } }.getOrNull()
            ?: return emptyList()
        return parseCatalogJson(raw)
    }

    private fun parseCatalogJson(raw: String): List<CatalogGame> {
        val arr = JSONObject(raw).optJSONArray("games") ?: JSONArray()
        val out = mutableListOf<CatalogGame>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val url = obj.optString("url").trim()
            if (url.isBlank() || !seen.add(url)) continue
            val sys = ConsoleSystem.fromId(obj.optString("system"))
            val fileName = obj.optString("fileName").ifBlank { url.substringAfterLast('/').ifBlank { "${sys.id}.bin" } }
            out += CatalogGame(
                id = obj.optString("id", "${sys.id}_$i"),
                title = obj.optString("title", fileName),
                system = sys,
                category = obj.optString("category", "game"),
                genre = obj.optString("genre", sys.badge),
                sizeBytes = obj.optLong("sizeBytes", 0L),
                description = obj.optString("description", fileName),
                fileName = fileName,
                downloadUrl = url,
            )
        }
        return out
    }

    fun downloadAndInstall(
        context: Context,
        item: CatalogGame,
        onProgress: (Int) -> Unit,
    ): Result<CatalogInstallResult> = runCatching {
        val bytes = downloadBytes(item.downloadUrl, onProgress)
        if (item.category == "bios") {
            return@runCatching CatalogInstallResult(installedMessage = Ps1BiosManager.installFromBytesOrZip(context, bytes, item.fileName))
        }
        val repo = RetroRomRepository(context)
        val payloads = extractIfZip(item.fileName, bytes, item.system)
        val first = repo.importPayloads(payloads, preferredTitle = item.title, hintSystem = item.system).firstOrNull()
            ?: error("Не удалось сохранить образ ${item.title}")
        CatalogInstallResult(installedRom = first, installedMessage = "Установлено: ${first.title}")
    }

    private fun extractIfZip(originalName: String, bytes: ByteArray, system: ConsoleSystem): List<Pair<String, ByteArray>> {
        val isZip = originalName.lowercase().endsWith(".zip") ||
            (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        if (!isZip) return listOf(originalName to bytes)
        val list = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(bytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val name = File(entry.name).name
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext in system.extensions || ext in setOf("cue", "bin", "chd", "nes", "md", "gen", "pbp", "iso", "sfc", "gba")) {
                        list += name to zis.readBytes()
                    }
                }
                zis.closeEntry()
            }
        }
        return if (list.isNotEmpty()) list else listOf(originalName to bytes)
    }

    private fun downloadBytes(url: String, onProgress: (Int) -> Unit): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 45000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            var got = 0L
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    got += n; out.write(buf, 0, n)
                    if (total > 0L) onProgress(((got * 100L) / total).toInt().coerceIn(0, 100))
                }
            }
            return out.toByteArray()
        } finally { conn.disconnect() }
    }

    private fun httpGetText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 12000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }
}
