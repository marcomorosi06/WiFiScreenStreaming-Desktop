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
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.QrCode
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
import androidx.compose.ui.unit.dp

import androidx.compose.ui.text.font.FontFamily

/*
 * Module: ui/watch
 *
 * Watching another device (this PC is R). On the left: the paired
 * devices, and the two ways to pair with one more: type the code it shows,
 * or pick it among the devices near by that show a PIN (WFAS v3 13.1). On
 * the right: the selected device with Watch, the pairing in progress, or
 * the session running. A paired device is found by the probes of WFAS v3,
 * which only the two devices of the pair can make: nothing is announced.
 */

private sealed interface WatchFocus {
    data class Paired(val pair: Int) : WatchFocus
    data object ByCode : WatchFocus
    data object ByPin : WatchFocus
}

@Composable
fun WatchPage(state: AppState) {
    var picked by remember { mutableStateOf<WatchFocus?>(null) }
    val focus = when (val p = picked) {
        is WatchFocus.Paired -> if (state.pairs.any { it.id == p.pair }) p else null
        else -> p
    } ?: state.pairs.firstOrNull()?.let { WatchFocus.Paired(it.id) } ?: WatchFocus.ByCode
    // The PIN beacons are listened to only while that pane is open.
    DisposableEffect(focus == WatchFocus.ByPin) {
        if (focus == WatchFocus.ByPin) state.startBeacons()
        onDispose { if (focus == WatchFocus.ByPin) state.stopBeacons() }
    }

    TwoPanes(
        list = { WatchList(state, focus) { picked = it } },
        detail = {
            val shown: Any = if (state.watching != null) "watching" else if (state.clientPairing != null) "pairing" else focus
            AnimatedContent(
                targetState = shown,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(90)) },
                label = "watchDetail"
            ) { now ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (now) {
                        "watching" -> WatchingDetail(state)
                        "pairing" -> ClientPairingDetail(state)
                        is WatchFocus.Paired -> state.pairs.firstOrNull { it.id == now.pair }?.let { PairedWatchDetail(state, it) }
                        WatchFocus.ByCode -> CodeDetail(state)
                        WatchFocus.ByPin -> PinDetail(state)
                    }
                    HowToWatch(state)
                    Spacer(Modifier.height(8.dp))
                    EventList(state)
                }
            }
        }
    )
}

@Composable
private fun WatchList(state: AppState, focus: WatchFocus, onFocus: (WatchFocus) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (blob, colour, onColour) = when {
        state.watchOpen -> Triple(Blob.LIVE, scheme.primary, scheme.onPrimary)
        state.watching != null -> Triple(Blob.LOOKING, scheme.primaryContainer, scheme.onPrimaryContainer)
        else -> Triple(Blob.CIRCLE, scheme.secondaryContainer, scheme.onSecondaryContainer)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        MorphingBlob(blob, colour, Modifier.size(60.dp), spin = state.watching != null && !state.watchOpen) {
            Icon(Icons.Rounded.Visibility, contentDescription = null, tint = onColour, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(16.dp))
        PaneTitle(
            title = if (state.watching != null) state.watchStatus.ifEmpty { "Connecting" } else "Watch another device",
            detail = if (state.watching != null) "encrypted, verified by the pair" else "paired devices only"
        )
    }
    if (state.watching != null) {
        Spacer(Modifier.height(4.dp))
        Button(onClick = { state.stopWatching() }, colors = dangerColors(), shape = groupShape(0, 1)) { Text("Stop watching") }
    }

    Overline("Paired devices")
    if (state.pairs.isEmpty()) Hint("No device yet: pair with one below.")
    for (p in state.pairs) {
        ListRow(
            title = p.name.ifEmpty { "(no name)" },
            detail = if (p.suspect || p.blockedAsWatcher) "ALARM: pair again" else "code ${p.code}",
            monoDetail = true,
            selected = focus == WatchFocus.Paired(p.id),
            onClick = { onFocus(WatchFocus.Paired(p.id)) },
            leading = { Avatar(p.name.ifEmpty { p.code }, live = state.watching == p.id && state.watchOpen) }
        )
    }

    Overline("Pair with a device")
    ListRow(
        title = "Type its code",
        detail = "the 52 characters it shows (Share, Show a code)",
        selected = focus == WatchFocus.ByCode,
        onClick = { onFocus(WatchFocus.ByCode) },
        leading = { RowIcon(Icons.Rounded.QrCode) }
    )
    ListRow(
        title = "With a PIN",
        detail = "pick it among the devices near by that show a PIN",
        selected = focus == WatchFocus.ByPin,
        onClick = { onFocus(WatchFocus.ByPin) },
        leading = { RowIcon(Icons.Rounded.Pin) }
    )
}

@Composable
private fun PairedWatchDetail(state: AppState, p: WfssPair) {
    PaneTitle(p.name.ifEmpty { "(no name)" }, "code of the pair ${p.code}", mono = true)
    val blocked = p.suspect || p.blockedAsWatcher
    if (blocked) Warning("Alarm on this pair: nothing is opened with it. Remove it (Devices) and pair again.")
    Button(onClick = { state.watch(p.id) }, enabled = !blocked && state.watching == null && state.hostReady, shape = groupShape(0, 1)) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Watch")
    }
    Hint("This PC looks for it on the network for up to two minutes.")
}

/** Pairing by typing the code the other device shows. */
@Composable
private fun CodeDetail(state: AppState) {
    var code by remember { mutableStateOf("") }
    var guest by remember { mutableStateOf(false) }
    PaneTitle("Pair with a code", "On the other device: Share, Show a code. Type the 52 characters here; dashes and spaces do not matter.")
    OutlinedTextField(
        value = code,
        onValueChange = { code = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' || c == ' ' || c == ':' }.take(80) },
        label = { Text("Code") },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.width(520.dp)
    )
    if (state.pairingBlocked) Hint("Stop sharing to pair a device: while the digits are shown the pictures stop for everyone.")
    SwitchSetting("As a guest", "Only for one session; nothing is written on either device.", guest) { guest = it }
    Button(
        onClick = { state.pairWithCode(code, guest) },
        enabled = code.count { it.isLetterOrDigit() } >= 52 && state.hostReady && !state.pairingBlocked,
        shape = groupShape(0, 1)
    ) {
        Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Pair")
    }
}

/** Pairing with a PIN: the devices near by that show one, and the eight digits. */
@Composable
private fun PinDetail(state: AppState) {
    var chosen by remember { mutableStateOf<WfssBeacon?>(null) }
    var pin by remember { mutableStateOf("") }
    var guest by remember { mutableStateOf(false) }
    PaneTitle("Pair with a PIN", "On the other device: Share, Show a PIN. Pick it here, type its eight digits, then compare the six digits both screens show.")
    if (state.beacons.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot(MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Hint("Looking for devices that show a PIN. Their names are declared by them and not verified.")
        }
    }
    for (b in state.beacons) {
        ListRow(
            title = b.name.ifEmpty { "(no name)" },
            detail = b.address + if (b.used != 0) "  (already used)" else "",
            monoDetail = true,
            selected = chosen?.nonce?.contentEquals(b.nonce) == true,
            onClick = { chosen = b },
            leading = { Avatar(b.name.ifEmpty { b.address }) }
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = pin,
            onValueChange = { pin = it.filter { c -> c.isDigit() }.take(8) },
            label = { Text("PIN") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.width(180.dp)
        )
        Button(
            onClick = { chosen?.let { state.pairWithPin(it, pin, guest) } },
            enabled = chosen != null && pin.length == 8 && state.hostReady && !state.pairingBlocked,
            shape = groupShape(0, 1)
        ) {
            Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Pair")
        }
    }
    if (state.pairingBlocked) Hint("Stop sharing to pair a device: while the digits are shown the pictures stop for everyone.")
    SwitchSetting("As a guest", "Only for one session; nothing is written on either device.", guest) { guest = it }
}

/** A pairing in progress, its comparison of the six digits, or why it failed. */
@Composable
private fun ClientPairingDetail(state: AppState) {
    val c = state.clientPairing ?: return
    when (c.stage) {
        "compare" -> {
            PaneTitle("Same six digits on the other device?")
            Text("%06d".format(c.code ?: 0).chunked(3).joinToString(" "), style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Monospace)
            Hint("Say yes only if the other device shows exactly these digits.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { state.confirmPairCode(false) }) { Text("They are different") }
                OutlinedButton(onClick = { state.confirmPairCode(true) }) { Text("They are the same") }
            }
        }
        "failed" -> {
            PaneTitle("Not paired")
            Text(c.failed ?: "the pairing did not complete", style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = { state.cancelClientPairing() }) { Text("Close") }
        }
        else -> {
            PaneTitle(if (c.stage == "waiting") "Waiting for the other device" else "Pairing")
            Hint(
                when {
                    c.stage == "waiting" -> "The pairing starts when the window of the other device is found on this network."
                    c.pin -> "The other device asks its person; then both screens show six digits."
                    else -> "Say yes on the other device, and you are done. With a code there are no digits to compare: the code itself proves it is that device."
                }
            )
            OutlinedButton(onClick = { state.cancelClientPairing() }) { Text("Cancel") }
        }
    }
}

@Composable
private fun WatchingDetail(state: AppState) {
    val p = state.pairs.firstOrNull { it.id == state.watching }
    PaneTitle(p?.name ?: "Watching", p?.code?.let { "code of the pair $it" }, mono = true)
    Text(state.watchStatus, style = MaterialTheme.typography.bodyLarge)
    Hint("The picture opens in its own window. WFSS never asks you for a password inside the remote screen. If you see the band, you are typing on the computer of ${p?.name ?: "the other device"}.")
}

/** Sound and control: how the next session is asked for. */
@Composable
private fun HowToWatch(state: AppState) {
    val o = state.options
    Overline("How to watch")
    SwitchSetting("Play the sound", "Encrypted like the picture.", o.rxAudio) { state.update(o.copy(rxAudio = it)) }
    SwitchSetting(
        "Ask for control when possible",
        "The session is opened with control possible; control itself is asked from the viewer, and the person on the other device types the code shown there.",
        o.rxControl
    ) { on ->
        if (on) state.controlWarning = { state.update(state.options.copy(rxControl = true)) } else state.update(o.copy(rxControl = false))
    }
    SwitchSetting(
        "Ask for control at the first click",
        "A click, a key or a scroll in the picture asks for control when it is not yours: at the start, and again after it expired, " +
            "the screen there was locked or it was busy; never after a no or Stop and revoke. Made for a computer that allows this one " +
            "without confirmation: then the click is enough. The click itself is not sent.",
        o.rxControlAuto,
        enabled = o.rxControl
    ) { state.update(o.copy(rxControlAuto = it)) }
    Folded("More", "Sound delay: ${o.rxSoundDelay} ms") {
        Choice(
            "Sound delay",
            "The sound kept ready before the speakers of this PC. Less: the sound follows the picture more closely, " +
                "but a busy Wi-Fi makes gaps. Every device watching plays the sound at the same moment; " +
                "give them the same delay. From the next time you watch.",
            SOUND_DELAYS.map { it to "$it ms" },
            o.rxSoundDelay
        ) { state.update(o.copy(rxSoundDelay = it)) }
    }
}
