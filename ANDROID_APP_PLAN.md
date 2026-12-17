# Android Head-Unit App — Implementation Plan

**Audience:** an engineer or LLM implementing the head-unit companion app and a few small firmware changes (Phase F). Everything needed is in this file plus [PROTOCOL.md](PROTOCOL.md), which is the single source of truth for the serial messages. Where this file and PROTOCOL.md disagree, PROTOCOL.md wins; update this file.

**Repository facts the implementer must know**
* Firmware: [`copilot/src/main.cpp`](copilot/src/main.cpp) (PlatformIO, Arduino-ESP32 core 2.0.17, `copilot/platformio.ini`). It already computes every driving feature; the app **displays, speaks, logs and remembers** — it does not re-implement detection.
* Link: ESP32 DevKit (CP2102 / CH340 / CH9102 USB-UART) → head unit rear USB port, **921600 baud 8N1**, newline-delimited lines. Verified working with the "Serial USB Terminal" app on the target head unit.
* Target device: aftermarket Android head unit, **2 GB RAM**, landscape (typically 1024×600 or 1280×720), runs Wireless Android Auto through a projection app (ZLink-type). Google Play Services may be missing. Treat it as a slow phone that must never lag.
* The app does not exist yet. Create it under `android/` at the repository root.
* **Branch:** work on your own branch (e.g. `app-impl`), never on a `claude/*` branch — another session pushes there. The user merges to `main`.
* **Build environment:** Gradle builds, unit tests, the emulator and installs run in **Android Studio on the user's PC** (bundles JDK 17, the Android SDK, emulator and adb). If your own environment has no Android SDK, commit sources and state "build unverified" in the commit message; the user builds. Every commit must build green — see the rule at the end of §12.
* **Signing:** debug-signed until the end of Phase A3; then create a local release keystore for the §0 performance measurements. The keystore and its passwords never enter git (`.gitignore` it; passwords in `~/.gradle/gradle.properties`).
* **Step 0 is already done:** this file and [ANDROID_UI_SPEC.md](ANDROID_UI_SPEC.md) already include the review corrections (CONFIG/LIFETIME split, spinlock rule, `org.json` test dependency, conditional `imu_out`, `cut_km`/`idle_s`, `configChanges`, sample-drive coverage). Start at Phase F.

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
| **F** | Firmware: `imu_out` setting + CONFIG/LIFETIME split + `status` re-emits cached boot lines + `cut_km`/`idle_s` in `T` | §2 acceptance passes, `pio run` succeeds |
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
* `emitConfig()`: add `d["imu_out"] = cfg.imuOut;` — **together with the CONFIG split below, which is mandatory.**
* PROTOCOL.md: add `imu_out` to the `set` keys table (default 1, "0 stops `I` lines; detectors still run"), to the CONFIG field list, and a sentence in §2.1 that `I` lines are absent while `imu_out` = 0.

**CONFIG split (fixes a latent overflow that exists today).** CONFIG measures ≈ 682 characters on a fresh install but ≈ 805 after gear calibration, a learned fan peak, a saved `elm_mac`, mount calibration and months of counters: ArduinoJson prints floats with ~7 significant digits, and `phi_deg` is computed in double (`cfg.phiMountRad * 180 / PI`) so it prints 9 decimals. Above 767 characters `emitJson()` silently drops the whole line (only `drop` in DIAG increments), and the app depends on CONFIG for every setting.
* Move `eng_h`, `idle_h`, `cold_starts`, `short_trips`, `total_km`, `clutch_kj_life` out of CONFIG into a new line `{"k":"D","type":"LIFETIME","t":…, …}`, emitted by a new `emitLifetime()` called right after every `emitConfig()` call (boot, `status`, every `set`, calibration stops).
* Emit `phi_deg` as `(float)(cfg.phiMountRad * 180 / PI)` so it prints ~7 significant digits.
* Worst case after the split, including `imu_out`, is ≈ 696 characters; LIFETIME ≈ 157.
* Make oversize visible: in `emitJson()`, when the serialized line does not fit, emit a short `{"k":"D","type":"OVERSIZE","what":"<type, else k>","len":<measureJson(d)>}` (and still count the drop).
* PROTOCOL.md: CONFIG field list without the six moved fields; new `LIFETIME` row in §2.5; `OVERSIZE` row in §2.5.

### F2. `status` re-emits the one-time lines
**Why:** the ESP32 boots in < 1 s at key-on; the head unit and app attach 5–30 s later and miss `BOOT`, `DISCOVERY`, `DTC` and `DS18B20`.

* Keep three static buffers `char lastBoot[768], lastDiscovery[768], lastDtc[768]` plus one `portMUX_TYPE cacheMux` (BOOT is written on core 1, DISCOVERY and DTC on core 0). Fill them where those lines are serialized: `BOOT` in `setup()`, `DISCOVERY` at the end of the full-discovery branch of `elmInit()`, `DTC` in `runEngineDoctor()`.
* Helper `void emitJsonCached(JsonDocument& d, char* cache)`: **serialize into a local buffer outside the critical section** (exactly as `emitJson()` does), then `memcpy` the result (including the NUL) into the cache **inside** `portENTER_CRITICAL(&cacheMux)` / `portEXIT_CRITICAL`, then `emitLine()` the local buffer. Never serialize, allocate or call `emitLine()` while holding the spinlock (it disables interrupts on that core).
* On `{"cmd":"status"}` emit, in order: cached `BOOT` → `CONFIG` → `LIFETIME` → cached `DISCOVERY` → cached `DTC` → `dsList()` (each cached line only if set). For each cached line: copy it out under the mux into a local scratch buffer sized `768 + 16`, then (outside the mux) build `{"again":true,` + the line without its first `{`, and `emitLine()` it. Never modify the cache itself, and never truncate the JSON (if it would not fit, emit the line without the flag).
* PROTOCOL.md §4: document the new `status` behaviour and the `again` flag (applies to `BOOT`, `DISCOVERY`, `DTC`).

### F3. `cut_km` and `idle_s` in `T`
**Why:** the Drive screen shows "km on zero fuel this trip" and today's idle time. The firmware already tracks both (`trip.cutKm`, `trip.idleS`), and they survive ESP32 restarts with the rest of the trip (RTC restore). Summing them in the app instead would reset whenever the app restarts and drift from the firmware's own trip.
* In `emitTelemetry()`: `d["cut_km"] = roundf(trip.cutKm * 100) / 100;` and `d["idle_s"] = (uint32_t)trip.idleS;`.
* PROTOCOL.md §2.3: two rows — `cut_km` (km, distance this trip with decel fuel cut active) and `idle_s` (s, engine running at 0 km/h this trip).

### F acceptance
1. `pio run` succeeds (or the scratchpad toolchain compile+link used in this repo).
2. Serial monitor: `{"cmd":"set","key":"imu_out","val":0}` → `I` lines stop, `T`/`DIAG` continue, `CONFIG` shows `"imu_out":0`; `val:1` restores them. Setting survives a reboot.
3. `{"cmd":"status"}` 60 s after boot → in this order: `BOOT` (with `again`), `CONFIG`, `LIFETIME`, `DISCOVERY` and `DTC` (with `again`, if the ELM327 connected), `DS18B20`. Repeating `status` gives identical lines (caches untouched).
4. **Worst-case CONFIG:** set `elm_mac` to `AA:BB:CC:DD:EE:FF`, `speed_cal` 1.031234, `fuel_cal` 1.021346, run `cal_gear_start` → `cal_gear_stop` and `cal_mount_start` → `cal_mount_stop` (bench values are fine) → `status` returns both CONFIG and LIFETIME, no `OVERSIZE` line, DIAG `drop` unchanged.
5. `T` lines contain `cut_km` and `idle_s`; after `{"cmd":"reboot"}` they continue from their previous values (trip restored).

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
| Unit tests | JUnit4 (`testImplementation("junit:junit:4.13.2")`) **plus** `testImplementation("org.json:json:20231013")` — on the JVM, Android's `org.json` is only a stub ("Method … not mocked"), so parser tests fail without the real implementation |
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

**No activity recreation on night mode.** `MainActivity` must declare
`android:configChanges="uiMode|orientation|screenSize|screenLayout|keyboardHidden|density"`
and swap the colour tokens in `onConfigurationChanged()` (then invalidate the visible views). Many head units toggle system night mode with the headlights; without this, Android destroys and recreates the activity on every switch (visible flash and reload), which ANDROID_UI_SPEC §2.2 forbids.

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
state/FocusMode.kt          Focus panel mode selector: pure Kotlin, no Android imports, clock passed in (unit-tested)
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
  * `D` → by `type`: `BOOT`, `CONFIG`, `LIFETIME`, `DISCOVERY`, `DS18B20`, `DIAG`, `OVERSIZE` (count it and show it on Diag — it means the firmware dropped a line); a `D` line with `elm` → ELM status. `again:true` copies only refresh state (never count as a new boot).
  * `S` → `DTC`, `FREEZE_FRAME`, `MISFIRE`, `TRIM`, `DYNO` → store latest of each (+ bounded history where noted).
  * `C` → keep the latest only (diagnostics).
  * Unknown `k`/fields/events → ignore without crashing (forward compatibility). Wrap each line in try/catch; count parse errors.
* All numeric reads with `optDouble(name, NaN)` / `has(name)`; never `getX` (throws).

### 5.2 CarState and staleness
`CarState` is one mutable object guarded by `synchronized(this)`; the UI calls `snapshot()` (allocates one small immutable `Snapshot`) at its refresh rate. No per-line object churn beyond what `org.json` already does.

Field sources and maximum age (older → shown as `--`):

| Displayed value | Source | Max age |
| :--- | :--- | :--- |
| Gear, shift advice, corrected speed, grade, km/L, L/h, fuel cut, brake heat, trip km/L/₹, clutch kJ, zero-fuel km (`cut_km`), idle time this trip (`idle_s`), temperatures, `vbat`, handbrake | latest `T` | 3 s (T is 5 Hz) |
| RPM, throttle, load | `O.rpm`, `O.thr`, `O.lod` | 2 s |
| Coolant | `O.ect` | 5 s |
| Battery voltage | `T.vbat` if present, else `O.v` | 5 s |
| Intake air, trims, baro | `O` | 15 s |
| Everything OBD | — | cleared immediately on `D.elm == "lost"` or `T.bt == false` |

Keep for the Health/Diag screens: latest `CONFIG` (raw `JSONObject` + typed fields used by Settings), latest `LIFETIME` (the only source of lifetime counters), `DISCOVERY`, `DTC`, `FREEZE_FRAME`, `MISFIRE`, last 20 `TRIM`, last 10 `DYNO`, latest `DIAG`, latest `DS18B20` probes, last 20 `CRANK` events, last 50 alerts.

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
* Setting **"Log drives"**: Off / Events only / **Full (with motion data)**. Wanted `imu_out` = 1 only for Full, else 0. When the setting changes or a `CONFIG` line arrives, send `set imu_out` **only if CONFIG's `imu_out` differs from the wanted value** — every `set` rewrites the ESP32's flash, so never send it unconditionally at each connect. "Events only" writes every JSON line but no `I` lines.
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
**Layout, visuals and behaviour: ANDROID_UI_SPEC.md §5.1** (with the mockup). Summary of the content:
* **Gear card:** `1`–`5`, `N` for −1, `–` for 0/unknown; shift advice chip from `shift` / `rec_gear`.
* **Focus panel (centre, adaptive):** one mode at a time, by priority — COOLANT (only when ≥ 100 °C or an overheat/fan event), ROAD AHEAD (phase D), DESCENT (grade + brake heat + gear advice), CLIMB (grade + right-gear check), IDLE (₹ and mL this stop), EFFICIENCY (default: live km/L, ₹ per km, bar vs trip average, km on zero fuel; FUEL CUT state while coasting in gear). Entry/exit conditions and the 8 s hold rule are in the spec.
* **Tiles:** COOLANT (compact, with state word and mini band — always visible because the Amaze has no gauge), TRIP AVG km/L, GRADE, BATTERY.
* **Bottom strip:** trip `₹ · km · time`, brake-heat bar (only when `brake_idx ≥ 20` outside DESCENT), OLED page button (`oled_page` 0→1→2).
* **Alert banner** and **empty states:** spec §5.1–§5.2.
* Data for this screen: zero-fuel km = `T.cut_km` (firmware, survives restarts — no app sum). App-side only: idle cost of the current stop (`Σ T.lph·price·Δt` while stopped); today's idle time = sum of each finished session's last `T.idle_s` + the current session's `T.idle_s` (persisted, reset at local midnight) and today's idle cost likewise from per-stop sums; steepest grade of the current climb.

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
* **Lifetime counters** (from `LIFETIME`): engine hours, idle hours (and idle %), total km, cold starts, short trips, clutch heat lifetime.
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
* `ParserTest`: one example of every line type copied from PROTOCOL.md (including `LIFETIME`, `OVERSIZE`, and `T` with `cut_km`/`idle_s`); T-snapshot semantics (absent field → null); `again:true`; unknown kinds/events ignored; malformed JSON counted, no crash.
* `ClockAlignTest`: minimum-offset logic and reset on BOOT.
* `FocusModeTest` (drives `state/FocusMode.kt` with a fake clock and hand-built snapshots; rules from ANDROID_UI_SPEC §5.1):
  * each mode's entry and exit condition, including the dwell times (5 s for DESCENT/CLIMB grade entry, 10 s for IDLE entry, 10 s DESCENT/CLIMB exit, 30 s + 2 min COOLANT exit);
  * priority order COOLANT > ROAD AHEAD > DESCENT > CLIMB > IDLE > EFFICIENCY when several conditions hold at once;
  * a higher-priority mode takes over **immediately**; a lower-priority mode waits until the current mode has been shown for **8 s**;
  * IDLE leaves as soon as `spd > 0`;
  * with **Always efficiency** set, DESCENT/CLIMB/IDLE never show but COOLANT still takes over;
  * missing input (`grade`, `brake_idx` or `ect` null) never enters a mode on stale data, and the shown mode's hero reports `--`.
* `FillUpTest`, `RoadMemoryTest` (cluster, pass counting, look-ahead geometry) in their phases.

### 11.2 Replay source (debug builds)
`ReplaySource` reads a `.jsonl` log (picked via `ACTION_OPEN_DOCUMENT`) and feeds lines into the same pipeline at real time or ×4, honouring the `t` gaps; GPS rows (`k:"G"`) are injected into `GpsSource`. This allows UI and alert work on the Android emulator and reproduces road issues at the desk. Ship a synthetic sample `app/src/debug/assets/sample_drive.jsonl` (≈ 5 min, `T` at 5 Hz, matching `O` and `G` rows) that exercises **every Focus panel mode and every stale path** (ANDROID_UI_SPEC §5.1 and §9):
  1. Boot → `CONFIG`, `LIFETIME`, `DISCOVERY`, `DTC` with one pending code (→ `DTC_PENDING`).
  2. Cruising 40–60 km/h with varying `kml` around the trip average (EFFICIENCY), including a 20 s stretch with `cut:true` and rising `cut_km` (FUEL CUT state).
  3. Climb: `grade` +3…+7° for 30 s with a `shift:"DOWN"` stretch and a `LUG_DOWNSHIFT` event (CLIMB).
  4. Descent: `grade` −3…−6° for 60 s with `brake_idx` rising past 60 (`BRAKE_HOT_60`) and `gear` 5 (DESCENT, "Use 3rd gear").
  5. Idle stop ≥ 20 s: `spd` 0, `O.rpm` ~780, `lph` ~0.8, `idle_s` rising (IDLE).
  6. Coolant: `O.ect` climbing 96 → 104 while stopped with a `FAN_NOT_RUNNING` event (COOLANT, P1 banner + pill).
  7. Stale IMU: 10 s of `T` without `grade`/`fx` (`--` everywhere they appear).
  8. ELM327 drop: `{"k":"D","elm":"lost"}`, 10 s with no `T`, then `connected` and `T` again (empty state, then recovery).
  9. One `ROAD` event (`BREAKER`) with `G` rows before and after `t_hit`.

### 11.3 On-device checks (each phase)
1. Install, run onboarding, plug the ESP32: service starts without opening the app; Diag shows lines/s; **no new `BOOT` from the ESP32 when the app connects**.
2. Key-off/on cycle (or unplug/replug USB): reconnects within 5 s without any dialog.
3. With Android Auto running Maps + music: pill visible over Maps; alerts duck music; Android Auto does not stutter.
4. P1 test: with the ELM327 unplugged on the bench, trigger nothing — then send a fake P1 via Replay (debug) and confirm red banner, chime, speech; quit the app and confirm the ESP32 buzzer resumes within 10 s (heartbeat stopped).
5. Logging Full for 30 min: check `I` timestamps are continuous (5 ms steps, gaps only at reconnects) and `G` rows ~1 Hz.
6. Performance table in §0 measured and recorded in this file's status table.

---

## 12. Implementation order checklist (for the executing model)

1. **F1, F2, F3** firmware + PROTOCOL.md updates (rows for every new or moved field: `imu_out`, `LIFETIME`, `OVERSIZE`, `again`, `cut_km`, `idle_s`) → compile → **one** commit holding both. (Step 0 — the doc corrections — is already in this file.)
2. Project skeleton, manifest, device filter, `android/README.md` → builds empty app → commit.
3. `LineSplitter` + tests, `Parser` + `CarState` + tests → commit.
4. **Replay source + `sample_drive.jsonl`** → verify on the emulator → commit. The sample must contain all nine segments listed in §11.2, in that order (including the boot pending DTC and the `ROAD` event). Lets all UI and alert work proceed without the car.
5. `UsbLink` + `CopilotService` + auto-start paths + a temporary debug screen listing line counts → verify on device → commit.
6. `ChimeSynth` + `AlertEngine` + heartbeat → verify ducking and buzzer handover → commit.
7. `SessionLogger` + `GpsSource` + clock alignment → verify files → commit.
8. `FocusMode` + `FocusModeTest` first, then the Drive screen (gear card, Focus panel, tiles, bottom strip) + status cluster + alert banner, per ANDROID_UI_SPEC §5.1 → verify every mode with the sample replay → commit.
9. Pill overlay → verify over Android Auto → commit.
10. Onboarding → commit. **(End of A: daily-usable.)** Create the local release keystore now and record the §0 performance numbers.
11. Trip, Health, Tools, Settings, Diag screens with command feedback → commit.
12. Phase C features, then Phase D.

**Build green before every commit (from step 2 on).** End every step with
```bash
./gradlew testDebugUnitTest assembleDebug
```
run from `android/`, and commit only when both pass. Never commit a red build or a skipped/disabled test to get green. If your environment cannot run Gradle (no Android SDK), commit with "build unverified" in the message and stop after that step; the user runs the same command in Android Studio's terminal on their PC and reports any errors back before you start the next step. Step 1 (firmware) is green when PlatformIO compiles `copilot/` without errors.

After each step: run unit tests, build release, check APK size, and update the status table below.

---

## 13. Status

| Phase | Status | Notes / measurements |
| :--- | :--- | :--- |
| F | Done (code) | `imu_out`, CONFIG/LIFETIME split, cached `status` replay with `again`, OVERSIZE, `cut_km`/`idle_s`; firmware compiles and links. Hardware acceptance still pending (Phase 0–1 bench/drive). |
| A1–D (app) | **Rewritten from scratch (Dec 2026)** | Built and tested here: `testDebugUnitTest` (50 JVM tests), `assembleDebug`, `assembleRelease` (220 KB unsigned), `lintDebug` with no errors; screenshots rendered with Robolectric at 1024×600, 1280×720 and a phone in landscape. On-device checks below still pending. |

**How the rewrite differs from this plan (deliberately)**
* **Engine per process, not per service.** `engine/Engine.kt` parses lines, runs the rules and plays alerts; the UI only reads `Engine.snapshot()` on a timer, so the dashboard never depends on the service having started. The service (`service/CopilotService.kt`) owns the USB link, GPS, the floating pill and the heartbeat.
* **Demo drive in every build** instead of a debug-only Replay: `assets/demo_drive.jsonl` (5.4 min, generated by `android/tools/make_demo_drive.py`) covers all §11.2 segments and plays from the Drive empty state, Settings or Diag, with separate state (nothing saved, nothing sent). Replaying the user's own log files is not implemented yet.
* **Scales to small screens:** every size is multiplied by `min(width/1024 dp, height/600 dp)`, so the 1024×600 design also fits a phone in landscape; screens other than Drive scroll.
* **Trip accounting by deltas:** `core/TripBook.kt` applies the difference between consecutive `T` trip values, so app restarts, ESP32 restarts and power cuts neither lose nor double-count a drive; a new drive starts on a key-on `BOOT`, on `reset_trip` or when the values go down.
* **Settings** are two columns of cards rather than a two-pane list. Default log mode is **Events only**. Settings sent while the ESP32 is unplugged (fill-up `fuel_cal`, `price`) are queued and sent after its next `CONFIG`.
* **GPS** runs only while the ESP32 is connected or the dashboard is open (protects a phone's battery).
* **Telemetry dashboard (default) and Barlow font:** bar meters instead of dials (rev bar + 15 meters with 60 s range bands, status lights inside the header so the screen needs no top bar); bundled Barlow Semi Condensed (OFL) with tabular digits, switchable to the system font.
* **Last drive at key-on:** head units that switch off with the engine never showed the trip report, so the report card of the drive that ended appears at the next key-on (and at app start) before the engine runs, the Trip screen / phone page show it as "Last drive", and it is spoken once after the welcome sound (switchable). The card also appears 4 s (was 15 s) after the engine stops.

**Pending on-device:** §11.3 checks (no `BOOT` on connect, reconnect, pill over Android Auto, ducking + buzzer handover, 30 min Full-log continuity, gfxinfo frame times) and the §0 performance table — run these on the head unit and in the car before relying on the app.
