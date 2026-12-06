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
import java.util.concurrent.TimeUnit

/*
 * Module: platform/gnome-layout
 *
 * The screens of GNOME (Mutter), as KdeLayout does for Plasma, with two
 * programs of the system only:
 *   - gdbus reads them: org.gnome.Mutter.DisplayConfig.GetCurrentState,
 *     whose answer (GVariant text) GVariantText reads;
 *   - gdctl (GNOME 47 and later) sets them. It is a whole configuration
 *     each time: a screen left out is turned off, so every change is made
 *     from the screens as they are now, with their mode and scale.
 * Positions and sizes are logical pixels in the logical layout mode of
 * Wayland, device pixels in the physical one, as GNOME gives them. The
 * main screen of GNOME is the primary logical monitor: priority 1 here,
 * the others 2, 3, ... in their order.
 */
class GnomeLayout private constructor(private val gdbus: File, private val gdctl: File) : DisplayLayout {
    override val label = "GNOME (gdctl)"

    @Volatile
    override var lastError = ""
        private set

    /** Mode and scale of every screen at the last reading: gdctl needs them to keep them. */
    private class Kept(val mode: String, val scale: Double, val transform: Int)

    @Volatile
    private var kept: Map<String, Kept> = emptyMap()

    override fun outputs(): List<DisplayOutput>? {
        val text = run(
            listOf(
                gdbus.path, "call", "--session", "--dest", "org.gnome.Mutter.DisplayConfig",
                "--object-path", "/org/gnome/Mutter/DisplayConfig",
                "--method", "org.gnome.Mutter.DisplayConfig.GetCurrentState"
            ),
            capture = true
        ) ?: return null
        return try {
            parseState(text)
        } catch (e: Exception) {
            lastError = "the screens of GNOME could not be read: ${e.message ?: e.javaClass.simpleName}"
            null
        }
    }

    /** GetCurrentState: (serial, monitors, logical_monitors, properties). */
    internal fun parseState(text: String): List<DisplayOutput>? {
        val root = GVariantText(text.trim()).value() as? List<*> ?: return null
        val monitors = root.getOrNull(1) as? List<*> ?: return null
        val logical = root.getOrNull(2) as? List<*> ?: return null
        val props = root.getOrNull(3) as? Map<*, *>
        // 1 logical, 2 physical (X11): in physical mode the sizes are not divided by the scale.
        val physicalMode = (props?.get("layout-mode") as? Number)?.toInt() == 2
        val modes = HashMap<String, Triple<String, Int, Int>>()
        for (m in monitors) {
            val t = m as? List<*> ?: continue
            val spec = t.getOrNull(0) as? List<*> ?: continue
            val connector = spec.getOrNull(0) as? String ?: continue
            val list = t.getOrNull(1) as? List<*> ?: continue
            val current = list.mapNotNull { it as? List<*> }.firstOrNull { mode ->
                ((mode.getOrNull(6) as? Map<*, *>)?.get("is-current")) == true
            } ?: continue
            val id = current.getOrNull(0) as? String ?: continue
            val w = (current.getOrNull(1) as? Number)?.toInt() ?: continue
            val h = (current.getOrNull(2) as? Number)?.toInt() ?: continue
            modes[connector] = Triple(id, w, h)
        }
        val out = ArrayList<DisplayOutput>()
        val keep = HashMap<String, Kept>()
        var order = 2
        var id = 1
        for (l in logical) {
            val t = l as? List<*> ?: continue
            val x = (t.getOrNull(0) as? Number)?.toInt() ?: continue
            val y = (t.getOrNull(1) as? Number)?.toInt() ?: continue
            val scale = (t.getOrNull(2) as? Number)?.toDouble()?.takeIf { it in 0.25..8.0 } ?: 1.0
            val transform = (t.getOrNull(3) as? Number)?.toInt() ?: 0
            val primary = t.getOrNull(4) == true
            val specs = t.getOrNull(5) as? List<*> ?: continue
            // A mirrored logical monitor holds several: the first one stands for it.
            val connector = (specs.firstOrNull() as? List<*>)?.getOrNull(0) as? String ?: continue
            val (mode, mw, mh) = modes[connector] ?: continue
            var w = if (physicalMode) mw else (mw / scale).toInt()
            var h = if (physicalMode) mh else (mh / scale).toInt()
            // 1 and 3 (90 and 270), and their flipped forms 5 and 7, swap the sides.
            if (transform % 2 == 1) w = h.also { h = w }
            keep[connector] = Kept(mode, scale, transform)
            out += DisplayOutput(
                id = id++,
                name = connector.filter { it in ' '..'~' }.take(64),
                enabled = true,
                x = x,
                y = y,
                width = w,
                height = h,
                priority = if (primary) 1 else order++
            )
        }
        // Connected but in no logical monitor: turned off.
        for (connector in modes.keys) {
            if (out.none { it.name == connector }) {
                out += DisplayOutput(id++, connector.filter { it in ' '..'~' }.take(64), false, 0, 0, 0, 0, 0)
            }
        }
        // Connected and off have no current mode: listed too, from the specs.
        for (m in monitors) {
            val connector = ((m as? List<*>)?.getOrNull(0) as? List<*>)?.getOrNull(0) as? String ?: continue
            if (out.none { it.name == connector }) out += DisplayOutput(id++, connector.filter { it in ' '..'~' }.take(64), false, 0, 0, 0, 0, 0)
        }
        // Merged: a screen turned off keeps its mode and scale, to be turned on again.
        kept = kept + keep
        return out
    }

    /**
     * gdctl set, for exactly the screens of [target] that are on (the
     * others are turned off): what the guard runs to give the screens back.
     * Positions moved so that the top left is 0,0, as GNOME wants it.
     */
    override fun command(target: List<DisplayOutput>): List<String> {
        val on = target.filter { it.enabled }
        if (on.isEmpty()) return emptyList()
        val k = kept
        if (on.any { !safeName(it.name) || k[it.name] == null }) return emptyList()
        val dx = on.minOf { it.x }
        val dy = on.minOf { it.y }
        // The main one: the lowest priority given, else the first.
        val main = on.filter { it.priority > 0 }.minByOrNull { it.priority } ?: on.first()
        val args = mutableListOf(gdctl.path, "set")
        for (o in on) {
            val kk = k.getValue(o.name)
            args += "--logical-monitor"
            if (o.name == main.name) args += "--primary"
            args += listOf("--x", (o.x - dx).toString(), "--y", (o.y - dy).toString(), "--scale", kk.scale.toString())
            transformName(kk.transform)?.let { args += listOf("--transform", it) }
            args += listOf("--monitor", o.name, "--mode", kk.mode)
        }
        return args
    }

    /**
     * Like kscreen-doctor, a change names only some screens: the others keep
     * their place and stay on (gdctl turns off what it is not given).
     */
    override fun apply(target: List<DisplayOutput>): Boolean {
        val now = outputs() ?: return false
        val named = target.map { it.name }.toSet()
        val merged = target.map { t ->
            // Priority 0: the main screen stays where it is.
            if (t.priority == 0) t.copy(priority = now.firstOrNull { it.name == t.name }?.priority ?: 0) else t
        } + now.filter { it.enabled && it.name !in named }
        val argv = command(merged)
        if (argv.isEmpty()) {
            lastError = "a screen of GNOME has a name or a mode that is not used in a command: " + merged.joinToString { it.name }
            return false
        }
        return run(argv, capture = false) != null
    }

    override fun setMain(name: String): Boolean {
        val now = outputs() ?: return false
        if (now.none { it.name == name && it.enabled }) {
            lastError = "$name is not turned on"
            return false
        }
        var next = 2
        val target = now.filter { it.enabled }.map { it.copy(priority = if (it.name == name) 1 else next++) }
        val argv = command(target)
        if (argv.isEmpty()) {
            lastError = "a screen of GNOME has a name or a mode that is not used in a command"
            return false
        }
        return run(argv, capture = false) != null
    }

    private fun transformName(t: Int): String? = when (t) {
        0 -> null
        1 -> "90"
        2 -> "180"
        3 -> "270"
        4 -> "flipped"
        5 -> "flipped-90"
        6 -> "flipped-180"
        7 -> "flipped-270"
        else -> null
    }

    private fun safeName(name: String) = name.length in 1..64 && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    private fun run(argv: List<String>, capture: Boolean): String? = try {
        val b = ProcessBuilder(argv).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        if (capture) b.redirectError(ProcessBuilder.Redirect.DISCARD) else b.redirectErrorStream(true)
        val p = b.start()
        val out = p.inputStream.readNBytes(1 shl 20).toString(Charsets.UTF_8)
        if (!p.waitFor(10, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            null
        } else if (p.exitValue() != 0) {
            lastError = out.filter { it in ' '..'~' }.trim().take(200)
            null
        } else if (capture) out else ""
    } catch (e: Exception) {
        lastError = e.javaClass.simpleName
        null
    }

    companion object {
        /** Both programs from system directories, or null (gdctl came with GNOME 47). */
        fun find(): GnomeLayout? {
            val gdbus = DisplayLayouts.systemProgram("gdbus") ?: return null
            val gdctl = DisplayLayouts.systemProgram("gdctl") ?: return null
            return GnomeLayout(gdbus, gdctl)
        }

        /** For the tests: no program is run. */
        internal fun forTest(): GnomeLayout = GnomeLayout(File("/usr/bin/gdbus"), File("/usr/bin/gdctl"))
    }
}

/**
 * Just enough of the text form of GVariant (what gdbus prints): tuples
 * and arrays as lists, dictionaries as maps, variants as their value,
 * strings, numbers (with or without their type word), true, false. Type
 * annotations (@a{sv}) and type words (uint32, objectpath, ...) are skipped.
 */
internal class GVariantText(private val s: String) {
    private var i = 0

    fun value(): Any? {
        space()
        if (i >= s.length) throw IllegalArgumentException("end of text")
        val c = s[i]
        return when {
            c == '(' -> seq('(', ')')
            c == '[' -> seq('[', ']')
            c == '{' -> dict()
            c == '<' -> {
                i++
                val v = value()
                space()
                expect('>')
                v
            }
            c == '\'' || c == '"' -> str()
            c == '@' -> {
                // A type annotation: up to the next space.
                while (i < s.length && !s[i].isWhitespace()) i++
                value()
            }
            c == '-' || c == '+' || c.isDigit() -> num()
            c.isLetter() -> word()
            else -> throw IllegalArgumentException("unexpected '$c' at $i")
        }
    }

    private fun seq(open: Char, close: Char): List<Any?> {
        expect(open)
        val out = ArrayList<Any?>()
        space()
        if (peek() == close) {
            i++
            return out
        }
        while (true) {
            out += value()
            space()
            when (peek()) {
                ',' -> {
                    i++
                    space()
                    // A tuple of one ends with a comma: "(x,)".
                    if (peek() == close) {
                        i++
                        return out
                    }
                }
                close -> {
                    i++
                    return out
                }
                else -> throw IllegalArgumentException("expected , or $close at $i")
            }
        }
    }

    private fun dict(): Map<Any?, Any?> {
        expect('{')
        val out = LinkedHashMap<Any?, Any?>()
        space()
        if (peek() == '}') {
            i++
            return out
        }
        while (true) {
            val k = value()
            space()
            expect(':')
            out[k] = value()
            space()
            when (peek()) {
                ',' -> i++
                '}' -> {
                    i++
                    return out
                }
                else -> throw IllegalArgumentException("expected , or } at $i")
            }
        }
    }

    private fun str(): String {
        val q = s[i++]
        val b = StringBuilder()
        while (i < s.length) {
            val c = s[i++]
            when {
                c == q -> return b.toString()
                c == '\\' && i < s.length -> {
                    val e = s[i++]
                    when (e) {
                        'n' -> b.append('\n')
                        't' -> b.append('\t')
                        'u' -> {
                            b.append(s.substring(i, minOf(i + 4, s.length)).toIntOrNull(16)?.toChar() ?: '?')
                            i += 4
                        }
                        else -> b.append(e)
                    }
                }
                else -> b.append(c)
            }
        }
        throw IllegalArgumentException("string not closed")
    }

    private fun num(): Number {
        val start = i
        while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "+-.")) i++
        val t = s.substring(start, i)
        return when {
            t.startsWith("0x") -> t.substring(2).toLong(16)
            t.contains('.') || t.contains('e') || t.contains("inf") || t.contains("nan") -> t.toDouble()
            else -> t.toLong()
        }
    }

    private fun word(): Any? {
        val start = i
        while (i < s.length && s[i].isLetterOrDigit()) i++
        return when (val w = s.substring(start, i)) {
            "true" -> true
            "false" -> false
            "nothing" -> null
            // Type words before a value.
            "byte", "int16", "uint16", "int32", "uint32", "int64", "uint64", "handle", "double", "objectpath", "signature", "just" -> value()
            else -> throw IllegalArgumentException("unknown word $w")
        }
    }

    private fun space() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun peek(): Char = if (i < s.length) s[i] else '\u0000'

    private fun expect(c: Char) {
        space()
        if (peek() != c) throw IllegalArgumentException("expected $c at $i")
        i++
    }
}
