package com.garickbox.igruxa2.rom

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.util.Locale

object CueHelper {
    private val QUOTED_REF = Regex("""FILE\s+"([^"]+)"""", RegexOption.IGNORE_CASE)
    private val UNQUOTED_REF = Regex("""^\s*FILE\s+(\S+)\s+\w+""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    fun extractRefs(cueFile: File): List<String> {
        val text = runCatching { cueFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val refs = QUOTED_REF.findAll(text).map { it.groupValues[1].trim() }.toMutableList()
        if (refs.isEmpty()) refs += UNQUOTED_REF.findAll(text).map { it.groupValues[1].trim() }
        return refs.map { it.substringAfterLast('/').substringAfterLast('\\') }
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun missingTracks(cueFile: File): List<String> {
        val dir = cueFile.parentFile ?: return emptyList()
        val refs = extractRefs(cueFile)
        if (refs.isEmpty()) return emptyList()
        val presentLower = dir.listFiles().orEmpty()
            .filter { it.isFile }
            .map { it.name.lowercase(Locale.ROOT) }
            .toSet()
        return refs.filterNot { it.lowercase(Locale.ROOT) in presentLower }
    }

    fun totalSizeWithTracks(file: File): Long {
        if (!file.extension.equals("cue", ignoreCase = true)) return file.length()
        val dir = file.parentFile ?: return file.length()
        val existing = dir.listFiles().orEmpty().associateBy { it.name.lowercase(Locale.ROOT) }
        val tracks = extractRefs(file).sumOf { existing[it.lowercase(Locale.ROOT)]?.length() ?: 0L }
        return file.length() + tracks
    }

    fun copySiblingsFromTree(
        context: Context,
        cueUri: Uri,
        cueFile: File,
        dstDir: File,
        copyFn: (Uri, File) -> Result<File>,
    ): List<File> {
        if (!DocumentsContract.isTreeUri(cueUri)) return emptyList()
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(cueUri) }.getOrNull() ?: return emptyList()
        val docId = runCatching { DocumentsContract.getDocumentId(cueUri) }.getOrNull() ?: return emptyList()
        val parentDocId = if (docId.contains('/')) docId.substringBeforeLast('/') else treeId
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(cueUri, parentDocId)
        val wanted = extractRefs(cueFile).map { it.lowercase(Locale.ROOT) }.toSet()
        if (wanted.isEmpty()) return emptyList()
        val out = mutableListOf<File>()
        runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val childId = c.getString(0) ?: continue
                    val childName = c.getString(1) ?: continue
                    if (childName.lowercase(Locale.ROOT) in wanted) {
                        val childUri = DocumentsContract.buildDocumentUriUsingTree(cueUri, childId)
                        val dst = File(dstDir, childName)
                        if (copyFn(childUri, dst).isSuccess) out += dst
                    }
                }
            }
        }
        return out
    }
}
