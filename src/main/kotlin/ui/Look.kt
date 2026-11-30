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
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Module: ui/look
 *
 * Pieces of the desktop window: the live dot, the colours of the buttons
 * that end or erase something, and the colour picker of WiFi Audio Streaming (hue and lightness, a hex field, a colour
 * taken from an image, and back to the default). The scheme itself comes
 * from MaterialYou.scheme (ui/theme), the same generator WFAS uses.
 *
 * The image a colour is taken from is read once, reduced to its average
 * colour, and forgotten: only that colour is saved, as the accent.
 */

/** A dot that beats while something is live. */
@Composable
fun PulseDot(color: Color, modifier: Modifier = Modifier, size: Dp = 9.dp) {
    val beat = rememberInfiniteTransition(label = "dot")
    val scale by beat.animateFloat(1f, 1.4f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "dotScale")
    Box(modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape).background(color))
}

// ----------------------------------------------------------------------
// The colour picker of WiFi Audio Streaming
// ----------------------------------------------------------------------

private fun hslToColor(h: Float, s: Float, l: Float): Color {
    val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
    val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r, g, b) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color((r + m).coerceIn(0f, 1f), (g + m).coerceIn(0f, 1f), (b + m).coerceIn(0f, 1f))
}

/** Hue in degrees and lightness, from a colour. */
private fun hueAndLightness(color: Color): Pair<Float, Float> {
    val r = color.red
    val g = color.green
    val b = color.blue
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2f
    if (max == min) return 0f to l
    val d = max - min
    var h = when (max) {
        r -> (g - b) / d + (if (g < b) 6f else 0f)
        g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
    } * 60f
    if (h < 0f) h += 360f
    return h to l
}

/** The accent as stored: opaque ARGB. */
private fun stored(color: Color): Long = color.toArgb().toLong() and 0xFFFFFFFFL

/**
 * The accent: quick swatches, a hue strip and a lightness slider, a hex
 * field, a colour taken from an image, and Default. 0 means the default
 * accent (teal, DEFAULT_ACCENT); anything else seeds MaterialYou.scheme as it is.
 */
@Composable
fun AccentPicker(accent: Long, onAccent: (Long) -> Unit) {
    var hue by remember { mutableFloatStateOf(0f) }
    var lightness by remember { mutableFloatStateOf(0.5f) }
    var hex by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(accent) {
        // The default is shown where it sits on the strip, but the field stays empty:
        // typing or dragging is what turns it into a chosen colour.
        val (h, l) = hueAndLightness(Color(if (accent != 0L) accent else DEFAULT_ACCENT))
        hue = h
        lightness = l
        hex = if (accent != 0L) "%06X".format(accent and 0xFFFFFF) else ""
    }
    fun pick(h: Float, l: Float) {
        hue = h
        lightness = l
        val color = hslToColor(h, 1f, l)
        hex = "%06X".format(color.toArgb() and 0xFFFFFF)
        onAccent(stored(color))
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((label, value) in ACCENT_SWATCHES) {
                val chosen = accent == value
                val swatch = Color(if (value == 0L) DEFAULT_ACCENT else value)
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(swatch)
                        .border(if (chosen) 3.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .clickable { onAccent(value) }
                )
                TooltipLabel(label)
            }
        }

        // The hue strip: drag or click along it.
        Box(
            Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(10.dp))
                .pointerInput(lightness) {
                    detectDragGestures { change, _ -> pick((change.position.x / size.width).coerceIn(0f, 1f) * 359.9f, lightness) }
                }
                .pointerInput(lightness) {
                    detectTapGestures { offset -> pick((offset.x / size.width).coerceIn(0f, 1f) * 359.9f, lightness) }
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val stops = (0..12).map { hslToColor((it * 30f).coerceAtMost(359.9f), 1f, lightness) }
                drawRect(brush = Brush.horizontalGradient(stops))
                run {
                    val x = hue / 360f * size.width
                    drawRoundRect(Color.Black, Offset(x - 5f, 1f), Size(10f, size.height - 2f), CornerRadius(5f, 5f), style = Stroke(4f))
                    drawRoundRect(Color.White, Offset(x - 5f, 1f), Size(10f, size.height - 2f), CornerRadius(5f, 5f), style = Stroke(2f))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Lightness", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(80.dp))
            Slider(
                value = lightness,
                onValueChange = { pick(hue, it) },
                valueRange = 0.15f..0.85f,
                modifier = Modifier.weight(1f)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = hex,
                onValueChange = { text ->
                    val clean = text.removePrefix("#").filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }.take(6).uppercase()
                    hex = clean
                    if (clean.length == 6) onAccent(0xFF000000L or clean.toLong(16))
                },
                label = { Text("Hex") },
                prefix = { Text("#") },
                singleLine = true,
                modifier = Modifier.width(150.dp)
            )
            FilledTonalButton(onClick = {
                val taken = ImageColour.pick()
                note = when {
                    taken == null -> "No image was taken."
                    else -> {
                        onAccent(taken)
                        null
                    }
                }
            }) {
                Icon(Icons.Rounded.Image, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("From an image")
            }
            OutlinedButton(onClick = { onAccent(0L) }, enabled = accent != 0L) {
                Icon(Icons.Rounded.Restore, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Default")
            }
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The name of a swatch, small, next to it. Only the default and the chosen one get a word: the rest speak by colour. */
@Composable
private fun TooltipLabel(label: String) {
    if (label == "Default") Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The average colour of an image the person picks, as WFAS does it. The
 * file is read once, never kept; only the colour is returned. Null when the
 * person cancels, the system has no file dialog, or the file is not an image.
 */
object ImageColour {
    private const val MAX_BYTES = 64L * 1024 * 1024

    fun pick(): Long? = runCatching {
        val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Take the accent from an image", java.awt.FileDialog.LOAD)
        dialog.setFilenameFilter { _, name -> name.lowercase().let { it.endsWith(".png") || it.endsWith(".jpg") || it.endsWith(".jpeg") } }
        dialog.isVisible = true
        val dir = dialog.directory ?: return@runCatching null
        val name = dialog.file ?: return@runCatching null
        val file = java.io.File(dir, name)
        if (!file.isFile || file.length() > MAX_BYTES) return@runCatching null
        val image = javax.imageio.ImageIO.read(file) ?: return@runCatching null
        val one = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = one.createGraphics()
        try {
            g.drawImage(image.getScaledInstance(1, 1, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null)
        } finally {
            g.dispose()
            image.flush()
        }
        0xFF000000L or (one.getRGB(0, 0).toLong() and 0xFFFFFF)
    }.getOrNull()
}

/**
 * The colours of a button that ends or erases something: a strong red with
 * white text, the same in light and dark (the theme's own error colour turns
 * pale in the dark theme, and its text with it).
 */
private val DANGER_RED = Color(0xFFB3261E)

@Composable
fun dangerColors(): ButtonColors = ButtonDefaults.buttonColors(containerColor = DANGER_RED, contentColor = Color.White)
