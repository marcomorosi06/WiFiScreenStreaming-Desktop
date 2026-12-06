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

/*
 * Module: platform/new-screens
 *
 * One new screen made for a sharing, whatever the system:
 *   - Linux: a virtual screen of the ScreenCast portal (WaylandSession);
 *   - Windows: a screen of the Virtual Display Driver (VddScreen), which
 *     the person installs apart. Its screens are there all the time, turned
 *     off; one is turned on for a sharing, captured where it is (gdigrab,
 *     following it when it is moved on the map), and turned off again at
 *     the end. When more are needed the driver is asked for more once
 *     (its screens blink when it starts again with them); it is never
 *     asked for fewer, so that nothing blinks at the end.
 * Nothing else of the driver is touched, and the screens of the driver
 * that the person keeps on for their own use are left alone.
 */

/** One new screen of a sharing. */
interface NewScreen {
    /** Still there: false once it is closed, or the desktop took it away. */
    val alive: Boolean

    /** Its size as the desktop sees it, or null. */
    fun pointerSpace(): Pair<Double, Double>?

    /** Its pictures, at most [fps] a second. */
    fun capture(fps: Int): ScreenCapture?

    fun close()
}

object NewScreens {
    /** A new screen for this system, or null (with a line in the events). */
    fun open(onEvent: (String) -> Unit, keepGoing: () -> Boolean): NewScreen? =
        if (LinuxDesktop.isLinux) WaylandSession.openVirtual(onEvent, keepGoing) else VddScreen.open(onEvent, keepGoing)

    /** Windows: makes sure the driver has [count] screens, all at once (one blink), before One each. */
    fun reserve(count: Int, onEvent: (String) -> Unit) {
        if (!LinuxDesktop.isLinux) VddScreen.reserve(count, onEvent)
    }
}

/** A screen of the Virtual Display Driver, turned on for one sharing. */
class VddScreen private constructor(
    private val layout: WindowsLayout,
    private val name: String,
    private val width: Int,
    private val height: Int,
    private val onEvent: (String) -> Unit
) : NewScreen {
    @Volatile
    private var closed = false

    override val alive: Boolean
        get() = !closed && (layout.outputs()?.any { it.name == name && it.enabled } == true)

    override fun pointerSpace(): Pair<Double, Double> = width.toDouble() to height.toDouble()

    override fun capture(fps: Int): ScreenCapture? {
        val where = place() ?: return null
        return FollowingCapture(where, fps, "Windows, new screen ${where.second}") { place() }
    }

    /** Where it is now and its size, or null when it is off or gone. */
    private fun place(): Pair<IntArray, String>? {
        val o = layout.outputs()?.firstOrNull { it.name == name && it.enabled } ?: return null
        return intArrayOf(o.x, o.y, o.width, o.height) to name
    }

    override fun close() {
        if (closed) return
        closed = true
        // Turned off again: the driver keeps it, unseen, for the next time.
        if (!layout.apply(listOf(off(name)))) {
            onEvent("new screen: $name could not be turned off (${layout.lastError}); Windows > Display settings turns it off by hand")
        }
        synchronized(lock) { inUse.remove(name) }
    }

    companion object {
        private val lock = Any()
        private val inUse = HashSet<String>()

        /** At most 8 screens of the driver (the library refuses more), 4 used by One each. */
        private const val MAX = 8
        private const val DEFAULT_W = 1920
        private const val DEFAULT_H = 1080

        private fun off(name: String) = DisplayOutput(0, name, false, 0, 0, 0, 0, 0)

        private fun windowsLayout(onEvent: (String) -> Unit): WindowsLayout? {
            val layout = DisplayLayouts.find() as? WindowsLayout ?: return null
            if (!layout.driverAnswers()) {
                onEvent("new screen: the Virtual Display Driver is not installed (or not running): Share > New screens says how to add it")
                return null
            }
            return layout
        }

        fun reserve(count: Int, onEvent: (String) -> Unit) {
            val layout = windowsLayout(onEvent) ?: return
            synchronized(lock) { grow(layout, count.coerceIn(1, MAX), onEvent) { true } }
        }

        /**
         * The driver with at least [count] screens. Screens that come on by
         * themselves when it starts again (Windows extends the desktop onto
         * new screens) are turned off, unless they were on before or are in
         * use by this program.
         */
        private fun grow(layout: WindowsLayout, count: Int, onEvent: (String) -> Unit, keepGoing: () -> Boolean): Boolean {
            val before = layout.driverScreens()
            if (before.size >= count) return true
            val wasOn = before.filter { it.output.enabled }.map { it.output.name }.toSet()
            onEvent("new screens: the Virtual Display Driver now has $count screens (the screens may blink once)")
            if (!layout.driverCount(count)) {
                onEvent("new screens: the Virtual Display Driver did not take the change")
                return false
            }
            val deadline = System.currentTimeMillis() + 10_000L
            var now = layout.driverScreens()
            while (now.size < count && System.currentTimeMillis() < deadline && keepGoing()) {
                Thread.sleep(250)
                now = layout.driverScreens()
            }
            // Give Windows a moment to finish turning the new ones on.
            Thread.sleep(500)
            now = layout.driverScreens()
            val strays = now.filter { it.output.enabled && it.output.name !in wasOn && it.output.name !in inUse }.map { off(it.output.name) }
            if (strays.isNotEmpty()) layout.apply(strays)
            return now.size >= count
        }

        fun open(onEvent: (String) -> Unit, keepGoing: () -> Boolean): VddScreen? {
            val layout = windowsLayout(onEvent) ?: return null
            val name = synchronized(lock) {
                fun free() = layout.driverScreens().firstOrNull { !it.output.enabled && it.output.name !in inUse }
                var f = free()
                if (f == null) {
                    val want = layout.driverScreens().size + 1
                    if (want > MAX) {
                        onEvent("new screen: the Virtual Display Driver has no screen left ($MAX at most)")
                        return null
                    }
                    if (!grow(layout, want, onEvent, keepGoing)) return null
                    f = free()
                }
                val chosen = f ?: run {
                    onEvent("new screen: no screen of the Virtual Display Driver is free (those that are on are left to you)")
                    return null
                }
                inUse.add(chosen.output.name)
                chosen.output.name
            }
            if (!keepGoing()) {
                synchronized(lock) { inUse.remove(name) }
                return null
            }
            // On, to the right of everything, until VirtualScreens puts it where it belongs.
            val outs = layout.outputs()
            val right = outs?.filter { it.enabled }?.maxOfOrNull { it.x + it.width } ?: 0
            val top = outs?.let { mainOf(it) }?.y ?: 0
            val on = DisplayOutput(0, name, true, right, top, DEFAULT_W, DEFAULT_H, 0)
            if (!layout.apply(listOf(on))) {
                onEvent("new screen: Windows did not turn on $name (${layout.lastError})")
                synchronized(lock) { inUse.remove(name) }
                return null
            }
            val o = waitOn(layout, name)
            if (o == null) {
                onEvent("new screen: $name did not come on")
                layout.apply(listOf(off(name)))
                synchronized(lock) { inUse.remove(name) }
                return null
            }
            onEvent("new screen: $name of the Virtual Display Driver, ${o.width}x${o.height}")
            return VddScreen(layout, name, o.width, o.height, onEvent)
        }

        private fun waitOn(layout: WindowsLayout, name: String): DisplayOutput? {
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                layout.outputs()?.firstOrNull { it.name == name && it.enabled && it.width > 0 }?.let { return it }
                Thread.sleep(200)
            }
            return null
        }
    }
}

/**
 * A rectangle of the desktop that follows its screen: read where it is
 * every second, and the capture opened again there when it moved (the
 * size stays that of the start).
 */
class FollowingCapture(
    first: Pair<IntArray, String>,
    private val fps: Int,
    override val label: String,
    private val where: () -> Pair<IntArray, String>?
) : ScreenCapture {
    private var at = first.first
    private var inner: GrabberCapture = GrabberCapture.openRegion(at[0], at[1], at[2], at[3], fps, label)
    private var checked = System.currentTimeMillis()

    override val width: Int = inner.width
    override val height: Int = inner.height

    override fun grab(timeoutMs: Int): CapturedFrame? {
        val now = System.currentTimeMillis()
        if (now - checked >= 1_000L) {
            checked = now
            val w = where() ?: throw IllegalStateException("the new screen is gone")
            if (w.first[0] != at[0] || w.first[1] != at[1]) {
                at = w.first
                val old = inner
                inner = GrabberCapture.openRegion(at[0], at[1], width, height, fps, label)
                runCatching { old.close() }
            }
        }
        return inner.grab(timeoutMs)
    }

    override fun again(): CapturedFrame? = inner.again()

    override fun setActive(active: Boolean) = inner.setActive(active)

    override fun close() = inner.close()
}
