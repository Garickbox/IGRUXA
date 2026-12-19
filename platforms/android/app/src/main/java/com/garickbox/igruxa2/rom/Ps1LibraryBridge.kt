package com.garickbox.igruxa2.rom

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.garickbox.igruxa2.GameInfo
import com.garickbox.igruxa2.GamePlatform
import com.garickbox.igruxa2.catalog.ConsoleSystem
import com.garickbox.igruxa2.ui.retro.RetroDiagnostics
import com.garickbox.igruxa2.ui.retro.RetroEmulationActivity
import java.util.Locale
import kotlin.concurrent.thread

object Ps1LibraryBridge {
    private val PS1_ONLY_EXTENSIONS = setOf("cue", "pbp", "ccd", "m3u", "exe", "toc")
    private val SHARED_DISC_EXTENSIONS = setOf("mdf", "iso", "chd", "img", "bin")
    private const val PS2_SIZE_THRESHOLD = 700L * 1024L * 1024L

    fun isPs1Entry(uriString: String, info: GameInfo?): Boolean {
        val cleanExt = (info?.extension?.takeIf { it.isNotBlank() }
            ?: uriString.substringBefore('?').substringAfterLast('.', ""))
            .lowercase(Locale.ROOT)
        // .mds is only Alcohol 120% metadata for a companion .mdf image (usually PS2).
        if (cleanExt == "mds") return false
        val localFile = RetroRomRepository.resolveLocalFile(uriString)
        val sizeBytes = localFile?.takeIf { it.isFile }?.length() ?: 0L
        // Large disc images (> 700 MB) — including 4+ GB .mdf PS2 games — ALWAYS go to ARMSX2 (PS2).
        if (cleanExt in SHARED_DISC_EXTENSIONS && sizeBytes > PS2_SIZE_THRESHOLD) return false
        if (info?.platform == GamePlatform.PS2 && cleanExt == "mdf") return false
        if (cleanExt == "mdf" && sizeBytes == 0L) return false
        if (info?.platform == GamePlatform.PS1) return true
        return cleanExt in PS1_ONLY_EXTENSIONS
    }

    fun tryLaunchFromLibrary(context: Context, uriString: String, info: GameInfo?): Boolean {
        if (!isPs1Entry(uriString, info)) return false
        val repo = RetroRomRepository(context)
        val localFile = RetroRomRepository.resolveLocalFile(uriString)
        val uri = if (localFile != null) Uri.fromFile(localFile) else Uri.parse(uriString)
        val name = localFile?.name ?: repo.resolveDisplayName(uri) ?: info?.title ?: uri.lastPathSegment ?: "game.bin"
        val main = Handler(Looper.getMainLooper())

        // Readable local file: register in-place (zero copy, instant launch, .cue sees sibling .bin tracks!)
        if (localFile != null && localFile.isFile && localFile.canRead()) {
            val res = repo.registerDirectFile(localFile, preferredTitle = info?.title, hintSystem = ConsoleSystem.PS1)
            res.onSuccess { entry ->
                val err = RetroDiagnostics.validateBeforeLaunch(context, entry)
                if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                else RetroEmulationActivity.launch(context, entry.id, returnHomeOnExit = true)
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка запуска PS1: ${err.message}", Toast.LENGTH_LONG).show()
            }
            return true
        }

        // Fallback for content:// URIs
        val existing = findMatchingRom(repo, name, info?.title)
        if (existing != null && RetroDiagnostics.validateBeforeLaunch(context, existing) == null) {
            RetroEmulationActivity.launch(context, existing.id, returnHomeOnExit = true)
            return true
        }
        Toast.makeText(context, "Открытие PS1: $name...", Toast.LENGTH_SHORT).show()
        thread(name = "ps1-library-launch", isDaemon = true) {
            val res = repo.importExternalUri(uri, ConsoleSystem.PS1)
            main.post {
                res.onSuccess { entry ->
                    val err = RetroDiagnostics.validateBeforeLaunch(context, entry)
                    if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                    else RetroEmulationActivity.launch(context, entry.id, returnHomeOnExit = true)
                }.onFailure { err ->
                    Toast.makeText(context, "Ошибка запуска PS1: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        return true
    }

    fun findMatchingRom(repo: RetroRomRepository, fileName: String?, title: String?): RomEntry? {
        val list = repo.listRoms().filter { it.system == ConsoleSystem.PS1 }
        return list.firstOrNull { rom ->
            (!fileName.isNullOrBlank() && rom.fileName.equals(fileName, ignoreCase = true)) ||
                (!title.isNullOrBlank() && rom.title.equals(title, ignoreCase = true))
        }
    }
}
