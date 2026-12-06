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
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/*
 * Module: platform/linux
 *
 * Everything this program does on Linux goes through a Wayland session:
 *  - LinuxDesktop decides, before anything else starts, whether the program
 *    may run at all. An X11 session is refused outright, and so is a
 *    Wayland session the program could only reach through XWayland.
 *  - WaylandNative is the JNI side of wfss_wayland.c: the desktop portal
 *    over D-Bus and the picture over PipeWire.
 *  - WaylandSession is one grant of the portal: the screen the person chose
 *    in the desktop's own dialog, and mouse and keyboard if they allowed it.
 *  - WaylandCapture is a ScreenCapture on top of that grant.
 *
 * Why X11 is refused: on X11 every program of the session can read every
 * window and every key typed, and can inject input into any other one.
 * A program that shows and controls a screen has no business there.
 */

/** The JNI side of wfss_wayland.c. Every method takes the handle nativeOpen returned. */
object WaylandNative {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var ready = false

    /** Why the library could not be loaded, or null. */
    val error: String? get() = failure

    @Synchronized
    fun load(): Boolean {
        if (ready) return true
        if (failure != null) return false
        failure = NativeLibrary.load("wfss_wayland")?.let {
            "$it. The Wayland capture needs PipeWire and GLib when the program is built: see the README"
        }
        ready = failure == null
        return ready
    }

    @JvmStatic external fun nativeCancelGeneration(): Int
    @JvmStatic external fun nativeCancel()
    @JvmStatic external fun nativeOpen(withInput: Boolean, restore: String?, generation: Int, persist: Int): Long
    @JvmStatic external fun nativeOpenVirtual(generation: Int): Long
    @JvmStatic external fun nativeLastError(): String
    @JvmStatic external fun nativeInfo(handle: Long, info: IntArray)
    @JvmStatic external fun nativeRestoreToken(handle: Long): String?
    @JvmStatic external fun nativeAlive(handle: Long): Boolean
    @JvmStatic external fun nativeStreamStart(handle: Long, fps: Int): Boolean
    @JvmStatic external fun nativeStreamStop(handle: Long)
    @JvmStatic external fun nativeStreamActive(handle: Long, active: Boolean)
    @JvmStatic external fun nativeFrame(handle: Long, info: IntArray, timeoutMs: Int): ByteBuffer?
    @JvmStatic external fun nativePointerMotion(handle: Long, dx: Double, dy: Double)
    @JvmStatic external fun nativePointerAbsolute(handle: Long, x: Double, y: Double)
    @JvmStatic external fun nativeButton(handle: Long, code: Int, down: Boolean)
    @JvmStatic external fun nativeAxis(handle: Long, steps: Int)
    @JvmStatic external fun nativeKeysym(handle: Long, keysym: Int, down: Boolean)
    @JvmStatic external fun nativeKeycode(handle: Long, keycode: Int, down: Boolean)
    @JvmStatic external fun nativeAxisDiscrete(handle: Long, axis: Int, steps: Int)

    /** Smooth scrolling in pixels, positive down and right; [finish] ends the series. */
    @JvmStatic external fun nativeAxisSmooth(handle: Long, dx: Double, dy: Double, finish: Boolean)
    @JvmStatic external fun nativeClose(handle: Long)

    /** A desktop notification, marked transient so it is not kept in the history. Returns its id, 0 when none was shown. */
    @JvmStatic external fun nativeNotify(summary: String, body: String, replaces: Int): Int
    @JvmStatic external fun nativeCloseNotification(id: Int)

    /**
     * The LockedHint of the logind session of this desktop (the session of
     * this process, of XDG_SESSION_ID, or the graphical session of this
     * user): 1 locked, 0 not, -1 not known.
     */
    @JvmStatic external fun nativeScreenLocked(): Int

    /** Why the last nativeScreenLocked gave -1; empty when it did not. */
    @JvmStatic external fun nativeScreenLockError(): String

    /** The archive key of WFSS in the Secret Service; null or false when it is not reachable or not built in. */
    @JvmStatic external fun nativeArchiveKeyLoad(): ByteArray?
    @JvmStatic external fun nativeArchiveKeyStore(key: ByteArray): Boolean
    @JvmStatic external fun nativeArchiveKeyClear()
}

/**
 * The gate every start of the program on Linux goes through. Nothing here
 * starts AWT or opens a connection to a display server.
 */
object LinuxDesktop {

    val isLinux: Boolean = System.getProperty("os.name", "").lowercase().let { it.contains("linux") || it.contains("nux") }

    private const val TOOLKIT = "sun.awt.wl.WLToolkit"
    private const val DECORATION_STYLE = "sun.awt.wl.WindowDecorationStyle"

    /** The live socket of the Wayland compositor, or null. */
    fun waylandSocket(): File? {
        val display = System.getenv("WAYLAND_DISPLAY")?.takeIf { it.isNotBlank() } ?: return null
        val socket = if (display.startsWith("/")) {
            File(display)
        } else {
            val runtime = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.startsWith("/") } ?: return null
            File(runtime, display)
        }
        if (!socket.exists()) return null
        // A socket left behind by a compositor that is gone answers nothing.
        return try {
            SocketChannel.open(StandardProtocolFamily.UNIX).use { it.connect(UnixDomainSocketAddress.of(socket.toPath())) }
            socket
        } catch (e: IOException) {
            null
        } catch (e: UnsupportedOperationException) {
            null
        }
    }

    /** The JetBrains Runtime draws on Wayland; a stock JDK only knows X11. */
    fun runtimeDrawsOnWayland(): Boolean = try {
        Class.forName(TOOLKIT, false, ClassLoader.getSystemClassLoader())
        true
    } catch (e: ClassNotFoundException) {
        false
    } catch (e: LinkageError) {
        false
    }

    /**
     * Null when the program may run here, otherwise the reason it will not.
     * window tells whether this run needs to draw a window.
     */
    fun refusal(window: Boolean): String? {
        if (!isLinux) return null
        val type = System.getenv("XDG_SESSION_TYPE")?.trim()?.lowercase()
        if (type == "x11") {
            return "This is an X11 session. WiFi Screen Streaming does not run on X11: there, any program can read " +
                "the screen and the keyboard of every other one. Log in with a Wayland session (GNOME, KDE Plasma, " +
                "Sway, Hyprland and most desktops offer one on the login screen) and start it again."
        }
        if (waylandSocket() == null) {
            return "No Wayland session found (WAYLAND_DISPLAY does not lead to a running compositor). " +
                "WiFi Screen Streaming only runs inside a Wayland session, never on X11 or XWayland."
        }
        if (window && !runtimeDrawsOnWayland()) {
            return "This Java runtime can only draw windows through X11, which this program refuses. " +
                "Start it with the JetBrains Runtime 21 (it draws on Wayland directly), or use --cli for the " +
                "transmitter in the terminal."
        }
        return null
    }

    /**
     * Settings for AWT before it starts: the Wayland toolkit and drawing on
     * the CPU, so that nothing ever asks for an X11 display.
     */
    fun prepareWindowing(appId: String) {
        if (!isLinux) return
        System.setProperty("java.awt.headless", "false")
        System.setProperty("awt.toolkit.name", "WLToolkit")
        System.setProperty("awt.app.id", appId)
        if (System.getProperty("sun.awt.wl.Shadow") == null) System.setProperty("sun.awt.wl.Shadow", "false")
        // Skiko's OpenGL route asks for an X11 display: never tried.
        System.setProperty("skiko.renderApi", "SOFTWARE")
    }

    /**
     * The icon and the name in the task bar. On Wayland the desktop finds
     * them through the application id of the window ([appId]) in a desktop
     * entry of the same name; without one it shows its generic icon. The
     * entry is written in the folders of this user (XDG_DATA_HOME), never
     * shown in the menus (NoDisplay), with the icon of the app next to the
     * other icons; rewritten only when its content changes. Off the
     * interface thread.
     */
    fun installDesktopEntry(appId: String) {
        if (!isLinux) return
        Thread({
            runCatching {
                val home = System.getProperty("user.home") ?: return@runCatching
                val data = java.io.File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share")
                val icon = java.io.File(data, "icons/hicolor/256x256/apps/$appId.png")
                val png = LinuxDesktop::class.java.getResourceAsStream("/app_icon.png")?.use { it.readBytes() } ?: return@runCatching
                if (!icon.isFile || !icon.readBytes().contentEquals(png)) {
                    icon.parentFile.mkdirs()
                    icon.writeBytes(png)
                }
                // The launcher of an installed package when there is one; a run from the sources has none.
                val exec = System.getProperty("jpackage.app-path")?.takeIf { java.io.File(it).canExecute() && it.none { c -> c == '"' || c == '\\' || c == '%' || c == '\n' } }
                val entry = buildString {
                    append("[Desktop Entry]\n")
                    append("Type=Application\n")
                    append("Name=WiFi Screen Streaming\n")
                    append("Icon=").append(icon.path).append('\n')
                    append("Exec=").append(exec?.let { "\"$it\"" } ?: "true").append('\n')
                    append("StartupWMClass=").append(appId).append('\n')
                    append("NoDisplay=true\n")
                    append("Terminal=false\n")
                }
                val file = java.io.File(data, "applications/$appId.desktop")
                if (!file.isFile || file.readText() != entry) {
                    file.parentFile.mkdirs()
                    file.writeText(entry)
                }
            }
        }, "wfss-desktop-entry").apply { isDaemon = true }.start()
    }

    /** For a run without windows: AWT never starts at all. */
    fun prepareHeadless() {
        if (!isLinux) return
        System.setProperty("java.awt.headless", "true")
    }

    /**
     * After AWT started: the toolkit running is the Wayland one, or the
     * reason the program has to stop. This starts AWT.
     */
    fun verifyToolkit(systemTitleBar: Boolean = false): String? {
        if (!isLinux) return null
        val running = runCatching { java.awt.Toolkit.getDefaultToolkit().javaClass.name }.getOrDefault("none")
        if (running != TOOLKIT) {
            return "AWT started with $running instead of the Wayland toolkit: stopping, nothing is drawn through X11."
        }
        if (systemTitleBar) preferServerDecorations()
        return null
    }

    /**
     * The compositor's own title bar where it draws one, when the person asked
     * for it. By default the runtime draws its own: with KDE's title bar the
     * runtime leaves a white line between the bar and the window content.
     * A -Dsun.awt.wl.WindowDecorationStyle given on the command line wins.
     */
    private fun preferServerDecorations() {
        if (System.getProperty(DECORATION_STYLE) != null) return
        val available = runCatching {
            Class.forName(TOOLKIT).getMethod("isSSDAvailable").invoke(null) == true
        }.getOrDefault(false)
        if (available) System.setProperty(DECORATION_STYLE, "server")
    }

    /** One line for the event list: how the screen is reached here. */
    fun describe(): String = "Wayland desktop portal (ScreenCast, RemoteDesktop for control), picture over PipeWire"
}

/**
 * One grant of the desktop portal: a screen, and mouse and keyboard when
 * the person allowed them. It lives as long as the transmitter runs, so the
 * dialog is shown once per Start; the picture itself only flows while a
 * session is being served (see capture()).
 *
 * Threads: the encoder reads frames, the session injects input, and Stop
 * closes everything, all at the same time. Every native call holds the
 * read side of one lock and close() takes the write side: nothing ever
 * reaches a freed native object.
 */
class WaylandSession private constructor(
    private var handle: Long,
    /** The person allowed mouse and keyboard in the desktop's dialog. */
    val canControl: Boolean,
    private val logicalWidth: Int,
    private val logicalHeight: Int
) : NewScreen {

    private val gate = ReentrantReadWriteLock()
    private var closed = false

    // The capture of the session being served. Its frames point into native
    // memory: the grant is not freed while one of them may still be read.
    // A monitor with wait/notify: only java.lang.Object has them.
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val leaseLock = java.lang.Object()
    private var lease: WaylandCapture? = null

    /** The last size the stream gave, for absolute pointer positions when the portal reported none. */
    @Volatile
    internal var streamWidth = 0

    @Volatile
    internal var streamHeight = 0

    /** The picture stopped for good (the stream failed or ended), seen by the capture. */
    @Volatile
    internal var lost = false

    /**
     * False once the desktop ended the sharing (the person stopped it from
     * the panel, say) or its picture stopped for good: a cheap check, made
     * every second by the virtual screens instead of reading the screens.
     */
    override val alive: Boolean
        get() = !lost && gate.read { !closed && WaylandNative.nativeAlive(handle) }

    internal inline fun <T> withHandle(block: (Long) -> T): T? = gate.read {
        if (closed) null else block(handle)
    }

    /**
     * Starts the picture for one session. The capture of a previous session
     * must have been closed by then: only one stream at a time.
     */
    override fun capture(fps: Int): ScreenCapture? {
        synchronized(leaseLock) {
            val deadline = System.currentTimeMillis() + 3_000L
            while (lease != null && System.currentTimeMillis() < deadline) leaseLock.wait(100)
            if (lease != null) throw IllegalStateException("the screen is still in use by the previous session")
        }
        val started = withHandle { WaylandNative.nativeStreamStart(it, fps.coerceIn(1, 240)) } ?: return null
        if (!started) return null
        val made = WaylandCapture(this)
        synchronized(leaseLock) { lease = made }
        return try {
            made.waitForFirst()
            made
        } catch (e: Exception) {
            made.close()
            throw e
        }
    }

    /** Called by the capture when it is closed, on the thread that read its frames. */
    internal fun release(capture: WaylandCapture) {
        withHandle { WaylandNative.nativeStreamStop(it) }
        synchronized(leaseLock) {
            if (lease === capture) lease = null
            leaseLock.notifyAll()
        }
    }

    /** Coordinates the portal takes for absolute pointer positions. */
    override fun pointerSpace(): Pair<Double, Double>? {
        val w = if (logicalWidth > 0) logicalWidth else streamWidth
        val h = if (logicalHeight > 0) logicalHeight else streamHeight
        return if (w > 0 && h > 0) w.toDouble() to h.toDouble() else null
    }

    fun pointerAbsolute(x: Double, y: Double) {
        if (canControl) withHandle { WaylandNative.nativePointerAbsolute(it, x, y) }
    }

    fun pointerMotion(dx: Double, dy: Double) {
        if (canControl) withHandle { WaylandNative.nativePointerMotion(it, dx, dy) }
    }

    fun button(code: Int, down: Boolean) {
        if (canControl) withHandle { WaylandNative.nativeButton(it, code, down) }
    }

    fun axis(steps: Int, horizontal: Boolean = false) {
        if (canControl && steps != 0) withHandle { WaylandNative.nativeAxisDiscrete(it, if (horizontal) 1 else 0, steps.coerceIn(-16, 16)) }
    }

    /** Smooth scrolling in pixels (NotifyPointerAxis); [finish] when the fingers are up. */
    fun smoothAxis(dx: Double, dy: Double, finish: Boolean) {
        if (canControl) withHandle { WaylandNative.nativeAxisSmooth(it, dx, dy, finish) }
    }

    /** A key by its evdev code (NotifyKeyboardKeycode). */
    fun keycode(evdev: Int, down: Boolean) {
        if (canControl) withHandle { WaylandNative.nativeKeycode(it, evdev, down) }
    }

    /** The logical size of the shared monitor, as the portal gave it, or the stream size. */
    val logicalSize: Pair<Int, Int>?
        get() = pointerSpace()?.let { it.first.toInt() to it.second.toInt() }

    fun keysym(keysym: Int, down: Boolean) {
        if (canControl) withHandle { WaylandNative.nativeKeysym(it, keysym, down) }
    }

    /**
     * Ends the grant: the portal closes the session and the desktop stops
     * showing that the screen is shared. No new native call starts once this
     * begins; the capture still running is given time to let go of its last
     * frame before the memory behind it is wiped and freed.
     */
    override fun close() {
        val toClose = gate.write {
            if (closed) return
            closed = true
            val h = handle
            handle = 0
            h
        }
        synchronized(leaseLock) {
            val deadline = System.currentTimeMillis() + LEASE_WAIT_MS
            while (lease != null && System.currentTimeMillis() < deadline) leaseLock.wait(100)
            lease = null
        }
        WaylandNative.nativeClose(toClose)
    }

    companion object {

        private const val LEASE_WAIT_MS = 15_000L

        // The token that lets the portal skip its dialog the next time. It
        // stays in memory for this run of the program only: the portal is
        // asked not to keep the permission either (persist mode 1).
        @Volatile
        private var restoreToken: String? = null

        /**
         * The RemoteDesktop session of one grant of control (WFSS sections
         * 31.1 and 31.3): created only after the yes, always with
         * persist_mode 0 and no restore token, so the window of the system
         * asks the person every time. Null when the person refused it or the
         * desktop has no RemoteDesktop.
         */
        fun openControl(onEvent: (String) -> Unit): WaylandSession? {
            if (!WaylandNative.load()) {
                onEvent("wayland: ${WaylandNative.error}")
                return null
            }
            val generation = WaylandNative.nativeCancelGeneration()
            onEvent("wayland: the desktop asks whether this grant of control may go ahead")
            val handle = WaylandNative.nativeOpen(true, null, generation, 0)
            if (handle == 0L) {
                onEvent("wayland: control not allowed: ${WaylandNative.nativeLastError()}")
                return null
            }
            val info = IntArray(5)
            WaylandNative.nativeInfo(handle, info)
            if (info[4] == 0 || info[3] == 0) {
                WaylandNative.nativeClose(handle)
                onEvent("wayland: control not allowed in the window of the system")
                return null
            }
            return WaylandSession(handle, true, info[1], info[2])
        }

        /**
         * A new virtual screen of the desktop, shared without control and
         * never remembered (no restore token). The desktop removes it when
         * this session closes, also when this program dies.
         */
        fun openVirtual(onEvent: (String) -> Unit, keepGoing: () -> Boolean): WaylandSession? {
            if (!WaylandNative.load()) {
                onEvent("wayland: ${WaylandNative.error}")
                return null
            }
            val generation = WaylandNative.nativeCancelGeneration()
            onEvent("wayland: the desktop is asked for a new virtual screen")
            val handle = WaylandNative.nativeOpenVirtual(generation)
            if (handle == 0L) {
                onEvent("wayland: no virtual screen: ${WaylandNative.nativeLastError()}")
                return null
            }
            if (!keepGoing()) {
                WaylandNative.nativeClose(handle)
                return null
            }
            val info = IntArray(5)
            WaylandNative.nativeInfo(handle, info)
            onEvent("wayland: virtual screen made" + if (info[1] > 0) " (${info[1]}x${info[2]})" else "")
            return WaylandSession(handle, false, info[1], info[2])
        }

        /** Stops a dialog that is still waiting for an answer: used by Stop. */
        fun cancelPending() {
            if (WaylandNative.load()) runCatching { WaylandNative.nativeCancel() }
        }

        /** Forgets the token: the next Start shows the desktop's dialog again. */
        fun forgetGrant() {
            restoreToken = null
        }

        /**
         * Asks the desktop for the screen, and for mouse and keyboard when
         * withInput is set. Blocks while the desktop shows its dialog. When
         * control is not available here the screen alone is asked for; when
         * the person said no, nothing more is asked.
         */
        fun open(withInput: Boolean, onEvent: (String) -> Unit, keepGoing: () -> Boolean): WaylandSession? {
            if (!WaylandNative.load()) {
                onEvent("wayland: ${WaylandNative.error}")
                return null
            }
            val generation = WaylandNative.nativeCancelGeneration()
            onEvent(
                if (withInput) "wayland: the desktop asks which screen to share and whether it may be controlled"
                else "wayland: the desktop asks which screen to share"
            )
            var handle = WaylandNative.nativeOpen(withInput, restoreToken, generation, 1)
            var control = withInput
            if (handle == 0L) {
                val why = WaylandNative.nativeLastError()
                val declined = why.contains("declined") || why.contains("cancelled")
                if (!withInput || declined || !keepGoing()) {
                    onEvent("wayland: no screen: $why")
                    return null
                }
                onEvent("wayland: control is not available ($why): asking for the screen only")
                control = false
                handle = WaylandNative.nativeOpen(false, restoreToken, generation, 1)
                if (handle == 0L) {
                    onEvent("wayland: no screen: ${WaylandNative.nativeLastError()}")
                    return null
                }
            }
            if (!keepGoing()) {
                WaylandNative.nativeClose(handle)
                return null
            }
            val info = IntArray(5)
            WaylandNative.nativeInfo(handle, info)
            WaylandNative.nativeRestoreToken(handle)?.let { restoreToken = it }
            val granted = control && info[4] != 0 && info[3] != 0
            onEvent(
                "wayland: screen shared" + (if (info[1] > 0) " (${info[1]}x${info[2]})" else "") +
                    if (granted) ", mouse and keyboard allowed" else ""
            )
            return WaylandSession(handle, granted, info[1], info[2])
        }
    }
}

/**
 * The picture of a WaylandSession for one session. A frame handed out by
 * grab() points into memory of the native side and stays valid until the
 * next grab() or close(); both are called by the thread that reads the
 * frames, never by another one.
 */
class WaylandCapture internal constructor(private val session: WaylandSession) : ScreenCapture {
    // Only the thread that reads the frames may close this capture: the
    // memory of the last frame goes away with it.

    private val info = IntArray(5)

    @Volatile
    private var closed = false

    private var lastView: CapturedFrame? = null

    override var width: Int = 0
        private set

    override var height: Int = 0
        private set

    override val label: String = "Wayland portal"

    /** The first picture tells the size: waited for before the encoder is opened. */
    internal fun waitForFirst() {
        if (grab(5_000) == null) throw IllegalStateException("the Wayland screen sent no picture")
    }

    override fun grab(timeoutMs: Int): CapturedFrame? {
        if (closed) throw IllegalStateException("the capture was closed")
        lastView = null
        var reached = false
        val buffer = session.withHandle {
            reached = true
            WaylandNative.nativeFrame(it, info, timeoutMs.coerceIn(0, 5_000))
        }
        if (!reached || info[4] == 0) {
            session.lost = true
            throw IllegalStateException("the desktop ended the screen sharing")
        }
        if (buffer == null) return null
        val format = when (info[3]) {
            1 -> org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR0
            2 -> org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_RGB0
            3 -> org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGRA
            4 -> org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_RGBA
            else -> return null
        }
        width = info[0]
        height = info[1]
        session.streamWidth = width
        session.streamHeight = height
        return CapturedFrame(buffer, info[2], info[0], info[1], format, System.nanoTime() / 1000L).also { lastView = it }
    }

    override fun again(): CapturedFrame? = if (closed) null else lastView

    override fun setActive(active: Boolean) {
        if (!closed) session.withHandle { WaylandNative.nativeStreamActive(it, active) }
    }

    override fun close() {
        if (closed) return
        closed = true
        lastView = null
        // Stopping the stream wipes the native picture buffers.
        session.release(this)
    }
}
