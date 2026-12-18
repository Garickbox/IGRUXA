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
    private val PS1_EXTENSIONS = setOf("cue", "pbp", "ccd", "m3u", "exe", "mdf", "toc")

    fun isPs1Entry(uriString: String, info: GameInfo?): Boolean {
        if (info?.platform == GamePlatform.PS1) return true
        val cleanExt = (info?.extension?.takeIf { it.isNotBlank() }
            ?: uriString.substringBefore('?').substringAfterLast('.', ""))
            .lowercase(Locale.ROOT)
        return cleanExt in PS1_EXTENSIONS
    }

    fun tryLaunchFromLibrary(context: Context, uriString: String, info: GameInfo?): Boolean {
        if (!isPs1Entry(uriString, info)) return false
        val uri = Uri.parse(uriString)
        val repo = RetroRomRepository(context)
        val name = repo.resolveDisplayName(uri) ?: info?.title ?: uri.lastPathSegment ?: "game.bin"
        val main = Handler(Looper.getMainLooper())

        val existing = findMatchingRom(repo, name, info?.title)
        if (existing != null) {
            val err = RetroDiagnostics.validateBeforeLaunch(context, existing)
            if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            else RetroEmulationActivity.launch(context, existing.id, returnHomeOnExit = true)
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
