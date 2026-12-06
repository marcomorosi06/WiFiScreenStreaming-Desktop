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
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.TimeUnit

/*
 * Module: platform/vdd-setup (Windows only)
 *
 * Installing and removing the Virtual Display Driver (VirtualDrivers, MIT),
 * only when the person asks for it with the button of the Share page and
 * says yes to the question that explains it. This program does not contain
 * the driver and never downloads it by itself: it runs winget, the package
 * manager of Windows, with the fixed id of the driver's package from the
 * winget source; winget downloads the signed installer, checks its hash,
 * and Windows asks the person for the permission (UAC).
 *
 * winget is run from its fixed place in the profile of this user
 * (%LOCALAPPDATA%\Microsoft\WindowsApps), never through PATH, with fixed
 * arguments only. Its output is drained and only its last lines are kept,
 * for the technical log.
 */
object VddSetup {
    /** The package of the driver in the winget source: fixed, never taken from outside. */
    const val PACKAGE_ID = "VirtualDrivers.Virtual-Display-Driver"

    /** Where the driver's project and its licence are, for the button "About the driver". */
    const val PROJECT_URL = "https://github.com/VirtualDrivers/Virtual-Display-Driver"

    /** Installing (download included) gives up after this long. */
    private const val INSTALL_LIMIT_MIN = 10L

    /** After the installer, how long the driver may take to answer. */
    private const val ANSWER_WAIT_MS = 30_000L

    /** Windows, with wfss_screens.dll loaded: the driver can be used once installed. */
    val possible: Boolean get() = WinScreens.ready

    /** winget of this user, or null (older Windows 10, or App Installer removed). */
    fun winget(): File? {
        if (NativeLibrary.os != "windows") return null
        val base = System.getenv("LOCALAPPDATA")?.takeIf { it.length in 4..200 && it[1] == ':' && it[2] == '\\' } ?: return null
        val file = File(base, "Microsoft\\WindowsApps\\winget.exe")
        // An app execution alias: a reparse point that Java may not call a file.
        return file.takeIf { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
    }

    enum class Result { DONE, REFUSED, NO_WINGET, FAILED }

    /**
     * Installs the driver through winget and waits for it to answer, then
     * turns off the screen the driver turns on at first (the program turns
     * on its screens only for a sharing). Blocking: call from a thread.
     */
    fun install(note: (String) -> Unit): Result {
        val winget = winget() ?: return Result.NO_WINGET
        val code = run(
            listOf(
                winget.path, "install",
                "--id", PACKAGE_ID, "--exact",
                "--source", "winget",
                // Said to the person in the question before Install.
                "--accept-package-agreements", "--accept-source-agreements",
                "--disable-interactivity"
            ),
            note
        )
        DisplayLayouts.recheck()
        val until = System.currentTimeMillis() + ANSWER_WAIT_MS
        val layout = WindowsLayout.find() ?: return Result.FAILED
        while (System.currentTimeMillis() < until) {
            if (layout.driverAnswers()) {
                turnOffDriverScreens(layout)
                DisplayLayouts.recheck()
                return Result.DONE
            }
            Thread.sleep(1_000)
        }
        note("winget ended with ${hex(code)}; the driver does not answer")
        // 1602 and 1223: the permission of Windows was not given (MSI, UAC).
        return if (code == 1602 || code == 1223) Result.REFUSED else Result.FAILED
    }

    /** Removes the driver through winget; its screens go away with it. Blocking. */
    fun uninstall(note: (String) -> Unit): Result {
        val winget = winget() ?: return Result.NO_WINGET
        val code = run(
            listOf(winget.path, "uninstall", "--id", PACKAGE_ID, "--exact", "--source", "winget", "--disable-interactivity"),
            note
        )
        DisplayLayouts.recheck()
        Thread.sleep(1_500)
        val gone = WindowsLayout.find()?.driverAnswers() != true
        if (!gone) note("winget ended with ${hex(code)}; the driver still answers")
        return when {
            gone -> Result.DONE
            code == 1602 || code == 1223 -> Result.REFUSED
            else -> Result.FAILED
        }
    }

    /** The screens of the driver that are on: off, as they stay between sharings. */
    private fun turnOffDriverScreens(layout: WindowsLayout) {
        // The first screen may appear a moment after the driver answers.
        repeat(10) {
            val on = layout.driverScreens().filter { it.output.enabled }
            if (on.isNotEmpty()) {
                layout.apply(on.map { it.output.copy(enabled = false) })
                return
            }
            Thread.sleep(500)
        }
    }

    private fun run(argv: List<String>, note: (String) -> Unit): Int {
        val p = try {
            ProcessBuilder(argv).redirectErrorStream(true).start()
        } catch (e: Exception) {
            note("winget could not start: ${e.javaClass.simpleName}")
            return -1
        }
        p.outputStream.close()
        val tail = ArrayDeque<String>()
        val reader = Thread {
            try {
                p.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (raw in lines) {
                        // Progress bars and spinners: only printable ASCII is kept, the last lines.
                        val line = raw.substringAfterLast('\r').filter { it in ' '..'~' }.trim()
                        if (line.length < 3) continue
                        synchronized(tail) {
                            tail.addLast(line.take(160))
                            while (tail.size > 6) tail.removeFirst()
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        reader.isDaemon = true
        reader.start()
        if (!p.waitFor(INSTALL_LIMIT_MIN, TimeUnit.MINUTES)) {
            p.destroyForcibly()
            note("winget did not finish in $INSTALL_LIMIT_MIN minutes")
            return -1
        }
        reader.join(2_000)
        synchronized(tail) { tail.forEach { note("winget: $it") } }
        return p.exitValue()
    }

    private fun hex(code: Int): String = "0x" + Integer.toHexString(code).uppercase()
}
