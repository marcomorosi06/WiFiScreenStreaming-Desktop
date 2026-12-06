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
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.geom.AffineTransform
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.nio.ByteOrder
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.WindowConstants
import kotlin.math.min
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.swscale
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.ffmpeg.swscale.SwsFilter
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.PointerPointer

/*
 * Module: ui/receiver
 *
 * The window the screen of another device is shown in, and the decoder
 * that fills it (DesktopVideoSink, at the end of this file).
 *
 * Privacy rules of this module:
 *  - pictures live in two image buffers that are overwritten when the
 *    window closes; nothing is ever saved, and there is no screenshot
 *    button;
 *  - mouse and keyboard of this PC reach the other device only while the
 *    other side granted control (verified sessions only) AND the Control
 *    button here is on; it starts off on every session;
 *  - typed characters are sent as text, never through the clipboard.
 *
 * Plain Swing: it draws through the Wayland toolkit on Linux exactly as
 * through the native one elsewhere.
 */

/** A JFrame that skips the teardown the Wayland toolkit tries from its own thread when the program exits. */
private class ViewerFrame(title: String) : JFrame(title) {
    override fun removeNotify() {
        if (EventQueue.isDispatchThread()) super.removeNotify()
    }

    /** The whole surface dark first: no row left white by the toolkit at a fractional scale. */
    override fun paint(g: Graphics) {
        g.color = ViewerLook.back
        g.fillRect(-2, -2, width + 4, height + 4)
        super.paint(g)
    }

    override fun update(g: Graphics) = paint(g)
}

class VideoWindow(private val title: String, private val handler: Handler) {

    /** What the window tells the session. Called on the Swing thread. */
    interface Handler {
        fun input(message: InputMessage)
        /** Ask for control (CONTROL_REQUEST), or leave it (CONTROL_RELEASE). */
        fun control(on: Boolean)
        fun mute(on: Boolean)
        fun pictureWanted(on: Boolean)
        fun closed()
    }

    // Three pictures, so that neither thread ever waits for the other's work:
    // the decoder writes into back, the newest whole picture waits in ready,
    // and Swing draws front. The lock only guards the swaps, never a copy or
    // a drawing: on Wayland drawing is done on the CPU and can take a while.
    private val imageLock = Any()
    private var front: BufferedImage? = null
    private var ready: BufferedImage? = null
    private var back: BufferedImage? = null
    private var fresh = false
    private var readyRotation = 0
    private var rotation = 0

    // Where the picture was drawn last, to turn pointer positions into positions on the other screen.
    @Volatile
    private var toImage: AffineTransform? = null

    @Volatile
    private var drawnW = 0.0

    @Volatile
    private var drawnH = 0.0

    // Size of the picture area in device pixels, read by the decoder thread.
    @Volatile
    private var areaW = 1280

    @Volatile
    private var areaH = 720

    @Volatile
    private var granted = false

    @Volatile
    private var controlling = false

    @Volatile
    private var closed = false

    private var frame: ViewerFrame? = null
    private val picture = Picture()
    private val status = JLabel("Connecting")
    private val warning = JLabel("")
    private val dot = QualityDot()
    private val controlButton = Pill("Control")
    private val soundButton = Pill("Sound", true)
    private val pictureButton = Pill("Picture", true)
    private val fullButton = Pill("Full screen")
    private val cellButton = Pill("All screens")
    private var bar: JPanel? = null
    private var full = false

    // One each (core/MosaicView): the cells of the picture, the one that is
    // this device's (-1 until it is known) and what the person chose
    // instead (null: the own cell; -1: the whole picture). Swing thread.
    @Volatile
    private var cells = 1

    @Volatile
    private var own = -1

    @Volatile
    private var choice: Int? = null

    @Volatile
    private var settling = false

    // The part of the window where the cell is drawn: points outside it are on no screen.
    @Volatile
    private var visible: java.awt.geom.Rectangle2D? = null
    private val settle = Timer(MosaicView.SETTLE_MS.toInt()) { settled() }.apply { isRepeats = false }

    /** The cell drawn now, or -1 for the whole picture. */
    private val shownCell: Int
        get() {
            val k = cells
            if (k < 2) return -1
            val c = choice ?: own
            return if (c in 0 until k) c else -1
        }

    /** While the other device is asked: its name and the code of the pair, drawn large. */
    @Volatile
    private var asking: Pair<String, String>? = null

    fun setAsking(who: Pair<String, String>?) {
        asking = who
        SwingUtilities.invokeLater { picture.repaint() }
    }

    // Before the first picture: a turning arc, redrawn only while there is no picture.
    private var waitAngle = 0
    private val waiting = Timer(40) {
        if (closed || (!settling && synchronized(imageLock) { front != null || ready != null })) {
            (it.source as Timer).stop()
        } else {
            waitAngle = (waitAngle + 9) % 360
            picture.repaint()
        }
    }

    // In full screen the bar hides when the mouse rests, and comes back when it moves.
    private val hideBar = Timer(2500) { if (full) { bar?.isVisible = false } }.apply { isRepeats = false }

    fun open() = SwingUtilities.invokeLater {
        if (closed) return@invokeLater
        val made = ViewerFrame(title)
        made.background = ViewerLook.back
        made.rootPane.background = ViewerLook.back
        made.contentPane.background = ViewerLook.back
        made.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        made.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                handler.closed()
            }

            override fun windowDeactivated(e: WindowEvent) {
                // Keys held when the window lost focus would stay down on the other side.
                releaseHeld()
            }
        })
        runCatching { made.iconImages = AppIcon.awtImages() }
        // Tab and the arrow keys go to the other device, not to the focus of this window.
        made.focusTraversalKeysEnabled = false
        picture.focusTraversalKeysEnabled = false

        status.foreground = ViewerLook.text
        status.font = status.font.deriveFont(Font.PLAIN, 12f)
        status.border = BorderFactory.createEmptyBorder(0, 8, 0, 8)
        warning.foreground = ViewerLook.warnText
        warning.font = warning.font.deriveFont(Font.BOLD, 12f)
        warning.border = BorderFactory.createEmptyBorder(2, 8, 0, 8)

        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 8))
        right.isOpaque = false
        soundButton.isFocusable = false
        soundButton.toolTipText = "Play the sound of the other device (encrypted like the picture)"
        soundButton.addActionListener { handler.mute(!soundButton.isSelected) }
        pictureButton.isFocusable = false
        pictureButton.toolTipText = "Off: only drive the other device, nothing is encoded or sent"
        pictureButton.addActionListener { handler.pictureWanted(pictureButton.isSelected) }
        controlButton.isFocusable = false
        controlButton.isEnabled = granted
        controlButton.toolTipText = "Send the mouse and keyboard of this PC to the other device"
        controlButton.addActionListener {
            if (controlButton.isSelected) {
                // A request goes to the other device; the person there
                // types the code shown here and says yes (section 31.2).
                handler.control(true)
                if (granted) picture.requestFocusInWindow()
            } else {
                releaseHeld()
                controlling = false
                handler.control(false)
            }
        }
        fullButton.toolTipText = "F11 while control is off"
        fullButton.addActionListener { toggleFull() }
        cellButton.isFocusable = false
        cellButton.isVisible = false
        cellButton.toolTipText = "The other PC gives every device a screen of its own: this one, another, or all of them"
        cellButton.addActionListener { nextCell() }
        right.add(Gap())
        right.add(soundButton)
        right.add(pictureButton)
        right.add(controlButton)
        right.add(Gap())
        right.add(cellButton)
        right.add(fullButton)

        val text = JPanel(BorderLayout())
        text.isOpaque = false
        text.add(status, BorderLayout.CENTER)
        text.add(warning, BorderLayout.SOUTH)
        val left = JPanel(BorderLayout())
        left.isOpaque = false
        left.border = BorderFactory.createEmptyBorder(0, 14, 0, 0)
        left.add(dot, BorderLayout.WEST)
        left.add(text, BorderLayout.CENTER)

        val strip = Bar()
        strip.layout = BorderLayout()
        strip.add(left, BorderLayout.CENTER)
        strip.add(right, BorderLayout.EAST)
        bar = strip

        picture.background = ViewerLook.back
        picture.isOpaque = true
        picture.preferredSize = Dimension(1280, 720)
        picture.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = measure()
        })
        val input = Pointer()
        picture.addMouseListener(input)
        picture.addMouseMotionListener(input)
        picture.addMouseWheelListener(input)
        picture.addKeyListener(Keys())
        picture.isFocusable = true

        made.contentPane.layout = BorderLayout()
        made.contentPane.add(picture, BorderLayout.CENTER)
        made.contentPane.add(strip, BorderLayout.SOUTH)
        made.pack()
        made.minimumSize = Dimension(480, 320)
        made.setLocationRelativeTo(null)
        frame = made
        made.isVisible = true
        measure()
        waiting.start()
    }

    /**
     * Full screen where the system allows it (a maximised window otherwise),
     * with the bar hiding while the mouse rests. The other device's keys are
     * untouched: F11 only works here while Control is off.
     */
    private fun toggleFull() {
        val window = frame ?: return
        full = !full
        val device = window.graphicsConfiguration?.device
        val exclusive = runCatching {
            if (device != null && device.isFullScreenSupported) {
                device.fullScreenWindow = if (full) window else null
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!exclusive) window.extendedState = if (full) window.extendedState or Frame.MAXIMIZED_BOTH else window.extendedState and Frame.MAXIMIZED_BOTH.inv()
        fullButton.isSelected = full
        fullButton.text = if (full) "Leave full screen" else "Full screen"
        bar?.isVisible = true
        if (full) hideBar.restart() else hideBar.stop()
        picture.requestFocusInWindow()
    }

    /** The mouse moved: the bar shows again for a while. */
    private fun nudgeBar() {
        if (!full) return
        if (bar?.isVisible == false) bar?.isVisible = true
        hideBar.restart()
    }

    /** How the session is doing, as the colour of the dot: 0 smooth, 1 struggling, 2 waiting. */
    fun setQuality(level: Int) {
        SwingUtilities.invokeLater {
            dot.level = level
            dot.toolTipText = when (level) {
                0 -> "smooth"
                1 -> "the network or the decoder is struggling a little"
                else -> "the picture is waiting or the network is too slow"
            }
            dot.repaint()
        }
    }

    /** Closes the window and overwrites every picture it held. */
    fun close() {
        closed = true
        SwingUtilities.invokeLater {
            waiting.stop()
            hideBar.stop()
            settle.stop()
            if (full) runCatching { frame?.graphicsConfiguration?.device?.fullScreenWindow = null }
        }
        granted = false
        controlling = false
        synchronized(imageLock) {
            wipe(front)
            wipe(ready)
            wipe(back)
            front = null
            ready = null
            back = null
            fresh = false
        }
        SwingUtilities.invokeLater {
            frame?.isVisible = false
            frame?.dispose()
            frame = null
        }
    }

    fun setWarning(text: String) = SwingUtilities.invokeLater { warning.text = text }

    fun setStatus(text: String) = SwingUtilities.invokeLater {
        status.text = text
        status.toolTipText = text
    }

    /**
     * Control is granted by the other side, and only on a verified session.
     * Even then nothing is sent until the Control button is turned on here.
     */
    /**
     * The state of control in this session (part 5): [possible] when the
     * session was opened with control (bit 2), [granted] in state 1. The
     * keys and the pointer go out only while granted and the button is on.
     */
    fun setControlGranted(possible: Boolean, granted: Boolean) {
        if (this.granted && !granted) releaseHeld()
        this.granted = granted
        controlling = granted
        SwingUtilities.invokeLater {
            controlButton.isEnabled = possible
            controlButton.isSelected = granted || (controlButton.isSelected && possible)
            controlButton.toolTipText = when {
                !possible -> "The other device does not offer control in this session"
                granted -> "You are controlling: turn off to give control back"
                else -> "Ask the other device for control"
            }
        }
    }

    /**
     * The size of the stream (CONFIG), from the decoder: a row of cells is
     * recognised here, and the own cell is taken once the shape has stayed
     * the same for a moment (core/MosaicView). Any thread.
     */
    fun streamShape(width: Int, height: Int) = SwingUtilities.invokeLater {
        if (closed) return@invokeLater
        val k = MosaicView.cellsOf(width, height)
        cells = k
        if (own < 0) {
            // Until the own cell is known, a row is not shown: its cell may still be on its way.
            settling = k >= 2
            settle.restart()
            if (settling && !waiting.isRunning) waiting.start()
        }
        refreshCellButton()
        measure()
        picture.repaint()
    }

    private fun settled() {
        if (own < 0) own = MosaicView.ownCell(cells)
        settling = false
        refreshCellButton()
        measure()
        picture.repaint()
    }

    /** The next cell, then the whole picture, then the first cell again. */
    private fun nextCell() {
        val k = cells
        if (k < 2) return
        val now = shownCell
        choice = if (now == k - 1) -1 else now + 1
        refreshCellButton()
        measure()
        picture.repaint()
    }

    private fun refreshCellButton() {
        val k = cells
        cellButton.isVisible = k >= 2
        val c = shownCell
        cellButton.text = when {
            c < 0 -> "All $k screens"
            c == own -> "Your screen (${c + 1} of $k)"
            else -> "Screen ${c + 1} of $k"
        }
        cellButton.isSelected = c >= 0
        bar?.revalidate()
    }

    private fun measure() {
        val scale = pixelScale()
        areaW = (picture.width * scale).toInt().coerceAtLeast(16)
        areaH = (picture.height * scale).toInt().coerceAtLeast(16)
    }

    private fun pixelScale(): Double =
        runCatching { picture.graphicsConfiguration?.defaultTransform?.scaleX }.getOrNull()?.takeIf { it > 0 } ?: 1.0

    /**
     * The size the decoder should convert to: the picture area in device
     * pixels with the aspect of the stream, never larger than the stream.
     */
    fun fit(width: Int, height: Int, rotation: Int): IntArray {
        val turned = rotation % 2 == 1
        val shownW = if (turned) height else width
        val shownH = if (turned) width else height
        // With one cell shown, the cell fills the window: the picture is converted wider.
        val parts = if (shownCell >= 0 && !turned) cells else 1
        val factor = min(1.0, min(areaW.toDouble() * parts / shownW, areaH.toDouble() / shownH))
        val w = (width * factor).toInt().coerceAtLeast(2) and 1.inv()
        val h = (height * factor).toInt().coerceAtLeast(2) and 1.inv()
        return intArrayOf(w.coerceAtLeast(2), h.coerceAtLeast(2))
    }

    /** The buffer the next picture is written into, as packed RGB. */
    fun acquire(width: Int, height: Int): IntArray = synchronized(imageLock) {
        var image = back
        if (image == null || image.width != width || image.height != height) {
            wipe(image)
            image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            back = image
        }
        (image.raster.dataBuffer as DataBufferInt).data
    }

    /** Shows the picture just written: it becomes the one waiting to be drawn. */
    fun publish(rotation: Int) {
        synchronized(imageLock) {
            if (closed) return
            val shown = back ?: return
            back = ready
            ready = shown
            readyRotation = rotation
            fresh = true
        }
        picture.repaint()
    }

    private fun wipe(image: BufferedImage?) {
        if (image == null) return
        runCatching { java.util.Arrays.fill((image.raster.dataBuffer as DataBufferInt).data, 0) }
    }

    // ------------------------------------------------------------------
    // Input towards the other device
    // ------------------------------------------------------------------

    private val heldKeys = HashSet<Int>()
    private val heldButtons = HashSet<Int>()

    private fun send(message: InputMessage) {
        if (!controlling || !granted || closed) return
        handler.input(message)
    }

    private fun releaseHeld() {
        val keys = synchronized(heldKeys) { heldKeys.toList().also { heldKeys.clear() } }
        val buttons = synchronized(heldButtons) { heldButtons.toList().also { heldButtons.clear() } }
        if (!granted) return
        keys.forEach { handler.input(InputMessage.KeyUp(it)) }
        buttons.forEach { handler.input(InputMessage.ButtonUp(it)) }
    }

    /** A point of the window as a position on the picture of CONFIG, 0 to 65535 on each side (section 33.3). */
    private fun place(x: Int, y: Int): Pair<Int, Int>? {
        val inverse = toImage ?: return null
        if (drawnW <= 0 || drawnH <= 0) return null
        visible?.let { if (!it.contains(x.toDouble(), y.toDouble())) return null }
        val at = inverse.transform(Point2D.Double(x.toDouble(), y.toDouble()), null)
        val px = (at.x / drawnW * 65535).toInt()
        val py = (at.y / drawnH * 65535).toInt()
        if (px !in 0..65535 || py !in 0..65535) return null
        return px to py
    }

    private inner class Pointer : MouseAdapter() {

        override fun mouseMoved(e: MouseEvent) {
            nudgeBar()
            place(e.x, e.y)?.let { send(InputMessage.MoveAbsolute(it.first, it.second)) }
        }

        override fun mouseDragged(e: MouseEvent) = mouseMoved(e)

        override fun mousePressed(e: MouseEvent) {
            picture.requestFocusInWindow()
            val button = buttonOf(e) ?: return
            if (place(e.x, e.y) == null) return
            mouseMoved(e)
            synchronized(heldButtons) { heldButtons.add(button) }
            send(InputMessage.ButtonDown(button))
        }

        override fun mouseReleased(e: MouseEvent) {
            val button = buttonOf(e) ?: return
            val was = synchronized(heldButtons) { heldButtons.remove(button) }
            if (was) send(InputMessage.ButtonUp(button))
        }

        override fun mouseWheelMoved(e: MouseWheelEvent) {
            // High resolution wheels and touchpads give fractions of a notch; Shift turns it sideways, as AWT does.
            val units = (e.preciseWheelRotation * 120.0).toInt().coerceIn(-1920, 1920)
            if (units == 0) return
            send(if (e.isShiftDown) InputMessage.Scroll(0, units) else InputMessage.Scroll(units, 0))
        }

        private fun buttonOf(e: MouseEvent): Int? = when (e.button) {
            MouseEvent.BUTTON1 -> BUTTON_LEFT
            MouseEvent.BUTTON2 -> BUTTON_MIDDLE
            MouseEvent.BUTTON3 -> BUTTON_RIGHT
            else -> null
        }
    }

    /**
     * Keys that do something by themselves (arrows, Enter, function keys,
     * modifiers) travel as key presses; characters travel as text, so they
     * come out right whatever the keyboard layout of either side. With Ctrl
     * or Alt held, letters travel as key presses too: they are shortcuts.
     */
    private inner class Keys : KeyAdapter() {

        override fun keyPressed(e: KeyEvent) {
            val code = e.keyCode
            if (code == KeyEvent.VK_F11 && !controlling) {
                toggleFull()
                e.consume()
                return
            }
            if (!asKey(e)) return
            synchronized(heldKeys) { heldKeys.add(code) }
            send(InputMessage.KeyDown(code))
            e.consume()
        }

        override fun keyReleased(e: KeyEvent) {
            val code = e.keyCode
            val was = synchronized(heldKeys) { heldKeys.remove(code) }
            if (was) {
                send(InputMessage.KeyUp(code))
                e.consume()
            }
        }

        override fun keyTyped(e: KeyEvent) {
            if (e.isControlDown || (e.isAltDown && !e.isAltGraphDown) || e.isMetaDown) return
            val c = e.keyChar
            if (c == KeyEvent.CHAR_UNDEFINED || Character.isISOControl(c)) return
            send(InputMessage.Text(c.toString()))
            e.consume()
        }

        private fun asKey(e: KeyEvent): Boolean {
            val code = e.keyCode
            if (code in SPECIAL) return true
            val shortcut = e.isControlDown || (e.isAltDown && !e.isAltGraphDown) || e.isMetaDown
            return shortcut && (code in Vk.LETTER_A..Vk.LETTER_A + 25 || code in Vk.DIGIT_0..Vk.DIGIT_0 + 9)
        }
    }

    private companion object {
        val SPECIAL: Set<Int> = buildSet {
            addAll(
                listOf(
                    Vk.BACK_SPACE, Vk.TAB, Vk.ENTER, Vk.ESCAPE, Vk.PAGE_UP, Vk.PAGE_DOWN, Vk.END, Vk.HOME,
                    Vk.LEFT, Vk.UP, Vk.RIGHT, Vk.DOWN, Vk.DELETE, Vk.INSERT, Vk.SHIFT, Vk.CONTROL, Vk.ALT,
                    Vk.WINDOWS, Vk.CONTEXT_MENU, Vk.CAPS_LOCK, Vk.PAUSE, Vk.PRINTSCREEN
                )
            )
            for (i in 0 until 12) add(Vk.F1 + i)
        }
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    private inner class Picture : JPanel() {

        /** No picture yet: a turning arc and a line of text, in the middle. */
        fun paintWaiting(g: Graphics, line: String = "Waiting for the first picture") {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                val r = 26
                val cx = width / 2
                val cy = height / 2 - 18
                g2.stroke = BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.color = ViewerLook.chip
                g2.drawOval(cx - r, cy - r, 2 * r, 2 * r)
                g2.color = ViewerLook.accent
                g2.drawArc(cx - r, cy - r, 2 * r, 2 * r, -waitAngle, 100)
                val ask = asking
                g2.font = g2.font.deriveFont(Font.PLAIN, 14f)
                val metrics = g2.fontMetrics
                g2.color = ViewerLook.muted
                val text = if (ask != null) "Waiting for a yes on ${ask.first}" else line
                g2.drawString(text, cx - metrics.stringWidth(text) / 2, cy + r + 30)
                if (ask != null) {
                    val hint = "It must show this code:"
                    g2.drawString(hint, cx - metrics.stringWidth(hint) / 2, cy + r + 62)
                    g2.font = Font(Font.MONOSPACED, Font.BOLD, 34)
                    val big = g2.fontMetrics
                    g2.color = ViewerLook.accent
                    g2.drawString(ask.second, cx - big.stringWidth(ask.second) / 2, cy + r + 62 + 12 + big.ascent)
                }
            } finally {
                g2.dispose()
            }
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (closed) return
            // Only the swap holds the lock; the drawing does not, so the
            // decoder never waits for it. front is touched by this thread only.
            val image = synchronized(imageLock) {
                if (fresh) {
                    val newest = ready
                    ready = front
                    front = newest
                    rotation = readyRotation
                    fresh = false
                }
                front
            } ?: return paintWaiting(g)
            if (settling) return paintWaiting(g, "Getting your screen ready")
            val g2 = g.create() as Graphics2D
            try {
                val scale = pixelScale()
                val w = image.width / scale
                val h = image.height / scale
                val cell = if (rotation % 4 == 0) shownCell else -1
                val place = AffineTransform()
                if (cell >= 0) {
                    // One cell of the row, in the middle; the rest of the picture is not drawn.
                    val cw = w / cells
                    val left = width / 2.0 - cw / 2.0
                    val top = height / 2.0 - h / 2.0
                    place.translate(left - cell * cw, top)
                    val shown = java.awt.geom.Rectangle2D.Double(left, top, cw, h)
                    visible = shown
                    g2.clip(shown)
                } else {
                    visible = null
                    place.translate(width / 2.0, height / 2.0)
                    place.rotate(Math.toRadians(rotation * 90.0))
                    place.translate(-w / 2.0, -h / 2.0)
                }
                toImage = runCatching { place.createInverse() }.getOrNull()
                drawnW = w
                drawnH = h
                g2.transform(place)
                // The decoder already made the picture the size of the window in
                // device pixels: unturned, it is copied as it is, which is much
                // faster than filtering it again.
                val oneToOne = rotation % 4 == 0
                g2.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    if (oneToOne) RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR else RenderingHints.VALUE_INTERPOLATION_BILINEAR
                )
                g2.drawImage(image, 0, 0, Math.round(w).toInt(), Math.round(h).toInt(), null)
            } finally {
                g2.dispose()
            }
        }
    }
}

/**
 * The colours of the viewer: dark whatever the theme, so the picture is
 * what the eye goes to. The accent marks what is on.
 */
private object ViewerLook {
    val back = Color(0x0E, 0x0F, 0x12)
    val bar = Color(0x1B, 0x1C, 0x21)
    val line = Color(0x2C, 0x2E, 0x34)
    val chip = Color(0x2A, 0x2C, 0x32)
    val hover = Color(0x36, 0x38, 0x40)
    // The teal of the program icon.
    val accent = Color(0x4F, 0xDB, 0xC5)
    val onAccent = Color(0x00, 0x30, 0x2A)
    val text = Color(0xE4, 0xE4, 0xE9)
    val muted = Color(0x9A, 0xA0, 0xA8)
    val warnText = Color(0xFF, 0xB4, 0xAB)
    val good = Color(0x7D, 0xD5, 0x8C)
    val fair = Color(0xF2, 0xC1, 0x4A)
    val bad = Color(0xFF, 0x8A, 0x80)
}

/** The bar under the picture: a dark strip with a hairline on top. */
private class Bar : JPanel() {
    init {
        isOpaque = true
        background = ViewerLook.bar
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        g.color = ViewerLook.line
        g.fillRect(0, 0, width, 1)
    }
}

/** A space between groups of buttons. */
private class Gap : JComponent() {
    init {
        preferredSize = Dimension(10, 1)
    }
}

/** A rounded toggle, filled with the accent while it is on. */
private class Pill(label: String, on: Boolean = false) : JToggleButton(label, on) {
    init {
        isContentAreaFilled = false
        isBorderPainted = false
        isFocusPainted = false
        isFocusable = false
        isOpaque = false
        isRolloverEnabled = true
        font = font.deriveFont(Font.BOLD, 12f)
        border = BorderFactory.createEmptyBorder(7, 16, 7, 16)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        recolour()
        addChangeListener { recolour() }
    }

    private fun recolour() {
        val wanted = when {
            !isEnabled -> ViewerLook.muted
            isSelected -> ViewerLook.onAccent
            else -> ViewerLook.text
        }
        if (foreground != wanted) foreground = wanted
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = when {
                !isEnabled -> ViewerLook.bar
                isSelected -> ViewerLook.accent
                model.isRollover -> ViewerLook.hover
                else -> ViewerLook.chip
            }
            g2.fillRoundRect(0, 0, width - 1, height - 1, height, height)
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }
}

/** Green, amber or red: how the session is doing. */
private class QualityDot : JComponent() {
    var level = 0

    init {
        preferredSize = Dimension(14, 14)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = when (level) {
                0 -> ViewerLook.good
                1 -> ViewerLook.fair
                else -> ViewerLook.bad
            }
            val d = 10
            g2.fillOval((width - d) / 2, (height - d) / 2, d, d)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Decoder and painter of the receiver: the ffmpeg software decoders for
 * H.264 and H.265, converted straight to the size the window shows.
 */
class DesktopVideoSink(
    private val window: VideoWindow,
    private val onEvent: (String) -> Unit
) : WfssVideoSink {

    private var context: AVCodecContext? = null
    private var packet: AVPacket? = null
    private var decoded: AVFrame? = null
    private var scaler: SwsContext? = null
    private var scalerKey = ""
    private var pixels: BytePointer? = null
    private var pixelsSize = 0L
    private var planes: PointerPointer<BytePointer>? = null
    private var strides: IntPointer? = null
    private var rotation = 0
    private var codec = 0
    private var complained = false

    // Technical log only (WfssLog): what the decoder did over the last second.
    private val decodeTime = WfssMeter()
    private val drawTime = WfssMeter()
    private var logAtNs = System.nanoTime()
    private var logPackets = 0
    private var logPictures = 0
    private var logRefused = 0
    private var logLastError = ""
    private var logFormat = ""

    // The session thread stops the decoder while the decoding thread may
    // still be inside it: every use of the native objects holds this lock,
    // and nothing is opened again once stopped.
    private val lock = Any()
    private var stopped = false

    override fun configure(shape: WfssDescriptor, parameterSets: ByteArray?) = synchronized(lock) {
        if (stopped) throw IllegalStateException("the decoder was stopped")
        configureLocked(shape)
    }

    private fun configureLocked(shape: WfssDescriptor) {
        rotation = shape.rotation
        window.streamShape(shape.width, shape.height)
        if (context != null && codec == shape.codec) {
            // Same codec: the parameter sets travel inside the keyframe and
            // the decoder takes the new size from them.
            avcodec.avcodec_flush_buffers(context)
            WfssLog.d("rx-ffmpeg") { "flushed for $shape (same codec)" }
            return
        }
        release()
        Ff.quiet()

        val found = avcodec.avcodec_find_decoder(if (shape.hevc) avcodec.AV_CODEC_ID_HEVC else avcodec.AV_CODEC_ID_H264)
        if (found == null || found.isNull) throw IllegalStateException("this ffmpeg build cannot decode ${Wfss.codecName(shape.codec)}")
        val ctx = avcodec.avcodec_alloc_context3(found)
        if (ctx == null || ctx.isNull) throw IllegalStateException("cannot allocate the decoder")
        context = ctx
        // Show every frame as soon as it is decoded: no reordering queue, no frame threads.
        ctx.flags(ctx.flags() or avcodec.AV_CODEC_FLAG_LOW_DELAY)
        ctx.thread_count(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        ctx.thread_type(AVCodecContext.FF_THREAD_SLICE)
        // The size comes from the stream, and the stream from the other
        // device: nothing larger than an 8K picture is ever allocated.
        ctx.max_pixels(MAX_PIXELS)
        val code = avcodec.avcodec_open2(ctx, found, null as AVDictionary?)
        if (code < 0) {
            release()
            throw IllegalStateException("the decoder did not open: ${Ff.error(code)}")
        }
        packet = avcodec.av_packet_alloc()
        decoded = avutil.av_frame_alloc()
        codec = shape.codec
        complained = false
        logFormat = ""
        WfssLog.d("rx-ffmpeg") {
            "opened ${found.name().string} for $shape: ${ctx.thread_count()} threads, slice threading, low delay"
        }
    }

    override fun frame(data: ByteArray, offset: Int, length: Int, captureUs: Long, key: Boolean, damaged: Boolean, show: Boolean): Boolean =
        synchronized(lock) {
            if (stopped) false else frameLocked(data, offset, length, key, damaged, show)
        }

    /**
     * Decodes every frame; converts and draws it only when asked to show it.
     * The conversion and the copy into the window cost about as much as the
     * decoding itself, so a frame that a newer one already replaces skips them.
     */
    private fun frameLocked(data: ByteArray, offset: Int, length: Int, key: Boolean, damaged: Boolean, show: Boolean): Boolean {
        val ctx = context ?: return false
        val pkt = packet ?: return false
        val picture = decoded ?: return false
        if (length <= 0) return true

        if (avcodec.av_new_packet(pkt, length) < 0) return false
        pkt.data().position(0).put(data, offset, length)
        if (key) pkt.flags(pkt.flags() or avcodec.AV_PKT_FLAG_KEY)
        val t0 = System.nanoTime()
        val sent = avcodec.avcodec_send_packet(ctx, pkt)
        avcodec.av_packet_unref(pkt)
        logPackets++
        if (sent < 0 && sent != avutil.AVERROR_EAGAIN()) {
            logRefused++
            if (WfssLog.on) logLastError = "${Ff.error(sent)} (key $key, damaged $damaged, $length bytes)"
            if (!complained) {
                complained = true
                onEvent("decoder: ${Ff.error(sent)}")
            }
            logSecond()
            // A frame known to be damaged may be refused without the stream being lost.
            return damaged
        }

        var decodeNs = System.nanoTime() - t0
        while (true) {
            val t1 = System.nanoTime()
            val got = avcodec.avcodec_receive_frame(ctx, picture)
            decodeNs += System.nanoTime() - t1
            if (got < 0) break
            logPictures++
            if (WfssLog.on && logFormat.isEmpty()) {
                logFormat = "${picture.width()}x${picture.height()} pixel format ${picture.format()} " +
                    "colorspace ${picture.colorspace()} range ${picture.color_range()}"
                WfssLog.d("rx-ffmpeg") { "first picture: $logFormat" }
            }
            if (show) {
                val t2 = System.nanoTime()
                show(picture)
                drawTime.add(System.nanoTime() - t2)
            }
            avutil.av_frame_unref(picture)
        }
        decodeTime.add(decodeNs)
        logSecond()
        return true
    }

    /** Technical log only: one line a second about the decoder. */
    private fun logSecond() {
        if (!WfssLog.on) return
        val now = System.nanoTime()
        if (now - logAtNs < 1_000_000_000L) return
        logAtNs = now
        val line = "packets $logPackets  refused $logRefused  pictures out $logPictures  " +
            "decode ${decodeTime.take()}  convert+draw ${drawTime.take()}" +
            (if (logLastError.isNotEmpty()) "  last error: $logLastError" else "")
        WfssLog.d("rx-ffmpeg") { line }
        logPackets = 0
        logRefused = 0
        logPictures = 0
        logLastError = ""
    }

    private fun show(picture: AVFrame) {
        val w = picture.width()
        val h = picture.height()
        if (w <= 0 || h <= 0) return
        val size = window.fit(w, h, rotation)
        val outW = size[0]
        val outH = size[1]

        val key = "${w}x$h:${picture.format()}>${outW}x$outH"
        var converter = scaler
        if (converter == null || key != scalerKey) {
            converter?.let { swscale.sws_freeContext(it) }
            converter = swscale.sws_getContext(
                w, h, picture.format(), outW, outH, avutil.AV_PIX_FMT_BGRA,
                if (outW == w && outH == h) swscale.SWS_FAST_BILINEAR else swscale.SWS_BILINEAR,
                null as SwsFilter?, null as SwsFilter?, null as DoublePointer?
            )
            if (converter == null || converter.isNull) {
                scaler = null
                return
            }
            // The stream says BT.709 video range; older transmitters say nothing and mean BT.601.
            val matrix = if (picture.colorspace() == avutil.AVCOL_SPC_BT709 || (picture.colorspace() == avutil.AVCOL_SPC_UNSPECIFIED && h >= 720)) {
                swscale.SWS_CS_ITU709
            } else {
                swscale.SWS_CS_ITU601
            }
            val full = if (picture.color_range() == avutil.AVCOL_RANGE_JPEG) 1 else 0
            runCatching {
                swscale.sws_setColorspaceDetails(
                    converter, swscale.sws_getCoefficients(matrix), full,
                    swscale.sws_getCoefficients(swscale.SWS_CS_DEFAULT), 1,
                    0, 1 shl 16, 1 shl 16
                )
            }
            scaler = converter
            scalerKey = key
        }

        val needed = outW.toLong() * outH.toLong() * 4L
        var target = pixels
        if (target == null || pixelsSize != needed) {
            target?.let { wipe(it, pixelsSize) }
            target = BytePointer(avutil.av_malloc(needed)).capacity(needed)
            pixels = target
            pixelsSize = needed
        }

        // Allocated here and not with the object: the native libraries are
        // certainly loaded by the time a picture has been decoded.
        val into = planes ?: PointerPointer<BytePointer>(4L).also { planes = it }
        val steps = strides ?: IntPointer(4L).also { strides = it }
        // The index is a Long on purpose: with an Int the call would bind to
        // the overload that takes a list of values.
        into.put(0L, target)
        steps.put(0L, outW * 4)
        swscale.sws_scale(converter, picture.data(), picture.linesize(), 0, h, into, steps)

        val image = window.acquire(outW, outH)
        target.position(0).asByteBuffer().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(image, 0, min(image.size, outW * outH))
        window.publish(rotation)
    }

    private fun wipe(buffer: BytePointer, size: Long) {
        runCatching {
            org.bytedeco.javacpp.Pointer.memset(buffer.position(0), 0, size)
            avutil.av_free(buffer)
        }
    }

    private fun release() {
        packet?.let { runCatching { avcodec.av_packet_free(it) } }
        packet = null
        decoded?.let { runCatching { avutil.av_frame_free(it) } }
        decoded = null
        context?.let { runCatching { avcodec.avcodec_free_context(it) } }
        context = null
        scaler?.let { runCatching { swscale.sws_freeContext(it) } }
        scaler = null
        scalerKey = ""
        pixels?.let { wipe(it, pixelsSize) }
        pixels = null
        pixelsSize = 0
        codec = 0
    }

    override fun stop() {
        synchronized(lock) {
            stopped = true
            release()
        }
    }

    companion object {
        private const val MAX_PIXELS = 36_000_000L

        /** The codecs this build can decode, as a CAPS bit mask. */
        fun codecs(): Int {
            var mask = 0
            runCatching {
                val h264 = avcodec.avcodec_find_decoder(avcodec.AV_CODEC_ID_H264)
                if (h264 != null && !h264.isNull) mask = mask or Wfss.codecBit(Wfss.CODEC_H264)
                val hevc = avcodec.avcodec_find_decoder(avcodec.AV_CODEC_ID_HEVC)
                if (hevc != null && !hevc.isNull) mask = mask or Wfss.codecBit(Wfss.CODEC_H265)
            }
            return mask
        }
    }
}

