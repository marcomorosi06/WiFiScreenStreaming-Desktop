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
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * Module: ui/blob
 *
 * The expressive shapes of the window: rounded stars ("cookies") that say
 * what is going on by their outline and colour, morph from one to the next
 * with a little overshoot when the state changes, and turn slowly while
 * something is being waited for. Device avatars are the same shapes, fixed
 * per device name, so a device keeps its look from one list to the next.
 *
 * Drawn on the canvas from a plain formula: no shape library is needed.
 */

/** A rounded star: [lobes] bumps of relative [depth] around a circle. 0 lobes is a circle. */
data class Blob(val lobes: Int, val depth: Float) {
    companion object {
        val CIRCLE = Blob(0, 0f)
        /** Waiting for something: a many-sided cookie, turning. */
        val WAITING = Blob(9, 0.07f)
        /** Something is live: a four-leaf clover. */
        val LIVE = Blob(4, 0.13f)
        /** Something needs attention: a tight, spiky outline. */
        val ALERT = Blob(12, 0.06f)
        /** Looking around on the network. */
        val LOOKING = Blob(6, 0.09f)
    }
}

/** The radius of [blob] at [angle], 1 at the tip of a bump. */
private fun radius(blob: Blob, angle: Double): Double =
    if (blob.lobes == 0 || blob.depth == 0f) 1.0
    else 1.0 - blob.depth + blob.depth * cos(blob.lobes * angle)

/**
 * The outline between [from] and [to] at [mix] (0 is [from], 1 is [to]; a
 * spring may carry it a little past either end), turned by [turnDegrees].
 */
private fun outline(from: Blob, to: Blob, mix: Float, size: Size, turnDegrees: Float): Path {
    val path = Path()
    val cx = size.width / 2f
    val cy = size.height / 2f
    val r = min(cx, cy)
    val turn = turnDegrees * PI / 180.0
    val steps = 160
    for (i in 0 until steps) {
        val a = 2.0 * PI * i / steps
        val k = (radius(from, a) + (radius(to, a) - radius(from, a)) * mix).coerceIn(0.3, 1.08)
        val x = cx + (r * k * cos(a + turn)).toFloat()
        val y = cy + (r * k * sin(a + turn)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

/**
 * A shape that morphs to [blob] whenever it changes, in [color], turning
 * slowly while [spin] is on. The content (an icon, a letter) stays upright
 * in the middle.
 */
@Composable
fun MorphingBlob(
    blob: Blob,
    color: Color,
    modifier: Modifier = Modifier,
    spin: Boolean = false,
    content: @Composable BoxScope.() -> Unit = {}
) {
    var from by remember { mutableStateOf(blob) }
    var to by remember { mutableStateOf(blob) }
    val mix = remember { Animatable(1f) }
    LaunchedEffect(blob) {
        if (blob != to) {
            // Halfway or more into the last change counts as arrived there.
            if (mix.value >= 0.5f) from = to
            to = blob
            mix.snapTo(0f)
            mix.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 260f))
        }
    }
    val turn = remember { Animatable(0f) }
    LaunchedEffect(spin) {
        // When it stops, it stays where it is: no jump back.
        while (spin && isActive) {
            turn.snapTo(turn.value % 360f)
            turn.animateTo(turn.value + 360f, tween(16_000, easing = LinearEasing))
        }
    }
    val tint by animateColorAsState(color, tween(450), label = "blobColour")
    Box(
        modifier.drawBehind { drawPath(outline(from, to, mix.value, size, turn.value), tint) },
        contentAlignment = Alignment.Center,
        content = content
    )
}

/** A stable, non-negative number from a name: the same name always looks the same. */
private fun signature(name: String): Int = Math.floorMod(name.fold(17) { acc, c -> acc * 31 + c.code }, 1_000_003)

private val AVATAR_SHAPES = listOf(Blob(4, 0.12f), Blob(5, 0.11f), Blob(6, 0.09f), Blob(8, 0.07f), Blob(9, 0.06f), Blob(12, 0.05f))

/**
 * A device: its initial in a shape picked from its name, in one of the
 * containers of the theme. [live] makes it turn, in the primary colour.
 */
@Composable
fun Avatar(name: String, modifier: Modifier = Modifier, size: Dp = 40.dp, live: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val sign = remember(name) { signature(name) }
    val (back, front) = when {
        live -> scheme.primary to scheme.onPrimary
        sign % 3 == 0 -> scheme.primaryContainer to scheme.onPrimaryContainer
        sign % 3 == 1 -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    MorphingBlob(
        blob = if (live) Blob.LIVE else AVATAR_SHAPES[sign % AVATAR_SHAPES.size],
        color = back,
        spin = live,
        modifier = modifier.size(size)
    ) {
        Text(
            name.trim().take(1).uppercase().ifEmpty { "?" },
            style = if (size >= 48.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = front
        )
    }
}
