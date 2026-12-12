# Audio Event Engine Architecture & JSON Protocol

> ⚠️ **Message format replaced by [PROTOCOL.md](PROTOCOL.md) — do not build against the JSON examples in this file.** The firmware sends `"k":"E"` / `"k":"T"` lines, not `"type":"EVENT"` / `"type":"TELEMETRY"`. The audio design here (ducking, priorities, debounce, chime-first) still applies.

This document specifies the end-to-end design for the **ESP32 $\rightarrow$ Android Head Unit Audio Event Engine**. It details how real-time sensor events detected by the ESP32 trigger natural voice instructions, spatial warnings, and synthesized chimes through the car's 4 speakers with automatic music ducking.

---

## 1. System Flow & Sequence Diagram

```mermaid
sequenceDiagram
    autonumber
    participant SENS as Car Sensors & OBD2
    participant ESP as ESP32 (FreeRTOS Core 1)
    participant USB as USB Serial (115200 baud)
    participant AND_SRV as Android Background Service
    participant MIXER as Android Audio Focus Manager
    participant SPK as Car 4-Channel Speakers

    Note over SPK: Spotify / Wireless Android Auto playing at 100% volume
    SENS->>ESP: Raw Telemetry (RPM: 1350, Load: 72%, Gear: 3, Incline: +4.2°)
    ESP->>ESP: State Machine Trigger: EVENT_LUGGING_DOWNSHIFT
    ESP->>USB: Send JSON: {"type":"EVENT","event":"LUG_DOWNSHIFT","prio":2,"gear":3,"rec_gear":2}
    USB->>AND_SRV: Serial line received in <2ms
    AND_SRV->>AND_SRV: Check Debounce Queue (Last alert > 30s ago -> ACCEPT)
    AND_SRV->>MIXER: Request AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    MIXER->>SPK: Smoothly duck music volume to 30%
    AND_SRV->>SPK: Play SoundPool Chime ("double_marimba.wav")
    AND_SRV->>SPK: Play TTS Voice: "Downshift to second"
    AND_SRV->>MIXER: Abandon Audio Focus
    MIXER->>SPK: Smoothly restore music volume to 100%
```

---

## 2. End-to-End Latency Budget

| Pipeline Step | Processing Details | Latency |
| :--- | :--- | :---: |
| **1. Sensor Evaluation (ESP32)** | FreeRTOS 50Hz sensor polling loop, hysteresis check | **5 – 10 ms** |
| **2. Serial Transmission** | USB CDC serial transmission at 115200 baud (~80 bytes) | **1 – 2 ms** |
| **3. Dispatch & Priority Check** | Android service JSON deserialization & rate-limit validation | **< 1 ms** |
| **4. Audio Focus Ducking** | Native Android `AudioManager` volume ramp-down | **10 – 15 ms** |
| **5. Audio Output** | `SoundPool` instant chime playback / Offline Google TTS stream | **< 15 ms** (Chime)<br>**~ 70 ms** (Voice) |
| **Total Latency** | **From real-world trigger to car speakers** | **~ 30 ms** (Chime)<br>**~ 95 ms** (Voice) |

---

## 3. Communication Protocol (ESP32 $\rightarrow$ Android)

Messages are sent over USB Serial as newline-terminated (`\n`) JSON strings. The protocol uses two message types:

1. **`TELEMETRY` (Sent periodically at 10Hz):** Continuous car state for updating gauges, dials, and the floating overlay pill.
2. **`EVENT` (Sent immediately upon trigger):** Instant event notification requiring acoustic or visual intervention.

### A. Continuous Telemetry Frame (`10 Hz`)
```json
{
  "type": "TELEMETRY",
  "ts": 124580,
  "rpm": 2420,
  "speed_kmh": 41,
  "gear": 3,
  "rec_gear": 4,
  "coolant_c": 88,
  "load_pct": 36.2,
  "throttle_pct": 21.5,
  "batt_v": 14.1,
  "pitch_deg": 1.2,
  "roll_deg": -0.3,
  "g_lat": 0.04,
  "g_lon": 0.08,
  "clutch_pct": 0,
  "co2_ppm": 780,
  "amb_c": 32.5,
  "ac_vent_c": 7.4
}
```

### B. Instant Event Trigger Frame
```json
{
  "type": "EVENT",
  "event": "LUG_DOWNSHIFT",
  "prio": 2,
  "gear": 3,
  "rec_gear": 2,
  "rpm": 1320,
  "msg": "Downshift to 2nd"
}
```

### C. Event Schema Fields

| Field | Type | Description |
| :--- | :---: | :--- |
| `type` | String | Fixed: `"EVENT"` or `"TELEMETRY"` |
| `event` | String | Unique event identifier string (e.g. `"HANDBRAKE_DRIVING"`) |
| `prio` | Integer | Priority level: `1` (Critical Safety), `2` (Driving Dynamics), `3` (Advisory) |
| `pan` | Float | Optional stereo panning: `-1.0` (Full Left), `0.0` (Center), `+1.0` (Full Right) |
| `chime` | String | Name of pre-cached sound effect (e.g. `"radar_beep"`, `"harp_up"`, `"alert_urgent"`) |
| `voice` | String | Text-to-speech phrase to synthesize offline |

---

## 4. Master Event Catalog & Audio Actions

Events are categorized into 3 strict priority tiers to prevent notification overload and ensure safety-critical alerts take immediate precedence.

| Priority | Event ID | Sensor Trigger Condition | Speaker Output (Chime + Speech) | Panning | Debounce Timeout |
| :---: | :--- | :--- | :--- | :---: | :---: |
| **P1 (Critical)** | `HANDBRAKE_DRIVING` | `Speed > 3 km/h` AND Handbrake Hall Sensor active for $>1\text{s}$ | **Urgent High-Pitch Chime** + *"Handbrake is engaged!"* | Center | **5 seconds** |
| **P1 (Critical)** | `COOLANT_OVERHEAT` | `Coolant Temp > 103°C` | **Continuous Warning Beep** + *"Warning: Coolant temperature 104 degrees"* | Center | **60 seconds** |
| **P1 (Critical)** | `FORWARD_COLLISION` | LiDAR Time-to-Collision ($TTC$) $< 1.8\text{s}$ and no braking | **Staccato Double-Beep** + *"Brake! Check distance"* | Center | **3 seconds** |
| **P1 (Critical)** | `BLINDSPOT_LEFT` | 24GHz Radar Left: closing vehicle $< 2.2\text{m}$ at speed | **Subtle Sonar Pulse** (No speech) | **-1.0 (Left)** | **2 seconds** |
| **P1 (Critical)** | `BLINDSPOT_RIGHT` | 24GHz Radar Right: closing vehicle $< 2.2\text{m}$ at speed | **Subtle Sonar Pulse** (No speech) | **+1.0 (Right)** | **2 seconds** |
| **P2 (Driving)** | `LUG_DOWNSHIFT` | `Gear >= 3` AND `RPM < 1400` AND (`Load > 65%` OR `Incline > +3°`) for $1.5\text{s}$ | **Double Marimba Tone** + *"Downshift to 2nd"* | Center | **30 seconds** |
| **P2 (Driving)** | `ECO_UPSHIFT` | `RPM > 2350` AND `Load < 40%` AND `Incline < +2°` for $2.5\text{s}$ | **Soft Ascending Harp Chime** (No speech) | Center | **20 seconds** |
| **P2 (Driving)** | `COLD_ENGINE_REV` | `Coolant < 50°C` AND `RPM > 2600` | **Gentle Chime** + *"Engine cold, keep under 2500 RPM"* | Center | **60 seconds** |
| **P2 (Driving)** | `CLUTCH_RIDING` | `Speed > 20 km/h` AND Clutch pressed $5\text{--}15\%$ for $>5\text{s}$ | **Warning Beep** + *"Release clutch pedal"* | Center | **45 seconds** |
| **P2 (Driving)** | `CURB_SCRAPER` | Under-bumper ToF detects $>7\text{cm}$ step drop at $<15\text{ km/h}$ | **Rapid Proximity Chirp** (No speech) | Center | **5 seconds** |
| **P3 (Advisory)**| `CO2_CRITICAL` | `SCD40 CO2 > 1600 ppm` for $>2\text{ minutes}$ | **Soft Bell** + *"Cabin CO2 high. Open fresh air vent"* | Center | **10 minutes** |
| **P3 (Advisory)**| `BATTERY_WEAK` | `INA226` cranking voltage dipped $<9.6\text{V}$ during starter crank | *"Battery health degraded. Have starter battery tested"* | Center | **Once per drive** |
| **P3 (Advisory)**| `TEMP_OPTIMAL` | `Coolant` reaches $80^\circ\text{C}$ for first time | **Short Ding** + *"Engine at optimal operating temperature"* | Center | **Once per drive** |
| **P3 (Advisory)**| `TRIP_FINISHED` | `Speed == 0` AND Handbrake engaged for $5\text{s}$ at idle | **Completion Chime** + *"Trip complete: 16 km, 17.8 km/L, 92% smooth shifts"* | Center | **Once per drive** |

---

## 5. Anti-Fatigue & Priority Queuing Engine

A noisy car assistant causes driver frustration. The Android service enforces four rules to maintain an OEM-level luxury feel:

```text
Incoming Event
      │
      ▼
Is Priority P1? ────► YES ───► Force Interrupt, Duck Music, Play Immediately!
      │
     NO (P2 or P3)
      │
      ▼
Has this Event triggered within its Debounce Window?
      │
     YES ───────────► Silently Suppress (Drop Event)
      │
     NO
      │
      ▼
Is Speech already playing?
      │
     YES ───────────► Queue in Priority Ring Buffer (Max depth = 2)
      │
     NO
      │
      ▼
Request Audio Focus Ducking -> Play Chime via SoundPool -> Play Speech via TTS -> Restore Music
```

1. **Suppression Windows (Debounce):** Prevents downshift or eco-shift nagging when hovering near threshold boundaries in stop-and-go traffic.
2. **Audio Panning:** Left and right blind-spot alerts are rendered in stereo using `SoundPool.setVolume(leftVolume, rightVolume)` so the driver instinctively glances in the direction of the sound.
3. **Chime-First Ergonomics:** Routine actions (like eco-upshifting) use pure musical chimes without speech. Spoken prompts are reserved exclusively for corrections and safety alerts.

---

## 6. Implementation Code Blueprints

### A. ESP32 Event Dispatcher (`firmware/src/event_engine.cpp`)
```cpp
#include <Arduino.h>
#include <ArduinoJson.h>

void dispatchEvent(const char* eventId, int priority, const char* msg, float pan = 0.0f, const char* chime = "") {
    StaticJsonDocument<256> doc;
    doc["type"] = "EVENT";
    doc["event"] = eventId;
    doc["prio"] = priority;
    if (strlen(msg) > 0) doc["msg"] = msg;
    if (pan != 0.0f) doc["pan"] = pan;
    if (strlen(chime) > 0) doc["chime"] = chime;

    serializeJson(doc, Serial);
    Serial.println(); // Newline delimiter
}

// Example: Incline-Aware Gear Check
void evaluateGearShift(int currentGear, float rpm, float engineLoad, float roadPitch) {
    static unsigned long lastLugCheck = 0;
    
    // Lugging Detection (High load, low RPM, gear >= 3)
    if (currentGear >= 3 && rpm < 1400 && (engineLoad > 65.0f || roadPitch > 3.5f)) {
        if (millis() - lastLugCheck > 1200) { // Must persist for 1.2s
            dispatchEvent("LUG_DOWNSHIFT", 2, "Downshift to 2nd", 0.0f, "double_marimba");
            lastLugCheck = millis() + 30000; // 30s local cooldown
        }
    } else {
        lastLugCheck = millis();
    }
}
```

---

### B. Android Audio Coach Service (`android/src/AudioCoachService.kt`)
```kotlin
package com.honda.amaze.copilot

import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.SoundPool
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.util.Locale

class AudioCoachService : Service(), TextToSpeech.OnInitListener {

    private lateinit var audioManager: AudioManager
    private lateinit var tts: TextToSpeech
    private lateinit var soundPool: SoundPool
    private val chimeMap = HashMap<String, Int>()
    private val lastTriggerTimes = HashMap<String, Long>()

    private val audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .build()

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        tts = TextToSpeech(this, this)
        
        soundPool = SoundPool.Builder().setMaxStreams(3).build()
        // Pre-cache low-latency chimes
        chimeMap["double_marimba"] = soundPool.load(this, R.raw.double_marimba, 1)
        chimeMap["harp_up"] = soundPool.load(this, R.raw.harp_up, 1)
        chimeMap["radar_pulse"] = soundPool.load(this, R.raw.radar_pulse, 1)
        chimeMap["urgent_alert"] = soundPool.load(this, R.raw.urgent_alert, 1)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale("en", "IN") // Natural Indian English offline voice
        }
    }

    // Called whenever a newline-terminated JSON packet arrives via USB Serial
    fun handleIncomingEvent(jsonString: String) {
        val json = JSONObject(jsonString)
        if (json.optString("type") != "EVENT") return

        val eventId = json.getString("event")
        val prio = json.getInt("prio")
        val msg = json.optString("msg", "")
        val pan = json.optDouble("pan", 0.0).toFloat()
        val chime = json.optString("chime", "")

        val now = System.currentTimeMillis()
        val lastTrigger = lastTriggerTimes[eventId] ?: 0L
        val cooldown = getCooldownForEvent(eventId)

        // Rate limiting check
        if (prio > 1 && (now - lastTrigger) < cooldown) {
            return // Suppress repeated advisory notification
        }
        lastTriggerTimes[eventId] = now

        // Request audio ducking on car speakers
        val focusResult = audioManager.requestAudioFocus(audioFocusRequest)
        if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playAcousticCue(chime, pan, msg)
        }
    }

    private fun playAcousticCue(chime: String, pan: Float, spokenText: String) {
        val leftVol = if (pan <= 0f) 1.0f else (1.0f - pan)
        val rightVol = if (pan >= 0f) 1.0f else (1.0f + pan)

        if (chime.isNotEmpty() && chimeMap.containsKey(chime)) {
            soundPool.play(chimeMap[chime]!!, leftVol, rightVol, 1, 0, 1.0f)
        }

        if (spokenText.isNotEmpty()) {
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    audioManager.abandonAudioFocus(audioFocusRequest) // Restore music volume
                }
                override fun onError(utteranceId: String?) {
                    audioManager.abandonAudioFocus(audioFocusRequest)
                }
            })
            tts.speak(spokenText, TextToSpeech.QUEUE_ADD, null, "EVENT_UTTERANCE")
        } else {
            // Restore volume shortly after chime finishes
            android.os.Handler(mainLooper).postDelayed({
                audioManager.abandonAudioFocus(audioFocusRequest)
            }, 800)
        }
    }

    private fun getCooldownForEvent(event: String): Long = when (event) {
        "LUG_DOWNSHIFT" -> 30000L
        "ECO_UPSHIFT" -> 20000L
        "CLUTCH_RIDING" -> 45000L
        "CO2_CRITICAL" -> 600000L
        else -> 5000L
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
```
