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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Module: ui/settings
 *
 * The settings, by section: the sections on the left, the rows of the
 * selected one on the right. Every change is saved at once (AppState.update);
 * what drives the transmitter cannot change while it runs.
 */

private enum class Section(val label: String, val icon: ImageVector) {
    ACCESS("Access", Icons.Rounded.Lock),
    PICTURE("Picture", Icons.Rounded.AspectRatio),
    SOUND("Sound", Icons.Rounded.GraphicEq),
    NETWORK("Network", Icons.Rounded.Lan),
    APPEARANCE("Appearance", Icons.Rounded.Palette),
    WINDOW("Window", Icons.Rounded.DesktopWindows),
    PRIVACY("Privacy", Icons.Rounded.Shield)
}

@Composable
fun SettingsPage(state: AppState) {
    var section by remember { mutableStateOf(Section.ACCESS) }
    TwoPanes(
        minList = 220.dp,
        maxList = 260.dp,
        list = {
            PaneTitle("Settings")
            Spacer(Modifier.height(6.dp))
            for (s in Section.entries) {
                ListRow(
                    title = s.label,
                    detail = null,
                    selected = s == section,
                    onClick = { section = s },
                    leading = { Icon(s.icon, contentDescription = null, modifier = Modifier.size(20.dp)) }
                )
            }
        },
        detail = {
            val locked = state.running
            AnimatedContent(section, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(90)) }, label = "section") { shown ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PaneTitle(shown.label)
                    if (locked && shown != Section.WINDOW && shown != Section.PRIVACY && shown != Section.APPEARANCE) {
                        Warning("Sharing is on: stop it to change these settings.")
                    }
                    Spacer(Modifier.height(4.dp))
                    when (shown) {
                        Section.PICTURE -> PictureSettings(state, !locked)
                        Section.SOUND -> SoundSettings(state, !locked)
                        Section.NETWORK -> NetworkSettings(state, !locked)
                        Section.ACCESS -> AccessSettings(state, !locked)
                        Section.APPEARANCE -> AppearanceSettings(state)
                        Section.WINDOW -> WindowSettings(state)
                        Section.PRIVACY -> PrivacySettings(state)
                    }
                }
            }
        }
    )
}

@Composable
private fun PictureSettings(state: AppState, enabled: Boolean) {
    val o = state.options
    Group("Picture") {
        SwitchSetting("Send the picture", "Off: this PC only takes commands from paired devices.", o.video, enabled) { state.update(o.copy(video = it)) }
        Choice(
            "Profile",
            WfssProfile.named(o.profile).hint,
            WfssProfile.entries.map { it.key to it.label },
            o.profile,
            enabled
        ) { state.update(o.copy(profile = it)) }
        Choice("Codec", "H.265 needs less bandwidth; not every device decodes it.", listOf(false to "H.264", true to "H.265"), o.hevc, enabled) {
            state.update(o.copy(hevc = it))
        }
    }
    Group("Frame rate") {
        SwitchSetting("Auto", "Lower when the network is tight, never above the maximum.", o.autoFps, enabled) { state.update(o.copy(autoFps = it)) }
        NumberSetting(if (o.autoFps) "Maximum" else "Fixed", "frames per second", o.fps.toLong(), 1L..240L, enabled) { state.update(o.copy(fps = it.toInt())) }
        if (o.autoFps) NumberSetting("Minimum", null, o.minFps.toLong(), 1L..240L, enabled) { state.update(o.copy(minFps = it.toInt())) }
    }
    Group("Size") {
        SwitchSetting("Auto", "Smaller when the network is tight.", o.autoScale, enabled) { state.update(o.copy(autoScale = it)) }
        NumberSetting(if (o.autoScale) "Largest" else "Fixed", "percent of the screen", o.scale.toLong(), 10L..100L, enabled) { state.update(o.copy(scale = it.toInt())) }
        if (o.autoScale) NumberSetting("Smallest", "percent", o.minScale.toLong(), 10L..100L, enabled) { state.update(o.copy(minScale = it.toInt())) }
    }
    Group("Bitrate") {
        SwitchSetting("Auto", "Follows what the network carries.", o.autoBitrate, enabled) { state.update(o.copy(autoBitrate = it)) }
        NumberSetting(if (o.autoBitrate) "Start at" else "Fixed", "kbps", o.bitrate / 1000, 100L..500_000L, enabled) { state.update(o.copy(bitrate = it * 1000)) }
        if (o.autoBitrate) {
            NumberSetting("Lowest", "kbps", o.minBitrate / 1000, 100L..500_000L, enabled) { state.update(o.copy(minBitrate = it * 1000)) }
            NumberSetting("Highest", "kbps, 0 for what the picture needs", o.maxBitrate / 1000, 0L..500_000L, enabled) { state.update(o.copy(maxBitrate = it * 1000)) }
        }
    }
    if (!LinuxDesktop.isLinux) {
        Group("Capture and encoder") {
            NumberSetting("Display", "0 is the first one", o.display.toLong(), 0L..15L, enabled) { state.update(o.copy(display = it.toInt())) }
            if (System.getProperty("os.name", "").lowercase().contains("win")) {
                SwitchSetting("Desktop Duplication (ddagrab)", "Faster than gdigrab on most PCs.", o.dda, enabled) { state.update(o.copy(dda = it)) }
                SwitchSetting("Graphics card route", "NVIDIA only: the picture never leaves the card.", o.gpu, enabled) {
                    state.update(o.copy(gpu = it, dda = it || o.dda))
                }
            }
            Choice("Encoder speed", "Faster uses less of this PC, slower looks better.", Encoders.PRESETS.map { it to it }, o.speed, enabled) {
                state.update(o.copy(speed = it))
            }
        }
    } else {
        Group("Capture") {
            Hint("On Linux the screen is shared through the desktop's own dialog (Wayland portal) when the transmitter starts. X11 is never used.")
        }
    }
}

@Composable
private fun SoundSettings(state: AppState, enabled: Boolean) {
    val o = state.options
    Group("Sound of this PC") {
        SwitchSetting("Send the sound", "Over WFAS v2, on the local network. WFAS is not encrypted.", o.audioPort > 0, enabled) {
            state.update(o.copy(audioPort = if (it) 9090 else 0))
        }
        if (o.audioPort > 0) {
            NumberSetting("Port", null, o.audioPort.toLong(), 1024L..65535L, enabled) { state.update(o.copy(audioPort = it.toInt())) }
            Choice("Channels", null, listOf(1 to "Mono", 2 to "Stereo"), o.audioChannels, enabled) { state.update(o.copy(audioChannels = it)) }
            Choice(
                "Sound to send",
                if (o.audioCapture == CAPTURE_CABLE) {
                    "Only one output device, chosen below: usually a virtual cable that the programs to send play to. The legacy way of WiFi Audio Streaming."
                } else {
                    "Everything this PC plays, taken by the native engine."
                },
                listOf(CAPTURE_NATIVE to "What this PC plays", CAPTURE_CABLE to "A virtual cable (legacy)"),
                o.audioCapture,
                enabled
            ) { state.update(o.copy(audioCapture = it)) }
            if (o.audioCapture == CAPTURE_CABLE) {
                CableSettings(state, enabled)
            } else {
                SwitchSetting("Mute this PC while sending", null, o.audioMuteLocal, enabled) { state.update(o.copy(audioMuteLocal = it)) }
            }
            Choice(
                "Compression",
                "Opus only between two WiFi Screen Streaming apps that agree on it; WFAS itself is unchanged.",
                listOf(AUDIO_AUTO to "Auto", AUDIO_NEVER to "Never", AUDIO_ALWAYS to "Always"),
                o.audioCompression,
                enabled
            ) { state.update(o.copy(audioCompression = it)) }
            SwitchSetting(
                "Also serve WiFi Audio Streaming clients",
                "Off: only the receiver of the running session gets the sound. On: any WFAS client of the network can listen.",
                o.audioOpen,
                enabled
            ) { state.update(o.copy(audioOpen = it)) }
        }
    }
}

/**
 * The virtual cable (platform/AudioCable): the output devices to choose
 * from (cables first), whether the chosen one is there, how to get one, and
 * on Linux a button that creates it through the sound server's own API.
 * Only the device chosen here is ever read.
 */
@Composable
private fun CableSettings(state: AppState, enabled: Boolean) {
    val o = state.options
    val chosen = VirtualCable.device(o)
    val scope = rememberCoroutineScope()
    // The list is read off the UI thread: asking the sound server may take a moment.
    var devices by remember { mutableStateOf<List<VirtualCable.Device>?>(null) }
    var listed by remember { mutableStateOf(false) }
    var made by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(round) {
        devices = withContext(Dispatchers.IO) { VirtualCable.devices() }
        listed = true
    }
    fun choose(name: String) {
        if (VirtualCable.plausible(name)) state.update(o.copy(audioCable = name))
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("Output device to send", style = MaterialTheme.typography.bodyLarge)
        Hint(
            "Only this device is read, and it is never muted: the programs heard on the other side are those playing to it. " +
                VirtualCable.howTo()
        )
        val list = devices
        when {
            !listed -> Hint("Looking for the devices...")
            list == null -> Warning("The devices cannot be listed now (no sound server answered). The last choice is kept: \"$chosen\".")
            list.isEmpty() -> Warning("No output device was found.")
            else -> for (device in list) {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = enabled) { choose(device.name) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = device.name == chosen, onClick = { choose(device.name) }, enabled = enabled)
                    Column {
                        Text(device.label, style = MaterialTheme.typography.bodyMedium)
                        val notes = buildList {
                            if (device.virtual) add("virtual cable")
                            if (device.label != device.name) add(device.name)
                            if (device.records && !device.virtual) add("it also records: if it has a microphone, what it hears is sent")
                        }
                        if (notes.isNotEmpty()) Hint(notes.joinToString(" - "))
                    }
                }
            }
        }
        if (list != null && list.none { it.name == chosen }) {
            Warning("\"$chosen\" is not there right now: the sound will not start until it is.")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (LinuxDesktop.isLinux) {
                val exists = list?.any { it.name == VirtualCable.LINUX_SINK } == true
                FilledTonalButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val failure = withContext(Dispatchers.IO) { VirtualCable.create() }
                            made = failure ?: "\"${VirtualCable.LINUX_SINK}\" was created and chosen. It lasts until the end of the desktop session; the output of this PC is unchanged."
                            if (failure == null) choose(VirtualCable.LINUX_SINK)
                            round++
                            busy = false
                        }
                    },
                    enabled = enabled && !busy && !exists
                ) { Text(if (exists) "\"${VirtualCable.LINUX_SINK}\" is there" else "Create the virtual cable") }
            }
            OutlinedButton(onClick = { round++ }, enabled = !busy) { Text("Look again") }
        }
        made?.let { Hint(it) }
    }
}

@Composable
private fun NetworkSettings(state: AppState, enabled: Boolean) {
    val o = state.options
    Group("Network") {
        Hint("This program only talks to the local network. It never connects to the Internet and never looks names up.")
        NumberSetting("Control port", null, o.port.toLong(), 1024L..65535L, enabled) { state.update(o.copy(port = it.toInt())) }
        TextSetting(
            "Name shown to other devices",
            "Every device on this network sees it. Empty: \"${neutralName()}\", which says nothing about who you are.",
            o.name, enabled
        ) { state.update(o.copy(name = it)) }
        Choice(
            "Link",
            "USB: only the phone's USB tethering. Wi-Fi: only the normal network.",
            listOf(LINK_AUTO to "Auto", LINK_USB to "USB cable", LINK_WIFI to "Wi-Fi"),
            o.linkMode,
            enabled
        ) { state.update(o.copy(linkMode = it)) }
        InterfaceChoice(state, enabled)
        SwitchSetting(
            "Announce this PC on the network",
            "mDNS, so receivers can list it. Only while nobody is connected, and only the name above.",
            o.mdns,
            enabled
        ) { state.update(o.copy(mdns = it)) }
    }
}

/**
 * Where this PC listens. Automatically on the physical interfaces only;
 * the person may pin one interface instead, including one the automatic
 * rule leaves out (a bridge that really is the local network, say).
 */
@Composable
private fun InterfaceChoice(state: AppState, enabled: Boolean) {
    val o = state.options
    val interfaces = remember(state.addresses) { DesktopLinks.all() }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("Listen on", style = MaterialTheme.typography.bodyLarge)
        Hint("Automatic: Wi-Fi, Ethernet and a phone's USB link. Never a VPN, a container or VM bridge, an overlay network (ZeroTier, Tailscale) or loopback, and never IPv6.")
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { state.update(o.copy(listenOn = "")) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = o.listenOn.isEmpty(), onClick = { state.update(o.copy(listenOn = "")) }, enabled = enabled)
            Text("Automatic", style = MaterialTheme.typography.bodyMedium)
        }
        for (nif in interfaces) {
            Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { state.update(o.copy(listenOn = nif.name)) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = o.listenOn == nif.name, onClick = { state.update(o.copy(listenOn = nif.name)) }, enabled = enabled)
                Column {
                    Text("Only ${nif.display}  (${nif.addresses.joinToString(", ")})", style = MaterialTheme.typography.bodyMedium)
                    Hint(if (nif.automatic) "used automatically" else "left out automatically: looks like a VPN, a bridge or a virtual network")
                }
            }
        }
        if (o.listenOn.isNotEmpty() && interfaces.none { it.name == o.listenOn }) {
            Warning("The chosen interface (${o.listenOn}) is not there right now: nothing listens until it comes back.")
        }
    }
}

@Composable
private fun AccessSettings(state: AppState, enabled: Boolean) {
    val o = state.options
    Group("Who may watch") {
        Choice(
            "Devices that never paired",
            when (o.watch) {
                WATCH_PAIRED -> "Only paired devices can open a session."
                WATCH_OPEN -> "Anyone on the local network can watch, without asking. Not recommended."
                else -> "They may watch after you say yes here, one at a time. Never while a pairing PIN is on screen."
            },
            listOf(WATCH_PAIRED to "Never", WATCH_ASK to "Ask me", WATCH_OPEN to "Always"),
            o.watch,
            enabled
        ) { state.update(o.copy(watch = it)) }
        if (o.watch == WATCH_OPEN) Warning("Anyone on this network can see this screen without asking.")
    }
    Group("Mouse and keyboard") {
        SwitchSetting(
            "Paired devices may control this PC",
            "Never devices that only watch. " + if (LinuxDesktop.isLinux) "On Wayland the desktop asks once more in its own dialog." else "",
            o.input,
            enabled
        ) { on ->
            if (on) {
                state.controlWarning = { state.update(state.options.copy(input = true)) }
            } else {
                state.update(o.copy(input = false))
            }
        }
    }
}

/** Theme and accent, as WiFi Audio Streaming does them: the accent seeds the whole scheme. */
@Composable
private fun AppearanceSettings(state: AppState) {
    val o = state.options
    Group("Appearance") {
        Choice("Theme", null, listOf(THEME_SYSTEM to "System", THEME_LIGHT to "Light", THEME_DARK to "Dark"), o.theme) {
            state.update(o.copy(theme = it))
        }
    }
    Group("Accent colour") {
        Hint("Every colour of the window is made from this one, in the light and the dark theme. Default: the standard Material colours.")
        AccentPicker(o.accent) { state.update(state.options.copy(accent = it)) }
    }
}

@Composable
private fun WindowSettings(state: AppState) {
    val o = state.options
    Group("Window") {
        SwitchSetting("Closing the window keeps the program running", "Only where the system has a tray icon to come back from.", o.closeToTray) {
            state.update(o.copy(closeToTray = it))
        }
        SwitchSetting("Start in the tray", null, o.startMinimized) { state.update(o.copy(startMinimized = it)) }
        if (LinuxDesktop.isLinux) {
            Choice(
                "Title bar",
                "Who draws the title bar of the windows. The desktop's may leave a white line under it with some desktops (KDE). " +
                    "Takes effect at the next start.",
                listOf(TITLE_BAR_PROGRAM to "This program", TITLE_BAR_SYSTEM to "The desktop"),
                o.titleBar
            ) { state.update(o.copy(titleBar = it)) }
        }
    }
}

@Composable
private fun PrivacySettings(state: AppState) {
    var confirm by remember { mutableStateOf(false) }
    val o = state.options
    Group("Technical log") {
        SwitchSetting(
            "Write a technical log to the terminal",
            "For finding out why something does not work. Each second, each part says what it did: frames, " +
                "sizes, timings, losses, codec names, local addresses. Never the picture, the sound, what is typed, " +
                "keys, PINs or codes. Only to the terminal this program was started from, never to a file; " +
                "started from the desktop menu, the desktop may keep that output in its own journal.",
            o.debugLog
        ) { state.update(o.copy(debugLog = it)) }
        if (o.debugLog) Warning("The technical log is on.")
    }
    Group("What this program stores") {
        Hint("Only these files, readable by your user only. Nothing else is ever written.")
        for (f in state.storedFiles()) {
            Column {
                Text(f.what, style = MaterialTheme.typography.bodyLarge)
                Text(
                    (if (f.present) "" else "(not created) ") + f.path,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    Group("What it never stores") {
        for (line in listOf(
            "the picture and the sound: they only pass through memory while a session runs",
            "mouse and keyboard events and typed text",
            "the event list, which lives in memory and is gone when the program closes",
            "addresses or names of devices that connected, and when they did",
            "PINs, verification codes and session keys",
            "the grant of a Wayland desktop to share its screen: asked again at every start of the program"
        )) Text("- $line", style = MaterialTheme.typography.bodyMedium)
    }
    Group("Network") {
        for (line in listOf(
            "local network only: it listens only on local addresses and connects only to them",
            "no Internet connection of any kind: no updates, no statistics, no crash reports",
            "names are never resolved: only numeric addresses are used",
            "picture, control and keys travel encrypted; WFAS sound is not encrypted, by its protocol"
        )) Text("- $line", style = MaterialTheme.typography.bodyMedium)
    }
    Group("Erase everything") {
        Hint("Removes the settings, the key of this PC and both lists of paired devices. Every device will have to pair again.")
        if (confirm) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { confirm = false }) { Text("Keep everything") }
                Button(
                    onClick = { confirm = false; state.eraseEverything() },
                    colors = dangerColors()
                ) { Text("Erase now") }
            }
        } else {
            OutlinedButton(onClick = { confirm = true }) { Text("Erase everything...") }
        }
    }
}
