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
    val pairCode = args.contains("--pair-code")
    val pairPin = args.contains("--pair-pin")

    val rest = ArrayList<String>()
    for (a in args) {
        when (a) {
            "--cli", "--gui", "--pair-code", "--pair-pin" -> Unit
            // The receiver by address of the previous protocol: a paired
            // device is found by its probes now, from the window.
            "--receive", "--pair", "--pin", "--unverified" -> {
                System.err.println("$a belongs to the previous protocol: pair and watch from the window")
                kotlin.system.exitProcess(1)
            }
            else -> rest.add(a)
        }
    }

    val windowed = wantsGui || (!wantsCli && rest.isEmpty())

    // Linux: Wayland or nothing. Checked before AWT, Compose or any network
    // code starts, so a refused run has touched nothing at all.
    if (LinuxDesktop.isLinux) {
        LinuxDesktop.refusal(windowed)?.let {
            System.err.println(it)
            kotlin.system.exitProcess(2)
        }
        if (windowed) {
            LinuxDesktop.prepareWindowing("wifi-screen-streaming")
            // The icon in the task bar: a desktop entry named as the application id.
            LinuxDesktop.installDesktopEntry("wifi-screen-streaming")
        } else {
            LinuxDesktop.prepareHeadless()
        }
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
            "warning: for the duration of a grant of control the other device can do everything you can do on this " +
                "computer, and what it does can remain after it ends. No desktop is proved for control yet (section 38 " +
                "of the specification)."
        )
    }
    AppDebug.apply(options.debugLog)

    val headless = GraphicsEnvironment.isHeadless()
    if (windowed) {
        if (headless) {
            // No silent fall back to a transmitter in the terminal: the person asked for a window.
            System.err.println("no display available: start with --cli to share from the terminal")
            kotlin.system.exitProcess(1)
        }
        startGui(options)
        return
    }

    runCli(options, if (pairPin) true else if (pairCode) false else null)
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

private const val PAIR_WAIT_MS = 120_000L

/**
 * Sharing from the terminal: the host, this screen, and the questions of
 * the host answered on the console. [pairWindow]: open a pairing window
 * with a PIN (true) or a code (false) at start.
 */
fun runCli(options: Options, pairWindow: Boolean?) {
    if (NativeLibrary.load("wfss_host") != null) {
        System.err.println("the protocol library could not be loaded")
        kotlin.system.exitProcess(1)
    }
    val key = try {
        DesktopArchive.key()
    } catch (e: Exception) {
        System.err.println("WFSS not started: ${e.message}")
        kotlin.system.exitProcess(1)
    }
    lateinit var server: ScreenServer
    lateinit var host: WfssHost
    var pairs: List<WfssPair> = emptyList()
    val ready = CountDownLatch(1)
    host = WfssHost { e ->
        when (e) {
            WfssEvent.Ready -> ready.countDown()
            is WfssEvent.Pairs -> pairs = e.pairs
            is WfssEvent.Window -> println(
                if (e.kind == Wfss.WINDOW_PIN) "pairing open for 120 s. PIN to type on the other device: ${e.text}"
                else "pairing open for 120 s. Code to type on the other device:\n  ${e.text}"
            )
            is WfssEvent.WindowClosed -> println("pairing window closed")
            is WfssEvent.Paired -> println("paired with ${e.name}" + if (e.guest) " (guest)" else "")
            is WfssEvent.Question -> Thread {
                val who = if (e.kind == Wfss.Q_PAIRING || e.kind == Wfss.Q_GUEST) "${e.name} (declared, not verified) from ${e.address}" else "${e.name} (code of the pair ${e.code})"
                when (e.kind) {
                    Wfss.Q_CONTROL -> {
                        println()
                        println("  For the duration of the control, ${e.name} can do everything you can do on this computer,")
                        println("  and what it does can remain even after you have stopped it (files, keys, settings).")
                        print("  type the 3 digits shown on ${e.name} to allow, Enter to refuse: ")
                        System.out.flush()
                        val typed = readlnOrNull()?.trim().orEmpty()
                        if (typed.length == 3 && typed.all { it.isDigit() }) host.controlYes(typed.toInt()) else host.controlNo()
                    }
                    else -> {
                        val what = when (e.kind) {
                            Wfss.Q_SCREEN -> "$who wants to watch this screen" + if (e.audio) " and hear the audio of this computer" else ""
                            Wfss.Q_GUEST -> "$who will be able to watch this screen for one session"
                            else -> "pair with $who?" + if (e.code.isNotEmpty()) " Code ${e.code}: the other device must show the same." else ""
                        }
                        host.answer(e.id, Console.ask(listOf("  $what"), "  allow? [y/N] ", PAIR_WAIT_MS))
                    }
                }
            }.apply { isDaemon = true }.start()
            is WfssEvent.Encoder -> server.onEncoder(e)
            is WfssEvent.Encode -> server.onEncode(e)
            is WfssEvent.Bitrate -> server.onBitrate(e.bps)
            is WfssEvent.AudioEncoder -> server.onAudioEncoder(e)
            is WfssEvent.Inject -> server.onInject(e)
            is WfssEvent.Portal -> server.onPortal(e)
            is WfssEvent.Viewers -> {
                server.onViewers(e.viewers)
                println("watching now: " + e.viewers.joinToString { it.name + if (it.admitted) "" else " (waiting)" }.ifEmpty { "nobody" })
            }
            is WfssEvent.Alarm -> println("ALARM: the keys of a pair were used elsewhere, or an archive went back in time: pair again")
            is WfssEvent.Notice -> println(e.text)
            is WfssEvent.Fatal -> println("WFSS stopped: ${e.text}")
            else -> Unit
        }
    }
    server = ScreenServer(options, host, onEvent = { println(it) }, onStats = { s ->
        if (s != null && options.stats) println("  ${s.width}x${s.height}  ${s.fps} fps  %.1f Mbps  ${s.encoder}".format(s.mbps))
    }, onControlled = { if (it) println("CONTROL GRANTED: the other device controls this PC") })
    val code = host.start(DesktopArchive.dir().path, key, deviceName(options), System.getProperty("user.home"))
    key.fill(0)
    if (code != WfssStart.OK) {
        System.err.println("WFSS not started: ${WfssStart.describe(code)}")
        kotlin.system.exitProcess(1)
    }
    ready.await()
    host.name(deviceName(options))
    host.settings(options.maxViewers, options.multicast, options.dscp, options.superBlocked, true)
    host.links(WfssHost.linksOf(Lan.localAddresses(DesktopLinks.rule)))
    println("${pairs.size} paired devices")
    server.start()
    if (pairWindow != null) host.openWindow(pairWindow)
    Runtime.getRuntime().addShutdownHook(Thread {
        server.stop()
        host.stop()
    })
    CountDownLatch(1).await()
}
