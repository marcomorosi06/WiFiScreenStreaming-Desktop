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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/*
 * Module: ui/watch
 *
 * Watching another device. On the left: what is going on, then the
 * transmitters that announced themselves on the local network and the way
 * to type an address. On the right: the selected one with Watch and the
 * optional PIN, the running session, or the reason a connection was
 * refused. The search runs only while this page is open.
 */

/** What the right pane of Watch shows when nothing is running. */
private sealed interface WatchFocus {
    data class Found(val transmitter: FoundTransmitter) : WatchFocus
    data object ByAddress : WatchFocus
}

@Composable
fun WatchPage(state: AppState) {
    // Listening for announcements only while this page is open.
    DisposableEffect(Unit) {
        state.startFinder()
        onDispose { state.stopFinder() }
    }
    var picked by remember { mutableStateOf<WatchFocus?>(null) }
    // A transmitter that stopped announcing itself is not offered any more.
    val focus = when (val p = picked) {
        is WatchFocus.Found -> if (p.transmitter in state.found) p else null
        else -> p
    } ?: state.found.firstOrNull()?.let { WatchFocus.Found(it) } ?: WatchFocus.ByAddress

    TwoPanes(
        list = { WatchList(state, focus) { picked = it } },
        detail = {
            val refusal = state.receiveRefusal
            val shown: Any = refusal ?: if (state.receiving) "receiving" else focus
            AnimatedContent(
                targetState = shown,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(90)) },
                label = "watchDetail"
            ) { now ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (now) {
                        is ReceiveRefusal -> RefusalDetail(state, now)
                        is WatchFocus.Found -> FoundDetail(state, now.transmitter)
                        WatchFocus.ByAddress -> AddressDetail(state)
                        else -> ReceivingDetail(state)
                    }
                    HowToWatch(state)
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
private fun WatchList(state: AppState, focus: WatchFocus, onFocus: (WatchFocus) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val unverified = state.receiving && state.receivingFrom != null && !state.receivingVerified
    val (blob, colour, onColour) = when {
        state.receiveRefusal != null || unverified -> Triple(Blob.ALERT, scheme.errorContainer, scheme.onErrorContainer)
        state.receiving && state.receivingFrom != null -> Triple(Blob.LIVE, scheme.primary, scheme.onPrimary)
        state.receiving -> Triple(Blob.WAITING, scheme.primaryContainer, scheme.onPrimaryContainer)
        else -> Triple(Blob.LOOKING, scheme.secondaryContainer, scheme.onSecondaryContainer)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        MorphingBlob(blob, colour, Modifier.size(60.dp), spin = !state.receiving || state.receivingFrom == null) {
            Icon(Icons.Rounded.Visibility, contentDescription = null, tint = onColour, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(16.dp))
        PaneTitle(
            title = when {
                state.receiving -> state.receivingFrom?.let { "Watching $it" } ?: "Connecting"
                state.receiveRefusal != null -> "Not connected"
                else -> "Watch another device"
            },
            detail = when {
                state.receiving && unverified -> "not verified"
                state.receiving -> "encrypted"
                else -> "looking on the local network"
            }
        )
    }
    if (state.receiving) {
        Spacer(Modifier.height(4.dp))
        Button(onClick = { state.stopReceiving() }, colors = dangerColors(), shape = groupShape(0, 1)) { Text("Disconnect") }
    }

    Overline("On this network")
    if (state.found.isEmpty()) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            PulseDot(MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Hint("Looking for transmitters. Only what they announce here is shown, and only while this page is open.")
        }
    }
    for (t in state.found) {
        ListRow(
            title = t.name,
            detail = "${t.address}:${t.port}",
            monoDetail = true,
            selected = !state.receiving && focus == WatchFocus.Found(t),
            onClick = { onFocus(WatchFocus.Found(t)) },
            leading = { Avatar(t.name, live = state.receiving && state.receivingFrom == t.name) }
        )
    }

    Overline("By hand")
    ListRow(
        title = "By address",
        detail = "a numeric address of the local network",
        selected = !state.receiving && focus == WatchFocus.ByAddress,
        onClick = { onFocus(WatchFocus.ByAddress) },
        leading = { RowIcon(Icons.Rounded.Lan) }
    )
}

// ----------------------------------------------------------------------
// The detail
// ----------------------------------------------------------------------

/** A transmitter that announced itself: Watch, or pair while connecting. */
@Composable
private fun FoundDetail(state: AppState, t: FoundTransmitter) {
    var pin by remember(t) { mutableStateOf("") }
    PaneTitle(t.name, "${t.address}:${t.port}", mono = true)
    Spacer(Modifier.height(4.dp))
    Button(onClick = { state.receive(t.address, t.port, null, listedAs = t.name) }, enabled = !state.receiving, shape = groupShape(0, 1)) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Watch")
    }
    Overline("Pair while connecting")
    Hint("Only the first time: on the transmitter press \"Pair a device\", type the eight digits it shows, then compare the code both screens show.")
    PinRow(pin, { pin = it }, enabled = !state.receiving) { state.receive(t.address, t.port, pin, listedAs = t.name) }
}

/** An address typed by hand. Names are never looked up. */
@Composable
private fun AddressDetail(state: AppState) {
    var address by remember { mutableStateOf("") }
    var port by remember { mutableStateOf(state.options.port.toString()) }
    var pin by remember { mutableStateOf("") }
    PaneTitle("By address", "A numeric address of the local network, as the transmitter shows it. Names are never looked up.")
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it.filter { c -> c.isDigit() || c == '.' }.take(15) },
            label = { Text("Address") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.width(200.dp)
        )
        OutlinedTextField(
            value = port,
            onValueChange = { port = it.filter { c -> c.isDigit() }.take(5) },
            label = { Text("Port") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.width(100.dp)
        )
    }
    OutlinedTextField(
        value = pin,
        onValueChange = { pin = it.filter { c -> c.isDigit() }.take(8) },
        label = { Text("PIN to pair (only the first time)") },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.width(310.dp)
    )
    Button(
        onClick = { state.receive(address, port.toIntOrNull()?.coerceIn(1, 65535) ?: state.options.port, pin.ifBlank { null }) },
        enabled = !state.receiving && address.isNotBlank() && (pin.isEmpty() || pin.length == 8),
        shape = groupShape(0, 1)
    ) {
        Icon(if (pin.isBlank()) Icons.Rounded.PlayArrow else Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (pin.isBlank()) "Watch" else "Pair and watch")
    }
}

/** The session being received: from whom, whether it is verified, what it is doing. */
@Composable
private fun ReceivingDetail(state: AppState) {
    val unverified = state.receivingFrom != null && !state.receivingVerified
    PaneTitle(state.receivingFrom ?: "Connecting", if (state.receivingVerified) "paired, verified" else null)
    if (unverified) {
        Warning("Not verified: this PC never paired with that transmitter. Compare the code shown in the viewer with the one on the transmitter.")
    }
    if (state.receivingStatus.isNotEmpty()) {
        Text(state.receivingStatus, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}

/**
 * A transmitter that did not prove to be a paired one. Nothing was opened.
 * Pairing with its PIN is the way forward; watching it anyway is offered
 * only as a separate, deliberate step, and when it looks like impersonation
 * that step takes a second confirmation.
 */
@Composable
private fun RefusalDetail(state: AppState, refusal: ReceiveRefusal) {
    var sure by remember(refusal) { mutableStateOf(false) }
    var pin by remember(refusal) { mutableStateOf("") }
    PaneTitle(if (refusal.suspicious) "This may not be the device you think" else "Not a paired transmitter", "${refusal.address}:${refusal.port}", mono = true)
    if (refusal.suspicious) {
        Warning(
            "${refusal.address} answered with an identity this PC does not know" +
                (refusal.listedAs?.let { ", under the name \"$it\" of a paired transmitter" } ?: "") +
                ". Someone on this network may be answering in its place. Do not type passwords in what it shows."
        )
    }
    Text(refusal.why, style = MaterialTheme.typography.bodyLarge)
    refusal.fingerprint?.let { Field("Identity that answered", it, mono = true) }

    Overline("Pair with the PIN")
    Hint("On the transmitter press \"Pair a device\": it shows eight digits. Type them here, then compare the code both screens show before saying yes.")
    PinRow(pin, { pin = it }, enabled = !state.receiving) { state.receive(refusal.address, refusal.port, pin, listedAs = refusal.listedAs) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { state.dismissRefusal() }) { Text("Close") }
        if (!refusal.suspicious || sure) {
            TextButton(onClick = { state.watchUnverified(refusal) }) {
                Text(if (refusal.suspicious) "Yes, watch it unverified" else "Watch without verification")
            }
        } else {
            TextButton(onClick = { sure = true }) { Text("Watch anyway...") }
        }
    }
}

/** Eight digits and the button that pairs with them. */
@Composable
private fun PinRow(pin: String, onPin: (String) -> Unit, enabled: Boolean, onPair: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = pin,
            onValueChange = { onPin(it.filter { c -> c.isDigit() }.take(8)) },
            label = { Text("PIN") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.width(180.dp)
        )
        Button(onClick = onPair, enabled = enabled && pin.length == 8, shape = groupShape(0, 1)) {
            Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Pair and watch")
        }
    }
}

/** Sound, control and profile: how the next session is asked for. */
@Composable
private fun HowToWatch(state: AppState) {
    val o = state.options
    Overline("How to watch")
    SwitchSetting("Play the sound", "WFAS, on the local network only.", o.rxAudio) { state.update(o.copy(rxAudio = it)) }
    SwitchSetting(
        "Ask to control the other device",
        "Experimental. Only with a transmitter this PC paired with, only if that side allows it, and only while the Control button of the viewer is on.",
        o.rxControl
    ) { on ->
        if (on) state.controlWarning = { state.update(state.options.copy(rxControl = true)) } else state.update(o.copy(rxControl = false))
    }
    Choice(
        "Preferred profile",
        "What matters most when the network is tight. The transmitter may keep its own.",
        listOf("" to "Transmitter's") + WfssProfile.entries.map { it.key to it.label },
        o.rxProfile
    ) { state.update(o.copy(rxProfile = it)) }
}
