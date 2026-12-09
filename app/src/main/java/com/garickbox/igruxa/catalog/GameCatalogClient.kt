package com.garickbox.igruxa.catalog

import android.content.Context
import android.os.Build
import android.text.Html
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
    GITHUB_CATALOG("Каталог IGRUXA (284)"),
    GAMEROMS_PS1("GameROMs PS1 Live"),
    CUSTOM("Свой GitHub / URL")
}

data class CatalogGame(
    val id: String,
    val title: String,
    val system: ConsoleSystem,
    val category: String = "game",
    val genre: String,
    val sizeBytes: Long,
    val description: String,
    val fileName: String,
    val downloadUrl: String
) {
    fun sizeLabel(): String {
        if (sizeBytes <= 0L) return genre.ifBlank { "ROM" }
        val mb = sizeBytes / (1024.0 * 1024.0)
        return when {
            mb >= 1024.0 -> String.format("%.2f ГБ", mb / 1024.0)
            mb >= 1.0 -> String.format("%.1f МБ", mb)
            else -> "${(sizeBytes / 1024L).coerceAtLeast(1L)} КБ"
        }
    }
}

object GameCatalogClient {

    const val DEFAULT_CATALOG_URL =
        "https://raw.githubusercontent.com/Garickbox/IGRUXA/main/catalog/games.json"
    const val GAMEROMS_PS1_URL = "https://gameroms.ru/platforms/ps1"

    private val PS1_RELEASE_EXTS = setOf("chd", "pbp", "iso", "img", "cue", "m3u", "exe", "rom")
    private val PS2_RELEASE_EXTS = setOf("cso", "isz", "elf")

    suspend fun fetchCatalog(
        context: Context,
        source: CatalogSource,
        customSourceInput: String? = null
    ): Result<List<CatalogGame>> = withContext(Dispatchers.IO) {
        runCatching {
            when (source) {
                CatalogSource.GITHUB_CATALOG -> {
                    val localJson = context.assets.open("games.json").bufferedReader().use { it.readText() }
                    val localVer = runCatching { JSONObject(localJson).optInt("version", 1) }.getOrDefault(1)
                    val remote = runCatching { httpGetText(DEFAULT_CATALOG_URL) }.getOrNull()
                    val remoteVer = if (!remote.isNullOrBlank() && remote.trimStart().startsWith("{")) {
                        runCatching { JSONObject(remote).optInt("version", 0) }.getOrDefault(0)
                    } else {
                        0
                    }
                    val jsonText = if (remote != null && remoteVer >= localVer) remote else localJson
                    parseCatalogJson(jsonText)
                }

                CatalogSource.GAMEROMS_PS1 -> {
                    val live = runCatching { fetchGameRomsRuPs1(GAMEROMS_PS1_URL) }.getOrNull()
                    if (!live.isNullOrEmpty()) {
                        live
                    } else {
                        val fallbackJson = context.assets.open("games.json").bufferedReader().use { it.readText() }
                        parseCatalogJson(fallbackJson).filter { it.system == ConsoleSystem.PS1 }
                    }
                }

                CatalogSource.CUSTOM -> {
                    val trimmed = customSourceInput?.trim().orEmpty()
                    if (trimmed.isEmpty()) {
                        error("Укажи GitHub (owner/repo), gameroms.ru или ссылку на games.json")
                    }
                    loadCustomSource(trimmed)
                }
            }
        }
    }

    suspend fun downloadToFile(
        url: String,
        destFile: File,
        onProgress: ((percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            var currentUrl = url.trim()
            if (!currentUrl.startsWith("http://") && !currentUrl.startsWith("https://")) {
                error("Ссылка должна начинаться с http:// или https://")
            }
            var redirects = 0
            while (redirects < 6) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) IGRUXA/2.0")
                    setRequestProperty("Accept", "*/*")
                    if (currentUrl.contains("gameroms.ru", ignoreCase = true)) {
                        setRequestProperty("Referer", "https://gameroms.ru/")
                    }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val next = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (next.isNullOrBlank()) error("Пустой редирект ($code)")
                    currentUrl = URL(URL(currentUrl), next).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    error("HTTP $code при скачивании")
                }
                val contentType = (conn.contentType ?: "").lowercase()
                if ("text/html" in contentType || "application/xhtml" in contentType) {
                    conn.disconnect()
                    error("Сервер вернул HTML-страницу вместо файла игры")
                }

                val total = (conn.getHeaderField("Content-Length")?.toLongOrNull()
                    ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) conn.contentLengthLong else conn.contentLength.toLong())
                    .coerceAtLeast(0L)
                destFile.parentFile?.mkdirs()
                val buf = ByteArray(128 * 1024)
                var downloaded = 0L
                var lastReportAt = 0L
                var headerChecked = false
                try {
                    BufferedInputStream(conn.inputStream, 128 * 1024).use { input ->
                        BufferedOutputStream(FileOutputStream(destFile), 128 * 1024).use { output ->
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                if (!headerChecked && read > 0) {
                                    headerChecked = true
                                    val probe = String(buf, 0, minOf(read, 256), Charsets.UTF_8).trimStart().lowercase()
                                    if (probe.startsWith("<!doctype") || probe.startsWith("<html") || probe.startsWith("<error")) {
                                        error("Сервер вернул HTML-страницу вместо файла игры")
                                    }
                                }
                                output.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportAt >= 120L) {
                                    lastReportAt = now
                                    val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                                    onProgress?.invoke(pct, downloaded, total)
                                }
                            }
                            val finalPct = if (total > 0L) 100 else 0
                            onProgress?.invoke(finalPct, downloaded, total)
                        }
                    }
                } finally {
                    conn.disconnect()
                }
                if (!destFile.exists() || destFile.length() == 0L) {
                    error("Скачанный файл пуст")
                }
                if (total > 0L && downloaded < total) {
                    destFile.delete()
                    error("Загрузка прервалась: получено $downloaded из $total байт")
                }
                return@runCatching destFile
            }
            error("Слишком много перенаправлений")
        }
    }

    private fun loadCustomSource(rawSpec: String): List<CatalogGame> {
        val spec = rawSpec.trim().removeSuffix("/").let { s ->
            if (s.startsWith("https://github.com/")) {
                s.removePrefix("https://github.com/")
            } else {
                s
            }
        }
        if (spec.contains("gameroms.ru", ignoreCase = true)) {
            val url = if (spec.startsWith("http://") || spec.startsWith("https://")) spec else GAMEROMS_PS1_URL
            return fetchGameRomsRuPs1(url)
        }
        if (spec.startsWith("http://") || spec.startsWith("https://")) {
            val text = httpGetText(spec)
            return if (text.trimStart().startsWith("[")) {
                parseGitHubRepoContents(text, genreLabel = "GitHub")
            } else {
                parseCatalogJson(text)
            }
        }

        val parts = spec.trim('/').split('/')
        if (parts.size < 2) {
            error("Формат: owner/repo или https://.../games.json")
        }
        val owner = parts[0]
        val repo = parts[1]
        val subPath = if (parts.size > 2) parts.drop(2).joinToString("/") else ""
        val combined = mutableListOf<CatalogGame>()
        val seenUrls = mutableSetOf<String>()

        // 1. Check catalog/games.json if repo root was provided
        if (subPath.isEmpty()) {
            runCatching {
                val jsonUrl = "https://raw.githubusercontent.com/$owner/$repo/main/catalog/games.json"
                parseCatalogJson(httpGetText(jsonUrl)).forEach { g ->
                    if (seenUrls.add(g.downloadUrl)) combined += g
                }
            }
        }

        // 2. Check /contents/<subPath>
        runCatching {
            val apiUrl = "https://api.github.com/repos/$owner/$repo/contents/$subPath"
            parseGitHubRepoContents(httpGetText(apiUrl), genreLabel = "$owner/$repo").forEach { g ->
                if (seenUrls.add(g.downloadUrl)) combined += g
            }
        }

        // 3. Check GitHub Releases (e.g., PS1 CHD/ZIP/BIOS assets)
        if (subPath.isEmpty()) {
            runCatching {
                fetchGitHubReleases("$owner/$repo").forEach { g ->
                    if (seenUrls.add(g.downloadUrl)) combined += g
                }
            }
        }

        if (combined.isEmpty()) {
            error("В источнике $owner/$repo не найдено ROM-файлов или catalog/games.json")
        }
        return combined.sortedBy { it.title }
    }

    private fun parseCatalogJson(raw: String): List<CatalogGame> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("games") ?: return emptyList()
        val list = mutableListOf<CatalogGame>()
        val seenKeys = HashSet<String>(arr.length() * 2)
        val seenUrls = HashSet<String>(arr.length() * 2)
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val url = obj.optString("url", obj.optString("downloadUrl"))
            val title = obj.optString("title")
            if (url.isBlank() || title.isBlank()) continue
            val fileName = obj.optString("fileName", url.substringAfterLast('/').substringBefore('?'))
                .ifBlank { "game.bin" }
            val sysRaw = obj.optString("system", "").trim()
            val sys = when {
                sysRaw.isNotEmpty() -> ConsoleSystem.fromId(sysRaw)
                fileName.substringAfterLast('.', "").lowercase() in PS2_RELEASE_EXTS -> ConsoleSystem.PS2
                url.contains("GAMES-PS1", ignoreCase = true) ||
                    obj.optString("id").startsWith("gr_") ||
                    fileName.substringAfterLast('.', "").lowercase() in setOf("chd", "pbp", "cue", "iso", "img") -> ConsoleSystem.PS1
                else -> ConsoleSystem.fromExtension(fileName.substringAfterLast('.', "").lowercase()) ?: ConsoleSystem.NES
            }
            val sizeBytes = when {
                obj.has("sizeBytes") -> obj.optLong("sizeBytes", 0L)
                obj.has("sizeKb") -> obj.optLong("sizeKb", 0L) * 1024L
                else -> 0L
            }
            val normTitle = title.lowercase().replace(Regex("[^a-z0-9а-яё]+"), " ").trim()
            val dedupKey = "${sys.id}:$normTitle"
            if (!seenKeys.add(dedupKey) || !seenUrls.add(url)) continue
            list += CatalogGame(
                id = obj.optString("id", "${sys.id}_$i"),
                title = title,
                system = sys,
                category = obj.optString("category", "game"),
                genre = obj.optString("genre", sys.badge),
                sizeBytes = sizeBytes,
                description = obj.optString("description", fileName),
                fileName = fileName,
                downloadUrl = url
            )
        }
        return list
    }

    private fun fetchGitHubReleases(repo: String): List<CatalogGame> {
        val apiUrl = "https://api.github.com/repos/$repo/releases"
        val releases = JSONArray(httpGetText(apiUrl))
        val out = mutableListOf<CatalogGame>()
        for (i in 0 until releases.length()) {
            val rel = releases.getJSONObject(i)
            val tag = rel.optString("tag_name", "")
            val assets = rel.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val name = a.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) continue
                val ext = name.substringAfterLast('.', "").lowercase()
                val lower = name.lowercase()
                val isBios = "scph" in lower || "bios" in lower || "psxonpsp" in lower || ext == "rom"
                val size = a.optLong("size", 0L)
                val detectedSys = when {
                    isBios -> ConsoleSystem.PS1
                    ext in PS2_RELEASE_EXTS -> ConsoleSystem.PS2
                    (ext == "iso" || ext == "chd") && size > 760L * 1024L * 1024L -> ConsoleSystem.PS2
                    ext in PS1_RELEASE_EXTS -> ConsoleSystem.PS1
                    ext == "zip" && size > 12L * 1024L * 1024L -> ConsoleSystem.PS1
                    else -> ConsoleSystem.fromExtension(ext, size) ?: continue
                }
                val url = a.optString("browser_download_url")
                if (url.isBlank()) continue
                out += CatalogGame(
                    id = "gh_${tag}_$name".replace(Regex("[^a-zA-Z0-9_]"), "_"),
                    title = name.substringBeforeLast('.').replace('_', ' '),
                    system = detectedSys,
                    category = if (isBios) "bios" else "game",
                    genre = if (isBios) "PS1 BIOS" else "Release ${tag.ifBlank { ext.uppercase() }}",
                    sizeBytes = size,
                    description = if (isBios) "Автоустановка BIOS в system/" else "${detectedSys.displayName} ($ext) · GitHub Release",
                    fileName = name,
                    downloadUrl = url
                )
            }
        }
        return out
    }

    private fun fetchGameRomsRuPs1(listUrl: String): List<CatalogGame> {
        val listHtml = httpGetText(listUrl, accept = "text/html")
        val cardRegex = Regex(
            "<a\\s+class=\"gr-gcard\"\\s+href=\"([^\"]+)\"[^>]*>(.*?)</a>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val titleRegex = Regex("<h2>(.*?)</h2>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val metaRegex = Regex("<span\\s+class=\"gr-gmeta\">(.*?)</span>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val dlAnchorRegex = Regex(
            "<a[^>]+class=\"gr-dl\\s+gr-dl-file\"[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val ejsRegex = Regex("EJS_gameUrl\\s*=\\s*'([^']+)'")
        val mbRegex = Regex("([0-9]+)\\s*МБ", RegexOption.IGNORE_CASE)

        val out = mutableListOf<CatalogGame>()
        val seenUrls = mutableSetOf<String>()
        for (m in cardRegex.findAll(listHtml)) {
            val relHref = m.groupValues[1].trim()
            val body = m.groupValues[2]
            val titleRaw = titleRegex.find(body)?.groupValues?.getOrNull(1) ?: relHref
            val title = decodeHtml(titleRaw).replace(Regex("\\s+"), " ").trim()
            val meta = decodeHtml(metaRegex.find(body)?.groupValues?.getOrNull(1) ?: "PS1")
                .replace(Regex("\\s+"), " ").trim()
            val gamePageUrl = if (relHref.startsWith("http")) relHref else "https://gameroms.ru$relHref"
            val pageHtml = runCatching { httpGetText(gamePageUrl, accept = "text/html") }.getOrNull() ?: continue
            val dlMatch = dlAnchorRegex.find(pageHtml)
            val rawFileHref = dlMatch?.groupValues?.getOrNull(1)
                ?: ejsRegex.find(pageHtml)?.groupValues?.getOrNull(1)
                ?: continue
            val dlText = decodeHtml(dlMatch?.groupValues?.getOrNull(2).orEmpty())
            val sizeMb = mbRegex.find(dlText)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val resolvedUrl = (if (rawFileHref.startsWith("http")) rawFileHref else "https://gameroms.ru$rawFileHref")
                .replace("(", "%28")
                .replace(")", "%29")
            if (!seenUrls.add(resolvedUrl)) continue
            val fileName = resolvedUrl.substringAfterLast('/').substringBefore('?')
                .replace("%28", "(")
                .replace("%29", ")")
            val slug = relHref.trim('/').substringAfterLast('/').replace('-', '_')
            out += CatalogGame(
                id = "gr_$slug",
                title = title,
                system = ConsoleSystem.PS1,
                category = "game",
                genre = meta.ifBlank { "PS1" },
                sizeBytes = sizeMb * 1024L * 1024L,
                description = "GameROMs.ru · PS1 RUS ($fileName)",
                fileName = fileName.ifBlank { "game.zip" },
                downloadUrl = resolvedUrl
            )
        }
        return out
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
            val sizeBytes = obj.optLong("size", 0L)
            val detectedSystem = ConsoleSystem.fromExtension(ext, sizeBytes) ?: continue
            val prettyTitle = name.substringBeforeLast('.')
                .replace('-', ' ')
                .replace('_', ' ')
                .replaceFirstChar { it.uppercase() }

            list += CatalogGame(
                id = "gh_${detectedSystem.id}_${name.lowercase()}",
                title = prettyTitle,
                system = detectedSystem,
                category = "game",
                genre = genreLabel,
                sizeBytes = sizeBytes.coerceAtLeast(1024L),
                description = "$name · прямое скачивание с GitHub",
                fileName = name,
                downloadUrl = downloadUrl
            )
        }
        return list.sortedBy { it.title }
    }

    private fun decodeHtml(raw: String): String {
        val noTags = raw.replace(Regex("<[^>]+>"), " ")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(noTags, Html.FROM_HTML_MODE_LEGACY).toString()
        } else {
            @Suppress("DEPRECATION")
            Html.fromHtml(noTags).toString()
        }
    }

    private fun httpGetText(url: String, accept: String = "application/json"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) IGRUXA/2.0")
            setRequestProperty("Accept", accept)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
