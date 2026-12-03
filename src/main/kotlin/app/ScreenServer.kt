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
 * Module: app/server
 *
 * This PC as T: the platform side of sharing. The native host decides who
 * watches, the values of the encoder, the audio parameters and every grant
 * of control (parts 2 to 5 of the specification); this class opens the
 * capture, runs the encoder at the values the host chose, hands it the
 * frames and the Opus packets, opens the window of the system for a grant
 * and injects what the control side of the host decided.
 */

/** What the Share page shows of the picture going out. */
class Stats(val width: Int, val height: Int, val fps: Int, val bitrate: Long, val encoder: String) {
    val mbps: Double get() = bitrate / 1_000_000.0
}

class ScreenServer(
    private val opt: Options,
    private val host: WfssHost,
    private val onEvent: (String) -> Unit,
    private val onStats: (Stats?) -> Unit,
    private val onControlled: (Boolean) -> Unit,
    /** The screens of the desktop and the name of the virtual one, after every change of place; empty when none. */
    private val onScreens: (List<DisplayOutput>, String) -> Unit = { _, _ -> },
    /** The question of Only WFSS; null (no window): no is the answer. */
    private val onScreenConfirm: ScreenConfirmer? = null,
    /** Only WFSS failed: the sharing must end. Null: it is stopped here. */
    private val onScreenEnd: (() -> Unit)? = null
) {

    @Volatile
    var isRunning = false
        private set

    private val lock = Any()
    private var wayland: WaylandSession? = null
    private var source: WfssVideoSource? = null
    private var encoderName: String? = null
    private var nativeW = 0
    private var nativeH = 0

    // The configuration of CONFIG the encoder works for: a frame goes out
    // tagged with it only if it has its size (a frame of the encoder before
    // would be refused by R).
    @Volatile
    private var config = -1

    @Volatile
    private var configW = 0

    @Volatile
    private var configH = 0

    @Volatile
    private var paramSets: ByteArray? = null

    @Volatile
    private var stillPaused = false

    private var audio: AudioPump? = null
    private var grant: Grant? = null

    // Extend or only (platform/VirtualScreens): the virtual screen of this
    // sharing, and the mode in force (mirror when it could not be made).
    @Volatile
    private var screens: VirtualScreens? = null

    @Volatile
    var screenMode = SCREEN_MIRROR
        private set

    /** One grant of control: its window of the system and its injector. */
    private class Grant(val viewer: Long, val session: WaylandSession?, val injector: InputInjector)

    /**
     * Prepares the capture (the dialog of the desktop on Linux), tells the
     * host what this PC can do and turns sharing on. Blocking: called from
     * a thread of its own.
     */
    fun start() {
        if (isRunning) return
        isRunning = true
        if (!opt.video) onEvent("no picture: the picture is turned off in the settings (Settings > Picture > Send the picture, or --no-video)")
        val video = opt.video && prepareVideo()
        val audioOk = opt.audioInternal
        // Never control with a virtual screen (extend, only): the receivers
        // are screens of this PC there, not a way to drive it.
        if (opt.input && video && screenMode != SCREEN_MIRROR) onEvent("control is not offered with a virtual screen")
        val wanted = opt.input && video && controlPossible() && screenMode == SCREEN_MIRROR
        // Condition 4 of section 31.1: control only where the lock of the
        // screen can be read, and every grant ends when it locks.
        val lockKnown = wanted && ScreenLock.state() >= 0
        if (wanted && !lockKnown) {
            val why = ScreenLock.reason()
            onEvent("control is not offered: the lock of the screen cannot be read on this desktop" + if (why.isNotBlank()) " ($why)" else "")
        }
        val controlOffered = wanted && lockKnown
        host.caps(
            width = nativeW.coerceAtLeast(16),
            height = nativeH.coerceAtLeast(16),
            maxFps = opt.fps.coerceIn(1, 144),
            maxBps = opt.bitrate.coerceAtLeast(100_000L),
            video = video,
            audio = audioOk,
            control = controlOffered,
            lockSignal = controlOffered,
            // Condition 3 of section 31.1: no desktop is proved in the
            // laboratory yet (section 38.2), so it holds only when the person
            // turned control on knowing it (Settings > Access).
            wholeDesktop = controlOffered
        )
        if (controlOffered) watchLock()
        if (video) host.geometry(listOf(intArrayOf(1, 0, 0, nativeW, nativeH)))
        host.sharing(true)
        onEvent(
            "sharing: " + (if (video) "${nativeW}x$nativeH with ${encoderName ?: "?"}" else "no picture") +
                (if (audioOk) ", with sound" else "") + (if (controlOffered) ", control may be asked" else "")
        )
    }

    /** Tells the host when the screen locks and unlocks, every half second, while sharing. */
    private fun watchLock() {
        Thread({
            var last = -1
            while (isRunning) {
                val now = ScreenLock.state()
                if (now >= 0 && now != last) {
                    host.locked(now == 1)
                    if (now == 1 && last == 0) onEvent("the screen locked: any grant of control ended")
                    last = now
                }
                try {
                    Thread.sleep(500)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }, "wfss-lock").apply { isDaemon = true }.start()
    }

    private fun controlPossible(): Boolean = when {
        LinuxDesktop.isLinux -> true
        else -> !java.awt.GraphicsEnvironment.isHeadless()
    }

    private fun prepareVideo(): Boolean {
        if (LinuxDesktop.isLinux) {
            onEvent("capture: ${LinuxDesktop.describe()}")
            // The screen only, for this sharing: control has a session of its
            // own, made for each grant after the yes (section 31.3).
            val portal = (if (opt.screenMode != SCREEN_MIRROR) openVirtual() else null)
                ?: WaylandSession.open(false, onEvent) { isRunning }
                ?: run {
                    onEvent("no picture: the screen was not shared. Stop and Start to ask again.")
                    return false
                }
            synchronized(lock) { wayland = portal }
        }
        val name = Encoders.find(opt, false, onEvent) ?: run {
            onEvent("no working H.264 encoder on this machine: no picture can be sent")
            return false
        }
        encoderName = name
        val made = openSource(name) ?: return false
        nativeW = made.sourceWidth
        nativeH = made.sourceHeight
        synchronized(lock) { source = made }
        made.start(sink)
        made.setPaused(true)
        return nativeW > 0 && nativeH > 0
    }

    /**
     * A new virtual screen (extend, only), or null to share a monitor as
     * usual. Nothing of the layout of this PC changes when it fails.
     */
    private fun openVirtual(): WaylandSession? {
        val layout = DisplayLayouts.find() ?: run {
            onEvent("virtual screen: not available on this desktop yet (KDE Plasma only): mirroring instead")
            return null
        }
        val before = VirtualScreens.snapshot(layout) ?: run {
            onEvent("virtual screen: the screens of this PC cannot be read (${layout.label}): mirroring instead")
            return null
        }
        val portal = WaylandSession.openVirtual(onEvent) { isRunning } ?: run {
            onEvent("virtual screen: the desktop made none: mirroring instead")
            return null
        }
        val size = portal.pointerSpace()
        val made = VirtualScreens.attach(
            layout, before, opt.screenSide, parsePlace(opt.screenPlace), size?.first?.toInt() ?: 0, size?.second?.toInt() ?: 0,
            alive = { isRunning && portal.alive }, onEvent = onEvent, onMap = onScreens,
            confirmer = onScreenConfirm ?: { _, _, back -> back(); {} },
            onEnd = onScreenEnd ?: { stop() }
        )
        screens = made
        screenMode = SCREEN_EXTEND
        if (made == null && opt.screenMode == SCREEN_ONLY) onEvent("only this screen: not available, the virtual screen was not found among the screens (see above): extend only")
        if (made != null && opt.screenMode == SCREEN_ONLY) {
            screenMode = SCREEN_ONLY
            made.setOnly(true)
        }
        return portal
    }

    /** One click between extend and only, while sharing. False when a new sharing is needed. */
    fun setOnly(on: Boolean): Boolean {
        val s = screens ?: return false
        screenMode = if (on) SCREEN_ONLY else SCREEN_EXTEND
        s.setOnly(on)
        return true
    }

    /** The virtual screen next to the main one, while sharing. False with none. */
    fun setSide(side: String): Boolean = screens?.setSide(side)?.let { true } ?: false

    /** The virtual screen dragged on the map of the Share page. */
    fun moveVirtual(x: Int, y: Int) {
        screens?.moveTo(x, y)
    }

    /** Who is watching: the physical screens stay off only while someone is. */
    fun onViewers(viewers: List<WfssViewer>) {
        screens?.setWatched(viewers.any { it.admitted })
    }

    private fun openSource(name: String): WfssVideoSource? = try {
        var gpu: WfssVideoSource? = null
        if (GpuSources.eligible(opt)) {
            gpu = GpuSources.open(opt, Wfss.CODEC_H264, onEvent)
            if (gpu == null) onEvent("route: the graphics card route did not open, back to the normal one")
        }
        gpu ?: run {
            val capture = if (LinuxDesktop.isLinux) {
                val portal = synchronized(lock) { wayland } ?: throw IllegalStateException("the screen was not shared")
                portal.capture(opt.fps) ?: throw IllegalStateException("the Wayland screen did not start")
            } else {
                GrabberCapture.open(opt)
            }
            onEvent("capture ${capture.width}x${capture.height}  (${capture.label})")
            DesktopVideoSource(opt, Wfss.CODEC_H264, capture, name, onEvent)
        }
    } catch (e: Throwable) {
        onEvent("capture failed: ${e.message ?: e.javaClass.simpleName}")
        null
    }

    /** The frames of the encoder, to the host, only with the size of the configuration in force. */
    private val sink = object : WfssFrameSink {
        override fun parameterSets(sets: ByteArray) {
            paramSets = sets.copyOf()
        }

        override fun frame(data: ByteArray, offset: Int, length: Int, captureUs: Long, width: Int, height: Int, rotation: Int) {
            val c = config
            if (c < 0 || width != configW || height != configH || length <= 0) return
            val au = data.copyOfRange(offset, offset + length)
            val key = AnnexB.isKeyframe(au)
            val out = if (key && !AnnexB.hasSps(au)) (paramSets ?: ByteArray(0)) + au else au
            host.video(c, key, false, captureUs, out)
            if (out !== au) au.fill(0)
            out.fill(0)
        }

        override fun failed(reason: String) {
            onEvent(reason)
        }
    }

    // ------------------------------------------------------------ host events

    fun onEncoder(e: WfssEvent.Encoder) {
        val s = synchronized(lock) { source } ?: return
        if (!e.on) {
            config = -1
            s.setPaused(true)
            onStats(null)
            return
        }
        configW = e.width
        configH = e.height
        config = e.configuration
        s.configure(e.width, e.height, e.bitrate, e.fps)
        s.requestKeyframe()
        if (!stillPaused) s.setPaused(false)
        onStats(Stats(e.width, e.height, e.fps, e.bitrate, encoderName ?: "?"))
    }

    fun onBitrate(bps: Long) {
        val s = synchronized(lock) { source } ?: return
        if (config < 0) return
        s.configure(configW, configH, bps, s.nominalFps)
    }

    /**
     * A fixed instant of the media machine (24.3). The encoder of this PC
     * runs at the frame rate in force by itself; a keyframe is asked for
     * here, and while a pairing window or an approval is open (24.4) no new
     * picture is taken.
     */
    fun onEncode(e: WfssEvent.Encode) {
        val s = synchronized(lock) { source } ?: return
        if (e.keyframe) s.requestKeyframe()
        if (e.still != stillPaused) {
            stillPaused = e.still
            s.setPaused(e.still || config < 0)
            if (!e.still) s.requestKeyframe()
        }
    }

    fun onAudioEncoder(e: WfssEvent.AudioEncoder) {
        synchronized(lock) {
            audio?.stop()
            audio = null
            if (!e.on || !isRunning) return
            val capture: WfssAudioCapture = if (opt.audioCapture == CAPTURE_CABLE) {
                VirtualCable.source(opt)
            } else {
                EngineAudioSource(48000, 2, opt.audioMuteLocal)
            }
            audio = AudioPump(capture, e, host, onEvent).also { it.start() }
        }
    }

    fun onInject(e: WfssEvent.Inject) {
        val g = synchronized(lock) { grant } ?: return
        if (g.viewer != e.viewer) return
        runCatching { g.injector.apply(e.input) }.onFailure { onEvent("input: skipped: ${it.message}") }
    }

    fun onPortal(e: WfssEvent.Portal) {
        when (e.op) {
            Wfss.PORTAL_OPEN -> Thread({ openGrant(e.viewer) }, "wfss-portal").apply { isDaemon = true }.start()
            Wfss.PORTAL_CLOSE, Wfss.PORTAL_ENDED -> endGrant(e.viewer)
            Wfss.PORTAL_GRANTED -> onControlled(true)
            else -> Unit
        }
    }

    /** The window of the system for one grant (condition 9 of section 31.1), then the injector. */
    private fun openGrant(viewer: Long) {
        endGrant(-1)
        if (LinuxDesktop.isLinux) {
            val session = WaylandSession.openControl(onEvent)
            if (session == null) {
                host.portal(viewer, false)
                return
            }
            val injector = InputInjector(onEvent, PortalBackend(session))
            synchronized(lock) { grant = Grant(viewer, session, injector) }
            host.portal(viewer, injector.available)
        } else {
            // Windows and macOS have no window of the system for remote
            // input: the yes with the code is the only consent (a declared
            // deviation).
            val injector = InputInjector(onEvent, RobotBackend(opt.display))
            if (!injector.available) {
                injector.shutdown()
                host.portal(viewer, false)
                return
            }
            synchronized(lock) { grant = Grant(viewer, null, injector) }
            host.portal(viewer, true)
        }
    }

    private fun endGrant(viewer: Long) {
        val g = synchronized(lock) {
            val g = grant
            if (g != null && (viewer < 0 || g.viewer == viewer)) grant = null
            if (g != null && (viewer < 0 || g.viewer == viewer)) g else null
        } ?: return
        g.injector.shutdown()
        runCatching { g.session?.close() }
        onControlled(false)
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        // The screens of this PC first, while the virtual one still exists.
        screens?.let { runCatching { it.close() } }
        screens = null
        screenMode = SCREEN_MIRROR
        onScreens(emptyList(), "")
        host.sharing(false)
        endGrant(-1)
        WaylandSession.cancelPending()
        val (s, a, w) = synchronized(lock) {
            val t = Triple(source, audio, wayland)
            source = null
            audio = null
            wayland = null
            t
        }
        config = -1
        paramSets?.fill(0)
        paramSets = null
        runCatching { a?.stop() }
        runCatching { s?.stop() }
        runCatching { w?.close() }
        onStats(null)
        onControlled(false)
        onEvent("sharing stopped")
    }
}

/**
 * The sound of this PC to the host: 20 ms frames of 48 kHz samples,
 * encoded with Opus at the parameters of the epoch in use (section 19.5).
 */
private class AudioPump(
    private val capture: WfssAudioCapture,
    private val epoch: WfssEvent.AudioEncoder,
    private val host: WfssHost,
    private val onEvent: (String) -> Unit
) {
    @Volatile
    private var running = false
    private var thread: Thread? = null

    fun start() {
        running = true
        thread = Thread({ loop() }, "wfss-audio").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    private fun loop() {
        val encoder = FfOpusEncoder()
        if (!capture.start()) {
            onEvent("sound: the capture did not start: ${capture.lastError}")
            return
        }
        if (!encoder.open(epoch.bitrate.toLong(), epoch.channels, false)) {
            onEvent("sound: no Opus encoder here")
            capture.stop()
            return
        }
        val framer = PcmFramer(2)
        val mono = ShortArray(960)
        val packet = ByteArray(1500)
        var position = 0L
        try {
            while (running) {
                val samples = capture.read()
                if (samples == null || samples.isEmpty()) {
                    Thread.sleep(5)
                    continue
                }
                framer.push(samples) { frame ->
                    val pcm = if (epoch.channels == 1) {
                        for (i in 0 until 960) mono[i] = ((frame[2 * i] + frame[2 * i + 1]) / 2).toShort()
                        mono
                    } else {
                        frame
                    }
                    val n = encoder.encode(pcm, packet, 0, packet.size)
                    if (n > 0) host.audio(epoch.epoch, position, WfssHost.nowUs(), packet.copyOf(n))
                    position += 960
                }
                samples.fill(0)
            }
        } catch (e: InterruptedException) {
            // stopping
        } catch (e: Exception) {
            if (running) onEvent("sound: the capture stopped: ${e.message}")
        } finally {
            framer.wipe()
            mono.fill(0)
            packet.fill(0)
            runCatching { encoder.close() }
            runCatching { capture.stop() }
        }
    }

    fun stop() {
        running = false
        thread?.let { if (it !== Thread.currentThread()) runCatching { it.join(1_000) } }
        thread = null
    }
}

/** The NAL units of an access unit in Annex B: what the sink needs to know. */
object AnnexB {

    private fun nalTypes(au: ByteArray, hevc: Boolean = false): Sequence<Int> = sequence {
        var i = 0
        while (i + 3 < au.size) {
            if (au[i].toInt() == 0 && au[i + 1].toInt() == 0 && au[i + 2].toInt() == 1) {
                val h = au[i + 3].toInt() and 0xFF
                yield(if (hevc) (h shr 1) and 0x3F else h and 0x1F)
                i += 3
            } else {
                i++
            }
        }
    }

    /** An IDR picture (H.264 type 5). */
    fun isKeyframe(au: ByteArray): Boolean = nalTypes(au).any { it == 5 }

    /** A sequence parameter set is in the unit. */
    fun hasSps(au: ByteArray): Boolean = nalTypes(au).any { it == 7 }
}
