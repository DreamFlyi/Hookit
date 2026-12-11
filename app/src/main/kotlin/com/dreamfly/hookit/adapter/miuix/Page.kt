package com.dreamfly.hookit.adapter.miuix

import com.dreamfly.hookit.R

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** Maximum readable column on tablets; phones use the full width with a 16 dp gutter. */
val PageMaxWidth = 840.dp

/**
 * A HyperOS page: collapsing large title, back affordance, actions, and one lazy column with the
 * Miuix rubber-band overscroll. Every screen in the manager is built on it.
 */
@Composable
fun HPage(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    spacing: Dp = 12.dp,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val palette = HStyle.colors
    val reduced = HStyle.reducedMotion
    val direction = LocalLayoutDirection.current
    val gutter = if (LocalWideLayout.current) 24.dp else 16.dp
    val scroll = MiuixScrollBehavior()
    Scaffold(
        containerColor = palette.background,
        popupHost = {},
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        topBar = {
            TopAppBar(
                title = title, subtitle = subtitle.orEmpty(),
                color = palette.background, titleColor = palette.ink, largeTitleColor = palette.ink,
                subtitleColor = palette.secondary,
                navigationIcon = {
                    if (onBack != null) {
                        val label = stringResource(R.string.back_action)
                        IconButton(onClick = onBack, modifier = Modifier.padding(start = gutter)
                            .semantics { contentDescription = label }) {
                            Icon(HIcons.Back, contentDescription = null, tint = palette.ink)
                        }
                    }
                },
                actions = {
                    Row(Modifier.padding(end = gutter), verticalAlignment = Alignment.CenterVertically) { actions() }
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        val bottom = pageBottomInset(padding.calculateBottomPadding())
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = PageMaxWidth).fillMaxHeight()
                    .then(if (reduced) Modifier else Modifier.overScrollVertical())
                    .scrollEndHaptic()
                    .nestedScroll(scroll.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = gutter + padding.calculateStartPadding(direction),
                    end = gutter + padding.calculateEndPadding(direction),
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = bottom + 20.dp,
                ),
                overscrollEffect = if (reduced) rememberOverscrollEffect() else null,
                verticalArrangement = Arrangement.spacedBy(spacing),
                content = content,
            )
        }
    }
}
