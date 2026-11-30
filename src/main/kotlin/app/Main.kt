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
import java.awt.GraphicsEnvironment
import java.util.concurrent.CountDownLatch

/*
 * Module: app/entry
 *
 * The start of the program: the Linux gate first (Wayland or nothing),
 * then the window, the terminal transmitter or the terminal receiver.
 * Questions in the terminal are answered by what is typed after them, and
 * no answer in time is a no.
 */

fun main(args: Array<String>) {
    val wantsCli = args.contains("--cli")
    val wantsGui = args.contains("--gui")
    val wantsPair = args.contains("--pair")
    val wantsUnverified = args.contains("--unverified")

    var receiveFrom: String? = null
    var pin: String? = null
    val rest = ArrayList<String>()
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--cli", "--gui", "--pair", "--unverified" -> Unit
            "--receive" -> {
                receiveFrom = args.getOrNull(i + 1)
                i++
            }
            "--pin" -> {
                // Still accepted, but every user of this computer sees the command line (ps) and the shell keeps it.
                pin = args.getOrNull(i + 1)
                System.err.println("--pin is visible to other users and stays in the shell history: --pair asks for it instead")
                i++
            }
            else -> rest.add(a)
        }
        i++
    }

    val receiving = args.contains("--receive")
    val windowed = receiving || wantsGui || (!wantsCli && rest.isEmpty())

    // Linux: Wayland or nothing. Checked before AWT, Compose or any network
    // code starts, so a refused run has touched nothing at all.
    if (LinuxDesktop.isLinux) {
        LinuxDesktop.refusal(windowed)?.let {
            System.err.println(it)
            kotlin.system.exitProcess(2)
        }
        if (windowed) LinuxDesktop.prepareWindowing("wifi-screen-streaming") else LinuxDesktop.prepareHeadless()
    }

    val options = try {
        parse(rest.toTypedArray(), Config.load())
    } catch (e: Exception) {
        System.err.println(e.message)
        usage()
        kotlin.system.exitProcess(1)
    }
    DesktopLinks.listenOn = options.listenOn
    // Remote control asked on the command line: the same warning the window shows, on the console.
    if (args.any { it == "--input" || it == "--control" }) {
        System.err.println(
            "warning: remote control is an experimental feature, not security audited, here for convenience. " +
                "Do not use it on a public network or on a local network you do not trust completely. " +
                "To send commands to another device, KDE Connect is the better choice."
        )
    }
    AppDebug.apply(options.debugLog)

    val headless = GraphicsEnvironment.isHeadless()

    if (receiving) {
        if (receiveFrom.isNullOrBlank()) {
            System.err.println("--receive needs the address of the transmitter")
            kotlin.system.exitProcess(1)
        }
        if (headless) {
            System.err.println("receiving needs a display to show the picture on")
            kotlin.system.exitProcess(1)
        }
        LinuxDesktop.verifyToolkit(systemTitleBar = options.titleBar == TITLE_BAR_SYSTEM)?.let {
            System.err.println(it)
            kotlin.system.exitProcess(2)
        }
        runReceive(options, receiveFrom, pin, wantsPair, wantsUnverified)
        return
    }

    if (windowed) {
        if (headless) {
            // No silent fall back to a transmitter in the terminal: the person asked for a window.
            System.err.println("no display available: start with --cli for the transmitter in the terminal")
            kotlin.system.exitProcess(1)
        }
        startGui(options)
        return
    }

    runCli(options, wantsPair)
}

/**
 * Questions on the terminal. The lines that describe a request and the
 * question itself are printed as one block and answered by what is typed
 * after them, never by something typed earlier for another question. No
 * answer in time is a no.
 */
private object Console {

    private val typed = java.util.concurrent.LinkedBlockingQueue<String>()
    private val turn = Any()
    private var reading = false

    private fun listen() {
        if (reading) return
        reading = true
        Thread {
            while (true) {
                val line = readlnOrNull() ?: break
                typed.offer(line.trim())
            }
        }.also {
            it.isDaemon = true
            it.name = "console"
            it.start()
        }
    }

    fun ask(lines: List<String>, question: String, waitMs: Long): Boolean = synchronized(turn) {
        listen()
        typed.clear()
        println()
        lines.forEach { println(it) }
        print(question)
        System.out.flush()
        val answer = typed.poll(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (answer == null) println("\n  no answer: refused")
        answer != null && (answer.equals("y", true) || answer.equals("yes", true))
    }
}

private const val WATCH_WAIT_MS = 45_000L
private const val PAIR_WAIT_MS = 120_000L

fun runCli(options: Options, wantsPair: Boolean) {
    var trust: WfssAccept.Trust? = null
    var window: PairingWindow? = null

    // The identity of this PC is only created when pairing is really wanted.
    if (options.input || wantsPair || Config.identityFile().isFile) {
        val identity = WssIdentity.loadOrCreate(Config.identityFile(), DesktopVault.current)
        val devices = WssDevices(Config.devicesFile())
        trust = WfssAccept.Trust(identity, devices)
        println("fingerprint of this PC: ${identity.fingerprint}")
        if (wantsPair || (options.input && devices.isEmpty())) {
            window = PairingWindow()
            println("pairing open for ${window.secondsLeft} s")
            println("  PIN to type on the other device: ${window.display}")
        } else {
            println("${devices.all().size} paired devices (use --pair to add more)")
        }
    }

    var ticks = 0
    val server = ScreenServer(
        options,
        trust = { trust },
        pairing = { window?.takeIf { it.isOpen } },
        onSas = { sas ->
            println()
            println("  the PIN was accepted.")
            println("  verification code: ${sas.chunked(3).joinToString(" ")}")
            println("  the other device is showing a number: it must be the same one.")
        },
        approve = { request ->
            val ok = Console.ask(
                listOf(
                    "  device:       ${request.name}",
                    "  fingerprint:  ${request.fingerprint}",
                    "  code:         ${request.sas.chunked(3).joinToString(" ")}"
                ),
                "  pair with it? [y/N] ",
                PAIR_WAIT_MS
            )
            if (ok) window?.close()
            ok
        },
        approveWatch = { request ->
            Console.ask(
                listOf(
                    "  ${request.name} at ${request.address} never paired and asks to WATCH this screen.",
                    "  code: ${request.sas.chunked(3).joinToString(" ")}  (the same number must be on that device)"
                ),
                "  let it watch? [y/N] ",
                WATCH_WAIT_MS
            )
        },
        onEvent = { println(it) },
        onStats = { s ->
            if (s != null && options.stats && ++ticks % 5 == 0) {
                val l = s.live
                println(
                    "  ${l.width}x${l.height}  ${l.fps} fps  %.1f Mbps sent  estimate %.1f Mbps  loss %.1f%%  rtt ${l.rttMs} ms  ${l.frames} frames  ${l.dropped} dropped"
                        .format(l.sentBps / 1_000_000.0, l.estimate / 1_000_000.0, l.lossPermille / 10.0) +
                        (if (l.starved) "  NETWORK TOO SLOW for the fixed settings" else "") +
                        (if (l.paused) "  paused" else "")
                )
                s.times?.let { println("             capture %.1f ms   convert %.1f ms   encode %.1f ms".format(it.grab, it.convert, it.encode)) }
            }
        }
    )

    server.start()
    if (!server.isRunning) kotlin.system.exitProcess(1)

    Runtime.getRuntime().addShutdownHook(Thread { server.stop() })
    CountDownLatch(1).await()
}

/** Text mode receiver: the picture opens in its own window, the rest stays in the terminal. */
fun runReceive(options: Options, target: String, given: String?, pair: Boolean, unverified: Boolean) {
    val address = target.substringBeforeLast(':', target).let { if (target.count { c -> c == ':' } == 1) it else target }
    val port = if (target.count { it == ':' } == 1) target.substringAfterLast(':').toIntOrNull() ?: options.port else options.port

    if (Lan.parse(address) == null || !Lan.isLocal(Lan.parse(address))) {
        System.err.println("\"$address\" is not a numeric address of the local network: this program connects nowhere else")
        kotlin.system.exitProcess(1)
    }

    // The PIN is typed, not passed: nothing of it is echoed or kept by the shell.
    val pin = given ?: if (pair) readPin() else null
    if (pair && pin.isNullOrBlank()) {
        System.err.println("no PIN typed: nothing done")
        kotlin.system.exitProcess(1)
    }

    var identity: WssIdentity? = null
    var transmitters: WssDevices? = null
    if (!pin.isNullOrBlank() || Config.identityFile().isFile) {
        identity = WssIdentity.loadOrCreate(Config.identityFile(), DesktopVault.current)
        transmitters = WssDevices(Config.transmittersFile())
    }

    val done = CountDownLatch(1)
    var wasConnected = false
    val client = ScreenClient(
        options,
        identity = { identity },
        transmitters = { transmitters },
        ui = object : ScreenClient.Ui {
            override fun event(message: String) = println(message)

            override fun confirmSas(sas: String, name: String): Boolean = Console.ask(
                listOf("  verification code: ${sas.chunked(3).joinToString(" ")}"),
                "  is the same number on the transmitter? [y/N] ",
                PAIR_WAIT_MS
            )

            override fun connected(name: String?, verified: Boolean) {
                if (name != null) wasConnected = true else done.countDown()
            }

            private var views = 0

            // The status line every five seconds, like the transmitter's statistics.
            override fun view(text: String) {
                if (options.stats && ++views % 5 == 0) println("  $text")
            }

            override fun paired() = Unit

            override fun refused(why: String, fingerprint: String?, suspicious: Boolean) {
                if (suspicious) System.err.println("NOT CONNECTED, possible impersonation: someone may be answering in place of a paired transmitter.")
                System.err.println("not connected: $why")
                fingerprint?.let { System.err.println("identity that answered: $it") }
                System.err.println("to be sure, pair with --pair; to watch it without verification, add --unverified")
            }
        }
    )
    Runtime.getRuntime().addShutdownHook(Thread { client.disconnect() })
    client.connect(
        address, port, pin?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() },
        if (unverified) ScreenClient.Intent.UNVERIFIED else ScreenClient.Intent.PAIRED
    )
    done.await()
    kotlin.system.exitProcess(if (wasConnected) 0 else 1)
}

/** Reads the PIN from the terminal without showing it. */
private fun readPin(): String? {
    val console = System.console()
    if (console == null) {
        System.err.println("--pair needs a terminal to type the PIN in")
        return null
    }
    val typed = console.readPassword("PIN shown on the transmitter: ") ?: return null
    val pin = String(typed).filter { it.isDigit() }
    java.util.Arrays.fill(typed, '\u0000')
    return pin.ifEmpty { null }
}
