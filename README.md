# Honda Amaze (2013 1.2L i-VTEC Manual) — Smart Telemetry & Audio Co-Pilot

An intelligent, sensor-fused automotive co-pilot designed specifically for the **1st-Gen Honda Amaze (2013 Petrol Manual, L12B3 1.2L i-VTEC)**, bridging **OBD2 engine telemetry**, **inertial/optical/radar cabin sensors**, a dedicated **HUD OLED**, and the **aftermarket Android Head Unit + Car Speakers**.

> 🚀 **Phase-Wise Master Implementation Plan:** See [**MASTER_PLAN.md**](MASTER_PLAN.md) for the chronologically ordered master roadmap from bench testing to in-car MVP and high-end expansions.
> 🛠️ **Phase 0 & Phase 1 Step-by-Step Execution Guide:** See [**PHASE_1_EXECUTION_GUIDE.md**](PHASE_1_EXECUTION_GUIDE.md) for the bench-to-car checklist, flat CAT6 wiring diagrams, crank test, ECU discovery, and calibration steps.
> 📌 **Full Wiring, Bluetooth, Wi-Fi & Android Auto Connection Guide:** See [**WIRING_AND_CONNECTIONS.md**](WIRING_AND_CONNECTIONS.md) for the exact pairing matrix and pin-by-pin circuits.
> 🔬 **External Sensor Physics, Multi-Sensor Arrays & New Sensor Ideas:** See [**SENSOR_ASSESSMENT_AND_EXPANSION.md**](SENSOR_ASSESSMENT_AND_EXPANSION.md) for the engineering evaluation of external `VL53L0X` ranging, multi-sensor setups, and recommended automotive upgrades.
> 📊 **Deep Research & Sensor Justification Matrix:** See [**SENSORS_RESEARCH_AND_JUSTIFICATION.md**](SENSORS_RESEARCH_AND_JUSTIFICATION.md) for the complete engineering breakdown, real-world utility justifications, costs, and 3-stage implementation plan.
> 🎨 **App UI / UX Spec (light theme):** See [**ANDROID_UI_SPEC.md**](ANDROID_UI_SPEC.md) and the mockup [`diagrams/app_ui_mockup.svg`](diagrams/app_ui_mockup.svg).
> 📱 **Android Head-Unit App Plan:** See [**ANDROID_APP_PLAN.md**](ANDROID_APP_PLAN.md) for the lightweight companion app (dashboard, floating pill, voice alerts, logging, road memory) and the two firmware changes it needs.
> 📡 **Serial Protocol (ESP32 ↔ Head Unit):** See [**PROTOCOL.md**](PROTOCOL.md), the single reference for every message, command and setting the firmware uses.
> 📱 **Car Link (Head Unit ↔ Ubiverse phone app):** See [**CARLINK.md**](CARLINK.md): pairing, TLS, the sync journal and the shared test fixtures in [`carlink-fixtures/`](carlink-fixtures/).
> 🔊 **Audio Event Engine & Protocol:** See [**AUDIO_EVENT_ENGINE_ARCHITECTURE.md**](AUDIO_EVENT_ENGINE_ARCHITECTURE.md) for the real-time JSON protocol, audio ducking flow, priority queuing, and code blueprints.
> 🔋 **ELM327 Battery Drain Fix (1-Wire ACC Reroute):** See [**ELM327_BATTERY_DRAIN_FIX.md**](ELM327_BATTERY_DRAIN_FIX.md) for the step-by-step guide to stop the OBD2 adapter from draining the 35Ah car battery when parked.
> 🧭 **Idea Review & Shortlist:** See [**IDEA_REVIEW_AND_SHORTLIST.md**](IDEA_REVIEW_AND_SHORTLIST.md) for a feasibility check of every idea in this repo, three design problems to fix first, and the seven features most worth building.

---

## 1. Vehicle Profile & Why This Project Exists

The 2013 Honda Amaze 1.2L i-VTEC Manual is mechanically reliable and rev-happy, but its factory electronics leave several major blind spots:
1. **No Coolant Temperature Gauge:** Only a blue cold lamp (`C`) and a red overheat warning lamp (`H`). By the time `H` illuminates in bumper-to-bumper traffic, coolant is already $>112^\circ\text{C}$.
2. **No Gear Position Indicator or Context-Aware Shift Coach:** It is a 5-speed manual with only a basic vacuum/throttle-based green `ECO` light, offering no real-time gear display, lugging warning, or incline-aware shift coaching.
3. **No Hill-Start Assist (HSA) or Rollback Alert:** On steep flyovers or basement ramps, the car rolls backward while transitioning from brake to clutch/throttle.
4. **No Speed-Sensitive Volume or Physical Media Ergonomics:** Aftermarket Android touchscreens require taking eyes off the road to tap small volume/track icons.
5. **Small 35Ah Battery:** Vulnerable to parasitic drain or weak-cranking surprises without live voltage/alternator monitoring.

---

## 2. Available Hardware Inventory

| Component | Interface | Role in the Car |
| :--- | :--- | :--- |
| **ESP32 (Dual-Core, BT Classic + BLE + Wi-Fi)** | Central MCU | Connects to ELM327 via Bluetooth Classic (`SPP`), reads all wired sensors at 50–100 Hz, drives the HUD OLED, and streams JSON telemetry to the Android Head Unit via USB Serial / Wi-Fi / BLE. |
| **Aftermarket Android Head Unit + Car Speakers** | USB / Wi-Fi / BLE | Displays full-screen telemetry dashboards or floating overlay widgets over Google Maps, and plays **spatial audio chimes, voice cues, and synthesized shift tones** through the car's speakers (with automatic music ducking). |
| **Mini ELM327 Bluetooth OBD2** | OBD2 CAN (ISO 15765-4 11-bit 500k) | Provides live Engine `RPM`, `Vehicle Speed (VSS)`, `Calculated Engine Load (%)`, `Absolute Throttle Position (%)`, `Coolant Temp (ECT)`, `Intake Air Temp (IAT)`, and `Battery Voltage`. |
| **MPU-6050 (3-Axis Accel + 3-Axis Gyro)** | I2C (`0x68`) | Measures **road incline/pitch angle ($\theta$)**, lateral/longitudinal G-forces, rollback motion on hills, and pothole/parked-impact shocks. |
| **VL53L0X (Laser Time-of-Flight Sensor)** | I2C (`0x29`) | **Option A:** Mounted under the Android bezel for **touchless air-gesture media/screen control**.<br>**Option B:** Mounted in the dark footwell pointing at the **clutch pedal arm** ($50\text{--}220\text{ mm}$) to measure exact clutch travel ($0\text{--}100\%$). |
| **I2C Compatible OLED (0.96" / 1.3")** | I2C (`0x3C`) | Dedicated eyes-up **Steering Column Pod or Windshield HUD** (shows Gear, Coolant Temp, and Hill Hold status even when the Android screen is full-screen on Google Maps). |
| **Fire-Boltt Smartwatch Screen** | SPI / FPC Ribbon | Optional secondary round/square color gauge (if driven by `ST7789` / `GC9A01` SPI controller via an FPC breakout adapter). |
| **Microwave Radar Human Body Sensor** | Digital GPIO | Sees through plastic dashboard trim & works at $45^\circ\text{C}+$ cabin heat (unlike PIR). Detects driver entry, cabin occupancy, and parked window prowlers. |
| **433 MHz RF Module (TX/RX)** | Digital GPIO | Triggers home driveway/gate automation on arrival, or sends a long-range parked intrusion/bump alert to a receiver inside the house. |
| **NPN & PNP Transistors** | Analog/Digital GPIO | Safe 12V-to-3.3V automotive signal isolation (ignition/door sense) and PWM low-side/high-side switching for a 12V piezo buzzer or footwell ambient LEDs. |

---

## 3. Master System Architecture

Many aftermarket Android head units have locked-down Bluetooth stacks that struggle to maintain high-speed ELM327 OBD2 polling while keeping your phone connected for calls and music.

**Solution — The ESP32 Telemetry Bridge:**
1. The **ESP32** handles the Bluetooth Classic (`SPP`) connection directly to the **Mini ELM327**.
2. The **ESP32** fuses OBD2 engine data with the wired **MPU-6050**, **VL53L0X**, and **Microwave Radar**.
3. The **ESP32** plugs directly into one of the **Android Head Unit's rear USB ports** (or connects via local Wi-Fi WebSocket / BLE). This both **powers the ESP32 safely on Ignition ACC** and gives the Android screen a rock-solid, zero-latency data stream!

```mermaid
flowchart TB
    subgraph Car_CAN ["2013 Honda Amaze OBD2 Port"]
        ELM["Mini ELM327 Bluetooth\n(ISO 15765-4 CAN)"]
    end

    subgraph ESP32_Hub ["ESP32 Telemetry & Sensor Hub"]
        ESP["ESP32 Microcontroller\n(Gear & Shift Math Engine)"]
        subgraph I2C_Bus ["Shared I2C Bus (SDA: GPIO 21, SCL: GPIO 22)"]
            MPU["MPU-6050 (0x68)\nRoad Pitch / Incline & G-Force"]
            TOF["VL53L0X (0x29)\nAir Gestures OR Clutch Travel"]
            OLED["I2C OLED (0x3C)\nSteering Column HUD"]
        end
        RADAR["Microwave Radar\n(Hidden Behind Dash Trim)"]
        RF["433 MHz RF TX\n(Home Gate / Sentry Alert)"]
        TRANS["NPN/PNP Transistor Stage\n(Footwell LEDs / Alert Buzzer)"]
    end

    subgraph Android_System ["Aftermarket Android Head Unit & Audio"]
        AND["Android Head Unit\n(Companion App / Floating Overlay / Web Dashboard)"]
        SPK["Car 4-Channel Speakers\n(Audio Ducking + Spatial Shift Chimes + Voice)"]
    end

    ELM -. "Bluetooth Classic (SPP)" .-> ESP
    ESP === I2C_Bus
    RADAR -->|"GPIO 27"| ESP
    ESP -->|"GPIO 25"| RF
    ESP -->|"GPIO 26 (PWM)"| TRANS
    ESP <== "USB Serial OR Wi-Fi WebSocket" ==> AND
    AND ==>|"AudioFocus Ducking + Stereo Pan"| SPK
```

---

## 4. Acoustic Gear-Shift Coach & Android Speaker Integration

### Can the Android Screen Display Data & Play Gear-Correction Sounds on the Car Speakers?
**Yes—and it can do so far better than factory cars.**

Factory gear shift indicators only look at `RPM`, which makes them useless on flyovers or during overtakes (telling you to upshift into 5th gear while climbing a hill!). Because our system combines **OBD2 (`RPM`, `Speed`, `Engine Load %`, `Throttle %`)** + **MPU-6050 (`Road Pitch Angle`)**, it knows the exact physical load on the **1.2L i-VTEC (`L12B3`)** engine.

### Step 1: Real-Time Gear Calculation (No Gearbox Sensors Needed)
When the clutch is engaged and `Speed > 3 km/h`, the ESP32 computes the transmission ratio proxy:
$$R = \frac{\text{RPM}}{\text{Speed (km/h)}}$$

For the 2013 Honda Amaze 1.2L Petrol Manual (5-Speed), each gear has a distinct $R$ band (with $\pm 8\%$ tolerance):

| Gear | Typical $\text{RPM} / \text{km/h}$ Ratio ($R$) | Speed at $2000\text{ RPM}$ | Speed at $3000\text{ RPM}$ |
| :---: | :---: | :---: | :---: |
| **1st** | $\sim 125 - 145$ | $15\text{ km/h}$ | $22\text{ km/h}$ |
| **2nd** | $\sim 68 - 78$ | $28\text{ km/h}$ | $42\text{ km/h}$ |
| **3rd** | $\sim 45 - 52$ | $42\text{ km/h}$ | $63\text{ km/h}$ |
| **4th** | $\sim 34 - 39$ | $56\text{ km/h}$ | $84\text{ km/h}$ |
| **5th** | $\sim 27 - 31$ | $70\text{ km/h}$ | $105\text{ km/h}$ |
| **Neutral / Clutch In** | $R$ diverges from fixed bands | — | — |

*(Note: A 2-minute calibration wizard in the ESP32 code learns your exact tire-size ratios automatically.)*

### Step 2: Context-Aware Shift States & Speaker Audio Cues
On the Android Head Unit, the companion app uses `AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`. Whenever a shift cue plays, **Spotify/YouTube/FM volume smoothly dips by 40% for 0.8 seconds**, plays the synthesized chime over the car speakers, and restores the music.

| Driving Condition | Sensor Logic (`OBD2` + `MPU-6050`) | What is Happening | Speaker Audio Cue & Display Action |
| :--- | :--- | :--- | :--- |
| **1. Engine Lugging (Urgent Downshift)** | `Gear >= 3` **AND** `RPM < 1450` **AND** (`Engine Load > 65%` **OR** `Throttle > 35%` **OR** `Incline > +3.5°`) for $> 1.2\text{ s}$ | You are in too high a gear (e.g., 3rd/4th gear after a speed breaker or on a ramp). High cylinder pressure, wasted fuel, stall risk. | **Audio:** Crisp two-tone **High-to-Low Marimba / Double-Bong** (or voice: *"Downshift to 2nd"*).<br>**Screen:** Amber pulsing `▼ SHIFT TO 2` badge. |
| **2. Eco Upshift (Save Fuel)** | `Gear < 5` **AND** `RPM > 2350` **AND** `Engine Load < 45%` **AND** `Throttle < 30%` **AND** `Incline < +2.0°` for $> 2.5\text{ s}$ | Cruising on flat road with light throttle; shifting up will drop RPM into the sweet spot ($1700\text{--}1900\text{ RPM}$) and save 15–25% fuel. | **Audio:** Pleasant, subtle **Low-to-High Ascending Harp/EV Chime**.<br>**Screen:** Green `▲ SHIFT TO 4` indicator. |
| **3. Uphill / Flyover Climb (Smart Hold)** | `MPU-6050 Incline > +4.5°` **OR** `Engine Load > 75%` | Climbing a flyover or carrying 4 passengers. | **Audio:** **Suppresses Eco Upshift chimes!** Shifts upshift threshold dynamically to $3200+\text{ RPM}$ so the engine stays in its torque band. |
| **4. Overtake / i-VTEC Sport Mode** | `Throttle > 65%` **OR** `RPM > 3800` | Rapid acceleration / highway overtaking using the high-output i-VTEC cam profile (peak torque at $4500\text{ RPM}$, peak power at $6000\text{ RPM}$). | **Audio:** Switches to **F1-style progressive shift beep** at $5700\text{ RPM}$ (warning before $6200\text{ RPM}$ redline). |
| **5. Rev-Match Downshift Harmony** *(Optional with VL53L0X on clutch)* | `Clutch Pressed` **AND** `Speed > 30 km/h` **AND** `Braking` | Helping you blip the throttle to match the lower gear's target RPM ($R_{\text{target}} \times \text{Speed}$) for a zero-jerk downshift. | **Audio:** Plays a soft target pitch that locks into a chord when your throttle blip hits the exact target RPM for `Gear - 1`. |

---

## 5. Complete Catalog of Practical & Innovative Ideas

### Idea A: Dual-Display Cockpit (Android Floating Pill + Steering Column OLED)
* **How it works:**
  * Most of the time, your **Android Head Unit** is running **Google Maps** or **YouTube Music**.
  * Instead of forcing you to leave Google Maps to see car stats, an Android **Floating Overlay Widget** (a sleek translucent pill at the top corner of the Android screen) shows **`[ 3rd Gear | 88°C | 16.4 km/L | +2° ]`** right on top of Google Maps!
  * Tapping the floating pill expands a full-screen **i-VTEC Race & Eco Telemetry Dashboard** (gauges for RPM, Coolant Temp, Engine Load, G-Force Ball, Pitch/Roll clinometer, and Instant Fuel Economy).
  * Meanwhile, the physical **I2C OLED** mounted on the steering column (or reflected onto the bottom of the windshield as a HUD) keeps **Gear** and **Coolant Temp** directly in your line of sight.

### Idea B: Active Engine Sound Design (Synthesized Exhaust/Induction Note via Car Speakers)
* **Why it's cool:** Modern performance cars (BMW M, Hyundai Ioniq 5 N, Porsche) use live RPM and throttle load to synthesize a responsive engine note inside the cabin.
* **How it works:** Because the ESP32 streams real-time `RPM`, `Throttle %`, and `Engine Load %` to the Android Head Unit, the Android app can run a real-time WebAudio / OpenSL synthesizer over the car speakers with selectable profiles:
  * **Silent / Coaching Only** (default)
  * **Honda Type-R VTEC Induction Growl** (enhances the $4000\text{--}6000\text{ RPM}$ crossover)
  * **Boxer Turbo / V8 Rumble** (complete with subtle turbo blow-off sound when `Throttle` drops suddenly after high load!)
  * **Futuristic Sci-Fi / Cyberpunk EV Hum**

### Idea C: Touchless Air-Gesture Media & Dashboard Control (`VL53L0X` Laser Sensor)
* **The Problem:** Taking your eyes off Indian traffic to hunt for tiny touchscreen volume buttons on an aftermarket Android unit is risky.
* **How it works:** Mount the tiny **VL53L0X** time-of-flight laser sensor right below the Android bezel (or beside the gear lever).
  * **Quick Swipe ($< 15\text{ cm}$ for $< 0.3\text{ s}$):** Next Track / Dismiss Alert / Switch OLED Page.
  * **Hover & Hold ($5\text{ cm}$ to $25\text{ cm}$):** Acts as an invisible vertical "theremin" volume slider—move your hand slightly up to raise Android volume, or down to lower volume, with real-time audio tick feedback through the speakers!
  * **Palm Close ($< 4\text{ cm}$):** Instant Mute / Pause music (great when talking to a toll booth operator or passenger).
  * *Technical trick:* When connected to the Android Head Unit via USB, an ESP32-S2/S3 (or ESP32 over BLE HID) can appear as a native **Hardware Media Keyboard**, controlling Android volume/tracks natively!

### Idea D: Automatic Speed & RPM Volume Compensator (Dynamic Audio Gain)
* **The Problem:** The 2013 Amaze has thin door insulation—at $80\text{ km/h}$ on the highway, tire and engine noise drown out music, and when you slow down for a traffic light, the music is suddenly too loud.
* **How it works:** The Android companion service reads live `Speed` and `RPM` from the ESP32 and automatically adjusts the Android system media volume by $+1$ to $+4$ steps above $60\text{ km/h}$, smoothly stepping it back down when you slow down below $20\text{ km/h}$.

### Idea E: Smart Hill-Hold & Rollback Sonar Assist (`MPU-6050` + `OBD2` + Speakers)
* **How it works:**
  * Whenever `Speed == 0` and the **MPU-6050** measures an uphill pitch $> 5^\circ$:
  * The OLED flashes **`HILL HOLD: +7°`** and displays a live **RPM Bite-Point Bar** ($1100\text{--}1400\text{ RPM}$ target before releasing the handbrake/footbrake).
  * If the MPU-6050 detects backward longitudinal acceleration (the car rolling backward even $10\text{ cm}$) or RPM dropping below $650\text{ RPM}$ (about to stall), the Android speakers immediately duck the music and emit a **rapid parking-sonar beep** so you can catch the clutch or brake immediately.

### Idea F: Pre-Crank Health Check, Cold-Engine Guardian & Trip Black-Box Summary
* **1. Ignition-On Pre-Crank Check:** When the **Microwave Radar** detects you sitting in the seat and the key turns on, the system checks battery voltage before cranking and coolant temperature.
* **2. Cold-Engine Rev Guardian:** While `Coolant Temp < 60°C` (cold morning start), if you rev above $2500\text{ RPM}$, the speakers play a gentle reminder chime (*"Engine cold, keep under 2500 RPM"*). Once coolant reaches $80^\circ\text{C}$, a subtle chime announces *"Engine at optimal temperature."*
* **3. End-of-Trip Voice Summary:** When you park at the end of a drive (Speed = 0, Neutral, Handbrake/Idle for 5s), the Android unit gives a concise spoken readout:
  > *"Trip complete: 14.2 kilometers. Fuel efficiency: 18.1 km per liter. Shift score: 92%. Max coolant temp: 90 degrees."*

### Idea G: Clutch Pedal Travel & Anti-Clutch-Riding Coach (Alternative `VL53L0X` Role)
* **How it works:** If you mount the **VL53L0X** under the dash pointing at the **clutch pedal arm** ($50\text{--}220\text{ mm}$ range in the dark footwell):
  * It measures exact clutch pedal travel ($0\text{--}100\%$).
  * **Clutch-Riding Alert:** If you unconsciously rest your left foot on the clutch pedal while cruising (`Speed > 20 km/h` and clutch depressed $5\text{--}15\%$ for $> 5\text{ seconds}$), the ESP32 chirps a warning—preventing premature clutch plate wear.
  * **Live Bite-Point Visualizer:** Shows a visual bar on the OLED/Android screen where your clutch friction zone engages ($35\text{--}55\%$).

### Idea H: Invisible Radar Sentry Mode, Footwell Ambient Lighting & 433 MHz Home Link
* **Cabin-Heat-Proof Radar (`Microwave Sensor`):** Hidden completely behind the plastic center console trim.
  * **Smart Footwell Welcome Fade:** Using an **NPN transistor** (PWM on `GPIO 26`) driving a 12V warm-white LED strip in the footwells, the lights smoothly fade to $100\%$ when you enter the car, and automatically dim to $15\%$ once `Speed > 5 km/h` so they don't distract night driving.
  * **Parked Hit-and-Run / Intrusion Alert (`MPU-6050` + `Radar` + `433 MHz RF`):** If parked near your house/office, an impact spike on the MPU-6050 or someone lingering against the glass triggers a **433 MHz RF packet** to a receiver inside your home and flashes a deterrent LED on the dashboard.
  * **Home Arrival Trigger (`433 MHz TX`):** Wave your hand over the sensor (or tap a button on the Android screen) as you pull into your street to transmit a 433 MHz signal that turns on your porch/driveway light or opens a motorized gate.

---

## 6. Hardware Pinout & Wiring Blueprint

### Shared I2C Bus + Sensor Pinout on ESP32

| Module | Module Pin | ESP32 Pin | Notes |
| :--- | :--- | :--- | :--- |
| **I2C OLED (`0x3C`)** | `VCC`, `GND`, `SDA`, `SCL` | `3.3V`, `GND`, `GPIO 21`, `GPIO 22` | Shares I2C bus with MPU-6050 & VL53L0X |
| **MPU-6050 (`0x68`)** | `VCC`, `GND`, `SDA`, `SCL`, `INT` | `3.3V`, `GND`, `GPIO 21`, `GPIO 22`, `GPIO 19` | Mount flat inside center console/dash; `INT` for wake-on-shake |
| **VL53L0X (`0x29`)** | `VCC`, `GND`, `SDA`, `SCL` | `3.3V`, `GND`, `GPIO 21`, `GPIO 22` | Air gesture under Android screen OR clutch pedal sensor |
| **Microwave Radar** | `VIN`, `GND`, `OUT` | `5V (VIN)`, `GND`, `GPIO 27` | Use a $10\text{ k}\Omega$ / $20\text{ k}\Omega$ divider if `OUT` is $>3.3\text{V}$ (RCWL-0516 `OUT` is $3.3\text{V}$ safe!) |
| **433 MHz RF TX** | `VCC`, `GND`, `DATA` | `5V (VIN)`, `GND`, `GPIO 25` | Solder a $17.3\text{ cm}$ straight wire to the `ANT` pad for $\sim 50\text{ m}$ range |
| **NPN Transistor Stage** | `Base` (via $1\text{ k}\Omega$), `Emitter`, `Collector` | `GPIO 26` $\rightarrow$ $1\text{ k}\Omega$ $\rightarrow$ `Base` | `Emitter` to `GND`; `Collector` switches negative lead of 12V Buzzer / Footwell LEDs |
| **Android Head Unit** | Rear USB Port (`5V` + `D+`/`D-`) | ESP32 Micro-USB / USB-C Port | Powers ESP32 on ACC and streams JSON telemetry at `115200 baud` |

### Note on the Old Fire-Boltt Smartwatch Screen
* Inspect the golden flex ribbon cable (`FPC`) on the back of the Fire-Boltt screen for a printed model code.
* Most Fire-Boltt screens are $1.3"\text{--}1.8"$ $240\times 240$ or $240\times 286$ IPS TFT panels driven by an **`ST7789`** or **`GC9A01`** controller over 4-wire SPI (`SCL`, `MOSI`, `RES`, `DC`, `CS`, `BLK`).
* If it uses standard SPI pins, an inexpensive $0.4\text{ mm}$ / $0.5\text{ mm}$ FPC-to-DIP adapter board lets you connect it to ESP32 SPI (`GPIO 18`, `23`, `15`, `2`, `4`) using `TFT_eSPI` as a dedicated color gear/tachometer pod. If it is an unmarked 20+ pin MIPI display, use the **I2C OLED** + **Android Head Unit** instead.

---

## 7. Telemetry JSON Protocol (ESP32 $\rightarrow$ Android Head Unit)

Every $100\text{ ms}$ ($10\text{ Hz}$), the ESP32 sends a compact JSON frame over USB Serial / WebSocket to the Android Head Unit:

```json
{
  "rpm": 2450,
  "speed_kmh": 42,
  "gear": 3,
  "rec_gear": 4,
  "shift_action": "UPSHIFT_ECO",
  "coolant_c": 88,
  "load_pct": 38.5,
  "throttle_pct": 22.0,
  "batt_v": 14.1,
  "pitch_deg": 1.2,
  "roll_deg": -0.4,
  "g_lat": 0.05,
  "g_lon": 0.12,
  "clutch_pct": 0,
  "gesture": "NONE",
  "inst_kml": 18.4
}
```

The Android app parses this stream and triggers:
1. **UI updates** on the floating overlay pill or full-screen dashboard.
2. **Audio synthesis** (`UPSHIFT_ECO`, `DOWNSHIFT_LUG`, `HILL_ROLLBACK`, `OVERHEAT_WARN`, `COLD_REV_WARN`, `REDLINE_BEEP`) through the car speakers with automatic audio ducking.

---

## 8. Phased Implementation Roadmap

The roadmap lives in [**MASTER_PLAN.md**](MASTER_PLAN.md), updated after the feasibility review in [**IDEA_REVIEW_AND_SHORTLIST.md**](IDEA_REVIEW_AND_SHORTLIST.md):

- [ ] **Phase 0:** Bench validation & safe power (ELM327 ACC mod, crank survival test)
- [ ] **Phase 1:** Data foundation (PID discovery, fast ELM327 scheduler, logger & replay, corrected grade)
- [ ] **Phase 2:** In-car MVP & daily wins (OLED, floating pill, audio coach, fan check, tactile knob)
- [ ] **Phase 3:** Engine Doctor (plain-language codes, misfire counters, fuel-trim & thermostat trends)
- [ ] **Phase 4:** Memory features (speed-breaker memory, clutch heat meter, ghat descent coach)
- [ ] **Phase 5:** Small purchases & cheap wins (DS18B20 temperatures, battery health, fuel cost)
- [ ] **Phase 6:** Experimental (listen-only CAN, low-speed radar, cabin air balance)
