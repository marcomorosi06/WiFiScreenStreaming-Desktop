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

/*
 * Module: platform/login
 *
 * Opens the program when the person logs in, so that a computer used
 * without a screen of its own can be shared again after a restart (with
 * "Start sharing when the program opens"). The program registers itself and
 * starts nothing: the system does it at the next login.
 *  - macOS: a launch agent, ~/Library/LaunchAgents/<bundle id>.plist, that
 *    opens the installed application.
 *  - Linux: an entry of the XDG autostart folder,
 *    $XDG_CONFIG_HOME/autostart/wifi-screen-streaming.desktop.
 *  - Windows: not offered here; a shortcut in the Startup folder does it.
 * Only an installed program can be registered: started from the sources
 * (gradlew run) the command is a Java runtime, and nothing is written.
 * The file holds the path of the program and nothing else.
 */
object LoginItem {

    private const val LABEL = "com.cuscus.wifiscreenstreaming"
    private const val DESKTOP_FILE = "wifi-screen-streaming.desktop"

    private val os = System.getProperty("os.name").orEmpty().lowercase()
    private val mac = os.contains("mac")
    private val linux = os.contains("linux")

    /** The installed program that is running, or null when it is not one. */
    private val program: String? by lazy {
        val command = runCatching { ProcessHandle.current().info().command().orElse(null) }.getOrNull() ?: return@lazy null
        val name = File(command).name
        when {
            name == "java" || name == "java.exe" || name == "javaw.exe" -> null
            mac -> command.substringBefore(".app/Contents/MacOS/", "").takeIf { it.isNotEmpty() }?.let { "$it.app" }
            linux -> command
            else -> null
        }
    }

    /** Where the registration lives, or null where this program does not register itself. */
    val file: File?
        get() = when {
            mac -> File(System.getProperty("user.home"), "Library/LaunchAgents/$LABEL.plist")
            linux -> {
                val base = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.startsWith("/") } ?: (System.getProperty("user.home") + "/.config")
                File(base, "autostart/$DESKTOP_FILE")
            }
            else -> null
        }

    /** Null when it can be turned on; otherwise why not. */
    val unavailable: String?
        get() = when {
            !mac && !linux -> "On Windows, put a shortcut to the program in the Startup folder (Win+R, shell:startup)."
            program == null -> "Only the installed program can open at login (it is running from its sources)."
            else -> null
        }

    val on: Boolean get() = file?.isFile == true

    /** Registers the program, or removes the registration. False when it could not. */
    fun set(enable: Boolean): Boolean {
        val target = file ?: return false
        if (!enable) return !target.exists() || target.delete()
        val path = program ?: return false
        if (path.any { it == '\n' || it == '\r' || it == '\\' }) return false
        val text = if (mac) plist(path) else desktop(path)
        return runCatching { PrivateFile.write(target, text.toByteArray(Charsets.UTF_8)) }.isSuccess
    }

    private fun xml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun plist(app: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>Label</key>
            <string>$LABEL</string>
            <key>ProgramArguments</key>
            <array>
                <string>/usr/bin/open</string>
                <string>-a</string>
                <string>${xml(app)}</string>
            </array>
            <key>RunAtLoad</key>
            <true/>
        </dict>
        </plist>
    """.trimIndent() + "\n"

    /**
     * Exec quoted as the Desktop Entry Specification asks: inside the
     * quotes ", ` and $ take a backslash, and the backslash itself is
     * written twice because the escapes of a string value come first. A
     * path with a backslash is never registered (see set).
     */
    private fun desktop(path: String): String {
        var inner = path
        for (c in listOf("\"", "`", "$")) inner = inner.replace(c, "\\\\" + c)
        val quoted = "\"" + inner + "\""
        return """
            [Desktop Entry]
            Type=Application
            Name=WiFi Screen Streaming
            Exec=$quoted
            X-GNOME-Autostart-enabled=true
            NoDisplay=true
        """.trimIndent() + "\n"
    }
}
