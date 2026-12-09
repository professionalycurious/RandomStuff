package com.claudejarvis.app

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/** Tiny in-process event bus so the screen can show what the service is doing. */
object JarvisBus {
    interface Listener {
        fun onStatus(status: String)
        fun onLog(who: String, text: String)
        fun onPartial(text: String) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()

    /** Only touched on the main thread. */
    val history = ArrayList<Pair<String, String>>()
    var status: String = "Off"
        private set

    fun add(l: Listener) = listeners.add(l)
    fun remove(l: Listener) = listeners.remove(l)

    fun status(s: String) {
        main.post {
            status = s
            listeners.forEach { it.onStatus(s) }
        }
    }

    fun partial(s: String) {
        main.post { listeners.forEach { it.onPartial(s) } }
    }

    fun log(who: String, text: String) {
        main.post {
            history.add(who to text)
            while (history.size > 80) history.removeAt(0)
            listeners.forEach { it.onLog(who, text) }
        }
    }
}
