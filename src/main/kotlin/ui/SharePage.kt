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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
 * Module: ui/share
 *
 * Sharing this PC. On the left: what is going on (a shape that says it),
 * Start or Stop, then this PC, the device watching now and the paired
 * devices, with the row that pairs one more. On the right: whatever is selected there.
 */

/** What the right pane of Share shows. */
private sealed interface ShareFocus {
    data object ThisPc : ShareFocus
    data object Session : ShareFocus
    data class Paired(val device: Device) : ShareFocus
}

@Composable
fun SharePage(state: AppState) {
    var focus by remember { mutableStateOf<ShareFocus>(ShareFocus.ThisPc) }
    // A viewer that arrives takes the focus; when it leaves, the focus goes back to this PC.
    LaunchedEffect(state.client) { focus = if (state.client != null) ShareFocus.Session else ShareFocus.ThisPc }
    // A device removed elsewhere cannot stay selected.
    LaunchedEffect(state.deviceList) {
        val shown = focus
        if (shown is ShareFocus.Paired && shown.device !in state.deviceList) focus = ShareFocus.ThisPc
    }
    LaunchedEffect(Unit) { state.refreshDevices() }

    TwoPanes(
        list = { ShareList(state, focus) { focus = it } },
        detail = {
            AnimatedContent(
                targetState = focus,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(90)) },
                label = "shareDetail"
            ) { shown ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (shown) {
                        ShareFocus.ThisPc -> ThisPcDetail(state)
                        ShareFocus.Session -> SessionDetail(state)
                        is ShareFocus.Paired -> PairedDetail(state, shown.device)
                    }
                    Spacer(Modifier.height(8.dp))
                    EventList(state)
                }
            }
        }
    )
}

// ----------------------------------------------------------------------
// The list
// ----------------------------------------------------------------------

@Composable
private fun ShareList(state: AppState, focus: ShareFocus, onFocus: (ShareFocus) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val watched = state.client != null
    val (blob, colour, onColour) = when {
        watched -> Triple(Blob.LIVE, scheme.primary, scheme.onPrimary)
        state.running -> Triple(Blob.WAITING, scheme.primaryContainer, scheme.onPrimaryContainer)
        else -> Triple(Blob.CIRCLE, tileColor(), scheme.onSurfaceVariant)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        MorphingBlob(blob, colour, Modifier.size(60.dp), spin = state.running && !watched) {
            Icon(Icons.Rounded.Cast, contentDescription = null, tint = onColour, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(16.dp))
        PaneTitle(
            title = when {
                watched -> "${state.client} is watching"
                state.running -> "Sharing this PC"
                else -> "Not sharing"
            },
            detail = if (state.running) state.recommended ?: "no local network right now" else "Nothing listens until you start",
            mono = state.running && state.recommended != null
        )
    }
    Spacer(Modifier.height(4.dp))
    if (state.running) {
        Button(onClick = { state.stop() }, shape = groupShape(0, 1), colors = dangerColors()) {
            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Stop sharing")
        }
    } else {
        Button(onClick = { state.start() }, shape = groupShape(0, 1)) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Start sharing")
        }
    }

    Overline("This PC")
    ListRow(
        title = "Address and access",
        detail = accessSummary(state.options),
        selected = focus == ShareFocus.ThisPc,
        onClick = { onFocus(ShareFocus.ThisPc) },
        leading = { RowIcon(Icons.Rounded.Computer) }
    )

    state.client?.let { who ->
        Overline("Watching now")
        ListRow(
            title = who,
            detail = state.stats?.live?.let { if (it.verified) "paired, verified" else "not paired: this session only" } ?: "starting",
            selected = focus == ShareFocus.Session,
            onClick = { onFocus(ShareFocus.Session) },
            leading = { Avatar(who, live = true) }
        ) {
            PulseDot(MaterialTheme.colorScheme.primary)
        }
    }

    Overline("Paired devices")
    for (device in state.deviceList) {
        ListRow(
            title = device.name,
            detail = if (state.options.input) "may watch and control" else "may watch at any time",
            selected = (focus as? ShareFocus.Paired)?.device == device,
            onClick = { onFocus(ShareFocus.Paired(device)) },
            leading = { Avatar(device.name) }
        )
    }
    PairRow(state)
}

/** One line on who may do what, under "Address and access". */
private fun accessSummary(o: Options): String = when (o.watch) {
    WATCH_PAIRED -> "only paired devices may watch"
    WATCH_OPEN -> "anyone on this network may watch"
    else -> "others ask before watching"
}

// ----------------------------------------------------------------------
// The detail
// ----------------------------------------------------------------------

/** Where to connect, what this PC is, who may watch and control it. */
@Composable
private fun ThisPcDetail(state: AppState) {
    val o = state.options
    PaneTitle("This PC", state.fingerprint?.let { "fingerprint $it" } ?: "no key yet: it is made the first time you pair", mono = state.fingerprint != null)
    Spacer(Modifier.height(6.dp))
    if (state.running) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FigureTile("Connect to", state.recommended ?: "none", "the address of the local network", Modifier.weight(1f))
            FigureTile("Port", "${o.port}", "control, encrypted", Modifier.weight(1f))
        }
        if (state.addresses.size > 1) Hint("Addresses of this PC: " + state.addresses.joinToString("   ") { "$it" })
    } else {
        Hint("Nothing listens until you press Start, and only on the addresses of the local network.")
    }

    Overline("Access")
    val locked = state.running
    if (locked) Hint("Stop sharing to change these.")
    Choice(
        "Devices that never paired",
        when (o.watch) {
            WATCH_PAIRED -> "Only paired devices can open a session."
            WATCH_OPEN -> "Anyone on the local network can watch, without asking. Not recommended."
            else -> "They may watch after you say yes here, one at a time. Never while a pairing PIN is on screen."
        },
        listOf(WATCH_PAIRED to "Never", WATCH_ASK to "Ask me", WATCH_OPEN to "Always"),
        o.watch,
        !locked
    ) { state.update(o.copy(watch = it)) }
    SwitchSetting(
        "Paired devices may control this PC",
        "Experimental. Never devices that only watch." + if (LinuxDesktop.isLinux) " On Wayland the desktop asks once more in its own dialog." else "",
        o.input,
        !locked
    ) { on ->
        if (on) state.controlWarning = { state.update(state.options.copy(input = true)) } else state.update(o.copy(input = false))
    }
    if (o.audioPort > 0) {
        FactRow(
            Icons.Rounded.GraphicEq,
            "Sound",
            if (o.audioOpen) "Goes to every WiFi Audio Streaming client of the network, not encrypted." else "Goes to the viewer only."
        )
    }
    if (o.watch == WATCH_OPEN) Warning("Anyone on this network can watch this screen without asking.")
    if (o.audioPort > 0 && o.audioOpen) Warning("The sound is open to every WiFi Audio Streaming client of the network, and WFAS is not encrypted.")
}

/** The device watching now: what it receives and how the network carries it. */
@Composable
private fun SessionDetail(state: AppState) {
    val who = state.client ?: return
    val live = state.stats?.live
    PaneTitle(who, live?.let { if (it.verified) "paired, verified  -  ${it.peer}" else "not paired, watching this session only  -  ${it.peer}" } ?: "starting the session")
    Spacer(Modifier.height(6.dp))
    if (live == null) {
        Hint("The first picture is on its way.")
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FigureTile("Picture", "${live.width}x${live.height}", "${live.fps} fps, ${Wfss.codecName(live.codec)}", Modifier.weight(1f))
        FigureTile("Network", mbps(live.sentBps), "loss %.1f%%, estimate %s".format(live.lossPermille / 10.0, mbps(live.estimate)), Modifier.weight(1f))
        FigureTile("Delay", "${live.rttMs} ms", live.profile.label, Modifier.weight(1f))
    }
    if (live.starved) Warning("The network is too slow for the fixed settings: set them to Auto to let the picture adapt.")
    state.stats?.times?.let {
        Hint("this PC: capture %.1f ms, convert %.1f ms, encode %.1f ms".format(it.grab, it.convert, it.encode))
    }

    Overline("This device may")
    FactRow(
        Icons.Rounded.Visibility,
        "Watch",
        if (live.verified) "At any time, without asking: it is paired." else "This session only: it never paired with this PC."
    )
    FactRow(
        Icons.Rounded.Mouse,
        "Control this PC",
        if (live.verified && state.options.input) "Yes, while it asks for it. Experimental, not audited." else "No."
    )
}

/** A paired device: its name, its identity, rename and remove. */
@Composable
private fun PairedDetail(state: AppState, device: Device) {
    PaneTitle(device.name, device.fingerprint, mono = true)
    Spacer(Modifier.height(4.dp))
    DeviceActions(device, onRename = { state.rename(device, it) }, onForget = { state.forget(device) })
    Overline("This device may")
    FactRow(Icons.Rounded.Visibility, "Watch this PC", "At any time, without asking, while this PC is sharing.")
    FactRow(Icons.Rounded.Mouse, "Control this PC", if (state.options.input) "Yes, for all paired devices (Settings, Access). Experimental." else "No.")
    FactRow(Icons.Rounded.Shield, "What is kept about it", "Its key and its name. No address, no dates, no count of sessions.")
}
