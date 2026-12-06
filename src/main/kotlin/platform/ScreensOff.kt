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

import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/*
 * Module: platform/screens-off
 *
 * The physical screens off while the screens of a group (One each) are
 * watched: SCREEN_EACH_ONLY. The rules are those of Only WFSS
 * (platform/VirtualScreens), never without a screen:
 *
 *   - turned off only when someone watches, at least one virtual screen of
 *     the group is there, and a guard process runs;
 *   - the guard (bash with a fixed script, ignores INT, HUP, TERM, QUIT,
 *     PIPE) is started for each time they are off, with the command that
 *     puts back the physical screens as they were just before; it runs
 *     that command when this program dies or is silent for GUARD_SILENCE_S,
 *     and is let go with "done" once they are back;
 *   - a question asks to keep it; without a yes in CONFIRM_SECONDS they
 *     come back, also when no window can show it;
 *   - they come back after VIEWER_GRACE_MS with nobody watching, when every
 *     virtual screen of the group is gone, when the guard stops, on Stop
 *     and on exit. Every return that the person did not ask for ends the
 *     sharing (onEnd), so a device never turns into a screen next to this
 *     one by surprise;
 *   - nothing is saved with the screens off (savedScreenMode).
 * The restoring command names only physical screens: a virtual screen that
 * is gone by then cannot make it fail.
 *
 * Every change runs on one thread of its own; tick() is called every second
 * by the group.
 */
class ScreensOff(
    private val layout: DisplayLayout,
    /** The names of the virtual screens of the group now. */
    private val group: () -> Set<String>,
    /** Someone is watching a screen of the group. */
    private val watched: () -> Boolean,
    private val onEvent: (String) -> Unit,
    private val confirmer: ScreenConfirmer,
    private val onEnd: () -> Unit,
    /** The physical screens are back: the screens of the group are placed again. */
    private val onBack: () -> Unit
) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "wfss-screens-off").apply { isDaemon = true } }

    @Volatile
    private var closed = false

    @Volatile
    private var wanted = false

    @Volatile
    var off = false
        private set

    @Volatile
    private var kept = false

    private var offSince = 0L
    private var unwatchedSince = 0L
    private var outputsCheckedAt = 0L
    private var restore: List<DisplayOutput> = emptyList()
    private var guard: Process? = null
    private var guardIn: OutputStream? = null
    private var confirm: (() -> Unit)? = null
    private var lastNote = ""

    /** Turned off (when the conditions hold) or back, as the person chose. */
    fun want(on: Boolean) = worker.execute {
        if (closed) return@execute
        wanted = on
        lastNote = ""
        if (on) tryOff() else back("asked", end = false)
    }

    /** Called every second by the group. */
    fun tick() = runCatching {
        worker.execute {
            if (closed) return@execute
            val now = System.currentTimeMillis()
            if (off) {
                val seen = watched()
                if (seen) unwatchedSince = 0L else if (unwatchedSince == 0L) unwatchedSince = now
                when {
                    guard?.isAlive != true -> back("the guard stopped", end = true)
                    !kept && now - offSince > (VirtualScreens.CONFIRM_SECONDS + 1) * 1_000L -> {
                        wanted = false
                        back("no answer", end = true)
                    }
                    !seen && now - unwatchedSince > VIEWER_GRACE_MS -> back("nobody is watching", end = true)
                    // group() follows the portal sessions every second; reading the screens
                    // (kscreen-doctor) is a backstop every 30 s, as in VirtualScreens.
                    group().isEmpty() -> back("the screens of the devices are gone", end = true)
                    now - outputsCheckedAt > VirtualScreens.OUTPUTS_CHECK_MS -> {
                        outputsCheckedAt = now
                        if (layout.outputs()?.none { it.name in group() } != false) back("the screens of the devices are gone", end = true)
                    }
                }
            } else if (wanted) {
                tryOff()
            }
        }
    }

    private fun note(text: String) {
        if (text == lastNote) return
        lastNote = text
        onEvent(text)
    }

    private fun tryOff() {
        if (closed || off || !wanted) return
        if (!watched()) return note("screens off: waiting until a device watches its screen")
        val now = layout.outputs() ?: return note("screens off: the screens of this PC cannot be read")
        val names = group()
        if (now.none { it.name in names }) return note("screens off: waiting for the screen of a device")
        val physical = now.filter { it.enabled && it.name !in names }
        if (physical.isEmpty()) return
        if (layout.command(physical).isEmpty()) return note("screens off: refused, a screen of this PC has a name that is not used in a command")
        if (!startGuard(physical)) return note("screens off: refused, the guard that brings the screens back could not start (bash not found)")
        restore = physical
        off = true
        kept = false
        offSince = System.currentTimeMillis()
        outputsCheckedAt = offSince
        unwatchedSince = 0L
        if (!layout.apply(physical.map { it.copy(enabled = false) })) {
            back("the desktop refused the change", end = true)
            return
        }
        // Read again: at least one screen of a device must be there.
        val after = layout.outputs()
        if (after == null || after.none { it.name in group() }) {
            back("no screen would have been left on", end = true)
            return
        }
        lastNote = ""
        onEvent("screens off: the screens of this PC are off; keep it within ${VirtualScreens.CONFIRM_SECONDS} s or they come back")
        confirm = confirmer(VirtualScreens.CONFIRM_SECONDS, {
            worker.execute {
                if (off) {
                    kept = true
                    onEvent("screens off: kept")
                }
            }
        }, {
            worker.execute {
                wanted = false
                back("asked, or no answer", end = true)
            }
        })
    }

    /** The physical screens back, as they were just before. With end, the sharing ends too. */
    private fun back(why: String, end: Boolean) {
        confirm?.invoke()
        confirm = null
        if (!off) return
        val ok = layout.apply(restore)
        off = false
        // Back: the guard is let go. Not back: it is left without "done" and restores by itself.
        stopGuard(done = ok)
        onEvent("screens off: the screens of this PC are back ($why)" + if (ok) "" else "; the change failed, the guard tries again now")
        if (ok && !closed) runCatching { onBack() }
        if (end && !closed) {
            onEvent("screens off: the sharing ends")
            Thread(onEnd, "wfss-screens-off-end").apply { isDaemon = true }.start()
        }
    }

    // ------------------------------------------------------------ guard

    private fun startGuard(physical: List<DisplayOutput>): Boolean {
        val bash = DisplayLayouts.systemProgram("bash") ?: return false
        val command = layout.command(physical)
        if (command.isEmpty()) return false
        // $0 is a name for ps; "$@" the restoring command, run as it is.
        val script = "trap '' INT HUP TERM QUIT PIPE\n" +
            "while IFS= read -r -t $GUARD_SILENCE_S line; do\n" +
            "  [ \"\$line\" = done ] && exit 0\n" +
            "done\n" +
            "exec \"\$@\"\n"
        return try {
            val p = ProcessBuilder(listOf(bash.path, "--norc", "--noprofile", "-c", script, "wfss-screen-guard") + command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            guard = p
            guardIn = p.outputStream
            Thread({
                while (!closed && p.isAlive && guardIn != null) {
                    if (!beat("ok")) break
                    try {
                        Thread.sleep(GUARD_BEAT_MS)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            }, "wfss-screens-off-guard").apply { isDaemon = true }.start()
            p.isAlive
        } catch (e: Exception) {
            false
        }
    }

    private fun beat(line: String): Boolean = try {
        synchronized(this) {
            guardIn?.let {
                it.write((line + "\n").toByteArray())
                it.flush()
            } != null
        }
    } catch (e: Exception) {
        false
    }

    private fun stopGuard(done: Boolean) {
        if (done) beat("done")
        synchronized(this) {
            runCatching { guardIn?.close() }
            guardIn = null
        }
        guard?.let { runCatching { it.waitFor(2, TimeUnit.SECONDS) } }
        guard = null
    }

    /** Everything back; blocks until done (at most 15 s). Called before the screens of the group go. */
    fun close() {
        if (closed) return
        val done = java.util.concurrent.CountDownLatch(1)
        runCatching {
            worker.execute {
                wanted = false
                // Closed first: no new placing and no end of the sharing from here.
                closed = true
                back("sharing stopped", end = false)
                done.countDown()
            }
        }
        // A stuck worker: the guard, if any, is told nothing and acts on its own.
        if (!done.await(15, TimeUnit.SECONDS)) closed = true
        worker.shutdown()
    }

    private companion object {
        const val GUARD_SILENCE_S = 6
        const val GUARD_BEAT_MS = 1_500L
        const val VIEWER_GRACE_MS = 3_000L
    }
}
