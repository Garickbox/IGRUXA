package com.garickbox.igruxa2.catalog

import android.content.Context
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.rgpack.RgPackInstaller
import com.garickbox.igruxa2.rom.RetroRomRepository
import com.garickbox.igruxa2.rom.RomEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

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
    val savedFilePath: String? = null,
)

object GameCatalogClient {
    private const val REMOTE_JSON_URL =
        "https://raw.githubusercontent.com/Garickbox/IGRUXA/main/platforms/android/app/src/main/assets/games.json"

    fun fetchCatalog(context: Context): List<CatalogGame> {
        val raw = runCatching { httpGetText(REMOTE_JSON_URL) }.getOrNull()
            ?: runCatching { context.assets.open("games.json").bufferedReader().use { it.readText() } }.getOrNull()
            ?: return RgPackInstaller.loadSavedRemoteGames(context)
        val builtIn = parseCatalogJson(raw)
        val fromPacks = RgPackInstaller.loadSavedRemoteGames(context)
        val fromCustom = CatalogSourcesStore.getCustomUrls(context).flatMap { url ->
            runCatching { parseCatalogJson(httpGetText(url)) }.getOrDefault(emptyList())
        }
        return (fromPacks + fromCustom + builtIn).distinctBy { it.downloadUrl }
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
        val safeName = item.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "${item.system.id}.bin" }
        if (item.system == ConsoleSystem.PS2) {
            val (stageDir, inConfiguredRaw) = LibraryDownloadTarget.stagingFolder(context, ConsoleSystem.PS2, item.id)
            val archive = File(stageDir, safeName)
            downloadToFile(item.downloadUrl, archive, onProgress)
            val kind = ArchiveExtractor.detect(archive)
            val files: List<File>
            val boot: File
            if (kind != ArchiveExtractor.Kind.NONE) {
                files = ArchiveExtractor.extractAndMaybeDelete(archive, stageDir).getOrThrow()
                boot = ArchiveExtractor.pickBootFile(files)
            } else {
                files = listOf(archive)
                boot = archive
            }
            val saved = LibraryDownloadTarget.finalizePs2Files(context, files, boot, inConfiguredRaw)
            return@runCatching CatalogInstallResult(
                installedRom = null,
                savedFilePath = saved.directPath,
                installedMessage = "PS2 готова: ${boot.name} → ${saved.displayLocation}",
            )
        }
        val tmp = File(context.cacheDir, "cat_${System.currentTimeMillis()}_$safeName")
        try {
            downloadToFile(item.downloadUrl, tmp, onProgress)
            if (item.category == "bios") {
                val msg = Ps1BiosManager.installFromBytesOrZip(context, tmp.readBytes(), item.fileName)
                return@runCatching CatalogInstallResult(installedMessage = msg)
            }
            val repo = RetroRomRepository(context)
            val entry = repo.importFile(tmp, preferredTitle = item.title, hintSystem = item.system).getOrThrow()
            CatalogInstallResult(installedRom = entry, installedMessage = "Установлено: ${entry.title}")
        } finally {
            tmp.delete()
        }
    }

    fun downloadToFile(url: String, target: File, onProgress: (Int) -> Unit) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            val buf = ByteArray(65536)
            var got = 0L
            conn.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        got += n
                        out.write(buf, 0, n)
                        if (total > 0L) onProgress(((got * 100L) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 12000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
        }
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
