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
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVBufferRef
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.swscale
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.ffmpeg.swscale.SwsFilter
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/** Small helpers around the ffmpeg libraries. */
object Ff {

    @Volatile
    private var level = Int.MIN_VALUE

    /**
     * ffmpeg writes its messages to the terminal by default. They can name
     * sizes and devices of a session: they are switched off, unless the
     * person turned the technical log on, which then shows ffmpeg's
     * warnings and errors too (to the terminal only).
     */
    fun quiet() = applyLogLevel()

    fun applyLogLevel() {
        val wanted = if (WfssLog.on) avutil.AV_LOG_WARNING else avutil.AV_LOG_QUIET
        if (wanted == level) return
        runCatching { avutil.av_log_set_level(wanted) }
        level = wanted
    }

    fun error(code: Int): String {
        val text = BytePointer(256L)
        return try {
            avutil.av_strerror(code, text, 256L)
            text.string
        } catch (e: Throwable) {
            "error $code"
        } finally {
            text.deallocate()
        }
    }

    /** Overwrites every buffer a frame owns. Only for a frame nobody else holds a reference to. */
    fun wipe(frame: AVFrame?) {
        if (frame == null || frame.isNull) return
        for (i in 0 until AVFrame.AV_NUM_DATA_POINTERS) {
            val buffer: AVBufferRef = frame.buf(i) ?: continue
            if (buffer.isNull) continue
            val data = buffer.data() ?: continue
            if (data.isNull) continue
            runCatching { Pointer.memset(data, 0, buffer.size()) }
        }
    }

    fun free(frame: AVFrame?) {
        if (frame == null || frame.isNull) return
        wipe(frame)
        runCatching { avutil.av_frame_free(frame) }
    }

    fun even(value: Int): Int = max(16, value and 1.inv())
}

/** How long the local pipeline takes per frame, in milliseconds. */
class PipelineTimes(val grab: Double, val convert: Double, val encode: Double)

/** One captured picture, valid until the next grab() or close() of the capture that gave it. */
class CapturedFrame(
    val data: ByteBuffer,
    val stride: Int,
    val width: Int,
    val height: Int,
    /** An ffmpeg pixel format: BGR0, RGB0, BGRA or RGBA. */
    val pixelFormat: Int,
    val timeUs: Long
)

/**
 * Where the pictures come from. Only the encoding thread calls grab(); the
 * other calls may come from anywhere.
 */
interface ScreenCapture {

    val width: Int
    val height: Int
    val label: String

    /**
     * Waits up to timeoutMs for a new picture. Null when none came in that
     * time (a still screen sends nothing); an exception when the capture is
     * gone for good.
     */
    fun grab(timeoutMs: Int): CapturedFrame?

    /** The picture the last grab() gave, once more, while it is still held; null otherwise. */
    fun again(): CapturedFrame?

    /** A paused session does not need the screen: the capture may stop producing. */
    fun setActive(active: Boolean)

    fun close()
}

/**
 * The screen of Windows and macOS through ffmpeg: gdigrab or ddagrab,
 * avfoundation. Never used on Linux, where the only way to the screen is
 * the desktop portal of a Wayland session.
 */
class GrabberCapture private constructor(
    private val grabber: FFmpegFrameGrabber,
    override val label: String
) : ScreenCapture {

    override val width: Int get() = grabber.imageWidth
    override val height: Int get() = grabber.imageHeight

    private var last: Frame? = null
    private var lastView: CapturedFrame? = null
    private var closed = false

    // A read that fails once (gdigrab: a copy of the screen refused for a
    // moment, frequent in a virtual machine) leaves the decoder of the
    // grabber drained, and every later read empty: the grabber is started
    // again. Only many restarts in a short time end the capture.
    private var misses = 0
    private val restarts = ArrayDeque<Long>()

    override fun grab(timeoutMs: Int): CapturedFrame? {
        if (closed) throw IllegalStateException("the capture was closed")
        lastView = null
        val frame = grabber.grabImage()
        if (frame == null) {
            if (++misses < MISSES_BEFORE_RESTART) return null
            misses = 0
            val now = System.nanoTime() / 1_000_000L
            while (restarts.isNotEmpty() && now - restarts.first() > RESTART_WINDOW_MS) restarts.removeFirst()
            if (restarts.size >= MAX_RESTARTS) throw IllegalStateException("the capture ended")
            restarts.addLast(now)
            WfssLog.d("tx-capture") { "$label: no picture from the grabber, started again" }
            try {
                grabber.restart()
            } catch (e: Exception) {
                throw IllegalStateException("the capture ended: ${e.message}")
            }
            return null
        }
        misses = 0
        last = frame
        val buffer = frame.image?.getOrNull(0) as? ByteBuffer ?: return null
        if (frame.imageWidth <= 0 || frame.imageHeight <= 0) return null
        return CapturedFrame(buffer, frame.imageStride, frame.imageWidth, frame.imageHeight, avutil.AV_PIX_FMT_BGRA, System.nanoTime() / 1000L)
            .also { lastView = it }
    }

    override fun again(): CapturedFrame? = if (closed) null else lastView

    override fun setActive(active: Boolean) = Unit

    override fun close() {
        if (closed) return
        closed = true
        // The last picture converted for the encoder is still in this buffer.
        runCatching {
            val buffer = last?.image?.getOrNull(0) as? ByteBuffer
            if (buffer != null) {
                val copy = buffer.duplicate()
                copy.clear()
                val zeros = ByteArray(min(copy.capacity(), 64 * 1024))
                while (copy.hasRemaining()) copy.put(zeros, 0, min(zeros.size, copy.remaining()))
            }
        }
        last = null
        lastView = null
        runCatching { grabber.stop() }
        runCatching { grabber.release() }
    }

    companion object {
        private const val MISSES_BEFORE_RESTART = 3
        private const val MAX_RESTARTS = 5
        private const val RESTART_WINDOW_MS = 10_000L

        fun open(opt: Options): GrabberCapture {
            val windows = System.getProperty("os.name", "").lowercase().contains("win")
            if (windows && opt.dda) {
                // Desktop Duplication needs a Direct3D 11 card: in a virtual
                // machine or over remote desktop there is none, and GDI is used.
                try {
                    return openWith(opt, dda = true)
                } catch (e: Exception) {
                    WfssLog.d("tx-capture") { "Desktop Duplication did not open: ${e.message}" }
                    val gdi = openWith(opt, dda = false)
                    return GrabberCapture(gdi.grabber, gdi.label + " (Desktop Duplication not available here)")
                }
            }
            return openWith(opt, dda = false)
        }

        /**
         * Windows: one rectangle of the desktop (device pixels) with gdigrab,
         * which works on every card and in virtual machines: a new screen of
         * the Virtual Display Driver (NewScreens.kt).
         */
        fun openRegion(x: Int, y: Int, width: Int, height: Int, fps: Int, label: String): GrabberCapture {
            if (!System.getProperty("os.name", "").lowercase().contains("win")) {
                throw IllegalStateException("a region of the desktop is only captured on Windows")
            }
            require(width in 16..16384 && height in 16..16384) { "a region of ${width}x$height" }
            val made = FFmpegFrameGrabber("desktop")
            made.format = "gdigrab"
            made.setOption("framerate", fps.coerceIn(1, 240).toString())
            made.setOption("draw_mouse", "1")
            made.setOption("offset_x", x.toString())
            made.setOption("offset_y", y.toString())
            made.setOption("video_size", "${width}x$height")
            made.pixelFormat = avutil.AV_PIX_FMT_BGRA
            made.frameRate = fps.coerceIn(1, 240).toDouble()
            try {
                made.start()
            } catch (e: Exception) {
                runCatching { made.release() }
                throw e
            }
            if (made.imageWidth <= 0 || made.imageHeight <= 0) {
                runCatching { made.release() }
                throw IllegalStateException("the capture gives a size of ${made.imageWidth}x${made.imageHeight}")
            }
            return GrabberCapture(made, label)
        }

        private fun openWith(opt: Options, dda: Boolean): GrabberCapture {
            if (LinuxDesktop.isLinux) {
                throw IllegalStateException("on Linux the screen is only captured through the Wayland desktop portal")
            }
            val os = System.getProperty("os.name", "").lowercase()
            val fps = opt.fps.coerceIn(1, 240)
            val (grabber, label) = when {
                os.contains("win") && dda -> FFmpegFrameGrabber(
                    "ddagrab=output_idx=${opt.display.coerceIn(0, 15)}:framerate=$fps:draw_mouse=1,hwdownload,format=bgra"
                ).also { it.format = "lavfi" } to "Windows, ddagrab display ${opt.display}"

                os.contains("win") -> {
                    val made = FFmpegFrameGrabber("desktop")
                    made.format = "gdigrab"
                    made.setOption("framerate", fps.toString())
                    made.setOption("draw_mouse", "1")
                    // One display out of the whole desktop, when there are several.
                    windowsBounds(opt.display)?.let { r ->
                        made.setOption("offset_x", r.x.toString())
                        made.setOption("offset_y", r.y.toString())
                        made.setOption("video_size", "${r.width}x${r.height}")
                    }
                    made to "Windows, gdigrab display ${opt.display}"
                }

                os.contains("mac") -> {
                    val made = FFmpegFrameGrabber("Capture screen ${opt.display.coerceIn(0, 15)}:none")
                    made.format = "avfoundation"
                    made.setOption("capture_cursor", "1")
                    made.setOption("pixel_format", "bgr0")
                    made.setOption("framerate", fps.toString())
                    made to "macOS, screen ${opt.display}"
                }

                else -> throw IllegalStateException("no screen capture for this system")
            }
            grabber.pixelFormat = avutil.AV_PIX_FMT_BGRA
            grabber.frameRate = fps.toDouble()
            try {
                grabber.start()
            } catch (e: Exception) {
                runCatching { grabber.release() }
                throw e
            }
            if (grabber.imageWidth <= 0 || grabber.imageHeight <= 0) {
                runCatching { grabber.release() }
                throw IllegalStateException("the capture gives a size of ${grabber.imageWidth}x${grabber.imageHeight}")
            }
            return GrabberCapture(grabber, label)
        }

        private fun windowsBounds(index: Int): java.awt.Rectangle? = runCatching {
            val screens = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
            if (screens.size < 2) return null
            val device = screens.getOrNull(index) ?: return null
            val bounds = device.defaultConfiguration.bounds
            // gdigrab counts in device pixels: the bounds are in scaled ones.
            val scale = device.defaultConfiguration.defaultTransform.scaleX
            java.awt.Rectangle(
                (bounds.x * scale).toInt(), (bounds.y * scale).toInt(),
                Ff.even((bounds.width * scale).toInt()), Ff.even((bounds.height * scale).toInt())
            )
        }.getOrNull()
    }
}

/**
 * One open encoder. The bitrate changes with the stream open where the
 * encoder supports it; elsewhere the caller opens a new one.
 */
class VideoEncoder private constructor(
    val name: String,
    val width: Int,
    val height: Int,
    val pixelFormat: Int,
    private val context: AVCodecContext,
    /** True when the bitrate can be changed without opening a new encoder. */
    val live: Boolean,
    initialBitrate: Long
) {

    private val packet: AVPacket = avcodec.av_packet_alloc()
    private var out = ByteArray(256 * 1024)
    private var closed = false

    var bitrate: Long = initialBitrate
        private set

    /** Parameter sets the encoder handed over apart from the frames, in Annex-B, or null. */
    fun extradata(): ByteArray? {
        val size = context.extradata_size()
        if (size <= 0) return null
        val bytes = ByteArray(size)
        context.extradata().position(0).get(bytes, 0, size)
        return bytes
    }

    fun retarget(target: Long) {
        if (!live || closed || target == bitrate) return
        bitrate = target
        context.bit_rate(target)
        context.rc_max_rate(target)
        context.rc_buffer_size(bufferFor(target, context.framerate().num()))
    }

    /**
     * Encodes one frame and hands over every packet that comes out. False
     * when the encoder cannot go on.
     */
    fun encode(frame: AVFrame, key: Boolean, pts: Long, emit: (ByteArray, Int) -> Unit): Boolean {
        if (closed) return false
        frame.pts(pts)
        frame.pict_type(if (key) avutil.AV_PICTURE_TYPE_I else avutil.AV_PICTURE_TYPE_NONE)
        val sent = avcodec.avcodec_send_frame(context, frame)
        if (sent < 0 && sent != avutil.AVERROR_EAGAIN()) return false
        while (true) {
            val got = avcodec.avcodec_receive_packet(context, packet)
            if (got == avutil.AVERROR_EAGAIN() || got == avutil.AVERROR_EOF) break
            if (got < 0) return false
            val size = packet.size()
            if (size > 0) {
                if (size > out.size) {
                    out.fill(0)
                    out = ByteArray(size + size / 4)
                }
                packet.data().position(0).get(out, 0, size)
                emit(out, size)
            }
            avcodec.av_packet_unref(packet)
        }
        return true
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { avcodec.av_packet_free(packet) }
        runCatching { avcodec.avcodec_free_context(context) }
        out.fill(0)
    }

    companion object {

        /** Fits every encoder's own field, some of which are 16 bit. */
        private const val GOP_FRAMES = 30_000

        /** Encoders whose bitrate follows the context while it runs. */
        private val LIVE = setOf("libx264", "h264_nvenc", "hevc_nvenc")

        fun bufferFor(bitrate: Long, fps: Int): Int {
            // A quarter of a second, and never less than two frames.
            val quarter = bitrate / 4
            val twoFrames = if (fps > 0) bitrate * 2 / fps else quarter
            return max(quarter, twoFrames).coerceIn(50_000L, Int.MAX_VALUE.toLong()).toInt()
        }

        private fun x264Preset(speed: String): String = when (speed) {
            "p1" -> "ultrafast"
            "p2" -> "superfast"
            "p3", "p4" -> "veryfast"
            "p5" -> "faster"
            "p6" -> "fast"
            else -> "medium"
        }

        /**
         * The pixel format to feed this encoder with, when nothing on the card
         * decides it. Chosen by the encoder's name: the list FFmpeg used to
         * expose on the codec (AVCodec.pix_fmts) is deprecated since FFmpeg
         * 7.1. Quick Sync takes only NV12 from memory; every other encoder of
         * the lists below takes planar YUV 4:2:0, which was the first choice
         * before as well.
         */
        private fun softwareFormat(name: String): Int = when {
            name.endsWith("_qsv") -> avutil.AV_PIX_FMT_NV12
            else -> avutil.AV_PIX_FMT_YUV420P
        }

        /**
         * Opens an encoder for an Annex-B stream with no B frames, keyframes
         * only when asked for, and parameter sets in front of each of them.
         * With hwFrames the frames come straight from the graphics card.
         */
        fun open(
            name: String,
            hevc: Boolean,
            width: Int,
            height: Int,
            fps: Int,
            bitrate: Long,
            opt: Options,
            hwFrames: AVBufferRef? = null,
            hwFormat: Int = -1
        ): VideoEncoder {
            Ff.quiet()
            val found = avcodec.avcodec_find_encoder_by_name(name)
            if (found == null || found.isNull) throw IllegalStateException("this build has no $name")
            val wanted = if (hevc) avcodec.AV_CODEC_ID_HEVC else avcodec.AV_CODEC_ID_H264
            if (found.id() != wanted) throw IllegalStateException("$name does not make ${if (hevc) "H.265" else "H.264"}")

            val ctx = avcodec.avcodec_alloc_context3(found)
            if (ctx == null || ctx.isNull) throw IllegalStateException("cannot allocate $name")
            val rate = fps.coerceIn(1, 240)
            val format = if (hwFrames != null) hwFormat else softwareFormat(name)

            ctx.width(width)
            ctx.height(height)
            ctx.pix_fmt(format)
            ctx.time_base(avutil.av_make_q(1, 1_000_000))
            ctx.framerate(avutil.av_make_q(rate, 1))
            ctx.bit_rate(bitrate)
            ctx.rc_max_rate(bitrate)
            ctx.rc_buffer_size(bufferFor(bitrate, rate))
            // Keyframes come when the session asks for one: never on a timer.
            ctx.gop_size(GOP_FRAMES)
            ctx.keyint_min(1)
            ctx.max_b_frames(0)
            ctx.colorspace(avutil.AVCOL_SPC_BT709)
            ctx.color_primaries(avutil.AVCOL_PRI_BT709)
            ctx.color_trc(avutil.AVCOL_TRC_BT709)
            ctx.color_range(avutil.AVCOL_RANGE_MPEG)
            if (hwFrames != null) ctx.hw_frames_ctx(avutil.av_buffer_ref(hwFrames))

            val options = AVDictionary(null as Pointer?)
            fun set(key: String, value: String) {
                avutil.av_dict_set(options, key, value, 0)
            }
            when {
                name.endsWith("_nvenc") -> {
                    val hurry = opt.speed in listOf("p1", "p2", "p3")
                    set("preset", opt.speed)
                    set("tune", if (hurry) "ull" else "ll")
                    set("rc", "cbr")
                    set("delay", "0")
                    set("zerolatency", "1")
                    set("rc-lookahead", "0")
                    set("forced-idr", "1")
                    set("bf", "0")
                    set("spatial-aq", if (hurry) "0" else "1")
                }
                name.endsWith("_qsv") -> {
                    set("preset", "veryfast")
                    set("async_depth", "1")
                    set("forced_idr", "1")
                    set("look_ahead", "0")
                    set("bf", "0")
                }
                name.endsWith("_amf") -> {
                    set("usage", "ultralowlatency")
                    set("quality", "speed")
                    set("rc", "cbr")
                    set("bf", "0")
                }
                name.endsWith("_videotoolbox") -> {
                    set("realtime", "1")
                    set("allow_sw", "0")
                    set("prio_speed", "1")
                }
                name.endsWith("_mf") -> {
                    set("rate_control", "cbr")
                    set("scenario", "display_remoting")
                    set("hw_encoding", "1")
                }
                name == "libopenh264" -> {
                    set("rc_mode", "bitrate")
                    set("allow_skip_frames", "0")
                    set("profile", "constrained_baseline")
                }
                name == "libx265" -> {
                    set("preset", x264Preset(opt.speed))
                    set("tune", "zerolatency")
                    set("forced-idr", "1")
                    set("x265-params", "repeat-headers=1:bframes=0:keyint=-1:scenecut=0:log-level=none")
                }
                else -> {
                    set("preset", x264Preset(opt.speed))
                    set("tune", "zerolatency")
                    set("forced-idr", "1")
                    set("x264-params", "repeat-headers=1:bframes=0:scenecut=0:keyint=infinite")
                }
            }

            val code = avcodec.avcodec_open2(ctx, found, options)
            avutil.av_dict_free(options)
            if (code < 0) {
                runCatching { avcodec.avcodec_free_context(ctx) }
                throw IllegalStateException("$name did not open at ${width}x$height: ${Ff.error(code)}")
            }
            return VideoEncoder(name, width, height, format, ctx, name in LIVE, bitrate)
        }
    }
}

/**
 * Which encoders this machine can use. Each candidate is tried for real
 * on a small picture once, and the answer is kept until the program ends.
 */
object Encoders {

    val PRESETS = listOf("p1", "p2", "p3", "p4", "p5", "p6", "p7")

    private val tried = HashMap<String, Boolean>()

    /** Encoder names are short words of ffmpeg: anything else in a settings file is ignored. */
    fun plausible(name: String): Boolean = name.length in 2..40 && name.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

    fun candidates(opt: Options, hevc: Boolean): List<String> {
        opt.encoder?.let { return listOf(it) }
        val os = System.getProperty("os.name", "").lowercase()
        return when {
            // Software last: x264 and x265 only exist in the GPL build of ffmpeg, OpenH264 in both.
            os.contains("win") -> if (hevc) {
                listOf("hevc_nvenc", "hevc_qsv", "hevc_amf", "libx265")
            } else {
                listOf("h264_nvenc", "h264_qsv", "h264_amf", "libx264", "libopenh264")
            }
            os.contains("mac") -> if (hevc) {
                listOf("hevc_videotoolbox", "libx265")
            } else {
                listOf("h264_videotoolbox", "libx264", "libopenh264")
            }
            else -> if (hevc) listOf("hevc_nvenc", "libx265") else listOf("h264_nvenc", "libx264", "libopenh264")
        }
    }

    /** The first encoder of the list that works here, or null. */
    @Synchronized
    fun find(opt: Options, hevc: Boolean, onEvent: (String) -> Unit): String? {
        for (name in candidates(opt, hevc)) {
            val key = "$name:${opt.speed}"
            val works = tried.getOrPut(key) { works(name, hevc, opt) }
            if (works) return name
        }
        if (opt.encoder != null) onEvent("the encoder ${opt.encoder} does not work here")
        return null
    }

    private fun works(name: String, hevc: Boolean, opt: Options): Boolean {
        var encoder: VideoEncoder? = null
        var frame: AVFrame? = null
        return try {
            encoder = VideoEncoder.open(name, hevc, 640, 360, 30, 1_000_000L, opt)
            frame = avutil.av_frame_alloc()
            frame.format(encoder.pixelFormat)
            frame.width(640)
            frame.height(360)
            if (avutil.av_frame_get_buffer(frame, 32) < 0) return false
            var produced = 0
            for (i in 0 until 8) {
                if (avutil.av_frame_make_writable(frame) < 0) return false
                for (plane in 0 until 3) {
                    val data = frame.data(plane) ?: continue
                    if (data.isNull) continue
                    val rows = if (plane == 0) 360 else 180
                    Pointer.memset(data, if (plane == 0) 16 else 128, frame.linesize(plane).toLong() * rows)
                }
                if (!encoder.encode(frame, i == 0, i * 33_333L) { _, size -> if (size > 0) produced++ }) return false
            }
            // Low delay encoders give a packet per frame; a few need two frames to start.
            produced > 0
        } catch (e: Throwable) {
            false
        } finally {
            Ff.free(frame)
            encoder?.close()
        }
    }
}

/**
 * Converts pictures of the capture into the encoder's format and size.
 */
private class Converter {

    private var context: SwsContext? = null
    private var key = ""
    private val sourcePlanes = PointerPointer<BytePointer>(4L)
    private val sourceStrides = IntPointer(4L)

    fun convert(from: CapturedFrame, into: AVFrame): Boolean {
        val k = "${from.width}x${from.height}:${from.pixelFormat}>${into.width()}x${into.height()}:${into.format()}"
        var ctx = context
        if (ctx == null || k != key) {
            ctx?.let { swscale.sws_freeContext(it) }
            ctx = swscale.sws_getContext(
                from.width, from.height, from.pixelFormat,
                into.width(), into.height(), into.format(),
                swscale.SWS_BILINEAR,
                null as SwsFilter?, null as SwsFilter?, null as DoublePointer?
            )
            if (ctx == null || ctx.isNull) {
                context = null
                return false
            }
            // Full range RGB in, BT.709 limited range out: what the encoder says in the stream.
            runCatching {
                swscale.sws_setColorspaceDetails(
                    ctx, swscale.sws_getCoefficients(swscale.SWS_CS_ITU709), 1,
                    swscale.sws_getCoefficients(swscale.SWS_CS_ITU709), 0,
                    0, 1 shl 16, 1 shl 16
                )
            }
            context = ctx
            key = k
        }
        val source = BytePointer(from.data)
        sourcePlanes.put(0L, source)
        sourceStrides.put(0L, from.stride)
        swscale.sws_scale(ctx, sourcePlanes, sourceStrides, 0, from.height, into.data(), into.linesize())
        return true
    }

    fun close() {
        context?.let { runCatching { swscale.sws_freeContext(it) } }
        context = null
        runCatching { sourcePlanes.deallocate() }
        runCatching { sourceStrides.deallocate() }
    }
}

/**
 * Capture, conversion and encoder of the normal route, on a thread of
 * their own. The session sets the targets; this produces at most the frame
 * rate it was given, repeats the last picture when the screen stands still
 * and a keyframe is wanted, and opens a new encoder when the size changes.
 */
class DesktopVideoSource(
    private val opt: Options,
    override val codec: Int,
    private val capture: ScreenCapture,
    private val encoderName: String,
    private val onEvent: (String) -> Unit
) : WfssVideoSource {

    @Volatile
    private var width = capture.width

    @Volatile
    private var height = capture.height

    override val sourceWidth: Int get() = width
    override val sourceHeight: Int get() = height
    override val nominalFps: Int = opt.fps.coerceIn(1, 240)

    @Volatile
    private var targetBitrate = opt.bitrate

    @Volatile
    private var targetFps = nominalFps

    @Volatile
    private var targetWidth = 0

    @Volatile
    private var targetHeight = 0

    @Volatile
    private var keyWanted = true

    @Volatile
    private var paused = false

    @Volatile
    private var running = false

    @Volatile
    var times: PipelineTimes? = null
        private set

    private var thread: Thread? = null

    override fun start(sink: WfssFrameSink) {
        if (running || thread != null) return
        running = true
        thread = Thread {
            try {
                loop(sink)
            } catch (e: Throwable) {
                if (running) sink.failed("the picture pipeline stopped: ${e.message ?: e.javaClass.simpleName}")
            }
        }.also {
            it.isDaemon = true
            it.name = "wfss-video"
            it.priority = Thread.MAX_PRIORITY - 1
            it.start()
        }
    }

    override fun configure(width: Int, height: Int, bitrate: Long, fps: Int) {
        targetBitrate = bitrate.coerceAtLeast(50_000L)
        targetFps = fps.coerceIn(1, nominalFps)
        targetWidth = width
        targetHeight = height
    }

    override fun requestKeyframe() {
        keyWanted = true
    }

    override fun setPaused(paused: Boolean) {
        this.paused = paused
        runCatching { capture.setActive(!paused) }
    }

    /**
     * Signals the encoding thread and waits for it a moment. The capture is
     * closed by that thread on its way out: its last frame may point into
     * memory that goes away with it, so no other thread may close it while
     * the frame is being read.
     */
    override fun stop() {
        running = false
        val t = thread
        thread = null
        if (t == null) {
            runCatching { capture.close() }
            return
        }
        if (t !== Thread.currentThread()) {
            t.interrupt()
            runCatching { t.join(3_000) }
        }
    }

    /** What the encoder is told: per frame it must spend what the session gives per frame at the real rate. */
    private fun encoderBitrate(): Long {
        val fps = targetFps.coerceAtLeast(1)
        return (targetBitrate * nominalFps / fps).coerceAtMost(targetBitrate * 12)
    }

    /**
     * The size the host chose (section 26: multiples of 16, or the native
     * size brought down to even), exactly; the native size before it chose.
     */
    private fun outputSize(sourceW: Int, sourceH: Int): Pair<Int, Int> {
        if (targetWidth >= 16 && targetHeight >= 16) return targetWidth to targetHeight
        var w = sourceW.toLong()
        var h = sourceH.toLong()
        // Hardware H.264 encoders stop at 4096 on a side.
        val limit = if (codec == Wfss.CODEC_H264 && encoderName != "libx264") 4096L else 8192L
        val longest = max(w, h)
        if (longest > limit) {
            w = w * limit / longest
            h = h * limit / longest
        }
        return Ff.even(w.toInt()) to Ff.even(h.toInt())
    }

    private fun loop(sink: WfssFrameSink) {
        val hevc = codec == Wfss.CODEC_H265
        val converter = Converter()
        var encoder: VideoEncoder? = null
        var picture: AVFrame? = null
        // True while the encoder's picture holds an image of the screen.
        var held = false
        var lastEncodedUs = 0L
        var startUs = 0L
        var retryAtUs = 0L
        var nextRateReopenUs = 0L
        var grabMs = 0.0
        var convertMs = 0.0
        var encodeMs = 0.0
        var timesAtUs = 0L

        // Technical log only (WfssLog): what the capture and the encoder did over the last second.
        val logGrab = WfssMeter()
        val logEncode = WfssMeter()
        var logAtUs = 0L
        var logEmpty = 0
        var logRepeats = 0
        var logPackets = 0
        var logBytes = 0L
        var logKeys = 0

        val emit: (ByteArray, Int) -> Unit = { data, size ->
            logPackets++
            logBytes += size
            sink.frame(data, 0, size, WfssHost.nowUs(), encoder?.width ?: 0, encoder?.height ?: 0, 0)
        }

        try {
            while (running) {
                if (paused) {
                    Thread.sleep(40)
                    continue
                }

                // Never sooner than the frame rate in force allows. The
                // capture keeps only its newest picture, so waiting here
                // loses nothing and the picture taken next is the freshest.
                val now = System.nanoTime() / 1000L
                if (lastEncodedUs != 0L) {
                    val due = lastEncodedUs + 1_000_000L / targetFps.coerceAtLeast(1)
                    if (now < due) {
                        java.util.concurrent.locks.LockSupport.parkNanos((due - now) * 1000L)
                        if (Thread.interrupted()) throw InterruptedException()
                        continue
                    }
                }

                val t0 = System.nanoTime()
                var frame = capture.grab(if (held) HELD_WAIT_MS else 1000)
                val t1 = System.nanoTime()
                val after = t1 / 1000L
                if (frame != null) logGrab.add(t1 - t0) else logEmpty++
                if (WfssLog.on && after - logAtUs >= 1_000_000L) {
                    logAtUs = after
                    val line = "${capture.label}: pictures ${logGrab.take()}  none within the wait $logEmpty  " +
                        "repeats $logRepeats | ${encoder?.let { "${encoderName} ${it.width}x${it.height}" } ?: "no encoder"}: " +
                        "encode ${logEncode.take()}  packets $logPackets  keyframes asked $logKeys  %.2f Mbit  target ${targetFps} fps  paused $paused"
                            .format(logBytes * 8 / 1e6)
                    WfssLog.d("tx-capture") { line }
                    logEmpty = 0; logRepeats = 0; logPackets = 0; logBytes = 0; logKeys = 0
                }

                if (frame != null && (frame.width != width || frame.height != height)) {
                    width = frame.width
                    height = frame.height
                    onEvent("the screen is now ${frame.width}x${frame.height}")
                }

                // The encoder follows the size: the screen's, times the scale in force.
                val (outW, outH) = outputSize(width, height)
                var open = encoder
                val resized = open == null || open.width != outW || open.height != outH
                val rateMoved = open != null && !open.live && after >= nextRateReopenUs &&
                    Math.abs(encoderBitrate() - open.bitrate) * 10 > open.bitrate * 3
                if (resized || rateMoved) {
                    if (after < retryAtUs) continue
                    open?.close()
                    encoder = null
                    if (resized) {
                        Ff.free(picture)
                        picture = null
                        held = false
                    }
                    WfssLog.d("tx-capture") {
                        "opening $encoderName ${outW}x$outH at $nominalFps fps, ${encoderBitrate() / 1000} kbps " +
                            "(${if (resized) "new size" else "new bitrate"})"
                    }
                    open = try {
                        VideoEncoder.open(encoderName, hevc, outW, outH, nominalFps, encoderBitrate(), opt)
                    } catch (e: Exception) {
                        WfssLog.d("tx-capture") { "the encoder did not open: ${e.message}" }
                        onEvent("encoder: ${e.message}")
                        retryAtUs = after + 2_000_000L
                        continue
                    }
                    // An encoder without a live bitrate is only replaced for a real difference, at most every 2 s.
                    if (!open.live) nextRateReopenUs = after + 2_000_000L
                    encoder = open
                    open.extradata()?.let { sink.parameterSets(it) }
                    if (picture == null) {
                        val made = avutil.av_frame_alloc()
                        made.format(open.pixelFormat)
                        made.width(outW)
                        made.height(outH)
                        if (avutil.av_frame_get_buffer(made, 32) < 0) {
                            Ff.free(made)
                            throw IllegalStateException("cannot allocate the encoder's picture")
                        }
                        picture = made
                    }
                    keyWanted = true
                    if (resized) onEvent("encoding ${outW}x$outH with $encoderName")
                    // A still screen sends nothing new: the last picture is taken once more.
                    if (frame == null && !held) frame = capture.again()
                } else {
                    open.retarget(encoderBitrate())
                }
                val into = picture ?: continue

                if (frame != null) {
                    if (avutil.av_frame_make_writable(into) < 0) throw IllegalStateException("the encoder still holds the picture")
                    if (!converter.convert(frame, into)) throw IllegalStateException("cannot convert the picture")
                    held = true
                }
                if (!held) continue
                // Nothing new on the screen: repeated only for a keyframe, or once a second.
                if (frame == null && !keyWanted && after - lastEncodedUs < REPEAT_US) continue
                val t2 = System.nanoTime()

                if (startUs == 0L) startUs = after
                val key = keyWanted
                keyWanted = false
                if (frame == null) logRepeats++
                if (key) logKeys++
                if (!open.encode(into, key, after - startUs, emit)) {
                    WfssLog.d("tx-capture") { "$encoderName stopped encoding" }
                    throw IllegalStateException("$encoderName stopped encoding")
                }
                lastEncodedUs = after
                val t3 = System.nanoTime()
                logEncode.add(t3 - t2)

                if (frame != null) {
                    grabMs = grabMs * 0.9 + (t1 - t0) / 1e6 * 0.1
                    convertMs = convertMs * 0.9 + (t2 - t1) / 1e6 * 0.1
                }
                encodeMs = encodeMs * 0.9 + (t3 - t2) / 1e6 * 0.1
                if (after - timesAtUs >= 1_000_000L) {
                    timesAtUs = after
                    times = PipelineTimes(grabMs, convertMs, encodeMs)
                }
            }
        } catch (e: InterruptedException) {
            // Stopped.
        } finally {
            encoder?.close()
            Ff.free(picture)
            converter.close()
            runCatching { capture.close() }
            times = null
        }
    }

    private companion object {
        const val REPEAT_US = 1_000_000L
        const val HELD_WAIT_MS = 100
    }
}
