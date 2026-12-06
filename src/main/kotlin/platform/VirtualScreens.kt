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
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/*
 * Module: platform/virtual-screens
 *
 * The receivers as screens of this PC (Linux only, outside the protocol:
 * for WFSS the picture is still one screen of T). Three modes:
 *
 *   mirror  the usual sharing of an existing monitor;
 *   extend  a new virtual screen, placed next to the main one;
 *   only    the same virtual screen, with the physical screens turned off;
 *   each    one virtual screen for every device that watches, all of them
 *           in one picture (platform/Mosaic, app/EachScreens);
 *   each-only  the same, with the physical screens turned off while
 *           someone watches (platform/ScreensOff, the same safeguards).
 *
 * The virtual screen is made by the ScreenCast portal (source type 4) and
 * exists only while its portal session lives: the desktop removes it when
 * the session closes, also when this program dies. Its place and the
 * physical screens are set through a DisplayLayout, one per desktop
 * (KDE Plasma and GNOME 47 or later for now).
 *
 * Never without a screen. The physical screens are turned off only when:
 * the virtual screen is enabled, someone is watching it, and a guard
 * process is running. Then:
 *   - a window asks to keep it, and puts the physical screens back after
 *     CONFIRM_SECONDS without an answer;
 *   - with nobody watching for VIEWER_GRACE_MS, when the portal session
 *     ends, when the virtual screen disappears, on Stop and on exit, the
 *     physical screens come back;
 *   - the guard is a separate process (bash) that ignores SIGINT, SIGHUP,
 *     SIGTERM and SIGQUIT; it puts the physical screens back when this
 *     program dies or stops answering for GUARD_SILENCE_S;
 *   - nothing is ever saved for the physical-only setup: after a forced
 *     restart the virtual screen does not exist, so the desktop uses the
 *     configuration it had for the physical screens alone.
 * Control is never offered in extend, only or each (ScreenServer).
 *
 * In a group (each) the screens of this PC are never turned off, so there
 * is no guard and no question; every place is computed on the screens as
 * they are now (the other virtual screens of the group included), because
 * the screens of the group move each other.
 */

const val SCREEN_MIRROR = "mirror"
const val SCREEN_EXTEND = "extend"
const val SCREEN_ONLY = "only"
const val SCREEN_EACH = "each"
const val SCREEN_EACH_ONLY = "each-only"
val SCREEN_MODES = listOf(SCREEN_MIRROR, SCREEN_EXTEND, SCREEN_ONLY, SCREEN_EACH, SCREEN_EACH_ONLY)

/** A screen of its own for every device (each, each-only). */
fun isEachMode(mode: String): Boolean = mode == SCREEN_EACH || mode == SCREEN_EACH_ONLY

/** The physical screens are turned off while someone watches (only, each-only). */
fun isOffMode(mode: String): Boolean = mode == SCREEN_ONLY || mode == SCREEN_EACH_ONLY

/** The mode of the two choices of the Share page: new screens or not, one each or not, the physical screens off or not. */
fun screenModeOf(virtual: Boolean, each: Boolean, off: Boolean): String = when {
    !virtual -> SCREEN_MIRROR
    each && off -> SCREEN_EACH_ONLY
    each -> SCREEN_EACH
    off -> SCREEN_ONLY
    else -> SCREEN_EXTEND
}

/** What a mode becomes when saved: the physical screens are never off at a start from the settings. */
fun savedScreenMode(mode: String): String = when (mode) {
    SCREEN_ONLY -> SCREEN_EXTEND
    SCREEN_EACH_ONLY -> SCREEN_EACH
    else -> mode
}
val SCREEN_SIDES = listOf("left", "right", "above", "below")

/** One output of the desktop, in logical pixels. */
data class DisplayOutput(
    val id: Int,
    val name: String,
    val enabled: Boolean,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val priority: Int
)

/** One desktop's way to read and change the layout of its screens. */
interface DisplayLayout {
    val label: String

    /** The connected outputs, or null when they cannot be read. */
    fun outputs(): List<DisplayOutput>?

    /** The program and arguments that set these outputs as given (enabled, place, priority), in one change; empty when it cannot be said safely. */
    fun command(target: List<DisplayOutput>): List<String>

    fun apply(target: List<DisplayOutput>): Boolean

    /** Makes [name] the main screen (the one with the panel and the taskbar); the others keep their order. */
    fun setMain(name: String): Boolean

    /** What the last failed change said, cut short and printable, for the events. */
    val lastError: String

    /**
     * The command line of a guard: a process of its own that waits for a
     * line from this program at least every [silenceS] seconds, lets go on
     * "done", and puts [target] back when the program dies or goes silent.
     * Null when there is none. Linux: bash with a fixed script around
     * [command]; Windows: rundll32 with WfssGuard (WindowsLayout).
     */
    fun guardArgv(target: List<DisplayOutput>, silenceS: Int): List<String>? =
        DisplayLayouts.bashGuard(command(target), silenceS)
}

/** The main screen: the first by priority among those turned on. */
fun mainOf(outputs: List<DisplayOutput>): DisplayOutput? =
    outputs.filter { it.enabled }.minByOrNull { if (it.priority > 0) it.priority else Int.MAX_VALUE }

/** "dx,dy" of Options.screenPlace, or null. */
fun parsePlace(text: String): Pair<Int, Int>? {
    val p = text.split(',')
    if (p.size != 2) return null
    val x = p[0].trim().toIntOrNull() ?: return null
    val y = p[1].trim().toIntOrNull() ?: return null
    return if (x in -100_000..100_000 && y in -100_000..100_000) x to y else null
}

object DisplayLayouts {
    /**
     * Whether this desktop can make and arrange new screens: KDE Plasma
     * (kscreen-doctor), GNOME 47 or later (gdctl), or Windows with the
     * Virtual Display Driver installed (off outside a sharing). The options that need
     * it are greyed out elsewhere. Read in the window: a Compose state.
     */
    val supported: Boolean
        get() {
            val now = System.currentTimeMillis()
            if (checkedAt == 0L) {
                checkedAt = now
                cached.value = check()
            } else if (now - checkedAt > 5_000L && !checking) {
                // Read again at most every 5 s, off the thread of the window
                // (the pipe of the driver may take a moment): on Windows the
                // driver may be installed or removed while the program runs.
                checkedAt = now
                checking = true
                val t = Thread {
                    try {
                        cached.value = check()
                    } finally {
                        checking = false
                    }
                }
                t.name = "wfss-screens-check"
                t.isDaemon = true
                t.start()
            }
            return cached.value
        }

    /** Read again now, on the calling thread (after installing or removing the driver). */
    fun recheck() {
        cached.value = check()
        checkedAt = System.currentTimeMillis()
    }

    private fun check(): Boolean = when (val found = find()) {
        null -> false
        // Windows: the driver installed (it is off outside a sharing: VddPower).
        is WindowsLayout -> VddPower.device() != null
        else -> true
    }

    @Volatile
    private var checkedAt = 0L

    @Volatile
    private var checking = false

    private val cached = androidx.compose.runtime.mutableStateOf(false)

    /** The layout of this desktop, or null where virtual screens are not supported yet. */
    fun find(): DisplayLayout? {
        val desktop = (System.getenv("XDG_CURRENT_DESKTOP") ?: "").uppercase().split(':')
        if ("KDE" in desktop) return KdeLayout.find()
        // GNOME 47 and later (gdctl); wlroots (wlr-output-management) would go here.
        if ("GNOME" in desktop) return GnomeLayout.find()
        // Windows: its own library (never built for Linux), and the Virtual Display Driver.
        if (NativeLibrary.os == "windows") return WindowsLayout.find()
        return null
    }

    /** The guard of the Linux layouts: bash with a fixed script; [restore] is passed as arguments, never as text of the script. */
    fun bashGuard(restore: List<String>, silenceS: Int): List<String>? {
        if (restore.isEmpty()) return null
        val bash = systemProgram("bash") ?: return null
        // $0 is a name for ps; "$@" the restoring command, run as it is.
        val script = "trap '' INT HUP TERM QUIT PIPE\n" +
            "while IFS= read -r -t $silenceS line; do\n" +
            "  [ \"\$line\" = done ] && exit 0\n" +
            "done\n" +
            "exec \"\$@\"\n"
        return listOf(bash.path, "--norc", "--noprofile", "-c", script, "wfss-screen-guard") + restore
    }

    /** A program from a system directory only: never from PATH or the working directory. */
    internal fun systemProgram(name: String): File? =
        listOf("/usr/bin", "/bin", "/usr/local/bin", "/run/current-system/sw/bin")
            .map { File(it, name) }
            .firstOrNull { it.isFile && it.canExecute() }
}

/** KDE Plasma 6 (5.27 too): kscreen-doctor, outputs named by their names (checked), never by number. */
class KdeLayout private constructor(private val doctor: File) : DisplayLayout {
    override val label = "KDE Plasma (kscreen-doctor)"

    @Volatile
    override var lastError = ""
        private set

    override fun outputs(): List<DisplayOutput>? {
        val text = run(listOf(doctor.path, "-j"), capture = true) ?: return null
        return try {
            // Only the JSON: anything printed before it is skipped.
            val start = text.indexOf('{')
            if (start < 0) return null
            val root = MiniJson(text.substring(start)).value() as? Map<*, *> ?: return null
            (root["outputs"] as? List<*>)?.mapNotNull { parse(it as? Map<*, *> ?: return@mapNotNull null) }
        } catch (e: Exception) {
            null
        }
    }

    private fun parse(o: Map<*, *>): DisplayOutput? {
        if (o["connected"] != true) return null
        val id = (o["id"] as? Double)?.toInt() ?: return null
        val pos = o["pos"] as? Map<*, *>
        val size = o["size"] as? Map<*, *>
        val scale = (o["scale"] as? Double)?.takeIf { it in 0.25..8.0 } ?: 1.0
        // The size of the current mode, else "size": both in device pixels.
        val current = o["currentModeId"]?.toString()
        val mode = (o["modes"] as? List<*>)?.mapNotNull { it as? Map<*, *> }?.firstOrNull { it["id"]?.toString() == current }
        val px = (mode?.get("size") as? Map<*, *>) ?: size
        var w = (((px?.get("width") as? Double) ?: 0.0) / scale).toInt()
        var h = (((px?.get("height") as? Double) ?: 0.0) / scale).toInt()
        // Rotation 2 (left) and 8 (right) swap the sides.
        val rotation = (o["rotation"] as? Double)?.toInt() ?: 1
        if (rotation == 2 || rotation == 8) w = h.also { h = w }
        return DisplayOutput(
            id = id,
            name = (o["name"] as? String ?: "").filter { it in ' '..'~' }.take(64),
            enabled = o["enabled"] == true,
            x = ((pos?.get("x") as? Double) ?: 0.0).toInt(),
            y = ((pos?.get("y") as? Double) ?: 0.0).toInt(),
            width = w,
            height = h,
            priority = ((o["priority"] as? Double) ?: 0.0).toInt()
        )
    }

    override fun command(target: List<DisplayOutput>): List<String> {
        val args = mutableListOf(doctor.path)
        for (o in target) {
            // By name: the numbers of kscreen-doctor change from one run to
            // the next when a screen is added. A name goes into an argument
            // only when it is letters, digits, - and _ (no dot: kscreen-doctor
            // splits on it); otherwise nothing is changed at all.
            if (!safeName(o.name)) return emptyList()
            val n = o.name
            if (o.enabled) {
                args += "output.$n.enable"
                args += "output.$n.position.${o.x},${o.y}"
                if (o.priority > 0) args += "output.$n.priority.${o.priority}"
            } else {
                args += "output.$n.disable"
            }
        }
        return args
    }

    override fun apply(target: List<DisplayOutput>): Boolean {
        val argv = command(target)
        if (argv.isEmpty()) {
            lastError = "a screen has a name that is not used in a command: " + target.joinToString { it.name }
            return false
        }
        return run(argv, capture = false) != null
    }

    override fun setMain(name: String): Boolean {
        if (!safeName(name)) {
            lastError = "a screen has a name that is not used in a command: $name"
            return false
        }
        // Priority 1 is the main screen of Plasma: the others move down by themselves.
        return run(listOf(doctor.path, "output.$name.priority.1"), capture = false) != null
    }

    private fun safeName(name: String) = name.length in 1..64 && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    private fun run(argv: List<String>, capture: Boolean): String? = try {
        // When reading, the warnings of Qt on stderr must not mix with the JSON.
        val b = ProcessBuilder(argv).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        if (capture) b.redirectError(ProcessBuilder.Redirect.DISCARD) else b.redirectErrorStream(true)
        val p = b.start()
        val out = p.inputStream.readNBytes(1 shl 20).toString(Charsets.UTF_8)
        if (!p.waitFor(10, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            null
        } else if (p.exitValue() != 0) {
            lastError = out.filter { it in ' '..'~' }.trim().take(200)
            null
        } else if (capture) out else ""
    } catch (e: Exception) {
        lastError = e.javaClass.simpleName
        null
    }

    companion object {
        fun find(): KdeLayout? = DisplayLayouts.systemProgram("kscreen-doctor")?.let { KdeLayout(it) }
    }
}

/**
 * One virtual screen of one sharing, and the promise to give the physical
 * screens back. Every change runs on one thread of its own.
 */
class VirtualScreens private constructor(
    private val layout: DisplayLayout,
    private val virtual: DisplayOutput,
    private val before: List<DisplayOutput>,
    private val alive: () -> Boolean,
    private val onEvent: (String) -> Unit,
    private val onMap: (List<DisplayOutput>, String) -> Unit,
    private val confirmer: ScreenConfirmer,
    private val onEnd: () -> Unit,
    /** The names of every virtual screen of the group (each); null for extend and only. */
    private val group: (() -> Set<String>)? = null
) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "wfss-screens").apply { isDaemon = true } }
    private val physical = before.filter { it.name != virtual.name }

    @Volatile
    private var closed = false

    @Volatile
    private var physicalOff = false

    @Volatile
    private var wantOnly = false

    // Kept by the person in the window; until then the physical screens
    // come back after CONFIRM_SECONDS, even if the window never showed.
    @Volatile
    private var kept = false

    @Volatile
    private var offSince = 0L

    @Volatile
    private var watched = false

    @Volatile
    private var unwatchedSince = 0L

    // When the screens were last read to check that the virtual one is there.
    private var outputsCheckedAt = 0L

    private var guard: Process? = null
    private var guardIn: OutputStream? = null
    private var confirm: (() -> Unit)? = null

    private var wantedX = Int.MIN_VALUE
    private var wantedY = 0

    /** What the person sees in the events: extend or only, now. */
    val onlyNow: Boolean get() = physicalOff

    /** The name of the virtual screen among the outputs of the desktop. */
    val name: String get() = virtual.name

    /**
     * The screens next to which this one is placed: the physical screens as
     * they were, or, in a group, every screen as it is now except this one
     * (the virtual screens of the group are counted even when the desktop
     * reports them as not enabled).
     */
    private fun others(): List<DisplayOutput> {
        val fixed = physical.filter { it.enabled }
        val g = group ?: return fixed
        val names = g()
        val now = layout.outputs() ?: return fixed
        return now.filter { it.name != virtual.name && (it.enabled || it.name in names) && it.width > 0 && it.height > 0 }
    }

    // ----------------------------------------------------------- placing

    private fun place(side: String, rel: Pair<Int, Int>? = null) {
        val around = others()
        // The places are kept relative to the main screen of this PC, also
        // when a virtual screen was made the main one.
        val own = physical.map { it.name }.toSet()
        val main = mainOf(around.filter { it.name in own }) ?: mainOf(around) ?: return
        // A place chosen on the map before Start: relative to the main screen, used when it still fits.
        if (rel != null) {
            val x = main.x + rel.first
            val y = main.y + rel.second
            if (fits(x, y)) {
                placeAt(x, y, "where it was chosen")
                return
            }
            onEvent("virtual screen: the place chosen on the map does not fit these screens: $side instead")
        }
        val vw = virtual.width.coerceAtLeast(1)
        val vh = virtual.height.coerceAtLeast(1)
        var vx: Int
        var vy: Int
        when (side) {
            "left" -> { vx = main.x - vw; vy = main.y }
            "above" -> { vx = main.x; vy = main.y - vh }
            "below" -> { vx = main.x; vy = main.y + main.height }
            else -> { vx = main.x + main.width; vy = main.y }
        }
        // In a group the side may be taken by another virtual screen: go on
        // past it, in the same direction, until the place is free.
        if (group != null) {
            for (step in 0 until 8) {
                val hit = around.firstOrNull { vx < it.x + it.width && it.x < vx + vw && vy < it.y + it.height && it.y < vy + vh } ?: break
                when (side) {
                    "left" -> vx = hit.x - vw
                    "above" -> vy = hit.y - vh
                    "below" -> vy = hit.y + hit.height
                    else -> vx = hit.x + hit.width
                }
            }
        }
        placeAt(vx, vy, "$side of ${main.name.ifEmpty { "the main screen" }}")
    }

    /** The virtual screen at x, y (logical pixels of the desktop), checked and tried again. */
    private fun placeAt(x: Int, y: Int, what: String) {
        val enabled = others()
        if (enabled.isEmpty()) return
        // Kept in the frame of the physical screens as they were: used again when they come back.
        wantedX = x
        wantedY = y
        // With the physical screens off there is nothing to be next to.
        if (physicalOff) {
            onEvent("virtual screen: the place is used when the screens of this PC come back")
            return
        }
        var vx = x
        var vy = y
        var dx = 0
        var dy = 0
        // No negative places: everything moves so that the top left is 0,0.
        val minX = minOf(vx, enabled.minOf { it.x })
        val minY = minOf(vy, enabled.minOf { it.y })
        if (minX < 0) dx = -minX
        if (minY < 0) dy = -minY
        vx += dx
        vy += dy
        // Priorities 0: a move never changes which screen is the main one.
        val target = enabled.map { it.copy(x = it.x + dx, y = it.y + dy, priority = 0) } + virtual.copy(enabled = true, x = vx, y = vy, priority = 0)
        val anchor = enabled[0]
        val ax = anchor.x + dx
        val ay = anchor.y + dy
        // The desktop may still be setting up the new screen and put it
        // back where it wanted: read it again, and try again up to 4 times.
        for (attempt in 1..4) {
            if (closed) return
            val applied = layout.apply(target)
            Thread.sleep(400L * attempt)
            val now = layout.outputs()
            val v = now?.firstOrNull { it.name == virtual.name }
            val m = now?.firstOrNull { it.name == anchor.name }
            // The desktop may shift everything: what counts is the place next to the anchor.
            if (applied && v != null && m != null && v.x - m.x == vx - ax && v.y - m.y == vy - ay) {
                onEvent("virtual screen: placed $what")
                publish(now)
                return
            }
            if (attempt == 4) {
                onEvent("virtual screen: not placed $what" + (if (!applied) ": ${layout.lastError.ifEmpty { "the change was refused" }}" else ": the desktop moved it to ${v?.x},${v?.y}, asked $vx,$vy"))
                now?.let { publish(it) }
            }
        }
    }

    /** The map for the interface, in the frame of the physical screens as they were. */
    private fun publish(now: List<DisplayOutput>) {
        // A group draws its map itself, from the screens as they are now.
        if (group != null) {
            runCatching { onMap(now, virtual.name) }
            return
        }
        val ref = physical.filter { it.enabled }.firstNotNullOfOrNull { p -> now.firstOrNull { it.name == p.name }?.let { p to it } }
        val ox = ref?.let { it.second.x - it.first.x } ?: 0
        val oy = ref?.let { it.second.y - it.first.y } ?: 0
        runCatching { onMap(now.filter { it.enabled }.map { it.copy(x = it.x - ox, y = it.y - oy) }, virtual.name) }
    }

    // ------------------------------------------------------------- guard

    private fun startGuard(): Boolean {
        val argv = layout.guardArgv(physical, GUARD_SILENCE_S) ?: return false
        return try {
            val p = ProcessBuilder(argv)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            guard = p
            guardIn = p.outputStream
            Thread({
                while (!closed && p.isAlive) {
                    if (!beat("ok")) break
                    try {
                        Thread.sleep(GUARD_BEAT_MS)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            }, "wfss-screen-guard").apply { isDaemon = true }.start()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun beat(line: String): Boolean = try {
        synchronized(this) {
            guardIn?.let {
                it.write((line + "\n").toByteArray())
                it.flush()
            } != null
        }
    } catch (e: Exception) {
        false
    }

    /** With done false the guard is let go without "done": it restores by itself. */
    private fun stopGuard(done: Boolean) {
        if (done) beat("done")
        synchronized(this) {
            runCatching { guardIn?.close() }
            guardIn = null
        }
        guard?.let { runCatching { it.waitFor(2, TimeUnit.SECONDS) } }
        guard = null
    }

    // -------------------------------------------------------- only mode

    private fun turnPhysicalOff() {
        if (closed || physicalOff || !wantOnly) return
        val now = layout.outputs()
        val v = now?.firstOrNull { it.name == virtual.name }
        when {
            !alive() -> return
            !watched -> {
                onEvent("only this screen: waiting until someone watches the virtual screen")
                return
            }
            // kscreen-doctor may report the virtual screen of the portal as
            // not enabled while it is shown: present and its session alive is
            // what counts (alive() is checked above).
            v == null -> {
                onEvent("only this screen: refused, the virtual screen is not among the screens")
                return
            }
            guard?.isAlive != true -> {
                onEvent("only this screen: refused, the guard that brings the screens back is not running")
                return
            }
        }
        physicalOff = true
        kept = false
        offSince = System.currentTimeMillis()
        outputsCheckedAt = offSince
        if (!layout.apply(physical.filter { it.enabled }.map { it.copy(enabled = false) })) {
            bringBack("the desktop refused the change", end = true)
            return
        }
        // Read again: at least the virtual screen must be on.
        val after = layout.outputs()
        if (after == null || after.none { it.name == virtual.name } || !alive()) {
            bringBack("no screen would have been left on", end = true)
            return
        }
        onEvent("only this screen: the physical screens are off; keep it within $CONFIRM_SECONDS s or they come back")
        confirm = confirmer(CONFIRM_SECONDS, {
            worker.execute {
                if (physicalOff) {
                    kept = true
                    onEvent("only this screen: kept")
                }
            }
        }, {
            worker.execute {
                wantOnly = false
                bringBack("asked, or no answer", end = true)
            }
        })
    }

    /**
     * The physical screens back. With end, Only WFSS failed or was refused:
     * the sharing ends, so the viewers do not become a screen next to them.
     */
    private fun bringBack(why: String, end: Boolean = false) {
        confirm?.invoke()
        confirm = null
        if (!physicalOff) return
        val ok = layout.apply(physical)
        physicalOff = false
        if (ok && !closed && wantedX != Int.MIN_VALUE) placeAt(wantedX, wantedY, "where it was")
        if (ok && !closed && !end && wantMain) mainNow()
        onEvent("only this screen: the physical screens are back ($why)" + if (ok) "" else "; the change failed, the guard tries again when sharing stops")
        if (end && !closed) {
            onEvent("only this screen: the sharing ends")
            Thread(onEnd, "wfss-screens-end").apply { isDaemon = true }.start()
        }
    }

    private fun watch() {
        while (!closed) {
            try {
                Thread.sleep(WATCH_MS)
            } catch (e: InterruptedException) {
                return
            }
            if (closed) return
            worker.execute {
                if (closed) return@execute
                if (!alive()) {
                    bringBack("the virtual screen ended", end = true)
                    return@execute
                }
                if (physicalOff) {
                    if (guard?.isAlive != true) bringBack("the guard stopped", end = true)
                    else if (!kept && System.currentTimeMillis() - offSince > (CONFIRM_SECONDS + 1) * 1_000L) {
                        wantOnly = false
                        bringBack("no answer", end = true)
                    }
                    else if (!watched && System.currentTimeMillis() - unwatchedSince > VIEWER_GRACE_MS) bringBack("nobody is watching", end = true)
                    // A backstop only, every OUTPUTS_CHECK_MS: alive() above already sees the
                    // portal session and the stream end. Reading the screens runs kscreen-doctor,
                    // and doing it every second made the picture stop now and then (KWin).
                    else if (System.currentTimeMillis() - outputsCheckedAt > OUTPUTS_CHECK_MS) {
                        outputsCheckedAt = System.currentTimeMillis()
                        if (layout.outputs()?.none { it.name == virtual.name } != false) bringBack("the virtual screen is gone", end = true)
                    }
                } else if (wantOnly && watched) {
                    turnPhysicalOff()
                }
            }
        }
    }

    // ------------------------------------------------------------ public

    /** extend (false) or only (true): one click, no new sharing needed. */
    fun setOnly(on: Boolean) = worker.execute {
        wantOnly = on
        if (on) turnPhysicalOff() else bringBack("extend asked")
    }

    /** Touches a screen of this PC on one side and covers none. */
    private fun fits(x: Int, y: Int): Boolean {
        val w = virtual.width
        val h = virtual.height
        val on = others()
        val overlaps = on.any { x < it.x + it.width && it.x < x + w && y < it.y + it.height && it.y < y + h }
        val touches = on.any {
            ((x + w == it.x || it.x + it.width == x) && y < it.y + it.height && it.y < y + h) ||
                ((y + h == it.y || it.y + it.height == y) && x < it.x + it.width && it.x < x + w)
        }
        return !overlaps && touches
    }

    /** Next to the main screen, while sharing. */
    fun setSide(side: String) = worker.execute { if (!closed) place(side) }

    /**
     * Placed again, at the place kept ([rel], relative to the main screen)
     * or on [side]: in a group, after the screens of this PC came back.
     * Blocks until it is done, so that the screens of a group move one at
     * a time.
     */
    fun replace(side: String, rel: Pair<Int, Int>?) {
        if (closed) return
        runCatching { worker.submit { if (!closed) place(side, rel) }.get(20, TimeUnit.SECONDS) }
    }

    /**
     * Anywhere, while sharing: x, y in the frame of the screens of this PC
     * as the last map gave them. Snapped by the interface, checked here:
     * it must touch a physical screen and overlap none.
     */
    fun moveTo(x: Int, y: Int) = worker.execute {
        if (closed) return@execute
        if (!fits(x, y)) onEvent("virtual screen: that place is refused (it must touch a screen of this PC and cover none)")
        else placeAt(x, y, "at $x,$y")
    }

    /** This virtual screen is the main one: set after it is placed, and again when the screens of this PC come back. */
    @Volatile
    var wantMain = false

    /** Makes it the main screen now (the choice on the map, while sharing). */
    fun becomeMain() = worker.execute {
        wantMain = true
        if (!closed) mainNow()
    }

    /** Lets the screens of this PC decide again (another screen was made the main one). */
    fun leaveMain() {
        wantMain = false
    }

    /** A screen of this PC, [name], becomes the main one again. */
    fun physicalMain(name: String) = worker.execute {
        wantMain = false
        if (closed) return@execute
        if (!layout.setMain(name)) onEvent("main screen: not changed: ${layout.lastError.ifEmpty { "the change was refused" }}")
        layout.outputs()?.let { publish(it) }
    }

    /**
     * The desktop may give the main screen to a new output by itself: when
     * that was not asked, it goes back to the main screen of this PC.
     */
    private fun keepOwnMain() {
        val now = layout.outputs() ?: return
        if (mainOf(now.filter { it.enabled })?.name != virtual.name) return
        val own = physical.map { it.name }.toSet()
        val back = mainOf(physical.filter { it.enabled }) ?: mainOf(now.filter { it.enabled && it.name in own }) ?: return
        if (layout.setMain(back.name)) onEvent("virtual screen: the desktop made it the main screen by itself: ${back.name} is the main one again")
        layout.outputs()?.let { publish(it) }
    }

    private fun mainNow() {
        if (physicalOff) return
        if (layout.setMain(virtual.name)) {
            onEvent("virtual screen: ${virtual.name} is now the main screen, with the taskbar")
        } else {
            onEvent("virtual screen: could not be made the main screen: ${layout.lastError.ifEmpty { "the change was refused" }}")
        }
        layout.outputs()?.let { publish(it) }
    }

    /** Whether at least one admitted viewer is watching now. */
    fun setWatched(now: Boolean) {
        if (watched && !now) unwatchedSince = System.currentTimeMillis()
        watched = now
    }

    /** Gives everything back. Called before the portal session closes. */
    fun close() {
        if (closed) return
        if (group != null) {
            // Nothing was turned off and there is no guard: the screen goes
            // with its portal session, and the places of the physical screens
            // are given back once by the group (app/EachScreens).
            closed = true
            worker.shutdown()
            return
        }
        val done = java.util.concurrent.CountDownLatch(1)
        worker.execute {
            wantedX = Int.MIN_VALUE
            bringBack("sharing stopped")
            // The places of the physical screens too (left and above move them).
            val ok = layout.apply(physical)
            closed = true
            stopGuard(done = ok)
            done.countDown()
        }
        if (!done.await(15, TimeUnit.SECONDS)) {
            // The worker is stuck: the guard is told nothing and acts on its own.
            closed = true
        }
        worker.shutdown()
    }

    companion object {
        const val CONFIRM_SECONDS = 15
        private const val GUARD_SILENCE_S = 6
        private const val GUARD_BEAT_MS = 1_500L
        private const val WATCH_MS = 1_000L
        private const val VIEWER_GRACE_MS = 3_000L

        /** How often the screens are read, as a backstop, while the physical ones are off. */
        internal const val OUTPUTS_CHECK_MS = 30_000L

        /** The outputs before the portal is asked, to find the new one after. */
        fun snapshot(layout: DisplayLayout): List<DisplayOutput>? = layout.outputs()

        /**
         * Finds the one new output made by the portal, places it and starts
         * the guard. Null (and nothing changed) when it is not exactly one.
         */
        fun attach(
            layout: DisplayLayout,
            before: List<DisplayOutput>,
            side: String,
            rel: Pair<Int, Int>?,
            logicalW: Int,
            logicalH: Int,
            alive: () -> Boolean,
            onEvent: (String) -> Unit,
            onMap: (List<DisplayOutput>, String) -> Unit,
            confirmer: ScreenConfirmer,
            onEnd: () -> Unit,
            group: (() -> Set<String>)? = null,
            main: Boolean = false
        ): VirtualScreens? {
            // Windows: the screens of the Virtual Display Driver are there
            // before, turned off; one of them coming on is the new one, and
            // only those. Elsewhere a new screen is a new name.
            val windows = layout as? WindowsLayout
            val known = (if (windows != null) before.filter { it.enabled } else before).map { it.name }.toSet()
            var found: List<DisplayOutput> = emptyList()
            var now: List<DisplayOutput>? = null
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                now = layout.outputs()
                found = now?.filter { it.name !in known } ?: emptyList()
                if (windows != null) {
                    val driver = windows.last.filter { it.virtual }.map { it.output.name }.toSet()
                    found = found.filter { it.name in driver }
                }
                // More than one new: the one the desktop calls virtual, else the one of the size of the portal.
                // Plasma calls them Virtual-..., GNOME Meta-...
                if (found.size > 1) found = found.filter { it.name.startsWith("Virtual", ignoreCase = true) || it.name.startsWith("Meta-") }.ifEmpty { found }
                if (found.size > 1) found = found.filter { it.width == logicalW && it.height == logicalH }.ifEmpty { found }
                if (found.isNotEmpty()) break
                Thread.sleep(250)
            }
            if (found.size != 1 || now == null) {
                onEvent(
                    "virtual screen: the new screen could not be told apart (" +
                        (if (now == null) "the screens could not be read" else "${found.size} new among " + now.joinToString { it.name }) +
                        "): left where the desktop put it, only this screen not available"
                )
                return null
            }
            onEvent("virtual screen: found ${found[0].name} ${found[0].width}x${found[0].height}")
            var v = found[0]
            if (v.width <= 0 || v.height <= 0) v = v.copy(width = logicalW, height = logicalH)
            val made = VirtualScreens(layout, v, now.filter { it.name != v.name }, alive, onEvent, onMap, confirmer, onEnd, group)
            if (group == null && !made.startGuard()) onEvent("virtual screen: no guard process could start: only this screen is not available")
            made.wantMain = main
            made.worker.execute {
                made.place(side, rel)
                if (made.closed) return@execute
                if (made.wantMain) made.mainNow() else made.keepOwnMain()
            }
            // A group is watched by its coordinator: nothing is ever turned off there.
            if (group == null) Thread({ made.watch() }, "wfss-screens-watch").apply { isDaemon = true }.start()
            return made
        }
    }
}

/**
 * Asks to keep Only WFSS: seconds, keep, back; returns what closes the
 * question. The time limit does not depend on it (VirtualScreens.watch).
 */
typealias ScreenConfirmer = (Int, () -> Unit, () -> Unit) -> (() -> Unit)

/** Just enough JSON for kscreen-doctor -j: objects, arrays, strings, numbers, true, false, null. */
internal class MiniJson(private val s: String) {
    private var i = 0
    private var depth = 0

    fun value(): Any? {
        space()
        if (i >= s.length) throw IllegalArgumentException("end")
        return when (s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> num()
        }
    }

    private fun space() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun enter() {
        if (++depth > 32) throw IllegalArgumentException("too deep")
    }

    private fun obj(): Map<String, Any?> {
        enter()
        i++
        val m = LinkedHashMap<String, Any?>()
        space()
        if (s.getOrNull(i) == '}') { i++; depth--; return m }
        while (true) {
            space()
            val k = str()
            space()
            if (s.getOrNull(i++) != ':') throw IllegalArgumentException(":")
            m[k] = value()
            space()
            when (s.getOrNull(i++)) {
                ',' -> continue
                '}' -> { depth--; return m }
                else -> throw IllegalArgumentException("}")
            }
        }
    }

    private fun arr(): List<Any?> {
        enter()
        i++
        val l = ArrayList<Any?>()
        space()
        if (s.getOrNull(i) == ']') { i++; depth--; return l }
        while (true) {
            l += value()
            space()
            when (s.getOrNull(i++)) {
                ',' -> continue
                ']' -> { depth--; return l }
                else -> throw IllegalArgumentException("]")
            }
        }
    }

    private fun str(): String {
        if (s.getOrNull(i) != '"') throw IllegalArgumentException("\"")
        i++
        val b = StringBuilder()
        while (i < s.length) {
            val c = s[i++]
            when (c) {
                '"' -> return b.toString()
                '\\' -> {
                    val e = s.getOrNull(i++) ?: break
                    when (e) {
                        'n' -> b.append('\n')
                        't' -> b.append('\t')
                        'r' -> b.append('\r')
                        'b' -> b.append('\b')
                        'f' -> b.append('\u000c')
                        'u' -> {
                            if (i + 4 > s.length) throw IllegalArgumentException("u")
                            b.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> b.append(e)
                    }
                }
                else -> b.append(c)
            }
        }
        throw IllegalArgumentException("string")
    }

    private fun num(): Double {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(start, i).toDouble()
    }

    private fun word(w: String, v: Any?): Any? {
        if (!s.startsWith(w, i)) throw IllegalArgumentException(w)
        i += w.length
        return v
    }
}
