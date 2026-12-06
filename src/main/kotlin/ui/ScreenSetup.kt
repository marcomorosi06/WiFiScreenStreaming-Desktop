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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DesktopAccessDisabled
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/*
 * Module: ui/screen-setup
 *
 * The screen for the viewers, on the Share page (Linux, and Windows with the
 * Virtual Display Driver: ui/DriverSetup), as three plain
 * questions instead of a list of modes:
 *
 *   1. What do they see? This screen (mirror), or new screens of their own.
 *   2. With new screens: one for everyone, or one for each device (up to 4).
 *   3. With new screens: turn the screens of this PC off while watched.
 *
 * The answers make the mode (screenModeOf): mirror, extend, only, each,
 * each-only. Then the map, to arrange the new screens (ui/ScreenMap), and
 * for one each the places kept per device and what every device receives.
 * Questions 2 and 3 change a running sharing at once where they can (off
 * and on), otherwise the sharing starts again by itself (AppState).
 */
@Composable
fun ScreenSetup(state: AppState) {
    val o = state.options
    // New screens need a desktop whose screens can be read and set (KDE Plasma, GNOME 47 or
    // later, Windows with the Virtual Display Driver): elsewhere they are greyed out, and a
    // mode kept from another desktop shows as This screen.
    val supported = DisplayLayouts.supported
    val windows = VddSetup.possible
    // Windows: the driver may be installed or removed while the page is open.
    if (windows) {
        LaunchedEffect(Unit) {
            while (true) {
                DriverTask.refresh()
                kotlinx.coroutines.delay(5_000)
                DisplayLayouts.supported
            }
        }
    }
    val virtual = supported && o.screenMode != SCREEN_MIRROR
    val each = isEachMode(o.screenMode)
    val off = isOffMode(o.screenMode)
    LaunchedEffect(supported) { if (!state.running && supported) state.refreshScreenPreview() }
    val canMake = supported && (state.screenPreview != null || (state.running && virtual))
    fun set(v: Boolean = virtual, e: Boolean = each, f: Boolean = off) = state.update(o.copy(screenMode = screenModeOf(v, e, f)))

    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("What the viewers see", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ModeCard(
                Modifier.weight(1f), selected = !virtual, enabled = true,
                title = "This screen", line = "They see what you see, as it is. Control can be asked.",
                art = { c -> mirrorArt(c) }
            ) { set(v = false) }
            ModeCard(
                Modifier.weight(1f), selected = virtual, enabled = canMake,
                title = "New screens",
                // Windows: not yet tried on many PCs.
                badge = if (windows) "Experimental" else null,
                line = when {
                    canMake -> "They get screens of their own, next to yours. No control."
                    !supported && windows -> "Needs a small free driver: see below."
                    !supported -> "On KDE Plasma, GNOME 47 or later, and Windows, for now."
                    windows -> "The screens of this PC cannot be read right now."
                    else -> "The screens of this PC cannot be read (kscreen-doctor, gdctl)."
                },
                art = { c -> newArt(c, each) }
            ) { set(v = true) }
        }

        // Windows: the Virtual Display Driver, to install or installed.
        if (windows) DriverCard(state, supported)

        // Control goes with this screen only: never with new screens.
        AnimatedVisibility(visible = !virtual, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            SwitchTile(
                Icons.Rounded.Mouse,
                "Let paired devices ask to control this PC",
                "Each time: a yes here with the three digits shown on that device" +
                    (if (LinuxDesktop.isLinux) ", then the window of the desktop" else "") +
                    "; 30 minutes at most, and it ends when the screen locks. Not proved on any desktop yet (section 38): your choice. " +
                    "Each device needs Control in Devices too.",
                o.input
            ) { on ->
                if (on) state.controlWarning = { state.update(state.options.copy(input = true)) } else state.update(o.copy(input = false))
            }
        }

        AnimatedVisibility(visible = virtual, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("How many", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OptionTile(Modifier.weight(1f), !each, Icons.Rounded.Tv, "One for everyone", "Every viewer sees the same new screen.") { set(e = false) }
                    OptionTile(Modifier.weight(1f), each, Icons.Rounded.Devices, "One for each device", "Up to ${MosaicLayout.MAX_CELLS}. Each device sees only its own; you place each one.") { set(e = true) }
                }
                SwitchTile(
                    Icons.Rounded.DesktopAccessDisabled,
                    "Turn off the screens of this PC while watched",
                    "Only the new screens stay on. Yours come back by themselves: in 15 s unless you keep it, and as soon as nobody watches.",
                    off
                ) { set(f = it) }
                MainScreen(state, each)
                Arrange(state, each, off)
                if (each) EachNotes(state)
            }
        }
    }
}

/**
 * Which screen has the panel and the taskbar: a screen of this PC, the new
 * screen (one for everyone), or the screen of a paired device (one each,
 * chosen also before it ever watched). Kept in Options.screenMain.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainScreen(state: AppState, each: Boolean) {
    val o = state.options
    // The screens as they are: live while sharing, else as read before Start.
    val live: Pair<List<DisplayOutput>, Map<String, String>>? = when {
        !state.running -> null
        each -> state.eachMap
        else -> state.screenMap?.let { (list, name) -> list to mapOf(name to "Viewers' screen") }
    }
    val outputs = live?.first ?: state.screenPreview.orEmpty()
    val labels = live?.second.orEmpty()
    val own = outputs.filter { it.enabled && it.name !in labels.keys && it.width > 0 }
    val nowMain = mainOf(outputs.filter { it.enabled })?.name
    // One each: only the devices watching now, by the names on their screens.
    val devices = if (each) labels.entries.map { (screen, name) ->
        val key = state.pairs.firstOrNull { it.name == name && !it.guest }?.code?.let { ScreenPlaces.keyOf(it) }
        Triple(key, name, screen)
    } else emptyList()
    var asked by remember { mutableStateOf<String?>(null) }
    // What is ticked is what the desktop says while sharing; before Start, what will happen.
    val sharing = live != null

    Text("Main screen, with the taskbar", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (p in own) {
            val chosen = asked?.let { it == "own:" + p.name }
                ?: if (sharing) p.name == nowMain else (o.screenMain != "new" || each) && p.name == nowMain
            MainChip(chosen, outputTitle(p.name) + if (own.size > 1) "" else " (this PC)") {
                asked = "own:" + p.name
                state.setMainScreen(p.name, own = true)
            }
        }
        if (!each) {
            val screen = labels.keys.firstOrNull()
            val chosen = asked?.let { it == "new" } ?: if (sharing) screen != null && screen == nowMain else o.screenMain == "new"
            MainChip(chosen, "The viewers' screen") {
                asked = "new"
                if (state.running && screen != null) state.setMainScreen(screen, own = false) else state.update(o.copy(screenMain = "new"))
            }
        }
        for ((_, name, screen) in devices) {
            val chosen = asked?.let { it == screen } ?: (screen == nowMain)
            MainChip(chosen, "Screen of $name") {
                asked = screen
                state.setMainScreen(screen, own = false)
            }
        }
    }
    LaunchedEffect(o.screenMain, nowMain) { asked = null }
    // A device chosen before, not watching now.
    val waitingFor = if (each && o.screenMain.length == 12 && devices.none { it.first == o.screenMain })
        state.pairs.firstOrNull { p -> p.code.isNotEmpty() && ScreenPlaces.keyOf(p.code) == o.screenMain }?.let { it.name.ifEmpty { it.code } } else null
    Hint(
        when {
            waitingFor != null -> "The screen of $waitingFor takes the taskbar when it watches again; pick a screen above to change it."
            each && devices.isEmpty() -> "The screens of the devices appear here while they watch; the one you pick is remembered for next time."
            each -> "The one you pick is remembered: it takes the taskbar each time that device watches. When the sharing stops, everything goes back as it was."
            else -> "When the sharing stops, everything goes back as it was."
        }
    )
}

@Composable
private fun MainChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = { if (!selected) onClick() },
        label = { Text(label, maxLines = 1) },
        leadingIcon = if (selected) {
            { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
        } else {
            null
        }
    )
}

/** The map of the screens: live while sharing, else where the new screen will go at Start. */
@Composable
private fun Arrange(state: AppState, each: Boolean, off: Boolean) {
    val o = state.options
    Text("Arrange", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val live: Pair<List<DisplayOutput>, Map<String, String>>? = when {
        !state.running -> null
        each -> state.eachMap?.takeIf { it.second.isNotEmpty() }
        else -> state.screenMap?.let { (list, name) -> list to mapOf(name to "Viewers' screen") }
    }
    when {
        live != null -> {
            val (outputs, labels) = live
            if (outputs.none { it.name !in labels.keys && it.enabled }) {
                Hint("The screens of this PC are off: the new screens are placed again when they come back.")
            } else {
                ScreenMap(outputs, labels.keys.toList(), labels) { name, x, y ->
                    if (each) state.placeEach(outputs, name, x, y) else state.placeVirtual(outputs, x, y)
                }
                Hint(
                    "Drag a coloured screen next to another, or use the arrows: it moves at once." +
                        if (each) " Each device goes back to its place every time it watches." else ""
                )
            }
        }
        state.running -> Hint(
            if (each) "No device is watching yet. When one is let in, its screen appears here and you are asked where it goes."
            else "Waiting for the desktop to show the new screen."
        )
        else -> {
            val physical = state.screenPreview?.filter { it.enabled }.orEmpty()
            val preview = previewVirtual(physical, o.screenSide, o.screenPlace)
            if (preview != null) {
                val label = if (each) "A new device" else "Viewers' screen"
                ScreenMap(
                    physical + preview, listOf(PREVIEW_NAME), mapOf(PREVIEW_NAME to label),
                    main = if (!each && o.screenMain == "new") PREVIEW_NAME else null
                ) { _, x, y ->
                    state.placeVirtual(physical, x, y)
                }
                Hint(
                    if (each) "Where the screen of a device goes the first time it watches; then you can move each one, and it is remembered."
                    else "Where the new screen goes at Start. Its size is the one the desktop gives it."
                )
            } else if (state.screenPreview == null) {
                Hint(
                    if (LinuxDesktop.isLinux) "The screens of this PC cannot be read here (KDE Plasma with kscreen-doctor, or GNOME 47 or later with gdctl)."
                    else "The screens of this PC cannot be read here."
                )
            }
        }
    }
    if (off && !state.running) Hint("With the screens of this PC off, the place counts when they come back.")
}

/** One each: what every device receives, and the places kept per device. */
@Composable
private fun EachNotes(state: AppState) {
    val o = state.options
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.PrivacyTip, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                "The screens travel together: every device receives all of them, and the app shows each device only its own. " +
                    "Use it with devices you trust; guests are not let in. Two devices get the full sharpness of their screen; with three or four the picture is shared out.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
    val kept = ScreenPlaces.parse(o.screenPlaces).size
    if (kept > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint("Places remembered for $kept device${if (kept == 1) "" else "s"} (by a code that does not name them).")
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { state.update(o.copy(screenPlaces = "")) }) { Text("Forget them") }
        }
    }
}

/** A big choice with a drawing: the card is the button. */
@Composable
private fun ModeCard(
    modifier: Modifier,
    selected: Boolean,
    enabled: Boolean,
    title: String,
    line: String,
    art: DrawScope.(ArtColors) -> Unit,
    badge: String? = null,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val back by animateColorAsState(
        when {
            !enabled -> scheme.surfaceContainerLow
            selected -> scheme.secondaryContainer
            else -> scheme.surfaceContainerHigh
        },
        spring(stiffness = Spring.StiffnessMedium), label = "modeBack"
    )
    // Not available here (Windows without the driver, other desktops): greyed out, as M3
    // draws a disabled control; it comes back softly when it becomes available.
    val shade by animateFloatAsState(if (enabled) 1f else 0.38f, spring(stiffness = Spring.StiffnessMediumLow), label = "modeShade")
    val colors = ArtColors(
        frame = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
        screen = scheme.surfaceContainerHighest,
        accent = scheme.primary,
        soft = scheme.primaryContainer
    )
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = back,
        border = if (selected && enabled) BorderStroke(2.dp, scheme.primary) else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = if (enabled) 1f else 0.5f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Title and drawing greyed; the line stays readable, as it says why.
            Row(Modifier.alpha(shade), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = RoundedCornerShape(8.dp), color = scheme.tertiaryContainer, contentColor = scheme.onTertiaryContainer) {
                        Text(badge, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                Icon(
                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (selected) "Chosen" else null,
                    tint = if (selected) scheme.primary else scheme.outline
                )
            }
            Canvas(Modifier.fillMaxWidth().height(76.dp).alpha(shade)) { art(colors) }
            Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}

/** A smaller choice with an icon, one of a pair. */
@Composable
private fun OptionTile(modifier: Modifier, selected: Boolean, icon: ImageVector, title: String, line: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val back by animateColorAsState(if (selected) scheme.secondaryContainer else scheme.surfaceContainerHigh, spring(stiffness = Spring.StiffnessMedium), label = "optionBack")
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = back,
        border = if (selected) BorderStroke(2.dp, scheme.primary) else BorderStroke(1.dp, scheme.outlineVariant)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = if (selected) scheme.primary else scheme.onSurfaceVariant, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

/** A switch with an icon, a title and what it does. */
@Composable
private fun SwitchTile(icon: ImageVector, title: String, line: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(onClick = { onChange(!checked) }, shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainerHigh) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }
}

private class ArtColors(val frame: Color, val screen: Color, val accent: Color, val soft: Color)

/** A monitor: the screen, its frame, the stand. */
private fun DrawScope.monitor(x: Float, y: Float, w: Float, h: Float, c: ArtColors, fill: Color) {
    drawRoundRect(fill, Offset(x, y), Size(w, h), CornerRadius(6f, 6f))
    drawRoundRect(c.frame, Offset(x, y), Size(w, h), CornerRadius(6f, 6f), style = Stroke(2f))
    drawLine(c.frame, Offset(x + w / 2, y + h), Offset(x + w / 2, y + h + 7f), 2f)
    drawLine(c.frame, Offset(x + w / 2 - 9f, y + h + 7f), Offset(x + w / 2 + 9f, y + h + 7f), 2f)
}

/** The same lines of a window, on two screens. */
private fun DrawScope.windowLines(x: Float, y: Float, w: Float, h: Float, color: Color) {
    drawRoundRect(color, Offset(x + w * 0.14f, y + h * 0.2f), Size(w * 0.5f, h * 0.16f), CornerRadius(3f, 3f))
    drawRoundRect(color.copy(alpha = 0.6f), Offset(x + w * 0.14f, y + h * 0.48f), Size(w * 0.72f, h * 0.1f), CornerRadius(3f, 3f))
    drawRoundRect(color.copy(alpha = 0.6f), Offset(x + w * 0.14f, y + h * 0.66f), Size(w * 0.6f, h * 0.1f), CornerRadius(3f, 3f))
}

/** This screen, and a tablet that shows the same. */
private fun DrawScope.mirrorArt(c: ArtColors) {
    val h = size.height - 12f
    val w = h * 1.6f
    val x = size.width / 2 - w - 10f
    monitor(x, 2f, w, h - 6f, c, c.screen)
    windowLines(x, 2f, w, h - 6f, c.accent)
    val tw = w * 0.62f
    val th = tw * 0.66f
    val tx = size.width / 2 + 22f
    val ty = (size.height - th) / 2
    drawRoundRect(c.screen, Offset(tx, ty), Size(tw, th), CornerRadius(8f, 8f))
    drawRoundRect(c.frame, Offset(tx, ty), Size(tw, th), CornerRadius(8f, 8f), style = Stroke(2f))
    windowLines(tx, ty, tw, th, c.accent)
    drawLine(c.frame.copy(alpha = 0.5f), Offset(x + w + 4f, size.height / 2), Offset(tx - 6f, size.height / 2), 2f)
}

/** This screen with new ones next to it: one, or one per device. */
private fun DrawScope.newArt(c: ArtColors, each: Boolean) {
    val h = size.height - 16f
    val w = h * 1.5f
    val count = if (each) 2 else 1
    val total = w * (count + 1) + 8f * count
    var x = (size.width - total) / 2
    monitor(x, 2f, w, h, c, c.screen)
    windowLines(x, 2f, w, h, c.frame.copy(alpha = 0.5f))
    for (i in 0 until count) {
        x += w + 8f
        monitor(x, 2f, w, h, c, c.soft)
        // A plus: a screen that was not there.
        val cx = x + w / 2
        val cy = 2f + h / 2
        drawLine(c.accent, Offset(cx - 8f, cy), Offset(cx + 8f, cy), 3f)
        drawLine(c.accent, Offset(cx, cy - 8f), Offset(cx, cy + 8f), 3f)
    }
}
