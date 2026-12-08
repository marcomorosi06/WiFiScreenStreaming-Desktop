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

/** Where the sound comes from: what this PC plays (native engine), or a virtual cable (legacy). */
const val CAPTURE_NATIVE = "native"
const val CAPTURE_CABLE = "cable"

/** The sound kept ready before the speakers, in milliseconds (receiving). */
const val SOUND_DELAY_MIN = 20
const val SOUND_DELAY_MAX = 500
const val SOUND_DELAY_DEFAULT = 80
val SOUND_DELAYS = listOf(20, 40, 80, 150, 250)

/**
 * Every setting of the program. Only these are ever written to disk, by
 * Config, without a date and readable by the owner only.
 */
data class Options(
    /** The name declared to a device when pairing (WFAS v3 13.2). */
    val name: String = "",
    val video: Boolean = true,

    // The picture: the host chooses the values (section 26) within these maxima.
    val fps: Int = 60,
    val bitrate: Long = 20_000_000L,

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
    /** One network interface to listen on, by its system name; empty: the physical ones, automatically. */
    val listenOn: String = "",

    // Sound.
    val audioInternal: Boolean = true,
    /** CAPTURE_NATIVE, or CAPTURE_CABLE: read the output device named in audioCable (platform/AudioCable). */
    val audioCapture: String = CAPTURE_NATIVE,
    /** The output device to read (a virtual cable, usually); empty: the usual one of this system (VirtualCable.defaultDevice). */
    val audioCable: String = "",
    val audioMuteLocal: Boolean = false,

    // Who may do what (the settings of section 6.7 live in the archive; these mirror them).
    /** Control may be asked on this desktop: conditions 3 and 4 of section 31.1, which no desktop has proved yet (section 38). */
    val input: Boolean = false,
    val maxViewers: Int = 4,
    /** Linux: one of SCREEN_MODES (platform/VirtualScreens). Never saved with the physical screens off (savedScreenMode). */
    val screenMode: String = SCREEN_MIRROR,
    /** Where the virtual screen goes, next to the main one: one of SCREEN_SIDES. */
    val screenSide: String = "right",
    /** A place chosen on the map: "dx,dy" from the top left of the main screen; empty: screenSide. */
    val screenPlace: String = "",
    /**
     * One each: the place of the screen of every device, "key=dx,dy;..."
     * (ScreenPlaces). The key is a hash of the code of the pair, never the
     * code or the name: the settings say nothing of who was paired.
     */
    val screenPlaces: String = "",
    /**
     * Which screen is the main one (panel and taskbar) while sharing: "" the
     * one of this PC, "new" the virtual screen (extend, only), or the key of
     * a device (one each, a hash as in screenPlaces).
     */
    val screenMain: String = "",
    val multicast: Boolean = false,
    val dscp: Boolean = true,
    val superBlocked: Boolean = false,

    // Receiving.
    val rxAudio: Boolean = true,
    val rxControl: Boolean = false,
    /** A click, a key or a scroll in the picture asks for control again after an expiry or a lock (ScreenClient). */
    val rxControlAuto: Boolean = false,
    /** Milliseconds of sound kept ready before the speakers (SOUND_DELAYS in the interface, 20 to 500 here). */
    val rxSoundDelay: Int = SOUND_DELAY_DEFAULT,

    // Window.
    val theme: String = THEME_SYSTEM,
    val accent: Long = 0L,
    val closeToTray: Boolean = false,
    val startMinimized: Boolean = false,
    /** Sharing starts by itself once WFSS is ready, as with Start on the Share page. */
    val shareAtStart: Boolean = false,
    /** Linux: TITLE_BAR_PROGRAM or TITLE_BAR_SYSTEM; read once, at start. */
    val titleBar: String = TITLE_BAR_PROGRAM,

    /**
     * Windows: the task of Windows that turns the Virtual Display Driver off
     * at every start of the PC was made (platform/VddPower).
     */
    val vddBootTask: Boolean = false
)

/** A name typed by the person: printable characters only, at most 32 bytes of UTF-8. */
fun cleanName(text: String): String {
    val kept = text.filter { !Character.isISOControl(it) && Character.getType(it) != Character.FORMAT.toInt() }.trim()
    val out = StringBuilder()
    var used = 0
    for (cp in kept.codePoints()) {
        val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
        if (used + n > 32) break
        out.appendCodePoint(cp)
        used += n
    }
    return out.toString()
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
            "--name" -> o = o.copy(name = cleanName(next(a)))
            "--fps", "--max-fps" -> o = o.copy(fps = number(a).coerceIn(1, 144))
            "--bitrate", "--max-bitrate" -> o = o.copy(bitrate = mbps(a).coerceAtLeast(100_000L))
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
            "--gpu", "--gpu-native" -> o = o.copy(gpu = true, dda = true)
            "--no-gpu" -> o = o.copy(gpu = false)
            "--oversample" -> o = o.copy(oversample = number(a).coerceIn(1, 4))
            "--listen-on" -> {
                val name = next(a)
                if (name.length > 15 || !name.all { it.isLetterOrDigit() || it in "-_.{}" }) error("--listen-on: \"$name\" is not an interface name")
                o = o.copy(listenOn = name)
            }
            "--max-viewers" -> o = o.copy(maxViewers = number(a).coerceIn(1, 16))
            "--multicast" -> o = o.copy(multicast = true)
            "--no-dscp" -> o = o.copy(dscp = false)
            "--audio" -> o = o.copy(audioInternal = true)
            "--no-audio" -> o = o.copy(audioInternal = false)
            "--audio-mute-local" -> o = o.copy(audioMuteLocal = true)
            "--audio-native" -> o = o.copy(audioCapture = CAPTURE_NATIVE)
            "--audio-cable" -> o = o.copy(audioCapture = CAPTURE_CABLE)
            "--audio-cable-name" -> {
                val name = next(a).trim()
                if (!VirtualCable.plausible(name)) error("not a name of a sound device: $name")
                o = o.copy(audioCapture = CAPTURE_CABLE, audioCable = name)
            }
            "--input" -> o = o.copy(input = true)
            "--screen" -> o = o.copy(screenMode = next(a).takeIf { it in SCREEN_MODES } ?: error("--screen is mirror, extend, only, each or each-only"))
            "--screen-side" -> o = o.copy(screenSide = next(a).takeIf { it in SCREEN_SIDES } ?: error("--screen-side is left, right, above or below"))
            "--no-input" -> o = o.copy(input = false)
            "--no-receive-audio" -> o = o.copy(rxAudio = false)
            "--control" -> o = o.copy(rxControl = true)
            "--sound-delay" -> o = o.copy(rxSoundDelay = number(a).coerceIn(SOUND_DELAY_MIN, SOUND_DELAY_MAX))
            // Flags of the protocol before WFSS on WFAS v3: nothing to set any more.
            "--port", "--profile", "--min-fps", "--min-bitrate", "--scale", "--link", "--audio-port", "--audio-rate",
            "--audio-channels", "--audio-opus", "--watch", "--tune", "--send-buffer", "--gop", "--ffmpeg" -> {
                next(a)
                System.err.println("$a belongs to the previous protocol and is ignored")
            }
            "--half", "--auto", "--hevc", "--h264", "--usb", "--no-usb", "--mdns", "--no-mdns", "--audio-external",
            "--audio-internal", "--audio-never-compressed", "--audio-open", "--intra-refresh", "--no-intra-refresh",
            "--pipeline", "--no-pipeline", "--x11", "--wayland", "--gpu-ffmpeg" ->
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
        wifi screen streaming - desktop (WFSS and WFSS-control on WFAS v3)

          (no flags)            opens the window
          --gui                 opens the window
          --cli                 share this screen from the terminal
          --pair-code           with --cli: open a pairing window and print the code
          --pair-pin            with --cli: open a pairing window and print the PIN

        picture (the values are chosen for every viewer within these maxima)
          --fps <n>             highest frame rate                    (default 60)
          --bitrate <mbps>      highest bitrate                       (default 20)
          --no-video            no picture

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
          Wayland session (PipeWire). X11 is refused.

        network (local network only, names are never resolved)
          --name <text>         the name declared when pairing        (default: "Windows PC", "Mac" or "Linux PC")
          --listen-on <iface>   only this network interface (by default: Wi-Fi, Ethernet and USB,
                                never VPNs, container or VM bridges, overlay networks or loopback)
          --max-viewers <n>     1 to 16                               (default 4)
          --multicast           one multicast stream for the viewers that can join
          --no-dscp             no DSCP marks on the packets

        who may do what (per paired device: Devices page)
          --input               control may be asked on this desktop (not proved, section 38)
          --screen <mode>       Linux, KDE Plasma: mirror (default), extend (a new virtual
                                screen for the viewers), only (the virtual screen alone,
                                the screens of this PC off, back by themselves), each
                                (a screen of its own for every device that watches, up
                                to 4, all in one picture) or each-only (each, with the
                                screens of this PC off while watched); no control
          --screen-side <side>  where the virtual screen goes: left, right, above, below
          --no-input            never                                 (default)

        sound (Opus inside WFSS, encrypted like the picture)
          --audio / --no-audio  share the sound of this PC            (default on)
          --audio-mute-local    mute this PC while the sound is sent
          --audio-cable         legacy: read one output device, a virtual cable, instead of
                                what this PC plays
          --audio-cable-name <device>   the same, with another output device
          --audio-native        what this PC plays, with the native engine (default)

        receiving
          --no-receive-audio    do not play the sound
          --sound-delay <ms>    sound kept ready before the speakers, 20 to 500
                                (default 80; less: less delay, more gaps on a busy network)
          --control             ask for control when watching (needs that side to allow it)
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
    cleanName(o.name).takeIf { it.isNotBlank() }?.let { return it }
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

    /** Files of the protocol before WFSS on WFAS v3, deleted at start (AppState.sweepOldFiles). */
    fun oldFiles(): List<File> = listOf("identity.key", "devices.tsv", "transmitters.tsv").map { File(file().parentFile, it) }

    /** Everything this program may write here. The archive is in DesktopArchive.dir(). */
    fun storedFiles(): List<File> = listOf(file())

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
        return Options(
            name = cleanName(text("name", d.name)),
            video = bool("video", d.video),
            fps = int("fps", d.fps).coerceIn(1, 144),
            bitrate = lng("bitrate", d.bitrate).coerceIn(100_000L, 500_000_000L),
            dda = bool("dda", d.dda),
            display = int("display", d.display).coerceAtLeast(0),
            encoder = p.getProperty("encoder")?.takeIf { it.isNotBlank() && Encoders.plausible(it) },
            gpu = bool("gpu", d.gpu),
            oversample = int("oversample", d.oversample).coerceIn(1, 4),
            speed = choice("speed", d.speed, Encoders.PRESETS),
            quality = int("quality", d.quality).coerceIn(0, 51),
            stats = bool("stats", d.stats),
            debugLog = bool("debugLog", d.debugLog),
            listenOn = text("listenOn", d.listenOn).take(15).filter { it.isLetterOrDigit() || it in "-_.{}" },
            audioInternal = bool("audioInternal", d.audioInternal),
            audioMuteLocal = bool("audioMuteLocal", d.audioMuteLocal),
            audioCapture = choice("audioCapture", d.audioCapture, listOf(CAPTURE_NATIVE, CAPTURE_CABLE)),
            audioCable = text("audioCable", d.audioCable).trim().takeIf { VirtualCable.plausible(it) } ?: d.audioCable,
            input = bool("input", d.input),
            maxViewers = int("maxViewers", d.maxViewers).coerceIn(1, 16),
            // Only is never where a start begins from the saved settings.
            screenMode = savedScreenMode(choice("screenMode", d.screenMode, SCREEN_MODES)),
            screenSide = choice("screenSide", d.screenSide, SCREEN_SIDES),
            screenPlace = text("screenPlace", d.screenPlace).takeIf { parsePlace(it) != null } ?: "",
            screenPlaces = ScreenPlaces.clean(text("screenPlaces", d.screenPlaces)),
            screenMain = text("screenMain", d.screenMain).takeIf { ScreenPlaces.validMain(it) } ?: "",
            multicast = bool("multicast", d.multicast),
            dscp = bool("dscp", d.dscp),
            superBlocked = bool("superBlocked", d.superBlocked),
            rxAudio = bool("rxAudio", d.rxAudio),
            rxControl = bool("rxControl", d.rxControl),
            rxControlAuto = bool("rxControlAuto", d.rxControlAuto),
            rxSoundDelay = int("rxSoundDelay", d.rxSoundDelay).coerceIn(SOUND_DELAY_MIN, SOUND_DELAY_MAX),
            theme = choice("theme", d.theme, listOf(THEME_LIGHT, THEME_DARK, THEME_SYSTEM)),
            accent = lng("accent", d.accent),
            closeToTray = bool("closeToTray", d.closeToTray),
            startMinimized = bool("startMinimized", d.startMinimized),
            shareAtStart = bool("shareAtStart", d.shareAtStart),
            titleBar = choice("titleBar", d.titleBar, listOf(TITLE_BAR_PROGRAM, TITLE_BAR_SYSTEM)),
            vddBootTask = bool("vddBootTask", d.vddBootTask)
        )
    }

    fun save(o: Options) {
        val values = linkedMapOf(
            "name" to o.name, "video" to o.video, "fps" to o.fps, "bitrate" to o.bitrate,
            "dda" to o.dda, "display" to o.display, "encoder" to (o.encoder ?: ""),
            "gpu" to o.gpu, "oversample" to o.oversample,
            "speed" to o.speed, "quality" to o.quality, "stats" to o.stats, "debugLog" to o.debugLog,
            "listenOn" to o.listenOn,
            "audioInternal" to o.audioInternal, "audioMuteLocal" to o.audioMuteLocal,
            "audioCapture" to o.audioCapture, "audioCable" to o.audioCable,
            "input" to o.input, "maxViewers" to o.maxViewers,
            "screenMode" to savedScreenMode(o.screenMode), "screenSide" to o.screenSide, "screenPlace" to o.screenPlace,
            "screenPlaces" to ScreenPlaces.clean(o.screenPlaces),
            "screenMain" to o.screenMain.takeIf { ScreenPlaces.validMain(it) }.orEmpty(),
            "multicast" to o.multicast, "dscp" to o.dscp,
            "superBlocked" to o.superBlocked,
            "rxAudio" to o.rxAudio, "rxControl" to o.rxControl, "rxControlAuto" to o.rxControlAuto, "rxSoundDelay" to o.rxSoundDelay,
            "theme" to o.theme, "accent" to o.accent, "closeToTray" to o.closeToTray, "startMinimized" to o.startMinimized, "shareAtStart" to o.shareAtStart, "titleBar" to o.titleBar,
            "vddBootTask" to o.vddBootTask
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
     * Removes the settings file (the archive is erased by AppState). Each
     * file is overwritten before it is removed; on a disk that keeps old
     * blocks around (most SSDs) that is the best a program can do.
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
        val folder = file().parentFile
        if (folder != null) {
            PrivateFile.sweep(folder)
            runCatching { folder.takeIf { it.isDirectory && it.list()?.isEmpty() == true }?.delete() }
        }
        return clean
    }
}

/** Owner-only files, written whole through a temporary file and a rename. */
object PrivateFile {

    fun write(target: File, bytes: ByteArray) {
        val dir = target.parentFile ?: throw IllegalStateException("no folder")
        if (!dir.isDirectory && !dir.mkdirs()) throw IllegalStateException("cannot create ${dir.path}")
        val tmp = File(dir, target.name + ".tmp")
        tmp.delete()
        val path = tmp.toPath()
        runCatching {
            java.nio.file.Files.createFile(
                path,
                java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
            )
        }.onFailure { tmp.createNewFile() }
        java.io.FileOutputStream(tmp).use {
            it.write(bytes)
            it.fd.sync()
        }
        java.nio.file.Files.move(path, target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    /** Removes temporary files left by a write that did not end. */
    fun sweep(folder: File) {
        folder.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { runCatching { it.delete() } }
    }
}

/**
 * The places of the screens of the devices in One each: "key=dx,dy" joined
 * by ";", at most MAX entries, the newest last. A key is the first 12 hex
 * digits of SHA-256 over a fixed label and the code of the pair: enough to
 * tell the devices of this PC apart, nothing that names them.
 */
object ScreenPlaces {
    private const val MAX = 16

    /** A value of Options.screenMain: "", "new" or a key. */
    fun validMain(v: String): Boolean = v.isEmpty() || v == "new" || (v.length == 12 && v.all { it in '0'..'9' || it in 'a'..'f' })

    fun keyOf(pairCode: String): String? {
        val code = pairCode.trim().uppercase()
        if (code.isEmpty()) return null
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(("wfss-screen-place|" + code).toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun parse(text: String): LinkedHashMap<String, Pair<Int, Int>> {
        val out = LinkedHashMap<String, Pair<Int, Int>>()
        for (entry in text.split(';')) {
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val key = entry.substring(0, eq).trim()
            if (key.length != 12 || !key.all { it in '0'..'9' || it in 'a'..'f' }) continue
            val place = parsePlace(entry.substring(eq + 1)) ?: continue
            out.remove(key)
            out[key] = place
        }
        while (out.size > MAX) out.remove(out.keys.first())
        return out
    }

    fun format(places: Map<String, Pair<Int, Int>>): String =
        places.entries.toList().takeLast(MAX).joinToString(";") { (k, v) -> "$k=${v.first},${v.second}" }

    fun clean(text: String): String = format(parse(text))

    fun get(text: String, key: String): Pair<Int, Int>? = parse(text)[key]

    /** The text with the place of [key] set, as the newest. */
    fun with(text: String, key: String, place: Pair<Int, Int>): String {
        val all = parse(text)
        all.remove(key)
        all[key] = place
        return format(all)
    }
}
