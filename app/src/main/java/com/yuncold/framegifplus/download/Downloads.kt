// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import android.app.Application
import android.content.Context
import androidx.core.net.toUri
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.yuncold.framegifplus.engine.ConversionError
import com.yuncold.framegifplus.engine.GifCommands
import com.yuncold.framegifplus.engine.GifEngine
import com.yuncold.framegifplus.engine.NativeVideo
import com.yuncold.framegifplus.engine.VideoInfo
import com.yuncold.framegifplus.queue.ConversionQueue
import com.yuncold.framegifplus.queue.MediaFiles
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.UUID

internal enum class Phase { PARSING, PREVIEW, WAITING, RUNNING, PAUSED, AVAILABLE, IMPORTING, SAVED, ERROR, CANCELLED }

internal data class Download(
    val id: String,
    val title: String,
    val phase: Phase = Phase.PARSING,
    val note: String = "正在解析链接",
    val details: String = "",
    val cover: Bitmap? = null,
    val progress: Float? = null,
    val edit: Boolean = false,
    val save: Boolean = false,
    val bytes: Long = 0,
) {
    val active get() = phase in setOf(Phase.PARSING, Phase.WAITING, Phase.RUNNING, Phase.IMPORTING)

    fun queued(edit: Boolean, save: Boolean): Download? = when (phase) {
        Phase.PREVIEW -> copy(phase = Phase.WAITING, note = "等待下载", edit = edit, save = !edit || save)
        Phase.PAUSED -> copy(phase = Phase.WAITING, note = "等待继续下载", progress = null, bytes = 0)
        else -> null
    }

    fun interrupted(reason: String) = copy(phase = Phase.PAUSED, note = "已暂停 · $reason")
}

/** Serialize changes on Main. Only transfers need a foreground service. URLs never enter notifications or history. */
internal class Downloads private constructor(private val app: Application) {
    companion object {
        @Volatile private var instance: Downloads? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: Downloads(context.applicationContext as Application).also { instance = it }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val kernel = MediaKernel(app, scope)
    private val files = MediaFiles(app)
    private val history = DownloadHistory(app)
    private val saved = MutableStateFlow<List<SavedDownload>>(emptyList())
    val originals = saved.asStateFlow()
    private val root = File(app.noBackupFilesDir, "link-jobs")
    private val startup = scope.async(Dispatchers.IO) {
        saved.value = history.load()
        root.listFiles()?.filter { it.name.matches(Regex("[0-9a-f-]{36}")) }?.forEach { dir ->
            runCatching {
                val marker = File(dir, "pending")
                if (marker.isFile) files.discardPending(marker.readText().toUri())
                dir.deleteRecursively()
            }
        }
    }
    private val previews = Semaphore(1)
    private val mutable = MutableStateFlow<List<Download>>(emptyList())
    val state = mutable.asStateFlow()
    private val entries = linkedMapOf<String, Entry>()
    private var owner: DownloadService? = null
    private var startId = 0
    private var current: Entry? = null
    private val waiting = ArrayDeque<Entry>()
    private var completed = 0
    private var failures = 0
    private var paused = 0

    private inner class Entry(val url: String) {
        var row = Download(UUID.randomUUID().toString(), Links.summary(url))
        val dir = File(root, row.id)
        var job: Job? = null
        var stopped: String? = null
        var video: Local? = null
        fun show(value: Download) {
            row = value
            mutable.value = entries.values.map { it.row }.asReversed()
        }
    }

    private data class Local(val file: File, val name: String, val info: VideoInfo)

    fun preview(url: String) {
        val entry = Entry(url)
        entries[entry.row.id] = entry
        entry.show(entry.row)
        entry.job = scope.launch { runAttempt(entry, false) }
    }

    fun start(id: String, edit: Boolean, save: Boolean) {
        val item = entries[id] ?: return
        item.show(item.row.queued(edit, save) ?: return)
        waiting.addLast(item)
        if (owner != null) pump() else try {
            checkNotNull(app.startForegroundService(Intent(app, DownloadService::class.java)))
        } catch (_: RuntimeException) {
            pauseBatch("系统限制后台下载，请回到应用后继续")
        }
    }

    fun cancel(id: String) {
        val entry = entries[id] ?: return
        if (waiting.remove(entry)) fail(entry, null)
        else if (entry.row.phase == Phase.PARSING || entry.row.phase == Phase.RUNNING) {
            entry.stopped = null
            entry.job?.cancel()
        }
    }

    fun remove(id: String) {
        val entry = entries[id] ?: return
        if (entry.row.active) return
        entries.remove(id)
        mutable.value = mutable.value.filterNot { it.id == id }
        if (entry.row.phase in setOf(Phase.PREVIEW, Phase.AVAILABLE, Phase.PAUSED)) {
            scope.launch(Dispatchers.IO) { entry.dir.deleteRecursively() }
        }
    }

    fun forget(item: SavedDownload) {
        history.remove(item)
        saved.value = saved.value.filterNot { it.id == item.id }
    }

    fun retry(id: String) {
        val entry = entries[id] ?: return
        if (entry.row.phase !in setOf(Phase.ERROR, Phase.CANCELLED, Phase.PAUSED)) return
        remove(id)
        preview(entry.url)
    }

    fun attach(service: DownloadService, id: Int) {
        owner = service
        startId = id
        pump()
    }

    fun detached(service: DownloadService, timeout: Boolean = false) {
        if (owner == service || owner == null) {
            pauseBatch(if (timeout) "系统后台下载时长已用完" else "后台下载已中断")
        }
    }

    private fun pauseBatch(reason: String) {
        owner = null
        completed = 0
        failures = 0
        paused = 0
        if (waiting.isNotEmpty()) {
            waiting.forEach { it.row = it.row.interrupted(reason) }
            waiting.clear()
            mutable.value = entries.values.map { it.row }.asReversed()
        }
        current?.apply {
            if (job?.isActive == true) {
                stopped = reason
                job?.cancel()
            }
        }
    }

    private fun pump() {
        val service = owner ?: return
        if (current != null) return
        val item = waiting.removeFirstOrNull()
        if (item == null) {
            owner = null
            service.finishBatch(startId, completed, failures, paused)
            completed = 0
            failures = 0
            paused = 0
            return
        }
        current = item
        item.stopped = null
        item.show(item.row.copy(phase = Phase.RUNNING, note = "正在连接"))
        item.job = scope.launch {
            try { runAttempt(item, true) } finally {
                if (item.stopped == null) {
                    when (item.row.phase) {
                        Phase.ERROR -> failures++
                        Phase.PAUSED -> paused++
                        Phase.SAVED, Phase.AVAILABLE -> completed++
                        else -> Unit
                    }
                }
                current = null
                pump()
            }
        }
    }

    private suspend fun runAttempt(entry: Entry, transfer: Boolean) {
        try {
            startup.await()
            if (transfer) download(entry) else previews.withPermit { parse(entry) }
        } catch (problem: Throwable) {
            if (entry.row.phase == Phase.AVAILABLE || entry.row.phase == Phase.SAVED) return
            val pauseReason = entry.stopped ?: (problem as? LinkFailure)?.takeIf { it.retryTransfer }?.hint
            if (transfer && pauseReason != null) {
                entry.show(entry.row.interrupted(pauseReason))
                return
            }
            val hint = when (problem) {
                is CancellationException -> null
                is LinkFailure -> problem.hint
                is ConversionError -> problem.message
                is LinkageError -> "当前设备无法加载媒体组件"
                else -> "无法处理文件，请检查可用空间或更换链接"
            }
            fail(entry, hint)
        }
    }

    private fun fail(entry: Entry, hint: String?) {
        entry.show(entry.row.copy(phase = if (hint == null) Phase.CANCELLED else Phase.ERROR,
            note = hint ?: "已取消", progress = null))
        scope.launch(Dispatchers.IO) { entry.dir.deleteRecursively() }
    }

    private suspend fun parse(entry: Entry) {
        val row = withContext(Dispatchers.IO) {
            check(entry.dir.mkdirs())
            val result = kernel.invoke("preview", entry.url, entry.dir)
            check(result.getString("event") == "preview")
            val details = buildList {
                add(result.getString("source"))
                result.optString("ext").takeIf { it.isNotBlank() }?.let { add(it.uppercase()) }
                val w = result.optInt("width")
                val h = result.optInt("height")
                if (w > 0 && h > 0) add("$w × $h")
                val seconds = result.optInt("duration")
                if (seconds > 0) add("%d:%02d".format(seconds / 60, seconds % 60))
                val size = result.optLong("size")
                if (size > 0) add("约 %.2f MB".format(size / 1048576.0))
                if (result.optBoolean("separate")) add("将合并音轨")
                if (result.optBoolean("silent")) add("无音轨")
            }
            entry.row.copy(phase = Phase.PREVIEW, title = result.getString("title").filterNot { it.isISOControl() }.take(180),
                details = details.joinToString(" · "), cover = readCover(File(entry.dir, "cover")), note = "")
        }
        entry.show(row)
    }

    private fun readCover(file: File): Bitmap? {
        if (!file.isFile) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        val side = maxOf(options.outWidth, options.outHeight)
        if (side !in 1..16000) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (side / options.inSampleSize > 480) options.inSampleSize *= 2
        return BitmapFactory.decodeFile(file.path, options)
    }

    private suspend fun download(entry: Entry) = withContext(Dispatchers.IO) {
        val dir = entry.dir
        val row = entry.row
        val result = kernel.invoke("download", entry.url, dir) { data ->
            val total = data.optLong("total")
            val bytes = data.optLong("pos")
            val index = data.optInt("channel")
            val progress = if (total > 0) (index + (bytes.toFloat() / total).coerceIn(0f, 1f)) / data.optInt("tracks", 1) else null
            scope.launch {
                if (entry.row.phase == Phase.RUNNING && entry.row.note != "正在校验文件") {
                    entry.show(row.copy(note = if (index > 0) "下载音轨" else "下载素材", progress = progress, bytes = bytes))
                }
            }
        }
        check(result.getString("event") == "ready")
        var ext = result.getString("ext")
        var file = File(dir, "video")
        val separate = result.optBoolean("separate")
        if (separate || ext == "ts") {
            withContext(Dispatchers.Main) { entry.show(row.copy(note = if (separate) "正在合并音视频" else "正在封装视频")) }
            val dest = File(dir, "remux.mp4")
            if (dest.exists()) check(dest.delete())
            val args = listOf("-hide_banner", "-v", "error", "-nostdin") + GifCommands.localOptions + listOf("-i", file.path) +
                (if (separate) GifCommands.localOptions + listOf("-i", File(dir, "audio").path) else emptyList()) +
                listOf("-map", "0:V:0", "-map", if (separate) "1:a:0" else "0:a:0?", "-c", "copy", "-movflags", "+faststart", dest.path)
            NativeVideo.encode(args)
            file = dest
            ext = "mp4"
        }
        withContext(Dispatchers.Main) { entry.show(row.copy(note = "正在校验文件")) }
        val mime = when (ext) {
            "gif" -> "image/gif"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "ogv" -> "video/ogg"
            "flv" -> "video/x-flv"
            else -> throw LinkFailure("暂不支持该文件类型")
        }
        val info = GifEngine.probe(file)
        val name = files.newName(row.title.removeSuffix(".$ext") + ".source", ext)
        val local = Local(file, name, info)
        val pending = if (row.save) files.insertOriginal(name, mime) else null
        try {
            if (pending != null) {
                File(dir, "pending").writeText(pending.toString())
                withContext(Dispatchers.Main) { entry.show(row.copy(note = "正在保存原文件")) }
                files.copyToPending(file, pending)
            }
            currentCoroutineContext().ensureActive()
            // Once MediaStore has published, cancellation cannot turn a committed file into a retry.
            withContext(NonCancellable) {
                val original = pending?.let { uri ->
                    files.publish(uri)
                    SavedDownload(uri, row.title, name, mime, file.length(), info.width, info.height,
                        info.durationMs, System.currentTimeMillis()).also(history::add)
                }
                dir.listFiles()?.filterNot { row.edit && it == file }?.forEach { it.deleteRecursively() }
                if (!row.edit) dir.delete()
                withContext(Dispatchers.Main) {
                    if (original != null) saved.value = listOf(original) + saved.value.filterNot { it.id == original.id }
                    if (row.edit) entry.video = local
                    entry.show(row.copy(phase = if (row.edit) Phase.AVAILABLE else Phase.SAVED,
                        note = if (row.edit) "已下载，等待编辑" else "原文件已保存",
                        bytes = if (row.edit) file.length() else 0))
                    if (!row.edit) remove(row.id)
                }
            }
        } catch (failure: Throwable) {
            if (pending != null) files.discardPending(pending)
            throw failure
        }
    }

    suspend fun openEditor(id: String, queue: ConversionQueue): String? {
        val entry = entries[id] ?: return null
        val media = entry.video ?: return null
        if (entry.row.phase != Phase.AVAILABLE) return null
        entry.show(entry.row.copy(phase = Phase.IMPORTING, note = "正在导入"))
        return withContext(NonCancellable) {
            try {
                val videoId = queue.takeDownload(media.file, media.name, media.info)
                entry.video = null
                entry.show(entry.row.copy(phase = Phase.SAVED, note = "已导入创作", cover = null))
                remove(id)
                scope.launch(Dispatchers.IO) { entry.dir.deleteRecursively() }
                videoId
            } catch (_: Exception) {
                entry.show(entry.row.copy(phase = Phase.AVAILABLE, note = "导入失败，可重新打开"))
                null
            }
        }
    }
}
