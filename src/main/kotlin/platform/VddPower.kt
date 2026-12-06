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
 * Module: platform/vdd-power (Windows only)
 *
 * The Virtual Display Driver is on only while a sharing uses new screens.
 * The rest of the time its device is turned off (disabled), so that it can
 * never be in the way: a screen of the driver left on when Windows starts
 * (after a crash, a power cut, a choice of Windows) can take the main
 * place or the mouse, which the person must never meet.
 *
 *  - turned on at Start and off at Stop, with pnputil of the system and
 *    the permission of Windows each time (the person says yes);
 *  - a task of Windows, made once with the person's yes, turns it off at
 *    every start of the PC, before anyone logs in: whatever happened, the
 *    PC always starts with the driver off;
 *  - only programs of System32 (pnputil, schtasks), by full path, with an
 *    instance id read from Windows and checked (letters, digits, \ _ & . -).
 */
object VddPower {
    /** The name of the task in the Task Scheduler (a folder of its own). */
    const val TASK = "WiFi Screen Streaming\\Virtual Display Driver off at startup"

    /** The hardware id of the driver's device (its INF). */
    private const val HARDWARE_ID = "Root\\MttVDD"

    /** The device of the driver: its instance id, and whether it is on. */
    data class Device(val instance: String, val on: Boolean)

    /** The device, or null when the driver is not installed (or not on Windows). */
    fun device(): Device? {
        if (!WinScreens.ready) return null
        val text = runCatching { WinScreens.nativeVddDevice() }.getOrNull() ?: return null
        val parts = text.split('\t')
        if (parts.size != 2 || !safeInstance(parts[0])) return null
        return Device(parts[0], parts[1] == "1")
    }

    /** Names of the display adapters that mean a virtual machine without a graphics card of its own. */
    private val VM_ADAPTERS = listOf(
        "QXL", "VirtIO", "Basic Display", "Basic Render", "VMware SVGA", "Hyper-V", "VirtualBox", "Parallels", "Bochs", "Cirrus"
    )

    /** Whether this PC looks like a virtual machine (by the names of its display adapters). */
    fun virtualMachine(): Boolean {
        val names = runCatching { WinScreens.nativeAdapters() }.getOrNull().orEmpty().lines()
            .filter { it.isNotBlank() && !it.contains("Virtual Display", ignoreCase = true) && !it.contains("MttVDD", ignoreCase = true) }
        return names.isNotEmpty() && names.all { n -> VM_ADAPTERS.any { n.contains(it, ignoreCase = true) } }
    }

    enum class Result { DONE, SAID_NO, FAILED }

    /** Turns the driver on (the permission of Windows), and waits for it to answer. */
    @Synchronized
    fun on(note: (String) -> Unit): Result {
        val d = device() ?: return Result.FAILED
        if (!d.on) {
            val r = pnputil("/enable-device", d.instance, note)
            if (r != Result.DONE) return r
        }
        // The driver answers once its adapter has started.
        val layout = WindowsLayout.find() ?: return Result.FAILED
        val until = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < until) {
            if (layout.driverAnswers()) return Result.DONE
            Thread.sleep(500)
        }
        note("the driver was turned on but does not answer")
        return Result.FAILED
    }

    /** Turns the driver off (the permission of Windows). */
    @Synchronized
    fun off(note: (String) -> Unit): Result {
        val d = device() ?: return Result.DONE
        if (!d.on) return Result.DONE
        return pnputil("/disable-device", d.instance, note)
    }

    /** Whether the driver is installed and on now. */
    fun isOn(): Boolean = device()?.on == true

    /**
     * Makes the task that turns the driver off at every start of the PC
     * (runs as the system, before anyone logs in; replaced if there).
     */
    fun makeBootTask(note: (String) -> Unit): Result {
        val d = device() ?: return Result.FAILED
        val schtasks = system32("schtasks.exe") ?: return Result.FAILED
        val pnputil = system32("pnputil.exe") ?: return Result.FAILED
        // /TR is one argument: the program and its arguments, quoted inside.
        val action = "\\\"${pnputil.path}\\\" /disable-device \\\"${d.instance}\\\""
        val params = "/Create /F /TN \"$TASK\" /SC ONSTART /RU SYSTEM /RL HIGHEST /TR \"$action\""
        return elevate(schtasks, params, "the task that turns the driver off at startup", note)
    }

    /** Removes that task (after the driver is removed). */
    fun dropBootTask(note: (String) -> Unit): Result {
        val schtasks = system32("schtasks.exe") ?: return Result.FAILED
        return elevate(schtasks, "/Delete /F /TN \"$TASK\"", "removing the task of the driver", note)
    }

    private fun pnputil(verb: String, instance: String, note: (String) -> Unit): Result {
        val exe = system32("pnputil.exe") ?: return Result.FAILED
        val want = verb == "/enable-device"
        // What Windows says after it counts, not only the exit code: pnputil may
        // end with an error (1167, seen) even when the device did change.
        fun reached(): Boolean {
            repeat(20) {
                if (device()?.on == want) return true
                Thread.sleep(250)
            }
            return false
        }
        val r = elevate(exe, "$verb \"$instance\"", "pnputil $verb $instance", note)
        if (r == Result.SAID_NO) return r
        if (reached()) return Result.DONE
        // By the hardware id of the driver instead of its instance (Windows 11 21H2 and later).
        val again = elevate(exe, "$verb /deviceid \"$HARDWARE_ID\"", "pnputil $verb /deviceid", note)
        if (again == Result.SAID_NO) return again
        if (reached()) return Result.DONE
        note("pnputil $verb: the driver is still " + if (want) "off" else "on")
        return Result.FAILED
    }

    private fun elevate(exe: File, params: String, what: String, note: (String) -> Unit): Result {
        val code = try {
            WinScreens.nativeElevate(exe.path, params)
        } catch (e: Throwable) {
            note("$what: ${e.javaClass.simpleName}")
            return Result.FAILED
        }
        return when (code) {
            0, 3010 -> Result.DONE
            -2 -> {
                note("$what: Windows did not get the permission")
                Result.SAID_NO
            }
            -3 -> {
                note("$what: no answer within 2 minutes")
                Result.FAILED
            }
            else -> {
                note("$what: ended with $code")
                Result.FAILED
            }
        }
    }

    private fun system32(name: String): File? {
        val root = System.getenv("SystemRoot")?.takeIf { it.length in 3..64 && it[1] == ':' } ?: "C:\\Windows"
        return File(root, "System32\\$name").takeIf { it.isFile }
    }

    /** An instance id as Windows writes it (ROOT\DISPLAY\0000): nothing that could change the command. */
    internal fun safeInstance(id: String): Boolean =
        id.length in 4..200 && id.all { it.isLetterOrDigit() && it.code < 128 || it in "\\_&.-" }
}
