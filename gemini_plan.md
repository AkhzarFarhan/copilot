# Amaze Co-Pilot — Next-Gen Feature Roadmap & Android Head-Unit UI/UX Revamp Plan (`gemini_plan.md`)

> **Document Purpose (Multi-LLM Architecture & Design Brief)**
> This document is authored after a full source-level audit of `AkhzarFarhan/copilot` at commit `37ec3e1` (`v1.0.28`, ESP32 firmware `copilot-1.2`) and `AkhzarFarhan/Ubiverse` at commit `46ff8bb` (CarHub companion sub-app).
>
> It is structured explicitly for **peer LLMs (Claude, GPT, Gemini, DeepSeek, etc.) and human engineers** to read, challenge, refine, and converge on an implementation plan before touching production code.
> - **Section 0** anchors the real hardware constraints and what is *already shipped* so reviewers do not re-propose existing features.
> - **Part 1 (`[F-01]`–`[F-10]`)** proposes high-leverage new features across ESP32 firmware, sensors already owned by the driver, Android head-unit software, and Ubiverse Car Link.
> - **Part 2 (`[UX-01]`–`[UX-07]`)** specifies a complete automotive UI/UX, theme, and typography revamp for the Android Head-Unit APK.
> - **Part 3** lays out a 4-sprint rollout order and **8 structured debate prompts** where reviewing LLMs are invited to disagree and propose improvements.

---

## 0. Ground Truth: Vehicle, Hardware & Current Codebase Baseline

### 0.1 Physical Environment & Hard Constraints
| Layer | Real-World Specification | Architectural Consequence |
|---|---|---|
| **Vehicle** | **2013 Honda Amaze 1.2L i-VTEC Petrol Manual** (`L12B3`, 4-cyl, 5-speed MT, ~1,050 kg, 35 Ah 12V battery) | **No factory coolant gauge** (only cold/hot idiot lamps); small 35 Ah battery sensitive to drain; manual clutch/gear coaching has high daily value in Indian stop-and-go + ghat traffic. |
| **Android Head Unit** | **Allwinner A133** (`ceres-b6`, `armeabi-v7a` 32-bit, **2 GB RAM** with ~660 MB free, Android 14 / SDK 29 `QP1A.191105.004`, ~`1024×600` landscape IPS touchscreen) | Cheap IPS panel has poor black levels at night and washes out in noon glare. CPU/RAM budget must stay tiny because **wireless Android Auto + Google Maps** runs simultaneously. |
| **Power & Ignition** | OBD-II port has power on `ACC`; **Head Unit + ESP32 cut power immediately on Key-Off** | Zero shutdown grace period on key-off (trips must continuously checkpoint); ESP32 cannot directly observe parked parasitic voltage or the starter crank dip before USB boot completes. |
| **Connectivity Topology** | Head Unit creates a **Wi-Fi Hotspot** (`10.53.137.x` / `192.168.43.1`) for wireless Android Auto; phone runs **Ubiverse (CarHub)** | Local Wi-Fi LAN between Head Unit and Phone is **always active on every drive**, even in zero-cellular mountain/basement zones. |
| **ESP32 & Sensors Live Today** | `ESP32-D0WD-V3` over USB CDC-ACM (`1A86:55D4`, `921600` baud) + JieLi `ELM327v2.1` BT Classic SPP (`~4–15 PIDs/s`) + `MPU-6050` (`0x68`, 200 Hz FIFO) + `SSD1306` (`0x3C`, 128×64 OLED) | ESP32 Classic Bluetooth is 100% occupied by ELM327 SPP Master mode. OBD bandwidth is finite (`010C`, `010D`, `010B/10`, `0104`, `0111` fast lane; slow lane multiplexed). |
| **Sensors Already Owned / Staged by Driver** | **3× DS18B20** 1-Wire probes (`GPIO 18`: `outside`, `cabin`, `vent`) + **2× SS49E Linear Hall Effect modules** (1 for **Clutch**, 1 for **Brake**) | Firmware & Tools UI already support the 3 DS18B20 roles, **but the 2× SS49E Linear Hall pedal sensors are not yet wired into `copilot/src/main.cpp` or the Android UI**. |

### 0.2 Baseline Inventory — What Is Already Built (Do NOT Re-Propose)
Reviewing LLMs should treat the following as **shipped and working in `main`**:
1. **ESP32 Firmware (`copilot/src/main.cpp`, `copilot-1.2`)**:
   - Fast ELM327 reconnect (cached RFCOMM channel, 2-lane PID scheduler, `1`-response suffix + multi-PID auto-detection), 200 Hz MPU-6050 FIFO, OBD-corrected road grade + round-trip mount pitch calibration, gear ratio estimator + 5-gear learner.
   - Cooling & drivetrain models: learned radiator-fan peak (`FAN_NOT_RUNNING`, `OVERHEAT_HIGHWAY`), brake thermal index (`brake_idx`), retro-buffered clutch slip energy (`clutch_kj`) + high-load clutch slip (`CLUTCH_WORN`), hill rollback (`HILL_ROLLBACK`), speed-density / MAF fuel flow + DFCO fuel cut (`cut`, `cut_km`).
   - Engine Doctor: Mode 03/07/02/04 DTCs + freeze-frame, Mode 06 per-cylinder misfires, idle/cruise STFT+LTFT snapshots, warm-up timer, grade-corrected virtual dyno, 3-probe DS18B20 (`vent`/`cabin`/`outside`) + `AC_WEAK`, optional handbrake (`D27`), `ILL` dimmer (`D25`), `INA226` (`0x40`), TWAI listen-only CAN sniffer (`D4`/`D5`), RTC crash-persistent trip/log state.
2. **Android Head-Unit App (`android/app/src/main/java/com/copilot/amaze/`)**:
   - **Zero-bloat architecture**: Only `usb-serial-for-android` as an external runtime dependency; pure custom `Canvas` + Android `View` hierarchy consuming **2–18 MB heap**.
   - **6 Rail Screens**: `Drive` (7 swipeable styles: `Telemetry`, `Cockpit`, `Sport`, `Cluster`, `Calm`, `Eco`, `Classic`), `Trip` (live counters, fill-up `fuel_cal` wizard, 30-drive history), `Health` (coolant, trims, misfires, battery, service schedule + mechanic report), `Tools` (DTC scan/clear, dyno, calibrations, DS18B20 role assignment, CAN sniffer, **in-app USB `Esp32Flasher`** with bundled firmware), `Settings`, and `Diag` (link-chain evaluator + structured console).
   - **Companion & Background Features**: Floating overlay `PillView` over Android Auto/Maps, `AlertPlayer` (chimes + TTS + audio ducking), `EngineSound` synthesizer, custom key-on `Welcome` audio, `RoadMemory` GPS speed-breaker/pothole warnings, bottom `Summary` button + continuous trip checkpointing, GitHub Release OTA `AppUpdater`, hotspot read-only `PhoneServer` (`:8080`), and always-on TLS `CarLinkHost` (`:47210`) streaming live telemetry + full trip summaries to **Ubiverse**.

---

## Part 1: New Feature Proposals for Copilot (`[F-01]` – `[F-10]`)

Every proposal below is filtered against three gates: **(1) physical & sensor validity** on a 2013 Honda Amaze, **(2) zero degradation to OBD poll rate or 2 GB head-unit responsiveness**, and **(3) tangible everyday utility** in Indian driving conditions.

### Tier 1 — Immediate High-Impact Features (Hardware Already Owned or Pure App Software)

#### `[F-01]` Dual SS49E Linear Hall Pedal Telemetry & Manual-Transmission Coach
- **Why Now**: The driver already owns **two SS49E ratiometric linear Hall-effect sensor modules** (one for the **Clutch** pedal arm, one for the **Brake** pedal arm), and `ESP32` ADC1 pins `GPIO 32` (`ADC1_CH4`) and `GPIO 33` (`ADC1_CH5`) are completely free (ADC1 works simultaneously with Classic Bluetooth, unlike ADC2). Currently, Copilot has to *infer* clutch slip and braking indirectly from RPM/speed/IMU lag (150–400 ms delayed and blind when stationary or coasting).
- **Signal Pipeline (`copilot/src/main.cpp`)**:
  - Sample `GPIO 32` (Clutch) and `GPIO 33` (Brake) at **100 Hz** inside the main loop (12-bit `analogReadMilliVolts`, 8-sample boxcar + EMA `α = 0.25`).
  - Store NVS calibration per pedal: `{rest_mv, full_mv, deadzone_pct}` (handles either magnet polarity since `|mv - rest_mv| / |full_mv - rest_mv|` normalizes N-pole or S-pole approach automatically, compensating for non-linear `1/r²` magnetic flux near full stroke via a 3-point lookup: `Released`, `Bite / Light Brake`, `Floor`).
  - Emit `clutch_pct` (`0–100`) and `brake_pct` (`0–100`) in `T` JSON frames (adds ~24 bytes/line at 5 Hz — well inside the 512 B line budget).
- **5 Concrete Capabilities Unlocked**:
  1. **Clutch-Riding Alert (`CLUTCH_RIDING`, P2)**: Detects resting the left foot on the clutch (`8% ≤ clutch_pct ≤ 25%` continuously for `> 5.0 s` while `spd > 20 km/h` and throttle `thr > 8%`). Partial engagement produces too little RPM delta for the OBD slip detector to see, yet silently cooks the release bearing and pressure-plate fingers.
  2. **True Bite-Point & Launch/Shift Smoothness Coach**: Measures RPM flare while `clutch_pct` traverses the learned bite window (`35%–65%`) and longitudinal jerk (`da_long/dt`) at engagement completion. Gives a post-trip *"Shift & Launch Score"* and teaches cleaner rev-matched downshifts.
  3. **True Brake Onset vs Engine-Braking Disambiguation**: Right now `brake_idx` integrates deceleration energy from `spd` drop — which can misattribute steep engine-braking or rough uphill slowdowns, while missing light **brake dragging** on long ghat descents where speed stays constant! With `brake_pct > 5%`, `brake_idx` integrates `m · g · sin(|grade|) · v + ΔKE` *only* when the brake pads are actually touching, and triggers **`BRAKE_DRAG`** if `brake_pct > 5%` continuously for `> 25 s` on a descent instead of engine-braking in 2nd/3rd gear.
  4. **Hill-Start Pedal Handoff Coach**: On `grade_pct > 4%` from standstill, observes exact overlap between `clutch_pct` reaching bite and `brake_pct` releasing — coaching clean hill starts before `HILL_ROLLBACK` occurs.
  5. **Instant Neutral vs Clutch-In Disambiguation**: Eliminates false gear display flickers during coast-down to traffic signals (`clutch_pct > 70%` immediately freezes/blanks gear ratio estimation into `[C]` / clutch-in state).
- **Effort**: Medium (`~180 LOC` ESP32 + `PedalCalWizard` in Tools + dual micro-bars on Drive).

#### `[F-02]` Speed-, RPM- & Cabin-Noise-Compensated Media Volume (`SpeedVolumeController`)
- **Why Now**: Explicitly listed in `README.md` and marked **"Keep"** in `IDEA_REVIEW_AND_SHORTLIST.md §2.6`, yet still completely absent from `android/app/src/main/java/com/copilot/amaze/audio/`. In a 2013 Honda Amaze 1.2 petrol (minimal wheel-arch insulation), cabin noise rises sharply above `55 km/h` and above `3,400 rpm`, forcing constant manual volume taps between traffic signals and flyovers.
- **Engineering Design (Respecting Manual Driver Intent)**:
  - Compute a dimensionless noise demand curve:
    `offsetSteps = round(kSpeed * clamp((spd - 40) / 60, 0, 1) + kRpm * clamp((rpm - 2800) / 2200, 0, 1))` scaled by a user sensitivity setting (`Off`, `Subtle +2`, `Normal +3`, `Strong +5` steps on `AudioManager.STREAM_MUSIC`).
  - **Hysteresis & Slew Limit**: Require `±6 km/h` deadband and `≥ 2.5 s` dwell before changing 1 volume step; never step faster than 1 tick per `1.5 s`.
  - **Zero Fight with Steering-Wheel Volume Buttons**: Listen to `android.media.VOLUME_CHANGED_ACTION`. If `STREAM_MUSIC` changes to a value *different* from what `SpeedVolumeController` just wrote, immediately adopt `newBaseVolume = currentStreamVol - currentOffsetSteps`. If the user mutes (`vol == 0`), suspend automatic boosts until the user raises volume manually.
  - **Duck Coordination**: Freeze adjustments whenever `AlertPlayer` is ducking audio for a spoken alert or telephony audio focus is active.
  - **Allwinner MCU Caveat** *(flagged for LLM review in Part 3)*: Some Chinese head units route hardware amplifier volume through a proprietary MCU broadcast while `STREAM_MUSIC` still scales Android Auto / Spotify PCM amplitude pre-MCU — test and optionally expose a 1-tap *"Test +2 steps"* button in Settings → Sound.
- **Effort**: Small (`~130 LOC` Kotlin, zero firmware changes).

#### `[F-03]` Android Auto Floating Pill 2.0 ("Smart HUD Capsule")
- **Why Now**: In real life, the head unit spends **70–85% of drive time showing Wireless Android Auto (Google Maps + Spotify)**, meaning `overlay/PillView.kt` is actually the driver's *most-seen* Copilot surface! Right now `PillView` only renders static `[Gear] · [89°C] · [17.4 km/L]` and tapping it yanks the user completely out of Google Maps into full-screen Copilot.
- **Upgraded 3-State Capsule Design**:
  1. **Compact Cruise State (`~290×54 dp`)**: `[3 ▲4]  62 km/h  ·  89°C  ·  18.2 km/L` — adds GPS/OBD calibrated speed and flashes the shift-up/down badge inline when an eco/power shift cue fires, plus subtle `2 dp` semantic border tint (`good` on DFCO zero-fuel coasting, `warn` amber, `crit` pulsing red).
  2. **Contextual Event Morph (`5 s` auto-expand to `~420×60 dp`)**: When approaching a `RoadMemory` speed breaker/pothole or triggering a P2 coaching event, the capsule smoothly widens in-place over Android Auto:
     `⚠ BREAKER 75 m · Slow <25 km/h` (with live countdown bar) — then collapses back to Compact Cruise automatically once passed!
  3. **1-Tap Floating Quick-Strip (Stay Inside Maps)**:
     - **Single tap** expands a compact 4-pill action drawer right below the capsule for `4 seconds`: `[Summary]` (shows translucent mini trip card), `[+ Breaker]` (tags current GPS hazard eyes-free), `[Mute 5m]`, `[Open App]`.
     - **Double tap** (or `[Open App]`) switches to full Copilot; **drag** moves and snaps smoothly to screen edges with memory.
- **Effort**: Small–Medium (`~220 LOC` in `overlay/PillView.kt` + `OverlayController.kt`).

#### `[F-04]` 3-Probe HVAC Thermal Efficiency & Refrigerant Health Analytics (`HvacAnalytics`)
- **Why Now**: With 3× DS18B20 probes assigned to `outside`, `cabin`, and `vent`, Copilot currently only displays instantaneous temperatures and fires a threshold `AC_WEAK` warning. Three continuous thermal channels unlock physics-grade AC diagnostics that even ₹50-lakh cars do not show:
  1. **Cabin Pull-Down "Time-to-Comfort" Benchmark**: When a drive starts with a sun-soaked cabin (`cabin_c ≥ 34°C` and `vent_c` drops `≥ 5°C` below `cabin_c`), track `d(cabin_c)/dt` and time to reach `27°C`, normalized against `outside_c`.
  2. **Seasonal Refrigerant & Condenser Drift Tracker**: Log steady-state **Evaporator Approach Delta** (`ΔT_evap = cabin_c − vent_c`) during cruising segments (`spd ≥ 35 km/h`, AC active `> 4 min`). A healthy Amaze R134a system achieves `ΔT_evap ≈ 14–18°C`. A slow 3-month slide from `16°C → 12°C → 9°C` at similar ambient temperatures diagnoses **gradual refrigerant seepage or a clogged condenser/cabin filter** weeks before the AC fails in peak Indian summer.
  3. **Recirculation Flap / Heat-Soak Hint**: If `outside_c ≥ 36°C`, `cabin_c` stalls above `29°C` after 8 minutes, and `vent_c` remains `> 13°C` while cruising, voice/chip hint: *"Check AC recirculation flap — outside hot air may be entering."*
- **Effort**: Small–Medium (`~160 LOC` in `engine/` + Health screen AC trend card).

---

### Tier 2 — Route Intelligence, Predictive Diagnostics & Bidirectional Ubiverse Sync

#### `[F-05]` Offline Commute Corridor Intelligence & Geo-Tagged Chokepoints ("Auto-Corridors")
- **Concept**: Cluster finished trips locally by start/end geohash (`~250 m` radius) + distance similarity (`±15%`). Whenever ≥ 3 trips match (e.g., *Home → Office*, *Office → Home*), auto-promote the pair to a named **Corridor** (editable label in Trip/Ubiverse, zero cloud Maps API required).
- **Driver Value**:
  - **Live & End-of-Drive Personal Benchmark**: *"₹118 · 38 min — ₹16 cheaper and 5 min faster than your usual morning drive (18.4 vs 16.1 km/L)."*
  - **Clutch-Heat Chokepoint Map**: Geo-tag any 100 m segment where `Δclutch_kj ≥ 12 kJ` occurs on ≥ 2 drives, surfacing *"Ramp / Junction Chokepoints"* in Ubiverse CarHub so the driver sees exactly where 60% of their lifetime clutch wear happens.
  - **Speed-Breaker Compliance Score**: Cross-check `RoadMemory` breaker approaches against actual entry speed and `a_vert` bump peak — rewarding smooth slowdowns (`< 22 km/h`, `< 0.20 g` vertical shock).
- **Effort**: Medium (`~250 LOC` Kotlin in `core/` + `Store` + Car Link summary payload).

#### `[F-06]` 30-Day Engine Fingerprint & Multi-Week Drift Detector
- **Concept**: OBD fault codes (CEL) are binary and late — Honda's ECU only lights a fuel-trim DTC around `±25%`, long after a cracked intake boot, dirty MAF/MAP, lazy O2 sensor, or weeping thermostat has wasted petrol for months.
- **Tracked Daily Baselines (Stored in `engine_daily.tsv` & Synced to Ubiverse)**:
  - `warm_idle_trim_pct` (`ECT ≥ 80°C`, `spd == 0`, neutral, closed loop)
  - `steady_cruise_trim_pct` (`45–75 km/h`, steady load `25–55%`)
  - `warmup_deg_per_min` (`40°C → 80°C` normalized by `outside_c` + idle vs moving ratio — catches stuck-open thermostat early)
  - `fan_cool_rate` (seconds from `fan_peak` `96°C` back down to `91°C` while stationary — catches weak radiator fan motor or clogged radiator fins)
  - `misfire_ewma_cyl[1..4]` (Mode 06 EWMA — catches ageing ignition coil on Cylinder #3 weeks before P0303)
  - `wot_3rd_norm_kw` (peak virtual dyno power when clean WOT acceleration occurs)
- **Alert Rule**: Zero noisy single-trip alerts; only surface an informational **Health Drift Insight** when a 7-drive rolling median shifts by `> 2.5σ` (or fixed physical guardrails like `+7%` trim shift / `+35%` warm-up time) relative to the car's own 30-day baseline.
- **Effort**: Medium (`~220 LOC` Kotlin, reuses existing ESP32 `DOCTOR` frames).

#### `[F-07]` Bidirectional Car Link v2 (Phone → Head Unit Sync & Cloud Backup)
- **Current Gap**: `CarLinkHost` (`:47210`) streams live telemetry and trip summaries *from* the head unit *to* Ubiverse, plus basic ping/ack — but configuration and fuel/service data entered on the phone do not flow back to the head unit.
- **Bidirectional Additions over Existing TLS Channel**:
  1. **Log Fill-Up on Phone at the Pump**: Nobody leans over the head unit while paying the petrol attendant; you have your phone in hand. Logging litres + ₹/L in **Ubiverse CarHub** queues a signed `fill_sync` message that auto-updates `Store.fills`, recalculates `fuel_cal`, and sends `{"cmd":"set","key":"price",...}` + `fuel_cal` to the ESP32 the moment you start the car.
  2. **Service Completion & Odometer Sync**: Marking *Engine Oil* or *Air Filter* done in Ubiverse updates the head unit's `ServiceSchedule` ledger (and vice versa via vector timestamps / `updatedAtWallMs` CRDT merge).
  3. **Load / Passenger Preset (`1 Person`, `2 People`, `Full Family + Luggage`)**: 1-tap toggle on phone or Trip screen temporarily adjusts effective vehicle mass (`1050 kg + N × 70 kg`) for virtual dyno, road-grade clutch slip expectation, and brake energy math.
  4. **RoadMemory GeoJSON Backup & Restore**: Automatically mirror learned speed-breaker/pothole pins (`hazards.tsv`) to Ubiverse/Firestore. Cheap Chinese head units occasionally need factory resets; restoring paired Ubiverse restores 100% of learned roads, fill-ups, service records, and calibration constants in 2 seconds.
- **Effort**: Medium (`~280 LOC` across `copilot/carlink` and `Ubiverse` CarHub).

---

### Tier 3 — Optional Hardware & Diagnostic Extensions

#### `[F-08]` Head-Unit Passive BLE Sensor Hub (4-Wheel TPMS + BM2/BM6 12V Battery Logger)
- **Why on Android Instead of ESP32**: The ESP32's single 2.4 GHz radio is busy with Classic Bluetooth SPP to the ELM327; enabling dual-mode BLE + Classic BT on ESP32-D0WD costs ~35 KB of scarce DRAM (`heap_min` is currently `~79 KB`!) and causes RF coexistence latency spikes. Meanwhile, the Allwinner A133 head unit has an idle Bluetooth adapter (`Bluetooth true` in system report, unused while wireless Android Auto runs over Wi-Fi + phone HFP or idle BLE scan).
- **Two Plug-and-Play BLE Accessories**:
  1. **External Screw-On BLE TPMS Caps (~₹1,500 for 4)**: Passive BLE manufacturer-advertisement parsing (`0%` connection overhead). Crucially, implement **3-Peer Differential Temperature-Normalized Slow-Leak Detection**: compare each tyre's `P / T_kelvin` ratio against the other 3 tyres over 7 days, catching a `0.3 psi/day` slow nail puncture long before visually flat!
  2. **BLE 12V Battery Monitor (BM2 / BM6, ~₹1,200 wired across the 35 Ah battery terminals)**: Because it stays powered 24/7 directly on the battery with internal flash + 100 Hz crank capture, when the head unit boots it downloads the **exact starter cranking voltage dip** (`e.g. 9.8V @ 24°C`) and **overnight parked voltage curve** — solving the #1 blind spot documented in `IDEA_REVIEW_AND_SHORTLIST.md §1`!
- **Effort**: Medium (`~300 LOC` isolated in `ble/` package, zero impact when no sensors paired).

#### `[F-09]` Eyes-Free Steering-Wheel Button Chord / Spoken Status Digest
- **Concept**: Allow learning any spare steering-wheel `KeyEvent` (or long-press / double-click media hook, or a ₹60 push-button on ESP32 `GPIO 26` → `{"k":"E","ev":"BTN","clicks":1|2}`) for two eyes-free actions:
  - **1 Click — Spoken 6-Second Status Digest**: *"Coolant 89, cabin 25, 18.1 kilometres per litre, all normal."*
  - **2 Clicks — Tag Speed Breaker / Hazard Here**: Drops a `RoadMemory` pin at the current GPS fix with a confirmation chime — zero touchscreen distraction.
- **Effort**: Small (`~90 LOC`).

#### `[F-10]` Wi-Fi ELM327 TCP Pass-Through Bridge (`Tools → OBD Bridge :35000`)
- **Concept**: When parked, a toggle in `Tools` pauses Copilot's internal ELM327 polling (`{"cmd":"bridge","on":true}`) and opens TCP socket `0.0.0.0:35000` on the head unit's hotspot, piping raw bytes transparently between the phone (`Car Scanner ELM OBD2`, `Torque`, `Honda HDS lite`) and the ESP32's Bluetooth link to the ELM327.
- **Why**: Lets the owner run deep Honda-proprietary ABS, SRS airbag, or EPS diagnostics from their phone **without unplugging the scanner or breaking the ESP32's saved Bluetooth pairing**.
- **Effort**: Small–Medium (`~140 LOC` ESP32 + `~110 LOC` Kotlin, parked-only lock).

---

### Explicit Anti-Roadmap (Ideas Evaluated & Intentionally Rejected)
To keep reviewing LLMs aligned on scope discipline, we explicitly **reject**:
1. **Camera Dashcam / Lane-Departure Vision on Head Unit**: Allwinner A133 (quad Cortex-A53 @ 1.6 GHz, 2 GB RAM) will thermally throttle and starve Android Auto audio/maps.
2. **Cloud-Dependent Voice AI / LLM Chat While Driving**: Fails on highway dead zones, adds distracted cognitive load, and violates offline-first predictability.
3. **3D OpenGL/Unity Car Avatar on Dashboard**: High GPU fill-rate cost, zero diagnostic density, looks dated fast compared to crisp typographic instrument clusters.
4. **Inferring Starter Crank Voltage from ESP32 USB `5V` Rail or Post-Boot ELM `ATRV`**: Physically invalid on ignition-switched USB power (`ATRV` only arrives 3–35 s *after* the starter motor has disengaged). Use `[F-08]` BLE BM2/BM6 or permanent fused `INA226` `B+` feed instead.

---

## Part 2: Android Head-Unit UI/UX, Theme & Typography Revamp Plan (`[UX-01]` – `[UX-07]`)

### Architectural Foundation Decision: Keep & Upgrade the Custom `Canvas` + `View` Engine
Before changing pixels, reviewing LLMs must evaluate the rendering stack:
- **Current Stack**: Zero AndroidX, zero Jetpack Compose, zero Material library bloat (`android/app/build.gradle.kts` depends *only* on `usb-serial-for-android`). `DriveView.kt` pre-allocates `Paint`, `RectF`, and `Path` objects (`0` GC allocations per frame at 5–15 Hz), running in **2–18 MB heap** on the 32-bit `armeabi-v7a` Allwinner A133!
- **Why NOT Migrate to Jetpack Compose**: On a 2 GB RAM Allwinner A133 concurrently running wireless Android Auto projection, Compose adds ~12–18 MB APK DEX/native overhead, +35–55 MB runtime heap, JIT cold-start stalls on key-on boot, and recomposition GC jitter.
- **Our Recommendation**: **Preserve the zero-dependency custom `Canvas` + plain `View` architecture**, and refactor its styling primitives into a clean 3-file design-system core (`DesignTokens.kt`, `Typography.kt`, `VectorGlyphs.kt`) so every screen gets flagship OEM automotive polish at `< 2 ms` CPU draw time per frame.

---

### `[UX-01]` Current UI/UX Audit — 6 Concrete Defects Found in Code

1. **Mid-String Font Fallback Jarring (`Theme.kt:94`, `DriveView.kt:361`)**:
   - `Barlow Semi Condensed` (`barlow-regular/medium/bold.ttf` in `assets/fonts/`, ~44 KB each) **does not contain `U+20B9` (`₹` Indian Rupee)**, geometric arrows (`▲`, `▼`, `▸`), or `✕`.
   - Whenever Copilot draws `"₹142"` or `"▲ 4 eco"`, Android's Skia text shaper falls back mid-string to system `Roboto` at a **different cap-height, stroke thickness, character width, and baseline** — making hero currency figures and shift pills look subtly broken.
   - Furthermore, `DiagScreen.kt:41,224` uses raw `Typeface.MONOSPACE` (Android's dated `Droid Sans Mono` without tabular hex alignment or slashed zeros).
2. **28% Vertical Screen Real-Estate Loss on `1024×600` (`MainActivity.kt:173-198`, `DriveView.kt:107`)**:
   - On a `1024×600 dp` head unit, `MainActivity` reserves `16 dp` top padding + `40 dp` `topBar` (whose left `titleView` is **completely empty `""`** on Drive!) + `16 dp` `body.topMargin` + `24 dp` bottom padding = **`96 dp` of chrome** on 6 of the 7 Drive styles (`Cockpit`, `Sport`, `Cluster`, `Calm`, `Eco`, `Classic`), while `Telemetry` alone sets `FULL_HEIGHT` to hide `topBar`!
   - Add `Classic`'s `104 dp` bottom strip (`Eco` uses `72 + 84 + 28 = 184 dp`), and primary gauges are squeezed into just **`320–400 dp`** vertically.
3. **Only 2 Palettes (`DAY` / `NIGHT`) — Missing Pitch-Dark Highway & High-Glare IPS Compensation (`Theme.kt:11-57`)**:
   - Cheap Chinese IPS panels have ~700:1 contrast and heavy backlight bleed: `#0C1117` glows bluish-grey on unlit night highways (degrading scotopic rod vision), while `DAY` (`#F5F6F8` bg vs `#FFFFFF` card with `#E2E5EB` 1 px border) washes out into a flat white slab under noon windshield glare.
4. **7 Fragmented Swipeable Drive Styles (`DriveView.kt:104`)**:
   - Having 7 peer layouts (`telemetry`, `cockpit`, `sport`, `cluster`, `calm`, `eco`, `classic`) forces Settings → Display into an awkward **4 + 3 double-row `Segmented` control** (`SettingsScreen.kt:94-110`) with zero visual preview, and accidental horizontal finger swipes (or wiping dust off the screen) cycle unpredictably through 7 layouts while driving.
5. **`SettingsScreen` Is a 3,000+ dp Single Scroll Column (`SettingsScreen.kt:85-507`)**:
   - All 9 cards (*Display, Sound, Alerts, Car, Pins, Phone, Updates, Setup, About*) are stacked vertically. Finding *Car Link* or *Firmware OTA* requires 5–6 long swipes on a landscape screen, violating `ANDROID_UI_SPEC.md §5.7` (which originally called for a category list on the left).
6. **Numeric Keypad Bug & Vertical Overflow (`ui/widgets/Dialogs.kt:80-141`)**:
   - **Confirmed Bug at `Dialogs.kt:80`**: `var fresh = initial != null // the first digit replaces the pre-filled value` is declared and **never read** in `b.onTap` (`lines 98-106`), so tapping `1` when Fuel Price is pre-filled with `105` produces `1051` instead of `1`!
   - **Confirmed Layout Overflow**: The vertical keypad stack totals `~578 dp` tall, forcing a vertical `ScrollView` inside a modal dialog on `600 dp` screens and clipping the `OK / Cancel` buttons below the fold.

---

### `[UX-02]` Automotive Typography & Bundled Font Architecture

#### 1. Three-Role Bundled Font Stack (SIL OFL 1.1, `< 220 KB` Total Asset Footprint)
Every font is bundled in `android/app/src/main/assets/fonts/` with verified glyph coverage for **ASCII + Latin-1 + `U+20B9` (`₹`) + `°` + `±` + `·` + `—` + `×`** and explicit `fontFeatureSettings = "tnum, lnum"` on all numeric `Paint` and `TextView` instances:

| Role | Token | Primary Bundled Typeface | Weights Bundled | Why It Excels on a Car Head Unit (`75 cm` viewing distance, `30°` off-axis) |
|---|---|---|---|---|
| **Hero Instrument Numerals** *(Preset A — Default: "Instrument")* | `Ui.display` | **Chakra Petch** *(or **Bai Jamjuree**)* + matched `₹` | `SemiBold (600)`, `Bold (700)` | Crisp squared technical chamfers inspired by Honda digital clusters & motorsport dashes; huge internal counters distinguish `0 / 8 / 6 / 9` and `1 / 7` in a **0.3-second peripheral glance**. |
| **Hero Instrument Numerals** *(Preset B — "Precision Condensed")* | `Ui.display` | **Barlow Semi Condensed** *(subsetted/merged with matching geometric `₹` U+20B9 glyph via `fonttools` at build/asset time)* | `Medium (500)`, `Bold (700)` | Preserves Copilot's signature narrow high-density telemetry look (`16` cells fit effortlessly) **while completely eliminating the Roboto `₹` fallback mismatch**. |
| **UI Labels, Cards, Body & Voice Banners** | `Ui.sans` | **Plus Jakarta Sans** *(or **DM Sans**)* | `Regular (400)`, `Medium (500)`, `Bold (700)` | Native `₹` glyph designed in the same stroke weight; tall x-height (`0.53`), wide-open apertures (`a`, `e`, `c`, `s`) resist halation/blooming on cheap IPS panels far better than condensed fonts for prose and labels. |
| **Diagnostics, Hex, CAN & Link Findings** | `Ui.mono` | **JetBrains Mono** | `Regular (400)`, `Medium (500)` | Slashed zero (`0` vs `O`), unambiguous `1 / l / I`, crisp box/table alignment in `DiagScreen` and CAN sniffer (replaces system `Droid Sans Mono`). |

> **Zero-Unicode-Arrow Rule (`VectorGlyphs.kt`)**:
> Never render `▲`, `▼`, `▸`, `✕`, `✓`, or `⚠` as font characters! Replace every occurrence (`"▲ 4 eco"`, `"DEMO ✕"`, LinkChain symbols) with crisp `Canvas.drawPath` vector glyphs in `Icons.kt` / `VectorGlyphs.kt` sized proportionally to `textSize`. This guarantees **pixel-identical geometry across 100% of Android ROMs** with zero missing-glyph tofu (``).

#### 2. ISO-15008 Compliant Landscape Type Scale (`1024×600 dp` Reference)
At typical dashboard reach (`65–80 cm`), critical driving numerals require `≥ 10 mm` cap height and secondary labels require `≥ 3.5–4.5 mm`:
- `displayHero`: **`96–136 dp`** (`Ui.display Bold`, `tnum`, tracking `-0.02em`) — Primary Gear / Speed in Calm & Cockpit
- `displayPrimary`: **`54–68 dp`** (`Ui.display Bold`, `tnum`) — Adaptive Focus Hero (`89°C`, `18.4 km/L`, `₹142`)
- `metricLarge`: **`32–38 dp`** (`Ui.display SemiBold`, `tnum`) — Right-column vitals & Trip 3×3 tiles
- `titleSection`: **`21 dp`** (`Ui.sans Bold`, tracking `-0.01em`) — Card titles & Dialog headers
- `bodyPrimary`: **`18.5 dp`** (`Ui.sans Regular/Medium`, line-height `1.22×`) — Settings rows, coaching sentences, banners
- `labelMicro`: **`13.5 dp`** (`Ui.sans Bold`, UPPERCASE, tracking `+0.09em`) — Metric headers (`COOLANT`, `AC VENT`, `BATTERY`)
- `codeMono`: **`14.5 dp`** (`Ui.mono Regular`, line-height `1.30×`) — `DiagScreen` console, PID bitmasks, CAN frames

---

### `[UX-03]` 4-Theme Automotive Color System & Hardware `ILL` Trigger

All four themes implement the exact same `Palette` data-class contract (`bg`, `surface`, `surfaceElevated`, `surfaceSunken`, `line`, `lineStrong`, `ink`, `ink2`, `ink3`, `stale`, `accent`, `accentPressed`, `accentTint`, `onAccent`, `good`, `warn`, `crit`, `info` + semantic tints/texts), guaranteeing **zero per-theme branching in drawing code**.

#### 1. The Four Semantic Palettes
| Token | 1. `MIDNIGHT_SLATE` *(Default Night)* | 2. `REDLINE_AMBER` *(Highway Night-Vision)* | 3. `DAYLIGHT_PAPER` *(Anti-Glare Day)* | 4. `TITANIUM_OEM` *(Honda i-VTEC Cluster)* |
|---|---|---|---|---|
| **Use Case** | City & suburban night driving (streetlights + Android Auto) | Unlit highways & ghats — **zero blue light**, preserves scotopic night vision | Harsh noon sunlight — deeper canvas contrast prevents IPS washout | Factory Japanese instrument binnacle aesthetic (day or night) |
| `bg` (Canvas) | `#080C11` | `#040405` *(True pitch)* | `#E3E8F0` *(Cool slate paper)* | `#0E1116` *(Gunmetal)* |
| `surface` (Card) | `#111722` | `#0D0A09` | `#FFFFFF` *(Pure white card)* | `#171C24` |
| `surfaceElevated` | `#182130` | `#16110E` | `#F7F9FC` | `#1F2631` |
| `surfaceSunken` | `#0B1018` | `#070606` | `#EDF1F7` | `#11151B` |
| `line` / `lineStrong` | `#1F2A3C` / `#2F405A` | `#261B14` / `#3D2A1D` | `#C5CEDB` / `#9AA7BA` *(1.5 dp crisp)* | `#262E3B` / `#394559` |
| `ink` (Primary ≥11:1) | `#F2F6FC` | `#FFB04A` *(Warm 595 nm amber)* | `#0A0F17` | `#F5F8FC` |
| `ink2` (Secondary ≥6:1) | `#A9B6C9` | `#CC8833` | `#334054` | `#B0BCCF` |
| `ink3` / `stale` | `#6E7D94` / `#3E4B5E` | `#8C5B22` / `#4D3214` | `#5F6E85` / `#97A4B8` | `#738196` / `#465061` |
| `accent` / `accentTint` | `#4DA3FF` / `#13263E` | `#FF551A` / `#29120A` *(i-VTEC red-orange)* | `#0057CC` / `#DCEAFE` | `#00D2C6` / `#0D2B2B` *(Teal arc)* |
| `good` / `goodText` | `#2BD47D` / `#4AE396` | `#7ACC52` / `#8EE066` *(Warm olive-green)* | `#0F7B43` / `#0B6335` | `#26D07C` / `#48E396` |
| `warn` / `warnText` | `#F5A524` / `#FFC04D` | `#FF9E1B` / `#FFB84D` | `#B85C00` / `#994B00` | `#F5A623` / `#FFC155` |
| `crit` / `critText` | `#FF4D4F` / `#FF7875` | `#FF3322` / `#FF6659` | `#C91D22` / `#A81418` | `#FF4757` / `#FF737E` |

> **Subtle Depth Without Blur Cost**: On dark themes (`MIDNIGHT_SLATE`, `TITANIUM_OEM`), `card()` draws a `1 px` top-edge inner highlight (`rgba(255,255,255,0.06)`) along the top arc of rounded cards — giving tactile OEM depth with **zero `MaskFilter` / shadow blur GPU penalty**.

#### 2. Smarter Automatic Theme Switching (`ThemeSchedule`)
Upgrade `Settings → Display → Theme` to:
- **Auto**: Switches to Night immediately when **any** of the following holds:
  1. **Hardware Headlight Wire (`s.illOn == true` on ESP32 `D25`)** — instant tunnel / monsoon rain / dusk response with `2 s` debounce!
  2. **Android System `UI_MODE_NIGHT_YES`** (when Android Auto / head unit dimmer triggers).
  3. **Offline Astronomical `Sun.isNight(lat, lon)`** fallback.
- **Night Palette Choice**: User picks their preferred Night theme (`Midnight Slate`, `Redline Amber`, or `Titanium OEM`) + optional **"Auto-switch to Redline Amber on night highways (`spd > 65 km/h` after `20:00`)"**.

---

### `[UX-04]` Reclaiming `1024×600` Screen Geometry & Consolidating 7 Drive Modes → 4

#### 1. Full-Height Canvas on ALL Drive Modes (+76 dp Reclaimed!)
- Make **every** Drive mode `fullHeight = true` (removing the half-empty `40 dp` `topBar` + `16 dp` margin on Drive while keeping `topBar` on `Trip`, `Health`, `Tools`, `Settings`, `Diag`).
- Reduce outer Drive padding from `24 dp` → `14 dp` and rail width from `96 dp` → `84 dp`.
- **Where do the status indicators (`ESP32 · OBD 12Hz · IMU · PHONE · REC`) go on Drive?**
  Into a sleek **Integrated Bottom Dock (`60 dp` tall)** that unifies Trip Summary, Live Link Dots, and the `Summary` / `OLED` quick actions in one predictable horizontal bar across all 4 Drive modes:

```text
+----------+----------------------------------------------------------------------------------+
|          |  [PRIMARY LEFT ZONE]      [ADAPTIVE / CENTER HERO]       [VITALS RIGHT COLUMN]   |
|  RAIL    |                                                                                  |
| (84 dp)  |   512 dp usable gauge height (up from 380-400 dp today — +28% vertical room!)    |
|          |                                                                                  |
|  Drive • |                                                                                  |
|  Trip    |                                                                                  |
|  Health  +----------------------------------------------------------------------------------+
|  Tools   | [₹118 · 12.4 km · 18.2 km/L]   [Summary]   [•ESP •OBD 13Hz •IMU •PHONE] [OLED 1] |
|  Settings|                        UNIFIED 60 dp BOTTOM DOCK                                 |
|  Diag    +----------------------------------------------------------------------------------+
```

#### 2. Consolidating 7 Styles → 4 Mastered Drive Modes (+ Swappable Cockpit Sub-Widget)
Instead of 7 overlapping layouts that cause swipe fatigue, ship **4 distinct, purpose-built modes** selectable via a **2×2 Visual Mini-Preview Card Picker** in Settings (plus an optional **"Lock swipe while driving"** toggle):

| Mode | Replaces | Layout Blueprint (`912 × 572 dp` Active Canvas) | Target Driver Moment |
|---|---|---|---|
| **1. `Co-Pilot` *(Default)*** | `Classic` (upgraded) | **3-Zone Asymmetric (`23% / 48% / 29%`)**:<br>• **Left**: Giant Gear (`1–5/N/C`) + vector Shift Pill + **Horizontal Segmented RPM Bar** (`0..6500` with shaded `1700–2400` eco band & `5700+` redline) + optional **Clutch/Brake Hall micro-bars**.<br>• **Center**: **6-Mode Adaptive Focus Hero** (Warm-up coolant bar / Traffic idle ₹ ticker / Climb grade+load / Descent DFCO+brake temp / Road-Ahead breaker countdown / Cruise `km/L` vs trip avg).<br>• **Right**: Crisp Digital Speed + **3-Temp Thermal Card** (`Coolant 89°C` + `Vent 9.4°C` + `Out 34°C / Cab 25°C`) + `Battery 14.1V`. | **90% of daily city, commute, and ghat driving** — shows only what matters *right now*. |
| **2. `Cockpit` *(OEM Binnacle)*** | `Cockpit` + `Eco` + `Sport` | **Dual-Binnacle Cluster (`48% / 52%`)**:<br>• **Left Binnacle**: Sweeping `270°` **Interpolated RPM Tachometer Arc** (`15 fps` smoothed between OBD frames, glowing redline ring) with **Hero Digital Speed** centered inside and Gear + Shift badge in the lower throat.<br>• **Right Binnacle (Tap-to-Cycle Sub-Mode!)**: Tap the right card header (`[FOCUS · ECO · G-FORCE]`) to toggle between **(a)** Adaptive Focus + Coolant/Battery arcs, **(b)** `Eco` Instant `km/L` Semicircle Dial + 6 Habit counters, or **(c)** `Sport` Live G-Ball + 4 s fading trail + Smoothness score! | Drivers who love an authentic **analog/digital instrument cluster** or spirited ghat cornering without losing Eco/G-Ball tools. |
| **3. `Telemetry` *(Engineer 4×4)*** | `Telemetry` + `Cluster` | **4×4 Semantic Range-Band Matrix** (`Engine`, `Fuel & Air`, `Drivetrain & Pedals`, `Thermal & Elec`):<br>• Keeps the beloved `60 s` min-max shadow band + live bar + peak marker.<br>• **New Interaction**: **Tap any of the 16 meters** to pop an inline `60 s` high-resolution **Sparkline Inspector overlay** across that row for `8 seconds` (merging `Cluster`'s sparkline superpower directly into `Telemetry`!). | Diagnostics, tuning, testing sensors, checking trims/timing/AC pull-down at a glance. |
| **4. `Calm` *(Night Highway)*** | `Calm` | **Ultra-Low-Distraction Dark Road View**:<br>• Left: Oversized `136 dp` Speed + quiet Gear & shift arrow.<br>• Right: Single calm reassurance card (*"All systems normal · Coolant 88°C · 19.4 km/L"*) that stays visually quiet unless a Road-Ahead hazard or P1/P2 alert wakes it up. Pair with **`REDLINE_AMBER`** theme for effortless 4-hour night highway stints. | Night highways, rain, fatigue reduction, passengers sleeping. |

---

### `[UX-05]` Non-Drive Screen & Modal UX Upgrades

1. **`SettingsScreen` → True 2-Pane Landscape Master-Detail (`210 dp | 690 dp`)**:
   - Left sticky column lists 6 clear categories with icons & status badges (`Display & Theme`, `Sound & Volume`, `Car & Fuel`, `Alerts`, `Sensors & Pins`, `Phone & Updates •`).
   - Right pane swaps instantly with **zero vertical marathon scrolling** — every category fits in 1–1.5 screens!
2. **`Dialogs.keypad` → Fix `fresh` Bug + Landscape 2-Column Ergonomic Keypad**:
   - **Bugfix**: Wire `if (fresh) { entry = ""; fresh = false }` on first digit/decimal tap (while `⌫` edits in place), visually highlighting pre-filled text in `accentTint` so replace-on-type is unmistakable.
   - **Landscape Layout (`560 × 370 dp`, zero scrolling)**:
     - **Left Column**: Title, large `44 dp` value readout with unit suffix, min–max hint, and **context-aware Quick-Adjust Pills** (e.g., for Fuel Price: `[-1] [-0.5] [+0.5] [+1]`; for Litres: `[+5 L] [+10 L] [25 L] [35 L Full]`).
     - **Right Column**: Tight `3×4` `56 dp`-tall keypad + full-width `Cancel` / `Save` row. Fits comfortably inside `600 dp` with `> 180 dp` margin to spare!
3. **`TripScreen` → Interactive Past-Drive Report Cards & 14-Drive Mileage Spark-Bars**:
   - Tapping **any row** in *Recent Drives* opens the rich `TripGrade` A–E Report Card modal (`drawReport` / summary sheet) for that historical drive!
   - Group *Recent Drives* under subtle sticky headers (`Today`, `Yesterday`, `Earlier this week`) and render a compact 14-bar `km/L` trend strip (with horizontal dashed line at `usualKml`) at the top of the history card.
4. **`HealthScreen` → 1-Second 4-Subsystem Traffic-Light Strip**:
   - Top summary bar with 4 wide status pills: `[✓ Engine & Trims]  [✓ Cooling 89°C]  [✓ Electrical 14.1V]  [! Service: Oil in 420 km]` — tapping any pill scrolls smoothly to that card.
5. **`ToolsScreen` → Guided Full-Card Calibration Wizards**:
   - Replace dense multi-sentence instructions on *Mount*, *Gears*, *Speed*, and new *Pedal Hall* calibrations with a **step-by-step live modal wizard** (`Step 1 of 2: Park on level spot & tap Capture Outward → ✓ Captured! Turn car 180° in same spot → Tap Capture Return`), spoken TTS confirmation, and live sensor bars.

---

### `[UX-06]` Motion, Frame Interpolation & Glanceability Rules

- **15 fps Tachometer & Arc Smoothing (`ValueSmoother`)**: ELM327 delivers RPM at `4–12 Hz`. Currently `DriveView` renders only on `200 ms` (`5 Hz`) snapshots in `MainActivity.kt:86`, making the `Cockpit` rev dial jump in coarse steps. When `DriveView` is visible in `Cockpit` or `Co-Pilot` mode, run a lightweight `66 ms` (`15 Hz`) `postOnAnimation`/delayed invalidation that exponentially interpolates (`τ = 90 ms`) display-only `rpm`, `spd`, and `gBall` coordinates — **zero extra allocations, silky OEM needle motion**, while numeric digits still snap cleanly at `4–5 Hz` so digits never blur!
- **Strict Automotive Motion Restraint**: Zero sliding page transitions, zero spring bounce, zero decorative spinners. Value state crossings (`ink → warnText → critText`) use immediate high-contrast color + `2 dp` card border illumination.

---

### `[UX-07]` Accessibility & Safety Compliance Checklist
- **Touch Targets**: All interactive controls `≥ 64 dp` tall (`≥ 72 dp` primary buttons and rail items), `≥ 12 dp` gap between adjacent buttons.
- **Color-Blind Safe Redundancy**: Never rely on green/amber/red hue alone — every warning/critical state pairs color with **(a)** explicit state word (`WARM`, `HOT`, `CRITICAL`, `LOW`), **(b)** pill/card border thickness change (`1 dp → 2.5 dp`), and **(c)** vector icon (`✓`, `!`, `⚠`).
- **Driving Lock Parity**: Preserves `s.isDriving` (`spd > 5 km/h`) lock across destructive actions, keypad inputs, DTC clear, firmware flash, and multi-step wizards.

---

## Part 3: Phased Rollout & Structured Debate Prompts for Reviewing LLMs

### 3.1 Recommended 4-Sprint Implementation Sequence

| Sprint | Scope | Risk | Deliverable Verification |
|---|---|---|---|
| **Sprint 1: Design Foundation, Fonts, 4 Themes & Bugfixes** | Bundle `Chakra Petch` + `Plus Jakarta Sans` + `JetBrains Mono` (+ `₹`-patched `Barlow`); move all arrows/symbols to `VectorGlyphs.kt`; implement 4 `Palette` themes (`MIDNIGHT_SLATE`, `REDLINE_AMBER`, `DAYLIGHT_PAPER`, `TITANIUM_OEM`) + `ILL` headlight auto-trigger; fix `Dialogs.keypad` `fresh` bug & 2-column landscape layout. | **Low** (Pure UI layer, zero protocol risk) | Unit tests + 1024×600 Demo Drive screenshot matrix across all 4 themes & 2 font presets; zero mid-string Roboto fallback on `₹` or shift chips. |
| **Sprint 2: Full-Height 4-Mode Drive, 2-Pane Settings & Pill 2.0** | Reclaim full-height Drive canvas + unified `60 dp` bottom dock; consolidate 7 styles → 4 modes (`Co-Pilot`, `Cockpit` with swappable right binnacle, `Telemetry` with tap-to-sparkline, `Calm`) + visual picker & swipe-lock; refactor `SettingsScreen` into 2-pane landscape split; ship `PillView` 2.0 over Android Auto + `[F-02]` `SpeedVolumeController`. | **Low–Med** | Verify heap `< 22 MB`, frame draw `< 2.5 ms` on 15 Hz tach interpolation, and live overlay Pill morphing over Android Auto. |
| **Sprint 3: Dual SS49E Pedal Firmware + 3-Probe HVAC Analytics** | Implement `GPIO 32` (Clutch) & `GPIO 33` (Brake) 100 Hz ADC + NVS calibration in `copilot/src/main.cpp`; add `CLUTCH_RIDING`, `BRAKE_DRAG`, hill-handoff, and `PedalCalWizard` in Tools; ship `[F-04]` 3-probe HVAC pull-down & seasonal `ΔT_evap` refrigerant health tracker. | **Medium** (Firmware + bundled `.bin` USB flash) | Bench + in-car calibration test; verify JSON line length `< 420 B` and zero drop in ELM327 OBD Hz. |
| **Sprint 4: Auto-Corridors, Engine Drift, Bidirectional Car Link v2 & BLE Hub** | Ship `[F-05]` offline commute corridors + chokepoints, `[F-06]` 30-day engine drift detector, `[F-07]` bidirectional Ubiverse fill-up/service/hazard sync, `[F-10]` TCP `:35000` OBD bridge, and optional `[F-08]` BLE TPMS/BM2 scanner. | **Medium** (Cross-repo `copilot` + `Ubiverse`) | End-to-end TLS sync tests between `copilot` and `Ubiverse` (`:app:testDebugUnitTest` on both repos). |

---

### 3.2 Open Questions & Critique Prompts for Reviewing LLMs

When reviewing this plan, please take an explicit stance on the following 8 engineering & UX trade-offs:

1. **Custom `Canvas` + Plain `View`s vs. Incremental Jetpack Compose**:
   - *Gemini's stance*: Keep zero-dependency custom `Canvas`/`View` (`2–18 MB` heap on 2 GB `armeabi-v7a` Allwinner A133 running wireless Android Auto).
   - *Question for reviewers*: Do you agree, or would you argue for Compose on non-Drive screens (`Settings`, `Trip`, `Health`) despite the APK size and RAM cost?
2. **Consolidating 7 Drive Modes → 4 Modes (with 3 Sub-Cards inside `Cockpit`)**:
   - *Gemini's stance*: 7 top-level swipeable dashboards violate Hick's Law while driving; 4 distinct modes (`Co-Pilot`, `Cockpit`, `Telemetry`, `Calm`) with `Eco` and `Sport G-Ball` embedded as 1-tap sub-modes of `Cockpit`'s right binnacle preserves 100% of functionality with far cleaner mental models.
   - *Question for reviewers*: Should `Eco` or `Sport` remain a 5th top-level mode instead, or is 4 modes + right-binnacle toggle superior?
3. **Hero Numeral Typeface Choice (`Chakra Petch` vs. `DIN-style / Bahnschrift-like OFL` vs. Patched `Barlow Semi Condensed`)**:
   - *Gemini's stance*: Ship `Chakra Petch` ("Instrument Cluster") + `₹`-patched `Barlow Semi Condensed` ("Precision Condensed") paired with `Plus Jakarta Sans` for UI text and `JetBrains Mono` for Diagnostics.
   - *Question for reviewers*: Would you substitute **Chakra Petch** with another SIL-OFL automotive numeral face (e.g., **Oxanium**, **Space Grotesk**, **Rajdhani**, or **Azeret/DIN-inspired**) for maximum 0.3-second peripheral legibility? Critique specific digit shapes (`0/8`, `6/9`, `1/7`).
4. **Scotopic Night-Vision Palette (`REDLINE_AMBER` `#FFB04A` on `#040405`)**:
   - *Gemini's stance*: Cheap IPS panels leak blue backlight; an amber/red-orange night-highway palette dramatically cuts glare while preserving semantic warning distinction via olive-green (`#8EE066`) vs bright red (`#FF3322`) + border weight/labels.
   - *Question for reviewers*: Does an amber primary ink risk colliding visually with `warn` amber tokens? How would you sharpen semantic separation between normal primary amber numerals and `P2` warning states in `REDLINE_AMBER`?
5. **SS49E Linear Hall Sensor Signal Conditioning (`[F-01]`)**:
   - *Gemini's stance*: Ratiometric normalized magnitude `|mv - rest_mv| / |full_mv - rest_mv|` with a 3-point piecewise linear curve (`Rest`, `Bite`, `Full`) in NVS handles inverse-square magnet non-linearity.
   - *Question for reviewers*: ESP32's internal SAR ADC has known non-linearity near `< 150 mV` and `> 3100 mV` (`ADC_ATTEN_DB_11`) plus cabin thermal drift (`20°C → 55°C` footwell heat). Should `rest_mv` slowly auto-track its baseline drift when `spd > 30 km/h` and gear ratio is locked for `> 10 s`, and should we add a hardware RC filter (`10 kΩ + 100 nF`) recommendation?
6. **Allwinner A133 Chinese Head-Unit Audio Architecture (`[F-02]` Speed-Compensated Volume)**:
   - *Gemini's stance*: Adjust `AudioManager.STREAM_MUSIC` with hysteresis and `VOLUME_CHANGED_ACTION` baseline tracking.
   - *Question for reviewers*: On Allwinner `ceres-b6` (`exdroid`) Chinese head units, hardware MCU volume often controls an external TDA7388/DSP chip independently of Android's `STREAM_MUSIC` index (or wireless Android Auto `ZLink`/`Headunit Reloaded` routes audio via `USAGE_MEDIA` at fixed stream steps). Would an internal **AudioEffect `DynamicsProcessing` / `LoudnessEnhancer` session-0 gain stage** (or dual `STREAM_MUSIC` + Loudness mode) work more reliably across ZLink/TLink Android Auto setups?
7. **Floating Pill 2.0 Interaction Safety Over Google Maps (`[F-03]`)**:
   - *Gemini's stance*: Auto-morphing the overlay pill for 5 seconds on `RoadMemory` speed-breaker countdowns and allowing a 1-tap 4-button mini-strip keeps the driver inside Google Maps.
   - *Question for reviewers*: What `WindowManager.LayoutParams` flags (`FLAG_NOT_FOCUSABLE`, touch passthrough outside bounds, collision avoidance with Android Auto's top-left turn card and bottom nav rail) are essential so the pill never steals focus from Android Auto or blocks turn-by-turn banners?
8. **Bidirectional Car Link v2 Conflict Resolution (`[F-07]`)**:
   - *Gemini's stance*: Last-writer-wins with monotonic `updatedAtWallMs` + append-only UUID deduplication for fuel fill-ups, service events, and `RoadMemory` hazard pins.
   - *Question for reviewers*: Head-unit wall clocks on cheap Chinese units frequently boot with stale RTC time (`1970` or `2020`) until GPS/Wi-Fi NTP locks! How should conflict resolution guard against skewed head-unit wall-clock timestamps overwriting newer phone edits?
