package com.dreamfly.hookit.adapter.miuix

import com.dreamfly.hookit.R

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDefaults
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem

/** True on tablets, foldables and landscape windows: navigation moves to a side rail. */
val LocalWideLayout = staticCompositionLocalOf { false }

/** Space a page must leave at its bottom for the floating navigation it scrolls beneath. */
val LocalPageBottomPadding = staticCompositionLocalOf { 0.dp }

/**
 * The manager shell: HyperOS bottom navigation (static, floating or liquid glass) on phones and a
 * navigation rail on wide windows. Pages draw edge to edge behind the bar.
 */
@Composable
fun HookitFrame(
    tab: Int, onTab: (Int) -> Unit, showNavigation: Boolean = true,
    reduceMotion: Boolean = false, liquidGlass: Boolean = true, floatingBar: Boolean = true,
    content: @Composable () -> Unit,
) {
    val palette = HStyle.colors
    val labels = listOf(stringResource(R.string.tab_home), stringResource(R.string.tab_presets),
        stringResource(R.string.tab_apps), stringResource(R.string.tab_settings))
    val icons = listOf(HIcons.Home, HIcons.Presets, HIcons.Apps, HIcons.Settings)
    val choose: (Int) -> Unit = { if (it != tab) onTab(it) }
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.background)) {
        val wide = maxWidth >= 840.dp || (maxWidth >= 600.dp && maxHeight < maxWidth * 1.2f)
        CompositionLocalProvider(LocalWideLayout provides wide, LocalHookitReducedMotion provides reduceMotion) {
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    if (showNavigation) NavigationRail(color = palette.background) {
                        labels.forEachIndexed { index, label ->
                            NavigationRailItem(tab == index, { choose(index) }, icons[index], label)
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        CompositionLocalProvider(LocalPageBottomPadding provides 0.dp) { content() }
                    }
                }
            } else {
            val glass = floatingBar && liquidGlass && !reduceMotion && Build.VERSION.SDK_INT >= 33
            val backdrop = if (glass) rememberLayerBackdrop() else null
            val navigation = remember { MutableTransitionState(showNavigation) }
            navigation.targetState = showNavigation
            val captureBackdrop = navigation.currentState || navigation.targetState
            val items = remember(labels) { labels.mapIndexed { i, label -> GlassNavigationItem(icon = icons[i], label = label) } }
            Scaffold(
                containerColor = palette.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                popupHost = {},
                bottomBar = {
                    AnimatedVisibility(
                        visibleState = navigation,
                        enter = if (reduceMotion) fadeIn(tween(0)) else slideInVertically(tween(260)) { it } + fadeIn(tween(200)),
                        exit = if (reduceMotion) fadeOut(tween(0)) else slideOutVertically(tween(220)) { it } + fadeOut(tween(160)),
                    ) {
                        val colors = NavigationBarDefaults.navigationBarItemColors(
                            selectedContentColor = palette.accent, unselectedContentColor = palette.secondary)
                        when {
                            backdrop != null -> Box(
                                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
                                    .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassNavigationBar(items, tab, choose, backdrop,
                                    modifier = Modifier.widthIn(max = 460.dp), defaultWindowInsetsPadding = false,
                                    selectedColor = palette.accent, unselectedColor = palette.ink)
                            }
                            floatingBar -> FloatingNavigationBar(color = palette.surface) {
                                labels.forEachIndexed { index, label ->
                                    FloatingNavigationBarItem(tab == index, { choose(index) }, icons[index], label, colors = colors)
                                }
                            }
                            else -> NavigationBar(color = palette.surface) {
                                labels.forEachIndexed { index, label ->
                                    NavigationBarItem(tab == index, { choose(index) }, icons[index], label, colors = colors)
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                val backdropModifier = if (captureBackdrop && backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier
                Box(Modifier.fillMaxSize().then(backdropModifier)) {
                    CompositionLocalProvider(LocalPageBottomPadding provides padding.calculateBottomPadding()) { content() }
                }
            }
            }
        }
    }
}

/** Bottom space for scrolling content: the navigation bar, or the system bar when it is hidden. */
@Composable
fun pageBottomInset(systemBottom: Dp): Dp = maxOf(LocalPageBottomPadding.current, systemBottom)
