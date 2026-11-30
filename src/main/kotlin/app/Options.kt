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
import java.net.NetworkInterface
import java.util.Properties

/*
 * Module: app/settings
 *
 * Every setting of the program, the command line, and Config: the only
 * code that reads or writes the settings file. Values read from the file
 * are bounded again, as if they came from someone else.
 */

const val THEME_LIGHT = "light"
const val THEME_DARK = "dark"
const val THEME_SYSTEM = "system"

/** Linux: who draws the title bar of the windows: this program (default) or the desktop. */
const val TITLE_BAR_PROGRAM = "program"
const val TITLE_BAR_SYSTEM = "system"

const val LINK_AUTO = "auto"
const val LINK_USB = "usb"
const val LINK_WIFI = "wifi"

/** Who may watch without having paired: nobody, after a yes from the person here, anyone. */
const val WATCH_PAIRED = "paired"
const val WATCH_ASK = "ask"
const val WATCH_OPEN = "open"

/** Whether the sound may travel compressed. */
const val AUDIO_AUTO = "auto"
const val AUDIO_NEVER = "never"
const val AUDIO_ALWAYS = "always"

/** Where the sound comes from: what this PC plays (native engine), or a virtual cable (legacy). */
const val CAPTURE_NATIVE = "native"
const val CAPTURE_CABLE = "cable"

/**
 * Every setting of the program. Only these are ever written to disk, by
 * Config, without a date and readable by the owner only.
 */
data class Options(
    val port: Int = 5000,
    val name: String = "",
    val video: Boolean = true,

    // The picture: each dimension Auto between a minimum and the value, or fixed at the value.
    val fps: Int = 60,
    val autoFps: Boolean = true,
    val minFps: Int = 5,
    val scale: Int = 100,
    val autoScale: Boolean = true,
    val minScale: Int = 50,
    val bitrate: Long = 10_000_000L,
    val autoBitrate: Boolean = true,
    val minBitrate: Long = 300_000L,
    val maxBitrate: Long = 0L,
    val profile: String = WfssProfile.DEFAULT.key,
    val hevc: Boolean = false,

    // Capture and encoder.
    val dda: Boolean = false,
    val display: Int = 0,
    val encoder: String? = null,
    val gpu: Boolean = false,
    val oversample: Int = 2,
    val speed: String = "p4",
    val quality: Int = 21,
    val stats: Boolean = true,
    /** The technical log to the terminal (WfssLog): off unless asked for. */
    val debugLog: Boolean = false,

    // Network.
    val linkMode: String = LINK_AUTO,
    /** One network interface to listen on, by its system name; empty: the physical ones, automatically. */
    val listenOn: String = "",
    val mdns: Boolean = true,

    // Sound.
    val audioPort: Int = 0,
    val audioRate: Int = 48000,
    val audioChannels: Int = 2,
    val audioInternal: Boolean = true,
    /** CAPTURE_NATIVE, or CAPTURE_CABLE: read the output device named in audioCable (platform/AudioCable). */
    val audioCapture: String = CAPTURE_NATIVE,
    /** The output device to read (a virtual cable, usually); empty: the usual one of this system (VirtualCable.defaultDevice). */
    val audioCable: String = "",
    val audioMuteLocal: Boolean = false,
    val audioCompression: String = AUDIO_AUTO,
    val audioOpusBitrate: Long = 0L,
    val audioOpen: Boolean = false,

    // Who may do what.
    val input: Boolean = false,
    val watch: String = WATCH_ASK,

    // Receiving.
    val rxAudio: Boolean = true,
    val rxControl: Boolean = false,
    val rxProfile: String = "",

    // Window.
    val theme: String = THEME_SYSTEM,
    val accent: Long = 0L,
    val closeToTray: Boolean = true,
    val startMinimized: Boolean = false,
    /** Linux: TITLE_BAR_PROGRAM or TITLE_BAR_SYSTEM; read once, at start. */
    val titleBar: String = TITLE_BAR_PROGRAM
) {

    /** The sound may be compressed when both sides agree. */
    val opusAllowed: Boolean get() = audioCompression != AUDIO_NEVER

    /** What this side allows, as WFSS preferences. */
    fun prefs(): WfssPrefs {
        val pct = scale.coerceIn(10, 100).toLong()
        val rate = fps.coerceIn(1, 240).toLong()
        return WfssPrefs(
            profile = WfssProfile.named(profile),
            scale = if (autoScale) WfssDim.free(minScale.toLong().coerceIn(10, pct), pct) else WfssDim.pinned(pct),
            fps = if (autoFps) WfssDim.free(minFps.toLong().coerceIn(1, rate), rate) else WfssDim.pinned(rate),
            bitrate = if (autoBitrate) {
                WfssDim(true, bitrate.coerceAtLeast(100_000L), minBitrate.coerceAtLeast(100_000L), maxBitrate.coerceAtLeast(0L))
            } else {
                WfssDim.pinned(bitrate.coerceAtLeast(100_000L))
            },
            audio = when (audioCompression) {
                AUDIO_NEVER -> WfssAudioPref(WfssAudioPref.PCM, 0)
                AUDIO_ALWAYS -> WfssAudioPref(WfssAudioPref.OPUS, audioOpusBitrate)
                else -> WfssAudioPref(WfssAudioPref.AUTO, audioOpusBitrate)
            }
        )
    }
}

fun parse(args: Array<String>, base: Options = Options()): Options {
    var o = base
    var i = 0
    fun next(flag: String): String {
        if (i + 1 >= args.size) error("$flag needs a value")
        i++
        return args[i]
    }
    fun number(flag: String): Int = next(flag).toIntOrNull() ?: error("$flag needs a whole number")
    fun mbps(flag: String): Long = ((next(flag).toDoubleOrNull() ?: error("$flag needs a number of Mbps")) * 1_000_000).toLong()

    while (i < args.size) {
        when (val a = args[i]) {
            "--port" -> o = o.copy(port = number(a).coerceIn(1024, 65535))
            "--name" -> o = o.copy(name = WssText.clean(next(a)))
            "--profile" -> {
                val wanted = next(a)
                val found = WfssProfile.entries.firstOrNull { it.key == wanted.lowercase().filter { c -> c.isLetter() } }
                    ?: error("unknown --profile: $wanted (reading | framerate | smooth)")
                o = o.copy(profile = found.key)
            }
            "--fps" -> o = o.copy(fps = number(a).coerceIn(1, 240), autoFps = false)
            "--max-fps" -> o = o.copy(fps = number(a).coerceIn(1, 240), autoFps = true)
            "--min-fps" -> o = o.copy(minFps = number(a).coerceIn(1, 240))
            "--bitrate" -> o = o.copy(bitrate = mbps(a), autoBitrate = false)
            "--max-bitrate" -> o = o.copy(maxBitrate = mbps(a), autoBitrate = true)
            "--min-bitrate" -> o = o.copy(minBitrate = mbps(a))
            "--scale" -> {
                val v = next(a).toDoubleOrNull() ?: error("--scale needs a number")
                val pct = (if (v <= 1.0) v * 100 else v).toInt().coerceIn(10, 100)
                o = o.copy(scale = pct, autoScale = false)
            }
            "--half" -> o = o.copy(scale = 50, autoScale = false)
            "--auto" -> o = o.copy(autoFps = true, autoScale = true, autoBitrate = true)
            "--hevc" -> o = o.copy(hevc = true)
            "--h264" -> o = o.copy(hevc = false)
            "--ddagrab" -> o = o.copy(dda = true)
            "--gdigrab" -> o = o.copy(dda = false)
            "--display" -> o = o.copy(display = number(a).coerceAtLeast(0))
            "--encoder" -> {
                val name = next(a)
                if (!Encoders.plausible(name)) error("--encoder: \"$name\" is not the name of an ffmpeg encoder")
                o = o.copy(encoder = name)
            }
            "--speed" -> {
                val value = next(a).lowercase()
                if (value !in Encoders.PRESETS) error("unknown --speed: $value (p1 .. p7)")
                o = o.copy(speed = value)
            }
            "--quality" -> o = o.copy(quality = number(a).coerceIn(0, 51))
            "--no-stats" -> o = o.copy(stats = false)
            "--debug" -> o = o.copy(debugLog = true)
            "--video" -> o = o.copy(video = true)
            "--no-video" -> o = o.copy(video = false)
            "--gpu" -> o = o.copy(gpu = true, dda = true)
            "--no-gpu" -> o = o.copy(gpu = false)
            "--oversample" -> o = o.copy(oversample = number(a).coerceIn(1, 4))
            "--gpu-native" -> o = o.copy(gpu = true, dda = true)
            // The route through an external ffmpeg program is gone: everything runs inside this process.
            "--gpu-ffmpeg" -> {
                System.err.println("$a is no longer available: --gpu keeps the frames on the card inside this program")
                o = o.copy(gpu = true, dda = true)
            }
            "--ffmpeg" -> {
                next(a)
                System.err.println("$a is ignored: this program never starts another one")
            }
            "--listen-on" -> {
                val name = next(a)
                if (name.length > 64 || !name.all { it.isLetterOrDigit() || it in "-_.:{}" }) error("--listen-on: \"$name\" is not an interface name")
                o = o.copy(listenOn = name)
            }
            "--usb" -> o = o.copy(linkMode = LINK_USB)
            "--no-usb" -> o = o.copy(linkMode = LINK_WIFI)
            "--link" -> {
                val mode = next(a).lowercase()
                if (mode !in listOf(LINK_AUTO, LINK_USB, LINK_WIFI)) error("unknown --link: $mode (auto | usb | wifi)")
                o = o.copy(linkMode = mode)
            }
            "--mdns" -> o = o.copy(mdns = true)
            "--no-mdns" -> o = o.copy(mdns = false)
            "--audio-port" -> o = o.copy(audioPort = number(a).coerceIn(0, 65535))
            "--audio" -> o = o.copy(audioPort = 9090)
            "--no-audio" -> o = o.copy(audioPort = 0)
            "--audio-rate" -> o = o.copy(audioRate = number(a).coerceIn(8000, 192000))
            "--audio-channels" -> o = o.copy(audioChannels = number(a).coerceIn(1, 2))
            "--audio-external" -> o = o.copy(audioInternal = false)
            "--audio-internal" -> o = o.copy(audioInternal = true)
            "--audio-mute-local" -> o = o.copy(audioMuteLocal = true)
            "--audio-native" -> o = o.copy(audioCapture = CAPTURE_NATIVE)
            "--audio-cable" -> o = o.copy(audioCapture = CAPTURE_CABLE)
            "--audio-cable-name" -> {
                val name = next(a).trim()
                if (!VirtualCable.plausible(name)) error("not a name of a sound device: $name")
                o = o.copy(audioCapture = CAPTURE_CABLE, audioCable = name)
            }
            "--audio-never-compressed" -> o = o.copy(audioCompression = AUDIO_NEVER)
            "--audio-opus" -> o = o.copy(audioCompression = AUDIO_ALWAYS, audioOpusBitrate = (next(a).toIntOrNull() ?: 0) * 1000L)
            "--audio-open" -> o = o.copy(audioOpen = true)
            "--input" -> o = o.copy(input = true)
            "--no-input" -> o = o.copy(input = false)
            "--watch" -> {
                val mode = next(a).lowercase()
                if (mode !in listOf(WATCH_PAIRED, WATCH_ASK, WATCH_OPEN)) error("unknown --watch: $mode (paired | ask | open)")
                o = o.copy(watch = mode)
            }
            "--no-receive-audio" -> o = o.copy(rxAudio = false)
            "--control" -> o = o.copy(rxControl = true)
            // Flags of the old stream format: nothing to set any more.
            "--tune", "--send-buffer", "--gop" -> {
                next(a)
                System.err.println("$a belongs to the old stream format and is ignored: the picture now adapts by itself")
            }
            "--intra-refresh", "--no-intra-refresh", "--pipeline", "--no-pipeline", "--x11", "--wayland" ->
                System.err.println("$a is ignored in this version")
            "--help", "-h" -> {
                usage()
                kotlin.system.exitProcess(0)
            }
            else -> error("unknown option: $a")
        }
        i++
    }
    return o
}

fun usage() {
    println(
        """
        wifi screen streaming - desktop (WFSS v1)

          (no flags)            opens the window
          --gui                 opens the window
          --cli                 transmitter in the terminal
          --receive <addr>      receive the screen of <addr>[:port] in a window
          --pair                with --receive: pair first, asking for the PIN (not echoed)
                                with --cli: open a pairing window and print the PIN
          --unverified          with --receive: watch a transmitter that is not paired, without verification
          --pin <pin>           like --pair, but the PIN is visible to other users (ps) and in the shell history

        picture (each dimension is Auto unless fixed)
          --profile <p>         reading | framerate | smooth          (default smooth)
          --fps <n>             fixed frame rate
          --max-fps <n>         Auto up to n                          (default 60)
          --min-fps <n>         Auto down to n                        (default 5)
          --scale <f>           fixed scale, 0.5 or 50 for half
          --half                fixed scale 50%
          --bitrate <mbps>      fixed bitrate
          --max-bitrate <mbps>  Auto up to this                       (default: what the picture needs)
          --min-bitrate <mbps>  Auto down to this                     (default 0.3)
          --auto                every dimension back to Auto
          --hevc / --h264       preferred codec                       (default H.264)
          --no-video            no picture: the PC only takes commands

        capture and encoder
          --ddagrab / --gdigrab Windows capture method
          --display <n>         display index                         (default 0)
          --encoder <name>      force an encoder, e.g. h264_nvenc, libx264
          --speed <p>           nvenc preset p1..p7                    (default p4)
          --quality <n>         quantizer for encoders that need one  (default 21)
          --gpu                 Windows only: capture and encode on the graphics card
          --oversample <n>      with --gpu: capture n times the frame rate (default 2)
          --debug               technical log to the terminal: counts and timings of
                                every part, never the picture, the sound or any key;
                                nothing is written to a file

          On Linux the screen is captured only through the desktop portal of a
          Wayland session (PipeWire). X11 is refused: this program does not run
          on an X11 session, not even through XWayland.

        network (local network only, names are never resolved)
          --port <n>            control port                          (default 5000)
          --name <text>         the name other devices see            (default: "Windows PC", "Mac" or "Linux PC")
          --link <m>            auto | usb | wifi                     (default auto)
          --usb / --no-usb      shorthand for --link usb / wifi
          --listen-on <iface>   only this network interface (by default: Wi-Fi, Ethernet and USB,
                                never VPNs, container or VM bridges, overlay networks or loopback)
          --no-mdns             do not announce this PC on the local network

        who may connect
          --watch <m>           paired | ask | open                   (default ask)
                                paired  only paired devices
                                ask     unpaired devices may watch after a yes here
                                open    anyone on the local network may watch
          --input               paired devices may use mouse and keyboard
          --no-input            nobody may                            (default)

        sound (WFAS v2, unchanged on the wire, not encrypted)
          --audio               serve the sound on port 9090
          --audio-port <n>      serve the sound on port n
          --no-audio            no sound                              (default)
          --audio-rate <n>      sample rate                           (default 48000)
          --audio-channels <n>  1 or 2                                (default 2)
          --audio-mute-local    mute this PC while the sound is sent
          --audio-never-compressed   always PCM
          --audio-opus <kbps>   always Opus towards WiFi Screen Streaming receivers
          --audio-open          also serve WiFi Audio Streaming clients, not only
                                the receiver of the session
          --audio-external      do not serve the sound, only announce the port
          --audio-cable         legacy: read one output device, a virtual cable, instead of
                                what this PC plays (Windows: "CABLE Input (VB-Audio Virtual
                                Cable)", macOS: "BlackHole 2ch", Linux: the sink VirtualCable);
                                only that device is read, and it is never muted
          --audio-cable-name <device>   the same, with another output device (as listed in the
                                settings: a sink name on Linux, the device name elsewhere)
          --audio-native        what this PC plays, with the native engine (default)

        receiving
          --no-receive-audio    do not play the sound
          --control             send mouse and keyboard (needs pairing)
        """.trimIndent()
    )
}

enum class LinkKind { USB, NORMAL, VIRTUAL }

data class LocalAddress(val address: String, val kind: LinkKind, val via: String) {

    val label: String
        get() = when (kind) {
            LinkKind.USB -> "USB cable"
            LinkKind.VIRTUAL -> "virtual"
            LinkKind.NORMAL -> ""
        }

    override fun toString(): String = if (label.isEmpty()) address else "$address  ($label)"
}

private fun classify(name: String, display: String, address: String): LinkKind {
    val text = (name + " " + display).lowercase()
    if (text.contains("rndis") || text.contains("remote ndis") || text.contains("android") ||
        text.contains("usb") || address.startsWith("192.168.42.")
    ) return LinkKind.USB
    if (text.contains("vethernet") || text.contains("hyper-v") || text.contains("wsl") ||
        text.contains("virtualbox") || text.contains("vmware") || text.contains("docker") ||
        text.contains("loopback") || text.contains("tailscale") || text.contains("zerotier")
    ) return LinkKind.VIRTUAL
    return LinkKind.NORMAL
}

/**
 * Which interfaces this PC treats as the local network: automatically the
 * physical ones (Wi-Fi, Ethernet, a phone's USB link), never a VPN, a
 * container or VM bridge, an overlay network or loopback; or the single
 * interface the person chose in the settings. Set from the options when
 * they are loaded or changed.
 */
object DesktopLinks {

    @Volatile
    var listenOn: String = ""

    val rule = WfssLinks { nif ->
        val chosen = listenOn
        if (chosen.isNotEmpty()) {
            runCatching { nif.isUp && nif.name == chosen }.getOrDefault(false)
        } else {
            Lan.PHYSICAL.allows(nif)
        }
    }

    /** One interface as the settings page shows it. */
    class Interface(val name: String, val display: String, val addresses: List<String>, val automatic: Boolean)

    /** Every interface that is up and has a private IPv4 address, allowed automatically or not. */
    fun all(): List<Interface> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .mapNotNull { nif ->
                val v4 = nif.inetAddresses.toList().filter { it.address.size == 4 && Lan.isLocal(it) }.mapNotNull { it.hostAddress }
                if (v4.isEmpty()) null else Interface(nif.name, nif.displayName ?: nif.name, v4, Lan.PHYSICAL.allows(nif))
            }
    }.getOrDefault(emptyList())
}

fun localAddresses(): List<LocalAddress> = runCatching {
    // Only addresses of the allowed interfaces: anything else is never listened on, announced or shown.
    val byAddress = NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { nif -> nif.inetAddresses.toList().map { it to nif } }
        .toMap()
    Lan.localAddresses(DesktopLinks.rule).mapNotNull { entry ->
        val address = entry.address
        val nif = byAddress[address] ?: return@mapNotNull null
        val host = address.hostAddress ?: return@mapNotNull null
        LocalAddress(host, classify(nif.name, nif.displayName ?: "", host), nif.displayName ?: nif.name)
    }.sortedBy { it.kind.ordinal }
}.getOrDefault(emptyList())

fun describeLocal(address: String?): LocalAddress? =
    if (address == null) null else localAddresses().firstOrNull { it.address == address }

/**
 * The name this PC shows to the other devices: the one set in the settings,
 * otherwise only the kind of system ("Windows PC", "Mac", "Linux PC"). The
 * computer's own name is never used by default: it often carries the name
 * of its owner ("marco-laptop"), and this name is announced to the whole
 * local network. The settings say how to choose one.
 */
fun deviceName(o: Options): String {
    WssText.clean(o.name).takeIf { it.isNotBlank() }?.let { return it }
    return neutralName()
}

/** A default name that says nothing about who owns this PC. */
fun neutralName(): String {
    val os = System.getProperty("os.name", "").lowercase()
    return when {
        os.contains("win") -> "Windows PC"
        os.contains("mac") -> "Mac"
        os.contains("linux") -> "Linux PC"
        else -> "PC"
    }
}

object Config {

    fun identityFile(): File = File(file().parentFile, "identity.key")

    /** Receivers that paired with this PC and may open a verified session with it. */
    fun devicesFile(): File = File(file().parentFile, "devices.tsv")

    /** Transmitters this PC paired with, to recognise them when it receives. */
    fun transmittersFile(): File = File(file().parentFile, "transmitters.tsv")

    /** Everything this program may ever write. Shown to the user as it is. */
    fun storedFiles(): List<File> = listOf(file(), identityFile(), devicesFile(), transmittersFile())

    fun file(): File {
        val os = System.getProperty("os.name", "").lowercase()
        val home = System.getProperty("user.home")
        val dir = when {
            // The local profile, not the roaming one: in a company domain the
            // roaming profile is copied to a server and to every PC the person
            // logs in to, and the key of this PC must stay on this PC.
            os.contains("win") -> File(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "wfss").also { leaveRoaming(it) }
            os.contains("mac") -> File("$home/Library/Application Support", "wfss")
            else -> File(System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.config", "wfss")
        }
        return File(dir, "config.properties")
    }

    @Volatile
    private var leftRoaming = false

    /** Older versions kept their files in the roaming profile: they move to the local one, and the old ones are erased. */
    private fun leaveRoaming(local: File) {
        if (leftRoaming) return
        leftRoaming = true
        val roaming = System.getenv("APPDATA")?.let { File(it, "wfss") } ?: return
        if (!roaming.isDirectory || roaming.canonicalPath == local.canonicalPath) return
        runCatching {
            for (name in listOf("config.properties", "identity.key", "devices.tsv", "transmitters.tsv")) {
                val old = File(roaming, name)
                if (!old.isFile) continue
                val target = File(local, name)
                if (!target.exists()) PrivateFile.write(target, old.readBytes())
                runCatching {
                    java.io.RandomAccessFile(old, "rw").use { raw ->
                        raw.write(ByteArray(old.length().coerceAtMost(1L shl 20).toInt()))
                        raw.fd.sync()
                    }
                }
                old.delete()
            }
            PrivateFile.sweep(roaming)
            roaming.takeIf { it.list()?.isEmpty() == true }?.delete()
        }
    }

    fun load(): Options {
        val f = file()
        if (!f.isFile) return Options()
        val p = Properties()
        runCatching { f.inputStream().use { p.load(it) } }.onFailure { return Options() }

        fun int(key: String, fallback: Int) = p.getProperty(key)?.toIntOrNull() ?: fallback
        fun lng(key: String, fallback: Long) = p.getProperty(key)?.toLongOrNull() ?: fallback
        fun bool(key: String, fallback: Boolean) = p.getProperty(key)?.toBooleanStrictOrNull() ?: fallback
        fun text(key: String, fallback: String) = p.getProperty(key)?.takeIf { it.isNotBlank() } ?: fallback
        fun choice(key: String, fallback: String, allowed: List<String>) = text(key, fallback).takeIf { it in allowed } ?: fallback

        val d = Options()
        // Settings written by the previous version: bitrate in bps as Int, scale as a factor.
        val oldScale = p.getProperty("scale")?.toDoubleOrNull()?.takeIf { it <= 1.0 }?.let { (it * 100).toInt() }
        return Options(
            port = int("port", d.port).coerceIn(1024, 65535),
            name = WssText.clean(text("name", d.name)),
            video = bool("video", d.video),
            fps = int("fps", d.fps).coerceIn(1, 240),
            autoFps = bool("autoFps", d.autoFps),
            minFps = int("minFps", d.minFps).coerceIn(1, 240),
            scale = (oldScale ?: int("scale", d.scale)).coerceIn(10, 100),
            autoScale = bool("autoScale", d.autoScale),
            minScale = int("minScale", d.minScale).coerceIn(10, 100),
            bitrate = lng("bitrate", d.bitrate).coerceIn(100_000L, 500_000_000L),
            autoBitrate = bool("autoBitrate", d.autoBitrate),
            minBitrate = lng("minBitrate", d.minBitrate).coerceIn(100_000L, 500_000_000L),
            maxBitrate = lng("maxBitrate", d.maxBitrate).coerceIn(0L, 500_000_000L),
            profile = choice("profile", d.profile, WfssProfile.entries.map { it.key }),
            hevc = bool("hevc", d.hevc),
            dda = bool("dda", d.dda),
            display = int("display", d.display).coerceAtLeast(0),
            encoder = p.getProperty("encoder")?.takeIf { it.isNotBlank() && Encoders.plausible(it) },
            gpu = bool("gpu", d.gpu),
            oversample = int("oversample", d.oversample).coerceIn(1, 4),
            speed = choice("speed", d.speed, Encoders.PRESETS),
            quality = int("quality", d.quality).coerceIn(0, 51),
            stats = bool("stats", d.stats),
            debugLog = bool("debugLog", d.debugLog),
            linkMode = choice("linkMode", d.linkMode, listOf(LINK_AUTO, LINK_USB, LINK_WIFI)),
            listenOn = text("listenOn", d.listenOn).take(64).filter { it.isLetterOrDigit() || it in "-_.:{}" },
            mdns = bool("mdns", d.mdns),
            audioPort = int("audioPort", d.audioPort).coerceIn(0, 65535),
            audioRate = int("audioRate", d.audioRate).coerceIn(8000, 192000),
            audioChannels = int("audioChannels", d.audioChannels).coerceIn(1, 2),
            audioInternal = bool("audioInternal", d.audioInternal),
            audioMuteLocal = bool("audioMuteLocal", d.audioMuteLocal),
            audioCapture = choice("audioCapture", d.audioCapture, listOf(CAPTURE_NATIVE, CAPTURE_CABLE)),
            audioCable = text("audioCable", d.audioCable).trim().takeIf { VirtualCable.plausible(it) } ?: d.audioCable,
            audioCompression = choice("audioCompression", d.audioCompression, listOf(AUDIO_AUTO, AUDIO_NEVER, AUDIO_ALWAYS)),
            audioOpusBitrate = lng("audioOpusBitrate", d.audioOpusBitrate).coerceIn(0L, 128_000L),
            audioOpen = bool("audioOpen", d.audioOpen),
            input = bool("input", d.input),
            watch = choice("watch", d.watch, listOf(WATCH_PAIRED, WATCH_ASK, WATCH_OPEN)),
            rxAudio = bool("rxAudio", d.rxAudio),
            rxControl = bool("rxControl", d.rxControl),
            rxProfile = p.getProperty("rxProfile")?.takeIf { it in WfssProfile.entries.map { e -> e.key } } ?: "",
            theme = choice("theme", d.theme, listOf(THEME_LIGHT, THEME_DARK, THEME_SYSTEM)),
            accent = lng("accent", d.accent),
            closeToTray = bool("closeToTray", d.closeToTray),
            startMinimized = bool("startMinimized", d.startMinimized),
            titleBar = choice("titleBar", d.titleBar, listOf(TITLE_BAR_PROGRAM, TITLE_BAR_SYSTEM))
        )
    }

    fun save(o: Options) {
        val values = linkedMapOf(
            "port" to o.port, "name" to o.name, "video" to o.video,
            "fps" to o.fps, "autoFps" to o.autoFps, "minFps" to o.minFps,
            "scale" to o.scale, "autoScale" to o.autoScale, "minScale" to o.minScale,
            "bitrate" to o.bitrate, "autoBitrate" to o.autoBitrate, "minBitrate" to o.minBitrate, "maxBitrate" to o.maxBitrate,
            "profile" to o.profile, "hevc" to o.hevc,
            "dda" to o.dda, "display" to o.display, "encoder" to (o.encoder ?: ""),
            "gpu" to o.gpu, "oversample" to o.oversample,
            "speed" to o.speed, "quality" to o.quality, "stats" to o.stats, "debugLog" to o.debugLog,
            "linkMode" to o.linkMode, "listenOn" to o.listenOn, "mdns" to o.mdns,
            "audioPort" to o.audioPort, "audioRate" to o.audioRate, "audioChannels" to o.audioChannels,
            "audioInternal" to o.audioInternal, "audioMuteLocal" to o.audioMuteLocal,
            "audioCapture" to o.audioCapture, "audioCable" to o.audioCable,
            "audioCompression" to o.audioCompression, "audioOpusBitrate" to o.audioOpusBitrate, "audioOpen" to o.audioOpen,
            "input" to o.input, "watch" to o.watch,
            "rxAudio" to o.rxAudio, "rxControl" to o.rxControl, "rxProfile" to o.rxProfile,
            "theme" to o.theme, "accent" to o.accent, "closeToTray" to o.closeToTray, "startMinimized" to o.startMinimized, "titleBar" to o.titleBar
        )
        // Properties.store() stamps the file with the current date: the
        // lines are written by hand so the settings say nothing about when
        // they were last touched.
        val text = buildString {
            appendLine("# wifi screen streaming")
            values.forEach { (key, value) -> appendLine(key + "=" + escape(value.toString())) }
        }
        runCatching { PrivateFile.write(file(), text.toByteArray(Charsets.ISO_8859_1)) }
    }

    private fun escape(value: String): String {
        val out = StringBuilder()
        for (c in value) {
            when {
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '=' || c == ':' || c == '#' || c == '!' -> out.append('\\').append(c)
                c.code < 0x20 || c.code > 0x7E -> out.append("\\u").append(String.format("%04x", c.code))
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /**
     * Removes everything this program stored: settings, identity, paired
     * devices. Each file is overwritten before it is removed; on a disk that
     * keeps old blocks around (most SSDs) that is the best a program can do.
     */
    fun eraseAll(): Boolean {
        var clean = true
        for (f in storedFiles()) {
            if (!f.exists()) continue
            runCatching {
                val size = f.length().coerceAtMost(1L shl 20).toInt()
                java.io.RandomAccessFile(f, "rw").use { raw ->
                    raw.write(ByteArray(size))
                    raw.fd.sync()
                }
            }
            if (!f.delete()) clean = false
        }
        // The wrapping key the system keystore holds for this program goes too.
        runCatching { DesktopVault.current?.forget() }
        val folder = file().parentFile
        if (folder != null) {
            PrivateFile.sweep(folder)
            runCatching { folder.takeIf { it.isDirectory && it.list()?.isEmpty() == true }?.delete() }
        }
        return clean
    }
}
