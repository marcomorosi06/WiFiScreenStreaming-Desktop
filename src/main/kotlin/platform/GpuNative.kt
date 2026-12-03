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
import org.bytedeco.ffmpeg.avfilter.AVFilterContext
import org.bytedeco.ffmpeg.avfilter.AVFilterGraph
import org.bytedeco.ffmpeg.avutil.AVBufferRef
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avfilter
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.Pointer

/*
 * Module: platform/video, Windows graphics card route
 *
 * On Windows with an NVIDIA card the screen can be captured and encoded
 * without the picture ever coming back to main memory: ddagrab hands
 * Direct3D 11 textures to nvenc, scaled on the card through CUDA when the
 * session asks for a smaller picture. Everything runs inside this process:
 * no other program is started, nothing is written anywhere.
 *
 * GpuSources is the only entry point; ScreenServer falls back to the normal
 * route (GrabberCapture + DesktopVideoSource) whenever this one cannot open.
 */
object GpuSources {

    /** The route only exists on Windows, with ddagrab, and only when asked for in the settings. */
    fun eligible(opt: Options): Boolean =
        opt.gpu && System.getProperty("os.name", "").lowercase().contains("win")

    fun open(opt: Options, codec: Int, onEvent: (String) -> Unit): WfssVideoSource? {
        if (!eligible(opt)) return null
        val hevc = codec == Wfss.CODEC_H265
        val name = opt.encoder?.takeIf { it.endsWith("_nvenc") } ?: if (hevc) "hevc_nvenc" else "h264_nvenc"
        if (!name.endsWith("_nvenc")) return null
        return try {
            val source = GpuNativeSource(opt, codec, name, onEvent)
            source.probe()
            source
        } catch (e: Throwable) {
            onEvent("gpu: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }
}

/** One filter graph from ddagrab to the outlet the encoder reads, at one output size. */
private class GpuGraph private constructor(
    val graph: AVFilterGraph,
    val device: AVBufferRef,
    val outlet: AVFilterContext,
    val width: Int,
    val height: Int,
    val onCard: Boolean
) {

    fun close() {
        runCatching { avfilter.avfilter_graph_free(graph) }
        runCatching { avutil.av_buffer_unref(device) }
    }

    companion object {

        /** D3D11 only at full size, CUDA to scale on the card, read back as the last resort. */
        const val D3D11 = "d3d11"
        const val CUDA = "cuda"
        const val READBACK = "readback"

        fun build(opt: Options, mode: String, target: Long, fps: Int): GpuGraph {
            val g = avfilter.avfilter_graph_alloc() ?: throw IllegalStateException("cannot allocate the filter graph")
            val dev = AVBufferRef(null as Pointer?)
            var ok = false
            try {
                val made = avutil.av_hwdevice_ctx_create(dev, avutil.AV_HWDEVICE_TYPE_D3D11VA, null as BytePointer?, null, 0)
                if (made < 0 || dev.isNull) throw IllegalStateException("no Direct3D 11 device: ${Ff.error(made)}")

                fun filter(kind: String, label: String, args: String?): AVFilterContext {
                    val definition = avfilter.avfilter_get_by_name(kind)
                    if (definition == null || definition.isNull) throw IllegalStateException("this build has no $kind filter")
                    val context = avfilter.avfilter_graph_alloc_filter(g, definition, label)
                    if (context == null || context.isNull) throw IllegalStateException("cannot create $kind")
                    if (kind == "ddagrab") context.hw_device_ctx(avutil.av_buffer_ref(dev))
                    val code = avfilter.avfilter_init_str(context, args)
                    if (code < 0) throw IllegalStateException("$kind did not start: ${Ff.error(code)}")
                    return context
                }

                fun link(from: AVFilterContext, to: AVFilterContext) {
                    val code = avfilter.avfilter_link(from, 0, to, 0)
                    if (code < 0) throw IllegalStateException("cannot link the filters: ${Ff.error(code)}")
                }

                val size = if (target == 0L) "" else "w=${target shr 16}:h=${target and 0xFFFF}:"
                var last = filter(
                    "ddagrab", "grab",
                    "output_idx=${opt.display.coerceIn(0, 15)}:framerate=${fps.coerceIn(1, 240)}:draw_mouse=1:output_fmt=8bit"
                )
                when (mode) {
                    CUDA -> {
                        val map = filter("hwmap", "map", "derive_device=cuda")
                        link(last, map)
                        val scaler = filter("scale_cuda", "scale", "${size}format=nv12")
                        link(map, scaler)
                        last = scaler
                    }
                    READBACK -> {
                        val down = filter("hwdownload", "down", null)
                        link(last, down)
                        last = down
                        if (target != 0L) {
                            val scaler = filter("scale", "scale", size.removeSuffix(":"))
                            link(last, scaler)
                            last = scaler
                        }
                        val shape = filter("format", "shape", "pix_fmts=nv12")
                        link(last, shape)
                        last = shape
                    }
                    else -> if (target != 0L) throw IllegalStateException("the d3d11 route cannot scale")
                }
                val sink = filter("buffersink", "out", null)
                link(last, sink)

                val code = avfilter.avfilter_graph_config(g, null)
                if (code < 0) throw IllegalStateException("the $mode graph does not hold together: ${Ff.error(code)}")
                val w = avfilter.av_buffersink_get_w(sink)
                val h = avfilter.av_buffersink_get_h(sink)
                if (w <= 0 || h <= 0) throw IllegalStateException("the graph gives a size of ${w}x$h")
                ok = true
                return GpuGraph(g, dev, sink, w, h, mode != READBACK)
            } finally {
                if (!ok) {
                    runCatching { avfilter.avfilter_graph_free(g) }
                    runCatching { avutil.av_buffer_unref(dev) }
                }
            }
        }
    }
}

/**
 * The graphics card route as a WfssVideoSource. A new scale means a new
 * graph and a new encoder; bitrate changes follow nvenc's context live.
 */
class GpuNativeSource(
    private val opt: Options,
    override val codec: Int,
    private val encoderName: String,
    private val onEvent: (String) -> Unit
) : WfssVideoSource {

    override var sourceWidth: Int = 0
        private set

    override var sourceHeight: Int = 0
        private set

    override val nominalFps: Int = opt.fps.coerceIn(1, 240)

    private val oversample = opt.oversample.coerceIn(1, 4)

    @Volatile
    private var targetBitrate = opt.bitrate

    @Volatile
    private var targetFps = nominalFps

    @Volatile
    /** The exact size the host chose, width << 16 | height; 0: the native size. */
    private var targetSize = 0L

    @Volatile
    private var keyWanted = true

    @Volatile
    private var paused = false

    @Volatile
    private var running = false

    private var thread: Thread? = null

    /** Opens the graph once to learn the size of the screen and to know the route works. */
    fun probe() {
        Ff.quiet()
        val graph = GpuGraph.build(opt, GpuGraph.D3D11, 100, nominalFps)
        sourceWidth = graph.width
        sourceHeight = graph.height
        graph.close()
        onEvent("gpu: ${sourceWidth}x$sourceHeight captured and encoded on the graphics card with $encoderName")
    }

    override fun start(sink: WfssFrameSink) {
        if (running || thread != null) return
        running = true
        thread = Thread {
            try {
                loop(sink)
            } catch (e: Throwable) {
                if (running) sink.failed("the graphics card route stopped: ${e.message ?: e.javaClass.simpleName}")
            }
        }.also {
            it.isDaemon = true
            it.name = "wfss-gpu-video"
            it.priority = Thread.MAX_PRIORITY - 1
            it.start()
        }
    }

    override fun configure(width: Int, height: Int, bitrate: Long, fps: Int) {
        targetBitrate = bitrate.coerceAtLeast(50_000L)
        targetFps = fps.coerceIn(1, nominalFps)
        targetSize = if (width == sourceWidth && height == sourceHeight) 0L else (width.toLong() shl 16) or height.toLong()
    }

    override fun requestKeyframe() {
        keyWanted = true
    }

    override fun setPaused(paused: Boolean) {
        this.paused = paused
    }

    override fun stop() {
        running = false
        val t = thread ?: return
        thread = null
        if (t !== Thread.currentThread()) runCatching { t.join(3_000) }
    }

    private fun encoderBitrate(): Long = (targetBitrate * nominalFps / targetFps.coerceAtLeast(1)).coerceAtMost(targetBitrate * 12)

    /** A graph and an encoder for this scale, trying the routes from the fastest down. */
    private fun openRoute(target: Long): Pair<GpuGraph, VideoEncoder> {
        val hevc = codec == Wfss.CODEC_H265
        var last: Throwable? = null
        for (mode in listOf(GpuGraph.D3D11, GpuGraph.CUDA, GpuGraph.READBACK)) {
            if (mode == GpuGraph.D3D11 && target != 0L) continue
            var graph: GpuGraph? = null
            try {
                graph = GpuGraph.build(opt, mode, target, nominalFps * oversample)
                val frames = if (graph.onCard) avfilter.av_buffersink_get_hw_frames_ctx(graph.outlet) else null
                if (graph.onCard && (frames == null || frames.isNull)) throw IllegalStateException("the frames did not stay on the card")
                val format = when (mode) {
                    GpuGraph.D3D11 -> avutil.AV_PIX_FMT_D3D11
                    GpuGraph.CUDA -> avutil.AV_PIX_FMT_CUDA
                    else -> -1
                }
                val encoder = VideoEncoder.open(
                    encoderName, hevc, graph.width, graph.height, nominalFps, encoderBitrate(), opt,
                    hwFrames = if (graph.onCard) frames else null, hwFormat = format
                )
                onEvent("gpu: ${graph.width}x${graph.height} through the $mode route")
                return graph to encoder
            } catch (e: Throwable) {
                graph?.close()
                last = e
            }
        }
        throw IllegalStateException(last?.message ?: "no route opened")
    }

    private fun loop(sink: WfssFrameSink) {
        var route: Pair<GpuGraph, VideoEncoder>? = null
        var size = -1L
        val frame: AVFrame = avutil.av_frame_alloc()
        var lastEncodedUs = 0L
        var startUs = 0L
        val emit: (ByteArray, Int) -> Unit = { data, size ->
            val open = route
            sink.frame(data, 0, size, WfssHost.nowUs(), open?.second?.width ?: 0, open?.second?.height ?: 0, 0)
        }
        try {
            while (running) {
                if (paused) {
                    Thread.sleep(40)
                    continue
                }
                var open = route
                if (open == null || size != targetSize) {
                    open?.second?.close()
                    open?.first?.close()
                    route = null
                    size = targetSize
                    open = openRoute(size)
                    route = open
                    keyWanted = true
                }
                val (graph, encoder) = open
                encoder.retarget(encoderBitrate())

                val got = avfilter.av_buffersink_get_frame(graph.outlet, frame)
                if (got == avutil.AVERROR_EAGAIN()) continue
                if (got < 0) throw IllegalStateException("the capture stopped: ${Ff.error(got)}")

                // The card captures faster than the session needs: only frames that are due are encoded.
                val now = System.nanoTime() / 1000L
                val interval = 1_000_000L / targetFps.coerceAtLeast(1)
                if (lastEncodedUs != 0L && now - lastEncodedUs < interval - interval / (2 * oversample) && !keyWanted) {
                    avutil.av_frame_unref(frame)
                    continue
                }
                if (startUs == 0L) startUs = now
                val key = keyWanted
                keyWanted = false
                val ok = encoder.encode(frame, key, now - startUs, emit)
                avutil.av_frame_unref(frame)
                if (!ok) throw IllegalStateException("$encoderName stopped encoding")
                lastEncodedUs = now
            }
        } catch (e: InterruptedException) {
            // Stopped.
        } finally {
            route?.second?.close()
            route?.first?.close()
            runCatching { avutil.av_frame_free(frame) }
        }
    }
}
