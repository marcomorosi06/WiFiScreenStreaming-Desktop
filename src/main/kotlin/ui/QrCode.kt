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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/*
 * Module: ui/qr
 *
 * The code of a pairing window as a QR code, for a phone to scan, drawn as
 * the Android app draws it: dark rounded modules on a light card (a QR code
 * must be dark on light to be read), the three eyes as soft squares. Made
 * with ZXing core (Apache-2.0), in memory; never saved.
 */

/** The modules of a QR code for [text], or null when it cannot be made. Quartile correction: the rounded modules stay readable. */
private fun qrMatrix(text: String): BitMatrix? = runCatching {
    QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.Q, EncodeHintType.MARGIN to 0)
    )
}.getOrNull()

/**
 * A QR code in a light card (it must be dark on light to be read), drawn
 * in Material shapes: rounded modules, the three finder eyes as soft
 * squares. It grows in with a spring when it first shows.
 */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier, ink: Color = Color(0xFF1A1C1E), eye: Color = ink) {
    val matrix = remember(text) { qrMatrix(text) }
    if (matrix == null) {
        // Never silently: the code in words is still next to it.
        Text("QR code not available: type the code instead.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = modifier)
        return
    }
    var shown by remember(text) { mutableStateOf(false) }
    LaunchedEffect(text) { shown = true }
    val grow by animateFloatAsState(if (shown) 1f else 0.85f, spring(dampingRatio = 0.8f, stiffness = 380f), label = "qrGrow")
    val fade by animateFloatAsState(if (shown) 1f else 0f, spring(dampingRatio = 1f, stiffness = 1600f), label = "qrFade")
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color.White,
        modifier = modifier
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = grow
                scaleY = grow
                alpha = fade
            }
    ) {
        Canvas(Modifier.fillMaxSize().padding(18.dp)) {
            val n = matrix.width
            val cell = size.minDimension / n
            fun inEye(x: Int, y: Int) = (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)
            for (y in 0 until n) {
                for (x in 0 until n) {
                    if (!matrix.get(x, y) || inEye(x, y)) continue
                    drawRoundRect(ink, Offset(x * cell + cell * 0.06f, y * cell + cell * 0.06f), Size(cell * 0.88f, cell * 0.88f), CornerRadius(cell * 0.32f, cell * 0.32f))
                }
            }
            // The three eyes: a ring and a dot, both soft squares.
            for ((ex, ey) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) {
                val o = Offset(ex * cell, ey * cell)
                drawRoundRect(eye, o + Offset(cell * 0.5f, cell * 0.5f), Size(cell * 6f, cell * 6f), CornerRadius(cell * 1.8f, cell * 1.8f), style = Stroke(cell))
                drawRoundRect(eye, o + Offset(cell * 2f, cell * 2f), Size(cell * 3f, cell * 3f), CornerRadius(cell * 1f, cell * 1f))
            }
        }
    }
}

