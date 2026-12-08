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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.OutlinedTextField
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Module: ui/main
 *
 * The main window: a navigation rail (Share, Watch, Devices, Settings) and
 * the page chosen there, each page a list on the left
 * and the selected item on the right (ui/share, ui/watch, ui/devices,
 * ui/settings). It only ever talks to AppState: no network, no file and no
 * session object is reached from here.
 *
 * Built without popups or dialog windows: questions are panels drawn inside
 * this window, so the interface draws the same through Swing on Wayland as
 * anywhere else, and a question can never open behind another window where
 * the person would miss it.
 *
 * Every question that lets something in (a pairing, a device that wants to
 * watch) shows who asks, says what a yes allows, and puts No first.
 */

// ----------------------------------------------------------------------
// Shell
// ----------------------------------------------------------------------

/** The destinations of the rail. */
private enum class Place { SHARE, WATCH, DEVICES, SETTINGS }

private fun AppState.place(): Place = when {
    showSettings -> Place.SETTINGS
    showDevices -> Place.DEVICES
    page == Page.SEND -> Place.SHARE
    else -> Place.WATCH
}

private fun AppState.go(place: Place) {
    showSettings = place == Place.SETTINGS
    showDevices = place == Place.DEVICES
    when (place) {
        Place.SHARE -> page = Page.SEND
        Place.WATCH -> page = Page.RECEIVE
        Place.DEVICES -> refreshDevices()
        Place.SETTINGS -> Unit
    }
}

@Composable
fun ScreenStreamingApp(state: AppState, onQuit: () -> Unit) {
    val place = state.place()
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            Rail(state, place, onQuit)
            AnimatedContent(
                targetState = place,
                transitionSpec = {
                    (fadeIn(tween(240)) + slideInVertically(spring(dampingRatio = 0.8f, stiffness = 380f)) { it / 30 }) togetherWith
                        fadeOut(tween(90))
                },
                label = "place",
                modifier = Modifier.weight(1f).fillMaxHeight().padding(top = 12.dp, end = 12.dp, bottom = 12.dp)
            ) { shown ->
                when (shown) {
                    Place.SHARE -> SharePage(state)
                    Place.WATCH -> WatchPage(state)
                    Place.DEVICES -> DevicesPage(state)
                    Place.SETTINGS -> SettingsPage(state)
                }
            }
        }
        Questions(state)
    }
}

/**
 * The rail: the logo, the destinations, and at the bottom Settings and
 * Quit. A dot marks Share or Watch while it is live. Pairing is not here:
 * it is done once per device, next to the list of paired devices.
 */
@Composable
private fun Rail(state: AppState, place: Place, onQuit: () -> Unit) {
    Column(
        Modifier.width(92.dp).fillMaxHeight().padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ThemedLogo(Modifier.size(44.dp), contentDescription = "WiFi Screen Streaming")
        Spacer(Modifier.height(20.dp))
        RailItem(Icons.Rounded.Cast, "Share", place == Place.SHARE, live = state.running) { state.go(Place.SHARE) }
        RailItem(Icons.Rounded.Visibility, "Watch", place == Place.WATCH, live = state.watching != null) { state.go(Place.WATCH) }
        RailItem(Icons.Rounded.Devices, "Devices", place == Place.DEVICES) { state.go(Place.DEVICES) }
        Spacer(Modifier.weight(1f))
        RailItem(Icons.Rounded.Settings, "Settings", place == Place.SETTINGS) { state.go(Place.SETTINGS) }
        RailItem(Icons.Rounded.PowerSettingsNew, "Quit", false, onClick = onQuit)
    }
}

/** A destination: the pill behind the icon grows out of the middle when it is chosen. */
@Composable
private fun RailItem(icon: ImageVector, label: String, selected: Boolean, live: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val pill by animateDpAsState(if (selected) 56.dp else 0.dp, spring(dampingRatio = 0.6f, stiffness = 600f), label = "pill")
    Column(
        Modifier.width(80.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(width = 56.dp, height = 32.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(width = pill, height = 32.dp).clip(RoundedCornerShape(16.dp)).background(scheme.secondaryContainer))
            Icon(
                icon,
                contentDescription = null,
                tint = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            if (live) {
                Box(Modifier.align(Alignment.TopEnd).offset(x = (-8).dp, y = 3.dp).size(8.dp).clip(CircleShape).background(scheme.primary))
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

/** What happened, newest last, selectable with the mouse to copy it. In memory only: it is gone when the program closes. */
@Composable
fun EventList(state: AppState) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Overline("Events", Modifier.weight(1f))
        TextButton(onClick = { state.clearLog() }) { Text("Clear") }
    }
    Hint("Kept in memory only, never written anywhere. Cleared when the program closes.")
    val list = rememberLazyListState()
    LaunchedEffect(state.log.size) { if (state.log.isNotEmpty()) list.scrollToItem(state.log.size - 1) }
    Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(16.dp)).background(tileColor())) {
        // One selection across every line: drag over them and copy (Ctrl+C or the menu of the right button).
        androidx.compose.foundation.text.selection.SelectionContainer {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
                items(state.log) { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

// ----------------------------------------------------------------------
// Questions
// ----------------------------------------------------------------------

/**
 * The questions the person at this PC has to answer, drawn over the window.
 * Each answer goes to the request it was shown for (see AppState), and a
 * yes clicked within a moment of the question appearing is not taken.
 */
@Composable
private fun Questions(state: AppState) {
    state.screenKeep?.let { (seconds, keep, back) ->
        var left by remember(state.screenKeep) { mutableStateOf(seconds) }
        LaunchedEffect(state.screenKeep) {
            while (left > 0) {
                delay(1_000)
                left--
            }
        }
        Question(
            title = "Only the WFSS screen?",
            lines = listOf(
                "The screens of this PC are off: everything is on the device that watches.",
                "",
                "Without an answer they come back in $left s, and the sharing ends."
            ),
            no = "Back to this PC",
            yes = "Keep",
            onNo = {
                state.screenKeep = null
                back()
            },
            onYes = {
                state.screenKeep = null
                keep()
            }
        )
        return
    }
    // New screens could not start, and so nothing was shared: why, and what to do.
    state.newScreensFailed?.let { kind ->
        Question(
            title = when (kind) {
                NEW_SCREENS_SAID_NO -> "New screens need your permission"
                NEW_SCREENS_RESTART -> "Windows needs a restart first"
                else -> "New screens could not start"
            },
            lines = when (kind) {
                NEW_SCREENS_SAID_NO -> listOf(
                    "The sharing did not start: Windows asked for the permission to turn on the Virtual Display Driver, and it was not given.",
                    "",
                    "The driver is kept off when you are not sharing, so it is never in the way. Turning it on for a sharing, and off after it, needs your permission each time.",
                    "",
                    "Start again and choose Yes, or share This screen instead."
                )
                NEW_SCREENS_RESTART -> listOf(
                    "The sharing did not start: Windows will turn the Virtual Display Driver on again only after the PC restarts (this can happen after it was turned off in Device Manager).",
                    "",
                    "Restart the PC and start again. Nothing on this PC was changed."
                )
                NEW_SCREENS_DESKTOP -> listOf(
                    "The sharing did not start: the desktop did not make the new screen. This happens when its window to share the screen is closed or cancelled.",
                    "",
                    "Start again and allow it in the window of the desktop, or share This screen instead. Nothing on this PC was changed."
                )
                else -> listOf(
                    "The sharing did not start: the new screen did not come. Nothing on this PC was changed.",
                    "",
                    "The event list says what went wrong. You can try again, or share This screen instead."
                )
            },
            no = "OK",
            yes = "Use This screen",
            onNo = { state.newScreensFailed = null },
            onYes = {
                state.newScreensFailed = null
                state.update(state.options.copy(screenMode = SCREEN_MIRROR))
            }
        )
        return
    }
    // Windows: the question before installing the Virtual Display Driver (ui/DriverSetup).
    if (DriverTask.asking) {
        DriverConsent(state)
        return
    }
    state.controlWarning?.let { proceed ->
        Question(
            title = "Remote control",
            lines = CONTROL_WARNING,
            no = "Cancel",
            yes = "Continue",
            onNo = { state.controlWarning = null },
            onYes = {
                state.controlWarning = null
                proceed()
            }
        )
        return
    }
    state.consent?.let { c ->
        ConsentQuestion(c, onNo = { state.consent = null }, onYes = {
            state.consent = null
            c.onYes()
        })
        return
    }
    val asked = state.question
    if (asked != null) {
        val q = asked.q
        val audio = if (q.audio) " and hear the audio of this computer" else ""
        when (q.kind) {
            Wfss.Q_SCREEN -> Question(
                title = "Watch this screen?",
                lines = listOf("${q.name} (code of the pair ${q.code}) wants to watch this screen$audio."),
                no = "No",
                yes = "Yes",
                onNo = { state.answer(asked, false) },
                onYes = { state.answer(asked, true) },
                asked = asked
            )
            Wfss.Q_GUEST -> Question(
                title = "A guest asks to watch",
                lines = listOf(
                    "${q.name.ifEmpty { "(no name)" }}, declared, not verified, from ${q.address} will be able to watch this screen" +
                        (if (q.audio) " and hear the audio of this computer" else "") + " for one session."
                ),
                no = "No",
                yes = "Yes",
                onNo = { state.answer(asked, false) },
                onYes = { state.answer(asked, true) },
                asked = asked
            )
            Wfss.Q_PAIRING -> Question(
                title = "Pair with this device?",
                lines = listOfNotNull(
                    "${q.name.ifEmpty { "(no name)" }}, declared, not verified, from ${q.address}.",
                    if (q.code.isNotEmpty()) {
                        "Code: ${q.code.chunked(3).joinToString(" ")}. The other device must show exactly the same digits: if not, say No."
                    } else {
                        "It used the code of this window (scanned or typed): there are no digits to compare. Say Pair if it is the device you expect."
                    },
                    "",
                    "A paired device may then ask to watch this screen; you decide for each one what it may do (Devices)."
                ),
                no = "No",
                yes = "Pair",
                onNo = { state.answer(asked, false) },
                onYes = { state.answer(asked, true) },
                asked = asked
            )
            Wfss.Q_CONTROL -> ControlQuestion(state, asked)
        }
        return
    }
    state.forgetAsked?.let { pair ->
        val name = state.pairs.firstOrNull { it.id == pair }?.name ?: "A device"
        Question(
            title = "Removed on the other device",
            lines = listOf("$name removed its pair with this PC. Remove it here too?"),
            no = "Keep it",
            yes = "Remove",
            onNo = { state.answerForget(pair, false) },
            onYes = { state.answerForget(pair, true) }
        )
        return
    }
    state.clientPairing?.takeIf { it.stage == "compare" && it.pin }?.let { c ->
        Question(
            title = "Same six digits on the other device?",
            lines = listOf("Code: " + "%06d".format(c.code ?: 0).chunked(3).joinToString(" "), "", "Say yes only if the other device shows exactly these digits."),
            no = "They are different",
            yes = "They are the same",
            onNo = { state.confirmPairCode(false) },
            onYes = { state.confirmPairCode(true) }
        )
        return
    }
    state.screenAsks.firstOrNull()?.let {
        ScreenAskQuestion(state, it)
        return
    }
    state.window?.let { WindowPanel(state, it) }
}

/**
 * One each: where the screen of a device goes, the first time it watches.
 * Its screen is already there, on the chosen side: dragging it on the map
 * and keeping the place is all that is asked; the place is then used every
 * time that device watches. Not now asks again next time.
 */
@Composable
private fun ScreenAskQuestion(state: AppState, a: ScreenAsk) {
    var dropped by remember(a) { mutableStateOf<Pair<Int, Int>?>(null) }
    Scrim {
        Dialog {
            Column(Modifier.padding(28.dp).widthIn(min = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Where does the screen of ${a.device} go?", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${a.device} has a screen of its own now, next to the screens of this PC. Drag it where you want it: " +
                        "WFSS puts it there every time ${a.device} watches.",
                    style = MaterialTheme.typography.bodyLarge
                )
                ScreenMap(a.outputs, listOf(a.screen), a.labels, focus = a.screen) { _, x, y -> dropped = x to y }
                Hint(if (dropped == null) "It is where the coloured screen is now: drag it, or use the arrows." else "It moves there when you keep this place.")
                Spacer(Modifier.height(8.dp))
                ButtonGroup(Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)) {
                    OutlinedButton(onClick = { state.answerScreenAsk(a, null, false) }, shape = groupShape(0, 2)) { Text("Not now") }
                    Button(onClick = { state.answerScreenAsk(a, dropped, true) }, shape = groupShape(1, 2)) { Text("Keep this place") }
                }
            }
        }
    }
}

/** Section 40.3: the control question, with the field of the code. Enter does not answer. */
@Composable
private fun ControlQuestion(state: AppState, asked: Asked) {
    val q = asked.q
    var digits by remember(asked) { mutableStateOf("") }
    var ready by remember(asked) { mutableStateOf(false) }
    var left by remember(asked) { mutableStateOf(30) }
    LaunchedEffect(asked) {
        delay(1_000)
        ready = true
        // Section 40.1: no answer in 30 s is a no. The host times it; this only shows it.
        left = 29
        while (left > 0) {
            delay(1_000)
            left--
        }
    }
    Scrim {
        Dialog {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${q.name} asks for control", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "For the duration of the control, ${q.name} can do everything you can do on this computer, and what it does " +
                        "can remain even after you have stopped it (files, keys, settings). To stop it, lock the screen or press Stop and revoke.",
                    style = MaterialTheme.typography.bodyLarge
                )
                if (q.watchingPeer) {
                    Warning("You are watching the screen of ${q.name}: the code appears there too; type it only if you asked for control yourself, or someone you know did.")
                }
                Text("Type the code only if you asked for this control yourself, or someone you know did.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = digits,
                    onValueChange = { digits = it.filter { c -> c.isDigit() }.take(3) },
                    label = { Text("Code shown on ${q.name}") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.width(220.dp)
                )
                Hint("$left s left: without an answer the request counts as a no, and ${q.name} cannot ask again for 60 s.")
                Spacer(Modifier.height(8.dp))
                ButtonGroup(Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)) {
                    Button(onClick = { state.controlNo(asked) }, shape = groupShape(0, 2)) { Text("No") }
                    FilledTonalButton(
                        onClick = { if (state.controlYes(asked, digits)) digits = "" },
                        enabled = ready && digits.length == 3,
                        shape = groupShape(1, 2)
                    ) { Text("Yes") }
                }
            }
        }
    }
}

/** The pairing window of this PC: the code or the PIN, and how long it stays open. */
@Composable
private fun WindowPanel(state: AppState, w: PairWindow) {
    var left by remember(w) { mutableStateOf(w.secondsLeft) }
    LaunchedEffect(w) {
        while (left > 0) {
            delay(1_000)
            left = w.secondsLeft
        }
    }
    Scrim {
        Dialog {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Pairing", style = MaterialTheme.typography.headlineSmall)
                if (w.pin) {
                    Text("On the other device: Watch > With a PIN (on a phone: Receive > With a PIN). Pick this PC and type:", style = MaterialTheme.typography.bodyLarge)
                    PinDigits(w.text)
                    Hint("Then both screens show six digits: they must be the same.")
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (w.qr.isNotEmpty()) QrImage(w.qr, Modifier.width(200.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("On a phone: Receive > With a code > Scan, and point it here.", style = MaterialTheme.typography.bodyLarge)
                            Text("On a PC: Watch > Type its code, and type:", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(w.text, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                    }
                Hint("Open for $left s more, for one pairing. While it is open no viewer gets a new picture.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = { state.closePairing() }) { Text("Close pairing") }
                }
            }
        }
    }
}

@Composable
internal fun Scrim(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f))
            // Only to keep the clicks off the page below: no hover or press
            // highlight, which lit the whole window under the mouse.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
        contentAlignment = Alignment.Center
    ) { content() }
}

/** The card of a question: the M3 dialog shape, a step above the panes. */
@Composable
internal fun Dialog(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.widthIn(max = 560.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) { content() }
}

/** What is said every time remote control is turned on, here and in the Android app. */
private val CONTROL_WARNING = listOf(
    "For the duration of a grant, the device that controls can do everything you can do on the controlled computer, and what it does can remain after it ends (files, keys, settings).",
    "",
    "Every grant needs a yes on the controlled device, with a code shown on the device that asks, unless the person there chose control without confirmation for this device. " +
        "A grant ends after 30 minutes, or after the limit chosen there. Locking the screen or Stop and revoke ends it at once.",
    "",
    "WFSS-control is experimental: no desktop has been proved for it yet (section 38 of the specification)."
)

@Composable
private fun Question(title: String, lines: List<String>, no: String, yes: String, onNo: () -> Unit, onYes: () -> Unit, asked: Asked? = null) {
    // The buttons work only after 1 s (section 40.1).
    var ready by remember(asked) { mutableStateOf(asked == null) }
    if (asked != null) {
        LaunchedEffect(asked) {
            delay(1_000)
            ready = true
        }
    }
    Scrim {
        Dialog {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                for (line in lines) {
                    if (line.isEmpty()) Spacer(Modifier.height(4.dp)) else Text(line, style = MaterialTheme.typography.bodyLarge)
                }
                Spacer(Modifier.height(8.dp))
                // No first and filled: the safe answer is the easy one.
                ButtonGroup(Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)) {
                    Button(onClick = onNo, shape = groupShape(0, 2)) { Text(no) }
                    FilledTonalButton(onClick = onYes, enabled = ready, shape = groupShape(1, 2)) { Text(yes) }
                }
            }
        }
    }
}

/**
 * A consent of section 40.3: the words, a box to tick when they must be
 * read, and Allow that waits a few seconds and the tick. Cancel comes first
 * and filled: the safe answer is the easy one.
 */
@Composable
private fun ConsentQuestion(c: Consent, onNo: () -> Unit, onYes: () -> Unit) {
    var left by remember(c) { mutableStateOf(c.waitSeconds) }
    var ticked by remember(c) { mutableStateOf(c.acknowledge == null) }
    LaunchedEffect(c) {
        while (left > 0) {
            delay(1_000)
            left--
        }
    }
    Scrim {
        Dialog {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c.title, style = MaterialTheme.typography.headlineSmall)
                for (line in c.lines) {
                    if (line.isEmpty()) Spacer(Modifier.height(4.dp)) else Text(line, style = MaterialTheme.typography.bodyLarge)
                }
                if (c.acknowledge != null) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { ticked = !ticked }
                    ) {
                        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = ticked, onCheckedChange = { ticked = it })
                            Spacer(Modifier.width(4.dp))
                            Text(c.acknowledge, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                ButtonGroup(Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)) {
                    Button(onClick = onNo, shape = groupShape(0, 2)) { Text("Cancel") }
                    FilledTonalButton(onClick = onYes, enabled = ticked && left == 0, shape = groupShape(1, 2)) {
                        Text(if (left > 0) "${c.yes} ($left)" else c.yes)
                    }
                }
            }
        }
    }
}

/** The eight digits of the PIN, one tile each, in two groups of four. */
@Composable
private fun PinDigits(pin: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        pin.forEachIndexed { i, digit ->
            if (i == 4) Spacer(Modifier.width(10.dp))
            Box(
                Modifier.size(width = 44.dp, height = 56.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    digit.toString(),
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}
