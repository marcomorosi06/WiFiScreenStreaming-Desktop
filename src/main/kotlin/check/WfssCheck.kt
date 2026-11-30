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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Random
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.DelayQueue
import java.util.concurrent.Delayed
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Self-check of WFSS v1 and of what runs around it, without a network and
 * without devices: wire format, media encryption, the local network rule,
 * the openings, loss recovery, bandwidth estimation, adaptation, the WFAS
 * audio layer, and whole sessions on loopback through a relay that loses,
 * delays and throttles datagrams. Run with `gradlew checkWfss`.
 */

private var failures = 0
private var checks = 0

private fun check(name: String, condition: Boolean, detail: String = "") {
    checks++
    if (condition) {
        println("  ok    $name" + if (detail.isNotBlank()) "  ($detail)" else "")
    } else {
        println("  FAIL  $name" + if (detail.isNotBlank()) " -> $detail" else "")
        failures++
    }
}

private fun mustReject(name: String, body: () -> Unit) {
    checks++
    try {
        body()
        println("  FAIL  $name -> accepted, it had to be refused")
        failures++
    } catch (e: Exception) {
        println("  ok    $name -> refused: ${e.message}")
    }
}

private val pool = Executors.newCachedThreadPool { runnable -> Thread(runnable).also { it.isDaemon = true } }

private fun <T> async(body: () -> T): Future<T> = pool.submit<T> { body() }

private fun micros(): Long = System.nanoTime() / 1000L

private class TcpPair(val server: Socket, val client: Socket) {
    fun close() {
        runCatching { server.close() }
        runCatching { client.close() }
    }
}

private fun tcpPair(): TcpPair {
    val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val client = Socket(InetAddress.getLoopbackAddress(), listener.localPort)
    val server = listener.accept()
    listener.close()
    client.tcpNoDelay = true
    server.tcpNoDelay = true
    return TcpPair(server, client)
}

private fun freePort(): Int = DatagramSocket(0).use { it.localPort }

// ---------------------------------------------------------------------------
// wire
// ---------------------------------------------------------------------------

private fun checkWire() {
    println("Control messages")
    val caps = WfssCaps(Wfss.ROLE_TRANSMIT or Wfss.ROLE_RECEIVE, 3, 1920, 1080, 60, Wfss.FEATURE_OPUS or Wfss.FEATURE_VIDEO, 1400, "Living room")
    check("CAPS goes through unchanged", WfssControl.decode(caps.encode()) == caps)
    check("START goes through unchanged", WfssControl.decode(WfssStart(7).encode()) == WfssStart(7))
    val media = WfssMedia(40000, 0xBEEF, true, 1200)
    check("MEDIA goes through unchanged", WfssControl.decode(media.encode()) == media)
    val state = WfssState(5_000_000, 30, 75, 1440, 810, Wfss.STATE_STARVED, 6_000_000, Wfss.AUDIO_OPUS, 128_000, 12, 45)
    check("STATE goes through unchanged", WfssControl.decode(state.encode()) == state)
    check("STATE carries the round trip in units of 100 us", state.rttUs == 4500L)
    val prefs = WfssPrefsMessage(WfssProfile.READING.id, WfssDim.free(50, 100), WfssDim.pinned(30), WfssDim(true, 8_000_000, 1_000_000, 20_000_000), WfssAudioPref(WfssAudioPref.OPUS, 64_000))
    check("PREFS goes through unchanged", WfssControl.decode(prefs.encode()) == prefs)
    val audio = WfssAudio(9090, 48000, 2, Wfss.AUDIO_OPUS, 96_000, 65535, 1)
    check("AUDIO goes through unchanged", WfssControl.decode(audio.encode()) == audio)
    check("AUDIO_OK goes through unchanged", WfssControl.decode(WfssAudioOk(1, false).encode()) == WfssAudioOk(1, false))
    check("CLOCK goes through unchanged", WfssControl.decode(WfssClock(0xFFFFFFF0L, 123L).encode()) == WfssClock(0xFFFFFFF0L, 123L))
    check("BYE goes through unchanged", WfssControl.decode(WfssBye(Wfss.BYE_REKEY, "keys worn out").encode()) == WfssBye(Wfss.BYE_REKEY, "keys worn out"))

    val config = WfssConfig(7, Wfss.CODEC_H265, 1280, 720, 1, 60, byteArrayOf(0, 0, 0, 1, 0x40, 1))
    val back = WfssControl.decode(config.encode()) as WfssConfig
    check("CONFIG goes through unchanged", back.number == 7 && back.codec == Wfss.CODEC_H265 && back.width == 1280 && back.rotation == 1 && back.parameterSets.contentEquals(config.parameterSets))

    val extended = caps.encode() + byteArrayOf(0x7E, 0, 2, 1, 2)
    check("unknown fields are ignored", WfssControl.decode(extended) == caps)
    check("unknown message types are ignored", WfssControl.decode(byteArrayOf(0x2E, 1, 0, 1, 5)) == null)
    mustReject("a field longer than its message") { WfssControl.decode(byteArrayOf(0x21, 1, 0, 9, 1)) }
    mustReject("a field cut in the middle of its header") { WfssControl.decode(byteArrayOf(0x21, 1, 0)) }
    mustReject("MEDIA without a usable port") { WfssControl.decode(WfssMedia(0, 1, false, 1200).encode()) }

    val big = TlvWriter(Wfss.MSG_AUDIO).u32(0x03, 0xFFFFFFFFL).build()
    val parsed = WfssControl.decode(big) as WfssAudio
    check("a 32 bit field never becomes a negative number", parsed.channels >= 0, "${parsed.channels}")

    val report = WfssReport(0xFFFFFFFEL, 120, 3, 140_000, 50, 37, 0xABCDEF01L, 12, 77)
    val body = ByteArray(64)
    val n = report.write(body, 0)
    val read = WfssReport.read(body, 0, n)
    check("REPORT is 26 bytes", n == 26)
    check(
        "REPORT goes through unchanged",
        read != null && read.highest == report.highest && read.lost == 3 && read.bytes == 140_000L && read.echo == report.echo &&
            read.hold == 12 && read.lastComplete == 77L && read.queueDelayUs == 3700L
    )
    check("a short REPORT is ignored", WfssReport.read(body, 0, 20) == null)
    check("32 bit counters wrap", Bytes.diff32(2, 0xFFFFFFFEL) == 4L && Bytes.diff32(0xFFFFFFFEL, 2) == -4L)
    check("a VIDEO datagram of 1200 bytes carries 1158 bytes of frame", Wfss.videoPayload(1200) == 1158)
    println()
}

// ---------------------------------------------------------------------------
// media encryption
// ---------------------------------------------------------------------------

private fun checkMedia() {
    println("Media encryption")
    val exporter = WssCrypto.randomBytes(32)
    val t = WfssMediaKeys.derive(exporter, 0x1234, transmitter = true)
    val r = WfssMediaKeys.derive(exporter, 0x1234, transmitter = false)
    check("one key per direction", t.sendKey.contentEquals(r.receiveKey) && t.receiveKey.contentEquals(r.sendKey) && !t.sendKey.contentEquals(t.receiveKey))
    val other = WfssMediaKeys.derive(exporter, 0x1235, transmitter = true)
    check("another session id gives other keys", !other.sendKey.contentEquals(t.sendKey))

    val seal = WfssSealer(t.sendKey, t.sendPrefix, 0x1234)
    val open = WfssOpener(r.receiveKey, r.receivePrefix, 0x1234)
    val body = ByteArray(100) { it.toByte() }
    val wire = ByteArray(1500)
    val plain = ByteArray(1500)

    val n = seal.seal(Wfss.MEDIA_VIDEO, 123_456_789L, body, 0, body.size, wire)
    check("the datagram is header, body and tag", n == Wfss.HEADER_SIZE + body.size + Wfss.TAG_SIZE)
    println("  cipher: ${WfssAead.engineName()}")
    check("the JDK's ChaCha20-Poly1305 is used once it agrees with BouncyCastle", WfssAead.engineName().contains("platform"))
    run {
        // Opened into a buffer exactly the size of the body, as some providers dislike.
        val tight = WfssOpener(r.receiveKey, r.receivePrefix, 0x1234)
        val exact = ByteArray(body.size)
        check("a datagram opens into a buffer just the size of its body", tight.open(wire, n, exact) == body.size && exact.contentEquals(body))
    }
    check("the header is in clear: magic, version, type, session", wire[0].toInt() == 0x53 && (wire[1].toInt() and 0xFF) == 0x11 && Bytes.u16(wire, 2) == 0x1234)
    val got = open.open(wire, n, plain)
    check("it opens", got == body.size && plain.copyOf(got).contentEquals(body) && open.type == Wfss.MEDIA_VIDEO && open.number == 0L)
    check("the body does not travel in clear", !wire.copyOfRange(Wfss.HEADER_SIZE, Wfss.HEADER_SIZE + body.size).contentEquals(body))
    check("the same datagram twice is refused", open.open(wire, n, plain) < 0)

    val copies = ArrayList<ByteArray>()
    repeat(5) {
        val w = ByteArray(1500)
        val m = seal.seal(Wfss.MEDIA_REPORT, 0, body, 0, 10, w)
        copies.add(w.copyOf(m))
    }
    check("out of order within the window is accepted", open.open(copies[3], copies[3].size, plain) >= 0 && open.open(copies[1], copies[1].size, plain) >= 0)
    check("and still only once", open.open(copies[1], copies[1].size, plain) < 0)

    val flipped = copies[4].copyOf()
    flipped[Wfss.HEADER_SIZE + 2] = (flipped[Wfss.HEADER_SIZE + 2].toInt() xor 1).toByte()
    check("one bit flipped in the body is refused", open.open(flipped, flipped.size, plain) < 0)
    val retyped = copies[4].copyOf()
    retyped[1] = 0x14
    check("a changed header is refused: it is authenticated", open.open(retyped, retyped.size, plain) < 0)
    check("the genuine one still opens after the forgeries", open.open(copies[4], copies[4].size, plain) >= 0)

    val wrongSession = WfssOpener(r.receiveKey, r.receivePrefix, 0x9999)
    check("another session id is refused", wrongSession.open(copies[0], copies[0].size, plain) < 0)

    repeat(1100) { seal.seal(Wfss.MEDIA_PROBE, 0, body, 0, 1, wire) }
    val late = seal.seal(Wfss.MEDIA_PROBE, 0, body, 0, 1, wire)
    check("after a long gap a new packet opens", open.open(wire, late, plain) >= 0)
    check("a packet older than 1024 numbers is refused", open.open(copies[2], copies[2].size, plain) < 0)

    seal.wipe()
    mustReject("a wiped sealer seals nothing") { seal.seal(Wfss.MEDIA_PUNCH, 0, body, 0, 0, wire) }
    WssCrypto.wipe(exporter)
    mustReject("no media keys from a wiped secret") { WfssMediaKeys.derive(exporter, 1, true) }
    println()
}

// ---------------------------------------------------------------------------
// local network only
// ---------------------------------------------------------------------------

private fun checkLan() {
    println("Local network only")
    for (ok in listOf("192.168.1.20", "10.0.0.7", "172.16.4.1", "172.31.255.254", "169.254.9.9", "127.0.0.1", "fe80::1", "fd12:3456::9", "::1", "::ffff:192.168.1.5", "[fe80::2]")) {
        check("$ok is local", Lan.parse(ok)?.let { Lan.isLocal(it) } == true)
    }
    for (bad in listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "100.64.0.1", "192.169.1.1", "1.1.1.1", "2001:4860:4860::8888", "::ffff:8.8.8.8", "11.0.0.1")) {
        val parsed = Lan.parse(bad)
        check("$bad is refused", parsed != null && !Lan.isLocal(parsed))
    }
    for (name in listOf("example.com", "my-pc.local", "localhost", "192.168.1", "192.168.1.256", "1.2.3.4.5", "abc::xyz", "")) {
        check("\"$name\" is not resolved", Lan.parse(name) == null)
    }
    mustReject("a public address") { Lan.require("93.184.216.34") }
    mustReject("a host name") { Lan.require("streaming.example.org") }
    println()
}

// ---------------------------------------------------------------------------
// opening
// ---------------------------------------------------------------------------

private fun checkOpening(temp: File) {
    println("Opening the control channel")

    val greeting = ByteArrayOutputStream()
    WfssPreamble.send(greeting)
    val bytes = greeting.toByteArray()
    check("the preamble is 8 bytes: magic, version, reserved", bytes.size == 8 && Bytes.u32(bytes, 0) == 0x57535334L && Bytes.u16(bytes, 4) == 1 && Bytes.u16(bytes, 6) == 0)
    check("both sides settle on version 1", WfssPreamble.receive(ByteArrayInputStream(bytes), true) == 1)

    val old = ByteArray(36)
    Bytes.put32(old, 0, 0x57535333L)
    var message = ""
    runCatching { WfssPreamble.receive(ByteArrayInputStream(old), true) }.onFailure { message = it.message ?: "" }
    check("a transmitter with the old stream format is told to update", message.contains("update"), message)
    mustReject("something that is not this protocol at all") { WfssPreamble.receive(ByteArrayInputStream("GET / HTT".toByteArray()), true) }

    val watching = tcpPair()
    val serverSide = async {
        WfssAccept.accept(watching.server, BufferedInputStream(watching.server.getInputStream()), null, null, "Test PC", true)
    }
    val clientLink = WfssConnect.watch(watching.client, watching.client.getInputStream(), "Test phone")
    val serverLink = serverSide.get(20, TimeUnit.SECONDS)
    check("watching only: the link is not marked verified", !serverLink.verified && !clientLink.verified)
    check("watching only: both sides hold the same secret", serverLink.exporter.contentEquals(clientLink.exporter) && serverLink.exporter.size == 32)
    check("watching only: the names travel", serverLink.peerName == "Test phone" && clientLink.peerName == "Test PC")
    clientLink.channel.send(WfssStart(Wfss.STREAM_VIDEO).encode())
    val arrived = WfssControl.decode(serverLink.channel.receive())
    check("watching only: the channel is encrypted and works", arrived == WfssStart(Wfss.STREAM_VIDEO))
    watching.close()

    val strict = tcpPair()
    val strictServer = async {
        runCatching {
            WfssAccept.accept(strict.server, BufferedInputStream(strict.server.getInputStream()), null, null, "Test PC", false)
        }
    }
    var refusal = ""
    runCatching { WfssConnect.watch(strict.client, strict.client.getInputStream(), "Stranger") }.onFailure { refusal = it.message ?: "" }
    check("paired devices only: an unpaired watcher is refused", refusal.contains("pair"), refusal)
    check("paired devices only: the transmitter gives no link", strictServer.get(20, TimeUnit.SECONDS).isFailure)
    strict.close()

    val identityT = WssIdentity.loadOrCreate(File(temp, "t.key"))
    val identityR = WssIdentity.loadOrCreate(File(temp, "r.key"))
    val devices = WssDevices(File(temp, "devices.tsv"))
    val trust = WfssAccept.Trust(identityT, devices)

    val pairing = tcpPair()
    val pin = PairingWindow(pin = "40302010")
    val pairedServer = async {
        WfssAccept.accept(pairing.server, BufferedInputStream(pairing.server.getInputStream()), trust, pin, "Test PC", true, {}, { true })
    }
    val pairedClient = WfssConnect.paired(pairing.client, pairing.client.getInputStream(), identityR, null, "40302010", "Test phone") { true }
    val pairedLink = pairedServer.get(90, TimeUnit.SECONDS)
    check("pairing through the existing handshake gives a verified link", pairedLink.verified && pairedClient.verified && pairedLink.paired)
    check("pairing: both sides show the same six digits", pairedLink.sas == pairedClient.sas && pairedLink.sas.length == 6, pairedLink.sas)
    check("paired: both sides hold the same secret", pairedLink.exporter.contentEquals(pairedClient.exporter) && pairedLink.exporter.size == 32)
    check("paired: the device is remembered", devices.isTrusted(identityR.publicKey))
    pairing.close()

    val again = tcpPair()
    val againServer = async {
        WfssAccept.accept(again.server, BufferedInputStream(again.server.getInputStream()), trust, null, "Test PC", false)
    }
    val againClient = WfssConnect.paired(again.client, again.client.getInputStream(), identityR, identityT.publicKey, null, "Test phone") { true }
    val againLink = againServer.get(30, TimeUnit.SECONDS)
    check("a remembered device comes back verified, without a PIN", againLink.verified && againClient.verified && !againLink.paired)
    check("a new session has a new secret", !againLink.exporter.contentEquals(pairedLink.exporter))
    again.close()

    val byList = tcpPair()
    val byListServer = async {
        WfssAccept.accept(byList.server, BufferedInputStream(byList.server.getInputStream()), trust, null, "Test PC", false)
    }
    val byListClient = WfssConnect.paired(byList.client, byList.client.getInputStream(), identityR, null, null, "Test phone", { it.contentEquals(identityT.publicKey) }) { false }
    check("a receiver recognises a transmitter by its list of paired ones", byListClient.verified && byListServer.get(30, TimeUnit.SECONDS).verified)
    byList.close()

    // Someone else answers: the receiver stops with a typed refusal, it never goes on by itself.
    fun refusalFrom(expected: ByteArray?, trustedSet: ((ByteArray) -> Boolean)?): WssRefusal? {
        val pair = tcpPair()
        val server = async {
            runCatching { WfssAccept.accept(pair.server, BufferedInputStream(pair.server.getInputStream()), trust, null, "Test PC", false) }
        }
        val outcome = runCatching {
            WfssConnect.paired(pair.client, pair.client.getInputStream(), identityR, expected, null, "Test phone", trustedSet) { false }
        }
        runCatching { server.get(20, TimeUnit.SECONDS) }
        pair.close()
        return outcome.exceptionOrNull() as? WssRefusal
    }
    val otherKey = WssIdentity.loadOrCreate(File(temp, "o.key")).publicKey
    val changed = refusalFrom(otherKey, null)
    check("another key than the expected one is a KEY_CHANGED refusal", changed?.kind == WssRefusal.Kind.KEY_CHANGED, changed?.message ?: "none")
    check("the refusal carries the identity that answered", changed?.presentedKey?.contentEquals(identityT.publicKey) == true)
    val unknown = refusalFrom(null) { it.contentEquals(otherKey) }
    check("a key outside the paired list is an UNKNOWN_KEY refusal", unknown?.kind == WssRefusal.Kind.UNKNOWN_KEY, unknown?.message ?: "none")

    val unready = tcpPair()
    val unreadyServer = async {
        runCatching {
            WfssAccept.accept(unready.server, BufferedInputStream(unready.server.getInputStream()), null, null, "Test PC", true)
        }
    }
    var refused = ""
    runCatching {
        WfssConnect.paired(unready.client, unready.client.getInputStream(), identityR, identityT.publicKey, null, "Test phone") { true }
    }.onFailure { refused = it.message ?: "" }
    check("a transmitter without pairing set up refuses a paired session cleanly", refused.isNotBlank(), refused)
    check("and gives no link", unreadyServer.get(20, TimeUnit.SECONDS).isFailure)
    unready.close()

    val wrong = tcpPair()
    val window = PairingWindow(pin = "11112222")
    val wrongServer = async {
        runCatching {
            WfssAccept.accept(wrong.server, BufferedInputStream(wrong.server.getInputStream()), trust, window, "Test PC", true, {}, { true })
        }
    }
    val stranger = WssIdentity.loadOrCreate(File(temp, "s.key"))
    mustReject("a wrong PIN pairs nothing") {
        WfssConnect.paired(wrong.client, wrong.client.getInputStream(), stranger, null, "11112223", "Mallory") { true }
    }
    check("and the device is not remembered", wrongServer.get(90, TimeUnit.SECONDS).isFailure && !devices.isTrusted(stranger.publicKey))
    wrong.close()
    println()
}

// ---------------------------------------------------------------------------
// hardening: what a hostile peer on the local network may try
// ---------------------------------------------------------------------------

private fun framed(out: java.io.OutputStream, message: ByteArray) {
    val head = ByteArray(4)
    Bytes.put32(head, 0, message.size.toLong())
    out.write(head)
    out.write(message)
    out.flush()
}

private fun unframed(input: java.io.InputStream): ByteArray {
    val data = java.io.DataInputStream(input)
    val size = data.readInt()
    val message = ByteArray(size)
    data.readFully(message)
    return message
}

private fun rawReveal(key: ByteArray, name: String, extra: Int = 0): ByteArray {
    val text = name.toByteArray(Charsets.UTF_8)
    val out = ByteArrayOutputStream()
    out.write(0x25)
    out.write(1)
    out.write(key)
    out.write(ByteArray(16) { 7 })
    out.write(text.size ushr 8)
    out.write(text.size)
    out.write(text)
    repeat(extra) { out.write(0x55) }
    return out.toByteArray()
}

private fun rawHello(reveal: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(0x23)
    out.write(1)
    out.write(0)
    out.write(WssCrypto.sha256("wfss1 watch commit".toByteArray(Charsets.UTF_8), reveal))
    return out.toByteArray()
}

private class CountingSource : WfasAudioSource {
    override val lastError: String = ""
    val starts = java.util.concurrent.atomic.AtomicInteger()
    val stops = java.util.concurrent.atomic.AtomicInteger()

    @Volatile
    var live = false

    override fun start(): Boolean {
        starts.incrementAndGet()
        live = true
        return true
    }

    override fun read(): ShortArray? {
        if (!live) throw IllegalStateException("not capturing")
        Thread.sleep(20)
        return ShortArray(960 * 2)
    }

    override fun stop() {
        if (live) stops.incrementAndGet()
        live = false
    }
}

/** A stand-in for a system keystore: enough to check how the identity file is sealed and opened. */
private class TestVault(override val id: Int) : WssKeyVault {
    override val label = "test keystore"
    var forgotten = false
    override fun seal(plain: ByteArray): ByteArray = ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() } + byteArrayOf(id.toByte())
    override fun open(sealed: ByteArray): ByteArray {
        require(sealed.last().toInt() == id) { "not mine" }
        return ByteArray(sealed.size - 1) { (sealed[it].toInt() xor 0x5A).toByte() }
    }
    override fun forget() {
        forgotten = true
    }
}

private fun checkOpenings() {
    println("Openings: places, fairness, nobody holds the door")
    val pairs = ArrayList<TcpPair>()
    fun pair(): TcpPair = tcpPair().also { pairs += it }
    try {
        val small = WfssOpenings(maxTotal = 3, maxPerAddress = 2, fairMillis = 150)
        val a1 = small.admit("10.0.0.1", pair().server)
        val a2 = small.admit("10.0.0.1", pair().server)
        val a3 = small.admit("10.0.0.1", pair().server)
        check("two openings per address, not three", a1 != null && a2 != null && a3 == null)
        val first = pair()
        val b1 = small.admit("10.0.0.2", first.server)
        val young = small.admit("10.0.0.3", pair().server)
        check("when every place is taken by young openings, the new one waits outside", b1 != null && young == null && small.running() == 3)

        Thread.sleep(250)
        a1!!.waitingForPerson(true)
        a2!!.handshakeDone()
        val c1 = small.admit("10.0.0.3", pair().server)
        check("past its fair time, the oldest opening that waits for a machine gives its place", c1 != null && small.running() == 3)
        check("the opening that gave its place is closed", first.server.isClosed)
        check("an opening waiting for a person is never cut short", !pairs[0].server.isClosed)
        check("an opening whose handshake is done is never cut short", !pairs[1].server.isClosed)

        b1!!.done()
        b1.done()
        check("giving a place back twice gives it back once", small.running() == 3)
        a1.done()
        check("a place given back is free again", small.running() == 2 && small.admit("10.0.0.4", pair().server) != null)

        val shut = WfssOpenings(maxTotal = 1, maxPerAddress = 1, fairMillis = 60_000)
        val holder = shut.admit("10.0.0.9", pair().server)
        holder!!.waitingForPerson(false)
        check("before the fair time nobody is pushed out", shut.admit("10.0.0.8", pair().server) == null)
        check("the deadline is armed from the first byte", !holder.clock.expired && !holder.clock.waitingForPerson)
        holder.done()
    } finally {
        pairs.forEach { it.close() }
    }
    println()
}

private fun checkVault(temp: File) {
    println("Identity at rest")
    val vault = TestVault(7)
    val file = File(temp, "sealed.key")
    val made = WssIdentity.loadOrCreate(file, vault)
    val raw = file.readBytes()
    check("with a keystore the key is sealed on disk", raw.size > 32 && String(raw, 0, 4, Charsets.US_ASCII) == "WSSK" && made.protectedBy == vault.label)
    check("the plain key is not in the file", !raw.toList().windowed(32).any { w -> w.toByteArray().contentEquals(ByteArray(32) { (raw[6 + it].toInt() xor 0x5A).toByte() }) })
    check("the same keystore opens it again: the same identity", WssIdentity.loadOrCreate(file, vault).publicKey.contentEquals(made.publicKey))
    mustReject("without the keystore the key is not used") { WssIdentity.loadOrCreate(file, null) }
    mustReject("another keystore does not open it") { WssIdentity.loadOrCreate(file, TestVault(8)) }

    val legacy = File(temp, "legacy.key")
    val old = WssIdentity.loadOrCreate(legacy)
    check("without a keystore the key stays a plain owner-only file", legacy.length() == 32L && old.protectedBy == null)
    val migrated = WssIdentity.loadOrCreate(legacy, vault)
    check("an older plain key is sealed as soon as a keystore is there", String(legacy.readBytes(), 0, 4, Charsets.US_ASCII) == "WSSK")
    check("and stays the same identity", migrated.publicKey.contentEquals(old.publicKey) && migrated.protectedBy == vault.label)
    println()
}

private fun checkHardening(temp: File) {
    println("Hardening")

    // The number two people compare cannot be steered.
    val honest = tcpPair()
    val honestServer = async {
        WfssAccept.accept(honest.server, BufferedInputStream(honest.server.getInputStream()), null, null, "Test PC", true)
    }
    val honestClient = WfssConnect.watch(honest.client, honest.client.getInputStream(), "Test phone")
    val honestLink = honestServer.get(20, TimeUnit.SECONDS)
    check("watching only: both sides show the same six digits", honestLink.sas == honestClient.sas && honestLink.sas.length == 6, honestLink.sas)
    honest.close()

    val x = org.bouncycastle.crypto.params.X25519PrivateKeyParameters(java.security.SecureRandom())
    val y = org.bouncycastle.crypto.params.X25519PrivateKeyParameters(java.security.SecureRandom())

    val swapped = tcpPair()
    val swappedServer = async {
        runCatching {
            WfssAccept.accept(swapped.server, BufferedInputStream(swapped.server.getInputStream()), null, null, "Test PC", true)
        }
    }
    framed(swapped.client.getOutputStream(), rawHello(rawReveal(x.generatePublicKey().encoded, "Mallory")))
    unframed(swapped.client.getInputStream())
    framed(swapped.client.getOutputStream(), rawReveal(y.generatePublicKey().encoded, "Mallory"))
    val swappedResult = swappedServer.get(20, TimeUnit.SECONDS)
    check(
        "watching only: a key chosen after seeing the transmitter's is refused",
        swappedResult.isFailure && (swappedResult.exceptionOrNull()?.message ?: "").contains("commitment"),
        swappedResult.exceptionOrNull()?.message ?: "accepted"
    )
    swapped.close()

    val padded = tcpPair()
    val paddedServer = async {
        runCatching {
            WfssAccept.accept(padded.server, BufferedInputStream(padded.server.getInputStream()), null, null, "Test PC", true)
        }
    }
    val long = rawReveal(x.generatePublicKey().encoded, "Mallory", extra = 5)
    framed(padded.client.getOutputStream(), rawHello(long))
    unframed(padded.client.getInputStream())
    framed(padded.client.getOutputStream(), long)
    check("watching only: bytes nobody reads after a message are refused", paddedServer.get(20, TimeUnit.SECONDS).isFailure)
    padded.close()

    val fake = tcpPair()
    val fakeTransmitter = async {
        runCatching {
            unframed(fake.server.getInputStream())
            val out = ByteArrayOutputStream()
            out.write(0x24)
            out.write(1)
            out.write(0)
            out.write(y.generatePublicKey().encoded)
            out.write(0)
            out.write(2)
            out.write("PC".toByteArray())
            out.write(ByteArray(9))
            framed(fake.server.getOutputStream(), out.toByteArray())
        }
    }
    mustReject("watching only: the receiver refuses a padded answer too") {
        WfssConnect.watch(fake.client, fake.client.getInputStream(), "Test phone")
    }
    fakeTransmitter.get(20, TimeUnit.SECONDS)
    fake.close()

    val quiet = tcpPair()
    val quietServer = async {
        runCatching {
            WfssAccept.accept(quiet.server, BufferedInputStream(quiet.server.getInputStream()), null, null, "Secret name", false)
        }
    }
    framed(quiet.client.getOutputStream(), rawHello(rawReveal(x.generatePublicKey().encoded, "Stranger")))
    val refusal = unframed(quiet.client.getInputStream())
    check("a refusal carries no device name", !String(refusal, Charsets.ISO_8859_1).contains("Secret") && refusal.size == 3 + 32 + 2)
    quietServer.get(20, TimeUnit.SECONDS)
    quiet.close()

    // An opening has a deadline of its own, whatever the single reads do.
    val slow = tcpPair()
    val clock = WfssDeadline(slow.server)
    clock.arm(150)
    Thread.sleep(500)
    check("an opening that takes too long has its socket closed", slow.server.isClosed && clock.expired)
    slow.close()

    val patient = tcpPair()
    val waiting = WfssDeadline(patient.server)
    waiting.arm(150)
    waiting.pause()
    Thread.sleep(400)
    check("waiting for a person stops the clock", !patient.server.isClosed)
    waiting.arm(5_000)
    waiting.finish()
    check("a finished opening is left alone", !patient.server.isClosed && !waiting.expired)
    patient.close()

    // Text from the other side.
    val nasty = "Phone\u001B[2J\r\n\u202Egnp.exe\u0000\tname\u2028x"
    val cleaned = WssText.clean(nasty)
    check(
        "names lose control, escape and direction-changing characters",
        cleaned == "Phone[2Jgnp.exenamex", cleaned
    )
    check("names are cut to a fixed length", WssText.clean("a".repeat(500)).length == 64)
    check("ordinary names in any script pass", WssText.clean("Salotto di Zo\u00EB \u30C6\u30EC\u30D3") == "Salotto di Zo\u00EB \u30C6\u30EC\u30D3")
    val caps = WfssControl.decode(
        WfssCaps(Wfss.ROLE_RECEIVE, 1, 0, 0, 0, 0, 1200, "TV\u0007\u202Ex").encode()
    ) as WfssCaps
    check("a name on the control channel is cleaned when read", caps.name == "TVx", caps.name)

    // Files.
    val secret = File(temp, "private/secret.bin")
    PrivateFile.write(secret, byteArrayOf(1, 2, 3))
    PrivateFile.write(secret, byteArrayOf(4, 5, 6, 7))
    check("a private file holds what was written last", secret.readBytes().contentEquals(byteArrayOf(4, 5, 6, 7)))
    check("no temporary file is left next to it", secret.parentFile.list()?.toList() == listOf("secret.bin"))
    val view = runCatching {
        java.nio.file.Files.getPosixFilePermissions(secret.toPath())
    }.getOrNull()
    if (view != null) {
        check(
            "only the owner can read it",
            java.nio.file.attribute.PosixFilePermissions.toString(view) == "rw-------",
            java.nio.file.attribute.PosixFilePermissions.toString(view)
        )
        val folder = java.nio.file.Files.getPosixFilePermissions(secret.parentFile.toPath())
        check(
            "the folder made for it is the owner's alone",
            java.nio.file.attribute.PosixFilePermissions.toString(folder) == "rwx------"
        )
    }

    val damaged = File(temp, "damaged.key")
    damaged.writeBytes(ByteArray(5))
    mustReject("a damaged identity file is not replaced in silence") { WssIdentity.loadOrCreate(damaged) }
    check("and is left as it was", damaged.length() == 5L)

    val retiredFile = File(temp, "retired.tsv")
    val retired = WssDevices(retiredFile)
    retired.remember(ByteArray(32) { 3 }, "kept")
    check("a pairing reaches the disk", retiredFile.isFile && retired.problem == null)
    retired.retire()
    retiredFile.delete()
    retired.remember(ByteArray(32) { 4 }, "late")
    check("after everything was deleted a late pairing cannot bring the file back", !retiredFile.exists() && retired.isEmpty())

    // Keys.
    val keyed = tcpPair()
    val k1 = WssCrypto.randomBytes(32)
    val k2 = WssCrypto.randomBytes(32)
    val channel = SecureChannel(keyed.client.getInputStream(), keyed.client.getOutputStream(), k1, ByteArray(4), k2, ByteArray(4))
    channel.send(byteArrayOf(1))
    channel.wipe()
    check("a wiped channel holds no key", WssCrypto.isAllZero(k1) && WssCrypto.isAllZero(k2))
    mustReject("and sends nothing more") { channel.send(byteArrayOf(2)) }
    keyed.close()

    // Which interfaces are the local network.
    // Loopback is never the local network for the programs; in a few tests below, only for the test, every interface is.
    val everything = WfssLinks { true }
    check("loopback is never the local network", Lan.notLanByName("lo", "lo"))
    for (name in listOf("tun0", "wg0", "docker0", "br-1a2b", "veth12", "virbr0", "vboxnet0", "zt3jn", "tailscale0", "rmnet_data0", "ccmni1", "utun3", "ppp0")) {
        check("$name is not the local network", Lan.notLanByName(name, name))
    }
    for (display in listOf("WireGuard Tunnel", "TAP-Windows Adapter V9", "Hyper-V Virtual Ethernet Adapter", "ZeroTier Virtual Port", "Cisco AnyConnect Secure Mobility")) {
        check("\"$display\" is not the local network", Lan.notLanByName("eth9", display))
    }
    for ((name, display) in listOf("wlan0" to "wlan0", "eth0" to "eth0", "enp3s0" to "enp3s0", "en0" to "en0", "wlan1" to "Intel(R) Wi-Fi 6 AX201 160MHz", "eth3" to "Realtek PCIe GbE Family Controller", "rndis0" to "rndis0", "swlan0" to "swlan0")) {
        check("$name ($display) is the local network", !Lan.notLanByName(name, display))
    }
    check("nothing listens on loopback by the physical rule", Lan.localAddresses(Lan.PHYSICAL).none { it.address.isLoopbackAddress })
    check("nothing listens on IPv6", Lan.localAddresses(everything).all { it.address.address.size == 4 })
    val ownLan = Lan.localAddresses(Lan.PHYSICAL).firstOrNull()
    if (ownLan != null) {
        check("a neighbour on the same subnet is on the same link", Lan.sameLink(ownLan.address, Lan.PHYSICAL), ownLan.address.hostAddress)
    }
    check("an address of another private network is not on the same link", !Lan.sameLink(Lan.parse("172.31.254.254"), WfssLinks { false }))

    // Listening on the local network only.
    val listenPort = ServerSocket(0).use { it.localPort }
    val listener = LanListener(listenPort, links = everything)
    check("the listener opens", listener.start())
    val bound = listener.addresses
    check("it is bound to local addresses only, never the wildcard", bound.isNotEmpty() && bound.all { Lan.isLocal(Lan.parse(it.substringBefore('%'))) }, bound.joinToString())
    val dialled = Socket(InetAddress.getLoopbackAddress(), listenPort)
    val taken = listener.accept()
    check("a local connection comes through", taken != null && taken.inetAddress.isLoopbackAddress)
    runCatching { taken?.close() }
    dialled.close()
    listener.close()
    Thread.sleep(100)
    check("a closed listener answers nobody", runCatching { Socket(InetAddress.getLoopbackAddress(), listenPort).close() }.isFailure)

    // Sound: one admitted address, and no capture while nobody listens.
    val audioPort = freePort()
    val source = CountingSource()
    val wfas = WfasServer(audioPort, 48000, 2, source, {}, "", null, restricted = true, links = everything)
    check("the restricted audio server starts", wfas.start())
    val raw = DatagramSocket()
    raw.soTimeout = 1500
    val loop = InetAddress.getLoopbackAddress()
    fun say(text: String) = raw.send(DatagramPacket(text.toByteArray(Charsets.US_ASCII), text.length, loop, audioPort))
    fun hear(): String {
        val buffer = ByteArray(1500)
        val packet = DatagramPacket(buffer, buffer.size)
        while (true) {
            raw.receive(packet)
            if (packet.length >= 10 && buffer[0].toInt() == 0x57 && buffer[1].toInt() == 0x46 && buffer[2].toInt() == 2) continue
            val text = String(buffer, 0, packet.length, Charsets.US_ASCII)
            if (text == "PING") continue
            return text
        }
    }
    say("HELLO_FROM_CLIENT;v=2")
    check("nobody admitted: a listener gets the standard WFAS_BUSY", hear() == "WFAS_BUSY")
    Thread.sleep(150)
    check("and nothing is captured while nobody listens", source.starts.get() == 0)
    wfas.admit(loop)
    say("HELLO_FROM_CLIENT;v=2")
    check("the admitted address is answered HELLO_ACK;v=2", hear() == "HELLO_ACK;v=2")
    Thread.sleep(300)
    check("the capture starts with the first listener", source.starts.get() == 1 && source.live)
    wfas.admit(null)
    check("closing the door sends the listener the standard BYE", hear() == "BYE")
    Thread.sleep(300)
    check("and the capture is let go", !source.live && source.stops.get() == 1)
    say("HELLO_FROM_CLIENT;v=2")
    check("after that the same address is turned away again", hear() == "WFAS_BUSY")
    wfas.stop()
    raw.close()

    // Retransmissions.
    val frame = outFrame(1, key = false, size = 5000)
    check("a fragment may be sent again once", frame.mayResend(1, 1_000_000L, 10_000L))
    check("not twice within the gap", !frame.mayResend(1, 1_005_000L, 10_000L))
    check("and again after it", frame.mayResend(1, 1_020_000L, 10_000L))
    check("a fragment that does not exist is never sent", !frame.mayResend(99, 1_000_000L, 10_000L) && !frame.mayResend(-1, 1_000_000L, 10_000L))
    println()
}


// ---------------------------------------------------------------------------
// access units
// ---------------------------------------------------------------------------

/** Bytes that never contain a start code: nothing below 0x10. */
private fun filler(seed: Long, size: Int): ByteArray {
    val out = ByteArray(size)
    var x = seed * 6364136223846793005L + 1442695040888963407L
    for (i in 0 until size) {
        x = x * 6364136223846793005L + 1442695040888963407L
        out[i] = (0x10 + ((x ushr 33) % 0xEF).toInt()).toByte()
    }
    return out
}

private fun nal(head: Int, body: ByteArray): ByteArray = byteArrayOf(0, 0, 0, 1, head.toByte()) + body

/** A fake H.264 access unit that carries its own number, so the far end can tell it arrived intact. */
private fun accessUnit(number: Long, key: Boolean, size: Int, reference: Boolean = true): ByteArray {
    val tag = ByteArray(8)
    for (i in 0 until 8) tag[i] = (0x10 + ((number ushr (i * 4)) and 0xF)).toByte()
    val body = tag + filler(number, max(16, size))
    return if (key) {
        nal(0x67, filler(1, 12)) + nal(0x68, filler(2, 4)) + nal(0x65, body)
    } else {
        nal(if (reference) 0x41 else 0x01, body)
    }
}

/** The number an access unit made by accessUnit carries, or -1 when it was damaged. */
private fun verifyUnit(data: ByteArray, offset: Int, length: Int): Long {
    var found = -1L
    AnnexB.forEachNal(data, offset, length) { at, size ->
        val type = data[at].toInt() and 0x1F
        if ((type == 5 || type == 1) && size > 9) {
            var number = 0L
            for (i in 0 until 8) number = number or ((data[at + 1 + i].toLong() - 0x10) shl (i * 4))
            val expected = filler(number, size - 9)
            var same = true
            for (i in expected.indices) if (data[at + 9 + i] != expected[i]) { same = false; break }
            if (same) found = number
        }
    }
    return found
}

private fun checkFrames() {
    println("Access units")
    val key = accessUnit(1, true, 3000)
    val scan = AnnexB.scan(key, 0, key.size, false)
    check("a keyframe is seen as such", scan.key && scan.slices == 1 && scan.sps && scan.pps && scan.parameterSets(false))
    val sets = AnnexB.parameterSets(key, 0, key.size, false)
    check("its parameter sets are taken out with start codes", sets != null && sets.size == 4 + 13 + 4 + 5 && AnnexB.scan(sets, 0, sets.size, false).let { it.sps && it.pps && it.slices == 0 })
    val p = accessUnit(2, false, 900)
    check("an ordinary frame is not discardable", !AnnexB.scan(p, 0, p.size, false).discardable)
    val b = accessUnit(3, false, 900, reference = false)
    check("a frame nothing refers to is discardable", AnnexB.scan(b, 0, b.size, false).discardable)
    check("the test frames carry their number intact", verifyUnit(key, 0, key.size) == 1L && verifyUnit(p, 0, p.size) == 2L)
    val outgoing = WfssOutFrame(0, 0, 0L, key.copyOf(), 1000)
    outgoing.wipe()
    check("a frame nobody may send again is overwritten", outgoing.data.all { it == 0.toByte() })
    val incoming = WfssInFrame(7)
    val held = ByteArray(64) { 0x5A }
    incoming.data = held
    incoming.state = ByteArray(1)
    incoming.wipe()
    check("a received frame of no further use is overwritten and let go", held.all { it == 0.toByte() } && incoming.data == null && incoming.state == null)
    val hevcKey = byteArrayOf(0, 0, 0, 1, 0x40, 1, 9) + byteArrayOf(0, 0, 1, 0x42, 1, 9) + byteArrayOf(0, 0, 1, 0x44, 1, 9) + byteArrayOf(0, 0, 1, 0x26, 1, 0x55)
    val hevcScan = AnnexB.scan(hevcKey, 0, hevcKey.size, true)
    check("H.265: VPS, SPS, PPS and an IDR are recognised", hevcScan.vps && hevcScan.sps && hevcScan.pps && hevcScan.key && hevcScan.parameterSets(true))

    val descriptor = WfssDescriptor(Wfss.CODEC_H264, 1, 1920, 1080)
    val raw = ByteArray(6)
    descriptor.write(raw, 0)
    check("the descriptor goes through unchanged", WfssDescriptor.read(raw, 0, 6) == descriptor)
    raw[0] = 9
    check("a descriptor with an unknown codec is refused", WfssDescriptor.read(raw, 0, 6) == null)
    println()
}

// ---------------------------------------------------------------------------
// reassembly
// ---------------------------------------------------------------------------

private class Collected {
    val frames = ArrayList<Long>()
    val damaged = ArrayList<Long>()
    val corrupt = AtomicInteger()
    val nacks = ArrayList<LongArray>()
    val recovers = ArrayList<Int>()
}

private fun collector(into: Collected) = object : WfssReassembler.Output {
    override fun onFrame(frame: WfssInFrame, damaged: Boolean) {
        val data = frame.data ?: return
        if (damaged) {
            into.damaged.add(frame.number)
            return
        }
        val start = if (frame.hasDescriptor) Wfss.DESCRIPTOR_SIZE else 0
        if (verifyUnit(data, start, frame.length - start) != frame.number) into.corrupt.incrementAndGet()
        into.frames.add(frame.number)
    }

    override fun onNack(config: Int, frames: LongArray, firsts: IntArray, counts: IntArray, entries: Int) {
        for (i in 0 until entries) into.nacks.add(longArrayOf(frames[i], firsts[i].toLong(), counts[i].toLong()))
    }

    override fun onRecover(config: Int, reason: Int, lastGood: Long) {
        into.recovers.add(reason)
    }
}

private const val FRAG = 1158

private fun outFrame(number: Long, key: Boolean, size: Int, config: Int = 1, discardable: Boolean = false): WfssOutFrame {
    val unit = accessUnit(number, key, size, reference = !discardable)
    val data = if (key) {
        val withDescriptor = ByteArray(Wfss.DESCRIPTOR_SIZE + unit.size)
        WfssDescriptor(Wfss.CODEC_H264, 0, 1280, 720).write(withDescriptor, 0)
        System.arraycopy(unit, 0, withDescriptor, Wfss.DESCRIPTOR_SIZE, unit.size)
        withDescriptor
    } else {
        unit
    }
    var flags = if (key) Wfss.FLAG_KEY or Wfss.FLAG_CONFIG else 0
    if (discardable) flags = flags or Wfss.FLAG_DISCARDABLE
    return WfssOutFrame(config, flags, number * 16_667L, data, FRAG).also { it.number = number }
}

private fun feed(r: WfssReassembler, frame: WfssOutFrame, index: Int, nowUs: Long, retransmit: Boolean = false) {
    val body = ByteArray(Wfss.DATAGRAM_MAX)
    val n = frame.writeFragment(index, retransmit, body, 0)
    r.onVideo(body, n, nowUs)
}

private fun checkReassembly() {
    println("Reassembly and loss recovery")

    val clean = Collected()
    val r1 = WfssReassembler(FRAG, collector(clean))
    var now = 1_000_000L
    for (n in 0L until 20L) {
        val f = outFrame(n, n == 0L, if (n == 0L) 20_000 else 3_000)
        for (i in 0 until f.count) feed(r1, f, i, now)
        now += 16_667
        r1.tick(now)
    }
    check("whole frames come out in order", clean.frames == (0L until 20L).toList(), clean.frames.toString())
    check("and intact", clean.corrupt.get() == 0)
    check("nothing is asked for on a clean link", clean.nacks.isEmpty() && clean.recovers.isEmpty())

    val holes = Collected()
    val r2 = WfssReassembler(FRAG, collector(holes))
    r2.rttUs = 5_000
    now = 1_000_000L
    val first = outFrame(0, true, 10_000)
    for (i in 0 until first.count) feed(r2, first, i, now)
    val second = outFrame(1, false, 6_000)
    for (i in 0 until second.count) if (i != 2) feed(r2, second, i, now)
    val third = outFrame(2, false, 3_000)
    feed(r2, third, 0, now + 1_000)
    for (step in 1..10) r2.tick(now + step * 1_000L)
    check("a missing piece is asked for again", holes.nacks.any { it[0] == 1L && it[1] == 2L && it[2] == 1L }, holes.nacks.joinToString { it.toList().toString() })
    check("the frames after it wait", holes.frames == listOf(0L))
    feed(r2, second, 2, now + 12_000, retransmit = true)
    for (i in 1 until third.count) feed(r2, third, i, now + 12_000)
    r2.tick(now + 13_000)
    check("once it arrives everything comes out in order", holes.frames == listOf(0L, 1L, 2L), holes.frames.toString())
    check("the repair is counted", r2.repairedFragments == 1L)

    // A still screen: the newest frame loses its last piece and nothing newer
    // follows for a long while. The piece is asked for, not a keyframe.
    val still = Collected()
    val rs = WfssReassembler(FRAG, collector(still))
    rs.rttUs = 5_000
    rs.waitBudgetUs = 35_000
    now = 1_000_000L
    val sk = outFrame(0, true, 8_000)
    for (i in 0 until sk.count) feed(rs, sk, i, now)
    val tail = outFrame(1, false, 5_000)
    for (i in 0 until tail.count - 1) feed(rs, tail, i, now + 1_000)
    for (step in 2..40) rs.tick(now + step * 1_000L)
    check(
        "the lost last piece of the newest frame is asked for on a still screen",
        still.nacks.any { it[0] == 1L && it[1] == (tail.count - 1).toLong() } && still.recovers.isEmpty(),
        "nacks ${still.nacks.joinToString { it.toList().toString() }} recovers ${still.recovers}"
    )
    feed(rs, tail, tail.count - 1, now + 41_000, retransmit = true)
    rs.tick(now + 42_000)
    check("and the frame comes out once it arrives", still.frames == listOf(0L, 1L), still.frames.toString())

    val gone = Collected()
    val r3 = WfssReassembler(FRAG, collector(gone))
    r3.rttUs = 5_000
    r3.waitBudgetUs = 40_000
    now = 1_000_000L
    val k = outFrame(0, true, 8_000)
    for (i in 0 until k.count) feed(r3, k, i, now)
    val lost = outFrame(1, false, 5_000)
    for (i in 0 until lost.count) if (i != 1) feed(r3, lost, i, now)
    for (n in 2L..4L) {
        val f = outFrame(n, false, 2_000)
        for (i in 0 until f.count) feed(r3, f, i, now + n * 1000)
    }
    for (step in 1..80) r3.tick(now + step * 1_000L)
    check("a frame that cannot be completed in time is given up", gone.frames == listOf(0L) && r3.lostFrames == 1L, gone.frames.toString())
    check("the picture freezes and a keyframe is asked for", r3.frozen && gone.recovers.contains(Wfss.RECOVER_LOST))
    val nextKey = outFrame(5, true, 8_000)
    for (i in 0 until nextKey.count) feed(r3, nextKey, i, now + 90_000)
    check("the next keyframe brings the picture back", gone.frames.last() == 5L && !r3.frozen)

    val artefacts = Collected()
    val r4 = WfssReassembler(FRAG, collector(artefacts))
    r4.freezeOnLoss = false
    r4.waitBudgetUs = 20_000
    now = 1_000_000L
    val k4 = outFrame(0, true, 8_000)
    for (i in 0 until k4.count) feed(r4, k4, i, now)
    val broken = outFrame(1, false, 5_000)
    for (i in 0 until broken.count) if (i != 3) feed(r4, broken, i, now)
    val after = outFrame(2, false, 2_000)
    for (i in 0 until after.count) feed(r4, after, i, now + 1000)
    for (step in 1..40) r4.tick(now + step * 1_000L)
    check("frame rate profile: the damaged frame is decoded anyway", artefacts.damaged == listOf(1L), artefacts.damaged.toString())
    check("frame rate profile: and the next ones too", artefacts.frames == listOf(0L, 2L), artefacts.frames.toString())

    val light = Collected()
    val r5 = WfssReassembler(FRAG, collector(light))
    r5.waitBudgetUs = 20_000
    now = 1_000_000L
    val k5 = outFrame(0, true, 8_000)
    for (i in 0 until k5.count) feed(r5, k5, i, now)
    val spare = outFrame(1, false, 3_000, discardable = true)
    feed(r5, spare, 0, now)
    val next = outFrame(2, false, 2_000)
    for (i in 0 until next.count) feed(r5, next, i, now + 1000)
    for (step in 1..40) r5.tick(now + step * 1_000L)
    check("a lost discardable frame costs no keyframe", light.frames == listOf(0L, 2L) && light.recovers.isEmpty(), "${light.frames} ${light.recovers}")

    val hostile = Collected()
    val r6 = WfssReassembler(FRAG, collector(hostile))
    val body = ByteArray(Wfss.DATAGRAM_MAX)
    body[0] = 1
    body[1] = Wfss.FLAG_KEY.toByte()
    Bytes.put32(body, 2, 0)
    Bytes.put16(body, 6, 0)
    Bytes.put16(body, 8, 60000)
    r6.onVideo(body, Wfss.VIDEO_HEADER_SIZE + FRAG, 1_000_000L)
    Bytes.put16(body, 8, 3)
    Bytes.put16(body, 6, 5)
    r6.onVideo(body, Wfss.VIDEO_HEADER_SIZE + FRAG, 1_000_000L)
    Bytes.put16(body, 6, 0)
    r6.onVideo(body, Wfss.VIDEO_HEADER_SIZE + 10, 1_000_000L)
    check("absurd fragment counts, indices and sizes are ignored", hostile.frames.isEmpty() && r6.delivered == 0L)
    val heap = Runtime.getRuntime()
    val before = heap.totalMemory() - heap.freeMemory()
    for (n in 0L until 3000L) {
        Bytes.put32(body, 2, n * 7)
        Bytes.put16(body, 6, 0)
        Bytes.put16(body, 8, 8000)
        r6.onVideo(body, Wfss.VIDEO_HEADER_SIZE + FRAG, 1_000_000L + n)
    }
    System.gc()
    val grown = (heap.totalMemory() - heap.freeMemory() - before) / (1024 * 1024)
    check("a transmitter announcing huge frames cannot make it hold more than its limit", grown < 200, "$grown MB")
    println()
}

// ---------------------------------------------------------------------------
// bandwidth estimate
// ---------------------------------------------------------------------------

/**
 * A bottleneck of a given capacity with a queue in front, fed by the target
 * of the estimate, reporting every 50 ms like a receiver would.
 */
private fun simulate(capacityBps: (Long) -> Long, seconds: Int, lossRate: Double = 0.0, seed: Long = 7): List<Long> {
    val random = Random(seed)
    var now = 1_000_000L
    val bwe = WfssBwe(4_000_000L, 150_000L, 60_000_000L, now)
    var queueBits = 0.0
    val targets = ArrayList<Long>()
    val step = 50_000L
    for (t in 0 until seconds * 20) {
        val capacity = capacityBps(now)
        val sent = bwe.target + if (bwe.probing(now)) bwe.probeRateBps - bwe.target else 0L
        queueBits += sent * step / 1_000_000.0
        val out = min(queueBits, capacity * step / 1_000_000.0)
        queueBits -= out
        var dropped = 0
        val maxQueue = capacity * 0.3
        if (queueBits > maxQueue) {
            dropped = ((queueBits - maxQueue) / 9600).toInt()
            queueBits = maxQueue
        }
        val packets = max(1, (out / 9600).toInt())
        var lost = dropped
        repeat(packets) { if (random.nextDouble() < lossRate) lost++ }
        val delayUs = (queueBits / capacity * 1_000_000).toLong()
        val report = WfssReport(0, packets, lost, (out / 8).toLong(), 50, (delayUs / 100).toInt(), 0, 0, 0)
        now += step
        bwe.onReport(report, now, 10_000L, 0, sent)
        bwe.tick(now)
        targets.add(bwe.target)
    }
    return targets
}

private fun checkEstimate() {
    println("Bandwidth estimate")
    val fast = simulate({ 100_000_000L }, 8)
    check("on a fast link it climbs from 4 Mbps towards the ceiling", fast.last() >= 30_000_000L, "${fast.last() / 1000} kbps")

    val narrow = simulate({ 3_000_000L }, 12)
    val tail = narrow.takeLast(60)
    check("behind a 3 Mbps bottleneck it settles below the capacity", tail.average() in 1_200_000.0..3_300_000.0, "${tail.average().toLong() / 1000} kbps")

    val drop = simulate({ if (it < 6_000_000L) 20_000_000L else 2_000_000L }, 10)
    val afterDrop = drop.drop(120).take(10)
    check("when the link narrows the target follows within about 200 ms", afterDrop.any { it <= 2_400_000L }, afterDrop.joinToString { (it / 1000).toString() })

    val radio = simulate({ 20_000_000L }, 10, lossRate = 0.05)
    check("5% radio losses without delay are held, not treated as congestion", radio.takeLast(20).average() >= 3_600_000.0, "${radio.last() / 1000} kbps")
    val heavy = simulate({ 20_000_000L }, 6, lossRate = 0.2)
    check("losses above 10% bring the target down", heavy.last() < 4_000_000L, "${heavy.last() / 1000} kbps")

    val silent = WfssBwe(8_000_000L, 150_000L, 60_000_000L, 0)
    silent.tick(300_000L)
    val halved = silent.target
    silent.tick(350_000L)
    check("no report for 250 ms halves the target once", halved == 4_000_000L && silent.target == 4_000_000L)
    silent.tick(2_100_000L)
    check("no report for 2 s pauses the picture", silent.paused)
    silent.onReport(WfssReport(0, 10, 0, 1000, 50, 0, 0, 0, 0), 2_200_000L, 10_000L, 0, 0)
    check("a report brings it back", !silent.paused && silent.resumed)

    val rtt = WfssRtt()
    rtt.onReport(WfssReport(0, 1, 0, 0, 50, 0, 1_000_000L, 20, 0), 1_007_000L)
    check("the round trip is now - echo - hold", rtt.smoothedUs == 5_000L, "${rtt.smoothedUs}")
    println()
}

// ---------------------------------------------------------------------------
// adaptation
// ---------------------------------------------------------------------------

private fun prefsFor(profile: WfssProfile) = WfssPrefs(
    profile = profile,
    scale = WfssDim.free(50, 100),
    fps = WfssDim.free(5, 60),
    bitrate = WfssDim(true, 30_000_000, 300_000, 30_000_000),
    audio = WfssAudioPref(WfssAudioPref.AUTO, 0)
)

private fun settle(profile: WfssProfile, budget: Long): WfssAdapter {
    val a = WfssAdapter(1920, 1080, 60, Wfss.CODEC_H264, prefsFor(profile))
    var now = 0L
    repeat(400) {
        a.update(budget, now, false)
        now += 50_000
    }
    return a
}

private fun checkAdaptation() {
    println("Profiles and adaptation")
    val reading = settle(WfssProfile.READING, 3_000_000L)
    check("reading, 3 Mbps from 1080p60: full resolution, fewer frames", reading.scale == 100 && reading.fps in 10..20, "${reading.scale}% ${reading.fps} fps")
    val rate = settle(WfssProfile.FRAMERATE, 3_000_000L)
    check("frame rate, 3 Mbps from 1080p60: 60 fps at a lower resolution", rate.fps == 60 && rate.scale in 50..67, "${rate.scale}% ${rate.fps} fps")
    val smooth = settle(WfssProfile.SMOOTH, 3_000_000L)
    check("smooth, 3 Mbps from 1080p60: frame rate halved once, then resolution", smooth.fps == 30 && smooth.scale in 67..75, "${smooth.scale}% ${smooth.fps} fps")
    val rich = settle(WfssProfile.SMOOTH, 30_000_000L)
    check("with room to spare nothing is given up", rich.fps == 60 && rich.scale == 100)

    val a = WfssAdapter(1920, 1080, 60, Wfss.CODEC_H264, prefsFor(WfssProfile.FRAMERATE))
    a.update(30_000_000L, 0, false)
    a.update(2_000_000L, 50_000, false)
    check("the resolution does not drop at the first bad report", a.scale == 100)
    var t = 100_000L
    while (t < 2_400_000L) {
        a.update(2_000_000L, t, false)
        t += 50_000
    }
    check("it drops after 2 s of not enough", a.scale < 100)
    val dropped = a.scale
    while (t < 6_000_000L) {
        a.update(30_000_000L, t, false)
        t += 50_000
    }
    check("and comes back only after 10 s of room", a.scale == dropped)
    while (t < 20_000_000L) {
        a.update(30_000_000L, t, false)
        t += 50_000
    }
    check("it does come back", a.scale == 100)

    val fixed = WfssAdapter(1920, 1080, 60, Wfss.CODEC_H264, prefsFor(WfssProfile.SMOOTH).copy(scale = WfssDim.pinned(100), fps = WfssDim.pinned(60), bitrate = WfssDim.pinned(10_000_000)))
    fixed.update(2_000_000L, 0, false)
    fixed.update(2_000_000L, 5_000_000L, false)
    check("with everything fixed nothing moves, and the shortage is said", fixed.scale == 100 && fixed.fps == 60 && fixed.bitrate == 10_000_000L && fixed.starved)

    val mine = prefsFor(WfssProfile.SMOOTH)
    val asked = mine.restrict(WfssPrefsMessage(WfssProfile.READING.id, WfssDim.free(10, 100), WfssDim.pinned(120), WfssDim(true, 0, 0, 90_000_000), null))
    check("a receiver may choose the profile", asked.profile == WfssProfile.READING)
    check("but never go beyond the limits of the transmitter", asked.scale.min >= 50 && asked.fps.high <= 60 && asked.bitrate.high <= 30_000_000L, "$asked")
    val pcm = mine.restrict(WfssPrefsMessage(0, null, null, null, WfssAudioPref(WfssAudioPref.PCM, 0)))
    check("audio never compressed on one side keeps it PCM", pcm.audio.mode == WfssAudioPref.PCM)

    val policy = WfssAudioPolicy(WfssAudioPref(WfssAudioPref.AUTO, 0), true, 48000, 2)
    check("PCM 48 kHz stereo costs about 1.58 Mbps", policy.nominalBps() in 1_540_000L..1_620_000L, "${policy.nominalBps()}")
    val low = policy.decide(5_000_000L, 0)
    check("below 8 Mbps the sound goes to Opus at 128 kbps", low.encoding == Wfss.AUDIO_OPUS && low.bitrate == 128_000L)
    policy.adopted(low, 0)
    check("between 8 and 12 Mbps it stays as it is", policy.decide(10_000_000L, 5_000_000L).same(low))
    var at = 6_000_000L
    var back = low
    while (at < 18_000_000L) {
        back = policy.decide(13_000_000L, at)
        at += 50_000
    }
    check("with 12 Mbps for 10 s it goes back to PCM", back.encoding == Wfss.AUDIO_PCM)
    check("below 500 kbps: Opus 32 kbps mono", policy.decide(400_000L, 30_000_000L).let { it.bitrate == 32_000L && it.channels == 1 })
    check("without an agreement it is always PCM", WfssAudioPolicy(WfssAudioPref(WfssAudioPref.AUTO, 0), false, 48000, 2).decide(100_000L, 0).encoding == Wfss.AUDIO_PCM)
    println()
}

// ---------------------------------------------------------------------------
// audio
// ---------------------------------------------------------------------------

private class ToneSource : WfasAudioSource {
    override val lastError = ""
    private var phase = 0.0

    @Volatile
    private var live = false

    override fun start(): Boolean {
        live = true
        return true
    }

    override fun read(): ShortArray? {
        if (!live) throw IllegalStateException("not started")
        Thread.sleep(20)
        val out = ShortArray(960 * 2)
        for (i in 0 until 960) {
            val v = (8000 * Math.sin(phase)).toInt().toShort()
            phase += 2 * Math.PI * 1000 / 48000
            out[i * 2] = v
            out[i * 2 + 1] = v
        }
        return out
    }

    override fun stop() {
        live = false
    }
}

/** A stand-in for Opus that keeps one sample in four: enough to see the payload switch happen. */
private class MarkerEncoder : WfasPayloadEncoder {
    override fun open(bitrate: Long, channels: Int, lossProtection: Boolean) = true
    override fun encode(pcm: ShortArray, out: ByteArray, outOffset: Int, outLimit: Int): Int {
        val channels = pcm.size / 960
        out[outOffset] = 0x4F
        for (i in 0 until 240) Bytes.put16(out, outOffset + 1 + i * 2, pcm[i * 4 * channels].toInt() and 0xFFFF)
        return 481
    }
    override fun close() = Unit
}

private class MarkerDecoder : WfasPayloadDecoder {
    val used = AtomicInteger()
    private var channels = 2
    override fun open(sampleRate: Int, channels: Int): Boolean {
        this.channels = channels
        return true
    }
    override fun decode(packet: ByteArray, offset: Int, length: Int, out: ShortArray): Int {
        if (length != 481 || packet[offset].toInt() != 0x4F) return 0
        used.incrementAndGet()
        for (i in 0 until 960) {
            val v = Bytes.u16(packet, offset + 1 + (i / 4) * 2).toShort()
            for (c in 0 until channels) out[i * channels + c] = v
        }
        return 960
    }
    override fun close() = Unit
}

private class CollectSink : WfasAudioSink {
    val samples = AtomicLong()

    @Volatile
    var peak = 0
    override fun open(sampleRate: Int, channels: Int) = true
    override fun write(samples: ShortArray, count: Int) {
        this.samples.addAndGet(count.toLong())
        for (i in 0 until count) peak = max(peak, abs(samples[i].toInt()))
    }
    override fun pendingFrames() = 0
    override fun close() = Unit
}

private fun checkAudio() {
    println("Audio: WFAS v2, PCM and the agreed payload")
    val port = freePort()
    // Over loopback, which the programs never treat as the local network: only for the test.
    val server = WfasServer(port, 48000, 2, ToneSource(), {}, "", { MarkerEncoder() }, links = WfssLinks { true })
    check("the server starts", server.start())

    val raw = DatagramSocket()
    raw.soTimeout = 1500
    val loop = InetAddress.getLoopbackAddress()
    fun say(text: String) = raw.send(DatagramPacket(text.toByteArray(Charsets.US_ASCII), text.length, loop, port))
    fun hear(): String {
        val buffer = ByteArray(1500)
        val packet = DatagramPacket(buffer, buffer.size)
        while (true) {
            raw.receive(packet)
            if (packet.length >= 10 && buffer[0].toInt() == 0x57 && buffer[1].toInt() == 0x46 && buffer[2].toInt() == 2) continue
            val text = String(buffer, 0, packet.length, Charsets.US_ASCII)
            if (text == "PING") continue
            return text
        }
    }
    say("MODE_PROBE")
    check("MODE_PROBE is answered UNICAST", hear() == "UNICAST")
    say("HELLO_FROM_CLIENT;v=3")
    check("another version is answered WFAS_INCOMPATIBLE;v=2", hear() == "WFAS_INCOMPATIBLE;v=2")
    say("CLIENT_BYE")
    raw.close()

    val sink = CollectSink()
    val decoder = MarkerDecoder()
    val client = WfasClient(loop, port, 48000, 2, sink, { decoder }, {})
    client.start()
    Thread.sleep(800)
    check("the client hears PCM", sink.samples.get() > 20_000 && sink.peak in 7000..8100, "${sink.samples.get()} samples, peak ${sink.peak}")
    check("and knows which sample it plays", client.playing() >= 0)

    val last = server.beginSwitch()
    check("the client takes the agreed payload", client.prepare(true, 2, last))
    server.completeSwitch(true, 64_000, 2)
    Thread.sleep(600)
    check("after the switch the payload is decoded", decoder.used.get() > 10, "${decoder.used.get()} packets")
    val heard = sink.samples.get()

    val again = server.beginSwitch()
    client.prepare(false, 2, again)
    server.completeSwitch(false, 0, 2)
    val usedBefore = decoder.used.get()
    Thread.sleep(500)
    check("and back to PCM", sink.samples.get() > heard && decoder.used.get() - usedBefore <= 2)

    client.stop()
    server.stop()
    println()
}

// ---------------------------------------------------------------------------
// whole sessions on loopback
// ---------------------------------------------------------------------------

/** A capture and encoder that make up frames which carry their own number. */
private class FakeSource(private val width: Int, private val height: Int, fps: Int) : WfssVideoSource {
    override val codec = Wfss.CODEC_H264
    override val sourceWidth = width
    override val sourceHeight = height
    override val nominalFps = fps

    @Volatile var bitrate = 2_000_000L
    @Volatile var fpsNow = fps
    @Volatile var scale = 100
    @Volatile private var keyWanted = true
    @Volatile private var paused = false
    @Volatile private var running = false
    val produced = AtomicLong()
    val keyframes = AtomicLong()
    private var thread: Thread? = null
    private var counter = 0L

    override fun start(sink: WfssFrameSink) {
        running = true
        thread = Thread {
            var next = System.nanoTime()
            while (running) {
                val gap = 1_000_000_000L / max(1, fpsNow)
                next += gap
                val wait = next - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt()) else next = System.nanoTime()
                if (paused || !running) continue
                val key = keyWanted
                keyWanted = false
                val budget = (bitrate / 8 / max(1, fpsNow)).toInt()
                val number = counter++
                val unit = accessUnit(number, key, if (key) min(400_000, budget * 4) else max(200, budget))
                val w = (width * scale / 100) and 1.inv()
                val h = (height * scale / 100) and 1.inv()
                produced.incrementAndGet()
                if (key) keyframes.incrementAndGet()
                sink.frame(unit, 0, unit.size, micros(), w, h, 0)
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }

    override fun configure(bitrate: Long, fps: Int, scalePercent: Int) {
        this.bitrate = bitrate
        this.fpsNow = fps
        if (scalePercent != scale) {
            scale = scalePercent
            keyWanted = true
        }
    }

    override fun requestKeyframe() {
        keyWanted = true
    }

    override fun setPaused(paused: Boolean) {
        this.paused = paused
    }

    override fun stop() {
        running = false
        thread?.join(1000)
    }
}

/** A decoder that checks every frame; costMs makes it as slow as a weak computer decoding in software. */
private class FakeSink(private val costMs: Long = 0L) : WfssVideoSink {
    val shown = AtomicLong()
    val drawn = AtomicLong()
    val damaged = AtomicLong()
    val corrupt = AtomicLong()
    val shapes = ConcurrentLinkedQueue<WfssDescriptor>()

    override fun configure(shape: WfssDescriptor, parameterSets: ByteArray?) {
        shapes.add(shape)
    }

    override fun frame(data: ByteArray, offset: Int, length: Int, captureUs: Long, key: Boolean, damaged: Boolean, show: Boolean): Boolean {
        // Decoding always costs; drawing is the part a late frame can skip.
        if (costMs > 0) Thread.sleep(if (show) costMs else costMs / 3)
        if (show) drawn.incrementAndGet()
        if (damaged) {
            this.damaged.incrementAndGet()
            return true
        }
        if (verifyUnit(data, offset, length) < 0) corrupt.incrementAndGet() else shown.incrementAndGet()
        return true
    }

    override fun stop() = Unit
}

/**
 * Sits between receiver and transmitter on the media channel: loses,
 * delays and throttles datagrams in both directions.
 */
private class Relay(private val loss: Double, private val delayUs: Long, private val capacityBps: Long) {

    private class Item(val due: Long, val data: ByteArray, val toTransmitter: Boolean) : Delayed {
        override fun getDelay(unit: TimeUnit): Long = unit.convert(due - System.nanoTime(), TimeUnit.NANOSECONDS)
        override fun compareTo(other: Delayed): Int = getDelay(TimeUnit.NANOSECONDS).compareTo(other.getDelay(TimeUnit.NANOSECONDS))
    }

    private val front = DatagramSocket(0, InetAddress.getLoopbackAddress())
    private val back = DatagramSocket(0, InetAddress.getLoopbackAddress())
    private val queue = DelayQueue<Item>()
    private val random = Random(11)
    private var receiverPort = 0
    private var transmitterPort = 0
    private var freeAtNs = 0L

    @Volatile private var running = true

    val dropped = AtomicLong()

    fun start(port: Int): Int {
        transmitterPort = port
        thread { pump(front, true) }
        thread { pump(back, false) }
        thread {
            while (running) {
                val item = queue.poll(50, TimeUnit.MILLISECONDS) ?: continue
                runCatching {
                    if (item.toTransmitter) {
                        back.send(DatagramPacket(item.data, item.data.size, InetAddress.getLoopbackAddress(), transmitterPort))
                    } else if (receiverPort != 0) {
                        front.send(DatagramPacket(item.data, item.data.size, InetAddress.getLoopbackAddress(), receiverPort))
                    }
                }
            }
        }
        return front.localPort
    }

    private fun thread(body: () -> Unit) = Thread(body).also {
        it.isDaemon = true
        it.start()
    }

    private fun pump(socket: DatagramSocket, fromReceiver: Boolean) {
        val buffer = ByteArray(2048)
        val packet = DatagramPacket(buffer, buffer.size)
        while (running) {
            packet.setData(buffer, 0, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: Exception) {
                return
            }
            if (fromReceiver) receiverPort = packet.port
            if (random.nextDouble() < loss) {
                dropped.incrementAndGet()
                continue
            }
            val now = System.nanoTime()
            var due = now + delayUs * 1000L
            if (!fromReceiver && capacityBps > 0) {
                val cost = packet.length * 8L * 1_000_000_000L / capacityBps
                val queued = synchronized(this) {
                    val free = max(freeAtNs, now) + cost
                    if (free - now > 200_000_000L) {
                        -1L
                    } else {
                        freeAtNs = free
                        free
                    }
                }
                if (queued < 0) {
                    dropped.incrementAndGet()
                    continue
                }
                due = queued + delayUs * 1000L
            }
            queue.add(Item(due, packet.data.copyOf(packet.length), fromReceiver))
        }
    }

    fun stop() {
        running = false
        front.close()
        back.close()
    }
}

private class Journey(
    val source: FakeSource,
    val sink: FakeSink,
    val last: WfssLive?,
    val view: WfssView?,
    val reason: String
)

private fun journey(
    seconds: Int,
    loss: Double = 0.0,
    delayUs: Long = 1_000L,
    capacityBps: Long = 0L,
    profile: WfssProfile = WfssProfile.SMOOTH,
    request: WfssPrefsMessage? = null,
    watchOnly: Boolean = true,
    decodeMs: Long = 0L,
    fps: Int = 30
): Journey {
    val pair = tcpPair()
    val serverLink = async {
        WfssAccept.accept(pair.server, BufferedInputStream(pair.server.getInputStream()), null, null, "Test PC", true)
    }
    val clientLink = WfssConnect.watch(pair.client, pair.client.getInputStream(), "Test phone")
    val link = serverLink.get(20, TimeUnit.SECONDS)

    val source = FakeSource(1920, 1080, fps)
    val sink = FakeSink(decodeMs)
    val relay = Relay(loss, delayUs, capacityBps)
    var last: WfssLive? = null
    var view: WfssView? = null

    val transmitter = WfssTransmitter(
        pair.server,
        link,
        WfssTransmitter.Setup(
            name = "Test PC",
            prefs = WfssPrefs(profile, WfssDim.free(50, 100), WfssDim.free(5, 30), WfssDim(true, 0, 300_000, 0), WfssAudioPref(WfssAudioPref.AUTO, 0)),
            codecs = Wfss.codecBit(Wfss.CODEC_H264),
            preferredCodec = Wfss.CODEC_H264,
            video = { source },
            audio = null,
            inputAllowed = false,
            opusAllowed = false
        ),
        object : WfssTransmitter.Listener {
            override fun live(snapshot: WfssLive) {
                last = snapshot
            }
        }
    )
    val receiver = WfssReceiver(
        pair.client,
        clientLink,
        WfssReceiver.Setup(
            name = "Test phone",
            wantVideo = true,
            wantAudio = false,
            wantInput = !watchOnly,
            codecs = Wfss.codecBit(Wfss.CODEC_H264),
            maxWidth = 0,
            maxHeight = 0,
            maxFps = 0,
            opusAllowed = false,
            request = request,
            video = sink,
            audio = null,
            mediaPort = { relay.start(it) }
        ),
        object : WfssReceiver.Listener {
            override fun view(snapshot: WfssView) {
                view = snapshot
            }
        }
    )
    val sending = async { transmitter.run() }
    val receiving = async { receiver.run() }
    Thread.sleep(seconds * 1000L)
    receiver.stop("check over")
    val reason = runCatching { receiving.get(10, TimeUnit.SECONDS) }.getOrDefault("")
    runCatching { sending.get(10, TimeUnit.SECONDS) }
    relay.stop()
    pair.close()
    return Journey(source, sink, last, view, reason)
}

private fun checkJourneys() {
    println("Whole sessions on loopback")

    val clean = journey(4)
    val shownClean = clean.sink.shown.get()
    check("a clean link shows nearly every frame", shownClean >= clean.source.produced.get() * 8 / 10 && shownClean > 60, "$shownClean of ${clean.source.produced.get()}")
    check("nothing arrives damaged or corrupted", clean.sink.corrupt.get() == 0L && clean.sink.damaged.get() == 0L)
    check("the estimate climbs above the start", (clean.last?.estimate ?: 0L) > 4_000_000L, "${(clean.last?.estimate ?: 0) / 1000} kbps")
    check("the decoder is opened by the first keyframe, with its shape", clean.sink.shapes.firstOrNull()?.let { it.width == 1920 && it.height == 1080 } == true)

    val lossy = journey(5, loss = 0.03, delayUs = 3_000L)
    val shownLossy = lossy.sink.shown.get()
    check("with 3% losses most frames are still shown", shownLossy >= lossy.source.produced.get() * 6 / 10, "$shownLossy of ${lossy.source.produced.get()}")
    check("pieces are sent again", (lossy.last?.retransmitted ?: 0L) > 0L, "${lossy.last?.retransmitted}")
    check("and what is shown is intact", lossy.sink.corrupt.get() == 0L)

    val narrow = journey(8, capacityBps = 3_000_000L, delayUs = 2_000L)
    val estimate = narrow.last?.estimate ?: 0L
    check("behind a 3 Mbps bottleneck the estimate stays near it", estimate in 800_000L..4_000_000L, "${estimate / 1000} kbps")
    check("and the picture keeps going", narrow.sink.shown.get() > 30, "${narrow.sink.shown.get()} frames")
    check("nothing shown is corrupted", narrow.sink.corrupt.get() == 0L)

    // The technical log, on for one session: one summary line a second from each side, and off again.
    val lines = ConcurrentLinkedQueue<String>()
    WfssLog.sink = { lines.add(it) }
    try {
        journey(3)
    } finally {
        WfssLog.sink = null
    }
    val tags = listOf("[tx]", "[rx-decode]", "[rx-net]")
    check("with the technical log on, each side writes its summary", tags.all { t -> lines.any { it.contains(t) } }, "${lines.size} lines")
    lines.filter { it.contains("[tx]") || it.contains("[rx-") }.take(6).forEach { println("        $it") }
    val before = lines.size
    journey(2)
    check("with the log off, nothing is written", lines.size == before)

    val asked = journey(4, request = WfssPrefsMessage(0, WfssDim.pinned(50), null, null, null))
    check("a receiver asking for half the resolution gets it, with a new configuration", asked.sink.shapes.any { it.width == 960 && it.height == 540 }, asked.sink.shapes.joinToString())

    // A decoder that needs 45 ms per drawn frame for 30 frames a second: it
    // cannot draw them all, so it decodes them all and draws the newest.
    for (profile in listOf(WfssProfile.FRAMERATE, WfssProfile.SMOOTH)) {
        val slow = journey(6, decodeMs = 45L, profile = profile)
        val slowView = slow.view
        val name = profile.label
        check("$name: a slow decoder still decodes most frames", slow.sink.shown.get() >= slow.source.produced.get() * 6 / 10, "${slow.sink.shown.get()} of ${slow.source.produced.get()}")
        check("$name: it draws only what it can, the newest", slow.sink.drawn.get() in 20L until slow.sink.shown.get(), "${slow.sink.drawn.get()} drawn")
        check("$name: and the delay does not pile up", slowView != null && slowView.decoderBehindMs < 300, "${slowView?.decoderBehindMs} ms behind")
        check("$name: what it shows is intact", slow.sink.corrupt.get() == 0L)
    }
    println()
}

// ---------------------------------------------------------------------------
// random input
// ---------------------------------------------------------------------------

/** Every parser that reads what the network brings, fed with random and mangled bytes. */
private fun checkFuzz() {
    println("Random input to every parser")
    val random = Random(1234)
    val samples = listOf(
        WfssCaps(3, 3, 1920, 1080, 60, 0x7F, 1200, "PC").encode(),
        WfssPrefsMessage(1, WfssDim.free(10, 100), WfssDim.pinned(30), null, WfssAudioPref(2, 1)).encode(),
        WfssAudio(9090, 48000, 2, 1, 64000, 3, 1).encode(),
        WfssConfig(1, 1, 640, 480, 0, 30, ByteArray(20)).encode(),
        WfssBye(1, "bye").encode()
    )
    var unexpected = 0
    var detail = ""
    fun guard(body: () -> Unit) {
        try {
            body()
        } catch (_: WssProtocolException) {
        } catch (e: Throwable) {
            unexpected++
            if (detail.isEmpty()) detail = "${e.javaClass.simpleName}: ${e.message}"
        }
    }
    val buffer = ByteArray(1500)
    repeat(60_000) { round ->
        val base = samples[round % samples.size]
        val mangled = if (round % 3 == 0) ByteArray(random.nextInt(64)) { random.nextInt().toByte() } else base.copyOf().also {
            repeat(1 + random.nextInt(4)) { _ -> if (it.isNotEmpty()) it[random.nextInt(it.size)] = random.nextInt().toByte() }
        }.let { if (random.nextBoolean()) it.copyOf(random.nextInt(it.size + 1)) else it }
        guard { WfssControl.decode(mangled) }
        guard { InputMessage.decode(if (mangled.isEmpty()) byteArrayOf(1) else mangled) }
        guard { WfssReport.read(mangled, 0, mangled.size) }
        guard { WfssDescriptor.read(mangled, 0, mangled.size) }
        guard { AnnexB.scan(mangled, 0, mangled.size, round % 2 == 0) }
        guard { AnnexB.parameterSets(mangled, 0, mangled.size, round % 2 == 1) }
    }
    check("control, input, report and descriptor parsers only ever refuse", unexpected == 0, detail)

    unexpected = 0
    detail = ""
    val sink = Collected()
    val r = WfssReassembler(FRAG, collector(sink))
    val keys = WfssMediaKeys.derive(WssCrypto.randomBytes(32), 7, transmitter = false)
    val opener = WfssOpener(keys.receiveKey, keys.receivePrefix, 7)
    var now = 1_000_000L
    repeat(100_000) { round ->
        val n = Wfss.VIDEO_HEADER_SIZE + random.nextInt(FRAG + 40)
        random.nextBytes(buffer)
        if (round % 2 == 0) {
            Bytes.put16(buffer, 8, 1 + random.nextInt(40))
            Bytes.put16(buffer, 6, random.nextInt(40))
            Bytes.put32(buffer, 2, (round / 3).toLong())
        }
        guard { r.onVideo(buffer, min(n, buffer.size), now) }
        guard { r.tick(now) }
        guard { opener.open(buffer, random.nextInt(buffer.size + 1), ByteArray(1500)) }
        now += 300
    }
    check("the reassembler and the media opener only ever refuse", unexpected == 0, detail)
    check("no forged datagram is ever opened", opener.number == 0L && opener.type == 0)
    println()
}

fun main() {
    println("WFSS v1 - protocol check")
    println()

    val temp = File(System.getProperty("java.io.tmpdir"), "wfss-check-${System.nanoTime()}")
    temp.mkdirs()
    try {
        checkWire()
        checkMedia()
        checkLan()
        checkOpening(temp)
        checkOpenings()
        checkVault(temp)
        checkHardening(temp)
        checkFrames()
        checkReassembly()
        checkEstimate()
        checkAdaptation()
        checkAudio()
        checkFuzz()
        checkJourneys()
    } finally {
        temp.deleteRecursively()
    }

    println("$checks checks, $failures failed")
    kotlin.system.exitProcess(if (failures == 0) 0 else 1)
}
