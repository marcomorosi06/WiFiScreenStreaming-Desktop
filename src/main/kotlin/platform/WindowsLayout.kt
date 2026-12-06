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
 * Module: platform/windows-layout (Windows only)
 *
 * The screens of Windows, as KdeLayout and GnomeLayout do for Linux, through
 * wfss_screens.dll (src/main/native/wfss_screens_win.c, built only for
 * Windows). The new screens come from the Virtual Display Driver
 * (VirtualDrivers, MIT), which the person installs apart: this program does
 * not contain it, finds it through its named pipe, and only ever asks it
 * how many screens to have. A screen of the driver is turned on for a
 * sharing and off again after it; the driver itself stays as it is.
 *
 * Sizes and places are device pixels, as Windows gives them; the main
 * screen of Windows is always at 0,0, and the library keeps it so.
 */

/** The JNI side of wfss_screens_win.c. */
object WinScreens {
    val ready: Boolean by lazy { NativeLibrary.os == "windows" && NativeLibrary.load("wfss_screens") == null }

    @JvmStatic external fun nativeList(): String
    @JvmStatic external fun nativeApply(spec: String): Int
    @JvmStatic external fun nativeVddPing(): Int
    @JvmStatic external fun nativeVddCount(count: Int): Int
    @JvmStatic external fun nativeShortPath(path: String): String?
    @JvmStatic external fun nativeSigner(path: String): String?
    @JvmStatic external fun nativeVddDevice(): String?
    @JvmStatic external fun nativeAdapters(): String
    @JvmStatic external fun nativeElevate(exe: String, params: String): Int
}

/** One line of nativeList, with what DisplayOutput does not hold. */
data class WinOutput(val output: DisplayOutput, val virtual: Boolean, val monitor: String)

class WindowsLayout private constructor() : DisplayLayout {
    override val label = "Windows"

    @Volatile
    override var lastError = ""
        private set

    /** The last reading: which outputs are screens of the driver, and their monitor names. */
    @Volatile
    var last: List<WinOutput> = emptyList()
        private set

    override fun outputs(): List<DisplayOutput>? {
        val text = try {
            WinScreens.nativeList()
        } catch (e: Throwable) {
            lastError = "the screens of Windows could not be read: ${e.javaClass.simpleName}"
            return null
        }
        val read = parseList(text)
        last = read
        seen = read.associate { it.output.name to it }
        return read.map { it.output }
    }

    /** The screens of the Virtual Display Driver, on or off. */
    fun driverScreens(): List<WinOutput> = (outputs()?.let { last } ?: emptyList()).filter { it.virtual }

    override fun command(target: List<DisplayOutput>): List<String> = listOf(spec(target, ';', ','))

    override fun apply(target: List<DisplayOutput>): Boolean {
        if (target.isEmpty()) return true
        if (target.any { !safeName(it.name) }) {
            lastError = "a screen has a name that is not used in a change: " + target.joinToString { it.name }
            return false
        }
        val r = try {
            WinScreens.nativeApply(spec(target, '\n', '\t'))
        } catch (e: Throwable) {
            lastError = "the screens of Windows could not be changed: ${e.javaClass.simpleName}"
            return false
        }
        if (r != 0) {
            lastError = "Windows refused the change (${refusal(r)})"
            return false
        }
        return true
    }

    override fun setMain(name: String): Boolean {
        val now = outputs() ?: return false
        val o = now.firstOrNull { it.name == name && it.enabled } ?: run {
            lastError = "$name is not turned on"
            return false
        }
        return apply(listOf(o.copy(priority = 1)))
    }

    /**
     * rundll32 (of the system) with WfssGuard of the loaded wfss_screens.dll;
     * the guard waits 6 s of silence (fixed in the library, as GUARD_SILENCE_S).
     */
    override fun guardArgv(target: List<DisplayOutput>, silenceS: Int): List<String>? {
        if (target.isEmpty() || target.any { !safeName(it.name) }) return null
        val root = System.getenv("SystemRoot")?.takeIf { it.length in 3..64 && it[1] == ':' } ?: "C:\\Windows"
        val rundll = File(root, "System32\\rundll32.exe").takeIf { it.isFile } ?: return null
        val dll = NativeLibrary.pathOf("wfss_screens") ?: return null
        // rundll32 reads the library up to the first comma, and not past a space.
        val short = runCatching { WinScreens.nativeShortPath(dll) }.getOrNull() ?: dll
        if (short.contains(' ') || short.contains(',')) return null
        return listOf(rundll.path, "$short,WfssGuard", spec(target, ';', ','))
    }

    /** "name on x y w h main" per output; main only for the one asked as main (priority 1). */
    private fun spec(target: List<DisplayOutput>, rows: Char, fields: Char): String =
        target.joinToString(rows.toString()) { o ->
            listOf(
                o.name,
                if (o.enabled) "1" else "0",
                o.x.toString(),
                o.y.toString(),
                (if (o.enabled) o.width.coerceAtLeast(0) else 0).toString(),
                (if (o.enabled) o.height.coerceAtLeast(0) else 0).toString(),
                if (o.enabled && o.priority == 1) "1" else "0"
            ).joinToString(fields.toString())
        }

    private fun refusal(code: Int): String = when (code) {
        -1 -> "restart needed"
        -2 -> "the size is not supported"
        -3 -> "the settings could not be written"
        -4 -> "bad flags"
        -5 -> "bad parameters"
        -6 -> "the screens are not arranged in one desktop"
        -7 -> "bad mode"
        1 -> "Windows must restart for it"
        else -> "code $code"
    }

    companion object {
        /** The outputs of the last reading by name, for the names shown in the window. */
        @Volatile
        var seen: Map<String, WinOutput> = emptyMap()
            private set

        /**
         * A name for people: "Screen 2", with the model of the monitor when
         * Windows knows it ("Screen 2, DELL U2720Q"); "Virtual screen 3" for a
         * screen of the driver. Null for a name that is not of Windows.
         */
        fun title(name: String): String? {
            if (!safeName(name)) return null
            val n = name.drop(7).trimStart('0').ifEmpty { "0" }
            val o = seen[name] ?: return "Screen $n"
            if (o.virtual) return "Virtual screen $n"
            val model = o.monitor.trim()
            val plain = model.isEmpty() || model.contains("Generic", ignoreCase = true) ||
                model.contains("PnP", ignoreCase = true) || model.contains("Default", ignoreCase = true)
            return if (plain) "Screen $n" else "Screen $n, $model"
        }

        /** Only on Windows, with its library loaded. */
        fun find(): WindowsLayout? = if (WinScreens.ready) WindowsLayout() else null

        /** Names of Windows outputs as the library gives them: DISPLAY and digits. */
        fun safeName(name: String): Boolean =
            name.length in 8..12 && name.startsWith("DISPLAY") && name.drop(7).all { it in '0'..'9' }

        /** nativeList: "name on x y w h main virtual monitor", tab separated. */
        internal fun parseList(text: String): List<WinOutput> {
            val out = ArrayList<WinOutput>()
            var order = 2
            for ((i, line) in text.lines().withIndex()) {
                val f = line.split('\t')
                if (f.size < 9 || !safeName(f[0])) continue
                val on = f[1] == "1"
                val main = f[6] == "1" && on
                val num = f.subList(2, 6).map { it.toIntOrNull() ?: 0 }
                out += WinOutput(
                    DisplayOutput(
                        id = i + 1,
                        name = f[0],
                        enabled = on,
                        x = num[0],
                        y = num[1],
                        width = if (on) num[2].coerceIn(0, 16384) else 0,
                        height = if (on) num[3].coerceIn(0, 16384) else 0,
                        priority = if (main) 1 else if (on) order++ else 0
                    ),
                    virtual = f[7] == "1",
                    monitor = f[8].filter { it in ' '..'~' }.take(64)
                )
            }
            return out
        }
    }

    /** Asks the driver for [count] screens (1 to 8): it starts again with them, and the screens blink once. */
    fun driverCount(count: Int): Boolean = try {
        WinScreens.nativeVddCount(count) == 0
    } catch (e: Throwable) {
        false
    }

    /** Whether the Virtual Display Driver is installed and answers. */
    fun driverAnswers(): Boolean = try {
        WinScreens.nativeVddPing() >= 0
    } catch (e: Throwable) {
        false
    }
}
