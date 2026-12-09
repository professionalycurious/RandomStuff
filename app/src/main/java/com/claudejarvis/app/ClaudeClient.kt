package com.claudejarvis.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class ClaudeException(message: String) : Exception(message)

/**
 * Talks to the Anthropic Messages API. Keeps a short rolling conversation so
 * follow-up questions ("and tomorrow?") make sense. Call [ask] off the main thread.
 */
class ClaudeClient(private val prefs: Prefs, private val tools: DeviceTools) {

    private val history = ArrayList<JSONObject>()
    private var lastTurnAt = 0L

    @Synchronized
    fun clear() = history.clear()

    @Synchronized
    fun ask(userText: String): String {
        val key = prefs.anthropicKey
        if (key.isBlank()) throw ClaudeException("Please add your Claude API key in the Jarvis app first.")

        // Forget the conversation after 5 quiet minutes.
        if (System.currentTimeMillis() - lastTurnAt > 5 * 60_000) history.clear()

        val messages = JSONArray()
        history.forEach { messages.put(it) }
        messages.put(JSONObject().put("role", "user").put("content", userText))

        val spokenParts = ArrayList<String>()
        var finalText = ""
        for (round in 0 until 8) {
            val resp = post(key, body(messages))
            val content = resp.getJSONArray("content")
            val text = textOf(content)
            when (resp.optString("stop_reason")) {
                "tool_use" -> {
                    if (text.isNotBlank()) spokenParts.add(text)
                    messages.put(JSONObject().put("role", "assistant").put("content", content))
                    val results = JSONArray()
                    for (i in 0 until content.length()) {
                        val block = content.getJSONObject(i)
                        if (block.optString("type") != "tool_use") continue
                        val name = block.getString("name")
                        val out = tools.run(name, block.optJSONObject("input") ?: JSONObject())
                        JarvisBus.log("tool", "$name → $out")
                        results.put(JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", block.getString("id"))
                            .put("content", out))
                    }
                    messages.put(JSONObject().put("role", "user").put("content", results))
                }
                "pause_turn" -> {
                    // A long server-side web search paused; send it back to continue.
                    if (text.isNotBlank()) spokenParts.add(text)
                    messages.put(JSONObject().put("role", "assistant").put("content", content))
                }
                else -> {
                    finalText = text
                    break
                }
            }
        }
        if (finalText.isBlank()) finalText = spokenParts.lastOrNull() ?: "Done."
        val reply = cleanForSpeech(finalText)

        history.add(JSONObject().put("role", "user").put("content", userText))
        history.add(JSONObject().put("role", "assistant").put("content", reply))
        while (history.size > 20) { history.removeAt(0); history.removeAt(0) }
        lastTurnAt = System.currentTimeMillis()
        return reply
    }

    private fun body(messages: JSONArray): JSONObject {
        val toolList = tools.definitions()
        if (prefs.webSearch) {
            toolList.put(JSONObject()
                .put("type", "web_search_20250305")
                .put("name", "web_search")
                .put("max_uses", 3)
                .put("user_location", JSONObject()
                    .put("type", "approximate")
                    .put("timezone", TimeZone.getDefault().id)))
        }
        return JSONObject()
            .put("model", prefs.model)
            .put("max_tokens", 1024)
            .put("system", systemPrompt())
            .put("tools", toolList)
            .put("messages", messages)
    }

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        val tz = TimeZone.getDefault().id
        val langTag = prefs.language
        val langName = Prefs.languageLabel(langTag)
        val hinglish = if (langTag == "en-IN")
            " The user may mix Hindi and English (Hinglish); if they do, reply in the same natural mix written in Latin script."
        else ""
        return """
            You are Jarvis, a voice assistant living on the user's Android phone, powered by Claude.
            Everything you write is read aloud by text-to-speech, so:
            - Speak naturally and briefly: usually one to three short sentences. Go longer only if asked.
            - No markdown, bullet symbols, emojis, tables, or URLs. Write numbers and units the way they are spoken.
            - Reply in $langName (language tag $langTag) using its native script, unless the user asks for another language.$hinglish
            - Your speech recognition can mishear words; if a request is unclear, make the most sensible guess or ask one short question.
            You can act on the phone with your tools (open apps and links, alarms, timers, flashlight, battery).
            When the user asks you to do something, just do it with a tool, then confirm in a few words.
            Don't announce that you are about to use a tool or search; just answer.
            Use web search for anything current: news, weather, scores, prices, and facts that may have changed.
            Current date and time: $now ($tz).
        """.trimIndent()
    }

    private fun post(key: String, body: JSONObject): JSONObject {
        val conn = (URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw ClaudeException(friendlyError(code, raw))
            return JSONObject(raw)
        } catch (e: UnknownHostException) {
            throw ClaudeException("I can't reach the internet right now.")
        } catch (e: SocketTimeoutException) {
            throw ClaudeException("Claude took too long to answer. Please try again.")
        } catch (e: IOException) {
            throw ClaudeException("Network problem: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    private fun friendlyError(code: Int, raw: String): String {
        val msg = try {
            JSONObject(raw).optJSONObject("error")?.optString("message") ?: raw
        } catch (e: Exception) { raw }
        return when {
            code == 401 -> "Your Claude API key isn't valid. Please check it in the Jarvis app."
            msg.contains("credit balance", ignoreCase = true) ->
                "Your Anthropic account is out of API credits."
            code == 404 || msg.contains("model", ignoreCase = true) && code == 400 ->
                "That Claude model isn't available on your account. Try another model in settings. ($msg)"
            code == 429 -> "I'm being rate limited. Try again in a moment."
            code == 529 || code >= 500 -> "Claude is busy right now. Try again shortly."
            else -> "Claude error $code: $msg"
        }
    }

    private fun textOf(content: JSONArray): String {
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val b = content.getJSONObject(i)
            if (b.optString("type") == "text") sb.append(b.optString("text"))
        }
        return sb.toString().trim()
    }

    companion object {
        /** Strip anything that sounds bad when read aloud. */
        fun cleanForSpeech(s: String): String = s
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
            .replace(Regex("(?m)^\\s*[-*•]\\s+"), "")
            .replace(Regex("(?m)^\\s*#+\\s*"), "")
            .replace(Regex("[*_`#>|]"), "")
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{2,}"), "\n")
            .trim()
    }
}
