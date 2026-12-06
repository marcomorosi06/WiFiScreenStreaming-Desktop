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
 * the driver and never downloads anything by itself.
 *
 * The winget package of the project (fixed id below, winget source) is
 * the project's own app, Virtual Driver Control (a ZIP that winget
 * unpacks in the profile of this user and checks against its hash): the
 * driver itself is installed, and removed, by pressing Install or
 * Uninstall in that app, which asks Windows for the permission (UAC).
 * So: winget fetches the app if it is not there, this program opens it,
 * and waits for the driver to answer (or to stop answering), until the
 * person cancels. The app stays, to remove the driver later; when the
 * driver is removed, the app is removed with winget too.
 *
 * winget and the app are run from their fixed places in the profile of
 * this user (%LOCALAPPDATA%), never through PATH, with fixed arguments
 * only. The app is opened by the shell of Windows (as a double click), so
 * that Windows can ask for the permission it needs. Only the last lines
 * of winget's output are kept, for the event list.
 */
object VddSetup {
    /** The package of the driver's control app in the winget source: fixed, never taken from outside. */
    const val PACKAGE_ID = "VirtualDrivers.Virtual-Display-Driver"

    /** Where the driver's project and its licence are, for the button "About the driver". */
    const val PROJECT_URL = "https://github.com/VirtualDrivers/Virtual-Display-Driver"

    /** The command alias winget adds for the app (seen: "VDD Control"). */
    private const val APP_ALIAS = "VDD Control.exe"

    /** Downloading gives up after this long. */
    private const val INSTALL_LIMIT_MIN = 10L

    /** How long the person may take in the app before the wait ends by itself. */
    private const val APP_WAIT_MS = 15 * 60_000L

    /** Windows, with wfss_screens.dll loaded: the driver can be used once installed. */
    val possible: Boolean get() = WinScreens.ready

    /** Set by Cancel: the wait for the app ends. */
    @Volatile
    var cancelled = false

    private fun localAppData(): String? =
        System.getenv("LOCALAPPDATA")?.takeIf { it.length in 4..200 && it[1] == ':' && it[2] == '\\' }

    private fun present(f: File): Boolean = Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)

    /** winget of this user, or null (older Windows 10, or App Installer removed). */
    fun winget(): File? {
        if (NativeLibrary.os != "windows") return null
        val base = localAppData() ?: return null
        // An app execution alias: a reparse point that Java may not call a file.
        return File(base, "Microsoft\\WindowsApps\\winget.exe").takeIf { present(it) }
    }

    /** Virtual Driver Control as winget put it: its alias, else its .exe in the package folder. */
    fun controlApp(): File? {
        if (NativeLibrary.os != "windows") return null
        val base = localAppData() ?: return null
        File(base, "Microsoft\\WinGet\\Links\\$APP_ALIAS").takeIf { present(it) }?.let { return it }
        val packages = File(base, "Microsoft\\WinGet\\Packages")
        val dirs = packages.listFiles { f -> f.isDirectory && f.name.startsWith(PACKAGE_ID + "_") }.orEmpty()
        for (dir in dirs) {
            dir.walkTopDown().maxDepth(3)
                .filter { it.isFile && it.name.endsWith(".exe", ignoreCase = true) }
                .firstOrNull { it.name.contains("VDC", ignoreCase = true) || it.name.contains("Control", ignoreCase = true) }
                ?.let { return it }
        }
        return null
    }

    enum class Result { DONE, NO_WINGET, NO_APP, CANCELLED, FAILED }

    /**
     * Gets the driver installed: fetches the app if needed, opens it,
     * calls [inApp] when the person has to press Install there, and waits
     * for the driver to answer; then turns off the screen the driver turns
     * on at first (screens are on only for a sharing). Blocking.
     */
    fun install(note: (String) -> Unit, inApp: () -> Unit): Result {
        cancelled = false
        val layout = WindowsLayout.find() ?: return Result.FAILED
        if (VddPower.device() == null) {
            val app = controlApp() ?: fetchApp(note) ?: return if (winget() == null) Result.NO_WINGET else Result.NO_APP
            if (!open(app, note)) return Result.FAILED
            inApp()
            if (!waitFor { VddPower.device() != null && layout.driverAnswers() }) return if (cancelled) Result.CANCELLED else Result.FAILED
        }
        if (layout.driverAnswers()) turnOffDriverScreens(layout)
        DisplayLayouts.recheck()
        return Result.DONE
    }

    /**
     * Gets the driver removed: opens the app (fetched if it was removed),
     * calls [inApp] when the person has to press Uninstall there, waits for
     * the driver to go, then removes the app with winget. Blocking.
     */
    fun uninstall(note: (String) -> Unit, inApp: () -> Unit): Result {
        cancelled = false
        val layout = WindowsLayout.find() ?: return Result.FAILED
        if (VddPower.device() != null) {
            val app = controlApp() ?: fetchApp(note) ?: return if (winget() == null) Result.NO_WINGET else Result.NO_APP
            if (!open(app, note)) return Result.FAILED
            inApp()
            if (!waitFor { VddPower.device() == null }) return if (cancelled) Result.CANCELLED else Result.FAILED
        }
        DisplayLayouts.recheck()
        winget()?.let { w ->
            run(listOf(w.path, "uninstall", "--id", PACKAGE_ID, "--exact", "--source", "winget", "--disable-interactivity"), note)
        }
        return Result.DONE
    }

    /** Opens the app again (the button "Open it again"). */
    fun reopen(note: (String) -> Unit) {
        controlApp()?.let { open(it, note) }
    }

    /** winget install of the app; the app, or null. */
    private fun fetchApp(note: (String) -> Unit): File? {
        val winget = winget() ?: return null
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
        val app = controlApp()
        if (app == null) note("winget ended with ${hex(code)}; Virtual Driver Control not found")
        return app
    }

    /**
     * The signer that Virtual Driver Control must carry: the project's
     * builds are signed by SignPath Foundation (code signing for open-source
     * projects), checked on version 25.7.23 of the winget package. The app
     * is opened only with that signature valid, as Windows checks it.
     */
    const val EXPECTED_SIGNER = "SignPath Foundation"

    /**
     * Opened only when it is the file winget put in this user's WinGet
     * folder and Windows finds its signature valid and of
     * [EXPECTED_SIGNER]; then by explorer.exe of the system, as a double
     * click, so that it may ask for the permission of Windows.
     */
    private fun open(app: File, note: (String) -> Unit): Boolean {
        val base = localAppData() ?: return false
        val real = runCatching { app.toPath().toRealPath().toFile() }.getOrNull()?.takeIf { it.isFile } ?: run {
            note("Virtual Driver Control is not where winget put it")
            return false
        }
        val winget = runCatching { File(base, "Microsoft\\WinGet").toPath().toRealPath() }.getOrNull()
        if (winget == null || !real.toPath().startsWith(winget)) {
            note("Virtual Driver Control is outside the folder of winget: not opened")
            return false
        }
        val signer = runCatching { WinScreens.nativeSigner(real.path) }.getOrNull()
        if (signer != EXPECTED_SIGNER) {
            note("Virtual Driver Control not opened: its signature is " +
                (if (signer == null) "missing or not valid" else "of \"${clean(signer)}\", not of $EXPECTED_SIGNER"))
            return false
        }
        note("Virtual Driver Control: signature valid, by $EXPECTED_SIGNER")
        val root = System.getenv("SystemRoot")?.takeIf { it.length in 3..64 && it[1] == ':' } ?: "C:\\Windows"
        val explorer = File(root, "explorer.exe").takeIf { it.isFile } ?: return false
        return try {
            ProcessBuilder(explorer.path, real.path).redirectErrorStream(true).start().outputStream.close()
            true
        } catch (e: Exception) {
            note("Virtual Driver Control could not be opened: ${e.javaClass.simpleName}: ${clean(e.message)}")
            false
        }
    }

    private fun clean(text: String?): String = (text ?: "").filter { it in ' '..'~' }.take(200)

    private fun waitFor(done: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + APP_WAIT_MS
        while (System.currentTimeMillis() < until && !cancelled) {
            if (done()) {
                // Let the driver settle (its first screen, or its leaving).
                Thread.sleep(1_500)
                return true
            }
            Thread.sleep(1_000)
        }
        return false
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
