package com.garickbox.igruxa2.catalog

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps user game files clean in the chosen library folder (e.g. /storage/emulated/0/Igruxa/)
 * while storing all service data in `<libraryFolder>/system/`:
 * - `system/bios/`   — PS1 BIOS files discovered & verified automatically
 * - `system/saves/`  — retro SRAM saves (auto-migrated from internal storage once)
 * - `system/states/` — retro save states
 * - `system/config/` — human-readable JSON configs (e.g. ps1_autotune.json)
 * - `system/logs/`   — last retro launch log (last_retro_launch.log)
 */
object LibrarySystemDirs {
    private const val SYSTEM_DIR_NAME = "system"
    private const val BIOS_DIR_NAME = "bios"
    private const val SAVES_DIR_NAME = "saves"
    private const val STATES_DIR_NAME = "states"
    private const val CONFIG_DIR_NAME = "config"
    private const val LOGS_DIR_NAME = "logs"
    private const val LAUNCH_LOG_FILE = "last_retro_launch.log"

    fun rootLibraryFolder(): File? = LibraryDownloadTarget.firstWritableRawFolder()

    fun systemDir(): File? {
        val lib = rootLibraryFolder() ?: return null
        val dir = File(lib, SYSTEM_DIR_NAME)
        if (!dir.exists()) runCatching { dir.mkdirs() }
        return dir.takeIf { it.isDirectory && isWritable(it) }
    }

    fun subDir(name: String): File? {
        val sys = systemDir() ?: return null
        val dir = File(sys, name)
        if (!dir.exists()) runCatching { dir.mkdirs() }
        return dir.takeIf { it.isDirectory && isWritable(it) }
    }

    fun biosDir(): File? = subDir(BIOS_DIR_NAME)
    fun savesDir(): File? = subDir(SAVES_DIR_NAME)
    fun statesDir(): File? = subDir(STATES_DIR_NAME)
    fun configDir(): File? = subDir(CONFIG_DIR_NAME)
    fun logsDir(): File? = subDir(LOGS_DIR_NAME)

    fun displaySystemPath(context: Context): String {
        val ext = systemDir()
        return ext?.absolutePath ?: File(context.filesDir, "retro").absolutePath
    }

    fun displayBiosPath(context: Context): String {
        val ext = biosDir()
        return ext?.absolutePath ?: File(context.filesDir, "retro/system").absolutePath
    }

    /** Candidate folders where the user may place PS1 BIOS files. */
    fun biosSearchDirs(context: Context): List<File> {
        val dirs = mutableListOf<File>()
        val lib = rootLibraryFolder()
        if (lib != null) {
            listOf(
                File(lib, "$SYSTEM_DIR_NAME/$BIOS_DIR_NAME"),
                File(lib, "BIOS"),
                File(lib, "bios"),
            ).forEach { if (it.isDirectory) dirs += it }
        }
        val internal = File(context.filesDir, "retro/system")
        if (internal.isDirectory) dirs += internal
        return dirs.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
    }

    /**
     * Resolves writable retro saves dir, preferring `<romsDir>/system/saves/` and
     * copying any missing legacy internal `.sram` files once without deleting originals.
     */
    fun effectiveSavesDir(context: Context): File {
        val legacy = File(context.filesDir, "retro/saves").apply { mkdirs() }
        val ext = savesDir() ?: return legacy
        runCatching { copyMissingFiles(legacy, ext) }
        return ext
    }

    /** Same as [effectiveSavesDir] for save states. */
    fun effectiveStatesDir(context: Context): File {
        val legacy = File(context.filesDir, "retro/states").apply { mkdirs() }
        val ext = statesDir() ?: return legacy
        runCatching { copyMissingFiles(legacy, ext) }
        return ext
    }

    fun writeConfigJson(context: Context, fileName: String, jsonText: String) {
        val targetDir = configDir() ?: File(context.filesDir, "retro/config").apply { mkdirs() }
        runCatching { File(targetDir, fileName).writeText(jsonText, Charsets.UTF_8) }
    }

    fun writeLaunchLog(context: Context, lines: List<String>) {
        val targetDir = logsDir() ?: File(context.filesDir, "retro/logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val payload = buildString {
            appendLine("=== IGRUXA Retro Launch Log ($stamp) ===")
            appendLine("systemDir=${displaySystemPath(context)}")
            lines.forEach { appendLine(it) }
        }
        runCatching { File(targetDir, LAUNCH_LOG_FILE).writeText(payload, Charsets.UTF_8) }
    }

    fun appendLaunchLog(context: Context, line: String) {
        val targetDir = logsDir() ?: File(context.filesDir, "retro/logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        runCatching {
            File(targetDir, LAUNCH_LOG_FILE).appendText("[$stamp] $line\n", Charsets.UTF_8)
        }
    }

    private fun copyMissingFiles(srcDir: File, dstDir: File) {
        if (!srcDir.isDirectory || !dstDir.isDirectory) return
        if (srcDir.absolutePath == dstDir.absolutePath) return
        srcDir.listFiles()?.forEach { f ->
            if (!f.isFile || f.length() <= 0L) return@forEach
            val dst = File(dstDir, f.name)
            if (!dst.exists() || dst.length() == 0L) {
                runCatching { f.copyTo(dst, overwrite = true) }
            }
        }
    }

    private fun isWritable(dir: File): Boolean = runCatching {
        if (!dir.isDirectory || !dir.canWrite()) return false
        val probe = File(dir, ".igruxa_sys_probe")
        probe.writeText("ok")
        val ok = probe.isFile
        probe.delete()
        ok
    }.getOrDefault(false)
}
