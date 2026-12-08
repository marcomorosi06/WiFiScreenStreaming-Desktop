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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
    PRIVACY("Privacy", Icons.Rounded.Shield),
    DETAILS("Details", Icons.Rounded.BugReport),
    ABOUT("About", Icons.Rounded.Info)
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
                    if (locked && shown != Section.WINDOW && shown != Section.PRIVACY && shown != Section.APPEARANCE && shown != Section.DETAILS && shown != Section.ABOUT) {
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
                        Section.DETAILS -> DetailsSettings(state)
                        Section.ABOUT -> AboutSettings()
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
        SwitchSetting("Send the picture", "Off: paired devices get only the sound.", o.video, enabled) { state.update(o.copy(video = it)) }
        Hint("The size, the frame rate and the bitrate are chosen for all the viewers together, within what each one can take (section 26 of the specification): only the maxima are set here.")
        NumberSetting("Highest frame rate", "frames per second", o.fps.toLong(), 1L..144L, enabled) { state.update(o.copy(fps = it.toInt())) }
        NumberSetting("Highest bitrate", "kbps", o.bitrate / 1000, 100L..500_000L, enabled) { state.update(o.copy(bitrate = it * 1000)) }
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
            Hint("On Linux the screen is shared through the desktop's own dialog (Wayland portal) when sharing starts. X11 is never used.")
        }
    }
}

@Composable
private fun SoundSettings(state: AppState, enabled: Boolean) {
    val o = state.options
    Group("Sound of this PC") {
        SwitchSetting("Send the sound", "Opus inside WFSS, encrypted like the picture, to the viewers that ask for it.", o.audioInternal, enabled) {
            state.update(o.copy(audioInternal = it))
        }
        if (o.audioInternal) {
            Choice(
                "Sound to send",
                if (o.audioCapture == CAPTURE_CABLE) {
                    "Only one output device, chosen below: usually a virtual cable that the programs to send play to."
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
        Hint("This program only talks to the local network. It never connects to the Internet, never looks names up and announces nothing: a paired device finds it with probes that only the two can make.")
        TextSetting(
            "Name declared when pairing",
            "Shown to the other device while you pair, never after: there each device keeps the name its person gives. Empty: \"${neutralName()}\".",
            o.name, enabled
        ) { state.update(o.copy(name = cleanName(it))) }
        InterfaceChoice(state, enabled)
        NumberSetting("Most viewers at once", "1 to 16", o.maxViewers.toLong(), 1L..16L, enabled) { state.update(o.copy(maxViewers = it.toInt())) }
        SwitchSetting("Multicast", "One stream for the viewers that can join a group, where the network carries multicast.", o.multicast, enabled) {
            state.update(o.copy(multicast = it))
        }
        SwitchSetting("DSCP marks", "Mark the packets for the queues of the network: sound and control first.", o.dscp, enabled) { state.update(o.copy(dscp = it)) }
        Hint("Ports: TCP 14114 (control), UDP 14114 (pairing and probes, WFAS v3), UDP 14115 (picture and sound).")
    }
    FirewallSettings()
}

/**
 * The firewall of this computer (platform/FirewallHelper): on Windows the
 * two rules of WFSS after a button and the prompt of Windows; on Linux the
 * commands to type, nothing run; on macOS where to allow the program.
 */
@Composable
private fun FirewallSettings() {
    Group("Firewall") {
        Hint(
            "If this computer and the other device do not find each other (pairing with a code or a PIN, or watching), " +
                "a firewall may be dropping the ports of WFSS: TCP 14114, UDP 14114 and UDP 14115."
        )
        when {
            FirewallHelper.isWindows -> WindowsFirewall()
            FirewallHelper.isLinux -> LinuxFirewall()
            FirewallHelper.isMac -> Hint(
                "macOS: in System Settings > Privacy & Security > Local Network, WiFi Screen Streaming must be on " +
                    "(without it the program cannot reach the local network). If the firewall is on (System Settings > Network > Firewall), " +
                    "Options must let WiFi Screen Streaming receive incoming connections. Nothing can be set from here."
            )
        }
    }
}

@Composable
private fun WindowsFirewall() {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    Hint(
        "Adds two inbound rules of Windows, WFSS-in-udp (14114, 14115) and WFSS-in-tcp (14114), for private and domain " +
            "networks only. Windows asks for your permission first. If Windows calls your Wi-Fi a public network, " +
            "make it private in the settings of Windows (Network & Internet), or the rules do not apply to it."
    )
    if (asking) {
        Warning(
            "This starts PowerShell as administrator, once, with two fixed rules and nothing else: the only programs " +
                "this program ever starts on your request, besides winget for the virtual screens."
        )
    }
    ButtonGroup {
        if (asking) {
            FilledTonalButton(onClick = { asking = false }, shape = groupShape(0, 2)) { Text("Cancel") }
            Button(
                onClick = {
                    asking = false
                    busy = true
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val r = FirewallHelper.openPorts()
                        result = when (r) {
                            FirewallHelper.Result.Success -> "The rules are in place: the ports of WFSS are open on private networks."
                            FirewallHelper.Result.Denied -> "Not applied: the permission of Windows was not given."
                            FirewallHelper.Result.NotSupported -> "Not available on this system."
                            is FirewallHelper.Result.Failure -> "Not applied: ${r.reason}"
                        }
                        busy = false
                    }
                },
                enabled = !busy,
                shape = groupShape(1, 2)
            ) { Text("Allow") }
        } else {
            Button(onClick = { asking = true }, enabled = !busy, shape = groupShape(0, 2)) {
                Text(if (busy) "Waiting for Windows..." else "Open the ports of WFSS")
            }
            FilledTonalButton(
                onClick = {
                    busy = true
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        result = if (FirewallHelper.rulesActive()) "The rules of WFSS are in place." else "The rules of WFSS are not there."
                        busy = false
                    }
                },
                enabled = !busy,
                shape = groupShape(1, 2)
            ) { Text("Check") }
        }
    }
    result?.let { Hint(it) }
}

@Composable
private fun LinuxFirewall() {
    val found = remember { FirewallHelper.linuxFirewalls() }
    if (found.isEmpty()) {
        Hint("Neither firewalld nor ufw is installed: if another firewall is active, open those ports in it.")
        return
    }
    Hint("Nothing is run from here: type the command in a terminal (it asks for your password). On Fedora's FedoraWorkstation zone these ports are already open.")
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    for (fw in found) {
        val command = FirewallHelper.linuxCommand(fw)
        Overline(if (fw == FirewallHelper.LinuxFirewall.FIREWALLD) "firewalld" else "ufw")
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text(command, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(12.dp))
        }
        FilledTonalButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(command)) }) { Text("Copy") }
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
        Hint("Only paired devices, and each as you set it on the Devices page: never, ask every time, or always. A device that never paired can only pair, through the pairing window, or watch once as a guest after a yes here.")
    }
    Group("Control of this PC") {
        SwitchSetting(
            "Paired devices may ask for control",
            "Every grant needs a yes here with the code shown on the device that asks" +
                (if (LinuxDesktop.isLinux) ", then the window of the desktop (RemoteDesktop portal)" else "") +
                ", and lasts at most 30 minutes. No desktop has been proved for control yet (section 38 of the specification): turning this on is your choice.",
            o.input,
            enabled
        ) { on ->
            if (on) {
                state.controlWarning = { state.update(state.options.copy(input = true)) }
            } else {
                state.update(o.copy(input = false))
            }
        }
        SwitchSetting("Block the Super key in combinations", "The other device cannot press Super together with other keys.", o.superBlocked, enabled) {
            state.update(o.copy(superBlocked = it))
        }
    }
    UnattendedSettings(state, enabled)
}

/**
 * The switch of control without confirmation (section 28.1 of the
 * specification): kept in the archive, never in the options file, turned on
 * only here and only after its words have been read; the devices are then
 * chosen one by one on the Devices page.
 */
@Composable
private fun UnattendedSettings(state: AppState, enabled: Boolean) {
    Group("Control without confirmation") {
        if (!unattendedOffered) {
            Hint(
                "Not offered on Linux: the window of the desktop (RemoteDesktop portal) appears at every grant, so a person " +
                    "here is needed anyway (section 38 of the specification)."
            )
            return@Group
        }
        val on = state.unattendedToWrite
        SwitchSetting(
            "Allow control without confirmation",
            "For your own devices: a paired device you choose can take control of this PC with nobody here, " +
                "for example a computer you use to work on this one. Off by default; each device is then chosen on the Devices page.",
            on,
            enabled = state.options.input && (on || !state.controlled)
        ) { next ->
            if (!next) {
                state.setUnattended(false)
            } else if (!state.controlled) {
                state.consent = Consent(
                    title = "Control without confirmation",
                    lines = listOf(UNATTENDED_SWITCH_TEXT, "", "This only allows it: no device can do it until you choose it on the Devices page."),
                    yes = "Allow",
                    acknowledge = "I understand that whoever has a device I allow, or a copy of its keys, can use this computer while I am away.",
                    waitSeconds = 5
                ) { state.setUnattended(true) }
            }
        }
        if (on && !state.unattendedInForce) Hint("Turning on: in force once it is written to the disk.")
        if (!state.options.input) Hint("Turn on \"Paired devices may ask for control\" first.")
        if (on) {
            val allowed = state.pairs.filter { it.control == 2 && !it.guest }
            Hint(
                if (allowed.isEmpty()) "No device is allowed yet (Devices)."
                else "Allowed: " + allowed.joinToString { it.name.ifEmpty { it.code } } + "."
            )
            Hint(
                "For it to work with nobody here, this PC must not lock its screen or sleep (a lock ends any grant), and the " +
                    "program must be sharing: see \"Start sharing when the program opens\" below."
            )
        }
        SwitchSetting(
            "Start sharing when the program opens",
            "Sharing starts by itself, as with Start on the Share page, with the settings of that page.",
            state.options.shareAtStart,
            enabled
        ) { state.update(state.options.copy(shareAtStart = it)) }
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
        var atLogin by remember { mutableStateOf(LoginItem.on) }
        SwitchSetting(
            "Open when you log in",
            LoginItem.unavailable ?: "The system opens this program at every login; with \"Start sharing when the program opens\" (Access), sharing is back after a restart.",
            atLogin,
            enabled = LoginItem.unavailable == null || atLogin
        ) { on ->
            LoginItem.set(on)
            atLogin = LoginItem.on
        }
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

/**
 * For those who dig: what this PC is on the network, where its keys are,
 * and the technical log. Kept out of the Share and Watch pages, which say
 * only what a person needs (and the event list).
 */
@Composable
private fun DetailsSettings(state: AppState) {
    val o = state.options
    Group("This PC") {
        Field("Addresses on the local network", state.addresses.joinToString("   ") { it.address }.ifEmpty { "none right now" }, mono = true)
        Field("The key of the archive of the pairs", "kept by ${DesktopArchive.label}")
        Field("How paired devices find this PC", "with probes that only the two devices can make; nothing is announced")
        Field("Screen", LinuxDesktop.describe())
    }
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
}

@Composable
private fun PrivacySettings(state: AppState) {
    var confirm by remember { mutableStateOf(false) }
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
            "PINs, pairing codes, session keys and the codes of control",
            "the grant of a Wayland desktop to share its screen: asked again at every start of the program, and the window of control at every grant"
        )) Text("- $line", style = MaterialTheme.typography.bodyMedium)
    }
    Group("Network") {
        for (line in listOf(
            "local network only: it listens only on local addresses and connects only to them",
            "no Internet connection of any kind: no updates, no statistics, no crash reports",
            "names are never resolved: only numeric addresses are used",
            "picture, sound, control and keys travel encrypted (WFSS on WFAS v3, post-quantum hybrid handshake)",
            "nothing is announced: no mDNS, no beacons except while a pairing window with a PIN is open"
        )) Text("- $line", style = MaterialTheme.typography.bodyMedium)
    }
    Group("Erase everything") {
        Hint("Removes the settings, the archive with every pair and its key in ${DesktopArchive.label}. Every device will have to pair again.")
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
