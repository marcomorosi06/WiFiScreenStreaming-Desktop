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
 * Module: platform/audio, native side
 *
 * JNI wrapper of the native audio engine (audio_engine.c, audio_engine_mac.m):
 * the loopback of the sound card, or of one output device the person chose
 * (the virtual cable mode), and nothing else. No microphone, no other program
 * started; the volume is never touched, only the opt-in mute (muteRender) of
 * the default output while the capture runs.
 * Samples are copied into one reused buffer, overwritten by wipeBuffer()
 * when the stream ends; the native side wipes its own buffers on stop.
 */

class AudioEngine(
    val sampleRate: Int = 48000,
    val channels: Int = 2,
    val bufferFrames: Int = 3200,
    /** Mute this PC's output while the capture runs (opt-in, restored on stop). */
    val muteRender: Boolean = false,
    /**
     * The output device to read (platform/AudioCable), null for what this PC plays.
     * Linux: a sink's monitor ("name.monitor"); Windows: the name of an output device.
     */
    val device: String? = null
) {
    var lastError: String = ""
        private set

    private var started = false

    private val numSamplesPerRead = bufferFrames * 2
    private val readBufShort = ShortArray(numSamplesPerRead)

    private external fun nativeStart(sampleRate: Int, channels: Int, bufferFrames: Int, muteRender: Boolean, device: String?): Boolean
    private external fun nativeRead(outBuf: ShortArray, numSamples: Int): Int
    private external fun nativeStop()
    private external fun nativeGetError(): String
    private external fun nativeSetDebug(enabled: Boolean)

    companion object {
        private var libraryLoaded = false
        private var loadError: String? = null

        fun loadLibrary(): Boolean {
            if (libraryLoaded) return true
            loadError?.let { return false }
            // Unpacked where only this user can write, in memory on Linux, and removed once loaded.
            val failure = NativeLibrary.load("audio_engine")
            if (failure != null) {
                loadError = failure
                return false
            }
            libraryLoaded = true
            return true
        }

        fun getLoadError(): String? = loadError

        @JvmStatic private external fun nativeSourceExists(name: String): Int
        @JvmStatic private external fun nativeCreateCable(sinkName: String): Boolean
        @JvmStatic private external fun nativeLastError(): String
        @JvmStatic private external fun nativeListOutputs(): String?

        /**
         * Linux and Windows: the output devices, as (name, description); null
         * when they cannot be listed (no sound server, other systems).
         */
        fun listOutputs(): List<Pair<String, String>>? {
            if (!loadLibrary()) return null
            val text = runCatching { nativeListOutputs() }.getOrNull() ?: return null
            return text.lineSequence()
                .mapNotNull { line ->
                    val tab = line.indexOf('\t')
                    if (tab <= 0) null else line.substring(0, tab) to line.substring(tab + 1).ifBlank { line.substring(0, tab) }
                }
                .distinctBy { it.first }
                .toList()
        }

        /** Linux: true or false when the sound server has that source; null when it cannot tell. */
        fun sourceExists(name: String): Boolean? {
            if (!loadLibrary()) return null
            return when (nativeSourceExists(name)) {
                1 -> true
                0 -> false
                else -> null
            }
        }

        /** Linux: a null sink of that name, through the sound server's own API. Null when done, the reason otherwise. */
        fun createCable(sinkName: String): String? {
            if (!loadLibrary()) return loadError ?: "the native audio engine is missing"
            return if (nativeCreateCable(sinkName)) null else nativeLastError().ifBlank { "the cable was not created" }
        }
    }

    fun start(): Boolean {
        if (!libraryLoaded) {
            lastError = loadError ?: "the native audio engine is not loaded"
            return false
        }
        if (started) return true

        nativeSetDebug(AppDebug.enabled)
        val ok = nativeStart(sampleRate, channels, bufferFrames, muteRender, device)
        if (!ok) {
            lastError = nativeGetError().ifEmpty { "the sound capture did not start" }
            return false
        }
        started = true
        lastError = ""
        return true
    }

    fun stop() {
        if (!started) return
        started = false
        if (libraryLoaded) nativeStop()
    }

    /**
     * The next samples, for a caller that owns its thread: null when the
     * capture failed, an empty array when nothing is available yet.
     */
    fun readBlocking(): ShortArray? {
        if (!started) {
            lastError = "the sound capture is not running"
            return null
        }
        val written = nativeRead(readBufShort, numSamplesPerRead)
        if (written < 0) {
            lastError = nativeGetError().ifEmpty { "the sound capture failed" }
            return null
        }
        if (written == 0) {
            Thread.sleep(2)
            return ShortArray(0)
        }
        return readBufShort.copyOf(written)
    }

    /** Overwrites the samples kept between two reads: the sound does not stay in memory longer than it has to. */
    fun wipeBuffer() {
        java.util.Arrays.fill(readBufShort, 0.toShort())
    }
}
