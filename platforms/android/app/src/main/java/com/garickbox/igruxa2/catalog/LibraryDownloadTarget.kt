package com.garickbox.igruxa2.catalog

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.garickbox.igruxa2.data.library.LibraryRefresh
import com.garickbox.igruxa2.runtime.MainActivityRuntime
import java.io.File
import java.io.FileInputStream
import java.util.Locale

data class Ps2SaveOutcome(
    val displayLocation: String,
    val directPath: String?,
    val copiedToConfiguredFolder: Boolean,
)

/**
 * Resolves the user's configured library folder from onboarding/settings
 * ([MainActivityRuntime.romsDirs]) so downloaded games land right where the
 * donor library already scans them instead of an internal cache folder.
 */
object LibraryDownloadTarget {

    private fun configuredDirs(): List<String> =
        runCatching { MainActivityRuntime.romsDirs.value }.getOrDefault(emptyList())

    /** Returns the first configured folder that resolves to a writable POSIX [File] directory. */
    fun firstWritableRawFolder(): File? {
        for (raw in configuredDirs()) {
            val dir = resolveRawDir(raw) ?: continue
            if (isDirectoryWritable(dir)) return dir
        }
        return null
    }

    /** Returns the first configured folder as a writable SAF [DocumentFile] tree. */
    fun firstWritableSafTree(context: Context): DocumentFile? {
        for (raw in configuredDirs()) {
            if (!raw.startsWith("content://")) continue
            val tree = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(raw)) }.getOrNull() ?: continue
            if (tree.isDirectory && tree.canWrite()) return tree
        }
        return null
    }

    /**
     * Destination folder for extracting a downloaded ROM before registering/moving.
     * - For Retro (Libretro needs a real POSIX path): writes directly into
     *   `<configuredFolder>/<sysId>/<taskKey>/` when available; else internal fallback.
     * - For PS2: writes into `<configuredFolder>/PS2/` when writable as a File,
     *   else uses app temp dir before streaming into SAF [DocumentFile].
     */
    fun stagingFolder(context: Context, system: ConsoleSystem, taskId: String): Pair<File, Boolean> {
        val safeKey = taskId.replace(Regex("[^a-zA-Z0-9_]"), "_").ifBlank { "game" }
        val configuredRaw = firstWritableRawFolder()
        if (system == ConsoleSystem.PS2) {
            if (configuredRaw != null) {
                val ps2Sub = File(configuredRaw, "PS2").apply { mkdirs() }
                if (isDirectoryWritable(ps2Sub)) return ps2Sub to true
                if (isDirectoryWritable(configuredRaw)) return configuredRaw to true
            }
            val tmp = File(context.cacheDir, "ps2_dl/$safeKey").apply { mkdirs() }
            return tmp to false
        }
        if (configuredRaw != null) {
            val retroSub = File(configuredRaw, "${system.id}/$safeKey").apply { mkdirs() }
            if (isDirectoryWritable(retroSub)) return retroSub to true
        }
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val fallback = File(baseDir, "retro_roms/${system.id}/$safeKey").apply { mkdirs() }
        return fallback to false
    }

    /**
     * Places an extracted PS2 game file (and sibling files if multi-file) into the
     * user's configured library folder and triggers [LibraryRefresh.request].
     */
    fun finalizePs2Files(
        context: Context,
        files: List<File>,
        bootFile: File,
        alreadyInConfiguredRaw: Boolean,
    ): Ps2SaveOutcome {
        if (alreadyInConfiguredRaw) {
            LibraryRefresh.request()
            val folderLabel = bootFile.parentFile?.name ?: "PS2"
            return Ps2SaveOutcome(
                displayLocation = "папка библиотеки ($folderLabel)",
                directPath = bootFile.absolutePath,
                copiedToConfiguredFolder = true,
            )
        }
        val safTree = firstWritableSafTree(context)
        if (safTree != null) {
            val ps2Dir = safTree.findFile("PS2")?.takeIf { it.isDirectory }
                ?: safTree.createDirectory("PS2")
                ?: safTree
            var copiedAll = true
            for (src in files) {
                if (!src.isFile) continue
                val ok = copyFileToDocumentDir(context, src, ps2Dir)
                if (ok) runCatching { src.delete() } else copiedAll = false
            }
            if (copiedAll) {
                runCatching { bootFile.parentFile?.deleteRecursively() }
                LibraryRefresh.request()
                return Ps2SaveOutcome(
                    displayLocation = "выбранная папка библиотеки (PS2)",
                    directPath = null,
                    copiedToConfiguredFolder = true,
                )
            }
        }
        // Fallback: keep inside external app ps2_roms if no configured folder is writable
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val dstDir = File(baseDir, "ps2_roms").apply { mkdirs() }
        var finalBoot = bootFile
        for (src in files) {
            if (!src.isFile) continue
            val target = File(dstDir, src.name)
            if (src.absolutePath != target.absolutePath) {
                if (target.exists()) target.delete()
                if (!src.renameTo(target)) {
                    src.copyTo(target, overwrite = true)
                    src.delete()
                }
            }
            if (src.absolutePath == bootFile.absolutePath) finalBoot = target
        }
        runCatching {
            if (bootFile.parentFile?.absolutePath != dstDir.absolutePath) {
                bootFile.parentFile?.deleteRecursively()
            }
        }
        return Ps2SaveOutcome(
            displayLocation = "ps2_roms (нет записи в папку библиотеки)",
            directPath = finalBoot.absolutePath,
            copiedToConfiguredFolder = false,
        )
    }

    private fun copyFileToDocumentDir(context: Context, src: File, dir: DocumentFile): Boolean = runCatching {
        val ext = src.extension.lowercase(Locale.ROOT)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        dir.findFile(src.name)?.let { existing -> runCatching { existing.delete() } }
        val target = dir.createFile(mime, src.name) ?: error("createFile returned null for ${src.name}")
        val out = context.contentResolver.openOutputStream(target.uri) ?: error("openOutputStream failed")
        FileInputStream(src).use { input ->
            out.use { output -> input.copyTo(output, 65536) }
        }
        true
    }.getOrDefault(false)

    private fun resolveRawDir(raw: String): File? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        if (!clean.startsWith("content://")) {
            val f = File(clean)
            return if (f.isDirectory) f else null
        }
        // Best-effort map for primary external storage SAF trees:
        // content://com.android.externalstorage.documents/tree/primary%3AGames
        val decoded = runCatching { Uri.decode(clean) }.getOrNull() ?: return null
        val marker = "/tree/primary:"
        val idx = decoded.indexOf(marker)
        if (idx < 0) return null
        val rel = decoded.substring(idx + marker.length).trim('/')
        val root = Environment.getExternalStorageDirectory()
        val f = if (rel.isEmpty()) root else File(root, rel)
        return if (f.isDirectory) f else null
    }

    private fun isDirectoryWritable(dir: File): Boolean = runCatching {
        if (!dir.isDirectory || !dir.canWrite()) return false
        val probe = File(dir, ".igruxa_write_probe")
        probe.writeText("ok")
        val ok = probe.isFile
        probe.delete()
        ok
    }.getOrDefault(false)
}
