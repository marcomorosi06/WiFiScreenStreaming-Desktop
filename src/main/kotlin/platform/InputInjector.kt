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
 * Where the input of a grant ends up: the RemoteDesktop portal on a
 * Wayland desktop, the Robot on Windows and macOS (a declared deviation:
 * the specification knows only the portal). The control side of the host
 * (part 5) has already checked every command, the epoch, the buckets and
 * the blocked combinations; this only carries them out. The clipboard is
 * never used.
 */
interface InputBackend {

    val available: Boolean

    /** What is being controlled, for the event list. */
    val description: String

    /** Logical pixels from the top left corner of the monitor of [stream]. */
    fun moveAbsolute(stream: Int, x: Int, y: Int)

    fun moveRelative(dx: Int, dy: Int)

    /** An evdev button code (BTN_LEFT ...). */
    fun button(evdev: Int, down: Boolean)

    /** Whole notches, positive down or right. */
    fun scroll(steps: Int, horizontal: Boolean)

    /**
     * Smooth scrolling in pixels, positive down and right, as a touchpad
     * gives it; [finish] ends a series. False where only whole notches can
     * be given: the caller then gathers notches.
     */
    fun smoothScroll(dx: Double, dy: Double, finish: Boolean): Boolean = false

    /** An evdev key code. False when this side cannot press it. */
    fun key(evdev: Int, down: Boolean): Boolean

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

    @JvmStatic
    private external fun nativeScreenLocked(): Int

    @JvmStatic
    private external fun nativeIdleMs(): Long

    fun type(text: String): Boolean = ready && runCatching { nativeType(text) }.getOrDefault(false)

    /** Windows: the input desktop is not the default one; macOS: the session is locked. 1, 0, or -1 when not known. */
    fun screenLocked(): Int = if (ready) runCatching { nativeScreenLocked() }.getOrDefault(-1) else -1

    /** Milliseconds since the last input of this computer, injected or not; null when not known. */
    fun idleMs(): Long? = if (ready) runCatching { nativeIdleMs() }.getOrDefault(-1L).takeIf { it >= 0 } else null
}

/**
 * Whether a person is using this computer (section 28.1 of the
 * specification): the milliseconds since its last physical input, not
 * counting the input this program injected for a grant of control. The
 * system tells only the last input of any kind, so an input that comes
 * within INJECTION_MARGIN_MS of an injection is taken as the injection's;
 * what a person does in that margin, during a grant, is not seen. Before
 * the first reading, and where the system cannot tell (Linux), it is not
 * known, and the host then counts the computer as in use.
 */
object LocalUse {
    private const val INJECTION_MARGIN_MS = 1500L

    @Volatile
    private var lastInjected = 0L

    private var lastPhysical: Long? = null

    /** Called for every input injected. */
    fun injected() {
        lastInjected = System.currentTimeMillis()
    }

    /** Milliseconds since the last physical input, or null when not known. */
    @Synchronized
    fun idleMs(): Long? {
        val idle = NativeInput.idleMs() ?: return null
        val now = System.currentTimeMillis()
        val last = now - idle
        if (last > lastInjected + INJECTION_MARGIN_MS) {
            lastPhysical = maxOf(lastPhysical ?: last, last)
        }
        val physical = lastPhysical ?: return null
        return (now - physical).coerceAtLeast(0L)
    }
}

/**
 * The lock of the screen, for condition 4 of section 31.1: a grant of
 * control ends as soon as the screen locks, and control is offered only
 * where the lock can be read. 1 locked, 0 not locked, -1 not known.
 */
object ScreenLock {
    fun state(): Int = if (LinuxDesktop.isLinux) {
        if (WaylandNative.load()) runCatching { WaylandNative.nativeScreenLocked() }.getOrDefault(-1) else -1
    } else {
        NativeInput.screenLocked()
    }

    /** Why the lock cannot be read, when state() gave -1; empty when not known. */
    fun reason(): String = if (LinuxDesktop.isLinux && WaylandNative.load()) {
        runCatching { WaylandNative.nativeScreenLockError() }.getOrDefault("")
    } else {
        ""
    }
}

/** The Robot of Windows and macOS. It has no way to reach a Linux desktop and is never made there. */
class RobotBackend(display: Int) : InputBackend {

    /** The shared screen in desktop coordinates: the geometry sent to the host (section 31.3). */
    val screen: Rectangle? get() = bounds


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

    override fun moveAbsolute(stream: Int, x: Int, y: Int) {
        val r = robot ?: return
        val b = bounds ?: return
        r.mouseMove(b.x + x.coerceIn(0, b.width - 1), b.y + y.coerceIn(0, b.height - 1))
    }

    override fun moveRelative(dx: Int, dy: Int) {
        val r = robot ?: return
        val b = bounds ?: return
        val at = MouseInfo.getPointerInfo()?.location ?: return
        r.mouseMove((at.x + dx).coerceIn(b.x, b.x + b.width - 1), (at.y + dy).coerceIn(b.y, b.y + b.height - 1))
    }

    override fun button(evdev: Int, down: Boolean) {
        val r = robot ?: return
        val mask = when (HidKeys.buttonOfEvdev(evdev)) {
            BUTTON_LEFT -> InputEvent.BUTTON1_DOWN_MASK
            BUTTON_MIDDLE -> InputEvent.BUTTON2_DOWN_MASK
            BUTTON_RIGHT -> InputEvent.BUTTON3_DOWN_MASK
            else -> return
        }
        if (down) r.mousePress(mask) else r.mouseRelease(mask)
    }

    override fun scroll(steps: Int, horizontal: Boolean) {
        if (!horizontal) robot?.mouseWheel(steps)
    }

    override fun key(evdev: Int, down: Boolean): Boolean {
        val r = robot ?: return false
        val code = HidKeys.vkOfEvdev(evdev) ?: return false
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
 * session that the person allowed in the window of the system for this
 * grant (section 31.3): evdev codes go to NotifyKeyboardKeycode and
 * NotifyPointerButton as the host gives them.
 */
class PortalBackend(private val session: WaylandSession) : InputBackend {

    override val available: Boolean get() = session.canControl && session.alive

    override val description: String get() = "the Wayland desktop"

    override fun moveAbsolute(stream: Int, x: Int, y: Int) = session.pointerAbsolute(x.toDouble(), y.toDouble())

    override fun moveRelative(dx: Int, dy: Int) = session.pointerMotion(dx.toDouble(), dy.toDouble())

    override fun button(evdev: Int, down: Boolean) = session.button(evdev, down)

    override fun scroll(steps: Int, horizontal: Boolean) = session.axis(steps, horizontal)

    override fun smoothScroll(dx: Double, dy: Double, finish: Boolean): Boolean {
        if (!session.canControl) return false
        session.smoothAxis(dx, dy, finish)
        return true
    }

    override fun key(evdev: Int, down: Boolean): Boolean {
        session.keycode(evdev, down)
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

    override fun close() = runCatching { session.close() }.let { }
}

/** Characters to X keysyms, for TEXT through the RemoteDesktop portal. */
object Keysyms {

    /** Latin-1 characters are their own keysym; everything else has the Unicode form. */
    fun forCharacter(point: Int): Int = when {
        point == '\n'.code -> 0xFF0D
        point == '\t'.code -> 0xFF09
        point in 0x20..0x7E || point in 0xA0..0xFF -> point
        else -> 0x01000000 or point
    }
}

/**
 * Carries out the input of a grant. It keeps count of what is held down
 * and lets everything go when the grant ends or the device goes quiet with
 * something still pressed.
 */
class InputInjector(
    private val onEvent: (String) -> Unit,
    private val backend: InputBackend
) {

    private val lock = Any()
    private val pressedButtons = LinkedHashSet<Int>()
    private val pressedKeys = LinkedHashSet<Int>()
    private var scrollV = 0
    private var scrollH = 0
    /** A smooth scroll is going on, and when its last piece came. */
    private var smoothOpen = false
    private var smoothAt = 0L

    @Volatile
    private var lastEvent = System.currentTimeMillis()

    @Volatile
    private var alive = true

    private var toldAboutDropped = false

    init {
        Thread {
            while (alive) {
                try {
                    Thread.sleep(100)
                } catch (e: InterruptedException) {
                    break
                }
                // A smooth scroll that stopped: the end of the series, as when fingers lift.
                synchronized(lock) {
                    if (alive && smoothOpen && System.currentTimeMillis() - smoothAt > SMOOTH_END_MS) {
                        smoothOpen = false
                        runCatching { backend.smoothScroll(0.0, 0.0, true) }
                    }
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

    fun apply(input: WfssInject) {
        if (!alive) return
        LocalUse.injected()
        synchronized(lock) {
            lastEvent = System.currentTimeMillis()
            when (input) {
                is WfssInject.Pointer -> backend.moveAbsolute(input.stream, input.x, input.y)
                is WfssInject.Button -> {
                    backend.button(input.evdev, input.down)
                    if (input.down) pressedButtons.add(input.evdev) else pressedButtons.remove(input.evdev)
                }
                is WfssInject.Scroll -> {
                    // 1/120 of a notch (section 33.1): smooth where the desktop takes it,
                    // otherwise whole notches go out and the rest waits.
                    val px = SCROLL_PX_PER_NOTCH / 120.0
                    if (backend.smoothScroll(input.horizontal * px, input.vertical * px, false)) {
                        smoothOpen = true
                        smoothAt = System.currentTimeMillis()
                        return@synchronized
                    }
                    scrollV += input.vertical
                    scrollH += input.horizontal
                    val v = scrollV / 120
                    val h = scrollH / 120
                    scrollV -= v * 120
                    scrollH -= h * 120
                    if (v != 0) backend.scroll(v.coerceIn(-16, 16), false)
                    if (h != 0) backend.scroll(h.coerceIn(-16, 16), true)
                }
                is WfssInject.Key -> {
                    if (backend.key(input.evdev, input.down)) {
                        if (input.down) pressedKeys.add(input.evdev) else pressedKeys.remove(input.evdev)
                    }
                }
                is WfssInject.Text -> {
                    val dropped = backend.type(input.text)
                    if (dropped > 0 && !toldAboutDropped) {
                        toldAboutDropped = true
                        onEvent("input: $dropped characters could not be typed on this PC and were left out")
                    }
                }
            }
        }
    }

    fun releaseEverything() {
        LocalUse.injected()
        val keys: List<Int>
        val buttons: List<Int>
        synchronized(lock) {
            keys = pressedKeys.toList()
            buttons = pressedButtons.toList()
            pressedKeys.clear()
            pressedButtons.clear()
            keys.forEach { runCatching { backend.key(it, false) } }
            buttons.forEach { runCatching { backend.button(it, false) } }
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

    private companion object {
        const val STUCK_MS = 3_000L
        const val SMOOTH_END_MS = 150L
        /** Pixels of smooth scrolling for one notch (120 units): the step the desktops use for a wheel click. */
        const val SCROLL_PX_PER_NOTCH = 10.0
    }
}
