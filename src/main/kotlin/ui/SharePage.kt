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
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
 * Sharing this PC (this PC is T). On the left: what is going on, Start or
 * Stop, the two ways to pair one more device (a code or a PIN, WFAS v3
 * section 13), who is watching now and the paired devices. On the right:
 * whatever is selected there. Who may watch, and whether a question is
 * asked, is set for each paired device.
 */

private sealed interface ShareFocus {
    data object ThisPc : ShareFocus
    data class Viewer(val id: Long) : ShareFocus
    data class Paired(val pair: Int) : ShareFocus
}

@Composable
fun SharePage(state: AppState) {
    var focus by remember { mutableStateOf<ShareFocus>(ShareFocus.ThisPc) }
    val shown = when (val f = focus) {
        is ShareFocus.Viewer -> if (state.viewers.any { it.id == f.id }) f else ShareFocus.ThisPc
        is ShareFocus.Paired -> if (state.pairs.any { it.id == f.pair }) f else ShareFocus.ThisPc
        else -> f
    }
    TwoPanes(
        list = { ShareList(state, shown) { focus = it } },
        detail = {
            AnimatedContent(shown, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(90)) }, label = "shareDetail") { now ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (now) {
                        ShareFocus.ThisPc -> ThisPcDetail(state)
                        is ShareFocus.Viewer -> state.viewers.firstOrNull { it.id == now.id }?.let { ViewerDetail(state, it) }
                        is ShareFocus.Paired -> state.pairs.firstOrNull { it.id == now.pair }?.let { PairDetail(state, it) }
                    }
                    Spacer(Modifier.height(8.dp))
                    EventList(state)
                }
            }
        }
    )
}

@Composable
private fun ShareList(state: AppState, focus: ShareFocus, onFocus: (ShareFocus) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val watched = state.viewers.any { it.admitted }
    val (blob, colour, onColour) = when {
        state.controlled -> Triple(Blob.ALERT, scheme.errorContainer, scheme.onErrorContainer)
        watched -> Triple(Blob.LIVE, scheme.primary, scheme.onPrimary)
        state.running -> Triple(Blob.WAITING, scheme.primaryContainer, scheme.onPrimaryContainer)
        else -> Triple(Blob.CIRCLE, scheme.secondaryContainer, scheme.onSecondaryContainer)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        MorphingBlob(blob, colour, Modifier.size(60.dp), spin = state.running && !watched) {
            Icon(Icons.Rounded.Cast, contentDescription = null, tint = onColour, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(16.dp))
        PaneTitle(
            title = when {
                state.controlled -> "Controlled"
                watched -> "Watched"
                state.running -> "Sharing this PC"
                else -> "Not sharing"
            },
            detail = when {
                state.hostError != null -> "WFSS unavailable"
                state.running -> if (state.listening > 0) "paired devices can find it" else "no local network right now"
                else -> "nothing listens until you start"
            }
        )
    }
    state.hostError?.let { Warning(it) }
    if (state.running) {
        Button(onClick = { state.stop() }, shape = groupShape(0, 1), colors = dangerColors()) {
            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Stop")
        }
    } else {
        Button(onClick = { state.start() }, enabled = state.hostReady, shape = groupShape(0, 1)) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Start")
        }
    }

    ListRow(
        title = "This PC",
        detail = deviceName(state.options),
        selected = focus == ShareFocus.ThisPc,
        onClick = { onFocus(ShareFocus.ThisPc) },
        leading = { RowIcon(Icons.Rounded.Computer) }
    )

    Overline("Pair a device")
    ListRow(
        title = "Show a code",
        detail = "the other device types it, or reads it from the screen",
        selected = false,
        onClick = { state.openPairing(pin = false) },
        leading = { RowIcon(Icons.Rounded.QrCode) }
    )
    ListRow(
        title = "Show a PIN",
        detail = "eight digits; both screens then show the same six",
        selected = false,
        onClick = { state.openPairing(pin = true) },
        leading = { RowIcon(Icons.Rounded.Pin) }
    )

    if (state.viewers.isNotEmpty()) {
        Overline("Watching now")
        for (v in state.viewers) {
            ListRow(
                title = v.name.ifEmpty { "(no name)" },
                detail = when {
                    v.controlling -> "controls this PC"
                    !v.admitted -> "waiting for your yes"
                    v.guest -> "guest, declared name"
                    else -> "watching"
                },
                selected = focus == ShareFocus.Viewer(v.id),
                onClick = { onFocus(ShareFocus.Viewer(v.id)) },
                leading = { Avatar(v.name, live = v.admitted) }
            )
        }
        OutlinedButton(onClick = { state.stopAll() }) { Text("Close everything") }
    }

    Overline("Paired devices")
    if (state.pairs.isEmpty()) Hint("None yet: pair one with a code or a PIN.")
    for (p in state.pairs) {
        ListRow(
            title = p.name.ifEmpty { "(no name)" },
            detail = pairSummary(p),
            selected = focus == ShareFocus.Paired(p.id),
            onClick = { onFocus(ShareFocus.Paired(p.id)) },
            leading = { Avatar(p.name.ifEmpty { p.code }) }
        )
    }
}

@Composable
private fun ThisPcDetail(state: AppState) {
    val o = state.options
    PaneTitle("This PC", "declared to a device when pairing: ${deviceName(o)}")
    state.stats?.let { s ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            FigureTile("Picture", "${s.width}x${s.height}", "${s.fps} fps", Modifier.weight(1f))
            FigureTile("Bitrate", "%.1f Mbps".format(s.mbps), s.encoder, Modifier.weight(1f))
        }
    }
    if (LinuxDesktop.isLinux) {
        Choice(
            "Screen for the viewers",
            when (o.screenMode) {
                SCREEN_EXTEND -> "a new virtual screen next to this one; no control"
                SCREEN_ONLY -> "the virtual screen alone: the screens of this PC turn off while someone watches, and come back by themselves; no control"
                else -> "the screen of this PC, as it is"
            } + if (o.screenMode != SCREEN_MIRROR) " (KDE Plasma)" else "",
            listOf(SCREEN_MIRROR to "Mirror", SCREEN_EXTEND to "Extend", SCREEN_ONLY to "Only WFSS"),
            o.screenMode
        ) { state.update(o.copy(screenMode = it)) }
        // The place matters in Extend only: Only WFSS has no screen to be next to.
        if (o.screenMode == SCREEN_EXTEND) {
            Choice(
                "Where the virtual screen goes",
                null,
                listOf("left" to "Left", "right" to "Right", "above" to "Above", "below" to "Below"),
                o.screenSide
            ) { state.update(o.copy(screenSide = it, screenPlace = "")) }
            val live = state.screenMap
            if (live != null) {
                Hint("Drag the WFSS screen next to another one, then Apply. The picture goes on while it moves.")
                ScreenMap(live.first, live.second) { x, y -> state.placeVirtual(live.first, x, y) }
            } else if (!state.running) {
                androidx.compose.runtime.LaunchedEffect(o.screenMode) { state.refreshScreenPreview() }
                val physical = state.screenPreview?.filter { it.enabled }.orEmpty()
                val preview = previewVirtual(physical, o.screenSide, o.screenPlace)
                if (preview != null) {
                    Hint("Drag the WFSS screen next to another one, then Apply: it goes there at the next Start. Its size is the one the desktop gives it.")
                    ScreenMap(physical + preview, PREVIEW_NAME) { x, y -> state.placeVirtual(physical, x, y) }
                } else if (state.screenPreview == null) {
                    Hint("The screens of this PC cannot be read here (KDE Plasma with kscreen-doctor is needed).")
                }
            }
        }
    }
    if (state.addresses.isNotEmpty()) Hint("Addresses of this PC: " + state.addresses.joinToString("   ") { it.address })
    FactRow(Icons.Rounded.Shield, "Pairs and keys", "in an archive encrypted with a key kept by ${DesktopArchive.label}")
    FactRow(Icons.Rounded.Visibility, "Who may watch", "only paired devices, each as you set it: never, ask every time, always")
    FactRow(Icons.Rounded.Mouse, "Control", if (o.screenMode != SCREEN_MIRROR) "never with a virtual screen" else if (o.input) "may be asked, with a yes and a code every time (not proved on any desktop yet)" else "off (Settings, Access)")
    FactRow(Icons.Rounded.GraphicEq, "Sound", if (o.audioInternal) "shared with the picture, encrypted" else "off")
    FactRow(Icons.Rounded.Key, "Discovery", "no announcements: a paired device finds this PC with probes only it can make")
}

@Composable
private fun ViewerDetail(state: AppState, v: WfssViewer) {
    PaneTitle(v.name.ifEmpty { "(no name)" }, v.address, mono = true)
    if (v.guest) Hint("A guest: the name was declared by that device and is not verified.")
    Field("State", when {
        v.controlling -> "controls this PC"
        !v.admitted -> "waiting for your yes"
        else -> "watching" + if (v.audio) " and listening" else ""
    })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { state.kick(v) }, colors = dangerColors()) { Text("Remove") }
        if (v.controlling) OutlinedButton(onClick = { state.stopAndRevoke() }) { Text("Stop and revoke") }
    }
    Hint("Remove closes its session; with permission Always, its requests pause for 60 s.")
}
