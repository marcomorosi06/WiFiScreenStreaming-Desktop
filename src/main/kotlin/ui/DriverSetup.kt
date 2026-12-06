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
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Verified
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
    enum class Step { IDLE, WORKING, DONE, REFUSED, NO_WINGET, FAILED, REMOVED }

    var step by mutableStateOf(Step.IDLE)
        private set

    /** True while installing, false while removing (for the words of WORKING). */
    var installing by mutableStateOf(true)
        private set

    /** The question before installing is open. */
    var asking by mutableStateOf(false)

    /** After Ready has been seen: back to the quiet line. */
    fun settle() {
        if (step == Step.DONE) step = Step.IDLE
    }

    fun install(state: AppState) = work(state, true)

    fun remove(state: AppState) = work(state, false)

    private fun work(state: AppState, install: Boolean) {
        if (step == Step.WORKING) return
        installing = install
        step = Step.WORKING
        val t = Thread {
            val note: (String) -> Unit = { line -> SwingUtilities.invokeLater { state.say("driver: $line") } }
            val r = try {
                if (install) VddSetup.install(note) else VddSetup.uninstall(note)
            } catch (e: Exception) {
                note("stopped: ${e.javaClass.simpleName}")
                VddSetup.Result.FAILED
            }
            SwingUtilities.invokeLater {
                step = when (r) {
                    VddSetup.Result.DONE -> if (install) Step.DONE else Step.REMOVED
                    VddSetup.Result.REFUSED -> Step.REFUSED
                    VddSetup.Result.NO_WINGET -> Step.NO_WINGET
                    VddSetup.Result.FAILED -> Step.FAILED
                }
                state.say(
                    when {
                        r == VddSetup.Result.DONE && install -> "Virtual Display Driver installed: new screens are available"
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
    val step = DriverTask.step
    val scheme = MaterialTheme.colorScheme
    // Installed and nothing to say: one quiet line.
    val quiet = supported && step != DriverTask.Step.WORKING && step != DriverTask.Step.DONE
    AnimatedContent(
        targetState = quiet,
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) using SizeTransform(clip = false) { _, _ -> spring(stiffness = Spring.StiffnessMediumLow) } },
        label = "driverCard"
    ) { small ->
        if (small) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Verified, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "New screens come from the Virtual Display Driver (free, open source).",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { openProject() }) { Text("About") }
                TextButton(onClick = { DriverTask.remove(state) }, enabled = !state.running) { Text("Remove") }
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
                if (DriverTask.installing) "Installing. Windows will ask for your permission: it may take a minute."
                else "Removing. Windows will ask for your permission.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant
            )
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
                DriverTask.Step.REFUSED -> "Not installed: Windows did not get the permission. You can try again."
                DriverTask.Step.NO_WINGET -> "winget, the installer of Windows, is not on this PC. You can install the driver from its page."
                DriverTask.Step.FAILED -> "The installation did not finish. The event list has the details; you can try again."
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
    Scrim {
        Dialog {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Install the Virtual Display Driver?", style = MaterialTheme.typography.headlineSmall)
                ConsentPoint(
                    Icons.Rounded.AddToQueue, "What it is",
                    "A free, open-source driver (MIT licence) by the VirtualDrivers project. It lets Windows have extra screens " +
                        "that exist only in software. It is not part of this app, and you can remove it whenever you like: here or in Settings > Apps."
                )
                ConsentPoint(
                    Icons.Rounded.Download, "How it gets here",
                    "Through winget, the installer of Windows, from its official source, which checks the download. " +
                        "Windows then asks for your permission, because drivers need it."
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
