/*
 * Copyright (c) 2026 Marco Morosi
 *
 * Licensed under the EUPL, Version 1.2 or - as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Module: ui/panes
 *
 * The building blocks of the window, Material 3 Expressive at desktop
 * density: two panes side by side (a list and what is selected in it),
 * connected button groups, list rows, figure tiles, and the rows of
 * settings (switches, choices, numbers, text). No page logic lives here.
 */

/** Names are cut where the protocol cuts them: 32 bytes of UTF-8 (WFAS v3 13.2, WFSS 6.5); cleanName cuts at characters. */
const val NAME_LIMIT = 32

// ----------------------------------------------------------------------
// Panes
// ----------------------------------------------------------------------

/** The colour of a pane: a step above the page in the dark theme, white on a grey page in the light one. */
@Composable
fun paneColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (scheme.background.luminance() > 0.5f) scheme.surfaceContainerLowest else scheme.surfaceContainer
}

/** The colour of a tile or a field inside a pane. */
@Composable
fun tileColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (scheme.background.luminance() > 0.5f) scheme.surfaceContainer else scheme.surfaceContainerHigh
}

/**
 * The list on the left, what is selected on the right. The list is about
 * two fifths of the width, never narrower than [minList] nor wider than [maxList].
 */
@Composable
fun TwoPanes(
    minList: Dp = 300.dp,
    maxList: Dp = 400.dp,
    list: @Composable ColumnScope.() -> Unit,
    detail: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val listWidth = (maxWidth * 0.4f).coerceIn(minList, maxList)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ScrollPane(Modifier.width(listWidth).fillMaxHeight(), content = list)
            ScrollPane(Modifier.weight(1f).fillMaxHeight(), content = detail)
        }
    }
}

/** A rounded pane whose content scrolls when it is taller than the window. */
@Composable
fun ScrollPane(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Surface(modifier, shape = RoundedCornerShape(24.dp), color = paneColor()) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content
            )
            VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 18.dp))
        }
    }
}

/** The big line at the top of a pane, with an optional second line and something on its right. */
@Composable
fun PaneTitle(title: String, detail: String? = null, mono: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        actions()
    }
}

/** The small heading of a group of rows. */
@Composable
fun Overline(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 10.dp, start = 4.dp)
    )
}

// ----------------------------------------------------------------------
// Buttons
// ----------------------------------------------------------------------

/**
 * The shape of the button at [index] of [count] in a connected group: the
 * outer ends fully round, the inner ones nearly square, as M3 Expressive
 * draws a button group.
 */
fun groupShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 20.dp
    val inner = 6.dp
    val first = index == 0
    val last = index == count - 1
    return RoundedCornerShape(
        topStart = if (first) outer else inner,
        bottomStart = if (first) outer else inner,
        topEnd = if (last) outer else inner,
        bottomEnd = if (last) outer else inner
    )
}

/** The buttons of a connected group, two points apart. */
@Composable
fun ButtonGroup(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

// ----------------------------------------------------------------------
// Rows and tiles
// ----------------------------------------------------------------------

/** A row of a list: something on the left, a title and a detail, something on the right. */
@Composable
fun ListRow(
    title: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    monoDetail: Boolean = false,
    enabled: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    val back by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        spring(stiffness = 1400f),
        label = "row"
    )
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(back).clickable(enabled = enabled, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.38f }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        leading()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = if (monoDetail) FontFamily.Monospace else FontFamily.Default,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing()
    }
}

/** An icon in a small round tile, for rows that are not a device. */
@Composable
fun RowIcon(icon: ImageVector, size: Dp = 40.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size / 2)).background(tileColor()),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

/** One figure: what it is, the number, and a word under it. */
@Composable
fun FigureTile(label: String, value: String, detail: String?, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = tileColor()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A row that states something, with an icon, under a thin line. */
@Composable
fun FactRow(icon: ImageVector, title: String, hint: String?, trailing: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (hint != null) Hint(hint)
            }
            trailing()
        }
    }
}

// ----------------------------------------------------------------------
// Text
// ----------------------------------------------------------------------

@Composable
fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun Warning(text: String) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            text,
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}

@Composable
fun Field(label: String, value: String, mono: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodyLarge,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default
        )
    }
}

// ----------------------------------------------------------------------
// Settings rows
// ----------------------------------------------------------------------

/** A group of settings: a title in the accent colour, then its rows. */
@Composable
fun Group(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
fun SwitchSetting(title: String, hint: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled) { onChange(!checked) }.padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Hint(hint)
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/**
 * Settings folded away under one line: closed at every start, opened with
 * a click. [summary] says what is inside while it is closed.
 */
@Composable
fun Folded(title: String, summary: String, content: @Composable ColumnScope.() -> Unit) {
    var shown by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { shown = !shown }.padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (!shown) Hint(summary)
            }
            Icon(
                if (shown) androidx.compose.material.icons.Icons.Rounded.ExpandLess else androidx.compose.material.icons.Icons.Rounded.ExpandMore,
                contentDescription = if (shown) "Fold" else "Unfold",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        androidx.compose.animation.AnimatedVisibility(visible = shown) {
            Column(Modifier.fillMaxWidth().padding(start = 8.dp), content = content)
        }
    }
}

/** A choice among a few values, all visible at once. */
@Composable
fun <T> Choice(title: String, hint: String?, options: List<Pair<T, String>>, selected: T, enabled: Boolean = true, onChange: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (hint != null) Hint(hint)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in options) {
                FilterChip(selected = value == selected, onClick = { onChange(value) }, label = { Text(label) }, enabled = enabled)
            }
        }
    }
}

/** A whole number. It is only taken once it is valid and within range. */
@Composable
fun NumberSetting(title: String, hint: String?, value: Long, range: LongRange, enabled: Boolean = true, onChange: (Long) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    val parsed = text.toLongOrNull()
    val valid = parsed != null && parsed in range
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Hint(hint)
        }
        OutlinedTextField(
            value = text,
            onValueChange = { next ->
                text = next.filter { it.isDigit() }.take(10)
                text.toLongOrNull()?.takeIf { it in range }?.let(onChange)
            },
            enabled = enabled,
            singleLine = true,
            isError = !valid,
            supportingText = if (!valid) ({ Text("${range.first} to ${range.last}") }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.width(150.dp)
        )
    }
}

@Composable
fun TextSetting(title: String, hint: String?, value: String, enabled: Boolean = true, onChange: (String) -> Unit) {
    // Not keyed on the value: what is saved is cleaned and trimmed, and the field must keep what is being typed.
    var text by remember { mutableStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (hint != null) Hint(hint)
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it.take(NAME_LIMIT)
                onChange(cleanName(text))
            },
            enabled = enabled,
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

fun mbps(bps: Long): String =
    if (bps >= 1_000_000L) "%.1f Mbit/s".format(bps / 1_000_000.0) else "${bps / 1000} kbit/s"
