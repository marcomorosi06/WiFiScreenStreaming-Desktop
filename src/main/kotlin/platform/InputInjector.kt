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
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.KeyEvent

/**
 * Where mouse and keyboard events end up: the Robot on Windows and macOS,
 * the RemoteDesktop portal on a Wayland desktop. The clipboard is never
 * used for anything: whatever is put there can be read by other programs,
 * and some systems keep it in a history or send it to other devices.
 */
interface InputBackend {

    val available: Boolean

    /** What is being controlled, for the event list. */
    val description: String

    /** x and y from 0 to 1000 across the shared screen. */
    fun moveAbsolute(x: Int, y: Int)

    fun moveRelative(dx: Int, dy: Int)

    fun button(button: Int, down: Boolean)

    fun scroll(amount: Int)

    /** A Java key code. False when this side does not know the key. */
    fun key(code: Int, down: Boolean): Boolean

    /** Types text, and says how many characters could not be typed. */
    fun type(text: String): Int

    fun close()
}

/**
 * Characters typed through the system's own Unicode keyboard events, on
 * Windows and macOS: any character, whatever the keyboard layout, and
 * without the clipboard. See wfss_input.c.
 */
object NativeInput {

    private val ready: Boolean by lazy { !LinuxDesktop.isLinux && NativeLibrary.load("wfss_input") == null }

    val available: Boolean get() = ready

    @JvmStatic
    private external fun nativeType(text: String): Boolean

    fun type(text: String): Boolean = ready && runCatching { nativeType(text) }.getOrDefault(false)
}

/** The Robot of Windows and macOS. It has no way to reach a Linux desktop and is never made there. */
class RobotBackend(display: Int) : InputBackend {

    private val robot: Robot? = runCatching {
        if (LinuxDesktop.isLinux || GraphicsEnvironment.isHeadless()) null else Robot().also { it.isAutoWaitForIdle = false }
    }.getOrNull()

    private val bounds: Rectangle? = runCatching {
        val screens = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        (screens.getOrNull(display) ?: screens.firstOrNull())?.defaultConfiguration?.bounds
    }.getOrNull()

    override val available: Boolean get() = robot != null && bounds != null

    override val description: String
        get() = bounds?.let { "a ${it.width}x${it.height} screen" } ?: "nothing"

    override fun moveAbsolute(x: Int, y: Int) {
        val r = robot ?: return
        val b = bounds ?: return
        r.mouseMove(b.x + x * (b.width - 1) / 1000, b.y + y * (b.height - 1) / 1000)
    }

    override fun moveRelative(dx: Int, dy: Int) {
        val r = robot ?: return
        val b = bounds ?: return
        val at = MouseInfo.getPointerInfo()?.location ?: return
        r.mouseMove((at.x + dx).coerceIn(b.x, b.x + b.width - 1), (at.y + dy).coerceIn(b.y, b.y + b.height - 1))
    }

    override fun button(button: Int, down: Boolean) {
        val r = robot ?: return
        val mask = when (button) {
            BUTTON_LEFT -> InputEvent.BUTTON1_DOWN_MASK
            BUTTON_MIDDLE -> InputEvent.BUTTON2_DOWN_MASK
            BUTTON_RIGHT -> InputEvent.BUTTON3_DOWN_MASK
            else -> return
        }
        if (down) r.mousePress(mask) else r.mouseRelease(mask)
    }

    override fun scroll(amount: Int) {
        robot?.mouseWheel(amount)
    }

    override fun key(code: Int, down: Boolean): Boolean {
        val r = robot ?: return false
        return try {
            if (down) r.keyPress(code) else r.keyRelease(code)
            true
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    override fun type(text: String): Int {
        val r = robot ?: return text.length
        if (NativeInput.type(text)) return 0
        // Without the native helper only what has the same key on every
        // layout is typed; the rest is left out and counted.
        var dropped = 0
        for (c in text) {
            val code = when (c) {
                '\n' -> KeyEvent.VK_ENTER
                '\t' -> KeyEvent.VK_TAB
                ' ' -> KeyEvent.VK_SPACE
                in 'a'..'z' -> KeyEvent.VK_A + (c - 'a')
                in 'A'..'Z' -> KeyEvent.VK_A + (c - 'A')
                else -> -1
            }
            if (code < 0) {
                dropped++
                continue
            }
            val shift = c in 'A'..'Z'
            try {
                if (shift) r.keyPress(KeyEvent.VK_SHIFT)
                r.keyPress(code)
                r.keyRelease(code)
            } finally {
                if (shift) runCatching { r.keyRelease(KeyEvent.VK_SHIFT) }
            }
        }
        return dropped
    }

    override fun close() = Unit
}

/**
 * The mouse and keyboard of a Wayland desktop, through the RemoteDesktop
 * portal the person allowed in the desktop's own dialog.
 */
class PortalBackend(private val session: WaylandSession) : InputBackend {

    override val available: Boolean get() = session.canControl && session.alive

    override val description: String get() = "the Wayland desktop"

    override fun moveAbsolute(x: Int, y: Int) {
        val (w, h) = session.pointerSpace() ?: return
        session.pointerAbsolute(x / 1000.0 * w, y / 1000.0 * h)
    }

    override fun moveRelative(dx: Int, dy: Int) = session.pointerMotion(dx.toDouble(), dy.toDouble())

    override fun button(button: Int, down: Boolean) {
        val code = when (button) {
            BUTTON_LEFT -> BTN_LEFT
            BUTTON_MIDDLE -> BTN_MIDDLE
            BUTTON_RIGHT -> BTN_RIGHT
            else -> return
        }
        session.button(code, down)
    }

    override fun scroll(amount: Int) = session.axis(amount)

    override fun key(code: Int, down: Boolean): Boolean {
        val keysym = Keysyms.of(code) ?: return false
        session.keysym(keysym, down)
        return true
    }

    override fun type(text: String): Int {
        var i = 0
        while (i < text.length) {
            val point = text.codePointAt(i)
            i += Character.charCount(point)
            val keysym = Keysyms.forCharacter(point)
            session.keysym(keysym, true)
            session.keysym(keysym, false)
        }
        return 0
    }

    override fun close() = Unit

    private companion object {
        // Linux input event codes of the mouse buttons.
        const val BTN_LEFT = 0x110
        const val BTN_RIGHT = 0x111
        const val BTN_MIDDLE = 0x112
    }
}

/** Java key codes to X keysyms, which is what the RemoteDesktop portal takes. */
object Keysyms {

    private val table: Map<Int, Int> = HashMap<Int, Int>().apply {
        put(Vk.BACK_SPACE, 0xFF08)
        put(Vk.TAB, 0xFF09)
        put(Vk.ENTER, 0xFF0D)
        put(Vk.ESCAPE, 0xFF1B)
        put(Vk.SPACE, 0x20)
        put(Vk.PAGE_UP, 0xFF55)
        put(Vk.PAGE_DOWN, 0xFF56)
        put(Vk.END, 0xFF57)
        put(Vk.HOME, 0xFF50)
        put(Vk.LEFT, 0xFF51)
        put(Vk.UP, 0xFF52)
        put(Vk.RIGHT, 0xFF53)
        put(Vk.DOWN, 0xFF54)
        put(Vk.DELETE, 0xFFFF)
        put(Vk.INSERT, 0xFF63)
        put(Vk.SHIFT, 0xFFE1)
        put(Vk.CONTROL, 0xFFE3)
        put(Vk.ALT, 0xFFE9)
        put(Vk.ALT_GRAPH, 0xFE03)
        put(Vk.WINDOWS, 0xFFEB)
        put(Vk.CONTEXT_MENU, 0xFF67)
        put(Vk.CAPS_LOCK, 0xFFE5)
        put(Vk.NUM_LOCK, 0xFF7F)
        put(Vk.SCROLL_LOCK, 0xFF14)
        put(Vk.PAUSE, 0xFF13)
        put(Vk.PRINTSCREEN, 0xFF61)
        for (i in 0..9) put(Vk.DIGIT_0 + i, 0x30 + i)
        for (i in 0 until 26) put(Vk.LETTER_A + i, 0x61 + i)
        for (i in 0 until 12) put(Vk.F1 + i, 0xFFBE + i)
        for (i in 0..9) put(Vk.NUMPAD_0 + i, 0xFFB0 + i)
        put(Vk.MULTIPLY, 0xFFAA)
        put(Vk.ADD, 0xFFAB)
        put(Vk.SUBTRACT, 0xFFAD)
        put(Vk.DECIMAL, 0xFFAE)
        put(Vk.DIVIDE, 0xFFAF)
        put(Vk.COMMA, 0x2C)
        put(Vk.MINUS, 0x2D)
        put(Vk.PERIOD, 0x2E)
        put(Vk.SLASH, 0x2F)
        put(Vk.SEMICOLON, 0x3B)
        put(Vk.EQUALS, 0x3D)
        put(Vk.OPEN_BRACKET, 0x5B)
        put(Vk.BACK_SLASH, 0x5C)
        put(Vk.CLOSE_BRACKET, 0x5D)
        put(Vk.BACK_QUOTE, 0x60)
        put(Vk.QUOTE, 0x27)
    }

    fun of(code: Int): Int? = table[code]

    /** Latin-1 characters are their own keysym; everything else has the Unicode form. */
    fun forCharacter(point: Int): Int = when {
        point == '\n'.code -> 0xFF0D
        point == '\t'.code -> 0xFF09
        point in 0x20..0x7E || point in 0xA0..0xFF -> point
        else -> 0x01000000 or point
    }
}

/**
 * Applies the input messages of a paired device. It keeps count of what is
 * held down, lets everything go when the device goes quiet with a key or a
 * button still pressed, and ends the session when the events come faster
 * than any person could produce them.
 */
class InputInjector(
    private val onEvent: (String) -> Unit,
    private val backend: InputBackend = RobotBackend(0)
) {

    private val lock = Any()
    private val pressedButtons = LinkedHashSet<Int>()
    private val pressedKeys = LinkedHashSet<Int>()

    @Volatile
    private var lastEvent = System.currentTimeMillis()

    @Volatile
    private var alive = true

    private var windowStart = System.currentTimeMillis()
    private var windowCount = 0
    private var toldAboutDropped = false

    init {
        Thread {
            while (alive) {
                try {
                    Thread.sleep(500)
                } catch (e: InterruptedException) {
                    break
                }
                val idle = System.currentTimeMillis() - lastEvent
                val stuck = synchronized(lock) { pressedButtons.isNotEmpty() || pressedKeys.isNotEmpty() }
                if (alive && stuck && idle > STUCK_MS) {
                    onEvent("input: nothing for ${idle / 1000} s with something held down, letting it go")
                    releaseEverything()
                }
            }
        }.also {
            it.isDaemon = true
            it.name = "input-watchdog"
            it.start()
        }
    }

    val available: Boolean get() = backend.available

    val description: String get() = backend.description

    fun apply(message: InputMessage) {
        if (!alive) return
        synchronized(lock) {
            count(1)
            lastEvent = System.currentTimeMillis()
            when (message) {
                is InputMessage.Video, InputMessage.Ping -> Unit

                is InputMessage.MoveAbsolute -> backend.moveAbsolute(message.x.coerceIn(0, 1000), message.y.coerceIn(0, 1000))

                is InputMessage.MoveRelative -> backend.moveRelative(message.dx.coerceIn(-4096, 4096), message.dy.coerceIn(-4096, 4096))

                is InputMessage.ButtonDown -> {
                    backend.button(message.button, true)
                    pressedButtons.add(message.button)
                }

                is InputMessage.ButtonUp -> {
                    backend.button(message.button, false)
                    pressedButtons.remove(message.button)
                }

                is InputMessage.Scroll -> backend.scroll(message.amount.coerceIn(-16, 16))

                is InputMessage.KeyDown -> {
                    // Nobody holds dozens of keys at once: a device that tries is not typing.
                    if (pressedKeys.size >= MAX_HELD_KEYS && message.keyCode !in pressedKeys) return
                    if (backend.key(message.keyCode, true)) pressedKeys.add(message.keyCode)
                }

                is InputMessage.KeyUp -> {
                    backend.key(message.keyCode, false)
                    pressedKeys.remove(message.keyCode)
                }

                is InputMessage.Text -> {
                    // Only what a keyboard can type: control characters other than new line and tab are left out.
                    val text = message.value.filter { it == '\n' || it == '\t' || !Character.isISOControl(it) }
                    if (text.isEmpty()) return
                    // Pasted text arrives as one message: its characters count less than separate key presses.
                    count(text.length / 4)
                    val dropped = backend.type(text)
                    if (dropped > 0 && !toldAboutDropped) {
                        toldAboutDropped = true
                        onEvent("input: $dropped characters could not be typed on this PC and were left out")
                    }
                }
            }
        }
    }

    fun releaseEverything() {
        val keys: List<Int>
        val buttons: List<Int>
        synchronized(lock) {
            keys = pressedKeys.toList()
            buttons = pressedButtons.toList()
            pressedKeys.clear()
            pressedButtons.clear()
            keys.forEach { runCatching { backend.key(it, false) } }
            buttons.forEach { runCatching { backend.button(it, false) } }
            // A modifier pressed outside the counted keys must not stay down either.
            for (modifier in listOf(Vk.SHIFT, Vk.CONTROL, Vk.ALT, Vk.ALT_GRAPH, Vk.WINDOWS)) {
                if (modifier !in keys) runCatching { backend.key(modifier, false) }
            }
        }
        if (keys.isNotEmpty() || buttons.isNotEmpty()) {
            onEvent("input: let go of ${keys.size} keys and ${buttons.size} buttons")
        }
    }

    fun shutdown() {
        if (!alive) return
        alive = false
        releaseEverything()
        runCatching { backend.close() }
    }

    fun forgetRateWindow() {
        synchronized(lock) {
            windowStart = System.currentTimeMillis()
            windowCount = 0
        }
        lastEvent = System.currentTimeMillis()
    }

    private fun count(events: Int) {
        val now = System.currentTimeMillis()
        if (now - windowStart >= 1000) {
            windowStart = now
            windowCount = 0
        }
        windowCount += events
        if (windowCount > MAX_PER_SECOND) {
            throw WssProtocolException("too many input events per second")
        }
    }

    private companion object {
        const val STUCK_MS = 3_000L
        const val MAX_PER_SECOND = 1000
        const val MAX_HELD_KEYS = 16
    }
}
