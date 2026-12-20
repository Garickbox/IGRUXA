package com.garickbox.igruxa2.catalog

import android.content.Context
import android.os.SystemClock
import com.garickbox.igruxa2.bios.Ps1BiosManager
import com.garickbox.igruxa2.rom.RetroRomRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

enum class DownloadStatus { QUEUED, DOWNLOADING, PAUSED, EXTRACTING, DONE, ERROR }

data class DownloadTask(
    val id: String,
    val title: String,
    val systemId: String,
    val category: String,
    val fileName: String,
    val url: String,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val speedBps: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val error: String = "",
    val note: String = "",
    val retries: Int = 0,
) {
    val progressPct: Int
        get() = if (totalBytes > 0L) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("systemId", systemId)
        .put("category", category)
        .put("fileName", fileName)
        .put("url", url)
        .put("totalBytes", totalBytes)
        .put("downloadedBytes", downloadedBytes)
        .put("status", status.name)
        .put("error", error)
        .put("note", note)
        .put("retries", retries)

    companion object {
        fun fromJson(o: JSONObject): DownloadTask? {
            val id = o.optString("id")
            val url = o.optString("url")
            if (id.isBlank() || url.isBlank()) return null
            val st = runCatching { DownloadStatus.valueOf(o.optString("status")) }.getOrDefault(DownloadStatus.PAUSED)
            val safeSt = if (st == DownloadStatus.DOWNLOADING || st == DownloadStatus.EXTRACTING) DownloadStatus.PAUSED else st
            return DownloadTask(
                id = id,
                title = o.optString("title", id),
                systemId = o.optString("systemId", "nes"),
                category = o.optString("category", "game"),
                fileName = o.optString("fileName", "game.bin"),
                url = url,
                totalBytes = o.optLong("totalBytes", 0L),
                downloadedBytes = o.optLong("downloadedBytes", 0L),
                status = safeSt,
                error = o.optString("error", ""),
                note = o.optString("note", ""),
                retries = o.optInt("retries", 0),
            )
        }
    }
}

object DownloadQueueManager {
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _completedSeq = MutableStateFlow(0)
    val completedSeq: StateFlow<Int> = _completedSeq.asStateFlow()

    private val workerRunning = AtomicBoolean(false)
    @Volatile private var loaded = false
    @Volatile private var pauseRequestedId: String? = null
    @Volatile private var cancelRequestedId: String? = null

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val f = queueFile(context)
            if (f.isFile) {
                val arr = runCatching { JSONArray(f.readText()) }.getOrNull()
                if (arr != null) {
                    _tasks.value = buildList {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let(DownloadTask::fromJson)?.let(::add)
                        }
                    }
                }
            }
            loaded = true
        }
    }

    fun enqueue(context: Context, game: CatalogGame) {
        ensureLoaded(context)
        val cur = _tasks.value
        if (cur.any { it.id == game.id && it.status != DownloadStatus.ERROR && it.status != DownloadStatus.DONE }) return
        val next = cur.filterNot { it.id == game.id } + DownloadTask(
            id = game.id,
            title = game.title,
            systemId = game.system.id,
            category = game.category,
            fileName = game.fileName,
            url = game.downloadUrl,
            totalBytes = game.sizeBytes,
            status = DownloadStatus.QUEUED,
        )
        commit(context, next)
        kickWorker(context.applicationContext)
    }

    fun pause(context: Context, id: String) {
        ensureLoaded(context)
        pauseRequestedId = id
        updateTask(context, id) { it.copy(status = DownloadStatus.PAUSED, speedBps = 0L) }
    }

    fun resume(context: Context, id: String) {
        ensureLoaded(context)
        if (pauseRequestedId == id) pauseRequestedId = null
        updateTask(context, id) { it.copy(status = DownloadStatus.QUEUED, error = "") }
        kickWorker(context.applicationContext)
    }

    fun moveUp(context: Context, id: String) {
        ensureLoaded(context)
        val list = _tasks.value.toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx > 0) {
            val item = list.removeAt(idx)
            list.add(idx - 1, item)
            commit(context, list)
        }
    }

    fun cancel(context: Context, id: String) {
        ensureLoaded(context)
        cancelRequestedId = id
        val target = _tasks.value.firstOrNull { it.id == id }
        if (target != null) runCatching { partFile(context, target).delete() }
        commit(context, _tasks.value.filterNot { it.id == id })
    }

    fun clearFinished(context: Context) {
        ensureLoaded(context)
        commit(context, _tasks.value.filterNot { it.status == DownloadStatus.DONE })
    }

    private fun kickWorker(appCtx: Context) {
        if (workerRunning.getAndSet(true)) return
        thread(name = "igruxa-dl-queue", isDaemon = true) {
            try {
                while (true) {
                    val next = _tasks.value.firstOrNull { it.status == DownloadStatus.QUEUED } ?: break
                    processTask(appCtx, next)
                }
            } finally {
                workerRunning.set(false)
            }
        }
    }

    private fun processTask(ctx: Context, task: DownloadTask) {
        val part = partFile(ctx, task)
        part.parentFile?.mkdirs()
        var attempt = task.retries
        while (attempt <= 3) {
            if (pauseRequestedId == task.id) { pauseRequestedId = null; return }
            if (cancelRequestedId == task.id) { cancelRequestedId = null; runCatching { part.delete() }; return }
            updateTask(ctx, task.id) { it.copy(status = DownloadStatus.DOWNLOADING, error = "", retries = attempt) }
            val outcome = runCatching { downloadWithRange(ctx, task, part) }
            if (outcome.isSuccess) {
                if (pauseRequestedId == task.id) { pauseRequestedId = null; return }
                if (cancelRequestedId == task.id) { cancelRequestedId = null; runCatching { part.delete() }; return }
                installDownloaded(ctx, task, part)
                return
            }
            attempt++
            val msg = outcome.exceptionOrNull()?.message ?: "Сбой сети"
            if (attempt > 3) {
                updateTask(ctx, task.id) { it.copy(status = DownloadStatus.ERROR, speedBps = 0L, error = msg, retries = attempt) }
                return
            }
            Thread.sleep(1500L * attempt)
        }
    }

    private fun downloadWithRange(ctx: Context, task: DownloadTask, part: File) {
        val existing = if (part.isFile) part.length() else 0L
        val conn = (URL(task.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
            if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = conn.responseCode
            val resumeOk = code == 206 && existing > 0L
            if (code !in 200..299 && !resumeOk) error("HTTP $code")
            var got = if (resumeOk) existing else 0L
            val contentLen = conn.contentLengthLong
            val total = if (resumeOk && contentLen > 0L) existing + contentLen else if (contentLen > 0L) contentLen else task.totalBytes
            val buf = ByteArray(65536)
            var lastUi = SystemClock.elapsedRealtime()
            var lastBytes = got

            conn.inputStream.use { input ->
                if (resumeOk) {
                    RandomAccessFile(part, "rw").use { raf ->
                        raf.seek(existing)
                        while (true) {
                            if (pauseRequestedId == task.id || cancelRequestedId == task.id) return
                            val n = input.read(buf)
                            if (n <= 0) break
                            raf.write(buf, 0, n)
                            got += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastUi >= 250L) {
                                val bps = ((got - lastBytes) * 1000L / (now - lastUi).coerceAtLeast(1L)).coerceAtLeast(0L)
                                lastUi = now; lastBytes = got
                                updateTask(ctx, task.id) { it.copy(downloadedBytes = got, totalBytes = total, speedBps = bps) }
                            }
                        }
                    }
                } else {
                    FileOutputStream(part, false).use { out ->
                        while (true) {
                            if (pauseRequestedId == task.id || cancelRequestedId == task.id) return
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            got += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastUi >= 250L) {
                                val bps = ((got - lastBytes) * 1000L / (now - lastUi).coerceAtLeast(1L)).coerceAtLeast(0L)
                                lastUi = now; lastBytes = got
                                updateTask(ctx, task.id) { it.copy(downloadedBytes = got, totalBytes = total, speedBps = bps) }
                            }
                        }
                    }
                }
            }
            updateTask(ctx, task.id) { it.copy(downloadedBytes = got, totalBytes = total.coerceAtLeast(got), speedBps = 0L) }
        } finally {
            conn.disconnect()
        }
    }

    private fun installDownloaded(ctx: Context, task: DownloadTask, part: File) {
        val sys = ConsoleSystem.fromId(task.systemId)
        val safeName = task.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "${sys.id}.bin" }
        val (dstFolder, inConfiguredRaw) = LibraryDownloadTarget.stagingFolder(ctx, sys, task.id)
        val archiveFile = File(dstFolder, safeName)
        if (archiveFile.exists()) archiveFile.delete()
        if (!part.renameTo(archiveFile)) {
            part.copyTo(archiveFile, overwrite = true)
            part.delete()
        }

        if (task.category == "bios") {
            updateTask(ctx, task.id) { it.copy(status = DownloadStatus.EXTRACTING, note = "Установка BIOS...") }
            val msg = runCatching { Ps1BiosManager.installFromBytesOrZip(ctx, archiveFile.readBytes(), task.fileName) }
                .getOrElse { "Ошибка BIOS: ${it.message}" }
            runCatching { archiveFile.delete() }
            updateTask(ctx, task.id) { it.copy(status = DownloadStatus.DONE, note = msg, speedBps = 0L) }
            _completedSeq.value += 1
            return
        }

        val kind = ArchiveExtractor.detect(archiveFile)
        val extractedList: List<File>
        val installedFile: File
        if (kind != ArchiveExtractor.Kind.NONE) {
            updateTask(ctx, task.id) { it.copy(status = DownloadStatus.EXTRACTING, note = "Распаковка ${kind.name}...") }
            val extRes = ArchiveExtractor.extractAndMaybeDelete(archiveFile, dstFolder) { st ->
                updateTask(ctx, task.id) { it.copy(note = st) }
            }
            if (extRes.isFailure) {
                updateTask(ctx, task.id) {
                    it.copy(
                        status = DownloadStatus.ERROR,
                        error = "Ошибка распаковки (архив сохранён): ${extRes.exceptionOrNull()?.message}",
                        speedBps = 0L,
                    )
                }
                return
            }
            extractedList = extRes.getOrThrow()
            installedFile = ArchiveExtractor.pickBootFile(extractedList)
        } else {
            extractedList = listOf(archiveFile)
            installedFile = archiveFile
        }
        if (sys == ConsoleSystem.PS2) {
            updateTask(ctx, task.id) { it.copy(status = DownloadStatus.EXTRACTING, note = "Перенос в библиотеку...") }
            val saved = LibraryDownloadTarget.finalizePs2Files(ctx, extractedList, installedFile, inConfiguredRaw)
            updateTask(ctx, task.id) {
                it.copy(status = DownloadStatus.DONE, note = "Готово: ${installedFile.name} → ${saved.displayLocation}", speedBps = 0L)
            }
        } else {
            val repo = RetroRomRepository(ctx)
            val reg = repo.registerDirectFile(installedFile, preferredTitle = task.title, hintSystem = sys)
            if (reg.isFailure) {
                updateTask(ctx, task.id) { it.copy(status = DownloadStatus.ERROR, error = reg.exceptionOrNull()?.message ?: "Ошибка импорта") }
                return
            }
            val where = if (inConfiguredRaw) "в папку библиотеки" else "в память приложения"
            updateTask(ctx, task.id) {
                it.copy(status = DownloadStatus.DONE, note = "Установлено $where: ${reg.getOrThrow().title}", speedBps = 0L)
            }
        }
        _completedSeq.value += 1
    }

    private fun updateTask(ctx: Context, id: String, fn: (DownloadTask) -> DownloadTask) {
        synchronized(this) {
            commit(ctx, _tasks.value.map { if (it.id == id) fn(it) else it })
        }
    }

    private fun commit(ctx: Context, list: List<DownloadTask>) {
        _tasks.value = list
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        runCatching { queueFile(ctx).writeText(arr.toString()) }
    }

    private fun queueFile(ctx: Context): File = File(ctx.filesDir, "download_queue.json")
    private fun partFile(ctx: Context, task: DownloadTask): File =
        File(ctx.filesDir, "downloads_part/${task.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.part")
}
