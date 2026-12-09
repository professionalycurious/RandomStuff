package com.claudejarvis.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Phone actions Claude can call (Anthropic "tool use").
 * Each returns a short plain-text result that goes back to Claude.
 */
class DeviceTools(private val ctx: Context) {

    fun definitions(): JSONArray = JSONArray()
        .put(tool(
            "open_app",
            "Open an installed app on the phone by its name, e.g. 'WhatsApp', 'YouTube', 'Camera', 'Settings'.",
            JSONObject().put("app_name", str("The app's name as the user said it")),
            listOf("app_name")
        ))
        .put(tool(
            "open_url",
            "Open a link or deep link on the phone. Use for: web pages; YouTube searches " +
                "(https://www.youtube.com/results?search_query=...); Google Maps directions " +
                "(https://www.google.com/maps/dir/?api=1&destination=...); Google searches; " +
                "dialing a number (tel:+91...); WhatsApp message to a number " +
                "(https://wa.me/<number>?text=...); email (mailto:...). URL-encode query text.",
            JSONObject().put("url", str("The full URL or URI to open")),
            listOf("url")
        ))
        .put(tool(
            "set_alarm",
            "Set an alarm in the phone's clock app.",
            JSONObject()
                .put("hour", JSONObject().put("type", "integer").put("description", "Hour, 0-23"))
                .put("minute", JSONObject().put("type", "integer").put("description", "Minute, 0-59"))
                .put("label", str("Optional alarm label")),
            listOf("hour", "minute")
        ))
        .put(tool(
            "set_timer",
            "Start a countdown timer in the phone's clock app.",
            JSONObject()
                .put("seconds", JSONObject().put("type", "integer").put("description", "Timer length in seconds"))
                .put("label", str("Optional timer label")),
            listOf("seconds")
        ))
        .put(tool(
            "flashlight",
            "Turn the phone's flashlight (torch) on or off.",
            JSONObject().put("on", JSONObject().put("type", "boolean")),
            listOf("on")
        ))
        .put(tool(
            "phone_status",
            "Get the phone's battery level and whether it is charging.",
            JSONObject(),
            emptyList()
        ))

    fun run(name: String, input: JSONObject): String = try {
        when (name) {
            "open_app" -> openApp(input.optString("app_name"))
            "open_url" -> openUrl(input.optString("url"))
            "set_alarm" -> setAlarm(input.optInt("hour", -1), input.optInt("minute", 0), input.optString("label", ""))
            "set_timer" -> setTimer(input.optInt("seconds", 0), input.optString("label", ""))
            "flashlight" -> flashlight(input.optBoolean("on", true))
            "phone_status" -> phoneStatus()
            else -> "Unknown tool: $name"
        }
    } catch (e: Exception) {
        "Failed: ${e.javaClass.simpleName}: ${e.message}"
    }

    // ---- actions ----

    private fun canLaunch(): Boolean = Settings.canDrawOverlays(ctx)

    private val needOverlay =
        "Not done: Android blocks opening screens from the background until the user turns on " +
            "'Display over other apps' for Jarvis (button in the Jarvis app)."

    private fun launch(intent: Intent): String? {
        if (!canLaunch()) return needOverlay
        return try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        } catch (e: ActivityNotFoundException) {
            "No app on this phone can handle that."
        } catch (e: SecurityException) {
            "Android refused: ${e.message}"
        }
    }

    private fun openApp(nameRaw: String): String {
        val name = nameRaw.trim().lowercase(Locale.ROOT)
        if (name.isEmpty()) return "No app name given."
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, PackageManager.MATCH_ALL).map {
            it.loadLabel(pm).toString() to it.activityInfo.packageName
        }
        val match = apps.firstOrNull { it.first.lowercase(Locale.ROOT) == name }
            ?: apps.firstOrNull { it.first.lowercase(Locale.ROOT).startsWith(name) }
            ?: apps.firstOrNull { it.first.lowercase(Locale.ROOT).contains(name) }
            ?: apps.firstOrNull { name.contains(it.first.lowercase(Locale.ROOT)) && it.first.length > 2 }
            ?: return "No installed app named '$nameRaw'. Some installed apps: " +
                apps.map { it.first }.distinct().sorted().take(40).joinToString(", ")
        val intent = pm.getLaunchIntentForPackage(match.second) ?: return "Can't open ${match.first}."
        return launch(intent) ?: "Opened ${match.first}."
    }

    private fun openUrl(url: String): String {
        if (url.isBlank()) return "No URL given."
        val uri = Uri.parse(url.trim())
        val intent = if (uri.scheme == "tel") Intent(Intent.ACTION_DIAL, uri) else Intent(Intent.ACTION_VIEW, uri)
        return launch(intent) ?: "Opened $url"
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): String {
        if (hour !in 0..23 || minute !in 0..59) return "Invalid time."
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return launch(i) ?: "Alarm set for %02d:%02d.".format(hour, minute)
    }

    private fun setTimer(seconds: Int, label: String): String {
        if (seconds <= 0) return "Invalid length."
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return launch(i) ?: "Timer started for $seconds seconds."
    }

    private fun flashlight(on: Boolean): String {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            val c = cm.getCameraCharacteristics(it)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "This phone has no flashlight."
        cm.setTorchMode(id, on)
        return if (on) "Flashlight on." else "Flashlight off."
    }

    private fun phoneStatus(): String {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val sticky = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return "Battery $level%, ${if (plugged) "charging" else "not charging"}."
    }

    // ---- schema helpers ----

    private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)

    private fun tool(name: String, desc: String, props: JSONObject, required: List<String>) =
        JSONObject()
            .put("name", name)
            .put("description", desc)
            .put("input_schema", JSONObject()
                .put("type", "object")
                .put("properties", props)
                .put("required", JSONArray(required)))
}
