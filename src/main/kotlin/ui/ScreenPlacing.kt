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

import kotlin.math.abs

/*
 * Module: ui/screen-placing
 *
 * The rules of the map of the screens, without drawing (ui/ScreenMap draws
 * them): where a dropped screen snaps, where a side puts it, what a screen
 * is called for a person, and a dropped place kept until the desktop
 * agrees. platform/VirtualScreens checks every place again before setting it.
 */

/** The nearest place that touches another screen on one side and covers none, or null. */
internal fun snap(others: List<DisplayOutput>, w: Int, h: Int, x: Int, y: Int): Pair<Int, Int>? {
    fun free(cx: Int, cy: Int) = others.none { cx < it.x + it.width && it.x < cx + w && cy < it.y + it.height && it.y < cy + h }
    var best: Pair<Int, Int>? = null
    var bestDistance = Long.MAX_VALUE
    for (p in others) {
        // Slid along the side, kept touching it by at least one pixel; edges aligned when near.
        val ys = (y.coerceIn(p.y - h + 1, p.y + p.height - 1)).let { v -> listOf(p.y, p.y + p.height - h).firstOrNull { abs(it - v) < 48 } ?: v }
        val xs = (x.coerceIn(p.x - w + 1, p.x + p.width - 1)).let { v -> listOf(p.x, p.x + p.width - w).firstOrNull { abs(it - v) < 48 } ?: v }
        for ((cx, cy) in listOf(p.x + p.width to ys, p.x - w to ys, xs to p.y + p.height, xs to p.y - h)) {
            if (!free(cx, cy)) continue
            val d = (cx - x).toLong() * (cx - x) + (cy - y).toLong() * (cy - y)
            if (d < bestDistance) {
                bestDistance = d
                best = cx to cy
            }
        }
    }
    return best
}

/**
 * The place of [screen] on [side] of the main screen among [physical],
 * past any screen already there in that direction, as VirtualScreens puts
 * it; null when there is no main screen.
 */
internal fun sideSpot(physical: List<DisplayOutput>, others: List<DisplayOutput>, screen: DisplayOutput, side: String): Pair<Int, Int>? {
    val main = mainOf(physical) ?: return null
    val w = screen.width
    val h = screen.height
    var x: Int
    var y: Int
    when (side) {
        "left" -> { x = main.x - w; y = main.y }
        "above" -> { x = main.x; y = main.y - h }
        "below" -> { x = main.x; y = main.y + main.height }
        else -> { x = main.x + main.width; y = main.y }
    }
    for (step in 0 until 8) {
        val hit = others.firstOrNull { x < it.x + it.width && it.x < x + w && y < it.y + it.height && it.y < y + h } ?: break
        when (side) {
            "left" -> x = hit.x - w
            "above" -> y = hit.y - h
            "below" -> y = hit.y + hit.height
            else -> x = hit.x + hit.width
        }
    }
    return x to y
}

/**
 * What an output of the desktop is called for a person: "HDMI 1",
 * "DisplayPort 2", "Built-in screen". Unknown names are shown as they are.
 */
fun outputTitle(name: String): String {
    // Windows: DISPLAY1 and the like, named from what the last reading said.
    WindowsLayout.title(name)?.let { return it }
    val parts = name.split('-').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return name
    val kind = parts[0].uppercase()
    val number = parts.last().takeIf { it.all(Char::isDigit) && parts.size > 1 }
    fun with(label: String) = if (number != null) "$label $number" else label
    return when {
        kind == "EDP" || kind == "LVDS" || kind == "DSI" -> "Built-in screen" + if (number != null && number != "1") " $number" else ""
        kind == "HDMI" -> with("HDMI")
        kind == "DP" -> with("DisplayPort")
        kind == "DVI" -> with("DVI")
        kind == "VGA" -> with("VGA")
        kind == "USB" -> with("USB-C")
        kind == "VIRTUAL" -> "Virtual screen"
        else -> name
    }
}

/** A screen dropped on the map: where, and where the anchor (a screen that does not move) was then. */
internal class Dropped(val x: Int, val y: Int, val anchor: String, val ax: Int, val ay: Int, val at: Long)

/**
 * Whether the desktop now shows the dropped screen where it was dropped,
 * measured from the anchor (the desktop may shift every screen at once).
 */
internal fun agrees(d: Dropped, outputs: List<DisplayOutput>, name: String): Boolean {
    val o = outputs.firstOrNull { it.name == name } ?: return false
    val a = outputs.firstOrNull { it.name == d.anchor } ?: return false
    return o.x - a.x == d.x - d.ax && o.y - a.y == d.y - d.ay
}

/** The place drawn for [o]: where it was dropped (moved with the anchor), or where the desktop says. */
internal fun drawnPlace(o: DisplayOutput, dropped: Dropped?, outputs: List<DisplayOutput>): Pair<Int, Int> {
    if (dropped == null) return o.x to o.y
    val a = outputs.firstOrNull { it.name == dropped.anchor } ?: return dropped.x to dropped.y
    return (a.x + dropped.x - dropped.ax) to (a.y + dropped.y - dropped.ay)
}

/** The name of the virtual screen drawn before Start: never the name of a real screen (it has a space). */
const val PREVIEW_NAME = "WFSS preview"

/** Where the virtual screen would go at Start, the size of the main screen: for the map only. */
fun previewVirtual(physical: List<DisplayOutput>, side: String, place: String): DisplayOutput? {
    val main = mainOf(physical) ?: return null
    val w = main.width.takeIf { it > 0 } ?: return null
    val h = main.height.takeIf { it > 0 } ?: return null
    val rel = parsePlace(place)
    val (x, y) = if (rel != null) {
        snap(physical, w, h, main.x + rel.first, main.y + rel.second) ?: (main.x + main.width to main.y)
    } else {
        sideSpot(physical, physical, DisplayOutput(-1, PREVIEW_NAME, true, 0, 0, w, h, 0), side) ?: (main.x + main.width to main.y)
    }
    return DisplayOutput(-1, PREVIEW_NAME, true, x, y, w, h, 0)
}
