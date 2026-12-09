package com.claudejarvis.app

import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineException
import ai.picovoice.porcupine.PorcupineManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The always-on part of Jarvis:
 *   wake word (Porcupine) → speech recognition → Claude → text-to-speech → (follow-up listen) → wake word
 */
class JarvisService : Service(), TextToSpeech.OnInitListener {

    enum class State { IDLE, WAKE, LISTENING, THINKING, SPEAKING }

    companion object {
        const val ACTION_START = "com.claudejarvis.START"
        const val ACTION_STOP = "com.claudejarvis.STOP"
        const val ACTION_TALK = "com.claudejarvis.TALK"
        const val ACTION_HUSH = "com.claudejarvis.HUSH"
        private const val CHANNEL = "jarvis"
        private const val NOTIF_ID = 7

        @Volatile var running = false
            private set

        /** START and TALK may bring the service up; STOP and HUSH only talk to a running one. */
        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, JarvisService::class.java).setAction(action)
            if (action == ACTION_START || action == ACTION_TALK) ctx.startForegroundService(i)
            else if (running) ctx.startService(i)
        }

        private val DISMISS = setOf(
            "stop", "cancel", "never mind", "nevermind", "that's all", "that is all", "nothing",
            "bye", "goodbye", "go to sleep", "sleep", "bas", "ruko", "band karo", "बस", "रुको", "कुछ नहीं"
        )
        private val RESET = setOf("new conversation", "forget everything", "start over", "reset", "clear memory")
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    private lateinit var claude: ClaudeClient

    private var porcupine: PorcupineManager? = null
    private var porcupineConfig = ""
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null

    private var state = State.IDLE
    private var generation = 0          // bumps on every new listen/stop so stale callbacks are ignored
    private var busyRetries = 0
    private var lastUtteranceId = ""
    private var followUpAfterSpeech = false

    // ---------------- lifecycle ----------------

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        claude = ClaudeClient(prefs, DeviceTools(applicationContext))
        tts = TextToSpeech(this, this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Jarvis listening", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                stopSelf()
            }
            ACTION_HUSH -> {
                tts?.stop()
                goToWake()
            }
            ACTION_TALK -> {
                if (!goForeground()) return START_NOT_STICKY
                startListening(followUp = false)
            }
            else -> { // ACTION_START, also picks up new settings
                if (!goForeground()) return START_NOT_STICKY
                releasePorcupine()
                goToWake()
            }
        }
        // Not sticky: Android 14 won't let a mic service restart itself from the background anyway.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        shutdown()
        tts?.shutdown()
        tts = null
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (!ttsReady) JarvisBus.log("error", "Text-to-speech engine failed to start.")
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = speechFinished(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = speechFinished(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = speechFinished(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) {}
        })
    }

    private fun goForeground(): Boolean {
        if (running) return true
        return try {
            val n = buildNotification("Starting…")
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, n)
            }
            running = true
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:listen").apply {
                setReferenceCounted(false)
                acquire()
            }
            true
        } catch (e: Exception) {
            JarvisBus.log("error", "Android didn't allow Jarvis to start listening: ${e.message}. Open the app and tap Start.")
            JarvisBus.status("Off")
            stopSelf()
            false
        }
    }

    private fun shutdown() {
        generation++
        state = State.IDLE
        main.removeCallbacksAndMessages(null)
        destroyRecognizer()
        releasePorcupine()
        tts?.stop()
        abandonFocus()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (running) stopForeground(STOP_FOREGROUND_REMOVE)
        running = false
        JarvisBus.status("Off")
    }

    // ---------------- wake word ----------------

    private fun goToWake() {
        generation++
        destroyRecognizer()
        abandonFocus()
        val key = prefs.picovoiceKey
        if (key.isBlank()) {
            state = State.IDLE
            setStatus("Ready — tap Talk (add a Picovoice key for hands-free)")
            return
        }
        try {
            val config = "$key|${prefs.wakeWord}|${prefs.sensitivity}"
            if (porcupine == null || config != porcupineConfig) {
                releasePorcupine()
                val keyword = try {
                    Porcupine.BuiltInKeyword.valueOf(prefs.wakeWord)
                } catch (e: IllegalArgumentException) {
                    Porcupine.BuiltInKeyword.JARVIS
                }
                porcupine = PorcupineManager.Builder()
                    .setAccessKey(key)
                    .setKeyword(keyword)
                    .setSensitivity(prefs.sensitivity)
                    .setErrorCallback { e -> main.post { onPorcupineError(e) } }
                    .build(applicationContext) { _ -> main.post { onWakeWord() } }
                porcupineConfig = config
            }
            porcupine?.start()
            state = State.WAKE
            val word = Prefs.WAKE_WORDS.firstOrNull { it.second == prefs.wakeWord }?.first ?: "Jarvis"
            setStatus("Say \"$word\"")
        } catch (e: PorcupineException) {
            onPorcupineError(e)
        }
    }

    private fun onPorcupineError(e: PorcupineException) {
        releasePorcupine()
        state = State.IDLE
        val msg = e.message ?: e.javaClass.simpleName
        JarvisBus.log("error", "Wake word error: $msg. Check your Picovoice AccessKey and internet connection.")
        setStatus("Wake word off — tap Talk")
    }

    private fun onWakeWord() {
        if (state != State.WAKE) return
        stopPorcupine()
        startListening(followUp = false)
    }

    private fun stopPorcupine() {
        try { porcupine?.stop() } catch (_: Exception) {}
    }

    private fun releasePorcupine() {
        stopPorcupine()
        try { porcupine?.delete() } catch (_: Exception) {}
        porcupine = null
        porcupineConfig = ""
    }

    // ---------------- listening ----------------

    private fun startListening(followUp: Boolean) {
        stopPorcupine()
        tts?.stop()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            JarvisBus.log("error", "No speech recognition on this phone. Install or enable the Google app.")
            goToWake()
            return
        }
        val gen = ++generation
        state = State.LISTENING
        requestFocus()
        if (!followUp) beep(ToneGenerator.TONE_PROP_BEEP)
        setStatus(if (followUp) "Listening… (follow-up)" else "Listening…")

        // Give the mic a moment to be released by the wake-word engine / beep.
        main.postDelayed({
            if (gen != generation) return@postDelayed
            destroyRecognizer()
            val r = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = r
            r.setRecognitionListener(listener(gen, followUp))
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.language)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, prefs.language)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            r.startListening(i)
        }, 300)
    }

    private fun listener(gen: Int, followUp: Boolean) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            if (gen != generation) return
            val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) JarvisBus.partial(t)
        }

        override fun onResults(results: Bundle?) {
            if (gen != generation) return
            busyRetries = 0
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (t.isNullOrBlank()) nothingHeard(followUp) else handleUtterance(t.trim())
        }

        override fun onError(error: Int) {
            if (gen != generation) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> nothingHeard(followUp)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    if (busyRetries++ < 3) {
                        main.postDelayed({ if (gen == generation) startListening(followUp) }, 600)
                    } else {
                        busyRetries = 0
                        JarvisBus.log("error", "Speech recognizer is busy.")
                        goToWake()
                    }
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    JarvisBus.log("error", "Microphone permission is missing. Open Jarvis and allow it.")
                    goToWake()
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                    JarvisBus.log("error", "Speech recognition needs internet (or an offline language pack).")
                    goToWake()
                }
                else -> {
                    JarvisBus.log("error", "Speech recognition error $error.")
                    goToWake()
                }
            }
        }
    }

    private fun nothingHeard(followUp: Boolean) {
        if (!followUp) beep(ToneGenerator.TONE_PROP_NACK)
        goToWake()
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {}
        recognizer = null
    }

    // ---------------- thinking ----------------

    private fun handleUtterance(text: String) {
        JarvisBus.log("you", text)
        destroyRecognizer()
        val norm = text.lowercase(Locale.ROOT).trim().trimEnd('.', '!', '?', '।')
            .removePrefix("jarvis").trim().trimStart(',').trim()
        if (norm in DISMISS) {
            beep(ToneGenerator.TONE_PROP_ACK)
            goToWake()
            return
        }
        if (norm in RESET) {
            claude.clear()
            speak("Okay, fresh start.", followUp = true)
            return
        }

        state = State.THINKING
        setStatus("Thinking…")
        val gen = generation
        worker.execute {
            val reply = try {
                claude.ask(text)
            } catch (e: ClaudeException) {
                e.message ?: "Something went wrong."
            } catch (e: Exception) {
                "Sorry, something went wrong: ${e.message}"
            }
            main.post {
                if (gen == generation && state == State.THINKING) speak(reply, prefs.followUp)
            }
        }
    }

    // ---------------- speaking ----------------

    private fun speak(text: String, followUp: Boolean) {
        JarvisBus.log("jarvis", text)
        state = State.SPEAKING
        setStatus("Speaking…  (say nothing to end)")
        followUpAfterSpeech = followUp
        val engine = tts
        if (!ttsReady || engine == null || text.isBlank()) {
            afterSpeech()
            return
        }
        requestFocus()
        val locale = Locale.forLanguageTag(prefs.language)
        val res = engine.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            JarvisBus.log("error", "No voice installed for ${locale.displayName}. Install it in Settings → Text-to-speech.")
        }
        engine.setSpeechRate(prefs.speechRate)

        val chunks = chunk(text, (TextToSpeech.getMaxSpeechInputLength() - 100).coerceAtLeast(500))
        val base = "u${generation}_"
        chunks.forEachIndexed { idx, c ->
            val id = base + idx
            engine.speak(c, if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
        }
        lastUtteranceId = base + (chunks.size - 1)
    }

    private fun speechFinished(id: String?) {
        main.post {
            if (state == State.SPEAKING && id == lastUtteranceId) afterSpeech()
        }
    }

    private fun afterSpeech() {
        if (followUpAfterSpeech) startListening(followUp = true) else goToWake()
    }

    private fun chunk(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (sentence in text.split(Regex("(?<=[.!?।])\\s+"))) {
            if (sb.length + sentence.length + 1 > max && sb.isNotEmpty()) {
                out.add(sb.toString()); sb.setLength(0)
            }
            if (sentence.length > max) {
                sentence.chunked(max).forEach { out.add(it) }
            } else {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(sentence)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    // ---------------- audio helpers ----------------

    private fun beep(tone: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tg.startTone(tone, 150)
            main.postDelayed({ tg.release() }, 400)
        } catch (_: Exception) {}
    }

    /** Duck music/videos while Jarvis listens or talks. */
    private fun requestFocus() {
        if (focusRequest != null) return
        val am = getSystemService(AudioManager::class.java)
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            ).build()
        am.requestAudioFocus(req)
        focusRequest = req
    }

    private fun abandonFocus() {
        val req = focusRequest ?: return
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(req)
        focusRequest = null
    }

    // ---------------- notification ----------------

    private fun setStatus(s: String) {
        JarvisBus.status(s)
        if (running) getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(s))
    }

    private fun buildNotification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        fun svc(action: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, JarvisService::class.java).setAction(action), flags
        )
        val icon = Icon.createWithResource(this, R.drawable.ic_notif)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(icon, "Talk", svc(ACTION_TALK, 1)).build())
            .addAction(Notification.Action.Builder(icon, "Quiet", svc(ACTION_HUSH, 2)).build())
            .addAction(Notification.Action.Builder(icon, "Turn off", svc(ACTION_STOP, 3)).build())
            .build()
    }
}
