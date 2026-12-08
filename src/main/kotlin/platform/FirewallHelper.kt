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
import java.util.Base64

/*
 * Module: platform/firewall
 *
 * Lets the ports of WFSS through the firewall of this computer, from the
 * firewall helper of WiFi Audio Streaming (same author, same licence),
 * with the ports fixed by section 7.2 of the specification: TCP 14114 (the
 * control channel), UDP 14114 (probes and pairing, WFAS v3) and UDP 14115
 * (the media). Nothing here runs on its own:
 *  - Windows: only after the button and the question of Settings > Network,
 *    two inbound rules (one UDP, one TCP) through netsh, run elevated by
 *    PowerShell after the prompt of Windows (a declared exception to
 *    section 0.2, DEVIATIONS.md). The script travels in the command line
 *    (-EncodedCommand), never in a file. Checking the rules runs netsh too,
 *    so it is done only when asked.
 *  - Linux: nothing is run. If firewall-cmd or ufw is installed, the
 *    commands to type are shown, to copy; the person runs them.
 *  - macOS: nothing can be set from here: the words say where the person
 *    allows the program (the firewall, and Local Network).
 */
object FirewallHelper {

    const val TCP_PORT = 14114
    val UDP_PORTS = listOf(14114, 14115)

    private const val RULE_UDP = "WFSS-in-udp"
    private const val RULE_TCP = "WFSS-in-tcp"

    private val os = System.getProperty("os.name").orEmpty()
    val isWindows: Boolean = os.startsWith("Windows", ignoreCase = true)
    val isLinux: Boolean = os.startsWith("Linux", ignoreCase = true)
    val isMac: Boolean = os.lowercase().contains("mac")

    enum class LinuxFirewall { FIREWALLD, UFW }

    /** The firewalls whose command is installed; found by their files, without running anything. */
    fun linuxFirewalls(): List<LinuxFirewall> {
        if (!isLinux) return emptyList()
        val dirs = listOf("/usr/bin", "/usr/sbin", "/bin", "/sbin")
        fun has(name: String) = dirs.any { File(it, name).canExecute() }
        return buildList {
            if (has("firewall-cmd")) add(LinuxFirewall.FIREWALLD)
            if (has("ufw")) add(LinuxFirewall.UFW)
        }
    }

    /** The commands that open the ports of WFSS on [fw], to type in a terminal. */
    fun linuxCommand(fw: LinuxFirewall): String {
        val specs = UDP_PORTS.map { "$it/udp" } + "$TCP_PORT/tcp"
        return when (fw) {
            LinuxFirewall.FIREWALLD ->
                specs.joinToString(" && ") { "sudo firewall-cmd --permanent --add-port=$it" } + " && sudo firewall-cmd --reload"
            LinuxFirewall.UFW ->
                specs.joinToString(" && ") { "sudo ufw allow $it" }
        }
    }

    sealed class Result {
        object Success : Result()
        object Denied : Result()
        object NotSupported : Result()
        data class Failure(val reason: String) : Result()
    }

    /** Windows: both rules of WFSS are there. Runs netsh: only when the person asks. */
    fun rulesActive(): Boolean = isWindows && ruleExists(RULE_UDP) && ruleExists(RULE_TCP)

    /** Windows: adds the two inbound rules, after the prompt of Windows. Runs PowerShell: only on the button. */
    fun openPorts(): Result {
        if (!isWindows) return Result.NotSupported
        return runCatching {
            applyElevated()
            if (rulesActive()) Result.Success else Result.Denied
        }.getOrElse { Result.Failure(it.message ?: "unknown error") }
    }

    private fun ruleExists(name: String): Boolean = runCatching {
        val proc = ProcessBuilder("netsh", "advfirewall", "firewall", "show", "rule", "name=$name", "dir=in")
            .redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        !out.contains("No rules match", ignoreCase = true) && out.contains(name)
    }.getOrDefault(false)

    private fun applyElevated() {
        // Fixed text only: rule names and port numbers of this file, nothing
        // that comes from the person, the network or a file.
        val script = buildString {
            appendLine("netsh advfirewall firewall delete rule name=$RULE_UDP dir=in 2>\$null | Out-Null")
            appendLine("netsh advfirewall firewall delete rule name=$RULE_TCP dir=in 2>\$null | Out-Null")
            appendLine(
                "netsh advfirewall firewall add rule name=$RULE_UDP dir=in action=allow protocol=UDP " +
                    "localport=${UDP_PORTS.joinToString(",")} profile=private,domain enable=yes | Out-Null"
            )
            appendLine(
                "netsh advfirewall firewall add rule name=$RULE_TCP dir=in action=allow protocol=TCP " +
                    "localport=$TCP_PORT profile=private,domain enable=yes | Out-Null"
            )
        }
        // The script never touches the disk: what runs elevated is fixed at the
        // moment it is handed over. The Base64 alphabet has no quotes, so the
        // value cannot leave the PowerShell string it is put in.
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        val launch = "Start-Process -FilePath powershell -Verb RunAs -WindowStyle Hidden -Wait " +
            "-ArgumentList @('-NoProfile','-NonInteractive','-EncodedCommand','$encoded')"
        ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", launch)
            .redirectErrorStream(true).start().waitFor()
    }
}
