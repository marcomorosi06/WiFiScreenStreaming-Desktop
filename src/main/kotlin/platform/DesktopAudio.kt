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
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacpp.FloatPointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.ShortPointer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/*
 * Module: platform/audio
 *
 * The desktop side of the sound, behind the interfaces of core/media:
 *  - EngineAudioSource (WfssAudioCapture): what this PC plays, taken from the
 *    loopback of the sound card by the native audio engine;
 *  - FfOpusEncoder (WfssOpusEncoder) and FfOpusDecoder
 *    (WfssOpusDecoder): the Opus of the AUDIO of WFSS (section 25.1);
 *  - JavaSoundSink (WfssSpeaker): the speakers of this PC.
 *
 * Sound is transient: samples live in a few reused buffers, which are
 * overwritten when the stream ends. Nothing is ever written anywhere else.
 */

/** What this PC plays, through the native audio engine. start() may be called again after stop(). */
class EngineAudioSource(
    private val sampleRate: Int,
    private val channels: Int,
    private val muteLocal: Boolean
) : WfssAudioCapture {

    private var engine: AudioEngine? = null

    override var lastError: String = ""
        private set

    override fun start(): Boolean {
        if (!AudioEngine.loadLibrary()) {
            lastError = AudioEngine.getLoadError() ?: "the native audio engine is missing"
            return false
        }
        val made = AudioEngine(sampleRate = sampleRate, channels = channels, bufferFrames = sampleRate / 50, muteRender = muteLocal)
        if (!made.start()) {
            lastError = made.lastError
            return false
        }
        engine = made
        lastError = ""
        return true
    }

    override fun read(): ShortArray? {
        val active = engine ?: return null
        return active.readBlocking() ?: throw IllegalStateException(active.lastError.ifBlank { "the capture stopped" })
    }

    override fun stop() {
        val active = engine ?: return
        engine = null
        runCatching { active.stop() }
        active.wipeBuffer()
    }
}

/** Opus through ffmpeg's libopus encoder: 20 ms per packet, at 48 kHz. */
class FfOpusEncoder : WfssOpusEncoder {

    private var context: AVCodecContext? = null
    private var frame: AVFrame? = null
    private var packet: AVPacket? = null
    private var channels = 2
    private var pts = 0L

    override fun open(bitrate: Long, channels: Int, lossProtection: Boolean): Boolean {
        close()
        Ff.quiet()
        val found = avcodec.avcodec_find_encoder_by_name("libopus") ?: return false
        if (found.isNull) return false
        val ctx = avcodec.avcodec_alloc_context3(found) ?: return false
        this.channels = channels.coerceIn(1, 2)
        ctx.sample_rate(48000)
        ctx.sample_fmt(avutil.AV_SAMPLE_FMT_S16)
        avutil.av_channel_layout_default(ctx.ch_layout(), this.channels)
        ctx.bit_rate(bitrate.coerceIn(16_000L, 256_000L))
        ctx.time_base(avutil.av_make_q(1, 48000))

        val options = AVDictionary(null as Pointer?)
        avutil.av_dict_set(options, "application", "audio", 0)
        avutil.av_dict_set(options, "frame_duration", "20", 0)
        // Constant bitrate: an AUDIO of WFSS has the exact size of its epoch (section 25.1).
        avutil.av_dict_set(options, "vbr", "off", 0)
        if (lossProtection) {
            avutil.av_dict_set(options, "fec", "1", 0)
            avutil.av_dict_set(options, "packet_loss", "10", 0)
        }
        val code = avcodec.avcodec_open2(ctx, found, options)
        avutil.av_dict_free(options)
        if (code < 0) {
            avcodec.avcodec_free_context(ctx)
            return false
        }
        val f = avutil.av_frame_alloc()
        f.nb_samples(FRAMES)
        f.format(avutil.AV_SAMPLE_FMT_S16)
        f.sample_rate(48000)
        avutil.av_channel_layout_copy(f.ch_layout(), ctx.ch_layout())
        if (avutil.av_frame_get_buffer(f, 0) < 0) {
            Ff.free(f)
            avcodec.avcodec_free_context(ctx)
            return false
        }
        context = ctx
        frame = f
        packet = avcodec.av_packet_alloc()
        pts = 0
        return true
    }

    override fun encode(pcm: ShortArray, out: ByteArray, outOffset: Int, outLimit: Int): Int {
        val ctx = context ?: return 0
        val f = frame ?: return 0
        val pkt = packet ?: return 0
        if (pcm.size < FRAMES * channels) return 0
        if (avutil.av_frame_make_writable(f) < 0) return 0
        ShortPointer(f.data(0)).position(0).put(pcm, 0, FRAMES * channels)
        f.pts(pts)
        pts += FRAMES
        if (avcodec.avcodec_send_frame(ctx, f) < 0) return 0
        var written = 0
        while (true) {
            val got = avcodec.avcodec_receive_packet(ctx, pkt)
            if (got < 0) break
            val size = pkt.size()
            if (written == 0 && size > 0 && size <= outLimit && outOffset + size <= out.size) {
                pkt.data().position(0).get(out, outOffset, size)
                written = size
            }
            avcodec.av_packet_unref(pkt)
        }
        return written
    }

    override fun close() {
        packet?.let { runCatching { avcodec.av_packet_free(it) } }
        packet = null
        Ff.free(frame)
        frame = null
        context?.let { runCatching { avcodec.avcodec_free_context(it) } }
        context = null
    }

    companion object {
        private const val FRAMES = 960

        fun available(): Boolean = runCatching {
            val found = avcodec.avcodec_find_encoder_by_name("libopus")
            found != null && !found.isNull
        }.getOrDefault(false)
    }
}

/** Opus through ffmpeg's own decoder, which is part of every build. */
class FfOpusDecoder : WfssOpusDecoder {

    private var context: AVCodecContext? = null
    private var frame: AVFrame? = null
    private var packet: AVPacket? = null
    private var channels = 2

    override fun open(sampleRate: Int, channels: Int): Boolean {
        close()
        Ff.quiet()
        val found = avcodec.avcodec_find_decoder(avcodec.AV_CODEC_ID_OPUS) ?: return false
        if (found.isNull) return false
        val ctx = avcodec.avcodec_alloc_context3(found) ?: return false
        this.channels = channels.coerceIn(1, 2)
        ctx.sample_rate(48000)
        avutil.av_channel_layout_default(ctx.ch_layout(), this.channels)
        if (avcodec.avcodec_open2(ctx, found, null as AVDictionary?) < 0) {
            avcodec.avcodec_free_context(ctx)
            return false
        }
        context = ctx
        frame = avutil.av_frame_alloc()
        packet = avcodec.av_packet_alloc()
        return true
    }

    override fun decode(packet: ByteArray, offset: Int, length: Int, out: ShortArray): Int {
        val ctx = context ?: return 0
        val f = frame ?: return 0
        val pkt = this.packet ?: return 0
        if (length <= 0 || offset < 0 || offset + length > packet.size) return 0
        if (avcodec.av_new_packet(pkt, length) < 0) return 0
        pkt.data().position(0).put(packet, offset, length)
        val sent = avcodec.avcodec_send_packet(ctx, pkt)
        avcodec.av_packet_unref(pkt)
        if (sent < 0) return 0

        var frames = 0
        while (true) {
            val got = avcodec.avcodec_receive_frame(ctx, f)
            if (got < 0) break
            frames += copyOut(f, out, frames)
            avutil.av_frame_unref(f)
        }
        return frames
    }

    /** The decoder gives float samples, one plane per channel, or interleaved: both become 16 bit interleaved. */
    private fun copyOut(f: AVFrame, out: ShortArray, already: Int): Int {
        val count = f.nb_samples()
        val have = f.ch_layout().nb_channels().coerceAtLeast(1)
        val room = (out.size / channels) - already
        val n = minOf(count, room)
        if (n <= 0) return 0
        val planar = f.format() == avutil.AV_SAMPLE_FMT_FLTP
        val interleaved = f.format() == avutil.AV_SAMPLE_FMT_FLT
        if (!planar && !interleaved) return 0
        for (c in 0 until channels) {
            val source = if (planar) FloatPointer(f.data(minOf(c, have - 1))) else FloatPointer(f.data(0))
            for (i in 0 until n) {
                val value = if (planar) source.get(i.toLong()) else source.get((i * have + minOf(c, have - 1)).toLong())
                val scaled = (value * 32767f).toInt().coerceIn(-32768, 32767)
                out[(already + i) * channels + c] = scaled.toShort()
            }
        }
        return n
    }

    override fun close() {
        packet?.let { runCatching { avcodec.av_packet_free(it) } }
        packet = null
        frame?.let { runCatching { avutil.av_frame_free(it) } }
        frame = null
        context?.let { runCatching { avcodec.avcodec_free_context(it) } }
        context = null
    }

    companion object {
        fun available(): Boolean = runCatching {
            val found = avcodec.avcodec_find_decoder(avcodec.AV_CODEC_ID_OPUS)
            found != null && !found.isNull
        }.getOrDefault(false)
    }
}

/**
 * The speakers of this PC. Writes never block: when more than a fraction
 * of a second is already waiting, new samples are dropped so the sound does
 * not drift behind the picture.
 */
/**
 * The speakers. [delayMs] is the sound kept ready before them: a packet
 * that would take the queue past it, plus one packet of room, is left out,
 * so that the delay does not grow when the other device's clock runs a
 * little faster than this one or after a burst of the network.
 */
class JavaSoundSink(private val onEvent: (String) -> Unit, private val delayMs: Int = 80) : WfssSpeaker {

    @Volatile
    var muted = false

    private var line: SourceDataLine? = null
    private var bytes = ByteArray(0)
    private var frameSize = 4
    private var target = 0
    private var room = 0

    override fun open(sampleRate: Int, channels: Int): Boolean {
        close()
        return try {
            val format = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
            val made = AudioSystem.getSourceDataLine(format)
            frameSize = 2 * channels
            target = sampleRate * delayMs.coerceIn(20, 500) / 1000
            // One packet of 20 ms above the target.
            room = sampleRate / 50
            // Twice the target, at least 100 ms: the line never refuses what the target allows.
            made.open(format, maxOf(target * 2, sampleRate / 10) * frameSize)
            made.start()
            line = made
            true
        } catch (e: Exception) {
            onEvent("sound: the speakers could not be opened: ${e.message}")
            false
        }
    }

    override fun write(samples: ShortArray, count: Int) {
        val out = line ?: return
        val size = count * 2
        if (size <= 0) return
        if (bytes.size < size) {
            bytes.fill(0)
            bytes = ByteArray(size)
        }
        if (muted) {
            java.util.Arrays.fill(bytes, 0, size, 0)
        } else {
            for (i in 0 until count) {
                val v = samples[i].toInt()
                bytes[i * 2] = v.toByte()
                bytes[i * 2 + 1] = (v shr 8).toByte()
            }
        }
        if (out.available() < size) return
        if (pendingFrames() + size / frameSize > target + room) return
        out.write(bytes, 0, size - size % frameSize)
    }

    override fun pendingFrames(): Int {
        val out = line ?: return 0
        return ((out.bufferSize - out.available()) / frameSize).coerceAtLeast(0)
    }

    override fun close() {
        val out = line
        line = null
        if (out != null) {
            runCatching { out.stop() }
            runCatching { out.flush() }
            runCatching { out.close() }
        }
        bytes.fill(0)
    }
}
