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

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/*
 * Module: app/each
 *
 * One screen for every device that watches (SCREEN_EACH; Linux, KDE Plasma
 * for now). Outside the protocol: for WFSS this is still one picture of T
 * (platform/Mosaic).
 *
 *   - Start asks the desktop for nothing: the picture is one waiting cell.
 *   - When a paired device is admitted (its yes given, or permission
 *     Always), it gets a cell at the end of the mosaic at once, drawn as
 *     "getting your screen ready", then a new virtual screen of its own
 *     from the ScreenCast portal (source type 4), placed where it was put
 *     the last time for that device, or on the chosen side.
 *   - The first time for a device, the person at this PC is asked where
 *     its screen goes (the map, ScreenAsk); the answer is kept for that
 *     device only (Options.screenPlaces, by a hash of the code of the pair).
 *   - A device that stops watching keeps its screen, and the windows on it,
 *     for GRACE_MS: if it comes back, its screen comes back to it.
 *   - Guests are removed: they would see the screens of the other devices.
 *   - Stop, or the end of the program, closes every portal session: the
 *     desktop removes the virtual screens; the screens of this PC are put
 *     back where they were.
 * With the physical screens off (each-only) the rules of Only WFSS hold
 * (platform/ScreensOff): a guard, a question, back by themselves; when
 * they come back the screens of the devices are placed again, one at a
 * time. Control is never offered (ScreenServer).
 */

/** The question of where the screen of a device goes, with the map as it is now. */
class ScreenAsk(
    /** The name of the device, as paired. */
    val device: String,
    /** The name of its virtual screen among the outputs. */
    val screen: String,
    val outputs: List<DisplayOutput>,
    /** The names of the devices on their virtual screens. */
    val labels: Map<String, String>,
    /** Dropped on the map: placed there and kept for this device. */
    val place: (Int, Int) -> Unit,
    /** Where it is now is fine: kept for this device. */
    val keep: () -> Unit
)

class EachScreens(
    private val layout: DisplayLayout,
    private val mosaic: MosaicCapture,
    private val fps: Int,
    private val side: String,
    private val running: () -> Boolean,
    private val onEvent: (String) -> Unit,
    /** The screens of the desktop now, and the names of the devices on the virtual ones; empty when the group ended. */
    private val onMap: (List<DisplayOutput>, Map<String, String>) -> Unit,
    /** The place kept for a device (by its key), relative to the top left of the main screen. */
    private val placeOf: (String) -> Pair<Int, Int>?,
    private val remember: (String, Pair<Int, Int>) -> Unit,
    /** Asks where a new screen goes; null when there is no window to ask in. */
    private val ask: ((ScreenAsk) -> Unit)?,
    /** The key of the device of a viewer (a hash of the code of the pair), or null. */
    private val keyOf: (WfssViewer) -> String?,
    private val kick: (Long) -> Unit,
    /** Where the screen of a device goes the first time (the map before Start), relative to the main screen; null: [side]. */
    private val defaultPlace: () -> Pair<Int, Int>? = { null },
    /** The question of keeping the screens of this PC off. */
    private val confirmer: ScreenConfirmer = { _, _, back -> back(); {} },
    /** The screens of this PC came back without being asked: the sharing ends. */
    private val onEnd: () -> Unit = {},
    /** The key of the device whose screen is the main one (with the taskbar), or "". */
    private val mainKey: () -> String = { "" }
) {
    private class Tile(val cell: Long, @Volatile var viewer: Long, val device: String?, @Volatile var name: String) {
        @Volatile var session: WaylandSession? = null
        @Volatile var screens: VirtualScreens? = null
        @Volatile var leftAt = 0L
        @Volatile var gone = false
        @Volatile var asked = false
    }

    private val lock = Any()
    private val tiles = ArrayList<Tile>()
    private val kicked = HashSet<Long>()
    private var nextCell = 1L

    // One screen is made at a time: the new output is found by comparing
    // the outputs before and after, which only works for one.
    private val maker = Executors.newSingleThreadExecutor { r -> Thread(r, "wfss-each-maker").apply { isDaemon = true } }

    // The map is read with a program (kscreen-doctor): never on the thread
    // that calls in (the interface), and one reading for a burst of changes.
    private val mapper = Executors.newSingleThreadExecutor { r -> Thread(r, "wfss-each-map").apply { isDaemon = true } }
    private val mapWanted = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var closed = false

    @Volatile
    private var moved = false

    /** The screens of this PC before the first virtual screen: their places come back at the end. */
    private val original: List<DisplayOutput>? = layout.outputs()

    /** each-only: the physical screens off while a device watches its screen. */
    private val screensOff = ScreensOff(
        layout,
        group = { names() },
        watched = { synchronized(lock) { tiles.any { !it.gone && it.leftAt == 0L && it.screens != null } } },
        onEvent = onEvent,
        confirmer = confirmer,
        onEnd = onEnd,
        onBack = { runCatching { maker.execute { placeAll() } } }
    )

    /** The physical screens off (each-only) or on (each), without a new sharing. */
    fun setOff(on: Boolean) = screensOff.want(on)

    /** The screens of every device placed again, one at a time: after the screens of this PC came back. */
    private fun placeAll() {
        val all = synchronized(lock) { tiles.filter { !it.gone } }
        for (t in all) {
            if (closed) return
            val rel = t.device?.let(placeOf) ?: defaultPlace()
            t.screens?.replace(side, rel)
        }
        // The screens of this PC came back with their own main screen: the one chosen again.
        all.firstOrNull { it.screens?.wantMain == true && !it.gone }?.screens?.becomeMain()
        publish()
    }

    /** A screen of this PC, [name], becomes the main one again. */
    fun physicalMain(name: String) {
        if (closed) return
        runCatching {
            mapper.execute {
                if (closed) return@execute
                if (!layout.setMain(name)) onEvent("main screen: not changed: ${layout.lastError.ifEmpty { "the change was refused" }}")
                publish()
            }
        }
    }

    /**
     * The screen [screen] becomes the main one, with the taskbar; null: one
     * of this PC did. Returns the key of its device, to be remembered, or ""
     * (a screen of this PC, or a device without a key).
     */
    fun setMain(screen: String?): String {
        val all = synchronized(lock) { tiles.filter { !it.gone } }
        var key = ""
        for (t in all) {
            val s = t.screens ?: continue
            if (screen != null && s.name == screen) {
                s.becomeMain()
                key = t.device.orEmpty()
            } else {
                s.leaveMain()
            }
        }
        return key
    }

    init {
        Thread({ watch() }, "wfss-each-watch").apply { isDaemon = true }.start()
    }

    // ------------------------------------------------------------ viewers

    /** Who is watching: a screen for every admitted paired device. */
    fun onViewers(viewers: List<WfssViewer>) {
        if (closed) return
        val admitted = viewers.filter { it.admitted }
        val now = System.currentTimeMillis()
        val toMake = ArrayList<Tile>()
        synchronized(lock) {
            for (v in admitted) {
                if (v.guest) {
                    if (kicked.add(v.id)) {
                        kick(v.id)
                        onEvent("one each: ${v.name.ifEmpty { "a guest" }} removed: a guest would see the screens of the other devices")
                    }
                    continue
                }
                if (tiles.any { it.viewer == v.id && !it.gone }) continue
                val key = keyOf(v)
                // The same device, back within the grace: its screen, and its windows, are kept.
                val kept = key?.let { k -> tiles.firstOrNull { it.device == k && it.leftAt != 0L && !it.gone } }
                if (kept != null) {
                    kept.viewer = v.id
                    kept.leftAt = 0L
                    kept.name = v.name
                    if (!mosaic.moveToEnd(kept.cell)) onEvent("one each: the row is full, ${v.name} finds its screen where it was (cell ${mosaic.indexOf(kept.cell) + 1})")
                    onEvent("one each: ${v.name} is back on its screen")
                    continue
                }
                val cell = nextCell++
                val at = mosaic.add(cell)
                if (at < 0) {
                    onEvent("one each: no free screen for ${v.name} (at most ${MosaicLayout.MAX_CELLS}): it sees the others only")
                    continue
                }
                val t = Tile(cell, v.id, key, v.name)
                tiles += t
                toMake += t
                onEvent("one each: making a screen for ${v.name} (cell ${at + 1})")
            }
            for (t in tiles) {
                if (t.leftAt == 0L && !t.gone && admitted.none { it.id == t.viewer }) t.leftAt = now
            }
        }
        for (t in toMake) maker.execute { make(t) }
        publish()
    }

    private fun make(t: Tile) {
        if (closed || t.gone || !running()) return
        val before = layout.outputs() ?: run {
            onEvent("one each: the screens of this PC cannot be read (${layout.label}): no screen for ${t.name}")
            drop(t, "not made")
            return
        }
        val session = WaylandSession.openVirtual(onEvent) { running() && !closed && !t.gone } ?: run {
            onEvent("one each: the desktop made no screen for ${t.name}")
            drop(t, "not made")
            return
        }
        t.session = session
        // Gone while the desktop was asked (Stop, or the device left): the
        // session is closed here, since drop() may have run before it existed.
        if (closed || t.gone) {
            runCatching { session.close() }
            return
        }
        val capture = try {
            session.capture(fps)
        } catch (e: Exception) {
            onEvent("one each: the screen of ${t.name} sends no picture (${e.message ?: e.javaClass.simpleName})")
            null
        }
        if (capture == null || !mosaic.attach(t.cell, capture)) {
            runCatching { capture?.close() }
            drop(t, "no picture")
            runCatching { session.close() }
            return
        }
        if (closed || t.gone) {
            mosaic.remove(t.cell)
            runCatching { session.close() }
            return
        }
        val size = session.pointerSpace()
        val rel = t.device?.let(placeOf) ?: defaultPlace()
        val screens = VirtualScreens.attach(
            layout, before, side, rel, size?.first?.toInt() ?: 0, size?.second?.toInt() ?: 0,
            alive = { running() && !closed && !t.gone && session.alive },
            onEvent = onEvent,
            onMap = { _, _ -> placed(t) },
            confirmer = { _, _, back -> back(); {} },
            onEnd = {},
            group = { names() },
            main = t.device != null && t.device == mainKey()
        )
        t.screens = screens
        moved = true
        if (closed || t.gone) {
            screens?.let { runCatching { it.close() } }
            runCatching { session.close() }
            return
        }
        if (screens == null) {
            onEvent("one each: the screen of ${t.name} is shown, but it could not be told apart among the screens: it stays where the desktop put it")
            publish()
        }
    }

    /** A screen of the group was placed: the map, and the first time for a device, the question. */
    private fun placed(t: Tile) {
        publish()
        if (t.asked || closed || t.gone) return
        t.asked = true
        val screen = t.screens?.name ?: return
        val a = ask ?: return
        if (t.device != null && placeOf(t.device) != null) return
        val now = layout.outputs() ?: return
        a(
            ScreenAsk(
                device = t.name.ifEmpty { "This device" },
                screen = screen,
                outputs = mapOf(now),
                labels = labels(),
                place = { x, y -> move(screen, x, y, mapOf(layout.outputs() ?: now)) },
                keep = { keepWhereItIs(t) }
            )
        )
    }

    // ------------------------------------------------------------ places

    /** Dropped on the map: placed there, and kept for that device. */
    fun move(screen: String, x: Int, y: Int, outputs: List<DisplayOutput>) {
        val t = synchronized(lock) { tiles.firstOrNull { it.screens?.name == screen && !it.gone } } ?: return
        val vs = t.screens ?: return
        vs.moveTo(x, y)
        moved = true
        val main = mainOf(outputs.filter { it.name !in names() }) ?: return
        t.device?.let { remember(it, (x - main.x) to (y - main.y)) }
    }

    private fun keepWhereItIs(t: Tile) {
        val key = t.device ?: return
        val name = t.screens?.name ?: return
        val now = layout.outputs() ?: return
        val me = now.firstOrNull { it.name == name } ?: return
        val main = mainOf(now.filter { it.name !in names() }) ?: return
        remember(key, (me.x - main.x) to (me.y - main.y))
    }

    private fun names(): Set<String> = synchronized(lock) { tiles.filter { !it.gone }.mapNotNull { it.screens?.name }.toSet() }

    private fun labels(): Map<String, String> = synchronized(lock) {
        tiles.filter { !it.gone }.mapNotNull { t -> t.screens?.name?.let { it to t.name.ifEmpty { "WFSS" } } }.toMap()
    }

    /** The outputs for the map: the screens on, and the virtual screens of the group. */
    private fun mapOf(now: List<DisplayOutput>): List<DisplayOutput> {
        val group = names()
        return now.filter { (it.enabled || it.name in group) && it.width > 0 && it.height > 0 }.map { if (it.name in group) it.copy(enabled = true) else it }
    }

    private fun publish() {
        if (closed || !mapWanted.compareAndSet(false, true)) return
        runCatching {
            mapper.execute {
                mapWanted.set(false)
                if (closed) return@execute
                val now = layout.outputs() ?: return@execute
                runCatching { onMap(mapOf(now), labels()) }
            }
        }
    }

    // ------------------------------------------------------------ the end

    private fun watch() {
        while (!closed) {
            try {
                Thread.sleep(WATCH_MS)
            } catch (e: InterruptedException) {
                return
            }
            if (closed) return
            screensOff.tick()
            val now = System.currentTimeMillis()
            val ending = synchronized(lock) {
                tiles.filter { t ->
                    !t.gone && ((t.leftAt != 0L && now - t.leftAt > GRACE_MS) || (t.session?.alive == false))
                }
            }
            for (t in ending) {
                drop(t, if (t.session?.alive == false) "the desktop ended it" else "nobody watched it for ${GRACE_MS / 1000} s")
            }
        }
    }

    /** One screen goes: its cell, its place, its portal session (the desktop then removes it). */
    private fun drop(t: Tile, why: String) {
        synchronized(lock) {
            if (t.gone) return
            t.gone = true
            tiles.remove(t)
        }
        mosaic.remove(t.cell)
        t.screens?.let { runCatching { it.close() } }
        t.session?.let { runCatching { it.close() } }
        onEvent("one each: the screen of ${t.name.ifEmpty { "a device" }} is gone ($why)")
        publish()
    }

    /** Every screen goes, and the screens of this PC go back to their places. */
    fun close() {
        if (closed) return
        // The screens of this PC first, while the screens of the devices still exist.
        screensOff.close()
        val all = synchronized(lock) { tiles.toList() }
        for (t in all) drop(t, "sharing stopped")
        closed = true
        maker.shutdownNow()
        mapper.shutdownNow()
        runCatching { maker.awaitTermination(2, TimeUnit.SECONDS) }
        val before = original
        if (moved && before != null && before.any { it.enabled }) {
            // The desktop may still be removing the virtual screens.
            try {
                Thread.sleep(300)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (!layout.apply(before)) onEvent("one each: the screens of this PC could not be put back where they were: ${layout.lastError.ifEmpty { "the change was refused" }}")
        }
        runCatching { onMap(emptyList(), emptyMap()) }
    }

    private companion object {
        const val GRACE_MS = 15_000L
        const val WATCH_MS = 1_000L
    }
}
