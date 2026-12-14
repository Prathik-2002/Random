package com.prathik.duoreader

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue

/**
 * Free, offline, human-sounding voice: the open-source Kokoro model running on the phone
 * through sherpa-onnx. The model (about 100 MB) is downloaded once from the settings screen.
 */
object NaturalVoice {
    private const val TAG = "DuoReader"
    private const val MODEL_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2"
    private val NEEDED = setOf("model.int8.onnx", "voices.bin", "tokens.txt")

    // ---------- download state (read by the settings screen) ----------
    @Volatile var downloading = false
        private set
    @Volatile var progressPercent = 0
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var listener: (() -> Unit)? = null

    private fun dir(context: Context) = File(context.filesDir, "kokoro")

    fun isReady(context: Context) = NEEDED.all { File(dir(context), it).isFile }

    /** Downloads and unpacks the voice in the background. Safe to call twice. */
    fun download(context: Context) {
        val app = context.applicationContext
        if (downloading || isReady(app)) return
        downloading = true; progressPercent = 0; lastError = null
        listener?.invoke()
        Thread {
            val tmp = File(app.filesDir, "kokoro.tmp")
            try {
                tmp.deleteRecursively(); tmp.mkdirs()
                val conn = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
                }
                if (conn.responseCode != 200) error("Download failed (HTTP ${conn.responseCode})")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: 103_248_205L
                val counted = Counting(BufferedInputStream(conn.inputStream, 1 shl 16)) { read ->
                    val p = (read * 100 / total).toInt().coerceIn(0, 100)
                    if (p != progressPercent) { progressPercent = p; listener?.invoke() }
                }
                TarArchiveInputStream(BZip2CompressorInputStream(counted)).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        val name = entry.name.substringAfterLast('/')
                        if (entry.isDirectory || name !in NEEDED) continue
                        File(tmp, name).outputStream().use { tar.copyTo(it, 1 shl 16) }
                    }
                }
                if (!NEEDED.all { File(tmp, it).isFile }) error("Voice files missing after download")
                dir(app).deleteRecursively()
                if (!tmp.renameTo(dir(app))) error("Couldn't save the voice")
                progressPercent = 100
            } catch (t: Throwable) {
                Log.e(TAG, "Voice download failed", t)
                lastError = t.message ?: t.javaClass.simpleName
                tmp.deleteRecursively()
            } finally {
                downloading = false
                listener?.invoke()
            }
        }.start()
    }

    // ---------- speaking ----------
    private var tts: OfflineTts? = null
    private var phonemizerReady = false

    /** Loads the model into memory (a second or two) so the first notification isn't delayed. */
    @Synchronized
    fun warmUp(context: Context): Boolean {
        if (tts != null) return true
        val app = context.applicationContext
        if (!isReady(app)) return false
        if (!phonemizerReady) { piperPhonemizeInitialize(app); phonemizerReady = true }
        val d = dir(app).absolutePath
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "$d/model.int8.onnx",
                    voices = "$d/voices.bin",
                    tokens = "$d/tokens.txt",
                ),
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
                provider = "cpu",
            ),
            maxNumSentences = 1,
        )
        tts = OfflineTts(assetManager = null, config = config)
        return true
    }

    /**
     * Speaks [text] and returns when playback has finished. Returns false if the voice
     * isn't downloaded or something failed, so the caller can fall back to the phone voice.
     * Audio starts after the first sentence is ready; later sentences are made while it plays.
     */
    @Synchronized
    fun speak(context: Context, text: String, speaker: Int, attrs: AudioAttributes): Boolean {
        if (!warmUp(context)) return false
        val engine = tts ?: return false

        val lang = engine.lang().ifEmpty { "en-us" }
        val result = piperPhonemizeText(text, lang) ?: return false
        val sentences = try {
            Array(result.numSentences) { i -> result.getPhonemes(i) }
        } finally {
            result.close()
        }
        if (sentences.isEmpty()) return true

        val rate = engine.sampleRate()
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, rate * 4 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        // The model hands over audio one sentence at a time; a separate thread plays it
        // so the next sentence can be generated meanwhile.
        val chunks = LinkedBlockingQueue<FloatArray>()
        val end = FloatArray(0)
        var framesWritten = 0L
        val player = Thread {
            track.play()
            while (true) {
                val chunk = chunks.take()
                if (chunk === end) break
                track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                framesWritten += chunk.size
            }
        }
        player.start()

        return try {
            val gen = GenerationConfig(sid = speaker, speed = 1.0f)
            gen.phonemeCodepoints = sentences
            engine.generateWithConfigAndCallback("", gen) { samples ->
                chunks.put(samples.copyOf())
                1   // keep going
            }
            chunks.put(end)
            player.join()
            // Wait until the speaker has actually played everything we wrote.
            val deadline = System.currentTimeMillis() + 5_000
            while (track.playbackHeadPosition < framesWritten && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Natural voice failed", t)
            chunks.put(end)
            false
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    /** Wraps a stream and reports how many bytes have been read (for the progress bar). */
    private class Counting(input: InputStream, val onRead: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) { count++; onRead(count) } }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) { count += it; onRead(count) } }
    }
}
