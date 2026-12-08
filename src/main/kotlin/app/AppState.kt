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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/*
 * Module: app/state
 *
 * The single place the interface reads from and acts through. The protocol
 * (WFSS and WFSS-control on WFAS v3) runs in the native host; this class
 * starts it on the archive, tells it the network interfaces and the
 * settings, turns its events into what the window shows, and turns the
 * answers of the person into its commands. A question is answered only
 * while it is shown, never within a second of its appearance (section
 * 40.1), and no answer in time is a no: the host counts the time.
 */

private const val LOG_LIMIT = 800

/** A yes given sooner than this after a question appeared is not taken (section 40.1). */
private const val READING_MS = 1_000L

/** The two things this program does. */
enum class Page { SEND, RECEIVE }

/** One file this program keeps, shown to the user exactly as it is. */
class StoredFile(val path: String, val what: String, val present: Boolean)

/** The pairing window of this PC as the server of WFAS v3 (13.2). */
class PairWindow(val pin: Boolean, val text: String, val qr: String, val openedAt: Long) {
    val secondsLeft: Long get() = ((openedAt + 120_000L - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
}

/** A question of the host shown to the person. */
class Asked(val q: WfssEvent.Question) {
    val shownAt = System.currentTimeMillis()
    val readable: Boolean get() = System.currentTimeMillis() - shownAt >= READING_MS
}

/** This PC pairing as a client: what is going on. */
class ClientPairing(val pin: Boolean, val guest: Boolean, val stage: String, val code: Int? = null, val failed: String? = null)

/**
 * A consent about to be given (section 40.3 of the specification): its
 * title and words, what to tick when it must be read, how long Allow waits,
 * and what happens on Allow. Cancel is the safe, easy answer.
 */
class Consent(
    val title: String,
    val lines: List<String>,
    val yes: String,
    val acknowledge: String?,
    val waitSeconds: Int,
    val onYes: () -> Unit
)

class AppState(initial: Options, private val scope: CoroutineScope) {

    var options by mutableStateOf(initial.also { DesktopLinks.listenOn = it.listenOn })
        private set

    var page by mutableStateOf(Page.SEND)
    var showDevices by mutableStateOf(false)
    var showSettings by mutableStateOf(false)

    /** Why the protocol is not available, or null when it runs. */
    var hostError by mutableStateOf<String?>(null)
        private set
    var hostReady by mutableStateOf(false)
        private set

    var pairs by mutableStateOf<List<WfssPair>>(emptyList())
        private set

    /**
     * The switch of control without confirmation (section 28.1): in force,
     * and as it will be written (on, but not yet on the disk, when they
     * differ). It lives in the archive, never in the options file.
     */
    var unattendedInForce by mutableStateOf(false)
        private set
    var unattendedToWrite by mutableStateOf(false)
        private set

    // Sharing (T).
    var running by mutableStateOf(false)
        private set
    var listening by mutableStateOf(0)
        private set
    var stats by mutableStateOf<Stats?>(null)
        private set
    var viewers by mutableStateOf<List<WfssViewer>>(emptyList())
        private set
    var controlled by mutableStateOf(false)

    /** The screens of this PC and the virtual one (its id), while it exists. */
    var screenMap by mutableStateOf<Pair<List<DisplayOutput>, String>?>(null)

    /** The question of Only WFSS while it is open: seconds, keep, back. */
    var screenKeep by mutableStateOf<Triple<Int, () -> Unit, () -> Unit>?>(null)

    /** One each: the screens of the desktop and the names of the devices on the virtual ones, while sharing. */
    var eachMap by mutableStateOf<Pair<List<DisplayOutput>, Map<String, String>>?>(null)

    /** One each: where the screens of new devices go, oldest first; the first one is asked. */
    var screenAsks by mutableStateOf<List<ScreenAsk>>(emptyList())

    /** The screens of this PC before Start, for the map (read off the interface thread). */
    var screenPreview by mutableStateOf<List<DisplayOutput>?>(null)

        private set
    var window by mutableStateOf<PairWindow?>(null)
        private set
    var lastWindowFailures by mutableStateOf(0)
        private set
    var question by mutableStateOf<Asked?>(null)
        private set
    var paused by mutableStateOf<Map<Int, Long>>(emptyMap())
        private set
    var forgetAsked by mutableStateOf<Int?>(null)
        private set

    // Watching (R).
    var beacons by mutableStateOf<List<WfssBeacon>>(emptyList())
        private set
    var clientPairing by mutableStateOf<ClientPairing?>(null)
        private set
    var watching by mutableStateOf<Int?>(null)
        private set
    var watchStatus by mutableStateOf("")
        private set
    var watchOpen by mutableStateOf(false)
        private set

    /** New screens could not start (NEW_SCREENS_*), so nothing was shared; a question says why. */
    var newScreensFailed by mutableStateOf<Int?>(null)

    /** Turning on remote control waits for the warning to be read: this is what happens on Continue. */
    var controlWarning by mutableStateOf<(() -> Unit)?>(null)

    /** A consent of control without confirmation or of a longer grant, while it is shown. */
    var consent by mutableStateOf<Consent?>(null)

    var addresses by mutableStateOf(localAddresses())
        private set

    val log = mutableStateListOf<String>()

    private var host: WfssHost? = null
    private var server: ScreenServer? = null
    private var client: ScreenClient? = null
    private var linksSent: List<Pair<java.net.InetAddress, Int>>? = null

    init {
        say("ready. Share shows this screen to a paired device, Watch shows a paired device here.")
        sweepOldFiles()
        startHost()
    }

    // ---------------------------------------------------------------- host

    private fun startHost() {
        val made = WfssHost { e -> event(e) }
        val dir = DesktopArchive.dir()
        val key = try {
            DesktopArchive.key()
        } catch (e: Exception) {
            hostError = e.message ?: "the key of the archive is not available"
            say("WFSS not started: $hostError")
            return
        }
        val code = try {
            NativeLibrary.load("wfss_host")?.let { throw IllegalStateException(it) }
            made.start(dir.path, key, deviceName(options), System.getProperty("user.home"))
        } catch (e: Throwable) {
            hostError = "the protocol library could not be loaded: ${e.message}"
            say("WFSS not started: $hostError")
            return
        } finally {
            key.fill(0)
        }
        if (code != WfssStart.OK) {
            hostError = WfssStart.describe(code)
            say("WFSS not started: $hostError")
            return
        }
        host = made
    }

    private fun event(e: WfssEvent) {
        // Pictures, sound and input go straight to their side, off the
        // window thread: they must not wait for drawing.
        when (e) {
            is WfssEvent.VideoFrame -> return client?.takeIf { it.pair == e.pair }?.onVideoFrame(e) ?: Unit
            is WfssEvent.AudioFrame -> return client?.takeIf { it.pair == e.pair }?.onAudioFrame(e) ?: Unit
            is WfssEvent.VideoConfig -> return client?.takeIf { it.pair == e.pair }?.onVideoConfig(e) ?: Unit
            is WfssEvent.AudioParams -> return client?.takeIf { it.pair == e.pair }?.onAudioParams(e) ?: Unit
            is WfssEvent.Encode -> return server?.onEncode(e) ?: Unit
            is WfssEvent.Encoder -> return server?.onEncoder(e) ?: Unit
            is WfssEvent.Bitrate -> return server?.onBitrate(e.bps) ?: Unit
            is WfssEvent.AudioEncoder -> return server?.onAudioEncoder(e) ?: Unit
            is WfssEvent.Inject -> return server?.onInject(e) ?: Unit
            is WfssEvent.Portal -> server?.onPortal(e)
            is WfssEvent.Control -> client?.takeIf { it.pair == e.pair }?.onControl(e)
            is WfssEvent.State -> client?.takeIf { it.pair == e.pair }?.onState(e)
            else -> Unit
        }
        post { ui(e) }
    }

    private fun ui(e: WfssEvent) {
        when (e) {
            WfssEvent.Ready -> {
                hostReady = true
                sendSettings()
                refreshLinks()
                say("WFSS ready: ${DesktopArchive.label} keeps the key of the archive")
                if (options.shareAtStart && !running) {
                    say("sharing starts by itself (Settings, Access)")
                    start()
                }
            }
            is WfssEvent.Pairs -> pairs = e.pairs
            is WfssEvent.Switch -> {
                unattendedInForce = e.inForce
                unattendedToWrite = e.toWrite
            }
            is WfssEvent.Window -> {
                window = PairWindow(e.kind == Wfss.WINDOW_PIN, e.text, e.qr, System.currentTimeMillis())
                say(if (e.kind == Wfss.WINDOW_PIN) "pairing window open: the PIN is on this screen" else "pairing window open: the code is on this screen")
            }
            is WfssEvent.WindowClosed -> {
                window = null
                lastWindowFailures = e.failedAttempts
                if (e.failedAttempts > 0) say("pairing window closed: ${e.failedAttempts} attempts ended without a pair")
            }
            is WfssEvent.Beacon -> {
                val b = e.beacon
                beacons = (beacons.filterNot { it.nonce.contentEquals(b.nonce) } + b).takeLast(8)
            }
            // WFAS v3: only a PIN has six digits to compare; with a code the code is the proof.
            is WfssEvent.PairCode -> clientPairing = clientPairing?.let {
                if (it.pin) ClientPairing(true, it.guest, "compare", e.code) else ClientPairing(false, it.guest, "working")
            } ?: ClientPairing(true, false, "compare", e.code)
            is WfssEvent.Paired -> {
                say("paired with ${e.name}" + if (e.guest) " (guest, for one session)" else "")
                val asked = clientPairing
                clientPairing = null
                beacons = emptyList()
                host?.beacons(false)
                // A guest pair is made to watch once: the session starts now.
                if (e.guest && asked?.guest == true) watch(e.pair)
            }
            is WfssEvent.PairFailed -> {
                val why = Wfss.pairFailedText(e.status)
                say("pairing failed: $why")
                clientPairing = ClientPairing(clientPairing?.pin ?: false, false, "failed", null, why)
                if (e.race) {
                    say(
                        "WARNING: another device may have been paired in place of this one. " +
                            "Look at the paired devices and remove any you do not know."
                    )
                }
            }
            is WfssEvent.Question -> question = Asked(e)
            is WfssEvent.QuestionHide -> if (question?.q?.id == e.id) question = null
            is WfssEvent.Watch -> watchEvent(e)
            is WfssEvent.Viewers -> {
                viewers = e.viewers
                server?.onViewers(e.viewers)
            }
            is WfssEvent.Portal -> when (e.op) {
                Wfss.PORTAL_GRANTED -> controlled = true
                Wfss.PORTAL_ENDED -> {
                    controlled = false
                    say("control ended: ${Wfss.controlStateText(e.state)}")
                }
                Wfss.PORTAL_LOWERED -> say("control permission lowered to never for a paired device")
            }
            is WfssEvent.Alarm -> {
                val name = pairs.firstOrNull { it.id == e.pair }?.name ?: "a paired device"
                say(
                    "ALARM on $name: its keys completed a session elsewhere (a copy of one of the two devices), " +
                        "or the archive of one of them went back in time. Nothing more is opened with it: pair again."
                )
            }
            is WfssEvent.Notice -> say(
                when (e.code) {
                    Wfss.N_DISK -> "the disk does not write: ${e.text}"
                    Wfss.N_PROPOSE_LOWER -> {
                        val name = pairs.firstOrNull { it.id == e.value }?.name ?: "a device"
                        "$name was refused several times: consider setting its ${e.text} permission to never (Devices)"
                    }
                    Wfss.N_WRONG_CODE -> "wrong code: three wrong codes count as a no"
                    Wfss.N_UNATTENDED_LOWERED -> {
                        val name = pairs.firstOrNull { it.id == e.value }?.name ?: "a paired device"
                        "the keys of $name may have been copied: its control without confirmation is off"
                    }
                    else -> e.text
                }
            )
            is WfssEvent.Sharing -> {
                listening = if (e.on) e.listeners else 0
            }
            is WfssEvent.Pause -> paused = paused + (e.pair to (System.currentTimeMillis() + e.forMs))
            is WfssEvent.ForgetAsked -> forgetAsked = e.pair
            is WfssEvent.Fatal -> {
                hostError = e.text
                say("WFSS stopped: ${e.text}")
            }
            WfssEvent.Gone -> {
                hostReady = false
            }
            else -> Unit
        }
    }

    private fun watchEvent(e: WfssEvent.Watch) {
        if (e.pair != watching) return
        val name = pairs.firstOrNull { it.id == e.pair }?.name ?: "the device"
        when (e.state) {
            Wfss.WATCH_LOOKING -> watchStatus = "looking for $name on this network"
            Wfss.WATCH_RETRYING -> watchStatus = "trying again in ${e.value / 1000 + 1} s"
            Wfss.WATCH_WAITING -> {
                watchStatus = "waiting for the person on $name to say yes"
                watchOpen = true
                client?.waiting(e.a)
            }
            Wfss.WATCH_OPEN -> {
                watchStatus = "watching $name"
                watchOpen = true
                client?.opened(e.a)
            }
            Wfss.WATCH_REFUSED -> {
                watchStatus = "$name said no"
                say("$name did not let this PC watch")
            }
            Wfss.WATCH_FIREWALL -> say("nothing came from $name for 12 s: a firewall may block UDP 14115")
            Wfss.WATCH_THROUGH_ANOTHER -> say("$name was reached through another of its addresses")
            Wfss.WATCH_ENDED -> {
                say("watching $name: ${Wfss.endText(e.a, e.b)}")
                endWatch()
            }
            Wfss.WATCH_CLOSED -> {
                say("watching $name: ${Wfss.closeText(e.a, e.b)}")
                endWatch()
            }
        }
    }

    private fun endWatch() {
        client?.closeLocal()
        client = null
        watching = null
        watchOpen = false
        watchStatus = ""
    }

    private fun sendSettings() {
        val o = options
        host?.name(deviceName(o))
        host?.settings(o.maxViewers, o.multicast, o.dscp, o.superBlocked, true)
    }

    private fun refreshLinks() {
        val h = host ?: return
        val links = WfssHost.linksOf(Lan.localAddresses(DesktopLinks.rule))
        if (links != linksSent) {
            linksSent = links
            h.links(links)
            h.networkChanged()
        }
    }

    // ------------------------------------------------------------ settings

    fun update(next: Options) {
        val before = options
        options = next
        if (running && next.input != before.input) server?.setControl(next.input)
        if (running && next.screenMode != before.screenMode) changeScreenMode(next.screenMode)
        else if (running && (next.screenSide != before.screenSide || (next.screenPlace.isEmpty() && before.screenPlace.isNotEmpty()))) server?.setSide(next.screenSide)
        DesktopLinks.listenOn = next.listenOn
        AppDebug.apply(next.debugLog)
        Config.save(next)
        addresses = localAddresses()
        sendSettings()
        refreshLinks()
    }

    fun say(message: String) {
        WfssLog.d("event") { message }
        log.add(message)
        while (log.size > LOG_LIMIT) log.removeAt(0)
    }

    fun clearLog() {
        log.clear()
    }

    fun tick() {
        addresses = localAddresses()
        refreshLinks()
        val now = System.currentTimeMillis()
        if (paused.values.any { it <= now }) paused = paused.filterValues { it > now }
        window?.let { if (it.secondsLeft <= 0) window = null }
    }

    fun refreshDevices() = Unit

    // ----------------------------------------------------------------- T

    fun start() {
        if (running) return
        val h = host ?: run {
            say("sharing needs WFSS: ${hostError ?: "not ready"}")
            return
        }
        val made = ScreenServer(
            options, h,
            onEvent = { m -> post { say(m) } },
            onStats = { s -> post { stats = s } },
            onControlled = { c -> post { controlled = c } },
            onScreens = { list, id -> post { screenMap = if (list.isEmpty()) null else list to id } },
            onScreenConfirm = { seconds, keep, back ->
                post { screenKeep = Triple(seconds, keep, back) }
                val close: () -> Unit = { post { screenKeep = null } }
                close
            },
            onScreenEnd = { post { if (running) stop() } },
            onNewScreensFailed = { kind -> post { newScreensFailed = kind } },
            onEachMap = { list, labels -> post { eachMap = if (list.isEmpty()) null else list to labels } },
            onScreenAsk = { a -> post { screenAsks = screenAsks.filter { it.screen != a.screen } + a } },
            codeOf = { id -> pairs.firstOrNull { it.id == id && !it.guest }?.code },
            placeOf = { key -> ScreenPlaces.get(options.screenPlaces, key) },
            rememberPlace = { key, place -> post { update(options.copy(screenPlaces = ScreenPlaces.with(options.screenPlaces, key, place))) } }
        )
        server = made
        running = true
        Thread({
            // Whatever goes wrong while preparing is said in the event list,
            // never lost with the thread.
            try {
                made.start()
            } catch (e: Throwable) {
                post { say("sharing failed: ${e.javaClass.simpleName}: ${e.message ?: ""}") }
            }
        }, "screen-server").apply { isDaemon = true }.start()
    }

    /**
     * One click: extend and only switch on the same virtual screen; to or
     * from mirror the sharing starts again (the receivers reconnect).
     */
    private fun changeScreenMode(mode: String) {
        val s = server ?: return
        // The screens of this PC off or on is one click (extend and only, each and
        // each-only); anything else (mirror, one screen or one each) needs a new sharing.
        val oneScreen = listOf(SCREEN_EXTEND, SCREEN_ONLY)
        val same = (s.screenMode in oneScreen && mode in oneScreen) || (isEachMode(s.screenMode) && isEachMode(mode))
        if (same && s.setOnly(isOffMode(mode))) return
        stop()
        start()
    }

    fun refreshScreenPreview() {
        val reader = Thread {
            val list = DisplayLayouts.find()?.outputs()
            post { screenPreview = list }
        }
        reader.name = "wfss-screens-preview"
        reader.isDaemon = true
        reader.start()
    }

    /**
     * The main screen (panel and taskbar) chosen on the map. While sharing:
     * at once, and kept for the next time (the virtual screen, or the screen
     * of a device). Before Start: the virtual screen is kept as the choice;
     * a screen of this PC is made the main one at once, as asked.
     */
    fun setMainScreen(name: String, own: Boolean) {
        val s = server
        if (running && s != null) {
            s.setMain(name, own)?.let { update(options.copy(screenMain = it)) }
            return
        }
        if (name == PREVIEW_NAME) {
            update(options.copy(screenMain = "new"))
            return
        }
        update(options.copy(screenMain = ""))
        Thread({
            val layout = DisplayLayouts.find()
            if (layout != null && !layout.setMain(name)) post { say("main screen: not changed: ${layout.lastError.ifEmpty { "the change was refused" }}") }
            val list = layout?.outputs()
            post { screenPreview = list }
        }, "wfss-screens-main").apply { isDaemon = true }.start()
    }

    /** Dropped on the map and applied: kept (relative to the main screen), and set now while sharing. */
    fun placeVirtual(outputs: List<DisplayOutput>, x: Int, y: Int) {
        val main = mainOf(outputs.filter { it.name != PREVIEW_NAME && it.name != (screenMap?.second ?: "") }) ?: return
        val place = (x - main.x).toString() + "," + (y - main.y)
        update(options.copy(screenPlace = place))
        if (running) server?.moveVirtual(x, y)
    }

    /** One each: a virtual screen dropped on the map of the Share page, kept for its device. */
    fun placeEach(outputs: List<DisplayOutput>, screen: String, x: Int, y: Int) {
        server?.moveEach(screen, x, y, outputs)
    }

    /**
     * The answer to where the screen of a device goes: the place dropped on
     * the map, where it is now (keep), or nothing (asked again next time).
     * Reading the screens runs a program: never on the interface thread.
     */
    fun answerScreenAsk(a: ScreenAsk, place: Pair<Int, Int>?, keep: Boolean) {
        screenAsks = screenAsks.filter { it !== a }
        if (place == null && !keep) return
        Thread({
            runCatching { if (place != null) a.place(place.first, place.second) else a.keep() }
        }, "wfss-each-place").apply { isDaemon = true }.start()
    }

    /** Dropped on the map: x, y of the virtual screen, logical pixels. */
    fun moveVirtual(x: Int, y: Int) {
        server?.moveVirtual(x, y)
    }

    fun stop() {
        server?.stop()
        screenMap = null
        eachMap = null
        screenAsks = emptyList()
        server = null
        running = false
        stats = null
        controlled = false
        viewers = emptyList()
    }

    /**
     * Pairing waits for the sharing to stop: while it is open the pictures
     * stop for every viewer (section 24.4), and the window of the app may be
     * on a screen they receive, where nothing could be reached any more.
     */
    val pairingBlocked: Boolean get() = running

    /** Opens the pairing window of WFAS v3: a code (and QR) or a PIN, 120 s, one pairing. */
    fun openPairing(pin: Boolean) {
        if (pairingBlocked) {
            say("pairing: stop sharing first")
            return
        }
        host?.openWindow(pin) ?: say("pairing needs WFSS: ${hostError ?: "not ready"}")
    }

    fun closePairing() {
        host?.closeWindow()
        window = null
    }

    /** The answer to the question on the screen, and to that one only. */
    fun answer(asked: Asked, yes: Boolean) {
        if (question !== asked) return
        if (yes && !asked.readable) return
        question = null
        host?.answer(asked.q.id, yes)
    }

    /** Yes to a control question, with the three digits the person typed (section 31.2). */
    fun controlYes(asked: Asked, digits: String): Boolean {
        if (question !== asked || !asked.readable) return false
        val code = digits.toIntOrNull()?.takeIf { digits.length == 3 } ?: return false
        host?.controlYes(code)
        return true
    }

    fun controlNo(asked: Asked) {
        if (question !== asked) return
        question = null
        host?.controlNo()
    }

    fun kick(viewer: WfssViewer) {
        host?.kick(viewer.id)
        say("${viewer.name} removed from the viewers")
    }

    fun stopAll() {
        host?.stopAll()
    }

    /** "Stop and revoke": ends the grant and sets the control permission of that pair to never (section 28). */
    fun stopAndRevoke() {
        host?.stopAndRevoke()
    }

    fun reaccept(pair: Int) {
        host?.reaccept(pair)
        paused = paused - pair
    }

    // ----------------------------------------------------------------- R

    fun startBeacons() {
        beacons = emptyList()
        host?.beacons(true)
    }

    fun stopBeacons() {
        host?.beacons(false)
    }

    fun pairWithPin(beacon: WfssBeacon, pin: String, guest: Boolean, replaces: Int = -1) {
        if (pairingBlocked) return say("pairing: stop sharing first")
        val h = host ?: return
        if (h.pairWithPin(pin, beacon, guest, replaces)) {
            clientPairing = ClientPairing(true, guest, "working")
            say("pairing with ${beacon.name.ifEmpty { "(no name)" }} at ${beacon.address}")
        }
    }

    fun pairWithCode(code: String, guest: Boolean, replaces: Int = -1) {
        if (pairingBlocked) return say("pairing: stop sharing first")
        val h = host ?: return
        h.pairWithCode(code.trim(), guest, replaces)
        clientPairing = ClientPairing(false, guest, "waiting")
        say("pairing with a code: waiting for the window of the other device")
    }

    fun confirmPairCode(same: Boolean) {
        host?.confirmPairCode(same)
        clientPairing = clientPairing?.let { ClientPairing(it.pin, it.guest, if (same) "working" else "failed", it.code) }
    }

    fun cancelClientPairing() {
        host?.cancelPairing()
        host?.beacons(false)
        clientPairing = null
        beacons = emptyList()
    }

    fun watch(pair: Int) {
        val h = host ?: return
        if (watching != null) return
        val name = pairs.firstOrNull { it.id == pair }?.name ?: "device"
        val code = pairs.firstOrNull { it.id == pair }?.code.orEmpty()
        val made = ScreenClient(options, h, pair, name, code, onEvent = { m -> post { say(m) } }, onClosed = { post { endWatch() } })
        client = made
        watching = pair
        watchStatus = "looking for $name"
        made.start()
    }

    fun stopWatching() {
        client?.stop()
        endWatch()
    }

    // ------------------------------------------------------------- pairs

    fun rename(pair: WfssPair, name: String) {
        host?.rename(pair.id, name.trim())
    }

    fun remove(pair: WfssPair) {
        host?.remove(pair.id)
        say("removed: ${pair.name}")
    }

    fun answerForget(pair: Int, remove: Boolean) {
        forgetAsked = null
        if (remove) host?.remove(pair) else host?.keepPair(pair)
    }

    /** The permissions of a pair (section 6.5); the host keeps the state canonical and refuses raises during control. */
    fun setPermission(pair: WfssPair, screen: Int, control: Int, limit: Int = pair.limit, whileUsed: Boolean = pair.whileUsed) {
        host?.permission(pair.id, screen, control, limit, whileUsed)
    }

    /** The switch of control without confirmation (section 28.1): only from the confirmed gesture in Settings. */
    fun setUnattended(on: Boolean) {
        host?.unattended(on)
        say(if (on) "control without confirmation allowed on this computer (in force once written)" else "control without confirmation is off on this computer")
    }

    // ------------------------------------------------------------ storage

    fun storedFiles(): List<StoredFile> {
        val dir = DesktopArchive.dir()
        return listOf(
            StoredFile(Config.file().path, "the settings on these pages (no addresses, names of peers or activity)", Config.file().isFile),
            StoredFile(
                File(dir, "archive").path,
                "the archive of WFSS: the pairs (their keys, chains, permissions and the names you gave them) and the settings of section 6.7, " +
                    "encrypted with a key kept by ${DesktopArchive.label}",
                File(dir, "archive").isFile
            ),
            StoredFile(File(dir, "archive.lock").path, "the lock that keeps a second copy of the program from opening the archive", File(dir, "archive.lock").isFile)
        ) + listOfNotNull(
            LoginItem.file?.let { StoredFile(it.path, "opens this program at login: its path and nothing else (Settings, Window)", it.isFile) }
        )
    }

    /** Erases every pair, the key of the archive and the settings. Every device will have to pair again. */
    fun eraseEverything() {
        stop()
        stopWatching()
        host?.stop()
        host = null
        hostReady = false
        pairs = emptyList()
        val dir = DesktopArchive.dir()
        var clean = true
        for (name in listOf("archive", "archive.key")) {
            val f = File(dir, name)
            if (f.exists() && !overwriteAndDelete(f)) clean = false
        }
        DesktopArchive.forget()
        if (!Config.eraseAll()) clean = false
        options = Options()
        log.clear()
        say(if (clean) "everything this program had stored was deleted" else "some files could not be deleted: check ${dir.path}")
        hostError = null
        linksSent = null
        startHost()
    }

    private fun overwriteAndDelete(f: File): Boolean {
        runCatching {
            val size = f.length().coerceAtMost(1L shl 20).toInt()
            java.io.RandomAccessFile(f, "rw").use { raw ->
                raw.write(ByteArray(size))
                raw.fd.sync()
            }
        }
        return f.delete()
    }

    /** The files of the previous protocol (WSS identity and device lists) are not used any more: they go. */
    private fun sweepOldFiles() {
        val gone = Config.oldFiles().filter { it.exists() && overwriteAndDelete(it) }
        if (gone.isNotEmpty()) say("the files of the previous protocol were deleted: pair your devices again")
    }

    fun shutdown() {
        stop()
        stopWatching()
        host?.stop()
        host = null
    }

    private fun post(block: () -> Unit) {
        scope.launch { block() }
    }
}
