package com.rivers.pdf2epub

import android.content.Intent
import android.graphics.Color as AColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (savedInstanceState == null) handleIntent(intent)
        setContent { App() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** A PDF opened or shared from another app is added to the list. */
    @Suppress("DEPRECATION")
    private fun handleIntent(i: Intent?) {
        val u: Uri? = when (i?.action) {
            Intent.ACTION_VIEW -> i?.data
            Intent.ACTION_SEND -> i?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            else -> null
        }
        if (u != null) Queue.add(applicationContext, listOf(u))
    }

    @Composable
    private fun App() {
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            for (u in uris) {
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) {}
            }
            Queue.add(applicationContext, uris)
        }
        val theme = Prefs.str("theme", "system")
        val dark = when (theme) {
            "light" -> false
            "dark" -> true
            else -> isSystemInDarkTheme()
        }
        val accent = accentColor(Prefs.str("accent", "sky"))
        SideEffect {
            val style = if (dark) SystemBarStyle.dark(AColor.TRANSPARENT) else SystemBarStyle.light(AColor.TRANSPARENT, AColor.TRANSPARENT)
            enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        }
        AppTheme(dark, accent, Prefs.bool("amoled", false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                // Back always returns to the screen before, never jumps elsewhere.
                val stack = remember { mutableStateListOf("main") }
                BackHandler(enabled = stack.size > 1) { stack.removeAt(stack.lastIndex) }
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    if (stack.last() == "settings") {
                        SettingsScreen(onBack = { stack.removeAt(stack.lastIndex) })
                    } else {
                        MainScreen(
                            onPick = { picker.launch(arrayOf("application/pdf")) },
                            onSettings = { if (stack.last() != "settings") stack.add("settings") },
                        )
                    }
                }
            }
        }
    }
}
