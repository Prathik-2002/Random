package com.prathik.duoreader

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

/** One simple settings screen: turn on access, tick the apps to read, pick a voice, test it. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var accessStatus: TextView
    private lateinit var accessButton: Button
    private var refreshNatural: () -> Unit = {}

    private data class AppItem(val label: String, val pkg: String) { override fun toString() = label }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val speaker = Speaker.get(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        fun header(t: String) = root.addView(TextView(this).apply {
            text = t; textSize = 18f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(20), 0, dp(6))
        })
        fun note(t: String) = root.addView(TextView(this).apply { text = t; textSize = 14f; alpha = 0.75f })

        root.addView(TextView(this).apply { text = getString(R.string.app_name); textSize = 26f; setTypeface(typeface, Typeface.BOLD) })
        note("Reads notifications from the apps you choose out loud, in a natural voice.")

        // 1. Notification access
        header("1. Notification access")
        accessStatus = TextView(this).apply { textSize = 15f }
        root.addView(accessStatus)
        accessButton = Button(this).apply {
            text = "Turn on notification access"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        root.addView(accessButton)

        root.addView(Switch(this).apply {
            text = "Read notifications aloud"
            isChecked = prefs.enabled
            setPadding(0, dp(8), 0, 0)
            setOnCheckedChangeListener { _, on -> prefs.enabled = on }
        })

        // 2. Which apps
        header("2. Apps to read aloud")
        val apps = launcherApps()
        if (!prefs.setupDone) {   // first launch: tick Claude Duet if it's installed
            prefs.targetPackages = apps.filter { it.label.contains("duet", true) }.map { it.pkg }.toSet()
            prefs.setupDone = true
        }
        val countText = TextView(this).apply { textSize = 14f; alpha = 0.75f }
        fun refreshCount() {
            val n = prefs.targetPackages.size
            countText.text = if (n == 0) "No apps ticked yet. Tick any app below."
                             else "$n app${if (n == 1) "" else "s"} ticked. Untick to stop reading it."
        }
        refreshCount()
        root.addView(countText)

        root.addView(Switch(this).apply {
            text = "Say the app's name first"
            isChecked = prefs.sayAppName
            setOnCheckedChangeListener { _, on -> prefs.sayAppName = on }
        })

        note("What to read from each notification:")
        root.addView(Spinner(this).apply {
            val opts = Prefs.READ_OPTIONS
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, opts.map { it.second })
            setSelection(opts.indexOfFirst { it.first == prefs.readAmount }.coerceAtLeast(0))
            onItemSelectedListener = onSelect { prefs.readAmount = opts[it].first }
        })

        note("Never read these words (separate with commas):")
        root.addView(EditText(this).apply {
            hint = "e.g. Daily stuff, from channel"
            setText(prefs.skipPhrases)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { prefs.skipPhrases = s.toString() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })

        val search = EditText(this).apply { hint = "Search apps"; setSingleLine() }
        root.addView(search)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rows = apps.map { app ->
            app to CheckBox(this).apply {
                text = app.label
                textSize = 16f
                setPadding(0, dp(6), 0, dp(6))
                isChecked = app.pkg in prefs.targetPackages
                setOnCheckedChangeListener { _, on ->
                    prefs.targetPackages = if (on) prefs.targetPackages + app.pkg else prefs.targetPackages - app.pkg
                    refreshCount()
                }
            }
        }
        // Ticked apps first, then the rest alphabetically.
        rows.sortedByDescending { it.second.isChecked }.forEach { list.addView(it.second) }
        root.addView(list)
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s.toString().trim()
                rows.forEach { (app, box) ->
                    box.visibility = if (q.isEmpty() || app.label.contains(q, true)) View.VISIBLE else View.GONE
                }
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        // 3. Voice
        header("3. Voice")
        fun noteIn(parent: LinearLayout, t: String) =
            parent.addView(TextView(this).apply { text = t; textSize = 14f; alpha = 0.75f; setPadding(0, dp(8), 0, 0) })
        fun box() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(Switch(this).apply {
            text = "Play a small beep first"
            isChecked = prefs.beep
            setOnCheckedChangeListener { _, on -> prefs.beep = on }
        })

        val engines = Prefs.ENGINE_OPTIONS
        val engineSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, engines.map { it.second })
            setSelection(engines.indexOfFirst { it.first == prefs.engine }.coerceAtLeast(0))
        }
        root.addView(engineSpinner)

        // Natural (Kokoro) voice
        val naturalBox = box()
        val naturalStatus = TextView(this).apply { textSize = 15f; setPadding(0, dp(8), 0, 0) }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val downloadButton = Button(this).apply {
            text = "Download natural voice (about 100 MB, once)"
            setOnClickListener { NaturalVoice.download(this@MainActivity) }
        }
        naturalBox.addView(naturalStatus)
        naturalBox.addView(progress)
        naturalBox.addView(downloadButton)
        noteIn(naturalBox, "Who should read:")
        naturalBox.addView(Spinner(this).apply {
            val people = Prefs.NATURAL_SPEAKERS
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, people.map { it.second })
            setSelection(people.indexOfFirst { it.first == prefs.naturalSpeaker }.coerceAtLeast(0))
            onItemSelectedListener = onSelect { prefs.naturalSpeaker = people[it].first }
        })
        refreshNatural = {
            val ready = NaturalVoice.isReady(this)
            naturalStatus.text = when {
                ready -> "✅ Natural voice is ready."
                NaturalVoice.downloading ->
                    if (NaturalVoice.progressPercent < 100) "Downloading… ${NaturalVoice.progressPercent}% (keep the app open)"
                    else "Unpacking…"
                NaturalVoice.lastError != null -> "Download failed: ${NaturalVoice.lastError}. Check your internet and try again."
                else -> "Not downloaded yet. Until then, the phone's voice is used."
            }
            progress.progress = NaturalVoice.progressPercent
            progress.visibility = if (NaturalVoice.downloading) View.VISIBLE else View.GONE
            downloadButton.visibility = if (ready || NaturalVoice.downloading) View.GONE else View.VISIBLE
        }
        NaturalVoice.listener = { runOnUiThread { refreshNatural() } }
        refreshNatural()
        root.addView(naturalBox)

        // Phone's built-in voice
        val phoneBox = box()
        noteIn(phoneBox, "Phone voice:")
        val voices = speaker.availableVoices()
        val voiceNames = listOf("Automatic — most natural") + voices.map {
            "${it.locale.displayName} · ${it.name}" + if (it.isNetworkConnectionRequired) " · online HD" else ""
        }
        phoneBox.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, voiceNames)
            val i = voices.indexOfFirst { it.name == prefs.deviceVoice }
            setSelection(if (i >= 0) i + 1 else 0)
            onItemSelectedListener = onSelect { pos ->
                prefs.deviceVoice = if (pos == 0) "" else voices[pos - 1].name
                speaker.applyDeviceVoice()
            }
        })
        root.addView(phoneBox)

        // OpenAI voice
        val cloudBox = box()
        noteIn(cloudBox, "Paste an OpenAI API key. Costs a fraction of a cent per notification.")
        cloudBox.addView(EditText(this).apply {
            hint = "sk-…"
            setText(prefs.openAiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { prefs.openAiKey = s.toString() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
        cloudBox.addView(Spinner(this).apply {
            val names = Speaker.CLOUD_VOICES
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                names.map { "Cloud voice: ${it.replaceFirstChar(Char::uppercase)}" })
            setSelection(names.indexOf(prefs.cloudVoice).coerceAtLeast(0))
            onItemSelectedListener = onSelect { prefs.cloudVoice = names[it] }
        })
        root.addView(cloudBox)

        fun showEngine(engine: String) {
            naturalBox.visibility = if (engine == Prefs.ENGINE_NATURAL) View.VISIBLE else View.GONE
            phoneBox.visibility = if (engine == Prefs.ENGINE_PHONE) View.VISIBLE else View.GONE
            cloudBox.visibility = if (engine == Prefs.ENGINE_CLOUD) View.VISIBLE else View.GONE
        }
        showEngine(prefs.engine)
        engineSpinner.onItemSelectedListener = onSelect {
            prefs.engine = engines[it].first
            showEngine(prefs.engine)
            speaker.warmUp()
        }

        // 4. Test
        header("4. Try it")
        root.addView(Button(this).apply {
            text = "Play a sample"
            setOnClickListener {
                speaker.say("Hey Prathik. Your task is done. I finished the report and sent it to your inbox.")
            }
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onDestroy() {
        NaturalVoice.listener = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshNatural()
        val on = hasAccess()
        accessStatus.text = if (on) "✅ On — ready to read your chosen apps"
                            else "❌ Off — tap below and switch on \"Notification Reader\""
        accessButton.visibility = if (on) View.GONE else View.VISIBLE
    }

    private fun hasAccess(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(this, ReaderService::class.java).flattenToString()
        return enabled.split(":").any { it == me }
    }

    private fun launcherApps(): List<AppItem> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, 0)
            .map { AppItem(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private fun onSelect(block: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = block(pos)
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
