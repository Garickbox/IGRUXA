package com.garickbox.igruxa.catalog

import android.content.Context
import com.garickbox.igruxa.core.ConsoleSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class CatalogSource(val label: String) {
    GITHUB_CATALOG("Каталог GitHub (174)"),
    CUSTOM("Свой GitHub")
}

data class CatalogGame(
    val id: String,
    val title: String,
    val system: ConsoleSystem,
    val genre: String,
    val sizeKb: Int,
    val description: String,
    val fileName: String,
    val downloadUrl: String
)

object GameCatalogClient {

    const val DEFAULT_CATALOG_URL =
        "https://raw.githubusercontent.com/Garickbox/IGRUXA/main/catalog/games.json"

    suspend fun fetchCatalog(
        context: Context,
        source: CatalogSource,
        customSourceInput: String? = null
    ): Result<List<CatalogGame>> = withContext(Dispatchers.IO) {
        runCatching {
            when (source) {
                CatalogSource.GITHUB_CATALOG -> {
                    val remote = runCatching { httpGetText(DEFAULT_CATALOG_URL) }.getOrNull()
                    val jsonText = if (!remote.isNullOrBlank() && remote.trimStart().startsWith("{")) {
                        remote
                    } else {
                        context.assets.open("games.json").bufferedReader().use { it.readText() }
                    }
                    parseCatalogJson(jsonText)
                }

                CatalogSource.CUSTOM -> {
                    val trimmed = customSourceInput?.trim().orEmpty()
                    if (trimmed.isEmpty()) {
                        error("Укажи GitHub-репозиторий (owner/repo) или прямую ссылку на games.json")
                    }
                    loadCustomSource(trimmed)
                }
            }
        }
    }

    suspend fun downloadToFile(
        url: String,
        destFile: File,
        onProgress: ((percent: Int) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            var currentUrl = url
            var redirects = 0
            while (redirects < 6) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) IGRUXA/1.9")
                    setRequestProperty("Accept", "*/*")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val next = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (next.isNullOrBlank()) error("Пустой редирект ($code)")
                    currentUrl = next
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    error("HTTP $code при скачивании ROM")
                }

                val total = (conn.getHeaderField("Content-Length")?.toLongOrNull() ?: conn.contentLength.toLong())
                    .coerceAtLeast(0L)
                destFile.parentFile?.mkdirs()
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                var lastPct = -1
                try {
                    BufferedInputStream(conn.inputStream).use { input ->
                        BufferedOutputStream(FileOutputStream(destFile), 32 * 1024).use { output ->
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0L) {
                                    val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress?.invoke(pct)
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
                if (!destFile.exists() || destFile.length() == 0L) {
                    error("Скачанный файл пуст")
                }
                return@runCatching destFile
            }
            error("Слишком много перенаправлений")
        }
    }

    private fun loadCustomSource(spec: String): List<CatalogGame> {
        if (spec.startsWith("http://") || spec.startsWith("https://")) {
            val text = httpGetText(spec)
            return if (text.trimStart().startsWith("[")) {
                parseGitHubRepoContents(text, genreLabel = "GitHub")
            } else {
                parseCatalogJson(text)
            }
        }
        val clean = spec.trim('/')
        val parts = clean.split('/')
        if (parts.size < 2) {
            error("Формат: owner/repo или https://.../games.json")
        }
        val owner = parts[0]
        val repo = parts[1]
        val subPath = if (parts.size > 2) parts.drop(2).joinToString("/") else ""
        val apiUrl = "https://api.github.com/repos/$owner/$repo/contents/$subPath"
        val text = httpGetText(apiUrl)
        return parseGitHubRepoContents(text, genreLabel = "$owner/$repo")
    }

    private fun parseCatalogJson(raw: String): List<CatalogGame> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("games") ?: return emptyList()
        val list = mutableListOf<CatalogGame>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val fileName = obj.getString("fileName")
            val url = obj.getString("url")
            val sys = ConsoleSystem.fromId(obj.optString("system"))
            list += CatalogGame(
                id = obj.optString("id", "${sys.id}_$i"),
                title = obj.getString("title"),
                system = sys,
                genre = obj.optString("genre", sys.badge),
                sizeKb = obj.optInt("sizeKb", 0),
                description = obj.optString("description", fileName),
                fileName = fileName,
                downloadUrl = url
            )
        }
        return list
    }

    private fun parseGitHubRepoContents(
        rawArray: String,
        genreLabel: String
    ): List<CatalogGame> {
        val arr = JSONArray(rawArray)
        val list = mutableListOf<CatalogGame>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            if (obj.optString("type") != "file") continue
            val name = obj.optString("name")
            val downloadUrl = obj.optString("download_url")
            if (downloadUrl.isBlank() || downloadUrl == "null") continue

            val ext = name.substringAfterLast('.', "").lowercase()
            val detectedSystem = ConsoleSystem.fromExtension(ext) ?: continue
            val sizeBytes = obj.optInt("size", 0)
            val prettyTitle = name.substringBeforeLast('.')
                .replace('-', ' ')
                .replace('_', ' ')
                .replaceFirstChar { it.uppercase() }

            list += CatalogGame(
                id = "gh_${detectedSystem.id}_${name.lowercase()}",
                title = prettyTitle,
                system = detectedSystem,
                genre = genreLabel,
                sizeKb = (sizeBytes / 1024).coerceAtLeast(1),
                description = "$name · прямое скачивание с GitHub",
                fileName = name,
                downloadUrl = downloadUrl
            )
        }
        return list.sortedBy { it.title }
    }

    private fun httpGetText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 9000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) IGRUXA/1.9")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code от GitHub")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
