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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.awt.RenderSettings
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.EventQueue
import java.awt.Frame
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JFrame
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

/*
 * Module: ui/shell
 *
 * The main window: a Swing frame holding the Compose interface. The same
 * code runs everywhere; on Linux Compose draws through Swing on the CPU,
 * because its own windows would need an X11 display, which this program
 * refuses (see LinuxDesktop).
 *
 * The tray icon only exists where the system has a tray AWT can use
 * (Windows, macOS). Where it does not, closing the window quits.
 */

/** The main frame. It skips the teardown the Wayland toolkit tries from its own thread when the program exits. */
private class MainFrame : JFrame("WiFi Screen Streaming") {
    override fun removeNotify() {
        if (EventQueue.isDispatchThread()) super.removeNotify()
    }

    /**
     * The whole surface of the window is filled with the theme background
     * before anything is drawn on it. With a fractional scale the content
     * can start a device pixel below the top of the surface, and that row
     * is painted by nobody else: the toolkit leaves it white.
     */
    override fun paint(g: java.awt.Graphics) {
        g.color = background
        g.fillRect(-2, -2, width + 4, height + 4)
        super.paint(g)
    }

    override fun update(g: java.awt.Graphics) = paint(g)
}

fun startGui(initial: Options) {
    // On Linux this starts AWT, and stops right here unless it came up on Wayland.
    LinuxDesktop.verifyToolkit(systemTitleBar = initial.titleBar == TITLE_BAR_SYSTEM)?.let {
        System.err.println(it)
        kotlin.system.exitProcess(2)
    }
    SwingUtilities.invokeLater { MainWindow(initial).show() }
}

/** Gives a Swing container and everything inside it one background colour. */
private fun paintLayers(root: java.awt.Container, colour: java.awt.Color) {
    root.background = colour
    for (child in root.components) {
        if (child is java.awt.Container) paintLayers(child, colour) else child.background = colour
    }
}

private class MainWindow(initial: Options) {

    // Dispatchers.Main is the Swing event thread (kotlinx-coroutines-swing):
    // the window and the state it shows are only touched there.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val state = AppState(initial, scope)
    private val frame = MainFrame()
    private val panel = if (LinuxDesktop.isLinux) ComposePanel(renderSettings = RenderSettings.SwingGraphics()) else ComposePanel()
    private var tray: TrayIcon? = null

    fun show() {
        frame.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) = closeRequest()
        })
        runCatching { frame.iconImages = AppIcon.awtImages() }
        frame.minimumSize = java.awt.Dimension(760, 560)
        frame.setSize(1180, 780)
        frame.setLocationRelativeTo(null)

        panel.setContent {
            val options = state.options
            val dark = when (themeOf(options.theme)) {
                Theme.Light -> false
                Theme.Dark -> true
                Theme.System -> isSystemInDarkTheme()
            }
            val scheme = schemeFor(options.accent, dark)
            val who = state.viewers.filter { it.admitted }.joinToString { it.name }.ifEmpty { null }
            // Section 40.3: a grant without confirmation says so.
            val unattended = state.viewers.any { it.controlling && it.unattended }
            LaunchedEffect(who, state.controlled, unattended, scheme) { indicate(who, state.controlled, unattended, scheme) }
            // The Swing parts under Compose take the background of the theme too:
            // otherwise their own default (white) shows as a strip under the title
            // bar while the window is laid out or resized.
            val back = scheme.background.toArgb()
            SideEffect {
                val awt = java.awt.Color(back, false)
                frame.background = awt
                // Every Swing layer between the title bar and Compose: with fractional
                // scaling a row of pixels of any of them can show above the content.
                frame.rootPane.background = awt
                frame.rootPane.isOpaque = true
                frame.layeredPane.background = awt
                frame.contentPane.background = awt
                // Compose adds Swing layers of its own inside the panel, with the
                // look-and-feel's light default: they get the theme colour as well.
                paintLayers(panel, awt)
            }
            MaterialTheme(colorScheme = scheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ScreenStreamingApp(state, onQuit = { quit() })
                }
            }
        }
        frame.contentPane.add(panel)
        installTray()

        scope.launch {
            while (true) {
                delay(2_000)
                state.tick()
            }
        }

        // Starting in the tray only makes sense where there is a tray to come back from.
        frame.isVisible = !(state.options.startMinimized && tray != null)
    }

    // "Stop and revoke" (section 28): ends a grant and sets the control
    // permission of that device to never, then stops sharing.
    private val badge = SessionBadge(onStop = {
        SwingUtilities.invokeLater {
            if (state.controlled) state.stopAndRevoke()
            state.stop()
        }
    })
    private var plainIcons: List<java.awt.Image> = emptyList()
    private var shownFor: String? = null

    /**
     * Someone is watching or controlling this PC: it is always visible, and
     * the window stays where the person put it. The tray icon gets a red dot
     * and a notification says who; it goes when the session ends.
     */
    private fun indicate(who: String?, controlled: Boolean, unattended: Boolean, scheme: androidx.compose.material3.ColorScheme) {
        val icon = tray
        if (who == null) {
            badge.hide()
            if (icon != null) {
                icon.image = plainIcons.firstOrNull { it.getWidth(null) >= 16 } ?: icon.image
                icon.toolTip = "WiFi Screen Streaming"
            }
            shownFor = null
            return
        }
        badge.show(who, controlled, unattended, scheme)
        if (icon != null) {
            if (plainIcons.isEmpty()) plainIcons = AppIcon.awtImages()
            SessionBadge.badged(plainIcons).firstOrNull { it.getWidth(null) >= 16 }?.let { icon.image = it }
            icon.toolTip = when {
                controlled && unattended -> "$who controls this computer without confirmation"
                controlled -> "$who controls this PC"
                else -> "$who is watching this screen"
            }
            if (shownFor != who) {
                runCatching { icon.displayMessage("WiFi Screen Streaming", "$who is watching this screen", TrayIcon.MessageType.WARNING) }
            }
        }
        shownFor = who
    }

    private fun closeRequest() {
        if (state.options.closeToTray && tray != null) {
            frame.isVisible = false
            runCatching { tray?.displayMessage("WiFi Screen Streaming", "still running in the background", TrayIcon.MessageType.INFO) }
        } else {
            quit()
        }
    }

    private fun raise() {
        frame.isVisible = true
        frame.extendedState = frame.extendedState and Frame.ICONIFIED.inv()
        frame.toFront()
    }

    private fun installTray() {
        if (!runCatching { SystemTray.isSupported() }.getOrDefault(false)) return
        runCatching {
            val menu = PopupMenu()
            val toggle = MenuItem("Show window")
            toggle.addActionListener { if (frame.isVisible) frame.isVisible = false else raise() }
            val server = MenuItem("Start or stop the transmitter")
            server.addActionListener { SwingUtilities.invokeLater { if (state.running) state.stop() else state.start() } }
            val exit = MenuItem("Quit")
            exit.addActionListener { SwingUtilities.invokeLater { quit() } }
            menu.add(toggle)
            menu.add(server)
            menu.addSeparator()
            menu.add(exit)
            val image = AppIcon.awtImages().firstOrNull { it.getWidth(null) >= 16 } ?: return
            val icon = TrayIcon(image, "WiFi Screen Streaming", menu)
            icon.isImageAutoSize = true
            icon.addActionListener { raise() }
            SystemTray.getSystemTray().add(icon)
            tray = icon
        }
    }

    private fun quit() {
        runCatching { badge.hide() }
        runCatching { state.shutdown() }
        tray?.let { icon -> runCatching { SystemTray.getSystemTray().remove(icon) } }
        tray = null
        runCatching { panel.dispose() }
        frame.dispose()
        kotlin.system.exitProcess(0)
    }
}
