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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JWindow
import javax.swing.SwingUtilities

/*
 * Module: ui/indicator
 *
 * Says, where the person can always see it, that this screen is being
 * watched or controlled and by whom, with a way to stop it at once. A
 * paired device gets in without a question, so this is how the person
 * knows.
 *  - Windows and macOS: a pill that stays above all the others at the top
 *    of the screen (Compose, Material 3: the error container of the theme,
 *    who, what, and one button), and the tray icon changes. Where a window
 *    without a frame and with a transparent background cannot be made, a
 *    plain Swing bar says the same.
 *  - Linux (Wayland): a window cannot place itself above the others there.
 *    The desktop itself shows that the screen is shared, because the
 *    picture only flows while a session runs, and a desktop notification
 *    says who; it is marked transient, so the desktop does not keep it in
 *    its history.
 * Nothing is kept: the badge goes away with the session.
 */
class SessionBadge(private val onStop: () -> Unit) {

    private var window: java.awt.Window? = null
    private var label: JLabel? = null
    private var notification = 0

    // What the pill shows: read by its Compose content.
    private var who by mutableStateOf("")
    private var controlled by mutableStateOf(false)
    private var unattended by mutableStateOf(false)
    private var scheme by mutableStateOf<ColorScheme?>(null)
    // Folded into a small round button at the top; kept while the session lasts.
    private var small by mutableStateOf(false)

    /**
     * Shows who is watching, and whether they control this PC, with or
     * without confirmation (section 40.3). Call on the Swing thread.
     */
    fun show(who: String, controlled: Boolean, unattended: Boolean, scheme: ColorScheme) {
        val text = when {
            controlled && unattended -> "$who controls this computer without confirmation"
            controlled -> "$who controls this PC"
            else -> "$who is watching this screen"
        }
        if (LinuxDesktop.isLinux) {
            notification = runCatching {
                if (WaylandNative.load()) WaylandNative.nativeNotify("WiFi Screen Streaming", text, notification) else 0
            }.getOrDefault(0)
            return
        }
        if (GraphicsEnvironment.isHeadless()) return
        this.who = who
        this.controlled = controlled
        this.unattended = controlled && unattended
        this.scheme = scheme
        val shown = window
        if (shown != null) {
            label?.let {
                it.text = text
                shown.pack()
            }
            place()
            return
        }
        window = runCatching { pill() }.getOrNull() ?: plain(text)
        place()
        window?.isVisible = true
    }

    /** The Material 3 pill, in a window without frame, transparent around it. */
    private fun pill(): java.awt.Window {
        val made = ComposeWindow()
        made.isUndecorated = true
        made.isTransparent = true
        made.isAlwaysOnTop = true
        made.focusableWindowState = false
        // Not in the task bar.
        made.type = java.awt.Window.Type.UTILITY
        made.setContent {
            val colors = scheme ?: return@setContent
            MaterialTheme(colorScheme = colors) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    BadgePill(who, controlled, unattended, small, onStop, onFold = { fold(true) }, onOpen = { fold(false) })
                }
            }
        }
        made.size = java.awt.Dimension(PILL_WIDTH, PILL_HEIGHT)
        return made
    }

    private var resize: javax.swing.Timer? = null

    /**
     * Folds the pill into the small button at the top, or opens it again.
     * The transparent part of a window still takes the clicks, so the window
     * is only as large as what it shows: folding, it shrinks once the pill
     * has (the animation inside runs first); opening, it grows first and the
     * pill then opens inside it. Both stay centred at the top.
     */
    private fun fold(fold: Boolean) {
        resize?.stop()
        if (fold) {
            small = true
            resize = javax.swing.Timer(FOLD_MS) {
                if (small) {
                    window?.size = java.awt.Dimension(DOT_WIDTH, DOT_HEIGHT)
                    place()
                }
            }.apply {
                isRepeats = false
                start()
            }
        } else {
            window?.size = java.awt.Dimension(PILL_WIDTH, PILL_HEIGHT)
            place()
            small = false
        }
    }

    /** Where Compose cannot make the pill: the same words on a red bar. */
    private fun plain(text: String): java.awt.Window {
        val made = JWindow()
        made.isAlwaysOnTop = true
        made.focusableWindowState = false
        val panel = JPanel(BorderLayout(8, 0))
        panel.background = Color(0xB7, 0x1C, 0x1C)
        panel.border = BorderFactory.createEmptyBorder(6, 12, 6, 6)
        val title = JLabel(text)
        title.foreground = Color.WHITE
        title.font = title.font.deriveFont(Font.BOLD)
        val stop = JButton("Stop and revoke")
        stop.isFocusable = false
        stop.addActionListener { onStop() }
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0))
        right.isOpaque = false
        right.add(stop)
        panel.add(title, BorderLayout.CENTER)
        panel.add(right, BorderLayout.EAST)
        made.contentPane.add(panel)
        made.pack()
        made.minimumSize = Dimension(260, made.height)
        label = title
        return made
    }

    /** Top centre of the main screen, below anything the system keeps there. */
    private fun place() {
        val made = window ?: return
        val config = made.graphicsConfiguration ?: return
        val bounds = config.bounds
        val insets = runCatching { java.awt.Toolkit.getDefaultToolkit().getScreenInsets(config) }.getOrNull()
        // The margin from the top is drawn by the pill itself (8 open, 2 folded).
        val top = bounds.y + (insets?.top ?: 0)
        made.setLocation(bounds.x + (bounds.width - made.width) / 2, top)
    }

    fun hide() {
        if (LinuxDesktop.isLinux) {
            val id = notification
            notification = 0
            if (id != 0) runCatching { WaylandNative.nativeCloseNotification(id) }
            return
        }
        resize?.stop()
        resize = null
        window?.isVisible = false
        window?.dispose()
        window = null
        label = null
        // The next session starts open again.
        small = false
    }

    companion object {
        /** The window around the pill: the pill is centred in it, the rest is transparent. */
        private const val PILL_WIDTH = 440
        private const val PILL_HEIGHT = 64

        /** The window around the folded button, and how long the folding takes before it shrinks. */
        private const val DOT_WIDTH = 56
        private const val DOT_HEIGHT = 52
        private const val FOLD_MS = 450

        /** The program icon with a red dot: the tray says a session is running. */
        fun badged(images: List<Image>): List<Image> = images.map { source ->
            val w = source.getWidth(null).coerceAtLeast(16)
            val h = source.getHeight(null).coerceAtLeast(16)
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = out.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(source, 0, 0, null)
            val d = (w * 0.45).toInt().coerceAtLeast(6)
            g.color = Color.WHITE
            g.fillOval(w - d - 1, h - d - 1, d + 1, d + 1)
            g.color = Color(0xD3, 0x2F, 0x2F)
            g.fillOval(w - d, h - d, d - 1, d - 1)
            g.dispose()
            out
        }

        fun onSwing(block: () -> Unit) = if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeLater(block)
    }
}

/**
 * Who, what, the one button and a button to fold it: the error container
 * of the theme, fully rounded. Folded, it is a round button with the icon;
 * the change is one shape that grows and shrinks on a spring, the words and
 * buttons sliding in and out, the colour following.
 */
@androidx.compose.runtime.Composable
private fun BadgePill(
    who: String,
    controlled: Boolean,
    unattended: Boolean,
    small: Boolean,
    onStop: () -> Unit,
    onFold: () -> Unit,
    onOpen: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    // Springy and quick, like the motion of Material 3 Expressive.
    val size = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.75f, stiffness = 500f)
    val container by androidx.compose.animation.animateColorAsState(
        if (small) scheme.error else scheme.errorContainer,
        androidx.compose.animation.core.spring(stiffness = 500f),
        label = "badge colour"
    )
    val content by androidx.compose.animation.animateColorAsState(
        if (small) scheme.onError else scheme.onErrorContainer,
        androidx.compose.animation.core.spring(stiffness = 500f),
        label = "badge ink"
    )
    // Folded, it goes up close to the edge of the screen, on the same spring.
    val above by androidx.compose.animation.core.animateDpAsState(
        if (small) 2.dp else 8.dp,
        androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "badge margin"
    )
    Surface(
        shape = CircleShape,
        color = container,
        contentColor = content,
        shadowElevation = 4.dp,
        modifier = Modifier.padding(top = above).widthIn(max = 420.dp)
    ) {
        Row(
            Modifier
                .then(if (small) Modifier.clickable(onClick = onOpen) else Modifier)
                .padding(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(32.dp).background(if (small) container else scheme.error, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (controlled) Icons.Rounded.Mouse else Icons.Rounded.Visibility,
                    contentDescription = if (small) (if (controlled) "Someone is controlling this PC: open" else "Someone is watching: open") else null,
                    tint = scheme.onError,
                    modifier = Modifier.size(18.dp)
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = !small,
                enter = androidx.compose.animation.expandHorizontally(size, expandFrom = Alignment.Start) +
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(160, delayMillis = 60)),
                exit = androidx.compose.animation.shrinkHorizontally(size, shrinkTowards = Alignment.Start) +
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(90))
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        who + when {
                            unattended -> " controls this PC without confirmation"
                            controlled -> " is controlling this PC"
                            else -> " is watching"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 220.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = onStop,
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Rounded.StopCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (controlled) "Stop and revoke" else "Stop", style = MaterialTheme.typography.labelLarge)
                    }
                    androidx.compose.material3.IconButton(onClick = onFold, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.ExpandLess, contentDescription = "Make it small", modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}
