package com.dreamfly.hookit

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.LocalStore
import com.dreamfly.hookit.ui.rememberAccentPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LicensesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var appearance by remember { mutableStateOf(Appearance.SYSTEM) }
            LaunchedEffect(Unit) {
                appearance = withContext(Dispatchers.IO) {
                    runCatching {
                        Appearance.valueOf(LocalStore(this@LicensesActivity).prefs.getString("appearance", "SYSTEM")!!)
                    }.getOrDefault(Appearance.SYSTEM)
                }
            }
            val accents = rememberAccentPreference()
            HookitTheme(appearance, accentRgb = accents.rgb) {
                val dark = HStyle.colors.dark
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
                    }
                }
                var paragraphs by remember { mutableStateOf<List<String>?>(null) }
                var failed by remember { mutableStateOf(false) }
                var attempt by remember { mutableIntStateOf(0) }
                LaunchedEffect(attempt) {
                    failed = false
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            assets.open("GPLv3").bufferedReader().use { it.readText() }
                                .replace("\r\n", "\n").split(Regex("\n\\s*\n"))
                        }
                    }
                    result.onSuccess { paragraphs = it }
                        .onFailure { failed = true }
                }
                HPage("GPLv3",
                    subtitle = "The GNU General Public License v3.0",
                    onBack = { finish() }) {
                    when {
                        failed -> item(key = "failed") {
                            HBanner("暂时无法读取许可证文件，请重试。", Tone.WARNING, action = "重新读取", onAction = { attempt++ })
                        }
                        paragraphs == null -> item(key = "loading") {
                            Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { HSpinner(size = 28.dp) }
                        }
                        else -> items(paragraphs.orEmpty()) { paragraph ->
                            HCard { HCardBody { SelectionContainer { HText(paragraph, size = 13) } } }
                        }
                    }
                }
            }
        }
    }
}
