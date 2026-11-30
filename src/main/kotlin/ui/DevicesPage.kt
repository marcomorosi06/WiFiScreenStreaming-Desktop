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
 * The two lists of paired devices: those that may connect to this PC, and
 * the transmitters this PC paired with to watch them. On the right the
 * selected one, with rename (only names this PC gave) and remove.
 */

/** A device of one of the two lists, and which list. */
private data class Picked(val device: Device, val transmitter: Boolean)

@Composable
fun DevicesPage(state: AppState) {
    var picked by remember { mutableStateOf<Picked?>(null) }
    LaunchedEffect(Unit) { state.refreshDevices() }
    // Removed from its list: nothing is selected any more.
    val shown = picked?.takeIf { (if (it.transmitter) state.transmitterList else state.deviceList).contains(it.device) }

    TwoPanes(
        list = {
            PaneTitle("Paired devices", "${state.deviceList.size + state.transmitterList.size} in all")
            Overline("May connect to this PC")
            for (device in state.deviceList) {
                ListRow(
                    title = device.name,
                    detail = device.fingerprint,
                    monoDetail = true,
                    selected = shown == Picked(device, false),
                    onClick = { picked = Picked(device, false) },
                    leading = { Avatar(device.name) }
                )
            }
            PairRow(state)
            Overline("This PC paired with")
            if (state.transmitterList.isEmpty()) Hint("None. A transmitter appears here after this PC paired with it from Watch.")
            for (device in state.transmitterList) {
                ListRow(
                    title = device.name,
                    detail = device.fingerprint,
                    monoDetail = true,
                    selected = shown == Picked(device, true),
                    onClick = { picked = Picked(device, true) },
                    leading = { Avatar(device.name) }
                )
            }
        },
        detail = {
            AnimatedContent(shown, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(90)) }, label = "deviceDetail") { now ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (now == null) NoDevice(state) else DeviceDetail(state, now)
                }
            }
        }
    )
}

@Composable
private fun NoDevice(state: AppState) {
    PaneTitle("This PC", state.fingerprint ?: "no key yet: it is made the first time you pair", mono = state.fingerprint != null)
    Overline("How pairing works")
    FactRow(Icons.Rounded.Computer, "To be watched", "Pair a device, here or under the paired devices of Share: this PC shows eight digits to type on the other device.")
    FactRow(Icons.Rounded.Visibility, "To watch", "Watch, type the eight digits the transmitter shows.")
    FactRow(Icons.Rounded.Shield, "Both ways", "Both screens then show the same code: say yes only if it is the same.")
    FactRow(Icons.Rounded.Lock, "Stored", "The key of this PC and the two lists, on this PC only, readable by your user only.")
}

@Composable
private fun DeviceDetail(state: AppState, picked: Picked) {
    val device = picked.device
    PaneTitle(device.name, device.fingerprint, mono = true)
    Spacer(Modifier.height(4.dp))
    if (picked.transmitter) {
        DeviceActions(device, onRename = null, onForget = { state.forgetTransmitter(device) })
        Overline("What it means")
        FactRow(Icons.Rounded.Visibility, "This PC may watch it", "Recognised by its key: when this PC watches it, nobody else can answer in its place unnoticed.")
    } else {
        DeviceActions(device, onRename = { state.rename(device, it) }, onForget = { state.forget(device) })
        Overline("What it means")
        FactRow(Icons.Rounded.Visibility, "It may watch this PC", "At any time, without asking, while this PC is sharing.")
    }
    FactRow(Icons.Rounded.Shield, "What is kept about it", "Its key and its name. No address, no dates, no count of sessions.")
}

/**
 * The last row of the devices that may connect to this PC: pairing one
 * more. It opens the pairing window (a PIN on this PC, to type on the
 * other device); pressed again while it is open, it closes it.
 */
@Composable
fun PairRow(state: AppState) {
    val open = state.pairingPin != null
    ListRow(
        title = if (open) "Close pairing" else "Pair a device",
        detail = if (open) "the PIN is on screen" else "once per device: this PC shows a PIN to type there",
        selected = false,
        onClick = { if (open) state.closePairing() else state.openPairing() },
        leading = {
            Icon(
                Icons.Rounded.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 10.dp).size(20.dp)
            )
        }
    )
}

/**
 * Rename (when the name is this PC's to give) and remove. Removing asks
 * once more, in place: Keep comes first.
 */
@Composable
fun DeviceActions(device: Device, onRename: ((String) -> Unit)?, onForget: () -> Unit) {
    var editing by remember(device) { mutableStateOf(false) }
    var name by remember(device) { mutableStateOf(device.name) }
    var confirm by remember(device) { mutableStateOf(false) }
    if (editing && onRename != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(NAME_LIMIT) },
                label = { Text("Name") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.width(280.dp)
            )
            ButtonGroup {
                FilledTonalButton(onClick = { editing = false; name = device.name }, shape = groupShape(0, 2)) { Text("Cancel") }
                Button(onClick = { onRename(WssText.clean(name)); editing = false }, shape = groupShape(1, 2)) { Text("Save") }
            }
        }
        return
    }
    if (confirm) {
        Hint("It is disconnected at once if it is connected, and needs to pair again to come back.")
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
