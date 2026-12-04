package com.garickbox.igruxa.catalog

import com.garickbox.igruxa.core.ConsoleSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class CatalogSource(val label: String) {
    FEATURED("Избранное"),
    NES_FULL("Все NES (80+)"),
    SEGA_FULL("Все Sega (60+)"),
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

    const val DEFAULT_FEATURED_URL =
        "https://raw.githubusercontent.com/Garickbox/IGRUXA/main/catalog/games.json"
    private const val RETROBREWS_NES_API =
        "https://api.github.com/repos/retrobrews/nes-games/contents/"
    private const val RETROBREWS_MD_API =
        "https://api.github.com/repos/retrobrews/md-games/contents/"

    suspend fun fetchCatalog(
        source: CatalogSource,
        customSourceInput: String? = null
    ): Result<List<CatalogGame>> = withContext(Dispatchers.IO) {
        runCatching {
            when (source) {
                CatalogSource.FEATURED -> {
                    val remote = runCatching { httpGetText(DEFAULT_FEATURED_URL) }.getOrNull()
                    val jsonText = if (!remote.isNullOrBlank() && remote.trimStart().startsWith("{")) {
                        remote
                    } else {
                        BUILTIN_FEATURED_JSON
                    }
                    parseCatalogJson(jsonText)
                }

                CatalogSource.NES_FULL -> {
                    parseGitHubRepoContents(
                        httpGetText(RETROBREWS_NES_API),
                        defaultSystem = ConsoleSystem.NES,
                        genreLabel = "Retrobrews NES"
                    )
                }

                CatalogSource.SEGA_FULL -> {
                    parseGitHubRepoContents(
                        httpGetText(RETROBREWS_MD_API),
                        defaultSystem = ConsoleSystem.SEGA_MD,
                        genreLabel = "Retrobrews Sega MD"
                    )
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

    suspend fun downloadRom(
        url: String,
        onProgress: ((percent: Int) -> Unit)? = null
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            var currentUrl = url
            var redirects = 0
            while (redirects < 5) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 20000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "IGRUXA-Android/1.0")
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

                val total = (conn.getHeaderField("Content-Length")?.toLongOrNull() ?: conn.contentLength.toLong()).coerceAtLeast(0L)
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                BufferedInputStream(conn.inputStream).use { input ->
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            onProgress?.invoke(((downloaded * 100L) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
                conn.disconnect()
                val bytes = out.toByteArray()
                if (bytes.isEmpty()) error("Скачанный файл пуст")
                return@runCatching bytes
            }
            error("Слишком много перенаправлений")
        }
    }

    private fun loadCustomSource(spec: String): List<CatalogGame> {
        if (spec.startsWith("http://") || spec.startsWith("https://")) {
            val text = httpGetText(spec)
            return if (text.trimStart().startsWith("[")) {
                parseGitHubRepoContents(text, defaultSystem = null, genreLabel = "GitHub Repo")
            } else {
                parseCatalogJson(text)
            }
        }
        // Accept "owner/repo" or "owner/repo/subdir"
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
        return parseGitHubRepoContents(text, defaultSystem = null, genreLabel = "$owner/$repo")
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
        defaultSystem: ConsoleSystem?,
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
            val detectedSystem = when {
                ext == "zip" && defaultSystem != null -> defaultSystem
                else -> ConsoleSystem.fromExtension(ext) ?: continue
            }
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
            readTimeout = 12000
            setRequestProperty("User-Agent", "IGRUXA-Android/1.0")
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

    private const val BUILTIN_FEATURED_JSON = """
{
  "games": [
    {
      "id": "nes_nova_squirrel",
      "title": "Nova the Squirrel",
      "system": "nes",
      "genre": "Платформер",
      "sizeKb": 512,
      "description": "Полноценный 8-битный платформер в духе Kirby и Super Mario World со способностями копирования.",
      "fileName": "nova.nes",
      "url": "https://github.com/NovaSquirrel/NovaTheSquirrel/releases/download/v1.0.6a/nova.nes"
    },
    {
      "id": "nes_31in1",
      "title": "31-in-1 Real Game Multicart",
      "system": "nes",
      "genre": "Сборник (31 игра)",
      "sizeKb": 384,
      "description": "Настоящий многоигровой картридж с 31 аркадой и мини-играми для NES/Dendy.",
      "fileName": "31in1realgame-multicart.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/31in1realgame-multicart.nes"
    },
    {
      "id": "nes_driar",
      "title": "Driar",
      "system": "nes",
      "genre": "Аркада / Платформер",
      "sizeKb": 128,
      "description": "Красочный платформер про сбор монет с классической чиптюн-музыкой.",
      "fileName": "driar.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/driar.nes"
    },
    {
      "id": "nes_indivisible",
      "title": "Indivisible (NES Edition)",
      "system": "nes",
      "genre": "Экшен / RPG",
      "sizeKb": 256,
      "description": "8-битный платформер-экшен по мотивам RPG Indivisible.",
      "fileName": "indivisibleonnes.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/indivisibleonnes.nes"
    },
    {
      "id": "nes_assimilate",
      "title": "Assimilate",
      "system": "nes",
      "genre": "Аркада / Sci-Fi",
      "sizeKb": 256,
      "description": "Управляй летающей тарелкой, уклоняясь от полиции и ракет.",
      "fileName": "assimilate.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/assimilate.nes"
    },
    {
      "id": "nes_cheril",
      "title": "Cheril the Goddess",
      "system": "nes",
      "genre": "Приключение",
      "sizeKb": 64,
      "description": "Пиксельный экшен-платформер от студии Mojon Twins.",
      "fileName": "cheril-the-goddess.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/cheril-the-goddess.nes"
    },
    {
      "id": "nes_falling",
      "title": "Falling NES",
      "system": "nes",
      "genre": "Аркада",
      "sizeKb": 40,
      "description": "Динамичная аркада на реакцию: падай сквозь платформы и собирай бонусы.",
      "fileName": "falling.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/falling.nes"
    },
    {
      "id": "nes_flappybird",
      "title": "Flappy Bird (NES)",
      "system": "nes",
      "genre": "Аркада",
      "sizeKb": 24,
      "description": "8-битный порт Flappy Bird с музыкой на звуковом чипе Денди.",
      "fileName": "flappybird.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/flappybird.nes"
    },
    {
      "id": "md_cavestory",
      "title": "Cave Story (Sega Mega Drive)",
      "system": "md",
      "genre": "Метроидвания / Экшен",
      "sizeKb": 3904,
      "description": "Культовая метроидвания Cave Story, портированная на 16-битную Sega Mega Drive.",
      "fileName": "cavestory.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/cavestory.bin"
    },
    {
      "id": "md_fixitfelix",
      "title": "Fix-It Felix Jr. (Sega)",
      "system": "md",
      "genre": "Аркада",
      "sizeKb": 588,
      "description": "Аркадный хит из Ральфа с отличной 16-битной графикой и музыкой.",
      "fileName": "fixitfelixjr.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/fixitfelixjr.bin"
    },
    {
      "id": "md_alexvsbus",
      "title": "Alex vs Bus: The Race",
      "system": "md",
      "genre": "Раннер / Экшен",
      "sizeKb": 320,
      "description": "Скоростная гонка по городу против автобуса на Sega Mega Drive.",
      "fileName": "alexvsbus-md-pre3.zip",
      "url": "https://github.com/M374LX/alexvsbus-md/releases/download/pre3/alexvsbus-md-pre3.zip"
    },
    {
      "id": "md_ikplus",
      "title": "IK+ Deluxe (Sega)",
      "system": "md",
      "genre": "Файтинг (6 кнопок)",
      "sizeKb": 1664,
      "description": "Турнир карате International Karate+ для 16-битной Mega Drive.",
      "fileName": "ikplusdeluxe.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/ikplusdeluxe.bin"
    },
    {
      "id": "md_bareknuckle",
      "title": "Bare Knuckle Princess",
      "system": "md",
      "genre": "Beat 'em up",
      "sizeKb": 384,
      "description": "Уличный битемап в духе Streets of Rage с комбо-ударами.",
      "fileName": "bareknuckleprincesss.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/bareknuckleprincesss.bin"
    },
    {
      "id": "md_downforce",
      "title": "Downforce (Sega)",
      "system": "md",
      "genre": "Гонки",
      "sizeKb": 896,
      "description": "Быстрые 16-битные аркадные гонки с плавным скроллингом.",
      "fileName": "downforce.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/downforce.bin"
    },
    {
      "id": "md_goplanes",
      "title": "GoPlanes",
      "system": "md",
      "genre": "Шутер / Самолёты",
      "sizeKb": 512,
      "description": "Горизонтальный 16-битный скролл-шутер с боссами.",
      "fileName": "goplanes.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/goplanes.bin"
    },
    {
      "id": "md_dragonscastle",
      "title": "Dragon's Castle",
      "system": "md",
      "genre": "Экшен / Платформер",
      "sizeKb": 172,
      "description": "Готический экшен-платформер в духе Castlevania для Sega.",
      "fileName": "dragonscastle.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/dragonscastle.bin"
    }
  ]
}
"""
}
