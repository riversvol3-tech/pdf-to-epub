package com.rivers.pdf2epub

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun buildOpts(title: String, author: String, lang: String) = Opts(
    mode = Prefs.str("mode", "text"),
    width = Prefs.int("img_width", 1400),
    quality = Prefs.int("img_quality", 80),
    splitPages = Prefs.int("split_pages", 10),
    useOutline = Prefs.bool("use_outline", true),
    headings = Prefs.bool("headings", true),
    dehyph = Prefs.bool("dehyph", true),
    dropNumbers = Prefs.bool("drop_numbers", true),
    cover = Prefs.bool("cover", true),
    title = title, author = author, lang = lang,
)

@Composable
fun MainScreen(onPick: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf("mode") }
    var title by remember { mutableStateOf("") }
    var author by remember { mutableStateOf("") }
    var bookLang by remember { mutableStateOf("auto") }
    val waiting = Queue.jobs.count { it.state == JobState.Waiting }
    val sub = MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("PDF to EPUB", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (Queue.jobs.isEmpty()) {
                Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Convert PDF books to EPUB", fontSize = 18.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Pick one or more PDF files. Books are saved in Downloads/PDF to EPUB. Nothing is uploaded.",
                        fontSize = 13.sp, color = sub, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(18.dp))
                    Button(onClick = onPick) { Text("Choose PDFs") }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(Queue.jobs, key = { it.id }) { j ->
                        JobCard(j) { Queue.retryAsImages(ctx.applicationContext, j, buildOpts(title, author, bookLang)) }
                    }
                }
            }
        }
        HorizontalDivider(color = sub.copy(alpha = 0.2f))

        val tabs = listOf(
            TabItem("mode", "Mode", Icons.Filled.Build),
            TabItem("chapters", "Chapters", Icons.AutoMirrored.Filled.List),
            TabItem("book", "Book", Icons.Filled.Info),
        )
        TabbedPanel("main_opts", tabs, tab, { tab = it }) {
            when (tab) {
                "mode" -> {
                    val mode = Prefs.str("mode", "text")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Text (reflowable)", mode == "text") { Prefs.setStr("mode", "text") }
                        Pill("Page images", mode == "images") { Prefs.setStr("mode", "images") }
                    }
                    Text(
                        if (mode == "text") "Real text that adapts to the screen. Best for books. Scanned PDFs need Page images."
                        else "Each page becomes a picture, so it looks exactly like the PDF. Text cannot be resized.",
                        fontSize = 12.sp, color = sub,
                    )
                    if (mode == "images") {
                        LabeledSlider(
                            "Page width", Prefs.int("img_width", 1400).toFloat(), 800f..2000f,
                            { Prefs.setInt("img_width", it.toInt()) }, display = { "${it.toInt()} px" }, reset = 1400f,
                        )
                        LabeledSlider(
                            "JPEG quality", Prefs.int("img_quality", 80).toFloat(), 50f..95f,
                            { Prefs.setInt("img_quality", it.toInt()) }, display = { "${it.toInt()}" }, reset = 80f,
                        )
                    }
                }
                "chapters" -> {
                    SwitchRow(
                        "Use the PDF bookmarks as chapters", "If the PDF has no bookmarks, the book is split by pages.",
                        Prefs.bool("use_outline", true),
                    ) { Prefs.setBool("use_outline", it) }
                    LabeledSlider(
                        "Pages per part (when split by pages)", Prefs.int("split_pages", 10).toFloat(), 1f..100f,
                        { Prefs.setInt("split_pages", it.toInt()) }, display = { "${it.toInt()}" }, reset = 10f,
                    )
                }
                else -> {
                    Text(
                        if (waiting == 1) "Used for the one file waiting. Empty means the PDF's own title and author."
                        else "Used only when converting one file. Otherwise taken from each PDF.",
                        fontSize = 12.sp, color = sub,
                    )
                    OutlinedTextField(
                        title, { title = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Title") },
                    )
                    OutlinedTextField(
                        author, { author = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Author") },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Auto language", bookLang == "auto") { bookLang = "auto" }
                        Pill("English", bookLang == "en") { bookLang = "en" }
                        Pill("Arabic", bookLang == "ar") { bookLang = "ar" }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onPick, modifier = Modifier.weight(1f)) { Text("Add PDFs") }
            Button(
                onClick = {
                    Queue.start(ctx.applicationContext, buildOpts(title, author, bookLang))
                },
                enabled = waiting > 0 && !Queue.running,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (Queue.running) "Converting..." else if (waiting > 0) "Convert ($waiting)" else "Convert")
            }
        }
    }
}

@Composable
fun JobCard(j: ConvJob, onRetryImages: () -> Unit) {
    val ctx = LocalContext.current
    var showLog by remember { mutableStateOf(false) }
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(j.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            IconButton(onClick = {
                if (j.state == JobState.Running) j.cancelled = true else Queue.jobs.remove(j)
            }) { Icon(Icons.Filled.Close, if (j.state == JobState.Running) "Cancel" else "Remove") }
        }
        when (j.state) {
            JobState.Waiting -> Text("Waiting", fontSize = 12.sp, color = sub)
            JobState.Running -> {
                val pages = if (j.pageTotal > 0 && j.pageNow > 0) "  ${j.pageNow} / ${j.pageTotal}" else ""
                Text(j.stage + pages, fontSize = 12.sp, color = sub)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { j.progress }, modifier = Modifier.fillMaxWidth())
            }
            JobState.Done -> {
                Text("Saved in Downloads/PDF to EPUB as ${j.outName}", fontSize = 12.sp, color = sub)
                Row {
                    TextButton(onClick = { j.outUri?.let { openEpub(ctx, it) } }) { Text("Open") }
                    TextButton(onClick = {
                        try { j.outUri?.let { shareEpub(ctx, it) } } catch (e: Exception) {
                            Toast.makeText(ctx, "Cannot share this file", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("Share") }
                }
            }
            JobState.Failed -> {
                Text("Failed: ${j.message}", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                Row {
                    TextButton(onClick = { showLog = true }) { Text("Show log") }
                    if (j.noText) TextButton(onClick = onRetryImages) { Text("Retry as Page images") }
                }
                if (showLog) LogDialog(j.name, j.log) { showLog = false }
            }
            JobState.Cancelled -> Text("Cancelled", fontSize = 12.sp, color = sub)
        }
    }
}

@Composable
fun LogDialog(name: String, text: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Log: $name", fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            SelectionContainer {
                Text(
                    text, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    clip.setText(AnnotatedString(text))
                    Toast.makeText(ctx, "Log copied", Toast.LENGTH_SHORT).show()
                }) { Text("Copy") }
                TextButton(onClick = {
                    val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, text)
                    ctx.startActivity(android.content.Intent.createChooser(i, null))
                }) { Text("Share") }
            }
        },
    )
}
