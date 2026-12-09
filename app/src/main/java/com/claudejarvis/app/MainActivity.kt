package com.claudejarvis.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity(), JarvisBus.Listener {

    private lateinit var prefs: Prefs
    private lateinit var statusView: TextView
    private lateinit var partialView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var startBtn: Button
    private lateinit var settingsBox: LinearLayout
    private lateinit var settingsScroll: ScrollView
    private lateinit var toggleView: TextView
    private lateinit var anthropicField: EditText
    private lateinit var picoField: EditText
    private lateinit var wakeSpin: Spinner
    private lateinit var langSpin: Spinner
    private lateinit var modelSpin: Spinner
    private lateinit var sensSpin: Spinner
    private lateinit var searchSwitch: Switch
    private lateinit var followSwitch: Switch
    private lateinit var overlayBtn: Button
    private lateinit var batteryBtn: Button

    private var pendingAction: String? = null

    private val cAccent = Color.parseColor("#38D6F5")
    private val cText = Color.parseColor("#E6EDF7")
    private val cMuted = Color.parseColor("#8A97AD")
    private val cPanel = Color.parseColor("#131C2E")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(buildUi())
        loadSettings()
        // First run: open settings so the keys can be entered.
        if (prefs.anthropicKey.isBlank()) showSettings(true)
        handleAssist(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAssist(intent)
    }

    override fun onResume() {
        super.onResume()
        JarvisBus.add(this)
        onStatus(JarvisBus.status)
        renderLog()
        refreshPermissionButtons()
    }

    override fun onPause() {
        JarvisBus.remove(this)
        saveSettings()
        super.onPause()
    }

    /** Opened by the phone's assist gesture: start listening right away. */
    private fun handleAssist(i: Intent?) {
        if (i?.action == Intent.ACTION_ASSIST || i?.action == Intent.ACTION_VOICE_COMMAND) {
            go(JarvisService.ACTION_TALK)
        }
    }

    // ---------------- actions ----------------

    private fun go(action: String) {
        saveSettings()
        if (prefs.anthropicKey.isBlank()) {
            showSettings(true)
            toast("Add your Claude API key first.")
            anthropicField.requestFocus()
            return
        }
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            pendingAction = action
            requestPermissions(missing.toTypedArray(), 42)
            return
        }
        JarvisService.send(this, action)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            pendingAction?.let { JarvisService.send(this, it) }
        } else {
            toast("Jarvis needs the microphone to hear you.")
        }
        pendingAction = null
    }

    // ---------------- bus ----------------

    override fun onStatus(status: String) {
        statusView.text = status
        startBtn.text = if (JarvisService.running) "Turn off" else "Start Jarvis"
        if (!status.startsWith("Listening")) partialView.text = ""
    }

    override fun onPartial(text: String) {
        partialView.text = "“$text”"
    }

    override fun onLog(who: String, text: String) = renderLog()

    private fun renderLog() {
        val sb = SpannableStringBuilder()
        if (JarvisBus.history.isEmpty()) {
            sb.append("Say the wake word, or tap Talk.\n\nTry: “What's the weather in Mumbai?”, " +
                "“Set an alarm for 6:30”, “Open YouTube and play lo-fi music”, “Turn on the flashlight”, " +
                "“Explain black holes simply”.")
            sb.setSpan(ForegroundColorSpan(cMuted), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for ((who, msg) in JarvisBus.history) {
            val start = sb.length
            val (label, color) = when (who) {
                "you" -> "You" to cText
                "jarvis" -> "Jarvis" to cAccent
                "tool" -> "⚙" to cMuted
                else -> "!" to Color.parseColor("#F5A524")
            }
            sb.append(label).append("  ")
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val mStart = sb.length
            sb.append(msg).append("\n\n")
            if (who == "tool" || who == "error") {
                sb.setSpan(ForegroundColorSpan(cMuted), mStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        logView.text = sb
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ---------------- settings ----------------

    private fun loadSettings() {
        anthropicField.setText(prefs.anthropicKey)
        picoField.setText(prefs.picovoiceKey)
        wakeSpin.setSelection(Prefs.WAKE_WORDS.indexOfFirst { it.second == prefs.wakeWord }.coerceAtLeast(0))
        langSpin.setSelection(Prefs.LANGUAGES.indexOfFirst { it.second == prefs.language }.coerceAtLeast(0))
        modelSpin.setSelection(Prefs.MODELS.indexOfFirst { it.second == prefs.model }.coerceAtLeast(0))
        sensSpin.setSelection(Prefs.SENSITIVITIES.indexOfFirst { it.second == prefs.sensitivity }.coerceAtLeast(0))
        searchSwitch.isChecked = prefs.webSearch
        followSwitch.isChecked = prefs.followUp
    }

    private fun saveSettings() {
        if (!::anthropicField.isInitialized) return
        prefs.anthropicKey = anthropicField.text.toString()
        prefs.picovoiceKey = picoField.text.toString()
        prefs.wakeWord = Prefs.WAKE_WORDS[wakeSpin.selectedItemPosition.coerceAtLeast(0)].second
        prefs.language = Prefs.LANGUAGES[langSpin.selectedItemPosition.coerceAtLeast(0)].second
        prefs.model = Prefs.MODELS[modelSpin.selectedItemPosition.coerceAtLeast(0)].second
        prefs.sensitivity = Prefs.SENSITIVITIES[sensSpin.selectedItemPosition.coerceAtLeast(0)].second
        prefs.webSearch = searchSwitch.isChecked
        prefs.followUp = followSwitch.isChecked
    }

    private fun refreshPermissionButtons() {
        val overlayOk = Settings.canDrawOverlays(this)
        overlayBtn.text = if (overlayOk) "✓ Can open apps & alarms" else "Allow opening apps & alarms"
        overlayBtn.isEnabled = !overlayOk
        val pm = getSystemService(PowerManager::class.java)
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        batteryBtn.text = if (batteryOk) "✓ Allowed to run in background" else "Keep running in background"
        batteryBtn.isEnabled = !batteryOk
    }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(16))
        }

        root.addView(TextView(this).apply {
            this.text = "Jarvis"
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(cText)
        })
        root.addView(TextView(this).apply {
            this.text = "your voice assistant, powered by Claude"
            setTextColor(cMuted)
        })

        // Status card
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cPanel)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        statusView = TextView(this).apply {
            textSize = 18f
            setTextColor(cAccent)
        }
        partialView = TextView(this).apply {
            setTextColor(cMuted)
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(statusView)
        card.addView(partialView)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        startBtn = button("Start Jarvis", filled = true) {
            if (JarvisService.running) JarvisService.send(this, JarvisService.ACTION_STOP)
            else go(JarvisService.ACTION_START)
        }
        val talkBtn = button("🎤 Talk", filled = false) { go(JarvisService.ACTION_TALK) }
        row.addView(startBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        row.addView(talkBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)
        root.addView(card, lp(top = 16))

        // Conversation
        logScroll = ScrollView(this)
        logView = TextView(this).apply {
            setTextColor(cText)
            textSize = 15f
            setLineSpacing(0f, 1.15f)
            setPadding(dp(4), dp(12), dp(4), dp(12))
            setTextIsSelectable(true)
        }
        logScroll.addView(logView)
        root.addView(logScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Settings (collapsible)
        toggleView = TextView(this).apply {
            this.text = "⚙  Settings"
            setTextColor(cAccent)
            textSize = 16f
            setPadding(0, dp(10), 0, dp(10))
        }
        root.addView(toggleView)

        settingsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        settingsScroll = ScrollView(this).apply { addView(settingsBox) }
        toggleView.setOnClickListener {
            val show = settingsBox.visibility != View.VISIBLE
            if (!show) saveSettings()
            showSettings(show)
        }

        settingsBox.addView(label("Claude API key"))
        anthropicField = secretField("sk-ant-…")
        settingsBox.addView(anthropicField)
        settingsBox.addView(link("Get a Claude API key (console.anthropic.com)", "https://console.anthropic.com/settings/keys"))

        settingsBox.addView(label("Picovoice AccessKey (free — enables the wake word)"))
        picoField = secretField("paste AccessKey")
        settingsBox.addView(picoField)
        settingsBox.addView(link("Get a free Picovoice AccessKey (console.picovoice.ai)", "https://console.picovoice.ai/"))

        settingsBox.addView(label("Wake word"))
        wakeSpin = spinner(Prefs.WAKE_WORDS.map { it.first })
        settingsBox.addView(wakeSpin)

        settingsBox.addView(label("Wake word sensitivity"))
        sensSpin = spinner(Prefs.SENSITIVITIES.map { it.first })
        settingsBox.addView(sensSpin)

        settingsBox.addView(label("Language you speak (Jarvis replies in it)"))
        langSpin = spinner(Prefs.LANGUAGES.map { it.first })
        settingsBox.addView(langSpin)

        settingsBox.addView(label("Claude model"))
        modelSpin = spinner(Prefs.MODELS.map { it.first })
        settingsBox.addView(modelSpin)

        searchSwitch = switch("Web search for live info (news, weather, scores)")
        settingsBox.addView(searchSwitch, lp(top = 8))
        followSwitch = switch("Keep listening after answering (no wake word needed for follow-ups)")
        settingsBox.addView(followSwitch, lp(top = 4))

        overlayBtn = button("Allow opening apps & alarms", filled = false) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        settingsBox.addView(overlayBtn, lp(top = 12))
        batteryBtn = button("Keep running in background", filled = false) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        settingsBox.addView(batteryBtn, lp(top = 6))
        settingsBox.addView(button("Save & restart Jarvis", filled = true) {
            saveSettings()
            showSettings(false)
            toast("Saved")
            if (JarvisService.running) JarvisService.send(this, JarvisService.ACTION_START)
        }, lp(top = 12))
        settingsBox.addView(TextView(this).apply {
            this.text = "Keys are stored only on this phone. Claude API usage is billed to your Anthropic " +
                "account (separate from a Claude.ai subscription)."
            setTextColor(cMuted)
            textSize = 12f
            setPadding(0, dp(10), 0, dp(20))
        })

        root.addView(settingsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        showSettings(false)
        return root
    }

    /** Settings and the conversation share the lower part of the screen; show one at a time. */
    private fun showSettings(show: Boolean) {
        settingsBox.visibility = if (show) View.VISIBLE else View.GONE
        settingsScroll.visibility = if (show) View.VISIBLE else View.GONE
        logScroll.visibility = if (show) View.GONE else View.VISIBLE
        if (::toggleView.isInitialized) toggleView.text = if (show) "✕  Close settings" else "⚙  Settings"
    }

    // ---------------- view helpers ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun rounded(color: Int, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(color)
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun button(label: String, filled: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(if (filled) Color.parseColor("#0B1220") else cAccent)
        background = if (filled) rounded(cAccent) else rounded(Color.TRANSPARENT, cAccent)
        setOnClickListener { onClick() }
    }

    private fun label(s: String) = TextView(this).apply {
        text = s
        setTextColor(cMuted)
        setPadding(0, dp(12), 0, dp(2))
    }

    private fun link(s: String, url: String) = TextView(this).apply {
        text = s
        setTextColor(cAccent)
        textSize = 13f
        setPadding(0, dp(4), 0, 0)
        setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun secretField(hintText: String) = EditText(this).apply {
        hint = hintText
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        setTextColor(cText)
        setHintTextColor(cMuted)
    }

    private fun spinner(items: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {}
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun switch(s: String) = Switch(this).apply {
        text = s
        setTextColor(cText)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
