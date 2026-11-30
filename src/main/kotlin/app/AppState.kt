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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/*
 * Module: app/state
 *
 * The single place the interface reads from and acts through. Questions
 * coming from the network (pairing, watching, the receiver's code) wait
 * here for the person's answer; an answer is only taken for the question
 * it was given for, never sooner than a moment after it appeared, and no
 * answer in time is a no.
 */

private const val LOG_LIMIT = 800
private const val WATCH_ANSWER_MS = 45_000L
private const val APPROVAL_ANSWER_MS = 120_000L
private const val SAS_ANSWER_MS = 120_000L

/** A yes given sooner than this after a question appeared was not given to that question. */
private const val READING_MS = 900L

/**
 * A question waiting for the person at this PC. The answer is tied to the
 * question it was given for: a click meant for a dialog that has just been
 * replaced by another one answers nothing.
 */
private class Question<T : Any>(val subject: T) {
    val answer = CompletableDeferred<Boolean>()
    val shownAt = System.currentTimeMillis()
}

/** The two things this program does. */
enum class Page { SEND, RECEIVE }

/** One file this program keeps, shown to the user exactly as it is. */
class StoredFile(val path: String, val what: String, val present: Boolean)

/**
 * Everything the window shows. Nothing in here is ever written to disk
 * except through Config and the two lists of paired devices: the event list
 * lives in memory and is gone when the program closes.
 */
class AppState(initial: Options, private val scope: CoroutineScope) {

    var options by mutableStateOf(initial.also { DesktopLinks.listenOn = it.listenOn })
        private set

    var page by mutableStateOf(Page.SEND)

    var running by mutableStateOf(false)
        private set

    var client by mutableStateOf<String?>(null)
        private set

    var stats by mutableStateOf<Stats?>(null)
        private set

    var addresses by mutableStateOf(localAddresses())
        private set

    var recommended by mutableStateOf<String?>(null)
        private set

    var identity by mutableStateOf<WssIdentity?>(null)
        private set

    var deviceList by mutableStateOf<List<Device>>(emptyList())
        private set

    var transmitterList by mutableStateOf<List<Device>>(emptyList())
        private set

    var pairingPin by mutableStateOf<String?>(null)
        private set

    var pairingSas by mutableStateOf<String?>(null)
        private set

    var pairingSeconds by mutableStateOf(0L)
        private set

    var pairingAttempts by mutableStateOf(0)
        private set

    var approval by mutableStateOf<DeviceRequest?>(null)
        private set

    /** A device that never paired is asking to watch: the person at this PC decides. */
    var watchRequest by mutableStateOf<WatchRequest?>(null)
        private set

    var showDevices by mutableStateOf(false)

    var showSettings by mutableStateOf(false)

    /**
     * Turning on remote control waits for the warning to be read: this is what
     * happens on Continue. Null when no warning is open.
     */
    var controlWarning by mutableStateOf<(() -> Unit)?>(null)

    /** A paired device is using mouse and keyboard of this PC right now. */
    var controlled by mutableStateOf(false)

    // Receiving.
    var receiving by mutableStateOf(false)
        private set

    var receivingFrom by mutableStateOf<String?>(null)
        private set

    var receivingVerified by mutableStateOf(false)
        private set

    var receivingStatus by mutableStateOf("")

    /** Why the last connection was not opened, and what the person may choose next. */
    var receiveRefusal by mutableStateOf<ReceiveRefusal?>(null)
        private set

    var found by mutableStateOf<List<FoundTransmitter>>(emptyList())
        private set

    /** Pairing as a receiver: the number that must match the transmitter's. */
    var confirmSas by mutableStateOf<String?>(null)
        private set

    var confirmSasWith by mutableStateOf("")
        private set

    val log = mutableStateListOf<String>()

    private var server: ScreenServer? = null
    private var devices: WssDevices? = null
    private var transmitters: WssDevices? = null
    private var pairing: PairingWindow? = null
    private var viewer: ScreenClient? = null
    private var finder: Finder? = null
    private val approvalAsked = AtomicReference<Question<DeviceRequest>?>(null)
    private val watchAsked = AtomicReference<Question<WatchRequest>?>(null)
    private val sasAsked = AtomicReference<Question<String>?>(null)

    val usb: LocalAddress? get() = addresses.firstOrNull { it.kind == LinkKind.USB }
    val wifi: LocalAddress? get() = addresses.firstOrNull { it.kind == LinkKind.NORMAL }

    val fingerprint: String? get() = identity?.fingerprint

    init {
        say("ready. Share shows this screen to another device, Watch shows another device here.")
        refreshLink()
        // Keys that already exist are loaded; none is created before the user pairs.
        if (Config.identityFile().isFile) trust()
    }

    fun update(next: Options) {
        options = next
        DesktopLinks.listenOn = next.listenOn
        AppDebug.apply(next.debugLog)
        Config.save(next)
        addresses = localAddresses()
        refreshLink()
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
        refreshLink()
        val window = pairing
        if (window != null) {
            if (window.isOpen) {
                pairingSeconds = window.secondsLeft
                pairingAttempts = window.attemptsLeft
            } else if (pairingSas == null) {
                closePairing()
            }
        }
    }

    private fun refreshLink() {
        val target = when (options.linkMode) {
            LINK_USB -> usb
            LINK_WIFI -> wifi
            else -> usb ?: wifi
        }
        recommended = target?.let { "${it.address}:${options.port}" }
    }

    /** The identity of this PC and the devices it paired with. Created on first use, never before. */
    fun trust(): WfssAccept.Trust? {
        val known = identity
        val store = devices
        if (known != null && store != null) return WfssAccept.Trust(known, store)
        return try {
            val created = WssIdentity.loadOrCreate(Config.identityFile(), DesktopVault.current)
            val list = WssDevices(Config.devicesFile())
            val sources = WssDevices(Config.transmittersFile())
            identity = created
            devices = list
            transmitters = sources
            deviceList = list.all()
            transmitterList = sources.all()
            WfssAccept.Trust(created, list)
        } catch (e: Exception) {
            say("pairing unavailable: ${e.message}")
            null
        }
    }

    fun refreshDevices() {
        deviceList = devices?.all() ?: emptyList()
        transmitterList = transmitters?.all() ?: emptyList()
        // A list that could not be written is said out loud: what the window
        // shows would otherwise not be what the next start finds.
        val trouble = devices?.problem ?: transmitters?.problem
        if (trouble != null && trouble != lastProblem) say(trouble)
        lastProblem = trouble
    }

    private var lastProblem: String? = null

    fun forget(device: Device) {
        devices?.forget(device.publicKey)
        // Removed means out now, not at the next connection.
        server?.dropDevice(device.publicKey)
        refreshDevices()
        say("device removed: ${device.name}")
    }

    fun forgetTransmitter(device: Device) {
        transmitters?.forget(device.publicKey)
        refreshDevices()
        say("transmitter removed: ${device.name}")
    }

    fun rename(device: Device, name: String) {
        devices?.rename(device.publicKey, name)
        refreshDevices()
    }

    fun openPairing(): Boolean {
        val pair = trust() ?: return false
        if (!running) {
            say("pairing needs the transmitter running, starting it now")
            start()
        }
        if (!running) return false
        closePairing()
        // The PIN is about to be on this screen: nobody who has not paired may be looking at it.
        if (server?.unpairedViewer == true) {
            server?.dropUnpairedViewer("a pairing is starting on the transmitter")
            say("the device that was watching without pairing was disconnected: it would have seen the PIN")
        }
        val window = PairingWindow()
        pairing = window
        pairingPin = window.display
        pairingSas = null
        pairingSeconds = window.secondsLeft
        pairingAttempts = window.attemptsLeft
        say("pairing open: the PIN is on the screen of this PC")
        say("PC fingerprint ${pair.identity.fingerprint}")
        return true
    }

    fun closePairing() {
        pairing?.close()
        pairing = null
        pairingPin = null
        pairingSas = null
        pairingSeconds = 0
        pairingAttempts = 0
    }

    /** The answer to the pairing request that is on the screen, and to that one only. */
    fun answerApproval(request: DeviceRequest, accept: Boolean) {
        val asked = approvalAsked.get() ?: return
        if (asked.subject !== request) return
        if (accept && System.currentTimeMillis() - asked.shownAt < READING_MS) return
        if (!approvalAsked.compareAndSet(asked, null)) return
        asked.answer.complete(accept)
        approval = null
        if (accept) closePairing()
        refreshDevices()
    }

    /** The answer to the watch request that is on the screen, and to that one only. */
    fun answerWatch(request: WatchRequest, accept: Boolean) {
        val asked = watchAsked.get() ?: return
        if (asked.subject !== request) return
        if (accept && System.currentTimeMillis() - asked.shownAt < READING_MS) return
        if (!watchAsked.compareAndSet(asked, null)) return
        asked.answer.complete(accept)
        watchRequest = null
    }

    /** Whatever is being asked gets a no: used when the transmitter stops. */
    private fun refuseEverything() {
        approvalAsked.getAndSet(null)?.answer?.complete(false)
        watchAsked.getAndSet(null)?.answer?.complete(false)
        approval = null
        watchRequest = null
    }

    fun start() {
        if (running) return
        val instance = ScreenServer(
            options,
            onEvent = { message -> post { say(message) } },
            onStats = { value -> post { stats = value } },
            onClient = { who ->
                post {
                    client = who
                    if (who == null) {
                        stats = null
                        controlled = false
                    }
                }
            },
            // Looked up for every connection: a pairing opened after Start counts at once.
            trust = { identity?.let { id -> devices?.let { list -> WfssAccept.Trust(id, list) } } },
            pairing = { pairing?.takeIf { it.isOpen } },
            onSas = { sas ->
                post {
                    pairingSas = sas
                    say("verification code shown: compare it with the other device")
                }
            },
            onInput = { live -> post { controlled = live } },
            approve = { request -> ask(request) },
            approveWatch = { request -> askWatch(request) }
        )
        server = instance
        instance.start()
        running = instance.isRunning
        if (running) refreshLink()
    }

    fun stop() {
        refuseEverything()
        server?.stop()
        server = null
        running = false
        client = null
        controlled = false
        stats = null
        closePairing()
        refreshLink()
    }

    /**
     * One pairing request at a time, and no answer within the time is a no.
     * A second request while one is on the screen is refused unseen: it
     * cannot take the place of the one the person is reading.
     */
    private fun ask(request: DeviceRequest): Boolean {
        val asked = Question(request)
        if (!approvalAsked.compareAndSet(null, asked)) return false
        post { if (approvalAsked.get() === asked) approval = request }
        val allowed = runCatching {
            runBlocking { withTimeoutOrNull(APPROVAL_ANSWER_MS) { asked.answer.await() } } ?: false
        }.getOrDefault(false)
        if (approvalAsked.compareAndSet(asked, null)) post { if (approval === request) approval = null }
        return allowed
    }

    /** No answer within the time is a no: a screen is never shown because nobody was there to refuse. */
    private fun askWatch(request: WatchRequest): Boolean {
        val asked = Question(request)
        if (!watchAsked.compareAndSet(null, asked)) return false
        post { if (watchAsked.get() === asked) watchRequest = request }
        val allowed = runCatching {
            runBlocking { withTimeoutOrNull(WATCH_ANSWER_MS) { asked.answer.await() } } ?: false
        }.getOrDefault(false)
        if (watchAsked.compareAndSet(asked, null)) post { if (watchRequest === request) watchRequest = null }
        return allowed
    }

    // ------------------------------------------------------------------
    // Receiving
    // ------------------------------------------------------------------

    fun startFinder() {
        if (finder != null) return
        finder = Finder { list -> post { found = list } }.also { it.start(deviceName(options), options.port) }
    }

    fun stopFinder() {
        finder?.stop()
        finder = null
        found = emptyList()
    }

    /**
     * Connects to a transmitter. The address must be a number of the local
     * network: a name is refused before anything is sent. With a PIN the
     * two devices pair first.
     */
    fun receive(
        address: String,
        port: Int,
        pin: String?,
        intent: ScreenClient.Intent = ScreenClient.Intent.PAIRED,
        listedAs: String? = null
    ) {
        if (receiving) return
        receiveRefusal = null
        val target = address.trim()
        if (Lan.parse(target) == null || !Lan.isLocal(Lan.parse(target))) {
            say("\"$target\" is not a numeric address of the local network: this program connects nowhere else")
            return
        }
        if (!pin.isNullOrBlank() && trust() == null) return

        val instance = ScreenClient(
            options,
            identity = { identity },
            transmitters = { transmitters },
            ui = object : ScreenClient.Ui {
                override fun event(message: String) = post { say(message) }

                override fun confirmSas(sas: String, name: String): Boolean {
                    val asked = Question(sas)
                    sasAsked.getAndSet(asked)?.answer?.complete(false)
                    post {
                        if (sasAsked.get() === asked) {
                            confirmSasWith = name
                            confirmSas = sas
                        }
                    }
                    val matches = runCatching {
                        runBlocking { withTimeoutOrNull(SAS_ANSWER_MS) { asked.answer.await() } } ?: false
                    }.getOrDefault(false)
                    if (sasAsked.compareAndSet(asked, null)) post { if (confirmSas == sas) confirmSas = null }
                    return matches
                }

                override fun connected(name: String?, verified: Boolean) = post {
                    receivingFrom = name
                    receivingVerified = verified
                    if (name == null) {
                        receiving = false
                        receivingStatus = ""
                        viewer = null
                    }
                }

                override fun view(text: String) = post { receivingStatus = text }

                override fun paired() = post { refreshDevices() }

                override fun refused(why: String, fingerprint: String?, suspicious: Boolean) = post {
                    receiveRefusal = ReceiveRefusal(target, port, why, fingerprint, suspicious, listedAs)
                    say(if (suspicious) "NOT CONNECTED, possible impersonation: $why" else "not connected: $why")
                }
            }
        )
        viewer = instance
        receiving = true
        receivingStatus = "connecting to $target"
        instance.connect(target, port, pin?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }, intent, listedAs)
    }

    /** The person read why the transmitter is not verified and chose to watch it anyway. */
    fun watchUnverified(refusal: ReceiveRefusal) {
        if (receiveRefusal !== refusal) return
        receiveRefusal = null
        receive(refusal.address, refusal.port, null, ScreenClient.Intent.UNVERIFIED, refusal.listedAs)
    }

    fun dismissRefusal() {
        receiveRefusal = null
    }

    /** The answer to the number that is on the screen, and to that one only. */
    fun answerSas(sas: String?, matches: Boolean) {
        val asked = sasAsked.get() ?: return
        if (sas != null && asked.subject != sas) return
        if (matches && System.currentTimeMillis() - asked.shownAt < READING_MS) return
        if (!sasAsked.compareAndSet(asked, null)) return
        asked.answer.complete(matches)
        confirmSas = null
    }

    fun stopReceiving() {
        answerSas(null, false)
        viewer?.disconnect()
    }

    // ------------------------------------------------------------------
    // What is stored
    // ------------------------------------------------------------------

    fun storedFiles(): List<StoredFile> = listOf(
        StoredFile(Config.file().path, "the settings on these pages", Config.file().isFile),
        StoredFile(
            Config.identityFile().path,
            "the key that identifies this PC to devices it paired with, " +
                (identity?.protectedBy?.let { "sealed by $it" } ?: DesktopVault.current?.let { "to be sealed by ${it.label}" } ?: "not sealed: no keystore of this system is reachable"),
            Config.identityFile().isFile
        ),
        StoredFile(Config.devicesFile().path, "receivers that paired with this PC: key and name", Config.devicesFile().isFile),
        StoredFile(Config.transmittersFile().path, "transmitters this PC paired with: key and name", Config.transmittersFile().isFile)
    )

    /** Forgets every paired device and the identity of this PC, and removes the settings file. */
    fun eraseEverything() {
        stop()
        stopReceiving()
        // A pairing still in flight holds these lists: after this they no
        // longer write, so nothing deleted here can come back.
        devices?.retire()
        transmitters?.retire()
        identity = null
        devices = null
        transmitters = null
        deviceList = emptyList()
        transmitterList = emptyList()
        val clean = Config.eraseAll()
        options = Options()
        log.clear()
        say(if (clean) "everything this program had stored was deleted" else "some files could not be deleted: check ${Config.file().parent}")
        refreshLink()
    }

    fun shutdown() {
        stop()
        stopReceiving()
        stopFinder()
    }

    private fun post(block: () -> Unit) {
        scope.launch { block() }
    }
}

/** A connection that was not opened, as shown on the Watch page. */
class ReceiveRefusal(
    val address: String,
    val port: Int,
    val why: String,
    /** The identity that answered, when it sent one. */
    val fingerprint: String?,
    /** Looks like someone answering in place of a paired transmitter. */
    val suspicious: Boolean,
    val listedAs: String?
)
