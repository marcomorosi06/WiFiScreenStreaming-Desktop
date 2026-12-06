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

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min

/*
 * Module: ui/screen-map
 *
 * The screens of this PC and the new ones, as in the display settings of
 * a desktop. Every box says what it is: the screens of this PC by their
 * connector ("HDMI 1", "Built-in screen"), size and "Main"; a new screen
 * by the device it is for, in a colour of its own, the same in the legend
 * under the map. A new screen is dragged and, while dragged, shows where it
 * will snap (next to another screen, covering none); dropped, it moves at
 * once (onMove), and stays drawn where it was dropped until the desktop
 * says it is there. The arrows put the chosen screen on a side of the main
 * screen; Undo puts it back. The rules are in ui/ScreenPlacing.
 *
 * Updates of the desktop never break a drag: the gestures read the newest
 * screens through state, and the frame of the map stays still while a
 * screen is dragged, then glides to fit everything.
 */

/** The colours of the new screens, one per device, readable in light and dark themes. */
private val DEVICE_TONES = listOf(Color(0xFF4FD8C4), Color(0xFFB9A2FF), Color(0xFFFFC266), Color(0xFFFF8FA8))
private val DEVICE_INK = Color(0xFF13201F)

private class Frame(val scale: Float, val offX: Float, val offY: Float) {
    fun toDesk(p: Offset) = Offset((p.x - offX) / scale, (p.y - offY) / scale)
    fun at(x: Float, y: Float) = Offset(x * scale + offX, y * scale + offY)
}

private class Drag(val name: String, val grabX: Float, val grabY: Float, val frame: Frame) {
    var x by mutableStateOf(0f)
    var y by mutableStateOf(0f)
    var ghost by mutableStateOf<Pair<Int, Int>?>(null)
}

private class Undo(val name: String, val x: Int, val y: Int)

/**
 * [outputs]: the screens; [movable]: the names of the new screens that can
 * be moved; [labels]: what each new screen is called (the device, or
 * "Viewers"); [focus]: the one chosen at first. [onMove] gets a checked
 * place, in the coordinates of [outputs].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScreenMap(
    outputs: List<DisplayOutput>,
    movable: List<String>,
    labels: Map<String, String> = emptyMap(),
    focus: String? = null,
    /** The main screen to show before the desktop says it (the choice made before Start); null: what the desktop says. */
    main: String? = null,
    /** A screen chosen as the main one (panel and taskbar); null: no choice offered. */
    onMain: ((String) -> Unit)? = null,
    onMove: (String, Int, Int) -> Unit
) {
    val shown = outputs.filter { it.width > 0 && it.height > 0 }
    val fixed = shown.filter { it.name !in movable }
    val moving = shown.filter { it.name in movable }
    if (fixed.isEmpty() || moving.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val measurer = rememberTextMeasurer()

    val dropped = remember { mutableStateMapOf<String, Dropped>() }
    var drag by remember { mutableStateOf<Drag?>(null) }
    var hover by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var undo by remember { mutableStateOf<Undo?>(null) }
    val selected = chosen?.takeIf { it in movable } ?: focus?.takeIf { it in movable } ?: moving.first().name

    // A dropped screen is drawn where it was dropped until the desktop agrees,
    // or until a newer reading that disagrees comes HOLD_MS after the drop.
    LaunchedEffect(shown) {
        val now = System.currentTimeMillis()
        for ((name, d) in dropped.toMap()) {
            if (shown.none { it.name == name } || agrees(d, shown, name) || now - d.at > HOLD_MS) dropped.remove(name)
        }
    }
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(UNDO_MS)
            undo = null
        }
    }

    fun placed(o: DisplayOutput) = drawnPlace(o, dropped[o.name], shown)
    // The screens of other devices that are not moved here are still called by their device.
    fun titleOf(o: DisplayOutput) = labels[o.name] ?: if (o.name in movable) "New screen" else outputTitle(o.name)
    fun mine(o: DisplayOutput) = o.name !in labels
    val tone = moving.mapIndexed { i, o -> o.name to DEVICE_TONES[i % DEVICE_TONES.size] }.toMap()
    // The main screen: the one just chosen until the desktop agrees (at most HOLD_MS), else the desktop's.
    var asked by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val told = main?.takeIf { m -> shown.any { it.name == m } } ?: mainOf(shown)?.name
    val mainName = asked?.takeIf { (n, at) -> n != told && System.currentTimeMillis() - at < HOLD_MS }?.first ?: told
    LaunchedEffect(asked) {
        if (asked != null) {
            delay(HOLD_MS)
            asked = null
        }
    }

    fun move(name: String, x: Int, y: Int) {
        val o = shown.firstOrNull { it.name == name } ?: return
        val (ox, oy) = placed(o)
        if (ox == x && oy == y) return
        val anchor = fixed.first()
        dropped[name] = Dropped(x, y, anchor.name, anchor.x, anchor.y, System.currentTimeMillis())
        undo = Undo(name, ox, oy)
        onMove(name, x, y)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // The chosen screen, the arrows, Undo.
        val sel = moving.firstOrNull { it.name == selected }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(12.dp).clip(RoundedCornerShape(4.dp)).background(tone[selected] ?: scheme.primary))
            Spacer(Modifier.width(2.dp))
            Text(
                sel?.let { titleOf(it) } ?: "",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val u = undo
            if (u != null) {
                TextButton(onClick = {
                    undo = null
                    dropped.remove(u.name)
                    onMove(u.name, u.x, u.y)
                }) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Undo")
                }
            }
            for ((side, icon, what) in listOf(
                Triple("left", Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Left of the main screen"),
                Triple("above", Icons.Rounded.KeyboardArrowUp, "Above the main screen"),
                Triple("below", Icons.Rounded.KeyboardArrowDown, "Below the main screen"),
                Triple("right", Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Right of the main screen")
            )) {
                FilledTonalIconButton(
                    onClick = {
                        val s = sel ?: return@FilledTonalIconButton
                        val others = shown.filter { it.name != s.name }.map { o -> placed(o).let { (x, y) -> o.copy(x = x, y = y) } }
                        sideSpot(fixed, others, s, side)?.let { (x, y) -> move(s.name, x, y) }
                    },
                    modifier = Modifier.size(34.dp)
                ) { Icon(icon, contentDescription = what, modifier = Modifier.size(20.dp)) }
            }
        }

        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(250.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(scheme.surfaceContainerLow)
                .border(1.dp, scheme.outlineVariant, RoundedCornerShape(20.dp))
        ) {
            val wPx = constraints.maxWidth.toFloat()
            val hPx = constraints.maxHeight.toFloat()
            val padPx = 18f
            // The frame: everything, and room for a new screen on every side.
            val spots = shown.map { o -> placed(o) }
            val roomW = moving.maxOf { it.width }
            val roomH = moving.maxOf { it.height }
            val minX = shown.indices.minOf { spots[it].first } - roomW
            val minY = shown.indices.minOf { spots[it].second } - roomH
            val maxX = shown.indices.maxOf { spots[it].first + shown[it].width } + roomW
            val maxY = shown.indices.maxOf { spots[it].second + shown[it].height } + roomH
            val fitScale = min((wPx - 2 * padPx) / (maxX - minX).coerceAtLeast(1), (hPx - 2 * padPx) / (maxY - minY).coerceAtLeast(1))
            val fitX = (wPx - (maxX - minX) * fitScale) / 2f - minX * fitScale
            val fitY = (hPx - (maxY - minY) * fitScale) / 2f - minY * fitScale
            // Still while dragging, gliding otherwise.
            val still = drag?.frame
            val glide = spring<Float>(stiffness = Spring.StiffnessMediumLow)
            val scale by animateFloatAsState(still?.scale ?: fitScale, glide, label = "mapScale")
            val offX by animateFloatAsState(still?.offX ?: fitX, glide, label = "mapX")
            val offY by animateFloatAsState(still?.offY ?: fitY, glide, label = "mapY")
            val frame = Frame(scale, offX, offY)

            // What the gestures read: always the newest, whatever the desktop said meanwhile.
            val frameNow by rememberUpdatedState(frame)
            val shownNow by rememberUpdatedState(shown)
            val movingNow by rememberUpdatedState(moving)
            val selectedNow by rememberUpdatedState(selected)
            val placedNow by rememberUpdatedState({ o: DisplayOutput -> placed(o) })
            val moveNow by rememberUpdatedState({ n: String, x: Int, y: Int -> move(n, x, y) })

            fun hit(p: Offset): String? {
                val d = frameNow.toDesk(p)
                // The chosen one is drawn on top: it is found first.
                return movingNow.sortedBy { if (it.name == selectedNow) 0 else 1 }.firstOrNull { o ->
                    val (x, y) = placedNow(o)
                    d.x >= x && d.x < x + o.width && d.y >= y && d.y < y + o.height
                }?.name
            }

            Canvas(
                Modifier
                    .matchParentSize()
                    .pointerHoverIcon(if (hover != null || drag != null) PointerIcon.Hand else PointerIcon.Default)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent()
                                when (e.type) {
                                    PointerEventType.Move, PointerEventType.Enter -> hover = e.changes.firstOrNull()?.let { hit(it.position) }
                                    PointerEventType.Exit -> hover = null
                                    else -> Unit
                                }
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { at -> hit(at)?.let { chosen = it } }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { at ->
                                val name = hit(at) ?: return@detectDragGestures
                                val o = movingNow.firstOrNull { it.name == name } ?: return@detectDragGestures
                                val f = frameNow
                                val d = f.toDesk(at)
                                val (x, y) = placedNow(o)
                                chosen = name
                                drag = Drag(name, d.x - x, d.y - y, f).also {
                                    it.x = x.toFloat()
                                    it.y = y.toFloat()
                                }
                            },
                            onDrag = { change, _ ->
                                val g = drag ?: return@detectDragGestures
                                change.consume()
                                val d = g.frame.toDesk(change.position)
                                g.x = d.x - g.grabX
                                g.y = d.y - g.grabY
                                val o = shownNow.firstOrNull { it.name == g.name } ?: return@detectDragGestures
                                val others = shownNow.filter { it.name != g.name }.map { s -> placedNow(s).let { (x, y) -> s.copy(x = x, y = y) } }
                                g.ghost = snap(others, o.width, o.height, g.x.toInt(), g.y.toInt())
                            },
                            onDragEnd = {
                                val g = drag
                                drag = null
                                g?.ghost?.let { (x, y) -> moveNow(g.name, x, y) }
                            },
                            onDragCancel = { drag = null }
                        )
                    }
            ) {
                dots(frame, scheme.outlineVariant.copy(alpha = 0.45f))
                for (o in fixed) {
                    val (x, y) = placed(o)
                    screenBox(
                        measurer, frame, x.toFloat(), y.toFloat(), o.width, o.height,
                        fill = scheme.surfaceContainerHighest, ink = scheme.onSurface, line = scheme.outline, lineWidth = 1.5f,
                        title = titleOf(o), detail = if (mine(o)) "${o.width} x ${o.height}" else "screen of a device",
                        badge = if (o.name == mainName) "Main" else null, badgeFill = scheme.secondaryContainer, badgeInk = scheme.onSecondaryContainer
                    )
                }
                val g = drag
                // The new screens, the chosen one on top; the dragged one last.
                for (o in moving.sortedBy { if (it.name == selected) 1 else 0 }) {
                    if (o.name == g?.name) continue
                    val (x, y) = placed(o)
                    val c = tone[o.name] ?: scheme.primary
                    val pending = dropped.containsKey(o.name)
                    screenBox(
                        measurer, frame, x.toFloat(), y.toFloat(), o.width, o.height,
                        fill = if (o.name == hover || o.name == selected) c else c.copy(alpha = if (dark) 0.78f else 0.85f),
                        ink = DEVICE_INK, line = if (o.name == selected) scheme.onSurface else c, lineWidth = if (o.name == selected) 3f else 1.5f,
                        title = titleOf(o), detail = if (pending) "moving..." else "new screen",
                        badge = if (o.name == mainName) "Main" else null, badgeFill = scheme.surface, badgeInk = scheme.onSurface
                    )
                }
                if (g != null) {
                    val o = shown.firstOrNull { it.name == g.name }
                    if (o != null) {
                        val c = tone[o.name] ?: scheme.primary
                        val box = Size(o.width * frame.scale, o.height * frame.scale)
                        // Where it will land.
                        g.ghost?.let { (gx, gy) ->
                            drawRoundRect(
                                c, frame.at(gx.toFloat(), gy.toFloat()), box, CornerRadius(10f, 10f),
                                style = Stroke(2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f)))
                            )
                        }
                        drawRoundRect(Color.Black.copy(alpha = 0.22f), frame.at(g.x, g.y) + Offset(4f, 6f), box, CornerRadius(10f, 10f))
                        screenBox(
                            measurer, frame, g.x, g.y, o.width, o.height,
                            fill = c, ink = DEVICE_INK, line = scheme.onSurface, lineWidth = 3f,
                            title = titleOf(o), detail = if (g.ghost == null) "no place here" else "drop to move",
                            badge = null, badgeFill = c, badgeInk = DEVICE_INK
                        )
                    }
                }
            }
        }

        // The legend: who is who. A new screen is chosen from here too.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (o in fixed) {
                LegendChip(
                    swatch = scheme.surfaceContainerHighest, line = scheme.outline,
                    title = titleOf(o),
                    detail = (if (mine(o)) "this PC, ${o.width} x ${o.height}" else "screen of a device") + if (o.name == mainName) ", main" else "",
                    chosen = false, onClick = null
                )
            }
            for (o in moving) {
                LegendChip(
                    swatch = tone[o.name] ?: scheme.primary, line = tone[o.name] ?: scheme.primary,
                    title = titleOf(o),
                    detail = "new screen, ${o.width} x ${o.height}" + if (o.name == mainName) ", main" else "",
                    chosen = o.name == selected, onClick = { chosen = o.name }
                )
            }
        }

        // Which screen has the panel and the taskbar.
        if (onMain != null) {
            val choices = shown.filter { it.enabled && (mine(it) || it.name in movable) }
            if (choices.size > 1) {
                Text("Main screen, with the taskbar", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (o in choices) {
                        FilterChip(
                            selected = o.name == mainName,
                            onClick = {
                                if (o.name != mainName) {
                                    asked = o.name to System.currentTimeMillis()
                                    onMain(o.name)
                                }
                            },
                            label = { Text(titleOf(o), maxLines = 1) },
                            leadingIcon = if (o.name == mainName) {
                                { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendChip(swatch: Color, line: Color, title: String, detail: String, chosen: Boolean, onClick: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    val content: @Composable () -> Unit = {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(RoundedCornerShape(4.dp)).background(swatch).border(1.dp, line, RoundedCornerShape(4.dp)))
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.width(6.dp))
            Text(detail, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1)
        }
    }
    val color = if (chosen) scheme.secondaryContainer else scheme.surfaceContainerHigh
    if (onClick != null) {
        Surface(onClick = onClick, shape = CircleShape, color = color, content = content)
    } else {
        Surface(shape = CircleShape, color = color, content = content)
    }
}

/** A faint grid of dots, every 24 points, that moves with the frame. */
private fun DrawScope.dots(frame: Frame, color: Color) {
    val step = 24f
    val ox = ((frame.offX % step) + step) % step
    val oy = ((frame.offY % step) + step) % step
    var y = oy
    while (y < size.height) {
        var x = ox
        while (x < size.width) {
            drawCircle(color, 1.2f, Offset(x, y))
            x += step
        }
        y += step
    }
}

/** One screen: a rounded box, its name in the middle, a detail under it, a badge in a corner; the text shrinks to fit. */
private fun DrawScope.screenBox(
    measurer: TextMeasurer,
    frame: Frame,
    x: Float,
    y: Float,
    w: Int,
    h: Int,
    fill: Color,
    ink: Color,
    line: Color,
    lineWidth: Float,
    title: String,
    detail: String,
    badge: String?,
    badgeFill: Color,
    badgeInk: Color
) {
    val o = frame.at(x, y) + Offset(2f, 2f)
    val s = Size(max(w * frame.scale - 4f, 4f), max(h * frame.scale - 4f, 4f))
    drawRoundRect(fill, o, s, CornerRadius(10f, 10f))
    drawRoundRect(line, o, s, CornerRadius(10f, 10f), style = Stroke(lineWidth))
    val room = (s.width - 14f).toInt()
    if (room < 12) return
    val bounds = Constraints(maxWidth = room)
    var big = measurer.measure(title, TextStyle(color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold), TextOverflow.Ellipsis, maxLines = 1, constraints = bounds)
    if (big.size.width >= room) big = measurer.measure(title, TextStyle(color = ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold), TextOverflow.Ellipsis, maxLines = 1, constraints = bounds)
    val small = measurer.measure(detail, TextStyle(color = ink.copy(alpha = 0.75f), fontSize = 10.sp), TextOverflow.Ellipsis, maxLines = 1, constraints = bounds)
    val both = big.size.height + small.size.height + 2
    if (both < s.height - 6f) {
        val top = o.y + (s.height - both) / 2f
        drawText(big, topLeft = Offset(o.x + (s.width - big.size.width) / 2f, top))
        drawText(small, topLeft = Offset(o.x + (s.width - small.size.width) / 2f, top + big.size.height + 2))
    } else if (big.size.height < s.height - 4f) {
        drawText(big, topLeft = Offset(o.x + (s.width - big.size.width) / 2f, o.y + (s.height - big.size.height) / 2f))
    }
    if (badge != null && s.height > 44f && s.width > 60f) {
        val b = measurer.measure(badge, TextStyle(color = badgeInk, fontSize = 9.sp, fontWeight = FontWeight.SemiBold), maxLines = 1)
        val bo = o + Offset(6f, 6f)
        drawRoundRect(badgeFill, bo, Size(b.size.width + 10f, b.size.height + 4f), CornerRadius(8f, 8f))
        drawText(b, topLeft = bo + Offset(5f, 2f))
    }
}

/** How long a dropped screen is drawn where it was dropped, against a desktop that says otherwise. */
private const val HOLD_MS = 8_000L

/** How long Undo stays. */
private const val UNDO_MS = 10_000L
