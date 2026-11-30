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
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameGrabber
import java.nio.ShortBuffer
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Line
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine

/*
 * Module: platform/audio-cable
 *
 * The legacy way of WiFi Audio Streaming, as an alternative to the native
 * engine: the sound is read from one output device the person picks from a
 * list, usually a virtual cable they send the programs they want heard on
 * the other side to. Useful where the loopback of the whole output is not
 * what is wanted, or does not work.
 *  - Linux: the sinks of PulseAudio or PipeWire. The monitor of the chosen
 *    one is read through the native engine's PulseAudio client (the ffmpeg
 *    build in use has no PulseAudio input). A button creates a null sink,
 *    "VirtualCable", through the sound server's API, until the end of the
 *    desktop session.
 *  - Windows: the output devices (render endpoints). The chosen one is read
 *    by WASAPI loopback in the native engine; with VB-Audio Virtual Cable
 *    that is "CABLE Input", where the programs to send play.
 *  - macOS: the devices that can be both played to and read from, such as
 *    BlackHole, read with ffmpeg's AVFoundation input.
 *
 * Unlike the original, this never starts a program (no pactl, no shell),
 * never changes the default output or input of the system, never mutes the
 * device it reads, and never falls back to another device: only the device
 * chosen is read, and if it is not there the sound simply does not start,
 * with a reason. Only output devices are listed on Linux and Windows, so a
 * microphone cannot be picked there; on macOS a device with a microphone of
 * its own (a headset) is marked as such.
 */
object VirtualCable {

    private val os = System.getProperty("os.name", "").lowercase()
    private val windows = os.contains("win")
    private val mac = os.contains("mac")

    /** The sink created on Linux. */
    const val LINUX_SINK = "VirtualCable"

    /** One device of the list. */
    data class Device(
        /** What is stored and opened: a sink name, a Windows device name, a macOS device name. */
        val name: String,
        /** What is shown. */
        val label: String,
        /** Looks like a virtual cable by its name. */
        val virtual: Boolean,
        /** macOS only: the device also records, from a microphone of its own perhaps. */
        val records: Boolean = false
    )

    /** What is chosen when nothing was. */
    fun defaultDevice(): String = when {
        windows -> "CABLE Input (VB-Audio Virtual Cable)"
        mac -> "BlackHole 2ch"
        else -> LINUX_SINK
    }

    /** The chosen device. A Linux source name of an earlier version ("x.monitor") counts as its sink. */
    fun device(o: Options): String = o.audioCable.removeSuffix(".monitor").ifBlank { defaultDevice() }

    /** Where the programs must play for their sound to go through the cable: the device itself. */
    fun playTo(o: Options): String = device(o)

    /** How to get the cable, in a sentence: shown in the settings and in errors. */
    fun howTo(): String = when {
        windows -> "Install VB-Audio Virtual Cable, send the programs to \"CABLE Input\" and choose it in the list."
        mac -> "Install BlackHole 2ch, send the programs to it (or to a multi-output device that includes it) and choose it " +
            "in the list. macOS asks once to allow this program to use it, as for a microphone."
        else -> "Create the cable with the button, or choose another output in the list. Then send the programs to it " +
            "(in the sound settings, pavucontrol or qpwgraph)."
    }

    private val cableWords = listOf("cable", "vb-audio", "virtual", "blackhole", "loopback", "soundflower", "null")

    private fun looksVirtual(vararg names: String): Boolean =
        names.any { name -> name == LINUX_SINK || cableWords.any { name.contains(it, ignoreCase = true) } }

    /** The devices that can be chosen, cables first; null when they cannot be listed now. */
    fun devices(): List<Device>? {
        val found = (if (mac) macDevices() else AudioEngine.listOutputs()?.map { (name, label) -> Device(name, label, looksVirtual(name, label)) })
            ?: return null
        return found.sortedWith(compareByDescending<Device> { it.virtual }.thenBy { it.label.lowercase() })
    }

    /** macOS: the sound devices Java sees that can be played to and read from (BlackHole is both). */
    private fun macDevices(): List<Device>? = runCatching {
        AudioSystem.getMixerInfo()
            .filterNot { it.name.startsWith("Port", ignoreCase = true) }
            .filter { info ->
                val mixer = AudioSystem.getMixer(info)
                mixer.isLineSupported(Line.Info(SourceDataLine::class.java)) && mixer.isLineSupported(Line.Info(TargetDataLine::class.java))
            }
            .map { Device(it.name, it.name, looksVirtual(it.name, it.description ?: ""), records = true) }
            .distinctBy { it.name }
    }.getOrNull()

    enum class Status { FOUND, MISSING, UNKNOWN }

    /** Whether the named device is in the list right now. */
    fun status(name: String): Status {
        if (name.isBlank()) return Status.MISSING
        val list = devices() ?: return Status.UNKNOWN
        return if (list.any { it.name == name }) Status.FOUND else Status.MISSING
    }

    /** Linux only: creates the null sink through the sound server's API. Null when done, the reason otherwise. */
    fun create(): String? =
        if (windows || mac) "the program creates a virtual cable only on Linux: ${howTo()}" else AudioEngine.createCable(LINUX_SINK)

    /** Only names that cannot be mistaken for options of the capture: printable, short. */
    fun plausible(name: String): Boolean {
        val bare = name.removeSuffix(".monitor")
        return bare.length in 1..120 && bare.none { it.isISOControl() } &&
            (windows || mac || (bare.length <= 64 && bare.all { it.isLetterOrDigit() || it in "._-" }))
    }

    fun source(o: Options): WfasAudioSource = CableAudioSource(o.audioRate, o.audioChannels, device(o))
}

/**
 * The sound of the chosen output device, as a WFAS source. Linux and
 * Windows read it with the native engine; macOS with ffmpeg, as WiFi Audio
 * Streaming's legacy engine does. start() may be called again after stop().
 */
class CableAudioSource(
    private val sampleRate: Int,
    private val channels: Int,
    private val device: String
) : WfasAudioSource {

    private val linux = LinuxDesktop.isLinux
    private val mac = System.getProperty("os.name", "").lowercase().contains("mac")
    private var engine: AudioEngine? = null
    private var grabber: FFmpegFrameGrabber? = null

    override var lastError: String = ""
        private set

    override fun start(): Boolean {
        if (!VirtualCable.plausible(device)) {
            lastError = "\"$device\" is not a name of a sound device"
            return false
        }
        return if (mac) startGrabber() else startNative()
    }

    private fun startNative(): Boolean {
        if (!AudioEngine.loadLibrary()) {
            lastError = AudioEngine.getLoadError() ?: "the native audio engine is missing"
            return false
        }
        // Linux reads the monitor of the sink; Windows the loopback of the device. Never muted.
        val target = if (linux) "$device.monitor" else device
        val made = AudioEngine(sampleRate = sampleRate, channels = channels, bufferFrames = sampleRate / 50, device = target)
        if (!made.start()) {
            lastError = "\"$device\": ${made.lastError}. ${VirtualCable.howTo()}"
            return false
        }
        engine = made
        lastError = ""
        return true
    }

    private fun startGrabber(): Boolean {
        Ff.quiet()
        // AVFoundation names an audio device as ":<name>" (no video).
        val made = FFmpegFrameGrabber(":$device")
        return try {
            made.format = "avfoundation"
            // As little buffering as ffmpeg allows: the sound must stay with the picture.
            made.setOption("probesize", "32")
            made.setOption("analyzeduration", "0")
            made.setOption("fflags", "nobuffer")
            made.setOption("thread_queue_size", "4096")
            made.setOption("avioflags", "direct")
            made.sampleRate = sampleRate
            made.audioChannels = channels
            made.sampleFormat = avutil.AV_SAMPLE_FMT_S16
            made.start()
            grabber = made
            WfssLog.d("audio") { "virtual cable \"$device\" opened with ffmpeg (${made.format}), $sampleRate Hz, $channels channels" }
            lastError = ""
            true
        } catch (e: Exception) {
            runCatching { made.release() }
            lastError = "the virtual cable \"$device\" cannot be read (${e.message}). ${VirtualCable.howTo()}"
            false
        }
    }

    override fun read(): ShortArray? {
        engine?.let { active ->
            return active.readBlocking() ?: throw IllegalStateException(active.lastError.ifBlank { "the capture stopped" })
        }
        val active = grabber ?: return null
        // A live device has no end: no frame means the cable went away (removed, or taken by the system).
        val frame = active.grabSamples() ?: throw IllegalStateException("the virtual cable \"$device\" stopped sending sound")
        // Null, not an empty array: the server then waits a moment instead of asking again at once.
        val samples = frame.samples?.firstOrNull() as? ShortBuffer ?: return null
        val count = samples.remaining()
        if (count <= 0) return null
        val out = ShortArray(count)
        val at = samples.position()
        samples.get(out)
        // The grabber reuses this buffer: what was read does not stay in it.
        for (i in 0 until count) samples.put(at + i, 0.toShort())
        return out
    }

    override fun stop() {
        engine?.let { active ->
            engine = null
            runCatching { active.stop() }
            active.wipeBuffer()
        }
        grabber?.let { active ->
            grabber = null
            runCatching { active.stop() }
            runCatching { active.release() }
        }
    }
}
