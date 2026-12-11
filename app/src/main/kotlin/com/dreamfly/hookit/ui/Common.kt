package com.dreamfly.hookit.ui

import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.core.AppProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton

/* ------------------------------------------------------------------------------------------
 * Application icons
 * ---------------------------------------------------------------------------------------- */

private val iconLoader = Dispatchers.IO.limitedParallelism(4)
private val icons = object : LruCache<String, ImageBitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

/** Launcher icon loaded off the main thread and cached by package, version, size and locale. */
@Composable
internal fun AppIcon(pkg: String, label: String, version: Long, size: Dp = 46.dp, installed: Boolean = true) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx().coerceIn(32, 256) }
    val config = LocalConfiguration.current
    val bitmap = if (installed) {
        val iconKey = remember(pkg, version, px, config) {
            "$pkg:$version:$px:${config.uiMode}:${config.locales.toLanguageTags()}"
        }
        key(iconKey) {
            produceState<ImageBitmap?>(icons.get(iconKey)) {
                if (value == null) value = withContext(iconLoader) {
                    icons.get(iconKey) ?: runCatching {
                        context.packageManager.getApplicationIcon(pkg).toBitmap(px, px).asImageBitmap()
                            .also { icons.put(iconKey, it) }
                    }.getOrNull()
                }
            }.value
        }
    } else null
    if (bitmap != null) {
        Image(bitmap, null, Modifier.size(size))
    } else {
        Box(Modifier.size(size).clip(RoundedCornerShape(size * .28f)).background(HStyle.colors.softAccent),
            contentAlignment = Alignment.Center) {
            val initial = label.ifBlank { pkg }.let { it.take(it.offsetByCodePoints(0, if (it.isEmpty()) 0 else 1)) }
            HText(initial, size = (size.value * .42f).toInt(), weight = FontWeight.SemiBold, color = HStyle.colors.accent)
        }
    }
}

/* ------------------------------------------------------------------------------------------
 * Brand
 * ---------------------------------------------------------------------------------------- */

/** The Hookit mark: an accent squircle carrying the "H" hook stroke. */
@Composable
internal fun BrandMark(modifier: Modifier = Modifier) {
    val palette = HStyle.colors
    val top = lerp(palette.accentFill, androidx.compose.ui.graphics.Color.White, .18f)
    Canvas(modifier) {
        val s = size.minDimension
        drawRoundRect(Brush.linearGradient(listOf(top, palette.accentFill), Offset.Zero, Offset(s, s)),
            cornerRadius = CornerRadius(s * .3f))
        val stroke = Stroke(s * .1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(s * .32f, s * .27f); lineTo(s * .32f, s * .73f)
            moveTo(s * .68f, s * .27f); lineTo(s * .68f, s * .6f)
            cubicTo(s * .68f, s * .76f, s * .5f, s * .78f, s * .44f, s * .66f)
            moveTo(s * .32f, s * .5f); lineTo(s * .6f, s * .5f)
        }, palette.onAccent, style = stroke)
    }
}

/* ------------------------------------------------------------------------------------------
 * Profile gate
 * ---------------------------------------------------------------------------------------- */

/** True when the controller's selected profile can back an app-scoped page for [pkg]. */
internal fun ManagerController.profileFor(pkg: String?): AppProfile? =
    profile?.takeIf { !initializing && pkg != null && it.packageName == pkg }

/**
 * Shows an app-scoped page only while its profile is the selected one. Distinguishes an active
 * read from an app that disappeared while the screen state was saved.
 */
@Composable
internal fun ProfileGate(
    c: ManagerController, pkg: String?, title: String, onBack: () -> Unit,
    content: @Composable (AppProfile) -> Unit,
) {
    val profile = c.profileFor(pkg)
    if (profile != null) {
        content(profile)
        return
    }
    HPage(title, onBack = onBack) {
        item {
            if (c.initializing || c.loadingApps || (pkg != null && c.selectedPackage != pkg)) {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    HSpinner(size = 28.dp)
                    HText("正在读取应用配置…", muted = true, size = 14)
                }
            } else Column {
                HEmptyState(if (pkg != null && !c.isInstalled(pkg) && c.appsError == null)
                    "找不到这个应用，可能已经卸载。" else "暂时无法读取这个应用的配置。", HIcons.Info)
                HButton("返回上一页", style = HButtonStyle.SECONDARY, onClick = onBack)
            }
        }
    }
}

/* ------------------------------------------------------------------------------------------
 * App header used by detail pages
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun AppHeaderCard(
    pkg: String, label: String, version: Long, lines: List<String>, status: Pair<String, Tone>?,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
) {
    HCard {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AppIcon(pkg, label, version, 56.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                HText(label, size = 19, weight = FontWeight.SemiBold, maxLines = 2)
                lines.filter(String::isNotBlank).forEach { HText(it, size = 13, muted = true, maxLines = 2) }
                if (status != null) {
                    Spacer(Modifier.height(2.dp))
                    HTag(status.first, status.second)
                }
            }
        }
        footer?.invoke(this)
    }
}

/* ------------------------------------------------------------------------------------------
 * Notice toast
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun BoxScope.NoticeHost(text: String, onDismiss: () -> Unit) {
    val palette = HStyle.colors
    val shown = rememberLatest(text.takeIf(String::isNotBlank))
    val barPadding = PaddingValues(bottom = LocalPageBottomPadding.current)
    AnimatedVisibility(
        visible = text.isNotBlank(),
        modifier = Modifier.align(Alignment.BottomCenter)
            .padding(barPadding).consumeWindowInsets(barPadding)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)).padding(16.dp),
        enter = if (HStyle.reducedMotion) EnterTransition.None else slideInVertically { it / 2 } + fadeIn(),
        exit = if (HStyle.reducedMotion) ExitTransition.None else slideOutVertically { it / 2 } + fadeOut(),
    ) {
        Row(
            Modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(20.dp))
                .background(if (palette.dark) palette.inset else palette.ink.copy(alpha = .88f))
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HText(shown.orEmpty(), Modifier.weight(1f, fill = false).padding(vertical = 10.dp), size = 14,
                color = if (palette.dark) palette.ink else palette.background, maxLines = 4)
            IconButton(onClick = onDismiss) {
                Icon(HIcons.Close, "关闭提示", Modifier.size(18.dp),
                    tint = if (palette.dark) palette.secondary else palette.background.copy(alpha = .7f))
            }
        }
    }
}
