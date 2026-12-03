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
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp


/*
 * Module: ui/devices
 *
 * The pairs of WFAS v3 this PC has, one list: every pair works in both
 * directions (this PC may watch the other device and the other device may
 * watch this PC, each with its own chain, section 11.1). For each: the
 * pair code, which both devices show, the name given here, what it may do
 * here (screen: never, ask, always; control: never, ask), and remove.
 */

@Composable
fun DevicesPage(state: AppState) {
    var picked by remember { mutableStateOf<Int?>(null) }
    val shown = state.pairs.firstOrNull { it.id == picked } ?: state.pairs.firstOrNull()
    TwoPanes(
        list = {
            PaneTitle("Paired devices", "${state.pairs.count { !it.guest }} paired" + state.pairs.count { it.guest }.let { if (it > 0) ", $it guests" else "" })
            Spacer(Modifier.height(6.dp))
            if (state.pairs.isEmpty()) {
                Hint("No device yet. Pair one from Share (this PC shows a code or a PIN) or from Watch (this PC types it).")
            }
            for (p in state.pairs) {
                ListRow(
                    title = p.name.ifEmpty { "(no name)" },
                    detail = pairSummary(p),
                    selected = p == shown,
                    onClick = { picked = p.id },
                    leading = { Avatar(p.name.ifEmpty { p.code }, live = state.watching == p.id || state.viewers.any { it.pair == p.id }) }
                )
            }
        },
        detail = {
            AnimatedContent(shown, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(90)) }, label = "device") { p ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (p == null) {
                        PaneTitle("Nothing selected")
                    } else {
                        PairDetail(state, p)
                    }
                }
            }
        }
    )
}

fun pairSummary(p: WfssPair): String = when {
    p.suspect || p.blockedAsSharer || p.blockedAsWatcher -> "ALARM: pair again"
    p.guest -> "guest, one session"
    else -> "code ${p.code}  -  screen: " + listOf("never", "asks", "always")[p.screen.coerceIn(0, 2)] +
        ", control: " + if (p.control == 1) "asks" else "never"
}

/** One pair: its code, its name, what it may do on this PC, remove. */
@Composable
fun PairDetail(state: AppState, p: WfssPair) {
    PaneTitle(p.name.ifEmpty { "(no name)" }, "code of the pair ${p.code}", mono = true)
    Hint("The same code is shown on the other device: it names this pair on both.")
    if (p.suspect || p.blockedAsSharer || p.blockedAsWatcher) {
        Warning(
            "Alarm: the keys of this pair completed a session elsewhere (a copy of one of the two devices), or the " +
                "archive of one of them went back in time. Nothing more is opened with it. Remove it and pair the two devices again."
        )
    }
    if (p.guest) {
        Hint("A guest: it exists only in memory, for one session, and is never written to disk.")
    } else {
        var askAlways by remember(p.id) { mutableStateOf(false) }
        Overline("On this PC it may")
        Choice(
            "Watch this screen",
            "Ask: every time, with a question here. Always: no question; the indicator still shows it.",
            listOf(0 to "Never", 1 to "Ask every time", 2 to "Always"),
            p.screen
        ) { v ->
            if (v == 2) askAlways = true else state.setPermission(p, v, p.control)
        }
        if (askAlways) {
            // Section 40.3: the screen that sets the screen permission to "always".
            Warning("${p.name} will be able to watch without asking you, as long as that device is in the right hands. You will always see the indicator of the app.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { askAlways = false }) { Text("Keep asking") }
                Button(onClick = { askAlways = false; state.setPermission(p, 2, p.control) }) { Text("Always") }
            }
        }
        Choice(
            "Control this PC",
            "Never \"always\": every grant needs a yes here with the code shown on that device, and lasts at most 30 minutes.",
            listOf(0 to "Never", 1 to "Ask every time"),
            p.control,
            enabled = state.options.input || p.control == 1
        ) { v -> state.setPermission(p, p.screen, v) }
        if (!state.options.input) Hint("Control is off on this PC (Settings, Access).")
        state.paused[p.id]?.let { until ->
            val left = ((until - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            Warning("The requests of ${p.name} are paused for $left s more, after a no.")
            OutlinedButton(onClick = { state.reaccept(p.id) }) { Text("accept the requests of ${p.name} again") }
        }
    }
    Spacer(Modifier.height(6.dp))
    DeviceActions(p, onRename = if (p.guest) null else { n -> state.rename(p, n) }, onForget = { state.remove(p) })
}

/**
 * Rename (the name given on this PC, section 6.5) and remove. Removing asks
 * once more, in place: Keep comes first.
 */
@Composable
fun DeviceActions(p: WfssPair, onRename: ((String) -> Unit)?, onForget: () -> Unit) {
    var editing by remember(p.id) { mutableStateOf(false) }
    var name by remember(p.id) { mutableStateOf(p.name) }
    var confirm by remember(p.id) { mutableStateOf(false) }
    if (editing && onRename != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = cleanName(it) },
                label = { Text("Name") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.width(280.dp)
            )
            ButtonGroup {
                FilledTonalButton(onClick = { editing = false; name = p.name }, shape = groupShape(0, 2)) { Text("Cancel") }
                Button(onClick = { onRename(cleanName(name)); editing = false }, shape = groupShape(1, 2)) { Text("Save") }
            }
        }
        return
    }
    if (confirm) {
        Hint("Its sessions close at once, the other device is told (FORGET), and the two devices need to pair again.")
        ButtonGroup {
            FilledTonalButton(onClick = { confirm = false }, shape = groupShape(0, 2)) { Text("Keep") }
            Button(onClick = { confirm = false; onForget() }, shape = groupShape(1, 2), colors = dangerColors()) { Text("Remove now") }
        }
        return
    }
    val count = if (onRename != null) 2 else 1
    ButtonGroup(Modifier.fillMaxWidth()) {
        if (onRename != null) {
            FilledTonalButton(onClick = { editing = true }, shape = groupShape(0, count)) {
                Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Rename")
            }
        }
        FilledTonalButton(onClick = { confirm = true }, shape = groupShape(count - 1, count)) {
            Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Remove")
        }
    }
}

/** A pairing code in groups of four, readable. */
@Composable
fun CodeText(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
}
