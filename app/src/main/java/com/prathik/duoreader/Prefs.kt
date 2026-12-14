package com.prathik.duoreader

import android.content.Context

/** Small wrapper around SharedPreferences for the few settings the app has. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("duo_reader", Context.MODE_PRIVATE)

    /** Package names of the apps whose notifications are read aloud. You pick these in the app. */
    var targetPackages: Set<String>
        get() = sp.getStringSet("target_pkgs", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("target_pkgs", v.toSet()).apply()

    /** False until the first launch has pre-ticked Claude Duet. */
    var setupDone: Boolean
        get() = sp.getBoolean("setup_done", false)
        set(v) = sp.edit().putBoolean("setup_done", v).apply()

    /** Say the app's name before the message ("WhatsApp: …"). */
    var sayAppName: Boolean
        get() = sp.getBoolean("say_app_name", true)
        set(v) = sp.edit().putBoolean("say_app_name", v).apply()

    /** How much of each notification to read. Default: just the message, without the title. */
    var readAmount: String
        get() = sp.getString("read_amount", READ_MESSAGE) ?: READ_MESSAGE
        set(v) = sp.edit().putString("read_amount", v).apply()

    /** Comma-separated words/phrases never to read out, e.g. "from channel daily stuff". */
    var skipPhrases: String
        get() = sp.getString("skip_phrases", "") ?: ""
        set(v) = sp.edit().putString("skip_phrases", v).apply()

    companion object {
        const val READ_MESSAGE = "message"     // message only, skip the title
        const val READ_SENTENCE = "sentence"   // first sentence of the message only
        const val READ_TITLE = "title"         // title only
        const val READ_ALL = "all"             // title and full message

        const val ENGINE_NATURAL = "natural"
        const val ENGINE_PHONE = "phone"
        const val ENGINE_CLOUD = "cloud"
        val ENGINE_OPTIONS = listOf(
            ENGINE_NATURAL to "Natural voice (free, works offline)",
            ENGINE_PHONE to "Phone's built-in voice",
            ENGINE_CLOUD to "OpenAI voice (paid, needs a key)",
        )

        /** Kokoro v0.19 speakers: id to name. */
        val NATURAL_SPEAKERS = listOf(
            1 to "Bella (US, female)",
            3 to "Sarah (US, female)",
            2 to "Nicole (US, female, soft)",
            4 to "Sky (US, female)",
            0 to "Default (US, female)",
            5 to "Adam (US, male)",
            6 to "Michael (US, male)",
            7 to "Emma (British, female)",
            8 to "Isabella (British, female)",
            9 to "George (British, male)",
            10 to "Lewis (British, male)",
        )
        val READ_OPTIONS = listOf(
            READ_MESSAGE to "Message only (skip the title)",
            READ_SENTENCE to "First sentence of the message",
            READ_TITLE to "Title only",
            READ_ALL to "Everything (title and message)",
        )
    }

    /** Which voice reads aloud: natural (free, offline Kokoro), phone (built-in), or cloud (OpenAI). */
    var engine: String
        get() = sp.getString("engine", ENGINE_NATURAL) ?: ENGINE_NATURAL
        set(v) = sp.edit().putString("engine", v).apply()

    /** Speaker number inside the natural voice model. 1 = Bella. */
    var naturalSpeaker: Int
        get() = sp.getInt("natural_speaker", 1)
        set(v) = sp.edit().putInt("natural_speaker", v).apply()

    /** Play a small beep before each notification. */
    var beep: Boolean
        get() = sp.getBoolean("beep", true)
        set(v) = sp.edit().putBoolean("beep", v).apply()

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Name of the on-device voice to use; empty = pick the most natural one automatically. */
    var deviceVoice: String
        get() = sp.getString("device_voice", "") ?: ""
        set(v) = sp.edit().putString("device_voice", v).apply()

    /** Optional OpenAI key for the lifelike cloud voice. Empty = on-device voice only. */
    var openAiKey: String
        get() = sp.getString("openai_key", "") ?: ""
        set(v) = sp.edit().putString("openai_key", v.trim()).apply()

    var cloudVoice: String
        get() = sp.getString("cloud_voice", "coral") ?: "coral"
        set(v) = sp.edit().putString("cloud_voice", v).apply()
}
