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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/*
 * Module: ui/about
 *
 * Settings > About: the version, the licence of the program, and every
 * licence text the packages carry (the folder licenses/ of the jar, as its
 * files.txt lists it), readable here. Nothing is fetched: the texts are
 * inside the program.
 */

/** The version of the program; the release workflow checks it against build.gradle.kts (appVersion). */
object AppInfo {
    const val VERSION = "1.0.0"
    const val SOURCE = "https://github.com/marcomorosi06/WiFiScreenStreaming-Desktop"
}

/** A text of the folder licenses/ inside the program, or null. */
private fun licenceText(path: String): String? =
    AppInfo::class.java.getResourceAsStream("/licenses/$path")?.use { it.readBytes().toString(Charsets.UTF_8) }

/** The files of licenses/ in the order of files.txt (README.txt and the program's own first). */
private fun licenceFiles(): List<String> {
    val all = licenceText("files.txt")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() && !it.startsWith("#") && it != "files.txt" }
        .orEmpty()
    val first = listOf("README.txt", "wifi-screen-streaming/NOTICE.txt", "wifi-screen-streaming/LICENSE.txt").filter { it in all }
    return first + (all - first.toSet())
}

@Composable
fun AboutSettings() {
    var open by remember { mutableStateOf<String?>(null) }
    AnimatedContent(open, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(90)) }, label = "licence") { shown ->
        if (shown == null) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Group("WiFi Screen Streaming") {
                    Text("Version ${AppInfo.VERSION}", style = MaterialTheme.typography.bodyLarge)
                    Hint("Copyright (c) 2025-2026 Marco Morosi. Free software under the EUPL-1.2; the packages are a combined work with FFmpeg (LGPL-3.0 or later).")
                    Hint("Source code, and the complete source of every release: ${AppInfo.SOURCE}")
                    Hint("Provided as is, without any warranty, to the extent permitted by law.")
                }
                Group("Open-source licences") {
                    Hint("Every component inside this program, with its licence. Start from README.txt: it says which text covers what.")
                    for (f in licenceFiles()) {
                        ListRow(
                            title = f.substringAfterLast('/'),
                            detail = f.substringBeforeLast('/', "").ifEmpty { null },
                            selected = false,
                            onClick = { open = f },
                            leading = { Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(20.dp)) }
                        )
                    }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { open = null }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    Text("  All licences")
                }
                Text(shown, style = MaterialTheme.typography.titleMedium)
                SelectionContainer {
                    Text(
                        licenceText(shown) ?: "This text is missing from this build.",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
