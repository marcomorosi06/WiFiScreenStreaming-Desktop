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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Module: ui/screen-map
 *
 * The screens of this PC and the virtual one, as in the display settings:
 * the virtual screen is dragged and, when dropped, snaps to the nearest
 * side of a screen of this PC, touching it and covering none. The place
 * is then set while sharing (platform/VirtualScreens checks it again).
 */

@Composable
fun ScreenMap(outputs: List<DisplayOutput>, virtualId: String, onDrop: (Int, Int) -> Unit) {
    val virtual = outputs.firstOrNull { it.name == virtualId } ?: return
    val physical = outputs.filter { it.name != virtualId && it.width > 0 && it.height > 0 }
    if (physical.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    // The dragged place, in desktop pixels; null when not dragging.
    var drag by remember(outputs) { mutableStateOf<Offset?>(null) }
    // As in the display settings: the new place waits for Apply.
    var pending by remember(outputs) { mutableStateOf<Pair<Int, Int>?>(null) }
    // The frame is fixed while dragging: room for the virtual screen on every side.
    val left = physical.minOf { it.x } - virtual.width
    val top = physical.minOf { it.y } - virtual.height
    val right = physical.maxOf { it.x + it.width } + virtual.width
    val bottom = physical.maxOf { it.y + it.height } + virtual.height
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Canvas(
        Modifier.fillMaxWidth().height(220.dp).pointerInput(outputs) {
            val scale = min(size.width / (right - left).toFloat(), size.height / (bottom - top).toFloat())
            fun toDesk(p: Offset) = Offset(p.x / scale + left, p.y / scale + top)
            var grab = Offset.Zero
            detectDragGestures(
                onDragStart = { at ->
                    val d = toDesk(at)
                    val (sx, sy) = pending ?: (virtual.x to virtual.y)
                    if (d.x >= sx && d.x < sx + virtual.width && d.y >= sy && d.y < sy + virtual.height) {
                        grab = Offset(d.x - sx, d.y - sy)
                        drag = Offset(sx.toFloat(), sy.toFloat())
                    }
                },
                onDrag = { change, _ ->
                    if (drag != null) {
                        change.consume()
                        val d = toDesk(change.position)
                        drag = Offset(d.x - grab.x, d.y - grab.y)
                    }
                },
                onDragEnd = {
                    drag?.let { at -> snap(physical, virtual.width, virtual.height, at.x.toInt(), at.y.toInt())?.let { pending = it } }
                    drag = null
                },
                onDragCancel = { drag = null }
            )
        }
    ) {
        val scale = min(size.width / (right - left).toFloat(), size.height / (bottom - top).toFloat())
        fun box(x: Float, y: Float, w: Int, h: Int, fill: androidx.compose.ui.graphics.Color, number: String, name: String, ink: androidx.compose.ui.graphics.Color) {
            val o = Offset((x - left) * scale + 2, (y - top) * scale + 2)
            val s = Size(max(w * scale - 4, 4f), max(h * scale - 4, 4f))
            drawRoundRect(fill, o, s, CornerRadius(6f, 6f))
            drawRoundRect(ink, o, s, CornerRadius(6f, 6f), style = Stroke(1.5f))
            // The big number in the middle, the name small under it.
            val big = measurer.measure(number, TextStyle(color = ink, fontSize = 30.sp), maxLines = 1)
            val small = measurer.measure(name, TextStyle(color = ink, fontSize = 10.sp), maxLines = 1)
            if (big.size.width < s.width && big.size.height < s.height) {
                drawText(big, topLeft = Offset(o.x + (s.width - big.size.width) / 2, o.y + (s.height - big.size.height) / 2))
                if (small.size.width < s.width && big.size.height + 2 * small.size.height < s.height) {
                    drawText(small, topLeft = Offset(o.x + (s.width - small.size.width) / 2, o.y + s.height - small.size.height - 4))
                }
            }
        }
        physical.forEachIndexed { i, p -> box(p.x.toFloat(), p.y.toFloat(), p.width, p.height, scheme.surfaceContainerHighest, "${i + 1}", p.name, scheme.onSurface) }
        val at = drag ?: pending?.let { Offset(it.first.toFloat(), it.second.toFloat()) } ?: Offset(virtual.x.toFloat(), virtual.y.toFloat())
        box(at.x, at.y, virtual.width, virtual.height, scheme.primary, "${physical.size + 1}", "WFSS", scheme.onPrimary)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { pending?.let { (x, y) -> onDrop(x, y) }; pending = null }, enabled = pending != null) { Text("Apply") }
        OutlinedButton(onClick = { pending = null }, enabled = pending != null) { Text("Cancel") }
    }
    }
}

/** The nearest place that touches a screen of this PC on one side and covers none, or null. */
internal fun snap(physical: List<DisplayOutput>, w: Int, h: Int, x: Int, y: Int): Pair<Int, Int>? {
    fun free(cx: Int, cy: Int) = physical.none { cx < it.x + it.width && it.x < cx + w && cy < it.y + it.height && it.y < cy + h }
    var best: Pair<Int, Int>? = null
    var bestDistance = Long.MAX_VALUE
    for (p in physical) {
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
    } else when (side) {
        "left" -> main.x - w to main.y
        "above" -> main.x to main.y - h
        "below" -> main.x to main.y + main.height
        else -> main.x + main.width to main.y
    }
    return DisplayOutput(-1, PREVIEW_NAME, true, x, y, w, h, 0)
}
