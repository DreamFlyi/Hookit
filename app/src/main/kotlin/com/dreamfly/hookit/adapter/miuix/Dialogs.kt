package com.dreamfly.hookit.adapter.miuix

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.window.WindowBottomSheet
import top.yukonga.miuix.kmp.window.WindowDialog
import kotlin.math.roundToInt

/**
 * Miuix measures the body in the space left after the title, summary, window insets and keyboard.
 * Keep [show] and the dialog data separate so the exit can render the last content (see [rememberLatest]).
 */
@Composable
fun HDialog(
    show: Boolean, title: String, onDismiss: () -> Unit, summary: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    WindowDialog(
        show = show, title = title, summary = summary,
        backgroundColor = HStyle.colors.surface,
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
    }
}

/**
 * HyperOS bottom sheet for long forms and task progress. [dismissible] = false keeps it open
 * against drag, outside taps and back while a task must not be abandoned silently.
 */
@Composable
fun HSheet(
    show: Boolean, title: String, onDismiss: () -> Unit, dismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    WindowBottomSheet(
        show = show, title = title,
        backgroundColor = HStyle.colors.surface,
        allowDismiss = dismissible,
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
    }
}

/** An RGB channel slider; TalkBack reads the channel label, colour is never the only cue. */
@Composable
fun HColorChannel(label: String, value: Int, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    Slider(
        value = value.toFloat(), onValueChange = { onChange(it.roundToInt().coerceIn(0, 255)) },
        modifier = modifier.semantics { contentDescription = label }, valueRange = 0f..255f,
    )
}
