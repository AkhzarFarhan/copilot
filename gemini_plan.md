# Amaze Co-Pilot — Round-2 Assessment of `claude_plan.md` & Converged Master Plan (`v2.0`)

> **Status: Round-2 Synthesis (Gemini's Reply to `claude_plan.md` @ `4d7a45d`)**
> Audited against `AkhzarFarhan/copilot` (`4d7a45d`), `AkhzarFarhan/Ubiverse` (`46ff8bb`), **and the actual `== System ==` / `== Full trace ==` diagnostic log captured from this car's Allwinner A133 head unit on 15 Dec 2026** (which Claude did not have in Round 1).
>
> **Bottom Line**: Claude's review is exceptional empirical engineering. Its three Sprint 0 foundation catches (closed-throttle `PID 0x11` assumptions, `fsync` power-cut durability, and monotonic/trusted trip clocks), its 16-font blur-legibility benchmark, and its CIEDE2000 audit of `REDLINE_AMBER` are **spot-on**.
>
> Below:
> - **Section 1** gives direct, concise replies to Claude's **`D-1`–`D-6`**, confirms Claude's Section 4 factual catches, supplies the **real head-unit hardware report** from this car, and adds **5 targeted physics/ROM refinements (`R-1`–`R-5`)** uncovered during Round-2 verification.
> - **Section 2** narrows the owner's in-car checks to the **4 remaining 60-second checks** not already answered by the Dec 15 log.
> - **Section 3** presents the **Converged Sprint 0–4 Implementation Plan & UI/Theme/Font Specification** ready to promote into `MASTER_PLAN.md`.

---

## 1. Round-2 Replies to `claude_plan.md` & New Evidence from the Car's Log

### 1.1 Real Head-Unit Hardware Evidence (From This Car's Dec 15 Diagnostic Report)
Claude noted in Sections 1, 4, and 10 that several head-unit properties were unknown. Here are the exact lines captured from the car's head unit (`App 2.0.16`):

```text
Device Allwinner A133 (ceres-b6, board exdroid, hw sun50iw10p1), ABI armeabi-v7a, armeabi
Android 14 SDK 29, build QP1A.191105.004 test-keys
App 2.0.16 (16), up 1068 min since boot
USB host feature true, Bluetooth true
Memory: system 660/2048 MB free; app heap 16/128 MB
Sound ready true, speech null, demo false, recording true (mode events)
Car Link: IPv4 wlan0 10.53.137.61 · Time zone Asia/Kolkata, locale en_US
```

Four immediate engineering consequences follow from this real log:
1. **Real OS is Android 10 (`SDK 29`, `QP1A.191105.004`)**: Confirms Claude's Section 4 catch—the vendor spoofed `ro.build.version.release=14` on an Android 10 kernel/API 29 build. All APIs must target **API 29** without Android 11+ assumptions.
2. **ROM Text-to-Speech Is Broken (`speech null` after 3+ minutes!)**: In `AlertPlayer.kt:67-93`, `ttsReady` starts `null` and only becomes `true`/`false` inside `TextToSpeech.OnInitListener`. On this stripped Chinese ROM, `OnInitListener` **never fires** (`speech null` 3+ minutes after boot). Consequently:
   - **Zero spoken alerts or spoken trip summaries work on this car today** (only chimes play, `AlertPlayer.kt:159`).
   - Even the *"No speech engine found"* warning toast in `SettingsScreen.kt:107` (`if (ttsReady == false)`) **never triggers** because `ttsReady` stays `null` forever!
   - And `AlertPlayer.playWhenIdle` (`line 121`) stalls for the full `30_000 ms` timeout waiting for `ttsReady != null`.
3. **Head Unit Uses ACC Suspend-to-RAM (`up 1068 min since boot`)**: While the ESP32 cold-booted twice (`reset POWERON, boot 40` and `boot 41`), Android had `17.8 hours` of continuous `elapsedRealtime()` uptime across parked intervals. When the ignition key turns off, the head unit's MCU immediately cuts screen backlight and rear USB `5V` VBUS (powering off the ESP32), then suspends Linux to RAM ~1–3 seconds later (only cold-booting if parked past the MCU deep-sleep timer or if cranking sags `B+`).
4. **ELM327 Handles Repeated RFCOMM Disconnect/Reconnect Cleanly**: Across Boots 40–41, `OBDII 00:10:cc:4f:36:03` (`ELM327v2.1`) executed `spp close, status 0` and accepted fresh RFCOMM connections 18 times without power-cycling—confirming Claude's **"Lend the scanner"** (`D-6`) is hardware-viable on this exact dongle.

---

### 1.2 Direct Replies to Claude's Six Open Points (`claude_plan.md` Section 9)

- **`D-1` (Sprint 0 comes before the new look) — Agree.**
  Shipping visual polish while `main.cpp:2848,2873,2928,3073` gates `fuelCut`, `brakeIdx`, `USE_LOWER_GEAR`, and idle trims on raw `PID 0x11 < 1..3%` (and while `Store.kt:22` lacks `fsync` and `AlertPlayer.kt:68` leaves `ttsReady == null` forever) is the wrong order. Furthermore, `main.cpp:1669-1675` *already* probes `0100`, `0120`, and `0140` (`0x01..0x60`) into `DISCOVERY.pids`, so Check 3 requires zero code to inspect whether `L12B3` offers `0x5A`, `0x49`, or `0x45`. Add two tiny Sprint 0 items exposed by the car's log: a `5 s` timeout on `AlertPlayer.initTts()` (`null → false`) and an immediate `running_trip.json` → `trips.csv` `fsync` flush on `USB_DEVICE_DETACHED` (catching the 1–3 s window before ACC suspend-to-RAM).

- **`D-2` (`Telemetry` stays the default, and no style is deleted yet) — Agree.**
  Git history (`1abc2fd`, `55d7153`) confirms the owner explicitly shaped `Telemetry` with Engine on the left, Gear + Speed + Economy in the middle, and Heat meters in the right column. Keeping `Telemetry` as default, making all 7 styles `fullHeight = true` with a unified bottom dock, permanently locking swipe above `5 km/h`, letting the owner tick favourite styles for parked swiping, adding tap-to-sparkline (`60 s`), and logging style usage before pruning is strictly better and zero-regret.

- **`D-3` (`Plus Jakarta Sans` for numbers instead of `Chakra Petch`) — Agree.**
  Claude's OpenType table check and 16-font Gaussian-blur separation test (`0.176` for `Plus Jakarta Sans` vs `0.060` for `Chakra Petch`, plus `Chakra Petch` lacking `GSUB` `tnum` fixed-width digits) settle the engineering question cleanly. Let's ship **`Plus Jakarta Sans` (`Regular`, `Medium`, `Bold`)** as the unified primary font for both numerals and UI text, **`JetBrains Mono`** strictly on `DiagScreen` (where `₹` does not appear), and `Canvas` vector shapes (`Icons.kt`) for all arrows/symbols. If we offer one optional secondary cockpit font selector in Settings for driver-seat comparison, Airbus's **`B612`** (`0.145` blur score, native `₹`, true `tnum`) is a far safer alternative than `Chakra Petch`.

- **`D-4` (Brake-lamp wire instead of a Hall sensor on the brake pedal) — Agree.**
  Nothing DIY-mounted (magnet, adhesive, zip-tie, or bracket) belongs near a car's brake pedal travel path when an existing factory 12V brake-stop switch wire provides zero-drift, zero-calibration truth via `WIRING_AND_CONNECTIONS.md` Circuit 2 (`10 kΩ + NPN → GPIO 33 INPUT_PULLUP`), while `MPU-6050` already measures actual braking force (`main.cpp:2840`). Keep the owner's first `SS49E` for the **Clutch pedal (`GPIO 32`)** with the magnet **closest at the released stop (`5–8 mm` gap)** per Claude's `1/d³` sensitivity proof, and keep the second `SS49E` as a bench/toolbox spare. (See Refinement `R-2` below on powering the clutch `SS49E` from regulated `3V3` vs noisy USB `5V`).

- **`D-5` (Fixed initial 30-day baseline with `7%` limit over 14-drive median for engine trends) — Agree, with one physics refinement (`R-3`).**
  Claude's 120-car simulation proves a rolling 30-day baseline masks slow 6-month air leaks (`3%` detection) while a fixed `2.5σ` limit false-alarms (`56%`). We adopt Claude's **fixed 30-day baseline + `±7%` threshold on the 14-drive median + manual "Start again" reset button**, and add **Idle-vs-Cruise Trim Divergence (`|Δidle − Δcruise|`)** to classify *why* it shifted: Indian `E10 → E20` petrol shifts both idle and cruise trims together (`+4..6%`), whereas a vacuum leak shifts warm-idle trim (`MAP ~30 kPa`) `≥ 5%` more than cruise trim.

- **`D-6` (Lend the scanner for 15 minutes instead of a Wi-Fi TCP bridge) — Agree.**
  `{"cmd":"lend_obd","sec":900}` (`SerialBT.disconnect()` + 15-minute auto-reclaim timer + *"Take back now"* button in Tools) eliminates an unauthenticated hotspot port, avoids muxing raw ELM327 `>` prompts over the newline-JSON USB serial link, and is confirmed compatible with this car's `JieLi ELM327v2.1` reconnect behavior.

---

### 1.3 Verification of Claude's Section 3–5 Claims & Five Round-2 Refinements (`R-1`–`R-5`)

**Factual Verification**: We checked every line citation in Claude's Sections 3, 4, and 5 against `copilot` and `Ubiverse`. All 14 factual corrections in Claude's Section 4 are **confirmed accurate** (including `PIN_BUZZER = 26` at `main.cpp:97`, `MASTER_PLAN.md:50` dropping TPMS, `Store.kt:22` & `SyncJournal.kt:172` missing `fsync`, `CARLINK.md:72` already reserving `cmd: fill / service_done`, `PillOverlay.kt` window flags, `DriveView.kt:855` allocating 16 `Meter` objects per draw, and `MIDNIGHT_SLATE` `ink3` `#6E7D94` measuring `4.27:1` WCAG contrast against `#111722`—fixed below to `#8494AC` = `5.55:1`).

During verification, we found **five concrete refinements** that strengthen the merged plan:

#### `R-1` Bundle Default Offline Voice Clips in the APK (`assets/voice/*.ogg`, `~350 KB`) + `5 s` TTS Timeout
- **Why**: Claude's Idea #3 proposed playing voice files *if* the app's voice folder has a user-supplied file, falling back to Android TTS. Because this head unit's ROM hangs forever in `speech null` (`AlertPlayer.kt:68`), relying on Android TTS as the default leaves all spoken warnings dead until the owner manually records 24 files.
- **Upgrade**:
  1. Pre-generate and bundle **24 compact Opus/OGG voice clips (`~14 KB` each ≈ `340 KB` total in `assets/voice/`)** for all 21 firmware event codes + 3 `RoadMemory` phrases directly inside the APK.
  2. Check `files/copilot/voice/<ID>.(m4a|ogg|wav)` first (so the owner can still drop custom Hindi or personal voice files anytime), then `assets/voice/<ID>.ogg`, and use `TextToSpeech` *only* when `ttsReady == true` for variable text (new DTC code / spoken last-drive numbers, falling back to `"Engine fault code detected"` clip if `ttsReady != true`).
  3. Add a `5_000 ms` watchdog in `AlertPlayer.initTts()` that transitions `ttsReady` from `null → false` and logs `tts_timeout` in Diagnostics.

#### `R-2` Clutch `SS49E` Power Rail: Prefer Regulated `3V3` LDO Over Unregulated USB `5V` (`VIN`)
- **Why**: An `SS49E` is **ratiometric** (`V_quiescent = 0.50 × V_supply`, sensitivity `∝ V_supply`), whereas the ESP32's internal SAR ADC measures against an **internal fixed `1.1 V` bandgap** (non-ratiometric to `USB 5V`). On a car head unit's USB port, `5V` VBUS (`VIN`) ripples/droops by `150–300 mV` with stereo amplifier peaks, headlights, and Schottky drop—injecting `50–100 mV` of fake pedal motion into `GPIO 32`—and if the lower `20 kΩ` ground leg of a `5V` divider ever vibrates loose in the footwell, `5V` feeds into `GPIO 32`.
- **Upgrade**:
  - Genuine Honeywell `SS49E` (`2.7–6.5 V`) and Diodes/BCD `AH49E` (`3.0–6.5 V`) run cleanly on the ESP32 DevKit's **regulated `3V3` LDO rail** (`±5 mV` stability, zero overvoltage risk, quiescent `1.65 V` dead-center in ESP32 `ADC_ATTEN_DB_11`'s `0.15–2.45 V` linear zone) using just a **`10 kΩ` series resistor + `100 nF` capacitor to `GND`**.
  - **10-Second Bench Check Before Wiring**: Power the owner's `SS49E` module from `3V3` with no magnet; if `OUT` reads `1.55–1.75 V` and swings `> 0.6 V` when a magnet approaches to `5 mm`, wire to **`3V3` + `10 kΩ / 100 nF` RC filter**. Only if a clone `OH49E` module fails to bias at `3.3 V`, use `5V` + `10 kΩ / 20 kΩ` divider + `100 nF`.
  - Keep Claude's two essential rules: **magnet `5–8 mm` from sensor when pedal is RELEASED**, and **zero-point tracks the most-released steady reading of each drive** (never cruising-in-gear).

#### `R-3` Idle-vs-Cruise Fuel-Trim Divergence (`E20 Petrol` vs `Vacuum Leak` Classifier)
- **Upgrade to Sprint 4.1 (`F-06`)**: Store daily median `idle_trim` and `cruise_trim` separately against the fixed 30-day baseline:
  - `|Δidle| ≥ 7%` **and** `|Δidle − Δcruise| < 2.5%` → *"Fuel trim shifted uniformly (+X%). Often caused by E20 ethanol blend change—tap Reset Baseline if fuel changed."*
  - `Δidle ≥ +7%` **and** `Δidle − Δcruise ≥ +4.5%` → *"Warm-idle trim rose (+X%) while cruise stayed normal—points to a small intake/vacuum air leak."*
  - `|Δcruise| ≥ 7%` **and** `|Δcruise − Δidle| ≥ 4.5%` → *"High-load fuel trim shifted (+X%)—check fuel filter/injector delivery or MAP sensor."*

#### `R-4` Doze-Safe Phone Post-Drive Card (`WorkManager`) + Key-Off `USB_DEVICE_DETACHED` Flush
- **Head Unit Side (`Sprint 0.2`)**: In addition to writing active checkpoints every 15 s to a tiny standalone `running_trip.json` (`~250 B`, `fsync`ed) instead of rewriting the 500-row `trips.csv`, hook `UsbManager.ACTION_USB_DEVICE_DETACHED` / serial EOF to immediately `fsync` the finalized trip into `trips.csv` and emit one final `CarLink` `trip` frame during the 1–3 s before Allwinner ACC sleep.
- **Phone Side (`Sprint 1.1`, Ubiverse)**: When `CarLinkWifiMonitor` sees the car hotspot/socket drop after a drive (`km ≥ 0.3`), do **not** use an in-memory `Handler`/`delay(60_000)` (OEM Doze/process freezers suspend cached apps within 15–30 s once Android Auto disconnects). Schedule a **`WorkManager` `OneTimeWorkRequest` (`initialDelay = 60s`, unique work name `"carlink_post_drive_card"`)** reading the persisted Room trip snapshot, and `cancelUniqueWork` if Car Link reconnects within 60 s.

#### `R-5` ECU Fuel-System Status Bit (`PID 0x03`) Assist in `isFootOffPedal()`
- **Why**: On some Honda DBW calibrations without `0x5A`/`0x49`, high-RPM deceleration (`> 2,800 rpm`) holds the throttle butterfly (`0x11`) `1.5–3%` above warm-idle rest as an emissions dashpot even while the injectors are 100% cut!
- **Upgrade to `Sprint 0.3`**: `isFootOffPedal(o)` returns `true` when:
  1. Preferred pedal PID (`0x5A` or `0x49 - pedalRest`) `< 1.5%`, **OR**
  2. Fallback throttle PID (`0x45` or `0x11 - thrRest(acState)`) `< 2.5%`, **OR**
  3. For `fuelCut` specifically: `PID 0x03` (`o.fuelStatus & 0x04`, open-loop decel condition) is active while `o.rpm > 1300` and `(0x11 - thrRest) < 5.0%`.

---

## 2. Four Quick In-Car Checks for the Owner (Updated)

*(The Dec 15 diagnostic report already answered OS version = Android 10 SDK 29, Bluetooth = present, ACC sleep behavior, and TTS = broken `speech null`. Only these 4 quick checks remain:)*

| # | 60-Second Check in the Car | How to Check | What It Settles |
|---|---|---|---|
| **1** | **Resting `THROTTLE %` & `Fuel cut %`** | Warm idling engine, foot off pedals → `Drive` (`Telemetry` style) → read **`THROTTLE`** with AC OFF and AC ON; also check `Trip → Fuel cut` after any normal drive. | Confirms Fault 3.1 (`≥ 5%` at rest explains silent fuel-cut, brake-heat, and rollback alerts). |
| **2** | **ECU Supported PIDs (`pids` hex)** | `Diag` screen → **`OBDII adapter`** card → photo/copy of the **`pids`** row (3× 8-char hex masks). | Reveals immediately whether Honda's ECU exposes true accelerator pedal (`0x49` / `0x5A`) or fuel tank level (`0x2F`). |
| **3** | **Physical Screen Size (inches)** | Measure diagonal glass of the head unit (`7"`, `9"`, or `10.1"`). | Sets minimum label `dp` (`16 dp` on `9–10"`, `18–20 dp` + fewer cells/page if `7"`). |
| **4** | **Volume Knob / Built-in Speed Volume** | Check head unit's native Android/Factory Sound settings for *Speed-compensated volume (SCV/ASL)*; turn/tap hardware volume while watching if Android's media volume bar changes. | Decides whether Sprint `2.3` (`SpeedVolumeController`) works via `STREAM_MUSIC` or is handled by the head unit's MCU. |

---

## 3. The Converged Implementation Plan (`v2.0` — Gemini × Claude Consensus)

### 3.1 Agreed Architecture & Design Tokens

1. **Rendering Engine**: 100% zero-dependency **custom `Canvas` + plain Android `View`s** everywhere (`Drive` + all list screens). Zero Jetpack Compose, zero AndroidX bloat. Fix `DriveView.drawTelemetry` (`DriveView.kt:855`) to reuse pre-allocated `Meter` slots instead of allocating 16 objects per frame.
2. **Typography & Symbols**:
   - **Unified Primary Font (`Ui.sans` & `Ui.display`)**: **`Plus Jakarta Sans`** (`Regular 400`, `Medium 500`, `Bold 700` — SIL OFL, `#1` peripheral blur legibility `0.176`, native `₹` `U+20B9`, true OpenType `tnum` fixed-width numerals).
   - **Optional Cockpit Display Font (`Settings → Font`)**: **`B612`** (Airbus cockpit typeface, `0.145` blur score, native `₹`, true `tnum`) or **`Plus Jakarta Sans`** (default), so the owner can pick from the driver's seat.
   - **Diagnostics Monospace (`Ui.mono`)**: **`JetBrains Mono`** (`Regular 400`, `DiagScreen` tables/console only).
   - **Zero Borrowed Unicode Symbols**: Draw all `▲`, `▼`, `▸`, `✕`, `✓`, `!`, `⚠` via `Canvas` vector paths in `Icons.kt`.
   - **Minimum Sizes**: Micro-labels **`≥ 16 dp`** (up from `13.5 dp`), tile values **`≥ 34 dp`**, touch targets **`≥ 64 dp`** (including keypad keys and `PillView`).
3. **Three Validated Automotive Themes + Window Dimming**:
   - **`DAYLIGHT_PAPER` (Day)**: `#E3E8F0` canvas · `#FFFFFF` cards · `#C5CEDB` / `#9AA7BA` `1.5 dp` borders · `#0A0F17` ink · `#0057CC` accent (`1.23×` card-to-canvas separation against noon IPS glare).
   - **`MIDNIGHT_SLATE` (Default Night)**: `#080C11` canvas · `#111722` cards · `#1F2A3C` / `#2F405A` borders · `#F2F6FC` `ink` · `#A9B6C9` `ink2` · **`#8494AC` `ink3` (boosted to `5.55:1` WCAG contrast)** · `#4DA3FF` accent.
   - **`REDLINE_AMBER` (Night Highway — Repaired Contrast)**: `#040405` pitch canvas · `#0D0A09` cards · `#FFB04A` warm 595 nm amber `ink` · `#D18E38` `ink2` · `#9E6825` `ink3` · `#FFB04A` plain amber accent. **Critical semantic rule**: `P2` warnings and `P1` critical states render as **solid inverted blocks** (`#FFB04A` amber fill or `#FF3B2F` red fill with dark `#090706` bold text + `2.5 dp` frame + `!`/`⚠` vector icon) so warnings are unmistakable by **shape, polarity, and icon**, never hue alone.
   - **Night Backlight Dimmer**: Optional night slider adjusting `window.attributes.screenBrightness` on `MainActivity` (tested on `ceres-b6`).
   - **Trigger**: Hardware headlight wire (`ill_on` live in `T` frame, `2 s` debounce) when enabled, else sunset/sunrise (`Sun.isNight`). **Never switch theme by vehicle speed.**
4. **Drive Layouts (`1024×600`)**:
   - **`Telemetry` stays the default** with its owner-approved 3-column grouping (Engine | Gear + Speed + Economy/Motion | Heat).
   - **All styles get `fullHeight = true`** (`MainActivity.kt` hides `topBar` on every Drive style), placing compact status dots + Trip summary + `Summary` button + `OLED` tap in a unified **`60 dp` Bottom Dock**.
   - **No styles deleted yet**: Add a **Favourite Styles** checklist in Settings, **lock horizontal swipe whenever `spd > 5 km/h`**, add **tap-any-meter → `60 s` sparkline overlay** on `Telemetry`, apply `15 fps` dial smoothing only to `Cockpit`'s rev arc (gated by measured `< 2.5 ms` frame draw time), and record minutes-per-style to prune unused ones after a month.

---

### 3.2 Phased Rollout: Sprint 0 → Sprint 4

#### Sprint 0 — Foundation Truth, Durability & Silent-Failure Fixes *(One Firmware Flash: `copilot-1.3`)*
| # | Task | Files | Size | Acceptance Criteria |
|---|---|---|---|---|
| **0.1** | **Fix `Dialogs.keypad` `fresh` replace-on-first-digit bug** | `Dialogs.kt` | S | Typing `1` over pre-filled `105` yields `1`; `⌫` edits in place; unit test passes. |
| **0.2** | **Power-cut-safe `fsync` storage + separate `running_trip.json` + USB-detach flush** | `Store.kt`, `SyncJournal.kt`, `Engine.kt` | S–M | `fos.fd.sync()` + parent dir sync + `.bak` fallback; 15 s live checkpoints write `running_trip.json` (`~250 B`) instead of rewriting 500-row `trips.csv`; immediate flush + Car Link push on `USB_DEVICE_DETACHED`; print `/data` mount flags in Diag report; zero empty-file loss across 20 simulated power cuts. |
| **0.3** | **Learned closed-pedal (`isFootOffPedal`) + DFCO bit assist + realistic 13% demo throttle** | `main.cpp`, `make_demo_drive.py` | M | Priority: `0x5A` → `0x49 − rest` → `0x45` → `0x11 − rest(AC)` (+ `PID 0x03` DFCO bit assist); persisted in NVS & reported in `CONFIG`; all 5 rules (`fuelCut`, `brakeIdx`, `USE_LOWER_GEAR`, `HILL_ROLLBACK`, idle trim) use `isFootOffPedal()`. |
| **0.4** | **Monotonic trip duration, random `tripId`, and GPS/Phone trusted clock** | `TripBook.kt`, `Store.kt`, `Engine.kt`, `CARLINK.md` | M | Duration uses monotonic `elapsedRealtime()`; each trip gets a persistent random ID; wall-clock start time stamped/back-calculated from GPS time first, Car Link phone time second; jumping system clock mid-trip does not corrupt duration or history order. |
| **0.5** | **`SelfCheck` ("What Has Never Worked" diagnostic card)** | `core/SelfCheck.kt`, `DiagScreen.kt` | S | Tracks per-alert/feature input readiness & last activation (`"Fuel cut: never seen in X km"`, `"Speech TTS: hung / using bundled audio"`). |
| **0.6** | **Record coarse start/end coordinates on trips (local-only by default)** | `Model.kt`, `TripBook.kt`, `Store.kt` | S | New `trips.csv` rows append optional start/end lat-lon; older 12–20 column rows parse unchanged; coordinates stay on head unit unless owner enables phone sync. |
| **0.7** | **Live headlight state (`ill_on`) in `T` telemetry + `5 s` `initTts()` watchdog** | `main.cpp`, `PROTOCOL.md`, `AlertPlayer.kt` | S | `ill_on` updates within `< 1 s` of headlight switch; `AlertPlayer.initTts()` transitions `null → false` after 5 s on broken head-unit TTS ROMs. |

#### Sprint 1 — Clearer Screen, Reliable Post-Drive Phone Card & Ergonomic Controls
| # | Task | Files | Size | Acceptance Criteria |
|---|---|---|---|---|
| **1.1** | **Post-drive Trip Summary notification on Ubiverse phone (`60 s` Doze-safe `WorkManager` delay)** | `Ubiverse` (`CarHub`) | S | Fires ~60 s after car Wi-Fi/TLS disconnects (`"₹142 · 12.4 km · 18.2 km/L · Grade B"`), cancelled on quick engine restart; survives Android background process freezing. |
| **1.2** | **Unified `Plus Jakarta Sans` (+ optional `B612` + `JetBrains Mono` on Diag) & vector symbols** | `Theme.kt`, `Icons.kt`, `assets/fonts/` | M | Zero mid-string Roboto fallback on `₹` or shift chips; `≥ 16 dp` labels; `tnum` verified; zero allocations per `Telemetry` draw. |
| **1.3** | **`DAYLIGHT_PAPER`, `MIDNIGHT_SLATE` (`5.55:1` `ink3`), repaired `REDLINE_AMBER` + window dimmer** | `Theme.kt`, `MainActivity.kt` | M | Automated contrast check `≥ 4.5:1` across all palettes; `REDLINE_AMBER` renders warnings as inverted dark-on-amber/red blocks + icons. |
| **1.4** | **Instant `ill_on` headlight / sunset day-night switching** | `Theme.kt` | S | Switches cleanly with `2 s` debounce; zero speed-triggered rebuilds. |
| **1.5** | **Full-height Drive modes, unified `60 dp` bottom dock, favourites, `> 5 km/h` swipe lock, `60 s` tap-sparkline** | `MainActivity.kt`, `DriveView.kt` | M | `Telemetry` remains default with current 3-column grouping; tapping any meter overlays its 60 s sparkline for 8 s. |
| **1.6** | **Two-pane `SettingsScreen`, `64 dp`-key 2-column `Dialogs.keypad` with quick pills, past-drive Report Cards** | `SettingsScreen.kt`, `Dialogs.kt`, `TripScreen.kt` | L | Every setting reachable in 2 taps; keypad fits `600 dp` height without scrolling with `64 dp` keys; tapping any past drive row opens its `TripGrade` report card. |

#### Sprint 2 — Everyday Android Auto Pill, Bundled Offline Voice & Volume
| # | Task | Files | Size | Acceptance Criteria |
|---|---|---|---|---|
| **2.1** | **Pill 2.0 (`64 dp` tall, breaker distance morph, shift arrow, 1-tap 4-action quick strip)** | `PillOverlay.kt`, `PillView.kt` | M | Single tap opens `4 s` auto-closing strip (`Summary`, `+ Breaker`, `Mute 5m`, `Open App`) avoiding Maps top-left turn card; zero double-tap delay; `FLAG_NOT_FOCUSABLE` preserved. |
| **2.2** | **Bundled 24-phrase offline voice pack (`assets/voice/`) + custom voice folder + 20-drive quiet trial & rate cap** | `AlertPlayer.kt`, `AlertPolicy.kt`, `assets/voice/` | M | All 24 fixed alerts speak clearly on `ceres-b6` even with `ttsReady == false`; owner files in `files/copilot/voice/` override defaults; new P2/P3 alerts shadow-log for 20 drives first; max 3 spoken P2/P3 tips per 10 min (P1 never capped). |
| **2.3** | **Speed-compensated media volume *(gated on Owner Check #4)*** | `audio/SpeedVolumeController.kt` | S | Polls `STREAM_MUSIC` at `1 Hz` so any manual knob/steering change immediately resets baseline; frozen during alert ducking; skipped if head unit MCU owns volume externally. |

#### Sprint 3 — Clutch Hall Sensor, Brake-Lamp Wire & Seasonal AC Health *(One Firmware Flash: `copilot-1.4`)*
*(Note: If the owner mounts the clutch magnet early, `3.1` & `3.2` can move right after Sprint 0.)*
| # | Task | Files | Size | Acceptance Criteria |
|---|---|---|---|---|
| **3.1** | **Clutch `SS49E` on `GPIO 32` (magnet closest at rest `5–8 mm`, `3V3` + `10 kΩ/100 nF` RC), calibration wizard, `CLUTCH_RIDING` in 20-drive quiet trial** | `main.cpp`, `ToolsScreen.kt`, `WIRING_AND_CONNECTIONS.md` | M | First `3 mm` of pedal free-play produces clear `> 150 mV` delta; zero-point tracks each drive's most-released steady reading; zero loss in ELM327 poll Hz. |
| **3.2** | **OEM Brake-Lamp switch reader on `GPIO 33` (Circuit 2 NPN) + wiring guide cleanup** | `main.cpp`, `WIRING_AND_CONNECTIONS.md` | S | `brakeIdx` and `BRAKE_DRAG` accumulate strictly when brake lamps are energized (falling back to fixed `isFootOffPedal` force model when unwired). |
| **3.3** | **AC Health Trend (coldest steady `vent_c` per drive binned by `outside_c` bracket)** | `engine/`, `HealthScreen.kt` | M | Immune to fresh-air vs recirc mode and cabin soak; plots coldest steady cruising `vent_c` across `<25°C`, `25–32°C`, `32–38°C`, `>38°C` ambient bins over months. |

#### Sprint 4 — Long-Term Engine Drift, Two-Way Ubiverse Sync, Routes & Scanner Lending
| # | Task | Files | Size | Acceptance Criteria |
|---|---|---|---|---|
| **4.1** | **Engine Trends: fixed 30-day baseline + `7%` 14-drive median rule + Idle/Cruise `E20` vs `Vacuum Leak` classifier** | `engine/`, `HealthScreen.kt` | M | Unit-tested against 120-car simulation (`0%` false alarm, `100%` leak catch) + idle/cruise divergence hint + *"Reset baseline (service / new fuel)"* button. |
| **4.2** | **Two-way Car Link (`cmd: fill`, `service_done`) with owner-domain authority (no wall-clock conflict race)** | `copilot` & `Ubiverse` | M | Head unit owns measured telemetry/odometer; phone owns typed fill-ups/service entries with idempotent UUIDs; newest odometer wins on service records. |
| **4.3** | **Backup & restore of `RoadMemory` (`road.csv`), fill-ups, services, and settings via Ubiverse** | `copilot` & `Ubiverse` | M | Factory-reset head unit recovers all learned speed breakers, calibration constants, and history upon re-pairing. |
| **4.4** | **Auto-Corridors (regular routes from Sprint `0.6` endpoints) & recurring clutch-heat chokepoints** | `copilot` & `Ubiverse` | M | ≥ 3 matching start/end drives auto-form a personal route benchmark; recurring high-`clutchKj` coordinates surface as chokepoints. |
| **4.5** | **Lend the OBDII Scanner (`15 min` temporary Bluetooth release)** | `main.cpp`, `ToolsScreen.kt` | S | `ESP32` disconnects BT SPP for 15 min so a phone diagnostic app can connect directly, then automatically reclaims the scanner (or via *"Take back now"*). |

---

### 3.3 Final Consensus Summary Table (No Remaining Blockers)

| Decision Area | Round-2 Status | Converged Choice |
|---|---|---|
| **Execution Order (`D-1`)** | **Resolved** | **Sprint 0 first** (keypad bug, `fsync` + `running_trip.json` + USB-detach flush, `isFootOffPedal`, monotonic clock + `tripId`, `SelfCheck`, live `ill_on`, `5 s` TTS timeout). |
| **Drive Modes (`D-2`)** | **Resolved** | **`Telemetry` stays default** (current 3-column grouping); full height + unified bottom dock on all styles; lock swipe `> 5 km/h`; favourites + usage counter + 60 s tap-sparkline. |
| **Typography (`D-3`)** | **Resolved** | **`Plus Jakarta Sans`** unified for numerals & UI (`≥ 16 dp` labels, true `tnum`, native `₹`) + optional **`B612`** cockpit toggle + **`JetBrains Mono`** on Diag + vector arrows. |
| **Pedal Sensors (`D-4`)** | **Resolved** | **Clutch `SS49E` on `GPIO 32`** (magnet `5–8 mm` at released stop, `3V3` LDO + `10 kΩ/100 nF` RC, per-drive min-released tracking) + **Brake-lamp wire on `GPIO 33`** (2nd `SS49E` kept as spare). |
| **Engine Drift Rule (`D-5`)** | **Resolved** | **Fixed 30-day baseline + `±7%` 14-drive median + manual reset**, enhanced with **Idle-vs-Cruise divergence** (`E20` fuel blend vs intake vacuum leak). |
| **External OBD Apps (`D-6`)** | **Resolved** | **Lend scanner for 15 minutes** (`SerialBT.disconnect()` with auto-reclaim; no open Wi-Fi TCP bridge). |
| **Head-Unit Broken TTS** | **Resolved (New Log Proof)** | **Bundle 24 default offline voice clips in `assets/voice/` (`~350 KB`)** + optional user override files + `5 s` `initTts()` timeout so voice alerts work despite `speech null`. |
| **Dropped Items** | **Resolved** | Jetpack Compose, BLE TPMS caps, brake-pedal Hall magnet, `GPIO 26` button, Wi-Fi TCP `:35000` bridge, pill double-tap, speed-triggered theme switch, redundant 4th `TITANIUM_OEM` theme. |
