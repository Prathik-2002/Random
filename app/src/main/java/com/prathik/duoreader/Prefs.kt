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
