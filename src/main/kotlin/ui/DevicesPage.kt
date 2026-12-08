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
 * here (screen: never, ask, always; control: never, ask, without
 * confirmation, with the longest a grant lasts), and remove.
 *
 * Every choice that allows more goes through the words of section 40.3 of
 * the specification first, and none is offered during a grant of control
 * (section 32.3): only lowering passes then.
 */

/** Control without confirmation is offered where no window of the system asks at every grant (section 38): not on Linux. */
val unattendedOffered: Boolean get() = !LinuxDesktop.isLinux

private val LIMIT_WORDS = listOf("30 minutes", "one hour", "four hours", "eight hours", "no limit")
private val LIMIT_CHIPS = listOf("30 min", "1 hour", "4 hours", "8 hours", "No limit")

/** The limit of byte 790 in words (section 40.3, <limit>). */
fun limitWords(limit: Int): String = LIMIT_WORDS[limit.coerceIn(0, 4)]

/** Section 40.3: the screen that turns on the switch of the device. */
const val UNATTENDED_SWITCH_TEXT =
    "The paired devices you choose will be able to control this computer without asking you: nobody needs to be here. " +
        "Whoever has one of those devices, or a copy of its keys, can do everything you can do on this computer, also while you are away, " +
        "and what it does can remain even after you have stopped it (files, keys, settings). " +
        "You will always see the indicator of the app; Stop and revoke stops it."

/** Section 40.3: the screen that sets the control permission of a pair to without confirmation. */
fun unattendedPairText(name: String, limit: Int, whileUsed: Boolean): String =
    "$name will be able to control this computer without asking you, " +
        (if (limit >= 4) "with no limit of time" else "for at most ${limitWords(limit)} each time") +
        ", as long as that device and its keys are in the right hands" +
        (if (whileUsed) ", even while someone is using this computer" else "") +
        ". Whoever uses it can do everything you can do on this computer, and what it does can remain even after you have stopped it " +
        "(files, keys, settings). You will always see the indicator of the app; Stop and revoke stops it and sets the permission to never."

/** Section 40.3: the screen that sets the limit of a grant above 30 minutes, or none. */
fun limitText(name: String, limit: Int): String =
    if (limit >= 4) {
        "Once you or the device you allow have said yes, $name will be able to control this computer with no limit of time; " +
            "it stops when the device leaves, after 10 minutes without commands, at the lock of the screen or with Stop and revoke."
    } else {
        "Once you or the device you allow have said yes, $name will be able to control this computer for ${limitWords(limit)} before it has to ask again."
    }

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
        ", control: " + when (p.control) {
            1 -> "asks"
            2 -> "without confirmation"
            else -> "never"
        } + if (p.control >= 1 && p.limit > 0) " (${limitWords(p.limit)})" else ""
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
        ControlChoices(state, p)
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
 * What a pair may do with the mouse and the keyboard of this PC: never, ask
 * every time, or without confirmation (section 28.1); the longest a grant
 * lasts (section 32.1); and, without confirmation, whether it holds also
 * while someone uses this PC. Raising anything shows the words of section
 * 40.3 first; during a grant only lowering passes.
 */
@Composable
private fun ControlChoices(state: AppState, p: WfssPair) {
    val name = p.name.ifEmpty { "This device" }
    val locked = state.controlled
    val switchOn = state.unattendedToWrite
    val levels = buildList {
        add(0 to "Never")
        add(1 to "Ask every time")
        if (unattendedOffered && (switchOn || p.control == 2)) add(2 to "Without confirmation")
    }
    Choice(
        "Control this PC",
        when (p.control) {
            2 -> "No question and no code: the grant starts as soon as $name asks" +
                (if (p.whileUsed) ", even while someone uses this PC." else ", unless someone used this PC in the last 5 minutes (then it asks).")
            1 -> "Every grant needs a yes here with the code shown on that device."
            else -> "$name cannot control this PC."
        },
        levels,
        p.control,
        enabled = state.options.input || p.control >= 1
    ) { v ->
        when {
            v < p.control -> state.setPermission(p, p.screen, v, if (v == 0) 0 else p.limit, false)
            locked -> Unit
            v == 2 -> state.consent = Consent(
                title = "Control without confirmation",
                lines = listOf(unattendedPairText(name, p.limit, false)),
                yes = "Allow",
                acknowledge = "I understand that whoever uses $name, or a copy of its keys, can use this computer with nobody here.",
                waitSeconds = 5
            ) { state.setPermission(p, p.screen, 2, p.limit, false) }
            else -> state.setPermission(p, p.screen, v, p.limit, false)
        }
    }
    if (!state.options.input) Hint("Control is off on this PC (Settings, Access).")
    if (unattendedOffered && !switchOn && p.control != 2) {
        Hint("Without confirmation: allow it first on this PC (Settings, Access).")
    }
    if (p.control == 2 && !state.unattendedInForce) {
        Warning("Control without confirmation is off on this PC (Settings, Access): $name is asked, with the code, as with Ask every time.")
    }
    if (p.control >= 1) {
        Choice(
            "Longest grant",
            "After this, a new request is needed. The lock of the screen, 10 minutes without commands and Stop and revoke end a grant anyway.",
            LIMIT_CHIPS.indices.map { it to LIMIT_CHIPS[it] },
            p.limit.coerceIn(0, 4)
        ) { v ->
            when {
                v <= p.limit -> state.setPermission(p, p.screen, p.control, v, p.whileUsed)
                locked -> Unit
                else -> state.consent = Consent(
                    title = if (v >= 4) "No limit of time" else "A longer grant",
                    lines = listOf(limitText(name, v)),
                    yes = "Allow",
                    acknowledge = null,
                    waitSeconds = 2
                ) { state.setPermission(p, p.screen, p.control, v, p.whileUsed) }
            }
        }
    }
    if (p.control == 2) {
        SwitchSetting(
            "Also while someone uses this PC",
            "Off: if this PC had a key press, a click or a touch in the last 5 minutes, $name is asked as with Ask every time, so a person here decides.",
            p.whileUsed,
            enabled = p.whileUsed || !locked
        ) { on ->
            if (!on) {
                state.setPermission(p, p.screen, 2, p.limit, false)
            } else if (!locked) {
                state.consent = Consent(
                    title = "Also while someone uses this PC",
                    lines = listOf(unattendedPairText(name, p.limit, true)),
                    yes = "Allow",
                    acknowledge = "I understand that $name will be able to take control without asking whoever is using this computer.",
                    waitSeconds = 5
                ) { state.setPermission(p, p.screen, 2, p.limit, true) }
            }
        }
    }
    if (locked) Hint("While this PC is controlled only lowering passes (section 32.3 of the specification).")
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
