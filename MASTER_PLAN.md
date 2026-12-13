# Honda Amaze Smart Co-Pilot — Master Implementation Plan

A phased, step-by-step master roadmap for building and deploying the **Honda Amaze (2013 1.2L i-VTEC Manual) Smart Telemetry & Audio Co-Pilot**.

This plan follows the conclusions of [**IDEA_REVIEW_AND_SHORTLIST.md**](IDEA_REVIEW_AND_SHORTLIST.md): the co-pilot is an **ignition-on system**, the foundation (data rate, logging, correct incline math) comes first, and the features with the most value need **almost no new hardware**: the ELM327, the MPU-6050, the head unit's GPS and memory over time.

---

## Shopping List

> **Wireless use:** the ESP32 uses only Bluetooth Classic, for the ELM327. Its BLE and Wi-Fi stay off; the head unit link is the USB cable.

### Group 1: Already in hand — use now
| Item | Used for |
| :--- | :--- |
| **ESP32 DevKit V1 (30-pin)** | The brain: reads the car, runs every feature, drives the OLED. Board label `Dxx` = GPIO xx, `RX2` = GPIO 16, `TX2` = GPIO 17. |
| **Mini ELM327 (with the pin 16 battery-drain fix)** | Engine data: RPM, speed, coolant, load, throttle, fault codes. |
| **Android head unit + speakers** | Powers the ESP32 over USB, on-screen display, voice alerts (once the app exists). Its own physical knobs handle volume. |
| **I2C OLED (0.96"/1.3")** | Gear, coolant and voltage in the instrument binnacle. |
| **MPU-6050** | Incline, hill rollback, speed breakers, clutch and brake calculations. |
| **NPN transistors + resistors** | One NPN for the handbrake reader (Group 3). |

### Group 2: Buy now (~₹1,000)
| Item | Approx. Cost | Used for |
| :--- | :---: | :--- |
| **10m Flat Shielded Bare Copper CAT6 Cable** | ~₹279 | All cable runs (zip-tie 2–3 cm from every solder joint; flat CAT6 is often solid-core). |
| **Mini Add-A-Circuit Fuse Tap + 2A Fuse** | ~₹100 | ELM327 power from fuse 13 (accessory socket, 15A). |
| **Heat-Shrink Tubing, Cloth Tape & Zip Ties** | ~₹80 | Strain relief, rattle-free routing. |
| **Digital Multimeter** | ~₹300 | Every check before cutting or tapping a wire (including the fuse 13 crank test). |
| **Data-Capable USB Cable** | ~₹100 | ESP32 to head unit (many cheap cables are charge-only). |
| **Thin 3M VHB Tape** | ~₹80 | Rigid MPU-6050 mount (foam tape shifts in heat). |
| **Small Plastic Project Box** | ~₹60 | ESP32 enclosure behind the glovebox. |
| **5V Active Buzzer** (+ an NPN and 1 kΩ in hand) | ~₹20 | Local beep for critical (P1) alarms on `D26` — works before the app exists and if it crashes. Must be *active* (beeps on DC), not passive. |

### Group 3: Later — once Phases 1–2 work in the car
| Item | Approx. Cost | Used for |
| :--- | :---: | :--- |
| **3x DS18B20 Waterproof Probes + one 4.7 kΩ resistor** | ~₹245 | AC vent, outside and cabin temperature on one pin (`D18`); AC health check. Assign roles with `ds_list` / `ds_role`. |
| **47 kΩ resistor** (+ an NPN in hand) | ~₹2 | Handbrake-on alarm, reading the existing handbrake switch wire. |
| **`INA226` module** *or* **BLE battery monitor (BM2/BM6-type)** | ~₹120 / ~₹1,500 | Battery health at every engine start. **Only if needed:** first measure fuse 13 while cranking. If it stays live and the ESP32 survives, the ELM327 itself can catch the crank dip (firmware change) and neither is needed. If it drops to 0V, choose the INA226 (if the ESP32 survives the crank) or the BLE monitor. Buy the INA226 as a **module**, not the bare `INA226AIDGSR` VSSOP-10 chip. |
| **OBD Male-to-Female Extension + 1A Inline Fuse Holder** | ~₹250 | Permanent 12V feed for the INA226 (wire 16). Also lets you skip opening the ELM327. |

### Group 4: Optional experiment
| Item | Approx. Cost | Used for |
| :--- | :---: | :--- |
| **SN65HVD230 CAN Transceiver** | ~₹120 | Read-only listening to the car's own broadcasts (Phase 6). Might reveal ABS wheel speeds for a free low-tyre warning. Needs the OBD extension. |

### Not buying / not using
* **In hand, not used:** VL53L0X, RCWL-0516 radar, 433 MHz module.
* **Dropped:** EC11 knob (the head unit has physical knobs), BLE TPMS sensors (too expensive; check pressures every two weeks instead), IR thermometer (brake-heat estimate stays uncalibrated), A3144 Hall sensors, BH1750, footwell LED strip.

---

## Roadmap Overview & Dependency Flow

```mermaid
flowchart TD
    P0["Phase 0: Bench Validation & Safe Power\n(ELM327 ACC Mod + I2C Desk Test + Crank Survival Test)"]
    P1["Phase 1: Data Foundation\n(PID Discovery + Fast ELM327 Scheduler + Logger & Replay + Corrected Grade)"]
    P2["Phase 2: In-Car MVP & Daily Wins\n(OLED + Gear + Floating Pill + Audio Engine + Lugging + Fan Check + Knob)"]
    P3["Phase 3: Engine Doctor\n(Codes in Plain Language + Misfire Counters + Fuel-Trim & Thermostat Trends)"]
    P4["Phase 4: Memory Features\n(Speed-Breaker Memory + Clutch Heat Meter + Ghat Descent Coach)"]
    P5["Phase 5: Small Purchases\n(DS18B20 Temps + Battery Health + Cheap Wins)"]
    P6["Phase 6: Experimental\n(Listen-Only CAN + Low-Speed Radar + Cabin Air Balance)"]

    P0 --> P1 --> P2 --> P3 --> P4 --> P5 --> P6
```

---

## Phase 0: Bench Validation & Safe Power (Day 1 — Desk Setup)
> **Goal:** Validate in-hand components on the bench and remove battery-drain risk before installing anything.  
> **Parts Required:** ESP32, Mini ELM327, I2C OLED, MPU-6050, NPN/PNP transistors, USB cable, breadboard.  
> **Estimated Time:** 2 – 3 hours.  
> 🛠️ **Step-by-Step Execution Manual (Phase 0 & Phase 1):** Follow [**PHASE_1_EXECUTION_GUIDE.md**](PHASE_1_EXECUTION_GUIDE.md) for the start-to-end bench, wiring, and in-car execution checklist.

### Tasks & Milestones:
- [ ] **0.1 Apply the ELM327 Battery Drain Fix:**
  - Follow [**ELM327_BATTERY_DRAIN_FIX.md**](ELM327_BATTERY_DRAIN_FIX.md) (Pin 16 to switched ACC).
  - Wiring diagram, pin 16 orientation and multimeter checks: [**PHASE_1_EXECUTION_GUIDE.md**](PHASE_1_EXECUTION_GUIDE.md) (Complete Wiring Diagram & Step 1.1).
  - *Verification:* 0.00 mA with ACC disconnected; normal boot on +12V.
- [ ] **0.2 Validate the Shared I2C Bus (Flat Shielded CAT6 Rules):**
  - Wire `I2C OLED (0x3C)` and `MPU-6050 (0x68)` to `GPIO 21 (SDA)` / `GPIO 22 (SCL)` at `3.3V` and confirm both addresses with an I2C scanner.
  - Use the flat shielded 100% bare copper CAT6 cable with `SDA` (`Blue` + `GND`) and `SCL` (`Orange` + `3.3V`) on **separate twisted pairs**, ground the foil shield at the **ESP32 end only**, run `Wire.setClock(100000);`, and add heat-shrink strain relief over soldered joints.
- [ ] **0.3 Crank Survival Test (in the car):**
  - Power the ESP32 from the head unit's USB and log `millis()` to the OLED across an engine start.
  - If it survives cranking without resetting, an `INA226` module's `VBUS` pin inside the cabin can track starter cranking voltage dips (`<9.5V` = dying 35Ah battery) and alternator voltage (`13.8–14.4V`). If it resets (ACC cut during `START`), use an always-on BLE battery monitor in Phase 5 instead.
- [ ] **0.4 Confirm the Design Boundary:**
  - The ESP32 is off whenever the car is parked. No parked features (sentry, bump alerts, welcome lights, anti-ding) are in scope. See Part 1 of [**IDEA_REVIEW_AND_SHORTLIST.md**](IDEA_REVIEW_AND_SHORTLIST.md).

---

## Phase 1: Data Foundation (Weekend 1)
> **Goal:** Know exactly what the ECU supports, get the fastest possible data out of the ELM327, record real drives, and compute the road grade correctly. Every later feature is an algorithm over this data.  
> **Parts Required:** ESP32, modified ELM327, MPU-6050, Android head unit.  
> **Estimated Time:** 1 – 2 weekends.  
> 🛠️ **Step-by-Step Execution Manual:** See Stages 4–7 of [**PHASE_1_EXECUTION_GUIDE.md**](PHASE_1_EXECUTION_GUIDE.md) for BT pairing, ECU discovery, 200 Hz IMU + OBD logging, and gear/grade calibration.

### Tasks & Milestones:
- [ ] **1.1 ESP32 $\leftrightarrow$ ELM327 Bluetooth Link:**
  - `BluetoothSerial` (Classic SPP master) on ESP32 Core 0; auto-connect by MAC address, PIN `1234` or `0000`.
- [ ] **1.2 ECU Capability Discovery:**
  - Send and save the answers to: `ATDP`, `ATRV`, `0100`, `0120`, `0140` (supported PIDs), `0600` (Mode 06 self-test support), `03` / `07` (stored / pending codes).
  - Note whether PID `10` (MAF) is supported; if not, fuel flow is estimated by speed-density (MAP, IAT, RPM).
- [ ] **1.3 Two-Lane ELM327 Scheduler:**
  - **Fast lane (every cycle):** RPM `0C`, speed `0D`, throttle `11`, load `04`.
  - **Slow lane:** coolant `05`, IAT `0F`, MAP `0B` once a second; fuel trims `06`/`07` every few seconds; voltage via `ATRV`.
  - Append the response count (`010C1` instead of `010C`) so the ELM327 returns without waiting for its timeout.
  - Test multi-PID requests (`010C0D1104`); use them if the clone and ECU support them.
  - *Target:* measure and record the real fast-lane update rate (expect roughly 5–20 replies per second in total).
- [ ] **1.4 Logger & Replay Harness:**
  - Record raw OBD values, MPU-6050 data (~200 Hz from its FIFO) and head-unit GPS, all timestamped, to the head unit's storage.
  - Log a week of normal driving, then develop every algorithm at the desk by replaying these logs.
- [ ] **1.5 Corrected Road Grade:**
  - Compute grade from the accelerometer minus the car's real acceleration from OBD speed:
    $$\theta_{\text{road}} = \arcsin\left(\frac{f_x - \dot v}{g}\right) - \varphi_{\text{mount}}$$
  - Self-calibrate $\varphi_{\text{mount}}$ as the distance-weighted average of $(f_x - \dot v)/g$ over round trips (net climb is zero).
  - Keep $m \cdot f_x$ available as a signal: it is the net non-gravity force on the car, reused by Phase 4.
- [ ] **1.6 Gear Calibration:**
  - Log $R = \frac{\text{RPM}}{\text{Speed}}$ across all 5 gears (expected bands: 1st 125–145, 2nd 68–78, 3rd 45–52, 4th 34–39, 5th 27–31).
  - Trust the gear only above ~10 km/h (OBD speed is whole km/h). Gear bands never need recalibrating for tyre wear: RPM ÷ OBD speed depends only on the gear ratios. Tyre wear changes *true* speed and distance instead, which `speed_cal` corrects (GPS ÷ OBD speed on a steady cruise; see [PROTOCOL.md](PROTOCOL.md) §3).

---

## Phase 2: In-Car MVP & Daily Wins (Weekend 2–3)
> **Goal:** Gear and coolant always visible, a floating pill over Android Auto, a quiet and disciplined audio coach, and the overheat early warning.  
> **Parts Required:** ESP32, I2C OLED, Android head unit.  
> **Estimated Time:** 2 weekends.

### Tasks & Milestones:
- [ ] **2.1 Steering-Column OLED:**
  - Mount in the instrument binnacle (no windshield reflection: unreadable in daylight).
  - Giant gear (`1–5`, `N`), numeric coolant (`°C`), voltage. Shift the image by a pixel occasionally to avoid burn-in.
- [ ] **2.2 USB Serial Telemetry & Companion Service:**
  - Lines over USB at `921600` baud per [**PROTOCOL.md**](PROTOCOL.md); fields are sent at the rate they really update, never repeated stale values.
  - **Full app implementation plan (UI/UX, performance budget for a 2 GB head unit, phases):** [**ANDROID_APP_PLAN.md**](ANDROID_APP_PLAN.md).
  - Kotlin service with `usb-serial-for-android`; start on `USB_DEVICE_ATTACHED` (many head units resume from sleep instead of rebooting, so `BOOT_COMPLETED` alone is unreliable).
- [ ] **2.3 Floating Telemetry Pill Over Android Auto:**
  - `TYPE_APPLICATION_OVERLAY`: `[ 3rd Gear | 88°C | 17.2 km/L | +1° ]`.
- [ ] **2.4 Audio Engine with a Strict Cue Budget:**
  - Audio focus ducking, `SoundPool` chimes, offline Indian-English `TextToSpeech`, priority queue and debounce as specified.
  - **Audible:** lugging downshift warning, cold-engine rev guard, overheat warnings.
  - **Visual only:** eco-upshift arrow (an audio nag gets the whole system muted).
  - **Removed:** "engine at optimal temperature" chime (the factory blue `C` lamp already does this).
  - Shift/redline beep only with RPM prediction (current RPM + rate × latency).
- [ ] **2.5 Overheat Early Warning (learned fan check):**
  - Learn the idle sawtooth of coolant temperature (e.g. 92 → 97 → 92°C) over the first weeks.
  - Stationary, above learned peak +3°C and still rising → *"Radiator fan may not be running."*
  - Rising at highway speed → *"Pull over safely and switch off."*
  - Spoken mitigation: *"AC off, heater full hot, blower full."*
- [ ] ~~**2.6 Tactile Control Knob:**~~ **Skipped** — the head unit has physical volume knobs. The knob code has been removed from `main.cpp`, freeing pins `D32`, `D33`, `D25`, `D26`, `D13`, `D23`, `RX2` and `TX2`. The spoken status summary moves to a button in the app, and OLED pages switch with `{"cmd":"oled_page","page":0-2}`.
  - *(Original plan)* EC11 encoder + push switch + 1 button beside the gear lever.
  - ESP32 drives 3–4 NPN transistors with different resistors onto the head unit's steering-wheel-control `KEY1` wire; teach them in the head unit's steering-key learning menu.
  - Rotate = volume, press = mute/pause, double-press = next track, long-press = spoken status summary.
- [ ] **2.7 Speed-Sensitive Volume:**
  - Raise volume with speed; treat any manual change as a new offset so it never fights the driver.
- [ ] **2.8 Battery Voltage Baseline:**
  - Log a week of normal charging voltage before setting alarms: Hondas of this era can lower alternator voltage to save fuel, so 12.6–13.2V while cruising may be normal.
- [ ] **2.9 Local P1 Buzzer (firmware done):**
  - 5V active buzzer from `VIN` through an NPN on `D26` (Circuit 1, 1 kΩ base). A 60 ms chirp at boot confirms the wiring.
  - Beeps only for P1 events, with a distinct pattern each (rollback pips, overheat long tones, handbrake double, brake-heat triple). P2/P3 never beep.
  - Silent while the app sends `{"cmd":"heartbeat"}` every ~3 s, so alarms aren't doubled; takes over again if heartbeats stop for 10 s.
- [ ] **2.10 Message Format:** build the app strictly against [**PROTOCOL.md**](PROTOCOL.md).

---

## Phase 3: Engine Doctor (Weekend 4)
> **Goal:** The car notices when it drifts from its own normal, and explains codes in plain language.  
> **Parts Required:** None.  
> **Estimated Time:** 1 weekend.

### Tasks & Milestones:
- [ ] **3.1 Codes in Plain Language:**
  - Read stored (`03`), pending (`07`) and freeze-frame (`02`) data at every key-on; announce new pending codes with likely causes and a next step.
  - Save freeze frames before any clear (`04`); require a long press to clear.
- [ ] **3.2 Per-Cylinder Misfire Counters (if `0600` shows support):**
  - Track Mode 06 MIDs `A2`–`A5` per drive; warn when one cylinder's count trends up.
- [ ] **3.3 Fuel-Trim Fingerprint:**
  - Daily: long + short-term trims at warm idle and at steady 60–80 km/h.
  - Lean at idle only → vacuum leak; lean everywhere → fuel delivery / MAP; drifting rich → injector / O2 sensor. Flag a ~5% move of the 7-day average from baseline.
- [ ] **3.4 Thermostat Check:**
  - Log warm-up time to 80°C against outside temperature; flag slow warm-up or highway temperature sag.
- [ ] **3.5 ELM327 Pass-Through:**
  - When the ESP32 is on the head unit's Wi-Fi, expose a TCP port bridging to the ELM327 (pausing own polling) so Car Scanner / Torque work without unpairing.

---

## Phase 4: Memory Features (Weekends 5–7)
> **Goal:** Features that learn your roads and habits — built and tuned on Phase 1 replays.  
> **Parts Required:** None (optional ₹30 linear Hall sensor + magnet for the clutch pedal).  
> **Estimated Time:** 3 weekends.

### Tasks & Milestones:
- [ ] **4.1 Speed-Breaker & Pothole Memory:**
  - Detect breakers by the double vertical hit spaced *wheelbase ÷ speed* (2.405 m); potholes by a one-sided roll spike; scrapes by a high-frequency burst.
  - Geotag with head-unit GPS; cluster within ~15 m and ±30° heading; confidence grows on repeat hits and decays on clean passes; speed-adaptive thresholds.
  - Warn ~5 s ahead only if faster than the speed you previously crossed it comfortably; *"Scraper ahead — crawl"* for scrape-marked ones.
- [ ] **4.2 Clutch Heat Meter:**
  - Slip speed = engine RPM − wheel-implied RPM for the gear identified after lock-up (computed retroactively).
  - Clutch torque from tyre force $m f_x + F_{\text{roll}} + F_{\text{drag}}$ × wheel radius ÷ overall ratio.
  - Report kJ per km, per-trip totals and the geotagged places that heat the clutch most.
  - Worn-clutch check: ratio creeping 3–5% above its band at full throttle in a locked gear.
  - *Optional:* SS49E linear Hall + magnet on the pedal arm for clutch-riding alerts and clean neutral detection. **No firmware yet**; the clutch meter works without it.
- [ ] **4.3 Ghat Descent Coach:**
  - **v1:** grade below −4% for 30+ s + throttle 0 + frequent braking + neutral or 4th/5th → *"Use 3rd gear."*
  - **v2:** brake power from $-m f_x$ minus drag, rolling and estimated engine braking → thermal model → brake heat index (60% lower gear, 80% pull over). Calibrate once with an IR thermometer.
  - After a hot descent: leave the car in gear rather than pulling the handbrake hard on hot drums.
- [ ] **4.4 Hill-Start Rollback Alarm:**
  - Rollback detection with the corrected grade; no RPM-based stall predictor (too slow at ELM327 rates).

---

## Phase 5: Small Purchases & Cheap Wins (When Budget Allows)
> **Goal:** Add the few things worth buying, plus ₹0–₹100 improvements.  
> **Parts to Source:** See Group 3 of the Shopping List: 3x DS18B20 + 4.7 kΩ, 47 kΩ resistor, and (only if needed) `INA226` module or BLE battery monitor with an OBD extension + 1A fuse holder.

### Tasks & Milestones:
- [ ] ~~**5.1 Tyre Slow-Leak Detection:**~~ **Skipped** — BLE TPMS sensors are too expensive. Check tyre pressures cold every two weeks; a free alternative may come from ABS wheel speeds if the Phase 6.1 CAN experiment finds them.
  - *(Original plan)* The head unit app scans and decodes the sensors' BLE broadcasts (keeps the ESP32 radio free); choose a model with an open-source decoder.
  - Compare each tyre with the average of the other three; > ~1 psi/day drift = slow puncture; several psi/min while driving = P1 alert.
- [ ] **5.2 Battery Health (Cabin-Only `INA226` `VBUS` or BLE Battery Monitor — Skip the 100A Shunt):**
  - **Skip the 100A under-hood shunt:** installing it means unbolting and extending the thick negative battery cable under the hood, and a 100A shunt saturates on starter inrush anyway.
  - **Option A (`INA226` `VBUS` pin inside the cabin, if Phase 0.3 survives cranking):** wire only the `INA226` module's `VBUS` pin inside the cabin to track starter cranking voltage dip (`<9.5V` = dying 35Ah battery) and alternator voltage (`13.8–14.4V`) with zero heavy-cable work.
  - **Option B (BLE battery monitor, BM2/BM6-style, if ACC cuts during cranking):** always-on monitor records crank dips and overnight drain; the app reads its history over BLE at each start and shows trends.
- [ ] **5.3 Fuel Cost & Fuel-Cut Coaching:**
  - Speed-density fuel estimate corrected by 2–3 full-tank fill-ups → ₹ per trip / ₹ per km.
  - "Fuel cut" indicator while engine braking in gear (`0103` decel fuel cut).
- [ ] **5.4 Usage-Based Service Reminders:** engine hours, idle hours, cold starts, short trips.
- [ ] **5.5 Handbrake-On Alarm:** read the existing handbrake switch wire with Circuit 2 of [**WIRING_AND_CONNECTIONS.md**](WIRING_AND_CONNECTIONS.md), using a 47–100 kΩ series resistor so the `BRAKE` lamp doesn't glow. A broken wire reads as "engaged": after 3 alarms + 60 s above 20 km/h the firmware raises one `HANDBRAKE_SENSOR_FAULT` and mutes the alarm until the pin reads released (or next boot).
- [ ] **5.6 AC Health, Outside & Cabin Temperature (3x DS18B20 on `D18`):**
  - **Vent probe:** between the centre AC vent slats. **Cabin probe:** shaded, out of the AC airflow (under the passenger seat edge or low on the console side). **Outside probe:** behind the lower front grille, away from the radiator.
  - AC health: while the vent is ≥4°C below the cabin for 5 minutes, a vent above 14°C with the cabin above 27°C triggers *"AC is not cooling well."*
  - Outside probe updated only above ~30 km/h. Assign probe roles once with `{"cmd":"ds_list"}` and `{"cmd":"ds_role","role":"cabin","idx":2}`.
- [ ] **5.7 Fatigue Reminder:** suggest a break after ~2 hours of continuous driving or any driving between 1 and 5 AM.
- [ ] **5.8 Virtual Dyno Trend:** log wheel power during natural full-throttle moments in 2nd/3rd; flag an 8–10% drop over months.
- [ ] ~~**5.9 Home Gate on Arrival (433 MHz):**~~ **Skipped, no firmware.** Only worth revisiting if the gate remote is fixed-code.

---

## Phase 6: Experimental (Only After Everything Above Works)
> **Goal:** Explore upgrades whose feasibility is unknown until tested on this car.

### Tasks & Milestones:
- [ ] **6.1 Listen-Only CAN (`SN65HVD230` + ESP32 TWAI):**
  - `TWAI_MODE_LISTEN_ONLY` on OBD pins 6/14; **remove the breakout's 120 Ω terminator**.
  - Log the bus for an evening; if broadcast frames exist, decode 50–100 Hz data. If ABS wheel speeds appear, prototype indirect TPMS.
- [ ] **6.2 Low-Speed Left-Side Squeeze Guard (`HLK-LD2450`):**
  - Test through the bumper below 10 km/h only. Fit a ₹150 convex blind-spot mirror first.
- [ ] **6.3 Cabin Air Balance (`SCD40` + `PMS5003`):**
  - Recirculation off when CO₂ rises, on when PM2.5 rises. Mount low, away from dashboard heat.

---

## Removed from the Plan

Dropped after the feasibility review (reasons in Part 5 of [**IDEA_REVIEW_AND_SHORTLIST.md**](IDEA_REVIEW_AND_SHORTLIST.md)): active engine sound, rev-match harmony, VL53L0X air gestures and scraper guard, RCWL-0516 bumper radars, TF-Luna collision LiDAR, parked sentry / bump alerts / welcome fade / door anti-ding, dual-IMU engine-mount analysis, oil pressure transducer, BH1750, reverse-gear Hall sensor, second OLED and I2C multiplexer, smartwatch screen salvage. Buy off the shelf instead: parking sensors, GPS tracker, dashcam.

---

## Verification & Acceptance Checklist

| Phase | Core Deliverable | Acceptance Test |
| :---: | :--- | :--- |
| **Phase 0** | Safe Power | ELM327 draw is **0.00 mA** with the key out; crank survival result recorded. |
| **Phase 1** | Data Foundation | Supported-PID list saved; fast-lane rate measured; a week of drives logged and replayable; grade reads ~0° while accelerating on a flat road. |
| **Phase 2** | In-Car MVP | Gear and coolant correct while driving; *"Downshift to 2nd"* plays with music ducked when lugging; simulated fan failure on a replay triggers the fan warning. |
| **Phase 3** | Engine Doctor | A pending code is announced at key-on in plain language; fuel-trim fingerprint logged daily. |
| **Phase 4** | Memory Features | A known breaker on your commute is announced ~5 s ahead; per-trip clutch kJ reported; descent coach fires on a replayed ghat log. |
| **Phase 5** | Purchases & Wins | Vent, outside and cabin temperatures read correctly with roles assigned; handbrake alarm fires when driving with it up; battery crank result recorded (or the free shop test chosen). |
| **Phase 6** | Experimental | Go / no-go decision recorded for each experiment. |
