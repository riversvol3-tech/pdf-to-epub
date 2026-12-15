package com.rivers.pdf2epub

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

enum class Kind { Switch, Choice, Action }

class SettingEntry(
    val key: String, val title: String, val desc: String, val tab: String, val kind: Kind,
    val choices: List<Pair<String, String>> = emptyList(), val def: String = "",
)

// One list for the whole Settings screen. Every new setting goes in here, so search finds it.
val allSettings = listOf(
    SettingEntry("theme", "Theme", "Light, dark, or follow the phone", "look", Kind.Choice,
        listOf("system" to "System", "light" to "Light", "dark" to "Dark"), "system"),
    SettingEntry("amoled", "AMOLED black", "Pure black background in the dark theme", "look", Kind.Switch, def = "0"),
    SettingEntry("accent", "Accent colour", "Colour of selected items and buttons", "look", Kind.Choice,
        listOf("sky" to "Sky", "mint" to "Mint", "amber" to "Amber", "rose" to "Rose", "violet" to "Violet"), "sky"),
    SettingEntry("reset_tabs", "Reset every tab order",
        "Press and hold any row of tabs to put the tabs in your own order.", "look", Kind.Action),
    SettingEntry("headings", "Detect headings", "Text printed bigger than the rest becomes a heading in the book", "convert", Kind.Switch, def = "1"),
    SettingEntry("dehyph", "Join split words", "Join a word that was split with a hyphen at the end of a line", "convert", Kind.Switch, def = "1"),
    SettingEntry("drop_numbers", "Remove page numbers", "Leave out lines that only hold a page number", "convert", Kind.Switch, def = "1"),
    SettingEntry("cover", "Cover from first page", "Use the first page of the PDF as the book cover", "convert", Kind.Switch, def = "1"),
    SettingEntry("auto_open", "Open after converting", "When one file finishes, open it in your EPUB reader", "convert", Kind.Switch, def = "0"),
)

val tabLabels = mapOf("look" to "Look", "convert" to "Convert", "about" to "About")

fun searchSettings(q: String): List<SettingEntry> {
    val s = q.trim().lowercase()
    if (s.isEmpty()) return emptyList()
    return allSettings.filter { e -> listOf(e.title, e.desc).any { it.lowercase().contains(s) } }
}

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    var tab by remember { mutableStateOf("look") }
    var query by remember { mutableStateOf("") }
    var flash by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val tabs = listOf(
        TabItem("look", "Look", Icons.Filled.Star),
        TabItem("convert", "Convert", Icons.Filled.Build),
        TabItem("about", "About", Icons.Filled.Info),
    )
    val results = searchSettings(query)
    val rows = allSettings.filter { it.tab == tab }

    LaunchedEffect(flash, tab) {
        val f = flash
        if (f != null) {
            val idx = rows.indexOfFirst { it.key == f }
            if (idx >= 0) listState.animateScrollToItem(idx)
            delay(1100)
            flash = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Settings", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        OutlinedTextField(
            query, { query = it },
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            singleLine = true,
            placeholder = { Text("Search settings") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, "Clear") }
            },
        )
        TabStrip("settings_tabs", tabs, tab, { tab = it }, Modifier.padding(horizontal = 4.dp, vertical = 4.dp))

        if (query.isNotBlank()) {
            if (results.isEmpty()) {
                Text("No settings found", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(results, key = { it.key }) { e ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                (tabLabels[e.tab] ?: e.tab) + " › " + e.title,
                                Modifier.padding(start = 16.dp, top = 8.dp), fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            SettingRow(e, false)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                OutlinedButton(onClick = { tab = e.tab; query = ""; flash = e.key }) { Text("Show") }
                            }
                        }
                    }
                }
            }
        } else if (tab == "about") {
            AboutBody()
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                items(rows, key = { it.key }) { e -> SettingRow(e, flash == e.key) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingRow(e: SettingEntry, flash: Boolean) {
    val ctx = LocalContext.current
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth()
            .background(if (flash) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        when (e.kind) {
            Kind.Switch -> SwitchRow(e.title, e.desc, Prefs.bool(e.key, e.def == "1")) { Prefs.setBool(e.key, it) }
            Kind.Choice -> {
                Text(e.title, fontSize = 15.sp)
                Text(e.desc, fontSize = 12.sp, color = sub)
                FlowRow(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    e.choices.forEach { (v, label) -> Pill(label, Prefs.str(e.key, e.def) == v) { Prefs.setStr(e.key, v) } }
                }
            }
            Kind.Action -> {
                Text(e.title, fontSize = 15.sp)
                Text(e.desc, fontSize = 12.sp, color = sub)
                OutlinedButton(
                    onClick = {
                        resetAllTabOrders()
                        Toast.makeText(ctx, "Tab order reset", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Reset") }
            }
        }
    }
}

@Composable
fun AboutBody() {
    val ctx = LocalContext.current
    val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "" }
    val sub = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("PDF to EPUB", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text("Version $ver", color = sub, fontSize = 13.sp)
        Text("Converts PDF files to EPUB books on your phone. Nothing is uploaded. Books are saved in Downloads/PDF to EPUB.")
        Text("Limits", fontWeight = FontWeight.SemiBold)
        Text(
            "Text mode reads the real text of the PDF. Tables, columns, formulas and Arabic or other right to left text can come out in the wrong order. Page images mode keeps the exact look instead.",
            fontSize = 13.sp, color = sub,
        )
        Text(
            "Scanned PDFs have no text. Use Page images for them. There is no text recognition (OCR).",
            fontSize = 13.sp, color = sub,
        )
        Text("Keep the app open while a big book converts.", fontSize = 13.sp, color = sub)
    }
}
