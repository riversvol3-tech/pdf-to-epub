package com.rivers.pdf2epub

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

enum class JobState { Waiting, Running, Done, Failed, Cancelled }

class ConvJob(val uri: Uri, val name: String) {
    val id = System.nanoTime()
    var state by mutableStateOf(JobState.Waiting)
    var stage by mutableStateOf("")
    var pageNow by mutableIntStateOf(0)
    var pageTotal by mutableIntStateOf(0)
    var progress by mutableFloatStateOf(0f)
    var message by mutableStateOf("")
    var outUri by mutableStateOf<Uri?>(null)
    var outName by mutableStateOf("")
    var log by mutableStateOf("")
    var noText by mutableStateOf(false)
    var modeOverride: String? = null

    @Volatile
    var cancelled = false
}

data class Opts(
    val mode: String,
    val width: Int,
    val quality: Int,
    val splitPages: Int,
    val useOutline: Boolean,
    val headings: Boolean,
    val dehyph: Boolean,
    val dropNumbers: Boolean,
    val cover: Boolean,
    val title: String,
    val author: String,
    val lang: String,
)

/** App-wide queue: lives outside the screen, so a turn of the phone does not stop a conversion. */
object Queue {
    val jobs = mutableStateListOf<ConvJob>()
    var running by mutableStateOf(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun nameOf(ctx: Context, uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0) ?: "book.pdf"
            }
        } catch (e: Exception) {
        }
        return uri.lastPathSegment ?: "book.pdf"
    }

    fun add(ctx: Context, uris: List<Uri>) {
        for (u in uris) {
            if (jobs.any { it.uri == u && it.state != JobState.Done }) continue
            jobs.add(ConvJob(u, nameOf(ctx, u)))
        }
    }

    fun friendly(e: Throwable): String = when {
        e is NoText -> "No readable text found. This PDF may be scanned. Use Page images instead."
        e is com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException || e is SecurityException ->
            "This PDF is password protected."
        e is OutOfMemoryError -> "Out of memory. Try Page images with a smaller page width."
        else -> "${e.javaClass.simpleName}: ${e.message ?: "no details"}"
    }

    /** Full details of a failure, so it can be read, copied or sent. */
    private fun buildLog(app: Context, j: ConvJob, o: Opts, e: Throwable): String {
        val ver = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (x: Exception) { "?" }
        return "PDF to EPUB $ver\nAndroid ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}\n" +
            "File: ${j.name}\nMode: ${o.mode}\nStage: ${j.stage}\nPage: ${j.pageNow} / ${j.pageTotal}\n" +
            "Error: ${friendly(e)}\n\n" + android.util.Log.getStackTraceString(e)
    }

    fun retryAsImages(app: Context, j: ConvJob, base: Opts) {
        j.modeOverride = "images"
        j.noText = false
        j.cancelled = false
        j.message = ""
        j.log = ""
        j.progress = 0f
        j.state = JobState.Waiting
        if (!running) start(app, base)
    }

    fun start(app: Context, base: Opts) {
        if (running) return
        val todo = jobs.filter { it.state == JobState.Waiting }
        if (todo.isEmpty()) return
        running = true
        val opts = if (todo.size == 1) base else base.copy(title = "", author = "")
        scope.launch {
            try {
                for (j in todo) {
                    if (j.cancelled) {
                        j.state = JobState.Cancelled
                        continue
                    }
                    j.state = JobState.Running
                    j.progress = 0f
                    val jo = j.modeOverride?.let { opts.copy(mode = it) } ?: opts
                    try {
                        val r = Converter.convert(app, j, jo)
                        j.outUri = r.uri
                        j.outName = r.name
                        j.progress = 1f
                        j.state = JobState.Done
                        if (todo.size == 1 && Prefs.bool("auto_open", false)) {
                            try { openEpub(app, r.uri) } catch (e: Exception) {}
                        }
                    } catch (e: Cancelled) {
                        j.state = JobState.Cancelled
                    } catch (e: Throwable) {
                        j.message = friendly(e)
                        j.noText = e is NoText
                        j.log = buildLog(app, j, jo, e)
                        j.state = JobState.Failed
                    }
                }
            } finally {
                running = false
            }
        }
    }
}
