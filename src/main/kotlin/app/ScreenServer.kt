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
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.Socket

/*
 * Module: app/transmitter
 *
 * Wires the transmitter together: listening (core LanListener), who gets
 * in (core WfssAccept plus the questions of the settings), one session at a
 * time (core WfssTransmitter), and the platform pieces behind their
 * interfaces: the picture (WfssVideoSource), the sound (WFAS server), the
 * input (InputBackend), the announcement (Advertiser). It holds no state
 * that outlives a run, and writes nothing.
 */

/** What the transmitter is doing, with the timings of the local pipeline when there are any. */
class Stats(val live: WfssLive, val times: PipelineTimes?) {
    val fps: Double get() = live.fps.toDouble()
    val mbps: Double get() = live.sentBps / 1_000_000.0
}

/** A device that never paired is asking to watch this screen. */
class WatchRequest(val name: String, val address: String, val sas: String)

/**
 * Audio served by a separate WFAS server: this program only announces where
 * it is. Its payload can never be negotiated, so it always stays PCM.
 */
private class ExternalAudio(
    override val port: Int,
    override val sampleRate: Int,
    override val channels: Int
) : WfssAudioOutput {
    override val opusAvailable = false
    override val generation = 0
    override val compressionFailed = false
    override fun servingPeer(address: InetAddress) = false
    override fun admit(address: InetAddress?) = Unit
    override fun beginSwitch() = 0
    override fun completeSwitch(encoding: Int, bitrate: Long, payloadChannels: Int) = Unit
    override fun protectAgainstLoss(on: Boolean) = Unit
    override fun clock(): LongArray? = null
}

/**
 * Lets events through at the pace a person reads. Some lines are caused by
 * whoever connects: they must not be able to bury the rest of the list or
 * to keep the window busy drawing it.
 */
private class EventLimiter(private val out: (String) -> Unit) {

    private var windowAt = 0L
    private var shown = 0
    private var held = 0

    @Synchronized
    fun say(message: String) {
        val now = System.currentTimeMillis()
        if (now - windowAt >= WINDOW_MS) {
            if (held > 0) out("($held more lines in that second were not shown)")
            windowAt = now
            shown = 0
            held = 0
        }
        if (shown < PER_WINDOW) {
            shown++
            out(message)
        } else {
            held++
        }
    }

    private companion object {
        const val WINDOW_MS = 1_000L
        const val PER_WINDOW = 40
    }
}

/**
 * The transmitter side of this PC: it listens on the control port, opens
 * one WFSS v1 session at a time and feeds it with the screen and the sound.
 *
 * Who gets in:
 *  - only addresses of the local network, and only on the addresses this PC
 *    has there: the port is never opened on anything else;
 *  - paired devices, which prove who they are;
 *  - devices that never paired only to watch, and only as the settings say:
 *    after a yes from the person at this PC, never, or always. Never while
 *    a pairing PIN is on this screen, and a paired device takes their place.
 *
 * Nothing about a session is recorded anywhere.
 */
class ScreenServer(
    private val opt: Options,
    onEvent: (String) -> Unit,
    private val onStats: (Stats?) -> Unit = {},
    private val onClient: (String?) -> Unit = {},
    private val trust: () -> WfssAccept.Trust? = { null },
    private val pairing: () -> PairingWindow? = { null },
    private val onSas: (String) -> Unit = {},
    private val onInput: (Boolean) -> Unit = {},
    private val approve: (DeviceRequest) -> Boolean = { false },
    private val approveWatch: (WatchRequest) -> Boolean = { false }
) {

    private val limiter = EventLimiter(onEvent)
    private val onEvent: (String) -> Unit = { limiter.say(it) }

    @Volatile
    private var running = false

    // Everything start() and prepare() bring up. A component is only kept
    // while the server runs, and stop() takes them all at once: one that
    // finishes starting after Stop was pressed is stopped on the spot.
    private val stateLock = Any()
    private var listener: LanListener? = null
    private var thread: Thread? = null
    private var audio: WfasServer? = null
    private var audioOutput: WfssAudioOutput? = null
    private var beacon: WfasBeacon? = null
    private var advertiser: Advertiser? = null
    private var announceOn: List<LocalAddress> = emptyList()

    @Volatile
    private var wayland: WaylandSession? = null

    private var codecs = 0
    private var preferredCodec = Wfss.CODEC_H264
    private val encoderNames = HashMap<Int, String>()

    // A monitor with wait/notify: only java.lang.Object has them.
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val sessionLock = java.lang.Object()
    private var current: WfssTransmitter? = null
    private var currentSocket: Socket? = null
    private var currentVerified = false
    private var currentKey: ByteArray? = null

    // Places for connections still in their opening: bounded, fair, never held forever (see WfssOpenings).
    private val openings = WfssOpenings()
    private val failed = HashMap<String, Long>()

    private val promptLock = Any()
    private var prompting = false
    private val turnedAway = HashMap<String, Long>()
    private var quietUntil = 0L
    private var refusals = 0

    val isRunning: Boolean get() = running

    /** True while a device that never paired is watching, or about to. */
    val unpairedViewer: Boolean
        get() = synchronized(sessionLock) { (current != null || currentSocket != null) && !currentVerified }

    fun start() {
        if (running) return
        Ff.quiet()

        val addresses = localAddresses()
        val chosen = when (opt.linkMode) {
            LINK_USB -> addresses.firstOrNull { it.kind == LinkKind.USB }
                ?: run {
                    onEvent("cable only mode, but no USB link found.")
                    onEvent("plug the phone in and turn on Settings > Hotspot and tethering > USB tethering")
                    return
                }
            LINK_WIFI -> addresses.firstOrNull { it.kind == LinkKind.NORMAL }
                ?: run {
                    onEvent("Wi-Fi only mode, but no normal network interface found")
                    return
                }
            else -> null
        }

        val only = try {
            chosen?.let { Lan.require(it.address) }
        } catch (e: Exception) {
            onEvent("cannot listen on ${chosen?.address}: ${e.message}")
            return
        }
        val made = LanListener(opt.port, only, DesktopLinks.rule, onEvent)
        if (!made.start()) return
        synchronized(stateLock) {
            listener = made
            running = true
        }

        if (chosen != null) {
            onEvent("listening only on ${chosen.address}:${opt.port}   ${chosen.label.ifEmpty { "Wi-Fi" }}")
        } else {
            onEvent("listening on port ${opt.port}, on the addresses of the local network and nowhere else")
            addresses.forEach {
                onEvent("  ${it.address}:${opt.port}" + if (it.label.isEmpty()) "" else "   ${it.label}")
            }
            if (addresses.isEmpty()) {
                onEvent("  this PC has no address of a local network right now: nothing can reach it until it joins one")
            } else if (addresses.none { it.kind == LinkKind.USB }) {
                onEvent("  no USB link: turn on USB tethering on the phone to use the cable")
            }
        }
        onEvent(
            when (opt.watch) {
                WATCH_PAIRED -> "who may watch: paired devices only"
                WATCH_OPEN -> "who may watch: ANYONE on the local network, without asking. Change it in the settings if that is not what you want."
                else -> "who may watch: paired devices, and anyone else only after you say yes here"
            }
        )

        announceOn = if (chosen != null) listOf(chosen) else addresses.filter { it.kind != LinkKind.VIRTUAL }

        thread = Thread {
            try {
                prepare()
                acceptLoop(made)
            } catch (e: Throwable) {
                if (running) onEvent("the server stopped: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                // Only this run is stopped: a Start pressed meanwhile has its own listener.
                if (running && synchronized(stateLock) { listener === made }) stop()
            }
        }.also {
            it.isDaemon = true
            it.name = "screen-server"
            it.start()
        }
    }

    /** Keeps a component that just came up, or tells the caller to shut it: the server may have been stopped meanwhile. */
    private inline fun keep(store: () -> Unit): Boolean = synchronized(stateLock) {
        if (running) {
            store()
            true
        } else {
            false
        }
    }

    /**
     * Everything that can take a while or ask the user something: finding
     * an encoder that works, the dialog of a Wayland desktop, the sound.
     */
    private fun prepare() {
        if (opt.video) {
            if (LinuxDesktop.isLinux) {
                // The only way to the screen of a Linux desktop: the portal of
                // the Wayland session, through the desktop's own dialog.
                onEvent("capture: ${LinuxDesktop.describe()}")
                val portal = WaylandSession.open(opt.input, onEvent) { running }
                if (portal != null && !keep { wayland = portal }) {
                    runCatching { portal.close() }
                    return
                }
                if (!running) return
                if (portal == null) {
                    onEvent("no picture for this run: the screen was not shared. Press Stop and Start to ask again.")
                } else if (opt.input && !portal.canControl) {
                    onEvent("wayland: mouse and keyboard were not allowed, paired devices can only watch")
                }
            }

            val h264 = Encoders.find(opt, false, onEvent)
            val h265 = Encoders.find(opt, true, onEvent)
            if (h264 != null) {
                codecs = codecs or Wfss.codecBit(Wfss.CODEC_H264)
                encoderNames[Wfss.CODEC_H264] = h264
            }
            if (h265 != null) {
                codecs = codecs or Wfss.codecBit(Wfss.CODEC_H265)
                encoderNames[Wfss.CODEC_H265] = h265
            }
            preferredCodec = if (opt.hevc && h265 != null) Wfss.CODEC_H265 else Wfss.CODEC_H264
            when {
                codecs == 0 -> onEvent("no working video encoder on this machine: no picture can be sent")
                opt.hevc && h265 == null -> onEvent("no working H.265 encoder here: H.264 with $h264")
                else -> onEvent("encoders: H.264 ${h264 ?: "none"}, H.265 ${h265 ?: "none"}")
            }
            val p = opt.prefs()
            onEvent("profile ${p.profile.label}: ${p.profile.hint}")
        } else {
            onEvent("the picture is turned off: this PC only takes commands")
        }
        if (!running) return

        if (opt.audioPort > 0) {
            if (opt.audioInternal) {
                val opus = opt.opusAllowed && opt.audioRate == 48000 && FfOpusEncoder.available()
                // What this PC plays (native engine), or the virtual cable the person chose (legacy).
                val cable = opt.audioCapture == CAPTURE_CABLE
                if (cable) {
                    onEvent("audio: from the output \"${VirtualCable.device(opt)}\" only (virtual cable mode): programs heard are those playing to it")
                }
                val wfas = WfasServer(
                    port = opt.audioPort,
                    sampleRate = opt.audioRate,
                    channels = opt.audioChannels,
                    source = if (cable) VirtualCable.source(opt) else EngineAudioSource(opt.audioRate, opt.audioChannels, opt.audioMuteLocal),
                    onEvent = onEvent,
                    quietHint = when {
                        cable -> "Nothing comes through the virtual cable: send a program's sound to \"${VirtualCable.playTo(opt)}\"."
                        opt.audioMuteLocal ->
                            "The PC output is muted for the stream, and on some drivers that silences the loopback too: try turning the mute off."
                        else -> "Play something on the PC to check."
                    },
                    encoderFactory = if (opus) ({ FfOpusEncoder() }) else null,
                    // Unless the person opened it to WiFi Audio Streaming
                    // clients, only the receiver of a session that asked for
                    // the sound is served, and only while that session lasts.
                    restricted = !opt.audioOpen,
                    links = DesktopLinks.rule
                )
                if (wfas.start()) {
                    val output = WfasOutput(wfas, opt.audioPort, opt.audioRate, opt.audioChannels)
                    if (!keep { audio = wfas; audioOutput = output }) {
                        runCatching { wfas.stop() }
                        return
                    }
                    onEvent(
                        if (opt.audioOpen) {
                            "audio: open to every WFAS client of the local network, as you chose. It is not encrypted."
                        } else {
                            "audio: only the receiver of the running session is served. WFAS v2 without a key is not encrypted."
                        }
                    )
                    if (!opus && opt.opusAllowed) onEvent("audio: Opus is not available here, the payload stays PCM")
                    // The beacon tells WiFi Audio Streaming clients where to connect:
                    // it only makes sense when they are welcome.
                    if (opt.audioOpen) {
                        val made = WfasBeacon(
                            name = "${deviceName(opt)}-WFSS",
                            port = opt.audioPort,
                            sampleRate = opt.audioRate,
                            channels = opt.audioChannels,
                            onEvent = onEvent
                        )
                        made.start()
                        if (!keep { beacon = made }) {
                            runCatching { made.stop() }
                            return
                        }
                    }
                } else {
                    onEvent("audio: off for this run")
                }
            } else {
                val output = ExternalAudio(opt.audioPort, opt.audioRate, opt.audioChannels)
                if (!keep { audioOutput = output }) return
                onEvent("WFAS v2 audio announced on ${opt.audioPort}: start 'wfas --server --port ${opt.audioPort}'")
            }
        }

        announce()
    }

    /** Announces this PC with mDNS. Registering can take seconds: if Stop comes in between, the announcement is withdrawn. */
    private fun announce() {
        if (!opt.mdns || !running) return
        if (synchronized(stateLock) { advertiser != null }) return
        val made = Advertiser(opt, onEvent)
        made.start(announceOn)
        val kept = synchronized(stateLock) {
            if (running && advertiser == null && !sessionOpen()) {
                advertiser = made
                true
            } else {
                false
            }
        }
        if (!kept) runCatching { made.stop() }
    }

    private fun silence() {
        val was = synchronized(stateLock) {
            val held = advertiser
            advertiser = null
            held
        }
        runCatching { was?.stop() }
    }

    private fun sessionOpen(): Boolean = synchronized(sessionLock) { current != null || currentSocket != null }

    private fun acceptLoop(from: LanListener) {
        while (running) {
            val client = from.accept() ?: break

            val peer = client.inetAddress
            val into = client.localAddress
            if (!Lan.isLocal(peer) || into == null || !Lan.isLocal(into)) {
                // Not the local network: closed without a word, and without a line in the log.
                runCatching { client.close() }
                continue
            }

            val key = peer.hostAddress ?: ""
            val ticket = openings.admit(key, client)
            if (ticket == null) {
                runCatching { client.close() }
                continue
            }

            Thread {
                try {
                    open(client, ticket)
                } catch (e: Throwable) {
                    if (running) complain(key, e.message ?: e.javaClass.simpleName)
                } finally {
                    // Idempotent: the place is given back whatever path the opening took.
                    ticket.done()
                    runCatching { client.close() }
                }
            }.also {
                it.isDaemon = true
                it.name = "screen-session"
                it.start()
            }
        }
    }

    /** A connection that went wrong before a session opened. One line per address every few seconds, whatever it keeps trying. */
    private fun complain(who: String, message: String) {
        val now = System.currentTimeMillis()
        val tell = synchronized(failed) {
            if (failed.size > 64) failed.entries.removeIf { now - it.value > COMPLAINT_GAP_MS }
            if (failed.size > 64) failed.clear()
            val last = failed[who]
            if (last != null && now - last < COMPLAINT_GAP_MS) {
                false
            } else {
                failed[who] = now
                true
            }
        }
        if (tell) onEvent("$who: $message")
    }

    private fun refuse(link: WfssLink, code: Int, text: String) {
        runCatching { link.channel.send(WfssBye(code, text).encode()) }
        link.wipe()
    }

    /**
     * A paired device arrives while one that never paired is watching: the
     * paired one comes first. True when the place is free afterwards.
     */
    private fun makeRoom(): Boolean = synchronized(sessionLock) {
        if (current == null && currentSocket == null) return true
        if (currentVerified) return false
        onEvent("a paired device connected: the unpaired viewer is disconnected")
        val active = current
        if (active != null) runCatching { active.stop("a paired device took its place") } else runCatching { currentSocket?.close() }
        val deadline = System.currentTimeMillis() + MAKE_ROOM_MS
        while ((current != null || currentSocket != null) && System.currentTimeMillis() < deadline) {
            sessionLock.wait(100)
        }
        current == null && currentSocket == null
    }

    /** From the first byte to an open session. Several of these may run at once; only one becomes the session. */
    private fun open(client: Socket, ticket: WfssOpenings.Ticket) {
        val from = client.inetAddress
        val who = from.hostAddress ?: "?"
        val link: WfssLink
        try {
            client.tcpNoDelay = true
            client.soTimeout = GREETING_TIMEOUT_MS

            val input = BufferedInputStream(client.getInputStream(), 16 * 1024)
            WfssPreamble.send(client.getOutputStream())
            WfssPreamble.receive(input, fromTransmitter = false)

            val window = pairing()
            link = WfssAccept.accept(
                socket = client,
                input = input,
                trust = trust(),
                pairing = window,
                name = deviceName(opt),
                // Nobody watches without pairing while a PIN is on this
                // screen: it would be handing them the PIN.
                allowUnverified = opt.watch != WATCH_PAIRED && window == null,
                onSas = onSas,
                approve = approve,
                deadline = ticket.clock
            )
            ticket.handshakeDone()

            if (sessionOpen() && !(link.verified && makeRoom())) {
                refuse(link, Wfss.BYE_BUSY, "this PC is already streaming to another device")
                onEvent("$who (${link.peerName}) turned away: already streaming to another device")
                return
            }

            if (!link.verified && pairing() != null) {
                refuse(link, Wfss.BYE_REFUSED, "a pairing is in progress: try again in a moment")
                return
            }

            if (!link.verified && opt.watch == WATCH_ASK) {
                // One question at a time, none for a minute to an address
                // that was just told no, and after every no a pause for
                // everybody that grows: nobody on the network can keep a
                // dialog bouncing on this screen, whatever addresses it uses.
                val now = System.currentTimeMillis()
                val ask = synchronized(promptLock) {
                    turnedAway.entries.removeIf { it.value < now }
                    if (prompting || now < quietUntil || turnedAway.containsKey(who)) {
                        false
                    } else {
                        prompting = true
                        true
                    }
                }
                if (!ask) {
                    refuse(link, Wfss.BYE_REFUSED, "watching was not allowed")
                    return
                }
                onEvent("${link.peerName} at $who asks to watch without pairing: waiting for your answer")
                ticket.waitingForPerson(true)
                val allowed = try {
                    runCatching { approveWatch(WatchRequest(link.peerName, who, link.sas)) }.getOrDefault(false)
                } finally {
                    ticket.waitingForPerson(false)
                    synchronized(promptLock) { prompting = false }
                }
                if (!allowed || !running) {
                    synchronized(promptLock) {
                        val at = System.currentTimeMillis()
                        if (turnedAway.size >= MAX_TURNED_AWAY) turnedAway.clear()
                        turnedAway[who] = at + TURNED_AWAY_MS
                        refusals = minOf(refusals + 1, 5)
                        quietUntil = at + minOf(TURNED_AWAY_MS, QUIET_AFTER_NO_MS shl (refusals - 1))
                    }
                    refuse(link, Wfss.BYE_REFUSED, "watching was not allowed")
                    onEvent("${link.peerName} at $who was not allowed to watch")
                    return
                }
                synchronized(promptLock) { refusals = 0 }
            }
        } finally {
            ticket.done()
        }

        val mine = synchronized(sessionLock) {
            if (current != null || currentSocket != null || !running) {
                false
            } else {
                currentSocket = client
                currentVerified = link.verified
                currentKey = link.peerKey
                true
            }
        }
        if (!mine) {
            refuse(link, Wfss.BYE_BUSY, "this PC is already streaming to another device")
            return
        }

        try {
            session(client, link)
        } finally {
            synchronized(sessionLock) {
                current = null
                currentSocket = null
                currentVerified = false
                currentKey = null
                sessionLock.notifyAll()
            }
        }
    }

    private fun session(client: Socket, link: WfssLink) {
        val from = client.inetAddress
        val who = from.hostAddress ?: "?"
        // A paired device goes by the name it had when it paired, not the one
        // it declares now: another paired device cannot pass for it (B1).
        val name = link.peerKey?.takeIf { link.verified }?.let { trust()?.devices?.find(it)?.name } ?: link.peerName
        val local = describeLocal(client.localAddress?.hostAddress)
        val via = when (local?.kind) {
            LinkKind.USB -> "  over the USB cable"
            LinkKind.VIRTUAL -> "  over a virtual adapter"
            else -> ""
        }
        onEvent(
            "client connected: $name at $who$via, " +
                if (link.verified) {
                    "paired"
                } else {
                    "NOT paired: it can watch, it cannot control. Code ${link.sas.chunked(3).joinToString(" ")}: " +
                        "that device shows the same number unless someone is in the middle"
                }
        )
        silence()
        if (opt.mdns) onEvent("mDNS: no longer announcing, this PC is taken")
        if (local?.kind != LinkKind.USB && localAddresses().any { it.kind == LinkKind.USB }) {
            onEvent("  a USB cable is available: connect to that address for more bandwidth")
        }
        onClient(if (link.verified) "$name  $who" else "$name  $who  (not paired)")

        var source: WfssVideoSource? = null
        var injector: InputInjector? = null
        val portal = wayland

        val canInject = when {
            !opt.input -> false
            // On Linux control only exists through the portal, as the person allowed it there.
            LinuxDesktop.isLinux -> portal?.canControl == true
            else -> !java.awt.GraphicsEnvironment.isHeadless()
        }

        val listener = object : WfssTransmitter.Listener {
            override fun event(message: String) = onEvent(message)

            override fun live(snapshot: WfssLive) {
                onStats(Stats(snapshot, (source as? DesktopVideoSource)?.times))
            }

            override fun input(message: InputMessage) {
                val target = injector ?: return
                try {
                    target.apply(message)
                } catch (e: WssProtocolException) {
                    throw e
                } catch (e: Exception) {
                    onEvent("input: ${message.javaClass.simpleName} skipped: ${e.message}")
                }
            }

            override fun inputActive(active: Boolean) {
                if (active) {
                    // The transmitter only says this on a verified session; checked here once more.
                    if (!link.verified) return
                    val backend: InputBackend = when {
                        portal != null -> PortalBackend(portal)
                        LinuxDesktop.isLinux -> return
                        else -> RobotBackend(opt.display)
                    }
                    val made = InputInjector(onEvent, backend)
                    if (!made.available) {
                        made.shutdown()
                        onEvent("input: no display available, remote control not active")
                        return
                    }
                    made.forgetRateWindow()
                    injector = made
                    onEvent("input: $name may control ${made.description}")
                    onInput(true)
                } else {
                    injector?.shutdown()
                    injector = null
                    onInput(false)
                }
            }
        }

        val video: ((Int) -> WfssVideoSource?)? = if (opt.video && codecs != 0) {
            { codec ->
                val made = openSource(codec)
                source = made
                made
            }
        } else {
            null
        }

        val transmitter = WfssTransmitter(
            client,
            link,
            WfssTransmitter.Setup(
                name = deviceName(opt),
                prefs = opt.prefs(),
                codecs = codecs,
                preferredCodec = preferredCodec,
                video = video,
                audio = synchronized(stateLock) { audioOutput },
                inputAllowed = canInject && link.verified,
                opusAllowed = opt.opusAllowed
            ),
            listener
        )
        synchronized(sessionLock) { current = transmitter }

        try {
            val reason = if (running) transmitter.run() else "the server was stopped"
            if (running) onEvent("session ended: $reason")
        } finally {
            runCatching { injector?.shutdown() }
            injector = null
            runCatching { source?.stop() }
            source = null
            onInput(false)
            onClient(null)
            onStats(null)
            onEvent("client disconnected")
            synchronized(sessionLock) {
                current = null
                currentSocket = null
                currentVerified = false
                currentKey = null
                sessionLock.notifyAll()
            }
            announce()
        }
    }

    /**
     * The picture for one session: the graphics card route when it was
     * asked for and works, the normal one otherwise. On Linux the screen
     * only ever comes from the portal grant made at Start.
     */
    private fun openSource(codec: Int): WfssVideoSource? {
        val hevc = codec == Wfss.CODEC_H265
        return try {
            if (GpuSources.eligible(opt)) {
                GpuSources.open(opt, codec, onEvent)?.let { return it }
                onEvent("route: the graphics card route did not open, back to the normal one")
            } else if (opt.gpu) {
                onEvent("the graphics card route needs Windows: ignored")
            }

            val name = encoderNames[codec] ?: Encoders.find(opt, hevc, onEvent)
                ?: throw IllegalStateException("no working ${Wfss.codecName(codec)} encoder")

            val capture = if (LinuxDesktop.isLinux) {
                val portal = wayland ?: throw IllegalStateException("the screen was not shared at Start: press Stop and Start to ask again")
                if (!portal.alive) throw IllegalStateException("the desktop ended the screen sharing: press Stop and Start to ask again")
                portal.capture(opt.fps) ?: throw IllegalStateException("the Wayland screen did not start")
            } else {
                GrabberCapture.open(opt)
            }
            onEvent("capture ${capture.width}x${capture.height}  (${capture.label})")
            DesktopVideoSource(opt, codec, capture, name, onEvent)
        } catch (e: Throwable) {
            onEvent("capture failed: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    /** Ends the running session if it belongs to this device: a device removed from the paired ones is out at once. */
    fun dropDevice(publicKey: ByteArray) {
        val (active, socket) = synchronized(sessionLock) {
            if (currentKey?.contentEquals(publicKey) == true) Pair(current, currentSocket) else Pair(null, null)
        }
        if (active != null) runCatching { active.stop("this device is no longer paired") } else runCatching { socket?.close() }
    }

    /** Ends the session of a device that is watching without having paired. */
    fun dropUnpairedViewer(reason: String) {
        val (active, socket) = synchronized(sessionLock) {
            if ((current != null || currentSocket != null) && !currentVerified) Pair(current, currentSocket) else Pair(null, null)
        }
        if (active != null) runCatching { active.stop(reason) } else runCatching { socket?.close() }
    }

    fun stop() {
        class Held(
            val listener: LanListener?,
            val advertiser: Advertiser?,
            val beacon: WfasBeacon?,
            val audio: WfasServer?,
            val portal: WaylandSession?
        )

        val held = synchronized(stateLock) {
            if (!running) return
            running = false
            val all = Held(listener, advertiser, beacon, audio, wayland)
            listener = null
            advertiser = null
            beacon = null
            audio = null
            audioOutput = null
            wayland = null
            thread = null
            all
        }

        WaylandSession.cancelPending()
        runCatching { held.advertiser?.stop() }
        runCatching { held.listener?.close() }
        val (active, socket) = synchronized(sessionLock) { Pair(current, currentSocket) }
        runCatching { active?.stop("the transmitter was stopped") }
        runCatching { socket?.close() }
        runCatching { held.beacon?.stop() }
        runCatching { held.audio?.stop() }
        val portal = held.portal
        if (portal != null) {
            // Closing waits for the capture to let go of the stream: not on the caller's thread.
            Thread { runCatching { portal.close() } }.also {
                it.isDaemon = true
                it.name = "wayland-close"
                it.start()
            }
        }
        onClient(null)
        onStats(null)
        onEvent("server stopped")
    }

    companion object {
        private const val GREETING_TIMEOUT_MS = 8_000
        private const val TURNED_AWAY_MS = 60_000L
        private const val QUIET_AFTER_NO_MS = 5_000L
        private const val MAX_TURNED_AWAY = 256
        private const val COMPLAINT_GAP_MS = 10_000L
        private const val MAKE_ROOM_MS = 3_000L
    }
}
