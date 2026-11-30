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
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceListener

/*
 * Module: app/receiver
 *
 * The receiver side: Finder lists announced transmitters while the Receive
 * page is open, ScreenClient opens one session (core WfssConnect and
 * WfssReceiver) and connects it to the viewer window, the decoder and the
 * speakers through their interfaces. Only the key of a transmitter the
 * person paired with is ever stored.
 */

/** A transmitter seen on the local network. */
data class FoundTransmitter(val name: String, val address: String, val port: Int)

/**
 * Listens for transmitters announcing themselves with mDNS. It only runs
 * while the Watch page is open, only on the interfaces of the local
 * network, and what it hears is kept in memory until it stops.
 */
class Finder(private val onChange: (List<FoundTransmitter>) -> Unit) {

    private val instances = ArrayList<JmDNS>()
    private val found = LinkedHashMap<String, FoundTransmitter>()

    @Volatile
    private var running = false

    fun start(ownName: String, ownPort: Int) {
        if (running) return
        running = true
        Thread {
            val mine = localAddresses().map { it.address }.toSet()
            for (local in localAddresses().filter { it.kind != LinkKind.VIRTUAL }) {
                if (!running) break
                runCatching {
                    val jmdns = JmDNS.create(Lan.require(local.address), "wfss-finder")
                    synchronized(instances) { instances.add(jmdns) }
                    jmdns.addServiceListener(SERVICE_TYPE, object : ServiceListener {
                        override fun serviceAdded(event: ServiceEvent) {
                            runCatching { jmdns.requestServiceInfo(event.type, event.name, 1500) }
                        }

                        override fun serviceRemoved(event: ServiceEvent) {
                            val gone = WssText.clean(event.name)
                            synchronized(found) { found.entries.removeIf { it.value.name == gone } }
                            publish()
                        }

                        override fun serviceResolved(event: ServiceEvent) {
                            val info = event.info ?: return
                            for (address in info.inet4Addresses) {
                                // Only literal addresses of the local network are ever listed.
                                if (!Lan.isLocal(address)) continue
                                val text = address.hostAddress ?: continue
                                if (text in mine && info.port == ownPort) continue
                                if (info.port !in 1..65535) continue
                                // What is announced is somebody else's text: cleaned before it is shown.
                                val label = WssText.clean(runCatching { info.getPropertyString("name") }.getOrNull())
                                    .ifBlank { WssText.clean(event.name) }.ifBlank { text }
                                synchronized(found) {
                                    val key = "$text:${info.port}"
                                    // Anyone on the network can announce as many as it likes: the list has an end.
                                    if (found.size < MAX_FOUND || found.containsKey(key)) {
                                        found[key] = FoundTransmitter(label, text, info.port)
                                    }
                                }
                            }
                            publish()
                        }
                    })
                }
            }
        }.also {
            it.isDaemon = true
            it.name = "wfss-finder"
            it.start()
        }
    }

    private fun publish() {
        if (!running) return
        onChange(synchronized(found) { found.values.sortedBy { it.name.lowercase() } })
    }

    private companion object {
        const val MAX_FOUND = 64
    }

    fun stop() {
        running = false
        val all = synchronized(instances) {
            val copy = ArrayList(instances)
            instances.clear()
            copy
        }
        synchronized(found) { found.clear() }
        Thread {
            for (jmdns in all) runCatching { jmdns.close() }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }
}

/**
 * The receiver side of this PC: it connects to a transmitter of the local
 * network, shows its screen in a window, plays its sound and, on a paired
 * session, sends mouse and keyboard.
 *
 * It connects only to numeric addresses of the local network: a name is
 * never resolved. It keeps nothing about the session: the only thing ever
 * stored is the key of a transmitter the user paired with.
 */
class ScreenClient(
    private val opt: Options,
    private val identity: () -> WssIdentity?,
    private val transmitters: () -> WssDevices?,
    private val ui: Ui
) {

    interface Ui {
        fun event(message: String)

        /** Pairing: the same number must be on both screens. Blocks until the person answers. */
        fun confirmSas(sas: String, name: String): Boolean

        fun connected(name: String?, verified: Boolean)
        fun view(text: String)
        fun paired()

        /**
         * The transmitter is not one this PC paired with, or not the one it
         * claims to be. Nothing was opened: watching it without verification
         * is a choice the person makes afterwards, never one made for them.
         * suspicious is true when the answer looks like someone impersonating
         * a paired transmitter.
         */
        fun refused(why: String, fingerprint: String?, suspicious: Boolean)
    }

    /** How to open the session, as the person chose it. */
    enum class Intent {
        /** A verified session with a paired transmitter, or nothing. */
        PAIRED,

        /** Pair with the PIN first. */
        PAIR,

        /** Watch without verification: chosen explicitly, after being told what it means. */
        UNVERIFIED
    }

    private enum class Mode { PAIR, SESSION, WATCH }

    @Volatile
    private var intent = Intent.PAIRED

    @Volatile
    private var expectedName: String? = null

    @Volatile
    private var running = false

    @Volatile
    private var receiver: WfssReceiver? = null

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var window: VideoWindow? = null

    private var thread: Thread? = null

    private val outgoing = LinkedBlockingQueue<InputMessage>(512)

    val isRunning: Boolean get() = running

    /**
     * Starts a session towards address:port. With a PIN it pairs first; with
     * UNVERIFIED it only watches; otherwise only a verified session with a
     * paired transmitter opens. expectedName is the name the transmitter was
     * listed under, to recognise someone answering in its place.
     */
    fun connect(address: String, port: Int, pin: String?, intent: Intent = Intent.PAIRED, expectedName: String? = null) {
        if (running) return
        this.intent = if (!pin.isNullOrBlank()) Intent.PAIR else intent
        this.expectedName = expectedName
        running = true
        thread = Thread {
            try {
                var again = true
                var first = true
                while (again && running) {
                    val began = System.nanoTime()
                    again = session(address, port, if (first) pin else null)
                    first = false
                    // Keys wear out after hours of streaming. A transmitter
                    // that asks to start over right away is not doing that:
                    // it does not get to make this device connect in a loop.
                    if (again && System.nanoTime() - began < MIN_SESSION_FOR_RENEWAL_NS) {
                        ui.event("the transmitter asked to start over right after connecting: not followed")
                        again = false
                    }
                }
            } catch (e: Throwable) {
                if (running) ui.event(e.message ?: e.javaClass.simpleName)
            } finally {
                cleanup()
            }
        }.also {
            it.isDaemon = true
            it.name = "screen-client"
            it.start()
        }
    }

    fun disconnect() {
        if (!running) return
        running = false
        runCatching { receiver?.stop("the viewer was closed") }
        runCatching { socket?.close() }
    }

    private fun cleanup() {
        running = false
        receiver = null
        runCatching { socket?.close() }
        socket = null
        outgoing.clear()
        window?.close()
        window = null
        ui.connected(null, false)
    }

    private fun dial(target: InetAddress, port: Int): Pair<Socket, BufferedInputStream> {
        // Straight to the address, whatever proxy the system or the JVM is set up with.
        val made = Socket(java.net.Proxy.NO_PROXY)
        socket = made
        made.tcpNoDelay = true
        made.connect(InetSocketAddress(target, port), CONNECT_TIMEOUT_MS)
        made.soTimeout = GREETING_TIMEOUT_MS
        val input = BufferedInputStream(made.getInputStream(), 16 * 1024)
        WfssPreamble.receive(input, fromTransmitter = true)
        WfssPreamble.send(made.getOutputStream())
        return made to input
    }

    /** One session. Returns true when the transmitter asked to renegotiate and the session should be opened again. */
    private fun session(address: String, port: Int, pin: String?): Boolean {
        // Refuses host names and anything outside the local network, before a single packet is sent.
        val target = Lan.require(address)
        val name = deviceName(opt)

        val store = transmitters()
        val self = identity()
        // One way in, the one the person chose. A failed verified session
        // never turns into an unverified one by itself.
        val modes = when {
            !pin.isNullOrBlank() -> listOf(Mode.PAIR)
            intent == Intent.UNVERIFIED -> listOf(Mode.WATCH)
            self != null && store != null && !store.isEmpty() -> listOf(Mode.SESSION)
            else -> {
                ui.refused("this PC never paired with a transmitter: pair with the PIN shown there, or watch without verification", null, false)
                return false
            }
        }

        var link: WfssLink? = null
        var made: Socket? = null
        for (mode in modes) {
            if (!running) return false
            val (sock, input) = dial(target, port)
            made = sock
            try {
                link = when (mode) {
                    Mode.PAIR -> {
                        val id = self ?: throw WssProtocolException("this PC has no identity yet: it cannot pair")
                        ui.event("pairing with $address: type the PIN shown there, then compare the number")
                        val paired = WfssConnect.paired(sock, input, id, null, pin, name) { sas ->
                            ui.confirmSas(sas, address)
                        }
                        paired.peerKey?.let { store?.remember(it, paired.peerName) }
                        ui.paired()
                        ui.event("paired with ${paired.peerName}")
                        paired
                    }

                    Mode.SESSION -> {
                        val id = self ?: throw WssProtocolException("no identity")
                        WfssConnect.paired(sock, input, id, null, null, name, { key -> store?.isTrusted(key) == true }) { false }
                    }

                    Mode.WATCH -> {
                        val watching = WfssConnect.watch(sock, input, name)
                        ui.event(
                            "watching ${watching.peerName} without pairing. Code ${watching.sas.chunked(3).joinToString(" ")}: " +
                                "it must match the one shown there, or someone is in the middle"
                        )
                        watching
                    }
                }
                break
            } catch (e: WssRefusal) {
                runCatching { sock.close() }
                val printed = e.presentedKey?.let { WssIdentity.fingerprintOf(it) }
                val listedAs = expectedName?.let { WssText.clean(it) }?.takeIf { it.isNotBlank() }
                val namesake = listedAs != null && store?.all()?.any { it.name.equals(listedAs, ignoreCase = true) } == true
                val suspicious = when (e.kind) {
                    WssRefusal.Kind.KEY_CHANGED, WssRefusal.Kind.ASKS_TO_PAIR -> true
                    // A key never seen, under the name of a paired transmitter.
                    WssRefusal.Kind.UNKNOWN_KEY -> namesake
                    WssRefusal.Kind.FORGOTTEN -> false
                }
                ui.refused(e.message ?: "not a verified transmitter", printed, suspicious)
                return false
            } catch (e: WssProtocolException) {
                runCatching { sock.close() }
                throw e
            }
        }
        val open = link ?: return false
        val sock = made ?: return false
        // A verified transmitter is shown by the name it had when it was
        // paired, not by the one it declares now (B1): another paired device
        // cannot pass for it by taking its name.
        val shownName = open.peerKey?.takeIf { open.verified }?.let { store?.find(it)?.name } ?: open.peerName

        val shown = VideoWindow(
            "WiFi Screen Streaming - $shownName",
            object : VideoWindow.Handler {
                override fun input(message: InputMessage) {
                    // Pointer positions pile up fastest: a newer one replaces one still waiting.
                    if (!outgoing.offer(message)) {
                        outgoing.poll()
                        outgoing.offer(message)
                    }
                }

                override fun profile(profile: WfssProfile) {
                    receiver?.ask(WfssPrefsMessage(profile.id, null, null, null, null))
                }

                override fun mute(on: Boolean) {
                    sound?.muted = on
                }

                override fun pictureWanted(on: Boolean) {
                    outgoing.offer(InputMessage.Video(on))
                }

                override fun closed() {
                    disconnect()
                }
            }
        )
        window = shown
        shown.open()
        if (!open.verified) {
            shown.setWarning("NOT VERIFIED - code ${open.sas.chunked(3).joinToString(" ")} must match the other device")
        }

        val screen = runCatching { java.awt.Toolkit.getDefaultToolkit().screenSize }.getOrNull()
        val wanted = opt.rxProfile.takeIf { it.isNotBlank() }?.let { key -> WfssProfile.entries.firstOrNull { it.key == key } }
        // WFAS is not authenticated: anyone on the network can send datagrams
        // that look like the transmitter's. From a transmitter that is not
        // verified the sound stays PCM, so no decoder ever parses them (M4).
        val canOpus = opt.opusAllowed && open.verified && FfOpusDecoder.available()
        if (opt.rxAudio) {
            ui.event("sound: WFAS is not encrypted, anyone on this network can listen to it" + if (open.verified) "" else ", and from an unverified transmitter it stays uncompressed")
        }

        var renegotiate = false
        val session = WfssReceiver(
            sock,
            open,
            WfssReceiver.Setup(
                name = name,
                wantVideo = true,
                wantAudio = opt.rxAudio,
                wantInput = opt.rxControl && open.verified,
                codecs = DesktopVideoSink.codecs(),
                maxWidth = 0,
                maxHeight = 0,
                maxFps = 0,
                opusAllowed = canOpus,
                request = wanted?.let { WfssPrefsMessage(it.id, null, null, null, null) },
                video = DesktopVideoSink(shown) { ui.event(it) },
                audio = if (opt.rxAudio) {
                    WfasInput(
                        sink = { JavaSoundSink { ui.event(it) }.also { sound = it } },
                        decoderFactory = if (canOpus) ({ FfOpusDecoder() }) else null,
                        onStatus = { ui.event(it) }
                    )
                } else {
                    null
                }
            ),
            object : WfssReceiver.Listener {
                override fun event(message: String) = ui.event(message)

                override fun opened(caps: WfssCaps, verified: Boolean, video: Boolean, audio: Boolean, inputGranted: Boolean) {
                    ui.connected(shownName, verified)
                    shown.setControlGranted(inputGranted, false)
                    if (!video) shown.setStatus("the transmitter sends no picture")
                }

                override fun prefs(prefs: WfssPrefs) {
                    shown.setProfile(prefs.profile)
                }

                override fun view(snapshot: WfssView) {
                    val text = describe(snapshot, screen != null)
                    shown.setStatus(text)
                    shown.setView(snapshot)
                    ui.view(text)
                }

                override fun renegotiate() {
                    renegotiate = true
                }
            }
        )
        receiver = session

        val sender = Thread {
            while (running && !session.isEnded) {
                val message = outgoing.poll(200, TimeUnit.MILLISECONDS) ?: continue
                session.send(message)
            }
        }
        sender.isDaemon = true
        sender.name = "screen-client-input"
        sender.start()

        val reason = session.run()
        receiver = null
        sound = null
        shown.close()
        window = null
        outgoing.clear()
        if (running) ui.event("session ended: $reason")
        return renegotiate && running
    }

    @Volatile
    private var sound: JavaSoundSink? = null

    private fun describe(v: WfssView, known: Boolean): String {
        val shape = v.shape
        val state = v.state
        val parts = ArrayList<String>()
        if (shape != null) parts.add("${shape.width}x${shape.height}")
        parts.add("%.0f fps".format(v.shownFps))
        parts.add(if (v.receivedBps >= 1_000_000L) "%.1f Mbps".format(v.receivedBps / 1_000_000.0) else "${v.receivedBps / 1000} kbps")
        if (state != null) {
            if (state.lossPermille > 0) parts.add("loss %.1f%%".format(state.lossPermille / 10.0))
            parts.add("rtt ${state.rttUs / 1000} ms")
            parts.add(if (state.audioEncoding == Wfss.AUDIO_OPUS) "Opus ${state.audioBitrate / 1000} kbps" else "PCM")
            if (state.starved) parts.add("NETWORK TOO SLOW for the fixed settings")
            if (state.paused) parts.add("paused")
        }
        if (v.lostFrames > 0) parts.add("${v.lostFrames} lost")
        // Above a few tens of ms this PC decodes more slowly than the frames arrive.
        if (v.decoderBehindMs > 40) parts.add("decoder ${v.decoderBehindMs} ms behind")
        if (v.frozen) parts.add("waiting for a clean frame")
        return parts.joinToString("   ")
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val MIN_SESSION_FOR_RENEWAL_NS = 60_000_000_000L
        private const val GREETING_TIMEOUT_MS = 8_000
    }
}

