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

/*
 * Module: app/client
 *
 * This PC as R: the platform side of watching one paired device. The host
 * finds the device with the probes of WFAS v3, runs the handshake, the
 * session and the media, and checks every frame before the decoder
 * (section 24.5); this class shows the pictures, plays the sound and sends
 * the input of the viewer while control is granted.
 *
 * Declared deviation: the decoders run in this process (FFmpeg through
 * JavaCV), not in the isolated child of section 36, which is not built
 * yet (section 0.3 lists it among the conditions of release).
 */
class ScreenClient(
    private val opt: Options,
    private val host: WfssHost,
    val pair: Int,
    private val name: String,
    /** The code of the pair, the same on both devices: shown while the other one is asked. */
    private val code: String,
    private val onEvent: (String) -> Unit,
    private val onClosed: () -> Unit
) {

    private val lock = Any()
    private var window: VideoWindow? = null
    private var sink: DesktopVideoSink? = null
    private var shape: WfssDescriptor? = null
    private var decoder: WfssOpusDecoder? = null
    private var speaker: WfssSpeaker? = null
    private var sound: SyncedSound? = null
    private var audioChannels = 2
    private var pcm = ShortArray(5760 * 2)

    @Volatile
    private var muted = !opt.rxAudio

    @Volatile
    private var controlPossible = false

    @Volatile
    var controlling = false
        private set

    /**
     * The last state of control this side was told, or -1 before any. With
     * "Ask for control at the first click", a click, a key or a scroll in the
     * picture asks again only after these: never asked yet, expired (4), the
     * lock (5), busy (8), conditions gone (9); never after a no (2), Stop and
     * revoke (3), a permission lowered (7) or a release of this side (0).
     */
    @Volatile
    private var lastControlState = -1

    @Volatile
    private var lastAutoAsk = 0L

    @Volatile
    private var decoderFaults = 0

    /** Asks the host for a session with this device (a gesture of the person, section 17.1). */
    fun start() {
        val screen = runCatching { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode }.getOrNull()
        // The width is let go up to 4096: a PC in One each sends its screens side
        // by side, and the host takes the smallest wish of all the viewers, so a
        // narrow wish would blur every screen of the row. The height still
        // keeps a single screen at the size of this monitor.
        val w = maxOf((screen?.width ?: 1920), WIDE).coerceIn(16, 8192)
        val h = (screen?.height ?: 1080).coerceIn(16, 8192)
        val h265 = DesktopVideoSink.codecs() and Wfss.codecBit(Wfss.CODEC_H265) != 0
        host.watch(pair, video = true, audio = opt.rxAudio, control = opt.rxControl, h265 = h265, maxWidth = w, maxHeight = h, maxFps = 0)
    }

    fun stop() {
        host.stopWatching(pair)
        closeLocal()
    }

    /**
     * The session opened (or waits for the consent of the person on T).
     * The flows come with the first of the two events, WAITING or OPEN; an
     * OPEN after a wait carries 0xFF, "as already said".
     */
    fun opened(flows: Int) {
        if (flows != 0xFF) controlPossible = flows and 4 != 0
        val w = synchronized(lock) {
            window ?: VideoWindow("Screen of $name", handler).also { made ->
                window = made
                sink = DesktopVideoSink(made, onEvent)
                made.open()
            }
        }
        // Also when the window was already open, waiting for a yes: the line under it says what is true now.
        w.setStatus(if (controlling) "screen of $name: you are controlling" else "screen of $name: only watching")
        w.setControlGranted(controlPossible, controlling)
        w.setAsking(null)
    }

    fun waiting(flows: Int) {
        opened(flows)
        window?.setStatus("waiting for the person on $name to say yes")
        // The question on the other device shows the code of the pair: the
        // same code here tells the person there which device is asking.
        window?.setAsking(code.ifEmpty { null }?.let { name to it })
    }

    fun onVideoConfig(e: WfssEvent.VideoConfig) {
        val s = synchronized(lock) { sink } ?: return
        val d = WfssDescriptor(e.codec, e.rotation, e.width, e.height)
        if (!d.same(shape)) {
            shape = d
            runCatching { s.configure(d, null) }.onFailure {
                onEvent("decoder: ${it.message}")
                host.decoderError(pair)
            }
        }
    }

    fun onVideoFrame(e: WfssEvent.VideoFrame) {
        val s = synchronized(lock) { sink } ?: return
        val ok = runCatching { s.frame(e.data, 0, e.data.size, e.captureUs, e.key, false, true) }.getOrDefault(false)
        if (ok) {
            host.decoded(pair, e.data.size)
        } else {
            decoderFaults++
            host.decoderError(pair)
        }
        e.data.fill(0)
    }

    fun onAudioParams(e: WfssEvent.AudioParams) {
        synchronized(lock) {
            if (decoder != null && audioChannels == e.channels) return
            decoder?.close()
            sound?.close() ?: speaker?.close()
            audioChannels = e.channels
            decoder = FfOpusDecoder().takeIf { it.open(48000, e.channels) }
            speaker = JavaSoundSink(onEvent, opt.rxSoundDelay).takeIf { it.open(48000, e.channels) }
            // Always synchronised with the other devices watching (core/WfssPlayout.kt).
            sound = speaker?.let { SyncedSound(it, e.channels, 48000, opt.rxSoundDelay) }
            if (decoder == null) onEvent("sound: no Opus decoder here")
            else if (speaker == null) onEvent("sound: the speakers of this PC did not open")
            else onEvent("sound: received, Opus ${e.bitrate / 1000} kbit/s, ${if (e.channels == 1) "mono" else "stereo"}, in time with the other viewers")
        }
    }

    fun onAudioFrame(e: WfssEvent.AudioFrame) {
        val arrived = playoutNowUs()
        val (d, so) = synchronized(lock) { decoder to sound }
        if (d == null || so == null || muted) {
            e.opus.fill(0)
            return
        }
        val frames = d.decode(e.opus, 0, e.opus.size, pcm)
        if (frames > 0) so.push(e.captureUs, arrived, pcm, frames)
        e.opus.fill(0)
    }

    fun onControl(e: WfssEvent.Control) {
        lastControlState = e.state
        val w = window ?: return
        val granted = e.state == 1
        controlling = granted
        w.setControlGranted(controlPossible, granted)
        val code = e.code
        when {
            granted -> {
                // Section 40.3: the band always visible in state 1.
                w.setWarning("you are controlling the screen of $name")
                w.setStatus("screen of $name: you are controlling")
            }
            code != null && e.asking -> w.setWarning("code for the control: ${"%03d".format(code)}")
            else -> {
                w.setWarning(if (e.state in 2..9 && e.state != 6) "control: ${Wfss.controlStateText(e.state)}" else "")
                w.setStatus("screen of $name: only watching")
            }
        }
    }

    fun onState(e: WfssEvent.State) {
        val level = when {
            e.flags and 1 != 0 || e.lossPermille > 50 -> 2
            e.lossPermille > 10 || e.rtt100us > 1200 -> 1
            else -> 0
        }
        window?.setQuality(level)
    }

    /** The session ended: the window goes, and every picture it held is overwritten. */
    fun closeLocal() {
        var w: VideoWindow? = null
        var s: DesktopVideoSink? = null
        var d: WfssOpusDecoder? = null
        var sp: WfssSpeaker? = null
        var so: SyncedSound? = null
        synchronized(lock) {
            w = window
            s = sink
            d = decoder
            sp = speaker
            so = sound
            window = null
            sink = null
            decoder = null
            speaker = null
            sound = null
        }
        runCatching { so?.close() }
        runCatching { s?.stop() }
        runCatching { w?.close() }
        runCatching { d?.close() }
        runCatching { sp?.close() }
        pcm.fill(0)
        shape = null
        controlling = false
    }

    private val handler = object : VideoWindow.Handler {
        override fun input(message: InputMessage) {
            if (!controlling) {
                askAtFirstClick(message)
                return
            }
            when (message) {
                is InputMessage.MoveAbsolute -> host.input(pair, Wfss.INPUT_ABS, message.x, message.y)
                is InputMessage.MoveRelative -> host.input(pair, Wfss.INPUT_REL, message.dx, message.dy)
                is InputMessage.ButtonDown -> host.input(pair, Wfss.INPUT_BUTTON, message.button, 1)
                is InputMessage.ButtonUp -> host.input(pair, Wfss.INPUT_BUTTON, message.button, 0)
                // SCROLL is in 1/120 of a notch, positive down (section 33.1).
                is InputMessage.Scroll -> host.input(pair, Wfss.INPUT_SCROLL, message.vertical, message.horizontal)
                is InputMessage.KeyDown -> HidKeys.usageOf(message.keyCode)?.let { host.input(pair, Wfss.INPUT_KEY, it, 1) }
                is InputMessage.KeyUp -> HidKeys.usageOf(message.keyCode)?.let { host.input(pair, Wfss.INPUT_KEY, it, 0) }
                is InputMessage.Text -> host.text(pair, message.value)
                InputMessage.ReleaseAll -> host.input(pair, Wfss.INPUT_RELEASE_ALL, 0, 0)
                is InputMessage.Video -> host.videoWanted(pair, message.wanted)
            }
        }

        override fun control(on: Boolean) {
            if (on) host.requestControl(pair) else host.releaseControl(pair)
        }

        /** A gesture of the person in the picture asks for control again (see lastControlState); it is not sent itself. */
        private fun askAtFirstClick(message: InputMessage) {
            if (!opt.rxControl || !opt.rxControlAuto || !controlPossible) return
            val gesture = message is InputMessage.ButtonDown || message is InputMessage.KeyDown || message is InputMessage.Scroll
            if (!gesture || lastControlState !in AUTO_ASK_AFTER) return
            val now = System.currentTimeMillis()
            // The host keeps 2.1 s between requests (section 30.6); asking
            // again sooner would only be refused there.
            if (now - lastAutoAsk < AUTO_ASK_GAP_MS) return
            lastAutoAsk = now
            host.requestControl(pair)
        }

        override fun mute(on: Boolean) {
            muted = on
        }

        override fun pictureWanted(on: Boolean) {
            host.videoWanted(pair, on)
        }

        override fun closed() {
            stop()
            onClosed()
        }
    }
}

/** The states after which a gesture asks for control again (ScreenClient.lastControlState). */
private val AUTO_ASK_AFTER = setOf(-1, 4, 5, 8, 9)
private const val AUTO_ASK_GAP_MS = 2_500L

/** The widest picture this PC asks for when watching (One each sends a row of screens). */
private const val WIDE = 4096
