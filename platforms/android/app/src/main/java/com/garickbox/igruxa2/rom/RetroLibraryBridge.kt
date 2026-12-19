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
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.concurrent.thread

object RetroLibraryBridge {
    private const val PS2_SIZE_THRESHOLD = 700L * 1024L * 1024L

    val NES_EXTS = setOf("nes", "fds", "unf", "unif")
    val SEGA_EXTS = setOf("md", "gen", "smd", "sms", "gg", "sg")
    val SNES_EXTS = setOf("sfc", "smc")
    val GBA_EXTS = setOf("gba", "gb", "gbc")
    val N64_EXTS = setOf("n64", "z64", "v64")
    val NDS_EXTS = setOf("nds")
    val PSP_EXTS = setOf("cso")
    val PS1_ONLY_EXTS = setOf("pbp", "cue", "ccd", "toc", "exe")
    val SHARED_DISC_EXTS = setOf("bin", "img", "mdf")
    val ARCHIVE_EXTS = setOf("zip")

    val ALL_RETRO_EXTS = NES_EXTS + SEGA_EXTS + SNES_EXTS + GBA_EXTS + N64_EXTS +
        NDS_EXTS + PSP_EXTS + PS1_ONLY_EXTS + ARCHIVE_EXTS

    fun detectPlatform(
        ext: String,
        sizeBytes: Long = 0L,
        file: File? = null,
        folderHint: String = "",
    ): GamePlatform? {
        val e = ext.lowercase(Locale.ROOT)
        if (e == "mds") return null
        if (e in NES_EXTS) return GamePlatform.NES
        if (e in SEGA_EXTS) return GamePlatform.SEGA_MD
        if (e in SNES_EXTS) return GamePlatform.SNES
        if (e in GBA_EXTS) return GamePlatform.GBA
        if (e in N64_EXTS) return GamePlatform.N64
        if (e in NDS_EXTS) return GamePlatform.NDS
        if (e in PS1_ONLY_EXTS) return GamePlatform.PS1
        if (e == "cso") return if (sizeBytes > PS2_SIZE_THRESHOLD) GamePlatform.PS2 else GamePlatform.PSP
        if (e == "iso" && file != null && isPspIso(file)) return GamePlatform.PSP
        if (e in SHARED_DISC_EXTS) {
            if (e == "mdf" && sizeBytes > PS2_SIZE_THRESHOLD) return GamePlatform.PS2
            if (sizeBytes > PS2_SIZE_THRESHOLD) return GamePlatform.PS2
            if (e == "bin" && sizeBytes in 1L..(16L * 1024L * 1024L)) {
                val h = folderHint.lowercase(Locale.ROOT)
                if (h.contains("sega") || h.contains("mega") || h.contains("md") || h.contains("genesis")) {
                    return GamePlatform.SEGA_MD
                }
            }
            return if (e == "mdf" && sizeBytes == 0L) GamePlatform.PS2 else GamePlatform.PS1
        }
        if (e == "zip") return guessPlatformFromFolder(folderHint) ?: GamePlatform.NES
        return null
    }

    private fun guessPlatformFromFolder(hint: String): GamePlatform? {
        val h = hint.lowercase(Locale.ROOT)
        return when {
            "nes" in h || "dendy" in h || "famicom" in h || "8bit" in h || "8-bit" in h -> GamePlatform.NES
            "sega" in h || "genesis" in h || "megadrive" in h || "16bit" in h || "16-bit" in h || "/md" in h -> GamePlatform.SEGA_MD
            "snes" in h || "sfc" in h -> GamePlatform.SNES
            "gba" in h || "gameboy" in h || "gbc" in h || "/gb" in h -> GamePlatform.GBA
            "n64" in h -> GamePlatform.N64
            "nds" in h -> GamePlatform.NDS
            "psp" in h -> GamePlatform.PSP
            "arcade" in h || "fbneo" in h || "mame" in h || "neogeo" in h -> GamePlatform.ARCADE
            "ps1" in h || "psx" in h -> GamePlatform.PS1
            else -> null
        }
    }

    fun isPspIso(file: File): Boolean {
        if (!file.isFile || !file.canRead() || file.length() < 0x10000L) return false
        return runCatching {
            val buf = ByteArray(0x10000)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(0x8000L)
                val read = raf.read(buf)
                if (read <= 0) return@runCatching false
                val text = String(buf, 0, read, Charsets.ISO_8859_1)
                text.contains("PSP GAME") || text.contains("UMD_DATA.BIN") || text.contains("PSP_GAME")
            }
        }.getOrDefault(false)
    }

    fun targetSystem(uriString: String, info: GameInfo?): ConsoleSystem? {
        if (info?.platform == GamePlatform.PS2) return null
        if (info != null && info.platform != GamePlatform.PS2) return info.platform.consoleSystem()
        val ext = (info?.extension?.takeIf { it.isNotBlank() }
            ?: uriString.substringBefore('?').substringAfterLast('.', ""))
            .lowercase(Locale.ROOT)
        if (ext == "mds") return null
        val local = RetroRomRepository.resolveLocalFile(uriString)
        val size = local?.takeIf { it.isFile }?.length() ?: 0L
        val folderHint = local?.parentFile?.absolutePath ?: uriString
        val platform = detectPlatform(ext, size, local, folderHint) ?: return null
        if (platform == GamePlatform.PS2) return null
        return platform.consoleSystem()
    }

    fun isRetroEntry(uriString: String, info: GameInfo?): Boolean = targetSystem(uriString, info) != null

    fun tryLaunchFromLibrary(context: Context, uriString: String, info: GameInfo?): Boolean {
        val sys = targetSystem(uriString, info) ?: return false
        val repo = RetroRomRepository(context)
        val localFile = RetroRomRepository.resolveLocalFile(uriString)
        val uri = if (localFile != null) Uri.fromFile(localFile) else Uri.parse(uriString)
        val name = localFile?.name ?: repo.resolveDisplayName(uri) ?: info?.title ?: uri.lastPathSegment ?: "game"
        val main = Handler(Looper.getMainLooper())

        // Zip archives must be extracted first via importFile; raw ROM/disc files run in-place (zero copy).
        val isZip = name.lowercase(Locale.ROOT).endsWith(".zip")
        if (localFile != null && localFile.isFile && localFile.canRead() && !isZip) {
            val res = repo.registerDirectFile(localFile, preferredTitle = info?.title, hintSystem = sys)
            res.onSuccess { entry ->
                val err = RetroDiagnostics.validateBeforeLaunch(context, entry)
                if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                else RetroEmulationActivity.launch(context, entry.id, returnHomeOnExit = true)
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка запуска ${sys.badge}: ${err.message}", Toast.LENGTH_LONG).show()
            }
            return true
        }

        val existing = findMatchingRom(repo, name, info?.title, sys)
        if (existing != null && RetroDiagnostics.validateBeforeLaunch(context, existing) == null) {
            RetroEmulationActivity.launch(context, existing.id, returnHomeOnExit = true)
            return true
        }
        Toast.makeText(context, "Открытие ${sys.badge}: $name...", Toast.LENGTH_SHORT).show()
        thread(name = "retro-library-launch", isDaemon = true) {
            val res = if (localFile != null && isZip) {
                repo.importFile(localFile, preferredTitle = info?.title, hintSystem = sys)
            } else {
                repo.importExternalUri(uri, sys)
            }
            main.post {
                res.onSuccess { entry ->
                    val err = RetroDiagnostics.validateBeforeLaunch(context, entry)
                    if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                    else RetroEmulationActivity.launch(context, entry.id, returnHomeOnExit = true)
                }.onFailure { err ->
                    Toast.makeText(context, "Ошибка запуска ${sys.badge}: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        return true
    }

    fun findMatchingRom(
        repo: RetroRomRepository,
        fileName: String?,
        title: String?,
        system: ConsoleSystem? = null,
    ): RomEntry? {
        val list = repo.listRoms().let { all ->
            if (system != null) all.filter { it.system == system } else all
        }
        return list.firstOrNull { rom ->
            (!fileName.isNullOrBlank() && rom.fileName.equals(fileName, ignoreCase = true)) ||
                (!title.isNullOrBlank() && rom.title.equals(title, ignoreCase = true))
        }
    }
}
