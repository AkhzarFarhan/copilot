# Android Head-Unit App — Implementation Plan

**Audience:** an engineer or LLM implementing the head-unit companion app and two small firmware changes. Everything needed is in this file plus [PROTOCOL.md](PROTOCOL.md), which is the single source of truth for the serial messages. Where this file and PROTOCOL.md disagree, PROTOCOL.md wins; update this file.

**Repository facts the implementer must know**
* Firmware: [`copilot/src/main.cpp`](copilot/src/main.cpp) (PlatformIO, Arduino-ESP32 core 2.0.17, `copilot/platformio.ini`). It already computes every driving feature; the app **displays, speaks, logs and remembers** — it does not re-implement detection.
* Link: ESP32 DevKit (CP2102 / CH340 / CH9102 USB-UART) → head unit rear USB port, **921600 baud 8N1**, newline-delimited lines. Verified working with the "Serial USB Terminal" app on the target head unit.
* Target device: aftermarket Android head unit, **2 GB RAM**, landscape (typically 1024×600 or 1280×720), runs Wireless Android Auto through a projection app (ZLink-type). Google Play Services may be missing. Treat it as a slow phone that must never lag.
* The app does not exist yet. Create it under `android/` at the repository root.

---

## 0. Goals, non-goals, hard constraints

**Goals**
1. Start automatically at every key-on and connect to the ESP32 with no user action.
2. Show a glanceable dashboard and a floating pill over Android Auto.
3. Speak and chime alerts through the car speakers with music ducking, following the priority rules below.
4. Replace typed commands with buttons.
5. Log drives (`.jsonl` with GPS rows) for later replay and tuning.
6. Later: trip history, engine-health ledger, fill-up wizard, speed-breaker memory.

**Non-goals:** no cloud, no accounts, no map tiles, no phone app, no Wi-Fi/BLE link to the ESP32, no re-implementation of firmware detectors.

**Hard performance budget (acceptance criteria, measured on the head unit)**

| Metric | Budget | How to measure |
| :--- | :--- | :--- |
| Memory (PSS) while driving, pill shown, dashboard in background | **≤ 60 MB** | `adb shell dumpsys meminfo com.copilot.amaze` |
| Memory with dashboard in foreground | ≤ 80 MB | same |
| CPU average (service + pill) | **≤ 5 %** of one core | `adb shell top -m 10` over 2 min |
| CPU with dashboard visible | ≤ 10 % | same |
| UI frame time on dashboard | no frame > 32 ms | `adb shell dumpsys gfxinfo com.copilot.amaze` |
| Cold start to dashboard | ≤ 1.5 s | stopwatch / `am start -W` |
| Serial data loss at 921600 baud | 0 dropped lines in a 30-min log (check `I` timestamps stay 5 ms apart) | replay checker (§11.3) |
| APK size (release) | ≤ 3 MB | build output |
| Wireless Android Auto | no stutter, no disconnect | drive with Maps + music |

**Lightweight rules (do not break)**
* **No Jetpack Compose, no Fragments, no Navigation component, no AppCompat/Material Components.** Use the framework `Activity`, framework theme `@android:style/Theme.DeviceDefault.Light.NoActionBar` (or `Theme.Material.Light.NoActionBar`; colours come from the tokens in [ANDROID_UI_SPEC.md](ANDROID_UI_SPEC.md)), plain XML layouts and a few custom `View`s that draw on `Canvas`.
* **One third-party dependency:** `usb-serial-for-android`. JSON via built-in `org.json`. No Gson/Moshi/kotlinx.serialization, no Room, no coroutines, no RxJava, no WebView, no Google Play Services, no image libraries.
* **No bitmaps/images.** Icons are vector drawables or drawn on Canvas; text uses the system font.
* **Never touch the UI per serial line.** The UI pulls a state snapshot on a timer (dashboard 5 Hz, pill 2 Hz) and only when visible.
* **IMU lines (`I,`) are never decoded into objects.** They are either written to the log as raw bytes or dropped.
* **All buffers and histories are bounded** (sizes given per component).
* Release build: `minifyEnabled true`, `shrinkResources true`, no native libraries, `android:largeHeap` **not** set.

---

## 1. Phase overview (implement strictly in order)

| Phase | Content | Done when |
| :--- | :--- | :--- |
| **F** | Firmware: `imu_out` setting + `status` re-emits cached boot lines | §2 acceptance passes, `pio run` succeeds |
| **A1** | Project skeleton, USB link, line splitter, parser, state, foreground service, auto-start | Lines parsed live on the head unit, auto-starts at key-on |
| **A2** | Alert engine (chimes + TTS + focus), heartbeat, logger, GPS rows | Alerts audible with ducking; logs written; buzzer silent while app alive |
| **A3** | Drive screen, floating pill, onboarding, command buttons | Usable daily in the car |
| **B** | Trip, Health, Tools/Calibration, Settings, Diagnostics screens | All PROTOCOL commands reachable by buttons |
| **C** | Trip history, service ledger, fill-up wizard, mechanic report | Ledger survives reboots; `fuel_cal` updated from fill-ups |
| **D** | Speed-breaker / pothole memory with look-ahead warnings | Warns before a remembered breaker on a second pass |

Each phase ends with a commit, the acceptance checks listed in its section, and an update to the status table at the end of this file.

---

## 2. Phase F — firmware changes (do first)

### F1. `imu_out` setting
**Why:** 200 IMU lines/s dominate the link and the log; the app turns them off when not logging.

* Append `int imuOut = 1;` as the **last** field of `struct Config` in `copilot/src/main.cpp`. Appending at the end is required: `loadConfig()` migrates shorter saved blobs and keeps defaults for new trailing fields. In the range checks of `loadConfig()`, force `imuOut` to `1` if it is not `0` or `1`.
* In `pollImu()`, keep reading the FIFO and calling `onImu()` for every sample (detectors must keep running). Only skip the `snprintf` + `emitLine(line)` for the `I` line when `cfg.imuOut == 0`.
* `handleCommand` → `set`: add key `imu_out` (`cfg.imuOut = (int)v != 0`).
* `emitConfig()`: add `d["imu_out"] = cfg.imuOut;`. Afterwards verify the CONFIG line is still < 767 bytes (it is ~680): temporarily print `measureJson(d)` once, or check with the serial monitor; if it exceeds, move `imu_out` to `DIAG` instead.
* PROTOCOL.md: add `imu_out` to the `set` keys table (default 1, "0 stops `I` lines; detectors still run"), to the CONFIG field list, and a sentence in §2.1 that `I` lines are absent while `imu_out` = 0.

### F2. `status` re-emits the one-time lines
**Why:** the ESP32 boots in < 1 s at key-on; the head unit and app attach 5–30 s later and miss `BOOT`, `DISCOVERY`, `DTC` and `DS18B20`.

* Keep three static buffers `char lastBoot[768], lastDiscovery[768], lastDtc[768]` (+ a `portMUX_TYPE` for the two written from the OBD task). Fill them where those lines are serialized: `BOOT` in `setup()`, `DISCOVERY` at the end of the full-discovery branch of `elmInit()`, `DTC` in `runEngineDoctor()`. Easiest: a helper `void emitJsonCached(JsonDocument& d, char* cache)` that serializes once into the cache (under the mux) and then calls `emitLine(cache)`.
* On `{"cmd":"status"}` emit, in order: the cached `BOOT` (if set), `CONFIG` (as today), cached `DISCOVERY` (if set), cached `DTC` (if set), then `dsList()`. Re-emitted cached lines get `"again":true` inserted right after the opening brace (string splice: `{` + `"again":true,` + rest) so the app can tell a replay from a real event.
* PROTOCOL.md §4: document the new `status` behaviour and the `again` flag (applies to `BOOT`, `DISCOVERY`, `DTC`).

### F acceptance
1. `pio run` succeeds (or the scratchpad toolchain compile+link used in this repo).
2. Serial monitor: `{"cmd":"set","key":"imu_out","val":0}` → `I` lines stop, `T`/`DIAG` continue, `CONFIG` shows `"imu_out":0`; `val:1` restores them. Setting survives a reboot.
3. `{"cmd":"status"}` 60 s after boot → `BOOT` (with `again`), `CONFIG`, `DISCOVERY`/`DTC` (if the ELM327 connected) and `DS18B20` lines.

---

## 3. Android project setup (A1)

| Item | Value |
| :--- | :--- |
| Location | `android/` (Gradle Kotlin DSL, single module `app`) |
| Package / applicationId | `com.copilot.amaze` |
| Language | Kotlin, JDK 17 |
| Tooling | AGP 8.5.x, Gradle 8.7, Kotlin 1.9.24 (any mutually compatible stable set is fine) |
| SDK | `minSdk 26` (Android 8.0, needed for `TYPE_APPLICATION_OVERLAY`), `compileSdk 34`, `targetSdk 34` |
| Dependency | `com.github.mik3y:usb-serial-for-android:3.8.0` (or latest 3.x) via JitPack (`maven("https://jitpack.io")` in `settings.gradle.kts`) |
| Unit tests | JUnit4 only (`testImplementation("junit:junit:4.13.2")`) |
| Build types | `debug` (adds Replay source, §11.2), `release` (R8, shrinkResources, signed with a local keystore documented in `android/README.md`) |

**`android/README.md`** must explain: open `android/` in Android Studio, build, install via `adb install` or copy the APK to a USB stick and install with the head unit's file manager; how to enable Developer options and USB/Wi-Fi ADB on the head unit.

**Manifest permissions**
```
android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE
android.permission.FOREGROUND_SERVICE_LOCATION
android.permission.POST_NOTIFICATIONS          (Android 13+ runtime request)
android.permission.SYSTEM_ALERT_WINDOW         (overlay pill; special-access settings screen)
android.permission.ACCESS_FINE_LOCATION
android.permission.ACCESS_BACKGROUND_LOCATION  (so GPS works when started from USB/boot)
android.permission.RECEIVE_BOOT_COMPLETED
android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
android.permission.WAKE_LOCK                    (partial wakelock only while connected)
android.permission.CHANGE_NETWORK_STATE         (normal, auto-granted; satisfies Android 14's
                                                 prerequisite for a connectedDevice service started
                                                 at boot, before USB permission exists)
```
If `startForeground` still throws `SecurityException` at boot, start without the `connectedDevice` type and promote the service when the USB device is opened.
`<uses-feature android:name="android.hardware.usb.host" android:required="false"/>`

**USB device filter** `res/xml/device_filter.xml` (decimal IDs):
```xml
<resources>
  <usb-device vendor-id="4292" product-id="60000"/>  <!-- CP2102  10C4:EA60 -->
  <usb-device vendor-id="6790" product-id="29987"/>  <!-- CH340   1A86:7523 -->
  <usb-device vendor-id="6790" product-id="21972"/>  <!-- CH9102  1A86:55D4 -->
</resources>
```

**Source layout** (`app/src/main/java/com/copilot/amaze/`)
```
App.kt                      Application: prefs init only (no heavy work)
link/UsbLink.kt             find/permission/open/read loop/write
link/LineSplitter.kt        bytes → lines, IMU fast path
proto/Proto.kt              string constants: line kinds, event IDs, chime names, command builders
proto/Parser.kt             org.json → CarState updates, events, summaries
state/CarState.kt           mutable state + staleness + snapshot()
state/Snapshot.kt           immutable copy read by the UI
service/CopilotService.kt   foreground service: owns everything below
service/UsbAttachActivity.kt  invisible activity launched by USB_DEVICE_ATTACHED
service/BootReceiver.kt     BOOT_COMPLETED → start service
audio/AlertEngine.kt        priority queue, debounce, focus, TTS
audio/ChimeSynth.kt         procedural PCM chimes (no asset files)
log/SessionLogger.kt        writer thread, pooled chunks, rotation
gps/GpsSource.kt            LocationManager 1 Hz, clock alignment
overlay/PillView.kt         Canvas pill
overlay/OverlayController.kt WindowManager add/remove/drag
ui/MainActivity.kt          single activity, screen switcher (FrameLayout + left nav rail)
ui/DriveView.kt, ui/GaugeView.kt, ui/BarView.kt, ui/SparkView.kt   custom Canvas views
ui/screens/TripScreen.kt, HealthScreen.kt, ToolsScreen.kt, SettingsScreen.kt, DiagScreen.kt, OnboardingScreen.kt
data/DtcTable.kt            loads assets/dtc_en.json lazily
data/Ledger.kt, data/RoadMemory.kt   (phases C, D)
replay/ReplaySource.kt      debug only: feeds a .jsonl file as if it were USB
```
Screens are plain `View` subclasses (or inflated layouts) swapped inside one `FrameLayout`; only the visible screen exists, others are released.

---

## 4. Serial link (A1)

### 4.1 Finding and opening the device
* `UsbManager.deviceList` → `UsbSerialProber.getDefaultProber().findAllDrivers()`; also add a custom `ProbeTable` entry for CH9102 if the default prober misses it (use `Ch34xSerialDriver`).
* Permission: the manifest intent-filter on `UsbAttachActivity` with `device_filter.xml` lets the user tick **"Use by default"** once; afterwards no dialog appears. If permission is missing, request it with a `PendingIntent` (FLAG_IMMUTABLE) and show the reason on the dashboard.
* Open: `port.open(connection)`, `port.setParameters(921600, 8, STOPBITS_1, PARITY_NONE)`.
* **Do not reset the ESP32.** The DevKit's auto-reset circuit resets on DTR/RTS changes. Do **not** call `setDTR`/`setRTS` after opening. Acceptance check: connecting and disconnecting the app must **not** produce a new `BOOT` line from the ESP32. Only if the ESP32 does reset on every open, set `RTS=false` first, then `DTR=false` (never the reverse order: DTR low with RTS high pulls EN low).

### 4.2 Read loop
* One dedicated thread `usb-read` (priority `Process.THREAD_PRIORITY_URGENT_DISPLAY`), loop: `n = port.read(readBuf, 200)` with a reused `ByteArray(16384)`. Do **not** use per-read allocations.
* Feed bytes to `LineSplitter`, which accumulates into a reused `ByteArray(1024)` line buffer, splits on `\n`, strips `\r`, drops lines longer than 1023 bytes (count them in diagnostics).
* For each complete line:
  1. If `line[0] == 'I'` and `line[1] == ','`: pass the raw bytes to `SessionLogger` only (if logging) and count it. Nothing else.
  2. If `line[0] == '{'`: give the bytes to `SessionLogger` (if logging), then decode to `String` (UTF-8) and hand to `Parser` on the same thread.
  3. Anything else: ignore (ROM boot noise).
* Track `lastLineElapsedMs` (any line) for link liveness.

### 4.3 Writes (commands)
* A small single-thread writer (`HandlerThread("usb-write")`). `send(json: String)` posts `port.write((json + "\r\n").toByteArray(), 200)`. Never write from the UI thread.
* Command builders in `Proto.kt`, e.g. `cmdSet(key, value)`, `cmdOledPage(n)`, `CMD_STATUS`, `CMD_HEARTBEAT`, `cmdDsRole(role, idx)`, `cmdClearDtc()` (adds `"confirm":true`). Build JSON with `org.json.JSONObject` or careful string templates (numbers via `Locale.US`).

### 4.4 Connection lifecycle
* On open: send `{"cmd":"status"}` immediately (F2 makes it re-send everything), then again after 2 s if no `CONFIG` arrived.
* Liveness: ESP32 sends `DIAG` every 5 s. **"ESP32 connected"** = a line within the last 3 s. **"OBD connected"** = latest `T.bt == true` and a `T` line within the last 3 s.
* On `USB_DEVICE_DETACHED` (register a receiver in the service) or read exception: close the port, mark disconnected, then poll `UsbManager.deviceList` every 2 s (cheap) and reopen when the device reappears. This covers head units that suspend instead of power-off at ACC-off.
* Partial wakelock held only while the port is open.

---

## 5. Parsing and state (A1)

### 5.1 Parser
* `Parser.handle(line: String)`: `JSONObject(line)`, switch on `optString("k")`:
  * `O` → update OBD fields present in the line, stamp each with `now`.
  * `T` → **treat as a complete snapshot of the T-fields**: every T-field absent from the line becomes `null` (PROTOCOL: absent = unknown/stale).
  * `E` → build `AlertEvent(id, prio, msg, chime, audio, extras: JSONObject)` → `AlertEngine` (unless `audio == false`) and to the in-memory alert history; route data events (§7.4).
  * `D` → by `type`: `BOOT`, `CONFIG`, `DISCOVERY`, `DS18B20`, `DIAG`; a `D` line with `elm` → ELM status. `again:true` copies only refresh state (never count as a new boot).
  * `S` → `DTC`, `FREEZE_FRAME`, `MISFIRE`, `TRIM`, `DYNO` → store latest of each (+ bounded history where noted).
  * `C` → keep the latest only (diagnostics).
  * Unknown `k`/fields/events → ignore without crashing (forward compatibility). Wrap each line in try/catch; count parse errors.
* All numeric reads with `optDouble(name, NaN)` / `has(name)`; never `getX` (throws).

### 5.2 CarState and staleness
`CarState` is one mutable object guarded by `synchronized(this)`; the UI calls `snapshot()` (allocates one small immutable `Snapshot`) at its refresh rate. No per-line object churn beyond what `org.json` already does.

Field sources and maximum age (older → shown as `--`):

| Displayed value | Source | Max age |
| :--- | :--- | :--- |
| Gear, shift advice, corrected speed, grade, km/L, L/h, fuel cut, brake heat, trip km/L/₹, clutch kJ, temperatures, `vbat`, handbrake | latest `T` | 3 s (T is 5 Hz) |
| RPM, throttle, load | `O.rpm`, `O.thr`, `O.lod` | 2 s |
| Coolant | `O.ect` | 5 s |
| Battery voltage | `T.vbat` if present, else `O.v` | 5 s |
| Intake air, trims, baro | `O` | 15 s |
| Everything OBD | — | cleared immediately on `D.elm == "lost"` or `T.bt == false` |

Keep for the Health/Diag screens: latest `CONFIG` (raw `JSONObject` + typed fields used by Settings), `DISCOVERY`, `DTC`, `FREEZE_FRAME`, `MISFIRE`, last 20 `TRIM`, last 10 `DYNO`, latest `DIAG`, latest `DS18B20` probes, last 20 `CRANK` events, last 50 alerts.

---

## 6. Foreground service and auto-start (A1)

* `CopilotService` is the only long-lived component. It owns `UsbLink`, `Parser`, `CarState`, `AlertEngine`, `SessionLogger`, `GpsSource`, `OverlayController`, the heartbeat timer.
* `startForeground` with type `connectedDevice` (+ `location` when location permission is granted; use `ServiceCompat`-equivalent logic with `ServiceInfo.FOREGROUND_SERVICE_TYPE_*` on API 29+). Low-priority silent notification channel "Co-Pilot running", text shows connection state; tapping opens the dashboard.
* **Auto-start paths** (all must work):
  1. `UsbAttachActivity` (theme `@android:style/Theme.Translucent.NoTitleBar`, `excludeFromRecents`, `noHistory`) with intent-filter `android.hardware.usb.action.USB_DEVICE_ATTACHED` + meta-data `device_filter`. It starts the service with the device extra and `finish()`es immediately. Being an activity, it may start a foreground service on Android 12+.
  2. `BootReceiver` (`BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED` not needed) → start service, which then scans `UsbManager.deviceList`.
  3. Opening the app → start service.
* `START_STICKY`. On `onTaskRemoved`, do nothing (keep running).
* Stop only via a "Quit" button in Settings (sends no command to the ESP32).

---

## 7. Alerts, audio and heartbeat (A2)

### 7.1 Audio routing
* Default `AudioAttributes`: usage `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`, content `CONTENT_TYPE_SONIFICATION` (chimes) / `CONTENT_TYPE_SPEECH` (TTS). Most head units mix this over music on the car speakers.
* Setting **"Alert sound channel"**: Navigation (default) / Alarm (`USAGE_ALARM`) / Media (`USAGE_MEDIA`) — for head units that route navigation audio oddly.
* Focus: P1 → `AUDIOFOCUS_GAIN_TRANSIENT` (music pauses). P2/P3 → `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`. Abandon focus when the chime and speech are both finished (utterance listener + chime duration).
* Setting **"Alert volume boost"**: 0 / +25 % / +50 % (scale PCM amplitude; TTS `KEY_PARAM_VOLUME`).

### 7.2 Chimes — synthesized, no asset files
`ChimeSynth` renders each chime once at service start into a 16-bit mono PCM `ShortArray` at 22 050 Hz and plays it with an `AudioTrack` in `MODE_STATIC` (one track per chime, created once, reused with `stop(); reloadStaticData(); play()`). Each note: sine fundamental + 0.3 × 2nd harmonic, 5 ms attack, exponential decay. Total memory < 150 KB.

| Chime (PROTOCOL name) | Recipe |
| :--- | :--- |
| `alert_urgent` | 4 × [1000 Hz 150 ms, 1400 Hz 150 ms], decay τ 400 ms, amplitude 0.9 |
| `radar_beep` | 6 × [1600 Hz 80 ms on, 70 ms off], amplitude 0.8 |
| `double_marimba` | 784 Hz 180 ms, gap 50 ms, 523 Hz 220 ms (high→low = downshift), τ 90 ms |
| `soft_bell` | 880 Hz + 0.4 × 1320 Hz, 700 ms, τ 250 ms, amplitude 0.6 |
| `gentle` | 660 Hz 350 ms, τ 150 ms, amplitude 0.5 |
| `redline_beep` | 2 × [2000 Hz 60 ms on, 40 ms off], amplitude 0.7 |
| unknown name | play `soft_bell` |

### 7.3 Speech
* One `TextToSpeech` instance created at service start. Language `Locale("en","IN")`, fall back to `Locale.US`, then default. Speech rate 1.05.
* If no TTS engine is available, alerts still chime and show text; onboarding shows a warning with instructions to install a TTS engine (e.g. Google Speech Services or RHVoice APK).
* Speak the event's `msg` as-is, except `DTC_PENDING` (§8.3 builds a better phrase).

### 7.4 Event policy

| Event class | Banner | Sound | Speech |
| :--- | :--- | :--- | :--- |
| `audio == false` (`ROAD`, `CLUTCH_SLIP`, `WARMUP`, `CRANK`) | none | none | none — data only: `ROAD` → road memory (D), `CLUTCH_SLIP` → trip stats, `WARMUP` → health, `CRANK` → battery history |
| P1 | full-width **red**, stays until tapped or 15 s, pill turns red | chime, interrupts anything playing | always (cannot be muted in app) |
| P2 | **amber**, 6 s | chime | yes unless voice level = "Safety only" |
| P3 | **blue**, 6 s | chime only if voice level = "All" | only if voice level = "All" |
| `REDLINE_BEEP` | none | chime only | never |

* **Voice level** setting: All / Driving + safety (default) / Safety only.
* Queue: P1 pre-empts (`QUEUE_FLUSH`, stop current chime). P2/P3 queued, max depth 2; when full, drop the oldest P3. App-side debounce: identical event ID within 10 s is ignored (the firmware has its own cooldowns).
* Every event (sounded or not) goes into the alert history (last 50, in memory; also persisted in the log).

### 7.5 Heartbeat (safety-critical)
* While the port is open **and** the alert engine is ready (at least chimes ready), send `{"cmd":"heartbeat"}` every **3 s**.
* While heartbeats arrive (< 10 s), the ESP32 does **not** buzz P1 alarms — the app is responsible. Therefore: if the app ever cannot sound P1 alerts (audio engine failure, user quits, service dying), it must **stop sending heartbeats** so the ESP32 buzzer takes over within 10 s.
* There is no setting that mutes P1 while heartbeats are sent.

---

## 8. Logging and GPS (A2)

### 8.1 SessionLogger
* Directory: `getExternalFilesDir("logs")` (no storage permission needed). One file per ESP32 session: `yyyyMMdd_HHmmss.jsonl`, created on the first line after connect, closed 30 s after disconnect.
* Threading: the read thread copies each complete line (plus `\n`) into the current **pooled 16 KB chunk**; full chunks go to a bounded `ArrayBlockingQueue` (capacity 32 = 512 KB) consumed by a `log-write` thread that writes through a 64 KB `BufferedOutputStream` and flushes every 2 s. If the queue is full, drop the chunk and count it (never block the read thread). Chunks are recycled through a small pool.
* GPS rows and app-side markers are inserted by the **read thread** at line boundaries: other threads put pre-built lines into a `ConcurrentLinkedQueue<ByteArray>` that the read thread drains between lines.
* Setting **"Log drives"**: Off / Events only / **Full (with motion data)**. When the setting changes or the link opens, the app sends `set imu_out` = 1 only for Full, else 0. "Events only" writes every JSON line but no `I` lines.
* Storage cap (setting, default 1 GB): after closing a file, delete oldest files until under the cap. Settings shows total size and a "Delete all logs" button (confirm).
* Full logging is ~30 MB/hour; Events only ~1–2 MB/hour.

### 8.2 GPS rows
* `LocationManager.GPS_PROVIDER`, `requestLocationUpdates(1000 ms, 0 m)` on a `HandlerThread` looper. No Play Services.
* Clock alignment exactly as PROTOCOL §1: for every received ESP32 line, `offset = SystemClock.elapsedRealtime() − t`; keep the minimum over the last 5 s window; reset on a real (non-`again`) `BOOT`.
* GPS row (written to the log, and kept in a 120-entry ring for road memory):
  `{"k":"G","t":<esp32 ms>,"lat":..,"lon":..,"gspd":<km/h>,"brg":<deg>,"acc":<m>}` with `t = location.elapsedRealtimeNanos/1e6 − offset`.

### 8.3 Fault-code phrases
`assets/dtc_en.json`: `{ "P0300": "Random misfire", "P0302": "Cylinder 2 misfire", ... }` — include at least the ~100 most common generic P0xxx codes (misfire, O2/AF sensors, fuel trim P0171/P0172, catalyst P0420, EVAP, coolant/thermostat P0128, MAP/IAT, throttle, idle P0505, VSS P0500). Unknown codes: "P1xxx = manufacturer specific", "P0xxx = generic powertrain code". Spoken: "New engine code P0302, cylinder 2 misfire." Loaded lazily on first use.

---

## 9. UI and UX (A3, B)

> **Visual design is specified in [ANDROID_UI_SPEC.md](ANDROID_UI_SPEC.md) (light theme with automatic night palette, tokens, components, layouts, mockup `diagrams/app_ui_mockup.svg`).** That file overrides any colour, size or styling detail below; this section keeps the content and behaviour of each screen.

### 9.1 Principles for a car screen
1. **Glanceable in under one second.** One dominant number per area; no paragraphs while moving.
2. **Big targets:** every touch target ≥ **72 dp** tall, ≥ 16 dp apart; primary actions ≥ 88 dp. Assume arm's length and a bumpy road.
3. **Light theme by day, automatic night palette after dark** — exact tokens in ANDROID_UI_SPEC.md §2. One accent colour (teal). High contrast (≥ 7:1 for primary numbers).
4. **Colour means state, consistently:** green = good, amber = attention (P2), red = critical (P1), blue = info (P3), grey = unknown/stale (`--`); exact day/night values in ANDROID_UI_SPEC.md §2. Never use colour alone: pair with an icon or text.
5. **Tabular digits** so numbers don't jitter: `paint.fontFeatureSettings = "tnum"`.
6. **Type scale:** as ANDROID_UI_SPEC.md §2.3 (gear 168 sp, coolant 72, tiles 48/32, labels 15 caps, minimum 20 sp for anything read while moving). System font, bold for values.
7. **No animations or transitions** (instant screen switches). Values update in place.
8. **Driving lock:** when corrected speed > 5 km/h, disable text entry, multi-step wizards, the threshold editor, probe assignment and "Clear codes"; show "Available when parked". One-tap actions (OLED page, calibration start/stop, read codes) stay enabled.
9. **Stale = `--` in grey**, never a frozen number.
10. **Every command gives feedback:** button shows a spinner until the matching reply (`CONFIG`, `DS18B20`, `S` line) arrives; ✓ on success; "No reply from ESP32" after 3 s.

### 9.2 Navigation
Single activity, landscape only. **Left navigation rail** (88 dp wide, icon + short label, 6 items): **Drive · Trip · Health · Tools · Settings · Diag**. Rail items are 88 × 88 dp. Top-right of every screen: a status cluster — `ESP32 ●`, `OBD 7.4 Hz ●`, `IMU ●`, `REC ●` (green/grey/red dots, tap → Diag).

### 9.3 Drive screen (default)
Layout for 1024×600 (scale proportionally; use weights, not fixed pixels):
```
┌rail┬──────────────────────────────────────────────────────────────┐
│    │ [ALERT BANNER — hidden unless an alert is active]           │
│ D  ├───────────────┬──────────────────────────┬───────────────────┤
│ T  │               │      ╭─ coolant arc ─╮   │  17.2 km/L  now   │
│ H  │      3        │      │     88 °C      │   │  15.9 avg trip    │
│ To │    ▲ 4        │      ╰────────────────╯   │  +1.2°  grade     │
│ S  │  (gear, 140sp)│        42 km/h            │  13.9 V           │
│ Dg │               │        2,450 rpm          │  ₹24 · 4.1 km     │
│    ├───────────────┴──────────────────────────┴───────────────────┤
│    │ brake heat ▓▓▓░░░ (only when ≥ 20)   FUEL CUT (when active)  │
│    │ ESP32 ● OBD 7.4 Hz ● IMU ● REC ●                [OLED ▸ page] │
└────┴──────────────────────────────────────────────────────────────┘
```
* **Gear:** `1`–`5`, `N` for −1, `–` for 0/unknown. Shift advice below it: `▲ 4` green (eco, from `shift:"UP"`) or `▼ 2` amber (lugging). Never animate.
* **Coolant arc** (custom Canvas, 240° sweep, 40–120 °C): blue < 60, white 60–99, amber 100–102, red ≥ 103 with the number turning the same colour. When `fan_peak` (CONFIG) is learned, draw a small tick at the learned peak.
* **Right column:** instant km/L (big), trip average km/L (`trip_km / trip_l`), grade (`+` uphill, `--` when absent), battery voltage (amber < 12.4 V running, red < 12.0 V), trip ₹ and km.
* **Bottom bar:** brake-heat bar only when `brake_idx` ≥ 20 (amber ≥ 60, red ≥ 80); `FUEL CUT` chip when `cut`; one button cycling the ESP32 OLED page (sends `oled_page` 0→1→2).
* **Alert banner:** full width, 96 dp, colour by priority, large text = `msg`, tap to dismiss. P1 banner flashes its border at 1 Hz (no full-screen flashing).
* Empty states: "Waiting for ESP32…" (no lines), "ESP32 connected — waiting for OBD" (no `T`), with the reason from the last `D.elm` status (`connecting`, `connect_failed`, `ecu_no_reply`).

### 9.4 Floating pill (overlay over Android Auto)
* `OverlayController` adds one `PillView` with `TYPE_APPLICATION_OVERLAY`, flags `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_NO_LIMITS`, `WRAP_CONTENT`, translucent format.
* Content (Canvas, one draw call per refresh, 2 Hz and only when the snapshot changed): `3 │ 88° │ 17.2 │ +1°` → gear (bold 34 sp), coolant (colour-coded), instant km/L, grade. Height 64 dp, fully rounded; colours, border and shadow per ANDROID_UI_SPEC.md §5.3.
* States: grey `ESP32 –` / `OBD –` when disconnected; **red** background with the alert text for P1 (10 s); amber outline for P2 (6 s).
* Interaction: drag to move (snap to the nearest screen edge, position saved); **tap** opens the dashboard; **long-press** toggles compact mode (gear + coolant only). Default position top-right (Google Maps uses the top-left for turn cards and the bottom-left for speed).
* Setting: Pill On/Off, Compact default. Hidden automatically while the app's own dashboard is in the foreground.

### 9.5 Trip screen (B)
Two columns of tiles (value 56 sp, label 18 sp): distance, litres, ₹ (and ₹/km), average km/L, duration, idle time and idle litres, % of moving time in fuel cut, clutch heat (kJ and kJ/km), lugging warnings count, harsh acceleration and harsh braking counts (from `T.vdot`: > 2.5 m/s² or < −3.0 m/s² sustained 0.5 s), max coolant. Button **Reset trip** (sends `reset_trip`, confirm, parked only). Phase C adds the trip history list below.

### 9.6 Health screen (B)
Sections as large cards, scrollable only when parked (while moving show the summary card only):
* **Engine codes:** stored and pending lists, each code with its phrase; freeze frame (if any) as a small table; buttons **Read codes** (`read_dtc`) and **Clear codes** (parked; two-step confirm: "Clearing erases evidence. Freeze frame is saved first.").
* **Misfire counters** (if supported): 4 horizontal bars (cylinders 1–4), `cur` and `ewma`; highlight a cylinder whose `cur` > 2 × the average of the others.
* **Fuel trims:** latest idle and cruise values with a sparkline of the last 20 `TRIM` lines; band ±5 % green, ±5–10 % amber, beyond red.
* **Battery:** charging voltage now; last crank `vmin` with history sparkline (if INA226 fitted); last `CHARGING_*` alert.
* **Temperatures & AC:** vent, cabin, outside; AC status from `vent_c` vs `cabin_c` (cooling / weak / off).
* **Lifetime counters** (from CONFIG): engine hours, idle hours (and idle %), total km, cold starts, short trips, clutch heat lifetime.
* **Recent alerts:** last 50 with time and priority colour.

### 9.7 Tools screen (B)
Big buttons with a one-line explanation each:
* **OLED page:** Gauges / Trip / Diagnostics (`oled_page` 0/1/2).
* **Mount calibration:** Start (before an out-and-back drive) / Stop (after returning to the same spot, ≥ 0.5 km). Shows elapsed distance while running. After Stop, show the new `phi_deg` from CONFIG.
* **Gear calibration:** Start / Stop with the instruction "Cruise 3–5 s steadily in each gear above 10 km/h". After Stop, show the 5 bands.
* **Speed calibration helper:** live GPS speed vs OBD raw speed; enabled when GPS accuracy ≤ 10 m, speed 40–90 km/h and both steady (±1 km/h) for 10 s; shows the ratio and a **Use this value** button (sends `set speed_cal`, clamped 0.8–1.2).
* **Temperature probes:** list from `DS18B20` (idx, live °C, current role) with three role buttons per probe (Vent / Outside / Cabin → `ds_role`); hint: "Hold a probe in your hand: the one that warms up is that probe." Refresh button (`ds_list`). Parked only.
* **Restart ESP32** (`reboot`, confirm; explain that the trip survives).

### 9.8 Settings screen (B)
Grouped list, each row ≥ 72 dp, value on the right; editing opens a large numeric keypad dialog (parked only). ESP32 settings show the value from the latest `CONFIG` and send `set` on change, then wait for the `CONFIG` echo (✓ / "No reply").
* **Car:** People in car (1–5 big buttons → `mass = 975 + 75 × people`), Fuel price ₹/L (`price`), Fuel correction (`fuel_cal`, read-only here; set by the Phase C fill-up wizard), Speed correction (`speed_cal`, via Tools), Redline (`redline`).
* **Inputs fitted:** Handbrake sensor (`handbrake` 0/1, with the warning "Check polarity first"), Headlight dimming (`ill_dim`), Buzzer (`buzzer`), CAN sniffer (`can_sniff`, needs Restart ESP32).
* **Alerts:** Voice level, Alert sound channel, Volume boost, Test sounds (plays each chime + a sample phrase).
* **Overlay:** Pill on/off, compact default, reset position.
* **Logging:** Log drives (Off / Events only / Full), storage cap, used space, Delete all logs.
* **Advanced (collapsed, parked only):** detector thresholds (`road_thr`, `road_thr_kmh`, `scrape_thr`, `rb_drop`, `rb_hold_ms`, `ac_delta`, `ac_vent_max`, `ac_cabin_min`, `brake_k1`, `brake_k2`, `latency_ms`, `wheel_r`, axis codes, ELM327 MAC `elm_mac`) with "Defaults" reminders from PROTOCOL.md; a warning header "Change only when tuning from logs".
* **App:** Quit app (stops service and heartbeats), version, open Onboarding again.

### 9.9 Diag screen (B)
Monospace, parked or moving: latest `DIAG` fields in a two-column table (reset reason, dropped lines, heap / min / largest block, stack marks, I²C errors/recoveries, IMU overflows, `imu_ok`, `oled_ok`, `ina_ok`, `ina_lead`, `ds_n`, `obd_age_ms`, `elm_reconn`, `hb_fault`, `trip_restored`), `DISCOVERY` (protocol, supported PIDs, suffix, multi, MAF, misfire support), firmware version and boot count, app-side counters (lines/s by kind, parse errors, oversize lines, log chunks dropped, heartbeat sent count, last command round-trip ms), last `C` line if present. Button: **Send status** (re-requests everything).

### 9.10 Onboarding (first run, and from Settings)
A checklist screen; each row = status icon + one sentence + one **Fix** button that opens the exact system screen:
1. Display over other apps (`ACTION_MANAGE_OVERLAY_PERMISSION`).
2. Location → "Allow all the time".
3. Notifications (Android 13+).
4. Ignore battery optimisation (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`).
5. Head-unit "app whitelist / keep alive / auto-start" — text only, because each brand differs ("Settings → Apps / Factory → keep Co-Pilot running in background").
6. USB: "When asked, tick *Use by default* for the ESP32."
7. Speech engine present (play "Co-Pilot voice test"); Test chimes.
8. ESP32 connected (live tick when `CONFIG` arrives).

---

## 10. Phase C and D features

### 10.1 Trip history (C)
On session end (ESP32 lines stop for 30 s, or USB detached), append one row to `files/trips.csv`: start time, duration, km, litres, ₹, avg km/L, idle minutes, fuel-cut %, clutch kJ, max coolant, P1/P2/P3 alert counts. Use the last `T` values of the session. Keep the last 500 rows (rewrite when exceeded). Trip screen shows the last 30 as a list (date · km · ₹ · km/L).

### 10.2 Service ledger (C)
`files/ledger.json`: last oil change (date + `total_km`), air filter, coolant, brake fluid, battery install date. Health screen card shows km and days since each, due status (oil: 5,000 km or 6 months under severe use, i.e. idle % > 25 or short trips > 40 %; otherwise 10,000 km / 12 months), and a **Mark done today** button (parked).

### 10.3 Fill-up wizard (C)
* The app keeps a running **fuel ledger** across sessions: per session, the final `trip_l` and `trip_km` are added to `fuelSinceFill` / `kmSinceFill` (persisted every 30 s and at session end so a reboot loses ≤ 30 s).
* Wizard (parked): "Did you fill to full?" (Yes/No) → litres added → price per litre.
* Only when this **and** the previous fill were "full" and `fuelSinceFill ≥ 10 L`: `newCal = oldCal × litresAdded / fuelSinceFill`, clamped to ±15 % per update; send `set fuel_cal`, `set price`. Always: record the fill in `fills.csv` (date, litres, price, km, real km/L = `kmSinceFill / litresAdded`), reset the counters.
* Trip screen shows "Real km/L (last 3 fills)".

### 10.4 Mechanic report (C)
Button on Health → writes `report_yyyyMMdd.txt` (plain text) to the logs folder and offers `ACTION_SEND`: vehicle and firmware info, codes with phrases, freeze frame, misfires, trims history, crank voltages, lifetime counters, recent P1/P2 alerts.

### 10.5 Speed-breaker / pothole memory (D)
* **Geotag:** on each `ROAD` event, find the GPS position at `t_hit` by interpolating the two GPS ring entries around it (ESP32 time base); skip if no fix within ±2 s or accuracy > 20 m. Heading = GPS bearing.
* **Store:** `files/road.csv` loaded into memory at start; a spatial hash (cell = 0.0005° ≈ 55 m → `HashMap<Long, MutableList<Point>>`). Point: lat, lon, heading, type (`BREAKER`/`POTHOLE`/`BUMP`), hits, passes, maxPeakG, scrape (sticky true), minHitSpeed, lastSeen. Cap 20 000 points (drop least-confident oldest).
* **Cluster:** merge into an existing point within 15 m with heading difference < 30° (weighted position average), else create.
* **Passes:** every GPS fix, for points within 10 m with matching heading and speed ≥ 10 km/h, count a pass once per 60 s; if no `ROAD` hit was recorded within ±2 s of passing, `passes++` without `hits++`. Confidence = hits / max(passes, hits).
* **Warn:** every GPS fix, look 150 m ahead along the bearing (lateral offset < 12 m, heading within 30°). For the nearest point with `hits ≥ 2` and confidence ≥ 0.5: time-to-reach ≤ 6 s **and** current speed > max(15 km/h, minHitSpeed) → banner + `soft_bell` + speech "Speed breaker ahead" (or "Scraper ahead, crawl" if `scrape`; "Pothole ahead" for potholes). Once per point per 2 minutes; respects voice level (treated as P2).
* **Forget:** confidence < 0.2 after ≥ 5 passes → delete.
* **UI (Tools → Road memory):** counts by type, the 20 nearest points (distance, type, hits/passes), "Forget nearest", "Delete all" (parked, confirm). No map tiles.

---

## 11. Testing and verification

### 11.1 Unit tests (JVM)
* `LineSplitterTest`: split across chunk boundaries, `\r\n`, oversize lines, `I` fast path untouched.
* `ParserTest`: one example of every line type copied from PROTOCOL.md; T-snapshot semantics (absent field → null); `again:true`; unknown kinds/events ignored; malformed JSON counted, no crash.
* `ClockAlignTest`: minimum-offset logic and reset on BOOT.
* `FillUpTest`, `RoadMemoryTest` (cluster, pass counting, look-ahead geometry) in their phases.

### 11.2 Replay source (debug builds)
`ReplaySource` reads a `.jsonl` log (picked via `ACTION_OPEN_DOCUMENT`) and feeds lines into the same pipeline at real time or ×4, honouring the `t` gaps; GPS rows (`k:"G"`) are injected into `GpsSource`. This allows UI and alert work on the Android emulator and reproduces road issues at the desk. Ship a small synthetic sample `app/src/debug/assets/sample_drive.jsonl` (≈ 3 min: boot, discovery, T at 5 Hz with a cruise and a stop, a few events of each priority, a ROAD event with matching G rows).

### 11.3 On-device checks (each phase)
1. Install, run onboarding, plug the ESP32: service starts without opening the app; Diag shows lines/s; **no new `BOOT` from the ESP32 when the app connects**.
2. Key-off/on cycle (or unplug/replug USB): reconnects within 5 s without any dialog.
3. With Android Auto running Maps + music: pill visible over Maps; alerts duck music; Android Auto does not stutter.
4. P1 test: with the ELM327 unplugged on the bench, trigger nothing — then send a fake P1 via Replay (debug) and confirm red banner, chime, speech; quit the app and confirm the ESP32 buzzer resumes within 10 s (heartbeat stopped).
5. Logging Full for 30 min: check `I` timestamps are continuous (5 ms steps, gaps only at reconnects) and `G` rows ~1 Hz.
6. Performance table in §0 measured and recorded in this file's status table.

---

## 12. Implementation order checklist (for the executing model)

1. **F1, F2** firmware + PROTOCOL.md updates → compile → commit.
2. Project skeleton, manifest, device filter, `android/README.md` → builds empty app → commit.
3. `LineSplitter` + tests, `Parser` + `CarState` + tests → commit.
4. `UsbLink` + `CopilotService` + auto-start paths + a temporary debug screen listing line counts → verify on device → commit.
5. `ChimeSynth` + `AlertEngine` + heartbeat → verify ducking and buzzer handover → commit.
6. `SessionLogger` + `GpsSource` + clock alignment → verify files → commit.
7. Drive screen + status cluster + alert banner → commit.
8. Pill overlay → verify over Android Auto → commit.
9. Onboarding → commit. **(End of A: daily-usable.)**
10. Trip, Health, Tools, Settings, Diag screens with command feedback → commit.
11. Replay source + sample log (can be moved earlier if no car access).
12. Phase C features, then Phase D.

After each step: run unit tests, build release, check APK size, and update the status table below.

---

## 13. Status

| Phase | Status | Notes / measurements |
| :--- | :--- | :--- |
| F | Not started | |
| A1 | Not started | |
| A2 | Not started | |
| A3 | Not started | |
| B | Not started | |
| C | Not started | |
| D | Not started | |
