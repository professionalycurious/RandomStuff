# Jarvis — a hands-free Android voice assistant powered by Claude

Say **"Jarvis"**, ask anything, and hear Claude answer. It can also open apps and links,
set alarms and timers, toggle the flashlight, and search the web for live info.

## How it works

```
"Jarvis" (Porcupine wake word, on-device)
   → Android speech recognition (your chosen language)
   → Claude API (with phone tools + web search)
   → Android text-to-speech
   → listens for a follow-up, then back to waiting for "Jarvis"
```

## Setup

1. Install `Jarvis-Claude.apk` (allow "Install unknown apps" for your browser/files app).
2. Open Jarvis → Settings:
   - **Claude API key**: create one at https://console.anthropic.com/settings/keys and add credits.
     API usage is billed separately from a Claude.ai subscription.
   - **Picovoice AccessKey** (free): sign up at https://console.picovoice.ai/ and copy the AccessKey.
     Without it, Jarvis still works through the **Talk** button.
   - Pick your **language**, wake word, and model (Haiku is fastest).
3. Tap **Allow opening apps & alarms** (Display over other apps) and **Keep running in background**.
4. Tap **Start Jarvis**, allow the microphone and notifications, then say "Jarvis".

## Tips

- Say "stop", "bye" or "bas" to end a conversation; "new conversation" to reset memory.
- The notification has **Talk**, **Quiet** and **Turn off** buttons.
- On Xiaomi/Oppo/Vivo/Realme/Samsung, also set Jarvis to "No restrictions"/"Unrestricted" battery
  and enable Autostart, or the phone may kill it when the screen is off.
- If replies sound wrong in your language, install that voice in Settings → Text-to-speech.

## Build it yourself

Push this folder to GitHub — the included workflow builds the APK (Actions → latest run → Artifacts).
Or open it in Android Studio and press Run.
