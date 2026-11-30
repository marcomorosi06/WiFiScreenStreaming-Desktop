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

/*
 * Module: app/debug
 *
 * The technical log of this PC (core/WfssLog), off unless the person turns
 * it on in Settings > Privacy or starts with --debug. When on, every part
 * of the program writes counts and timings to the terminal of this run
 * (stderr), the native audio engine too, and ffmpeg its warnings. Nothing
 * is ever written to a file. What a line may and may not say is written in
 * WfssLog.
 */
object AppDebug {

    val enabled: Boolean get() = WfssLog.on

    @Volatile
    var sink: ((String) -> Unit)? = null

    /** Turns the log on or off for the whole program. */
    fun apply(on: Boolean) {
        if (on == WfssLog.on) return
        WfssLog.sink = if (on) ({ line -> System.err.println(line) }) else null
        Ff.applyLogLevel()
        if (on) WfssLog.d("debug") { "technical log on: ${System.getProperty("os.name")} ${System.getProperty("os.arch")}, java ${System.getProperty("java.version")} (${System.getProperty("java.vendor")})" }
    }

    fun log(msg: String) {
        if (!enabled) return
        val s = sink
        if (s != null) s(msg) else WfssLog.d("app") { msg }
    }
}
