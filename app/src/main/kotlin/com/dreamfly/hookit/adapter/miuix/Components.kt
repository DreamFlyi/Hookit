package com.dreamfly.hookit.adapter.miuix

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/* ------------------------------------------------------------------------------------------
 * Text
 * ---------------------------------------------------------------------------------------- */

@Composable
fun HText(
    text: String, modifier: Modifier = Modifier, size: Int = 15, muted: Boolean = false,
    weight: FontWeight = FontWeight.Normal, color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE, align: TextAlign? = null,
) {
    Text(
        text, modifier,
        color = if (color != Color.Unspecified) color else if (muted) HStyle.colors.secondary else HStyle.colors.ink,
        fontSize = size.sp, lineHeight = (size * 1.4f).sp, fontWeight = weight,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis, textAlign = align,
    )
}

/** Miuix small title above a card group, with an optional trailing slot (counter, tag). */
@Composable
fun HSectionTitle(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HText(title, Modifier.weight(1f).semantics { heading() }, size = 13, weight = FontWeight.Medium,
            color = HStyle.colors.secondary)
        trailing?.invoke()
    }
}

/* ------------------------------------------------------------------------------------------
 * Surfaces
 * ---------------------------------------------------------------------------------------- */

/** A Miuix card. Rows inside own their padding; pass [padding] for free-form content. */
@Composable
fun HCard(
    modifier: Modifier = Modifier, color: Color? = null, padding: Dp = 0.dp,
    onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    val palette = HStyle.colors
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(padding),
        colors = CardDefaults.defaultColors(color = color ?: palette.surface, contentColor = palette.ink),
        pressFeedbackType = if (onClick != null && !HStyle.reducedMotion) PressFeedbackType.Sink else PressFeedbackType.None,
        showIndication = onClick != null,
        onClick = onClick,
        content = content,
    )
}

/** Free-form card content with the standard 16 dp gutter and 12 dp rhythm. */
@Composable
fun HCardBody(modifier: Modifier = Modifier, spacing: Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
}

@Composable
fun HDivider(modifier: Modifier = Modifier, inset: Dp = 16.dp) {
    HorizontalDivider(modifier.padding(horizontal = inset), color = HStyle.colors.line)
}

/** Rounded-square icon holder used at the start of list rows (HyperOS settings style). */
@Composable
fun HItemIcon(icon: ImageVector, tint: Color = HStyle.colors.accent, container: Color? = null, size: Dp = 36.dp) {
    Box(
        Modifier.padding(end = 12.dp).size(size)
            .background(container ?: tint.copy(alpha = if (HStyle.colors.dark) .18f else .11f), RoundedCornerShape(size * .32f)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, modifier = Modifier.size(size * .58f), tint = tint) }
}

/* ------------------------------------------------------------------------------------------
 * List rows (inside an HCard)
 * ---------------------------------------------------------------------------------------- */

@Composable
fun HArrowItem(
    title: String, summary: String? = null, icon: ImageVector? = null, iconTint: Color? = null,
    value: String? = null, enabled: Boolean = true, titleColor: Color? = null, onClick: (() -> Unit)?,
) {
    val palette = HStyle.colors
    ArrowPreference(
        title = title,
        titleColor = BasicComponentDefaults.titleColor(color = titleColor ?: palette.ink),
        summary = summary?.takeIf(String::isNotBlank),
        summaryColor = BasicComponentDefaults.summaryColor(color = palette.secondary),
        startAction = if (icon != null) { { HItemIcon(icon, iconTint ?: palette.accent) } } else null,
        endActions = {
            if (!value.isNullOrBlank()) HText(value, Modifier.widthIn(max = 160.dp), size = 14, muted = true,
                maxLines = 1, align = TextAlign.End)
        },
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
fun HSwitchItem(
    title: String, checked: Boolean, summary: String? = null, icon: ImageVector? = null,
    enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    val palette = HStyle.colors
    SwitchPreference(
        checked = checked, onCheckedChange = onChange, title = title,
        titleColor = BasicComponentDefaults.titleColor(color = palette.ink),
        summary = summary?.takeIf(String::isNotBlank),
        summaryColor = BasicComponentDefaults.summaryColor(color = palette.secondary),
        startAction = if (icon != null) { { HItemIcon(icon) } } else null,
        enabled = enabled,
    )
}

@Composable
fun HCheckItem(title: String, checked: Boolean, summary: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val palette = HStyle.colors
    CheckboxPreference(
        title = title, checked = checked, onCheckedChange = onChange,
        titleColor = BasicComponentDefaults.titleColor(color = palette.ink),
        summary = summary?.takeIf(String::isNotBlank),
        summaryColor = BasicComponentDefaults.summaryColor(color = palette.secondary),
        enabled = enabled,
    )
}

/** HyperOS spinner row; opens the system-style dropdown popup. */
@Composable
fun HDropdownItem(
    title: String, options: List<String>, selected: Int, summary: String? = null,
    enabled: Boolean = true, onSelect: (Int) -> Unit,
) {
    val palette = HStyle.colors
    WindowDropdownPreference(
        items = options, selectedIndex = selected.coerceIn(0, (options.size - 1).coerceAtLeast(0)), title = title,
        titleColor = BasicComponentDefaults.titleColor(color = palette.ink),
        summary = summary?.takeIf(String::isNotBlank),
        summaryColor = BasicComponentDefaults.summaryColor(color = palette.secondary),
        enabled = enabled,
        onSelectedIndexChange = onSelect,
    )
}

/** A non-interactive row: title, optional summary, optional icon and trailing content. */
@Composable
fun HInfoItem(
    title: String, summary: String? = null, icon: ImageVector? = null, iconTint: Color? = null,
    onClick: (() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val palette = HStyle.colors
    BasicComponent(
        title = title,
        titleColor = BasicComponentDefaults.titleColor(color = palette.ink),
        summary = summary?.takeIf(String::isNotBlank),
        summaryColor = BasicComponentDefaults.summaryColor(color = palette.secondary),
        startAction = if (icon != null) { { HItemIcon(icon, iconTint ?: palette.accent) } } else null,
        endActions = trailing,
        onClick = onClick,
    )
}

/** Label / value pair used by detail sheets and the device card. */
@Composable
fun HKeyValue(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        HText(label, size = 14, muted = true)
        HText(value.ifBlank { "—" }, Modifier.weight(1f).padding(start = 24.dp), size = 14,
            weight = FontWeight.Medium, align = TextAlign.End)
    }
}

/* ------------------------------------------------------------------------------------------
 * Tags, buttons and icon actions
 * ---------------------------------------------------------------------------------------- */

@Composable
fun HTag(text: String, tone: Tone = Tone.NEUTRAL, modifier: Modifier = Modifier) {
    val color = toneColor(tone)
    HText(
        text,
        modifier.clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = if (HStyle.colors.dark) .20f else .11f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
        size = 11, weight = FontWeight.Medium, color = color, maxLines = 1,
    )
}

/** Small dot + label, for statuses inside dense rows. */
@Composable
fun HStatusDot(text: String, tone: Tone) {
    val color = toneColor(tone)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(6.dp).background(color, CircleShape))
        HText(text, size = 12, color = color, maxLines = 1)
    }
}

enum class HButtonStyle { PRIMARY, SECONDARY, DANGER }

@Composable
fun HButton(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    style: HButtonStyle = HButtonStyle.PRIMARY, onClick: () -> Unit,
) {
    val palette = HStyle.colors
    TextButton(
        text = text, onClick = onClick, enabled = enabled, minHeight = 48.dp,
        modifier = modifier.fillMaxWidth(),
        colors = when (style) {
            HButtonStyle.PRIMARY -> ButtonDefaults.textButtonColorsPrimary()
            HButtonStyle.SECONDARY -> ButtonDefaults.textButtonColors()
            HButtonStyle.DANGER -> ButtonDefaults.textButtonColors(
                color = palette.danger.copy(alpha = if (palette.dark) .22f else .10f), textColor = palette.danger)
        },
    )
}

/** Two buttons side by side, the HyperOS dialog / form footer. */
@Composable
fun HButtonRow(
    secondary: String, onSecondary: () -> Unit, primary: String, onPrimary: () -> Unit,
    primaryEnabled: Boolean = true, secondaryEnabled: Boolean = true, danger: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HButton(secondary, Modifier.weight(1f), secondaryEnabled, HButtonStyle.SECONDARY, onSecondary)
        HButton(primary, Modifier.weight(1f), primaryEnabled, if (danger) HButtonStyle.DANGER else HButtonStyle.PRIMARY, onPrimary)
    }
}

@Composable
fun HIconAction(
    icon: ImageVector, label: String, enabled: Boolean = true, tint: Color = HStyle.colors.ink,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp).alpha(if (enabled) 1f else .38f), tint = tint)
    }
}

/* ------------------------------------------------------------------------------------------
 * Inputs
 * ---------------------------------------------------------------------------------------- */

@Composable
fun HSearchBar(query: String, label: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val palette = HStyle.colors
    TextField(
        value = query, onValueChange = onChange,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
        label = label, useLabelAsPlaceholder = true, singleLine = true,
        cornerRadius = 50.dp,
        insideMargin = androidx.compose.ui.unit.DpSize(12.dp, 12.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        leadingIcon = {
            Icon(HIcons.Search, null, Modifier.padding(start = 14.dp, end = 6.dp).size(20.dp), tint = palette.secondary)
        },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { onChange("") }, modifier = Modifier.padding(end = 4.dp)
                .semantics { contentDescription = "清除搜索" }) {
                Icon(HIcons.Close, null, Modifier.size(18.dp), tint = palette.secondary)
            }
        }),
    )
}

/** Miuix pill tab row used as a filter. */
@Composable
fun HFilterTabs(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    TabRow(tabs = options, selectedTabIndex = selected.coerceIn(0, options.lastIndex), onTabSelected = onSelect,
        modifier = modifier.fillMaxWidth())
}

@Composable
fun HTextField(
    label: String, value: String, modifier: Modifier = Modifier, numeric: Boolean = false,
    error: String? = null, help: String? = null, enabled: Boolean = true,
    limit: Int = 256, multiline: Boolean = false, onChange: (String) -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextField(
            value = value, onValueChange = { if (it.length <= limit) onChange(it) }, label = label,
            singleLine = !multiline, minLines = if (multiline) 3 else 1, maxLines = if (multiline) 10 else 1,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { if (error != null) error(error) },
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
        )
        val note = error ?: help
        if (note != null) HText(note, Modifier.padding(horizontal = 12.dp), size = 12,
            color = if (error != null) HStyle.colors.danger else HStyle.colors.secondary)
    }
}

/* ------------------------------------------------------------------------------------------
 * Feedback
 * ---------------------------------------------------------------------------------------- */

@Composable
fun HEmptyState(text: String, icon: ImageVector = HIcons.Search, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(64.dp).background(HStyle.colors.surface, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(30.dp), tint = HStyle.colors.secondary)
        }
        HText(text, muted = true, align = TextAlign.Center, size = 14)
    }
}

/** Initial-load state shared by app directories so an empty first frame reads as progress. */
@Composable
fun HLoadingState(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        HSpinner(size = 28.dp)
        HText(text, muted = true, align = TextAlign.Center, size = 14)
    }
}

@Composable
fun HProgressBar(fraction: Float?, modifier: Modifier = Modifier) {
    LinearProgressIndicator(modifier = modifier.fillMaxWidth(), progress = fraction?.coerceIn(0f, 1f))
}

@Composable
fun HSpinner(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    InfiniteProgressIndicator(modifier, color = HStyle.colors.accent, size = size)
}

/** Inline banner inside a page: icon, message and an optional action. */
@Composable
fun HBanner(
    text: String, tone: Tone = Tone.WARNING, icon: ImageVector = HIcons.Info, title: String? = null,
    action: String? = null, onAction: (() -> Unit)? = null, actionEnabled: Boolean = true,
) {
    val color = toneColor(tone)
    HCard(color = toneContainer(tone)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.size(22.dp), tint = color)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (title != null) HText(title, weight = FontWeight.SemiBold)
                HText(text, size = 13, color = if (title != null) HStyle.colors.secondary else HStyle.colors.ink)
                if (action != null && onAction != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(text = action, onClick = onAction, enabled = actionEnabled, minHeight = 36.dp,
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        colors = ButtonDefaults.textButtonColors(color = color.copy(alpha = .16f), textColor = color))
                }
            }
        }
    }
}

/** Keep the trailing value of a nullable source so exit animations never render an empty frame. */
@Composable
fun <T : Any> rememberLatest(value: T?): T? {
    val holder = remember { arrayOfNulls<Any>(1) }
    if (value != null) holder[0] = value
    @Suppress("UNCHECKED_CAST")
    return holder[0] as T?
}

