package com.prathik.duoreader

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Speaks text one item at a time.
 * - Natural (default): free offline Kokoro voice, see NaturalVoice.
 * - Cloud: OpenAI voice if you add a key.
 * - Phone, or if the others fail: the most natural voice installed on the phone.
 * Music or videos are lowered while it talks, then come back.
 */
class Speaker private constructor(context: Context) {

    companion object {
        private const val TAG = "DuoReader"
        @Volatile private var instance: Speaker? = null
        fun get(context: Context): Speaker =
            instance ?: synchronized(this) {
                instance ?: Speaker(context.applicationContext).also { instance = it }
            }

        val CLOUD_VOICES = listOf("coral", "nova", "shimmer", "sage", "ash", "ballad", "alloy", "echo", "verse")
    }

    private val app = context
    private val prefs = Prefs(context)
    private val queue = Executors.newSingleThreadExecutor()
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val ttsReady = CountDownLatch(1)
    private val pending = HashMap<String, CountDownLatch>()
    private val tts: TextToSpeech = TextToSpeech(context) { status ->
        if (status == TextToSpeech.SUCCESS) configureTts()
        ttsReady.countDown()
    }

    // ---------- public ----------

    fun say(raw: String) {
        val text = clean(raw)
        if (text.isBlank()) return
        queue.execute { speakNow(text) }
    }

    /** Installed voices, most natural first, for the settings screen. */
    fun availableVoices(): List<Voice> {
        ttsReady.await(3, TimeUnit.SECONDS)
        return (tts.voices ?: emptySet())
            .filter { it.locale.language == "en" && !isNotInstalled(it) }
            .sortedByDescending { score(it) }
    }

    fun applyDeviceVoice() = configureTts()

    /** Loads the natural voice in the background so the first notification is quick. */
    fun warmUp() {
        if (prefs.engine == Prefs.ENGINE_NATURAL) {
            queue.execute { runCatching { NaturalVoice.warmUp(app) } }
        }
    }

    /** A small, soft beep: one short 880 Hz tone with smooth edges, about a tenth of a second. */
    private val beepPcm: ShortArray by lazy {
        val rate = 24_000
        val n = rate * 90 / 1000
        ShortArray(n) { i ->
            val t = i.toDouble() / rate
            val fadeIn = (i / (rate * 0.006)).coerceAtMost(1.0)
            val fadeOut = Math.exp(-t * 28)
            (Math.sin(2 * Math.PI * 880 * t) * fadeIn * fadeOut * 0.22 * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun playBeep() {
        val pcm = beepPcm
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(24_000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(90L + 160L)   // the beep, then a short pause before the voice
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    // ---------- internals ----------

    private fun speakNow(text: String) {
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).build()
        audio.requestAudioFocus(focus)
        try {
            if (prefs.beep) playBeep()
            val spoken = when (prefs.engine) {
                Prefs.ENGINE_NATURAL -> runCatching { NaturalVoice.speak(app, text, prefs.naturalSpeaker, attrs) }
                    .onFailure { Log.w(TAG, "Natural voice failed, using phone voice", it) }
                    .getOrDefault(false)
                Prefs.ENGINE_CLOUD -> prefs.openAiKey.isNotEmpty() && runCatching { speakCloud(text, prefs.openAiKey) }
                    .onFailure { Log.w(TAG, "Cloud voice failed, using phone voice", it) }
                    .getOrDefault(false)
                else -> false
            }
            if (!spoken) speakDevice(text)
        } finally {
            audio.abandonAudioFocusRequest(focus)
        }
    }

    /** OpenAI text-to-speech: very human-sounding, needs internet and an API key. */
    private fun speakCloud(text: String, key: String): Boolean {
        val body = JSONObject()
            .put("model", "gpt-4o-mini-tts")
            .put("voice", prefs.cloudVoice)
            .put("input", text)
            .put("instructions",
                "Read this like a friendly person reading a message aloud to a friend: " +
                "warm, relaxed, natural pace, light expression. Not robotic, not announcer-like.")
            .put("response_format", "mp3")

        val conn = (URL("https://api.openai.com/v1/audio/speech").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        if (conn.responseCode != 200) {
            val err = conn.errorStream?.bufferedReader()?.readText()
            throw IllegalStateException("HTTP ${conn.responseCode}: $err")
        }
        val file = File(app.cacheDir, "speech.mp3")
        conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }

        val done = CountDownLatch(1)
        val player = MediaPlayer().apply {
            setAudioAttributes(attrs)
            setDataSource(file.absolutePath)
            setOnCompletionListener { done.countDown() }
            setOnErrorListener { _, _, _ -> done.countDown(); true }
            prepare()
            start()
        }
        done.await(3, TimeUnit.MINUTES)
        player.release()
        return true
    }

    private fun speakDevice(text: String) {
        if (!ttsReady.await(5, TimeUnit.SECONDS)) return
        val id = UUID.randomUUID().toString()
        val done = CountDownLatch(1)
        synchronized(pending) { pending[id] = done }
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, id)
        done.await(3, TimeUnit.MINUTES)
        synchronized(pending) { pending.remove(id) }
    }

    private fun configureTts() {
        tts.setAudioAttributes(attrs)
        tts.setSpeechRate(0.97f)   // a touch slower than default sounds less rushed
        tts.setPitch(1.0f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = release(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = release(id)
            override fun onError(id: String?, code: Int) = release(id)
            private fun release(id: String?) { synchronized(pending) { pending[id]?.countDown() } }
        })

        val voices = (tts.voices ?: emptySet()).filter { !isNotInstalled(it) }
        val chosen = voices.firstOrNull { it.name == prefs.deviceVoice }
            ?: voices.filter { it.locale.language == "en" }.maxByOrNull { score(it) }
        if (chosen != null) tts.voice = chosen else tts.language = Locale.getDefault()
    }

    /** Higher = more natural. Neural/network voices and your own region's accent rank first. */
    private fun score(v: Voice): Int {
        var s = v.quality                                    // 100..500
        if (v.isNetworkConnectionRequired) s += 60           // Google's cloud voices are the most lifelike
        if (v.locale.country == Locale.getDefault().country) s += 40
        if (v.name.contains("neural", true) || v.name.contains("-x-", true)) s += 20
        return s
    }

    private fun isNotInstalled(v: Voice) =
        v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true

    /** Turns notification text into something pleasant to hear. */
    private fun clean(s: String): String = s
        .replace(Regex("https?://\\S+"), "a link")
        .replace(Regex("```[\\s\\S]*?```"), " a code snippet ")
        .replace(Regex("[*_`#>|~]+"), " ")
        .replace(Regex("[\\p{So}\\p{Cn}]"), "")              // emoji and symbols
        .replace(Regex("\\s+"), " ")
        .trim()
        .let { if (it.length > 700) it.take(700).substringBeforeLast(' ') + "… and more." else it }
}
