package com.garickbox.igruxa.catalog

import com.garickbox.igruxa.core.ConsoleSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class CatalogSource(val label: String) {
    FEATURED("Хиты и сборники"),
    NES_FULL("Все 8-Bit"),
    SEGA_FULL("Все 16-Bit"),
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
    val downloadUrl: String,
    val fallbackUrl: String? = null
) {
    val isPack: Boolean
        get() = fileName.endsWith(".zip", ignoreCase = true)
}

object GameCatalogClient {

    const val DEFAULT_FEATURED_URL =
        "https://raw.githubusercontent.com/Garickbox/IGRUXA/main/catalog/games.json"
    private const val GITHUB_PACK_INDEX_URL =
        "https://github.com/Garickbox/IGRUXA/releases/download/catalog-packs/pack_games.json"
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
                    val packItems = runCatching {
                        parseCatalogJson(httpGetText(GITHUB_PACK_INDEX_URL))
                            .filter { it.system == ConsoleSystem.NES }
                    }.getOrDefault(emptyList())
                    val retroItems = runCatching {
                        parseGitHubRepoContents(
                            httpGetText(RETROBREWS_NES_API),
                            defaultSystem = ConsoleSystem.NES,
                            genreLabel = "8-Bit Архив"
                        )
                    }.getOrDefault(emptyList())
                    if (packItems.isEmpty() && retroItems.isEmpty()) {
                        error("Не удалось загрузить 8-Bit каталог")
                    }
                    (packItems + retroItems).distinctBy { it.fileName.lowercase() }
                }

                CatalogSource.SEGA_FULL -> {
                    val packItems = runCatching {
                        parseCatalogJson(httpGetText(GITHUB_PACK_INDEX_URL))
                            .filter { it.system == ConsoleSystem.SEGA_MD }
                    }.getOrDefault(emptyList())
                    val retroItems = runCatching {
                        parseGitHubRepoContents(
                            httpGetText(RETROBREWS_MD_API),
                            defaultSystem = ConsoleSystem.SEGA_MD,
                            genreLabel = "16-Bit Архив"
                        )
                    }.getOrDefault(emptyList())
                    if (packItems.isEmpty() && retroItems.isEmpty()) {
                        error("Не удалось загрузить 16-Bit каталог")
                    }
                    (packItems + retroItems).distinctBy { it.fileName.lowercase() }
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
        primaryUrl: String,
        fallbackUrl: String? = null,
        destFile: File,
        onProgress: ((percent: Int) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val urls = listOfNotNull(primaryUrl, fallbackUrl?.takeIf { it.isNotBlank() && it != primaryUrl })
        var lastError: Throwable? = null
        for (url in urls) {
            val res = runCatching {
                downloadSingleUrlToFile(url, destFile, onProgress)
                destFile
            }
            if (res.isSuccess) return@withContext res
            lastError = res.exceptionOrNull()
        }
        Result.failure(lastError ?: IllegalStateException("Не удалось скачать файл"))
    }

    private fun downloadSingleUrlToFile(
        url: String,
        destFile: File,
        onProgress: ((percent: Int) -> Unit)?
    ) {
        var currentUrl = url
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 45000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) IGRUXA/1.8")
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
            val buf = ByteArray(32 * 1024)
            var downloaded = 0L
            var lastPct = -1
            try {
                BufferedInputStream(conn.inputStream).use { input ->
                    BufferedOutputStream(FileOutputStream(destFile), 64 * 1024).use { output ->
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
            return
        }
        error("Слишком много перенаправлений")
    }

    suspend fun downloadRom(
        url: String,
        onProgress: ((percent: Int) -> Unit)? = null
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            var currentUrl = url
            var redirects = 0
            while (redirects < 6) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 20000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) IGRUXA/1.8")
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
                parseGitHubRepoContents(text, defaultSystem = null, genreLabel = "GitHub")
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
            val fallback = obj.optString("fallbackUrl", "").takeIf { it.isNotBlank() }
            val sys = ConsoleSystem.fromId(obj.optString("system"))
            list += CatalogGame(
                id = obj.optString("id", "${sys.id}_$i"),
                title = obj.getString("title"),
                system = sys,
                genre = obj.optString("genre", sys.badge),
                sizeKb = obj.optInt("sizeKb", 0),
                description = obj.optString("description", fileName),
                fileName = fileName,
                downloadUrl = url,
                fallbackUrl = fallback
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
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) IGRUXA/1.8")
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
      "id": "pack_dendy_71",
      "title": "Сборник Денди: 69 хитов (NES)",
      "system": "nes",
      "genre": "Сборник · 69 игр (ZIP)",
      "sizeKb": 8832,
      "description": "Полная коллекция классики 8-Bit: Battle City, Tank 1990, Contra, Battletoads, Chip & Dale 1-2, Mario 1-3, TMNT, Mega Man 1-6.",
      "fileName": "Dendy_Games_71.zip",
      "url": "https://gameroms.ru/images/GAMES-Sborniki/Dendy_Games_71.zip",
      "fallbackUrl": "https://github.com/Garickbox/IGRUXA/releases/download/catalog-packs/Dendy_Games_71.zip"
    },
    {
      "id": "pack_sega_107",
      "title": "Сборник Sega Mega Drive: 105 хитов",
      "system": "md",
      "genre": "Сборник · 105 игр (ZIP)",
      "sizeKb": 101325,
      "description": "Полная коллекция 16-Bit: Mortal Kombat 1-3 / II Unlimited, Streets of Rage 1-3, Comix Zone, Dune RUS, Aladdin, Sonic 1-3, Earthworm Jim.",
      "fileName": "Sega_Games_107.zip",
      "url": "https://gameroms.ru/images/GAMES-Sborniki/Sega_Games_107.zip",
      "fallbackUrl": "https://github.com/Garickbox/IGRUXA/releases/download/catalog-packs/Sega_Games_107.zip"
    },
    {
      "id": "md_ultimate_tetris",
      "title": "Ultimate Tetris (Sega)",
      "system": "md",
      "genre": "Головоломка / Классика",
      "sizeKb": 256,
      "description": "Классический Тетрис на 16-битной Sega: 1 игрок, против CPU и режим на двоих.",
      "fileName": "ultimatetetris.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/ultimatetetris.bin"
    },
    {
      "id": "nes_31in1",
      "title": "Сборник 31-в-1 (Денди)",
      "system": "nes",
      "genre": "Многоигровка (31 игра)",
      "sizeKb": 384,
      "description": "Настоящий многоигровой картридж в духе 90-х: 31 аркада и мини-игры для NES/Dendy.",
      "fileName": "31in1realgame-multicart.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/31in1realgame-multicart.nes"
    },
    {
      "id": "md_rick_dangerous",
      "title": "Rick Dangerous (Sega)",
      "system": "md",
      "genre": "Приключение / Классика 80-х",
      "sizeKb": 512,
      "description": "Культовый приключенческий платформер про пирамиды, динамит и ловушки в духе Индианы Джонса.",
      "fileName": "rickdangerous.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/rickdangerous.bin"
    },
    {
      "id": "md_rick_dangerous_2",
      "title": "Rick Dangerous II (Sega)",
      "system": "md",
      "genre": "Приключение / Классика",
      "sizeKb": 640,
      "description": "Продолжение легендарного квеста-платформера с лазерным пистолетом и новыми уровнями.",
      "fileName": "rickdangerous2.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/rickdangerous2.bin"
    },
    {
      "id": "md_barbarian",
      "title": "Barbarian (Sega)",
      "system": "md",
      "genre": "Экшен / Фэнтези",
      "sizeKb": 512,
      "description": "Легендарная классика 80-х про варвара с мечом и луком для Sega Mega Drive.",
      "fileName": "barbarian.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/barbarian.bin"
    },
    {
      "id": "md_cavestory",
      "title": "Cave Story (Sega Mega Drive)",
      "system": "md",
      "genre": "Метроидвания / Экшен",
      "sizeKb": 3904,
      "description": "Знаменитая метроидвания с прокачкой оружия, портированная на железо 16-битной Sega.",
      "fileName": "cavestory.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/cavestory.bin"
    },
    {
      "id": "md_ikplus",
      "title": "IK+ Deluxe: Карате (Sega)",
      "system": "md",
      "genre": "Файтинг (6 кнопок)",
      "sizeKb": 1664,
      "description": "Классический турнир карате International Karate+ с подсечками и ударами в прыжке.",
      "fileName": "ikplusdeluxe.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/ikplusdeluxe.bin"
    },
    {
      "id": "md_bareknuckle",
      "title": "Bare Knuckle Princess (Sega)",
      "system": "md",
      "genre": "Beat 'em up",
      "sizeKb": 384,
      "description": "Уличный битемап в духе Streets of Rage с сериями ударов и бросками.",
      "fileName": "bareknuckleprincesss.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/bareknuckleprincesss.bin"
    },
    {
      "id": "md_fixitfelix",
      "title": "Fix-It Felix Jr. (Ральф)",
      "system": "md",
      "genre": "Аркада / Автоматы",
      "sizeKb": 588,
      "description": "Тот самый аркадный хит про громилу Ральфа и ремонтника Феликса.",
      "fileName": "fixitfelixjr.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/fixitfelixjr.bin"
    },
    {
      "id": "nes_invaders",
      "title": "Space Invaders (Денди)",
      "system": "nes",
      "genre": "Космический тир / Классика",
      "sizeKb": 64,
      "description": "Классические космические захватчики с защитными блоками и волнами НЛО.",
      "fileName": "invaders.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/invaders.nes"
    },
    {
      "id": "nes_twindragons",
      "title": "Twin Dragons (Денди)",
      "system": "nes",
      "genre": "Платформер",
      "sizeKb": 256,
      "description": "Яркий 8-битный платформер в духе Chip & Dale и Tiny Toon.",
      "fileName": "twindragons.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/twindragons.nes"
    },
    {
      "id": "nes_vigilanteninja",
      "title": "Vigilante Ninja (Денди)",
      "system": "nes",
      "genre": "Экшен / Ниндзя",
      "sizeKb": 128,
      "description": "Боевик про ниндзя с катаной и сюрикенами в духе Ninja Gaiden.",
      "fileName": "vigilanteninja.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/vigilanteninja.nes"
    },
    {
      "id": "nes_bombarray",
      "title": "Bomb Array: Бомбардировщик",
      "system": "nes",
      "genre": "Аркада / Самолёты",
      "sizeKb": 64,
      "description": "Аркада про самолёт, сбрасывающий бомбы на здания, как на сборниках 90-х.",
      "fileName": "bombarray.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/bombarray.nes"
    },
    {
      "id": "nes_sgthelmet",
      "title": "Sgt. Helmet: Солдат (Денди)",
      "system": "nes",
      "genre": "Боевик / Вид сверху",
      "sizeKb": 64,
      "description": "Порт классического боевика с ZX Spectrum: стрельба, гранаты и взрывы.",
      "fileName": "sgthelmet.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/sgthelmet.nes"
    },
    {
      "id": "nes_supertiltbro",
      "title": "Super Tilt Bro (Файтинг 8-Bit)",
      "system": "nes",
      "genre": "Файтинг",
      "sizeKb": 256,
      "description": "Платформенный файтинг в стиле Super Smash Bros для 8-битной приставки.",
      "fileName": "super-tilt-bro.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/super-tilt-bro.nes"
    },
    {
      "id": "nes_mineshaft",
      "title": "Mineshaft: Шахтёр (Денди)",
      "system": "nes",
      "genre": "Аркада / Лабиринт",
      "sizeKb": 40,
      "description": "Спуск по шахте с вагонетками и ловушками, как в старых 8-битных хитах.",
      "fileName": "mineshaft.nes",
      "url": "https://raw.githubusercontent.com/retrobrews/nes-games/master/mineshaft.nes"
    },
    {
      "id": "nes_nova_squirrel",
      "title": "Nova the Squirrel (Денди)",
      "system": "nes",
      "genre": "Платформер",
      "sizeKb": 512,
      "description": "Крупный 8-битный платформер уровня фирменных картриджей Nintendo.",
      "fileName": "nova.nes",
      "url": "https://github.com/NovaSquirrel/NovaTheSquirrel/releases/download/v1.0.6a/nova.nes"
    },
    {
      "id": "md_ohmummy",
      "title": "Oh Mummy! (Sega)",
      "system": "md",
      "genre": "Лабиринт / Классика",
      "sizeKb": 256,
      "description": "Классический лабиринт с мумиями и поиском саркофагов.",
      "fileName": "ohmummy.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/ohmummy.bin"
    },
    {
      "id": "md_downforce",
      "title": "Downforce: Гонки (Sega)",
      "system": "md",
      "genre": "Гонки",
      "sizeKb": 896,
      "description": "Быстрые 16-битные аркадные гонки с нитро.",
      "fileName": "downforce.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/downforce.bin"
    },
    {
      "id": "md_projectmd",
      "title": "Project MD (Sega)",
      "system": "md",
      "genre": "Скоростной платформер",
      "sizeKb": 768,
      "description": "Скоростной 16-битный платформер в традициях Sonic и Mega Man.",
      "fileName": "projectmd.bin",
      "url": "https://raw.githubusercontent.com/retrobrews/md-games/master/projectmd.bin"
    }
  ]
}
"""
}
