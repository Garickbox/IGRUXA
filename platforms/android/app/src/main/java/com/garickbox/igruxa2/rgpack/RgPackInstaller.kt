package com.garickbox.igruxa2.rgpack

import android.content.Context
import android.net.Uri
import android.util.Log
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.catalog.CatalogGame
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.catalog.GameCatalogClient
import com.garickbox.igruxa2.rom.RetroRomRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class RgPackInstallSummary(
    val pack: InstalledRgPack,
    val message: String,
    val remoteGames: List<CatalogGame>,
)

object RgPackInstaller {
    private const val TAG = "RgPack"
    private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024

    fun installFromUri(context: Context, uri: Uri): Result<RgPackInstallSummary> = runCatching {
        val repo = RetroRomRepository(context)
        val display = repo.resolveDisplayName(uri) ?: "library.rgpack"
        val tmp = File(context.cacheDir, "rgpack_${System.currentTimeMillis()}.rgpack")
        try {
            repo.copyUriToFile(uri, tmp).getOrThrow()
            installFromFile(context, tmp, display).getOrThrow()
        } finally {
            tmp.delete()
        }
    }

    fun installFromUrl(
        context: Context,
        rawUrl: String,
        onProgress: (Int) -> Unit = {},
    ): Result<RgPackInstallSummary> = runCatching {
        val clean = rawUrl.trim()
        require(clean.startsWith("http://") || clean.startsWith("https://")) {
            "Укажите прямую ссылку http:// или https:// на .rgpack"
        }
        val name = clean.substringAfterLast('/').substringBefore('?').ifBlank { "library.rgpack" }
        val tmp = File(context.cacheDir, "rgpack_dl_${System.currentTimeMillis()}.rgpack")
        try {
            GameCatalogClient.downloadToFile(clean, tmp, onProgress)
            installFromFile(context, tmp, name).getOrThrow()
        } finally {
            tmp.delete()
        }
    }

    fun installFromFile(
        context: Context,
        archive: File,
        sourceLabel: String = archive.name,
    ): Result<RgPackInstallSummary> = runCatching {
        require(archive.isFile && archive.length() > 0L) { "Файл пакета пуст или недоступен" }
        val repo = RetroRomRepository(context)
        val store = RgPackStore(context)
        val extractDir = File(context.cacheDir, "rgpack_x_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            var manifestText: String? = null
            val extractedFiles = mutableMapOf<String, File>()
            val buf = ByteArray(65536)

            ZipInputStream(archive.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val normPath = entry.name.replace('\\', '/').trimStart('/')
                        val safeName = File(normPath).name
                        if (normPath.equals("manifest.json", ignoreCase = true) ||
                            safeName.equals("rgpack.json", ignoreCase = true)
                        ) {
                            val bytes = readLimited(zis, MAX_MANIFEST_BYTES)
                            manifestText = String(bytes, Charsets.UTF_8)
                        } else if (safeName.isNotBlank() && !normPath.contains("..")) {
                            val target = File(extractDir, safeName)
                            FileOutputStream(target).use { out ->
                                while (true) {
                                    val n = zis.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                }
                            }
                            extractedFiles[normPath.lowercase(Locale.ROOT)] = target
                            extractedFiles[safeName.lowercase(Locale.ROOT)] = target
                        }
                    }
                    zis.closeEntry()
                }
            }

            val fallbackName = sourceLabel.substringBeforeLast('.')
            val mt = manifestText
            val manifest = if (mt != null) {
                RgPackManifest.fromJson(mt, fallbackName)
            } else {
                synthesizeManifest(fallbackName, extractedFiles)
            }

            var installedBios = 0
            for (b in manifest.bios) {
                val local = findExtracted(extractedFiles, b.entry, b.fileName)
                if (local != null && local.length() <= 16L * 1024L * 1024L) {
                    runCatching {
                        Ps1BiosManager.installFromBytesOrZip(context, local.readBytes(), b.fileName)
                        installedBios++
                    }.onFailure { Log.w(TAG, "PS1 BIOS из .rgpack пропущен: ${it.message}") }
                } else if (b.url.startsWith("http")) {
                    runCatching {
                        Ps1BiosManager.downloadFromUrl(context, b.url)
                        installedBios++
                    }.onFailure { Log.w(TAG, "Background PS1 BIOS fetch from .rgpack failed: ${it.message}") }
                }
            }

            var installedRoms = 0
            val remoteGames = mutableListOf<CatalogGame>()
            for (g in manifest.games) {
                val local = findExtracted(extractedFiles, g.entry, g.fileName)
                if (local != null && local.isFile) {
                    if (g.system != ConsoleSystem.PS2) {
                        repo.importFile(local, preferredTitle = g.title, hintSystem = g.system).onSuccess {
                            installedRoms++
                        }
                    }
                } else if (g.url.startsWith("http")) {
                    remoteGames += CatalogGame(
                        id = g.id,
                        title = g.title,
                        system = g.system,
                        category = "rgpack:${manifest.id}",
                        genre = g.genre,
                        sizeBytes = g.sizeBytes,
                        description = g.description,
                        fileName = g.fileName,
                        downloadUrl = g.url,
                    )
                }
            }

            savePackCatalog(store.packFolder(manifest.id), remoteGames)
            val record = InstalledRgPack(
                id = manifest.id,
                name = manifest.name,
                version = manifest.version,
                description = manifest.description,
                gameCount = manifest.games.size,
                installedRomCount = installedRoms,
                installedAt = System.currentTimeMillis(),
                sourceLabel = sourceLabel,
            )
            store.upsert(record)
            val biosNote = if (installedBios > 0) ", BIOS: $installedBios" else ""
            val remoteNote = if (remoteGames.isNotEmpty()) ", онлайн: ${remoteGames.size}" else ""
            RgPackInstallSummary(
                pack = record,
                message = "Пакет «${record.name}» установлен (ROM: $installedRoms$remoteNote$biosNote)",
                remoteGames = remoteGames,
            )
        } finally {
            extractDir.deleteRecursively()
        }
    }

    fun loadSavedRemoteGames(context: Context): List<CatalogGame> {
        val store = RgPackStore(context)
        val out = mutableListOf<CatalogGame>()
        for (p in store.listPacks()) {
            val file = File(store.packFolder(p.id), "catalog.json")
            if (!file.isFile) continue
            val arr = runCatching { JSONArray(file.readText()) }.getOrNull() ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out += CatalogGame(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    system = ConsoleSystem.fromId(o.optString("system")),
                    category = "rgpack:${p.id}",
                    genre = o.optString("genre", p.name),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    description = o.optString("description", p.name),
                    fileName = o.optString("fileName"),
                    downloadUrl = o.optString("url"),
                )
            }
        }
        return out
    }

    private fun savePackCatalog(folder: File, games: List<CatalogGame>) {
        val arr = JSONArray()
        games.forEach { g ->
            arr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("title", g.title)
                    .put("system", g.system.id)
                    .put("genre", g.genre)
                    .put("sizeBytes", g.sizeBytes)
                    .put("description", g.description)
                    .put("fileName", g.fileName)
                    .put("url", g.downloadUrl)
            )
        }
        File(folder, "catalog.json").writeText(arr.toString())
    }

    private fun synthesizeManifest(name: String, files: Map<String, File>): RgPackManifest {
        val unique = files.values.distinctBy { it.absolutePath }
        val games = unique.mapIndexedNotNull { idx, f ->
            val ext = f.extension.lowercase(Locale.ROOT)
            val sys = ConsoleSystem.isRetroExternalExtension(ext, f.length()) ?: return@mapIndexedNotNull null
            RgPackGame("${name}_$idx", RetroRomRepository.cleanTitle(f.name), sys, f.name, f.name, "", sys.badge, name, f.length())
        }
        return RgPackManifest(1, name.lowercase().replace(Regex("[^a-z0-9._-]"), "_"), name, "1.0", "Локальный пакет", "", games, emptyList())
    }

    private fun findExtracted(map: Map<String, File>, entry: String, fileName: String): File? {
        if (entry.isNotBlank()) map[entry.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)]?.let { return it }
        return map[fileName.lowercase(Locale.ROOT)]
    }

    private fun readLimited(stream: ZipInputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(4096)
        var total = 0
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) error("manifest.json слишком большой (>${maxBytes / 1024} КБ)")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
