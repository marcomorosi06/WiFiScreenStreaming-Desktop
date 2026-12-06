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
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AddToQueue
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.net.URI
import javax.swing.SwingUtilities

/*
 * Module: ui/driver-setup (Windows only)
 *
 * The Virtual Display Driver on the Share page: a card that says what it
 * is for and installs it with one button, after a question that explains
 * it in plain words (DriverConsent, drawn by the questions of DesktopUI);
 * once installed, a short line with About and Remove. The work itself is
 * platform/VddSetup; nothing happens without the button and the yes.
 *
 * Motion: one gentle change between the steps (fade and a slight scale,
 * the size following with a spring), and the tick of Ready popping in
 * once. Nothing loops but the progress bar while winget works.
 */

/** Where the installation is: a state of the window, kept while the program runs. */
object DriverTask {
    /**
     * WORKING: winget fetches the driver's app. IN_APP: the app is open and
     * the person presses Install (or Uninstall) there. FINISHING: the two
     * permissions that keep the driver off (now, and at every start of the
     * PC). INCOMPLETE: one of them is missing.
     */
    enum class Step { IDLE, WORKING, IN_APP, FINISHING, DONE, INCOMPLETE, CANCELLED, NO_WINGET, NO_APP, FAILED, REMOVED }

    var step by mutableStateOf(Step.IDLE)
        private set

    /** True while installing, false while removing (for the words of WORKING). */
    var installing by mutableStateOf(true)
        private set

    /** The question before installing is open. */
    var asking by mutableStateOf(false)

    /** The driver is on now (read every few seconds by the Share page). */
    var driverOn by mutableStateOf(false)
        private set

    /** Turning the driver off by hand is under way. */
    var turningOff by mutableStateOf(false)
        private set

    /** Reads whether the driver is on; off the thread of the window. */
    fun refresh() {
        val t = Thread { driverOn = VddPower.isOn() }
        t.isDaemon = true
        t.start()
    }

    /** After Ready has been seen: back to the quiet line. */
    fun settle() {
        if (step == Step.DONE) step = Step.IDLE
    }

    fun install(state: AppState) = work(state, true)

    fun remove(state: AppState) = work(state, false)

    /** The two permissions again, after one was refused. */
    fun finish(state: AppState) {
        if (busy()) return
        step = Step.FINISHING
        val t = Thread {
            val ok = keepOff(state, note(state))
            SwingUtilities.invokeLater { step = if (ok) Step.DONE else Step.INCOMPLETE }
        }
        t.isDaemon = true
        t.start()
    }

    /** The driver off now (left on by a sharing that did not end well, or by a refused permission). */
    fun turnOff(state: AppState) {
        if (turningOff || state.running) return
        turningOff = true
        val t = Thread {
            VddPower.off(note(state))
            driverOn = VddPower.isOn()
            turningOff = false
        }
        t.isDaemon = true
        t.start()
    }

    /** Stops waiting for the app (the app itself stays open: closing it is the person's). */
    fun cancel() {
        VddSetup.cancelled = true
    }

    /** Opens the app again, if the person closed it. */
    fun reopen(state: AppState) {
        val t = Thread { VddSetup.reopen(note(state)) }
        t.isDaemon = true
        t.start()
    }

    private fun busy() = step == Step.WORKING || step == Step.IN_APP || step == Step.FINISHING

    private fun note(state: AppState): (String) -> Unit = { line -> SwingUtilities.invokeLater { state.say("driver: $line") } }

    /**
     * The task that turns the driver off at every start of the PC (once),
     * then the driver off now: two permissions of Windows. True when both
     * are done.
     */
    private fun keepOff(state: AppState, note: (String) -> Unit): Boolean {
        if (!state.options.vddBootTask) {
            if (VddPower.makeBootTask(note) != VddPower.Result.DONE) return false
            SwingUtilities.invokeLater { state.update(state.options.copy(vddBootTask = true)) }
        }
        val off = VddPower.off(note) == VddPower.Result.DONE
        driverOn = VddPower.isOn()
        return off
    }

    private fun work(state: AppState, install: Boolean) {
        if (busy()) return
        installing = install
        step = Step.WORKING
        val t = Thread {
            val note = note(state)
            val r = try {
                val inApp = { SwingUtilities.invokeLater { step = Step.IN_APP } }
                if (install) VddSetup.install(note, inApp) else VddSetup.uninstall(note, inApp)
            } catch (e: Exception) {
                note("stopped: ${e.javaClass.simpleName}")
                VddSetup.Result.FAILED
            }
            // Installed: kept off from now on. Removed: its task goes too.
            var kept = true
            if (r == VddSetup.Result.DONE && install) {
                SwingUtilities.invokeLater { step = Step.FINISHING }
                kept = keepOff(state, note)
            } else if (r == VddSetup.Result.DONE) {
                // The task went with the driver (VddPower.removeAll).
                SwingUtilities.invokeLater { state.update(state.options.copy(vddBootTask = false)) }
            }
            SwingUtilities.invokeLater {
                step = when (r) {
                    VddSetup.Result.DONE -> if (!install) Step.REMOVED else if (kept) Step.DONE else Step.INCOMPLETE
                    VddSetup.Result.CANCELLED -> Step.CANCELLED
                    VddSetup.Result.NO_WINGET -> Step.NO_WINGET
                    VddSetup.Result.NO_APP -> Step.NO_APP
                    VddSetup.Result.FAILED -> Step.FAILED
                }
                state.say(
                    when {
                        r == VddSetup.Result.DONE && install && kept -> "Virtual Display Driver installed and kept off: it is on only while you share with new screens"
                        r == VddSetup.Result.DONE && install -> "Virtual Display Driver installed; setup not finished (a permission of Windows is missing)"
                        r == VddSetup.Result.DONE -> "Virtual Display Driver removed"
                        else -> "Virtual Display Driver: " + (if (install) "not installed" else "not removed")
                    }
                )
                if (r == VddSetup.Result.DONE && install) state.refreshScreenPreview()
            }
        }
        t.name = "wfss-driver-setup"
        t.isDaemon = true
        t.start()
    }
}

/** Opens the page of the driver's project in the browser of the system. */
private fun openProject() {
    runCatching {
        if (java.awt.Desktop.isDesktopSupported()) java.awt.Desktop.getDesktop().browse(URI(VddSetup.PROJECT_URL))
    }
}

/** The driver on the Share page: to install it, or installed. Windows only. */
@Composable
fun DriverCard(state: AppState, supported: Boolean) {
    if (!VddSetup.possible) return
    val raw = DriverTask.step
    // Installed, but the setup that keeps it off is not finished: say so until it is.
    val step = if (supported && !state.options.vddBootTask && raw in listOf(DriverTask.Step.IDLE, DriverTask.Step.CANCELLED, DriverTask.Step.FAILED))
        DriverTask.Step.INCOMPLETE else raw
    val scheme = MaterialTheme.colorScheme
    // Installed and nothing to say: one quiet line.
    val quiet = supported && step !in listOf(DriverTask.Step.WORKING, DriverTask.Step.IN_APP, DriverTask.Step.FINISHING, DriverTask.Step.DONE, DriverTask.Step.INCOMPLETE)
    AnimatedContent(
        targetState = quiet,
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) using SizeTransform(clip = false) { _, _ -> spring(stiffness = Spring.StiffnessMediumLow) } },
        label = "driverCard"
    ) { small ->
        if (small) {
            val leftOn = DriverTask.driverOn && !state.running
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (leftOn) Icons.Rounded.PowerSettingsNew else Icons.Rounded.Verified, contentDescription = null,
                    tint = if (leftOn) scheme.tertiary else scheme.primary, modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (leftOn) "The Virtual Display Driver is on, but nothing uses it now."
                    else "New screens come from the Virtual Display Driver (free, open source). It is on only while you share with them.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f)
                )
                if (leftOn) {
                    FilledTonalButton(onClick = { DriverTask.turnOff(state) }, enabled = !DriverTask.turningOff) { Text("Turn it off") }
                } else {
                    TextButton(onClick = { openProject() }) { Text("About") }
                    TextButton(onClick = { DriverTask.remove(state) }, enabled = !state.running) { Text("Remove") }
                }
            }
        } else {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = scheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, scheme.outlineVariant)
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(scheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.AddToQueue, contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(26.dp))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Give your devices screens of their own", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Windows needs a small free driver for this: the Virtual Display Driver. It adds screens that exist only in software.",
                                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant
                            )
                        }
                    }
                    AnimatedContent(
                        targetState = step,
                        transitionSpec = {
                            (fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.97f)) togetherWith fadeOut(tween(120)) using
                                SizeTransform(clip = false) { _, _ -> spring(stiffness = Spring.StiffnessMediumLow) }
                        },
                        label = "driverStep"
                    ) { s -> DriverStep(state, s) }
                }
            }
        }
    }
}

@Composable
private fun DriverStep(state: AppState, s: DriverTask.Step) {
    val scheme = MaterialTheme.colorScheme
    when (s) {
        DriverTask.Step.WORKING -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
            Text(
                if (DriverTask.installing) "Getting Virtual Driver Control, the driver's own app, with winget."
                else "Removing the driver: Windows asks for your permission once.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant
            )
        }
        DriverTask.Step.IN_APP -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
            Text(
                "Virtual Driver Control is open: press Install there, then say yes to Windows. This page carries on by itself.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (DriverTask.installing) Hint("If it says that vcruntime140.dll is missing, install the Microsoft Visual C++ Redistributable first.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { DriverTask.reopen(state) }) { Text("Open it again") }
                TextButton(onClick = { DriverTask.cancel() }) { Text("Cancel") }
            }
        }
        DriverTask.Step.FINISHING -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
            Text(
                "Almost done. Windows asks twice more: to turn the driver off at every start of the PC, and to turn it off now.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        DriverTask.Step.INCOMPLETE -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.Info, contentDescription = null, tint = scheme.tertiary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "The driver is installed, but the setup that keeps it off when you are not sharing is not finished. " +
                        "New screens wait for it.",
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { DriverTask.finish(state) }, enabled = !state.running) { Text("Finish setup") }
                TextButton(onClick = { DriverTask.remove(state) }, enabled = !state.running) { Text("Remove") }
            }
        }
        DriverTask.Step.DONE -> Row(verticalAlignment = Alignment.CenterVertically) {
            // The tick pops in once.
            val pop = remember { Animatable(0.6f) }
            LaunchedEffect(Unit) {
                pop.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium))
                // Then the card makes way for the quiet line.
                kotlinx.coroutines.delay(5_000)
                DriverTask.settle()
            }
            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(28.dp).scale(pop.value))
            Spacer(Modifier.width(10.dp))
            Text("Ready. Choose New screens above.", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val problem = when (s) {
                DriverTask.Step.CANCELLED -> "Stopped. Nothing else was changed; you can try again whenever you like."
                DriverTask.Step.NO_WINGET -> "winget, the installer of Windows, is not on this PC. You can get the driver from its page."
                DriverTask.Step.NO_APP -> "winget could not get Virtual Driver Control. The event list has the details; you can try again, or use its page."
                DriverTask.Step.FAILED -> "It did not finish. The event list has the details; you can try again."
                DriverTask.Step.REMOVED -> "The driver was removed. You can install it again whenever you like."
                else -> null
            }
            if (problem != null) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        if (s == DriverTask.Step.REMOVED) Icons.Rounded.Info else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = if (s == DriverTask.Step.REMOVED) scheme.onSurfaceVariant else scheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(problem, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (s == DriverTask.Step.NO_WINGET) {
                    Button(onClick = { openProject() }) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open its page")
                    }
                } else {
                    Button(onClick = { DriverTask.asking = true }, enabled = !state.running) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (s == DriverTask.Step.IDLE || s == DriverTask.Step.REMOVED) "Install the driver" else "Try again")
                    }
                    TextButton(onClick = { openProject() }) { Text("About the driver") }
                }
            }
            if (state.running) Hint("Stop sharing first: installing makes the screens blink for a moment.")
        }
    }
}

/**
 * The question before installing: what the driver is, how it gets here,
 * what it can and cannot do. Plain words, no alarm; Not now is the easy answer.
 */
@Composable
fun DriverConsent(state: AppState) {
    val vm = remember { VddPower.virtualMachine() }
    Scrim {
        Dialog {
            // Scrolls in a small window.
            Column(Modifier.verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Install the Virtual Display Driver?", style = MaterialTheme.typography.headlineSmall)
                ConsentPoint(
                    Icons.Rounded.AddToQueue, "What it is",
                    "A free, open-source driver (MIT licence) by the VirtualDrivers project. It lets Windows have extra screens " +
                        "that exist only in software. It is not part of this app, and you can remove it whenever you like with Remove on this page."
                )
                ConsentPoint(
                    Icons.Rounded.Download, "How it gets here",
                    "winget, the installer of Windows, gets the driver's own app, Virtual Driver Control, from its official source and checks it. " +
                        "In that app you press Install, and Windows asks for your permission, because drivers need it. It asks a few more times later: always your choice."
                )
                ConsentPoint(
                    Icons.Rounded.PowerSettingsNew, "On only while you share",
                    "The driver is kept off. It is turned on when you start sharing with new screens and off when you stop, " +
                        "with your permission each time. A task of Windows also turns it off at every start of the PC, " +
                        "so the PC always starts without it."
                )
                if (vm) ConsentPoint(
                    Icons.Rounded.Warning, "This looks like a virtual machine",
                    "While the driver is on, the mouse of the virtual machine may click in the wrong place, " +
                        "because the desktop is larger than its window. It is back to normal when you stop sharing. On a real PC this does not happen."
                )
                ConsentPoint(
                    Icons.Rounded.Shield, "Your privacy",
                    "The driver sends nothing anywhere. This app turns its screens on only while you share, and off again after."
                )
                ConsentPoint(
                    Icons.Rounded.Tune, "Good to know",
                    "Other programs on this PC can also tell the driver how many virtual screens to have: that is how the driver is made, " +
                        "and it does not let them see your screens. When that number changes, your screens blink for a moment."
                )
                Text(
                    "New screens on Windows are experimental: they have not been tried on many PCs yet. Stop always puts your screens back, " +
                        "and Remove takes the driver away; if something does not work, an issue on GitHub helps.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "By installing you accept the driver's licence (MIT).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(Modifier.fillMaxWidth().wrapContentWidth(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { openProject() }) { Text("About the driver") }
                    ButtonGroup {
                        Button(onClick = { DriverTask.asking = false }, shape = groupShape(0, 2)) { Text("Not now") }
                        FilledTonalButton(
                            onClick = {
                                DriverTask.asking = false
                                DriverTask.install(state)
                            },
                            shape = groupShape(1, 2)
                        ) { Text("Install") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsentPoint(icon: ImageVector, title: String, text: String) {
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(scheme.secondaryContainer), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
    }
}
