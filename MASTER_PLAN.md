# Honda Amaze Smart Co-Pilot — Master Implementation Plan

A phased, step-by-step master roadmap for building and deploying the **Honda Amaze (2013 1.2L i-VTEC Manual) Smart Telemetry & Audio Co-Pilot**.

This roadmap is ordered chronologically from **immediate bench testing with parts already in hand** to **in-car integration**, **software audio coaching**, and **future modular sensor expansions**.

---

## Roadmap Overview & Dependency Flow

```mermaid
flowchart TD
    P0["Phase 0: Bench Validation & Safe Power Prep\n(ELM327 ACC Mod + Shared I2C Desk Test)"]
    P1["Phase 1: Core Engine Telemetry & Steering OLED HUD\n(ESP32 + ELM327 BT + 5-Speed Gear Math)"]
    P2["Phase 2: Android Audio Coach & Floating Cockpit\n(USB Serial + Audio Ducking + Speaker Chimes)"]
    P3["Phase 3: Incline Assist, Cabin Sentry & Ambient Control\n(MPU-6050 Hill-Hold + Radar + 433MHz + Transistors)"]
    P4["Phase 4: Low-Cost Critical Additions (< ₹500)\n(Hall Shifter/Handbrake + DS18B20 Temps + BH1750 Lux)"]
    P5["Phase 5: High-End ADAS & Predictive Diagnostics\n(24GHz FMCW Radar + INA226 Battery Cranking + Direct CAN)"]

    P0 --> P1 --> P2 --> P3 --> P4 --> P5
```

---

## Phase 0: Bench Validation & Safe Power Prep (Day 1 — Desk Setup)
> **Goal:** Validate all in-hand components on the workbench and eliminate battery drain risks before installing anything into the car.  
> **Parts Required:** ESP32, Mini ELM327, I2C OLED, MPU-6050, VL53L0X, NPN/PNP transistors, USB cable, Breadboard.  
> **Estimated Time:** 2 – 3 hours.

### Tasks & Milestones:
- [ ] **0.1 Apply the ELM327 Battery Drain Fix:**
  - Follow [**ELM327_BATTERY_DRAIN_FIX.md**](ELM327_BATTERY_DRAIN_FIX.md).
  - Open the Mini ELM327 casing, isolate/cut male **Pin 16**, and solder a 1-meter external lead to the `+12V` board pad (or prepare an OBD2 extension cable with an ACC tap).
  - *Verification:* Connect to a 12V bench power supply. Confirm 0.00 mA draw when ACC line is disconnected, and normal boot when connected to +12V.
- [ ] **0.2 Validate Shared I2C Bus on ESP32:**
  - Wire `I2C OLED (0x3C)`, `MPU-6050 (0x68)`, and `VL53L0X (0x29)` in parallel to `GPIO 21 (SDA)` and `GPIO 22 (SCL)` at 3.3V.
  - Flash an I2C scanner sketch to confirm all 3 distinct device addresses appear without bus lockups.
- [ ] **0.3 Fire-Boltt Smartwatch Screen Inspection:**
  - Examine the flex ribbon cable (FPC) under magnification.
  - Check for SPI controller markings (`ST7789` / `GC9A01`). If standard SPI pinout exists, order a ₹30 FPC breakout board for Phase 3. If proprietary MIPI-DSI, shelve it and rely on the primary I2C OLED.
- [ ] **0.4 Breadboard Transistor Drivers:**
  - Build Circuit 1 from [**WIRING_AND_CONNECTIONS.md**](WIRING_AND_CONNECTIONS.md) using an NPN transistor (`2N2222`/`BC547`) with a 1kΩ base resistor on `GPIO 26` to test PWM dimming on an LED/buzzer.

---

## Phase 1: Core Telemetry & Steering Column OLED (Week 1 — In-Car MVP)
> **Goal:** Get live gear indication (1–5, N), real coolant temperature, and alternator voltage displayed on the physical OLED in the car.  
> **Parts Required:** ESP32, Modified ELM327, I2C OLED.  
> **Estimated Time:** 1 weekend.

### Tasks & Milestones:
- [ ] **1.1 Establish ESP32 $\leftrightarrow$ ELM327 Bluetooth Link:**
  - Use `BluetoothSerial` (Classic SPP Master mode) with the `ELMduino` library on ESP32 Core 0.
  - Auto-connect using the ELM327 MAC address and PIN `1234` or `0000`.
- [ ] **1.2 In-Car OBD2 Calibration Run:**
  - Query standard PIDs: `RPM` (010C), `Vehicle Speed` (010D), `Coolant Temp` (0105), `Engine Load` (0104), `Throttle %` (0111).
  - Log ratio $R = \frac{\text{RPM}}{\text{Speed}}$ on a 10-minute drive across all 5 gears:
    - 1st Gear: $R \approx 125 - 145$
    - 2nd Gear: $R \approx 68 - 78$
    - 3rd Gear: $R \approx 45 - 52$
    - 4th Gear: $R \approx 34 - 39$
    - 5th Gear: $R \approx 27 - 31$
    - Neutral / Clutch Disengaged: $R$ out of fixed bands.
- [ ] **1.3 OLED HUD Display Layout:**
  - Render high-contrast, large-font UI on the steering column OLED:
    - Giant Current Gear (`1`, `2`, `3`, `4`, `5`, `N`).
    - Numeric Coolant Temperature (`88°C`) with alert icon if $>102^\circ\text{C}$.
    - System Voltage (`14.1V`).
- [ ] **1.4 Vehicle Power Integration:**
  - Plug the modified ELM327 into the OBD2 port. Connect its ACC wire to the driver-side under-dash fuse box via an Add-A-Circuit fuse tap into the 15A Accessory Socket fuse.
  - Power the ESP32 from a 5V USB adapter connected to the ignition-switched 12V socket.

---

## Phase 2: Android Audio Coach & Floating Cockpit (Week 2 — Software Layer)
> **Goal:** Connect the ESP32 to the Android Head Unit via USB, display a floating telemetry pill over Google Maps, and play ducked audio shift cues over the car speakers.  
> **Parts Required:** ESP32, Android Head Unit, USB cable, VL53L0X.  
> **Estimated Time:** 1 weekend.

### Tasks & Milestones:
- [ ] **2.1 USB Serial Telemetry Stream:**
  - Implement JSON streaming from ESP32 to the Android Head Unit over rear USB at `115200` baud (10Hz telemetry + instant event frames) as specified in [**AUDIO_EVENT_ENGINE_ARCHITECTURE.md**](AUDIO_EVENT_ENGINE_ARCHITECTURE.md).
- [ ] **2.2 Android Background Companion Service:**
  - Create a lightweight native Kotlin Android service (`AudioCoachService`) using `usb-serial-for-android`.
  - Configure `BOOT_COMPLETED` and `USB_DEVICE_ATTACHED` broadcast receivers so the app starts automatically when turning the ignition key.
- [ ] **2.3 Floating Telemetry Pill Over Android Auto:**
  - Create a draggable floating overlay window (`TYPE_APPLICATION_OVERLAY`) displaying:
    `[ 3rd Gear | 88°C | 17.2 km/L | +1° ]`
  - Ensure it stays visible on top of Wireless Android Auto (Google Maps / ZLink).
- [ ] **2.4 Audio Focus Ducking & Speaker Speech:**
  - Implement `AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`.
  - Integrate `SoundPool` for micro-chimes (Eco-upshift, lugging double-bong).
  - Integrate Android's native offline `TextToSpeech` (Indian English locale) for spoken warnings:
    - *"Downshift to 2nd"* (on lugging).
    - *"Engine cold, keep under 2500 RPM"* (if revved while coolant $<50^\circ\text{C}$).
- [ ] **2.5 Touchless Air-Gesture Bar (VL53L0X):**
  - Mount the VL53L0X under the Android screen bezel.
  - Quick wave ($<15\text{ cm}$): Next track.
  - Close palm ($<4\text{ cm}$): Mute / Pause.

---

## Phase 3: Incline Assist, Cabin Sentry & Ambient Lighting (Week 3 — In-Hand Sensors)
> **Goal:** Add hill-hold assistance, footwell lighting automation, and microwave sentry monitoring using remaining components.  
> **Parts Required:** MPU-6050, Microwave Radar (RCWL-0516), 433 MHz RF TX/RX, NPN/PNP transistors, 12V LED strip.  
> **Estimated Time:** 1 weekend.

### Tasks & Milestones:
- [ ] **3.1 MPU-6050 Hill-Hold & Rollback Sonar:**
  - Mount MPU-6050 flat on the floor of the center console.
  - Implement complementary filter for road pitch angle ($\theta$).
  - When `Speed == 0` and incline $>+5^\circ$:
    - Display Hill Assist graphic on OLED/Android.
    - If backward longitudinal acceleration is detected before throttle input, trigger rapid warning chimes through speakers to prevent rollback.
- [ ] **3.2 Footwell Welcome Lighting via Transistor PWM:**
  - Wire an NPN transistor (`GPIO 26`) to the ground side of a warm-white 12V footwell LED strip.
  - Fade LEDs smoothly to 100% on door open / entry, and dim to 15% once `Speed > 5 km/h`.
- [ ] **3.3 Microwave Radar Cabin Presence & Sentry:**
  - Conceal RCWL-0516 behind the center console plastic trim.
  - When parked with ignition off, keep ESP32 in light sleep; wake on radar motion or MPU-6050 bump interrupt.
- [ ] **3.4 433 MHz Home/Gate Automation:**
  - Connect 433 MHz RF transmitter (`GPIO 25`) with a 17.3cm wire antenna.
  - Program a gesture or UI button to transmit codes for your home gate or driveway lighting upon arrival.

---

## Phase 4: Low-Cost Critical Additions (< ₹500 Enhancements)
> **Goal:** Fill OBD2 blind spots (Reverse gear, Handbrake status), add AC diagnostics, and install a bumper ground scraper guard.  
> **Parts to Source:** 2x A3144 Hall sensors + magnets (~₹50), 3x DS18B20 temp probes (~₹240), 1x BH1750 Lux sensor (~₹60).  
> **Estimated Time:** 1 weekend.

### Tasks & Milestones:
- [ ] **4.1 Hall-Effect Reverse & Handbrake Detectors (A3144):**
  - Install Magnet + Hall Sensor 1 under the handbrake ratchet lever: Sounds a speaker alarm if `Speed > 3 km/h` with handbrake engaged.
  - Install Magnet + Hall Sensor 2 beside the gear lever `R` gate: Automatically switches Android display to reverse camera/sonar mode.
- [ ] **4.2 Triple 1-Wire Temperature Monitoring (DS18B20):**
  - Probe 1 (Center AC Duct): Warns if AC vent discharge temp exceeds $12^\circ\text{C}$ (detects low refrigerant).
  - Probe 2 (Front Lower Grille): Displays real ambient outside temperature on dash.
  - Probe 3 (Radiator Upper Neck): Secondary hardware coolant temperature sanity check.
- [ ] **4.3 Ambient Light Auto-Dimming & Headlight Reminder (BH1750):**
  - Mount BH1750 on top of the dashboard.
  - Auto-dim OLED and Android screen in tunnels or at dusk.
  - Announce *"Headlights are OFF"* if `Lux < 50` while driving at `Speed > 10 km/h`.
- [ ] **4.4 Front Bumper & Sump Scraper Guard:**
  - Relocate/mount a secondary VL53L0X under the front bumper lip pointing $45^\circ$ down into the bumper shadow.
  - Trigger rapid sonar beeps if road clearance drops abruptly ($\frac{dd}{dt} < -15\text{ cm/s}$) at crawl speeds ($<15\text{ km/h}$) to prevent cracking the oil sump or front lip.

---

## Phase 5: High-End ADAS & Mechanical Telemetry (Future Upgrades)
> **Goal:** Add 24GHz blind-spot radar, high-speed starter battery health impedance analysis, and direct hardware CAN bus connectivity.  
> **Parts to Source:** HLK-LD2450 24GHz Radar (~₹550), INA226 monitor (~₹120), SN65HVD230 CAN transceiver (~₹120), SCD40 CO2 sensor (~₹1,400).

### Tasks & Milestones:
- [ ] **5.1 24GHz FMCW Radar Blind-Spot Monitoring (`HLK-LD2450`):**
  - Mount inside the left and right rear plastic bumper corners.
  - Track approaching vehicles/two-wheelers up to 6m; output directional audio alerts panned to the Front-Left or Front-Right car speaker.
- [ ] **5.2 1000Hz Cranking Battery Health Diagnostics (`INA226`):**
  - Install across a 100A/75mV shunt on the 35Ah battery negative terminal.
  - Measure voltage sag during starter motor cranking ($<9.5\text{V}$ = degraded battery). Warn weeks before total failure.
- [ ] **5.3 Cabin Anti-Fatigue NDIR $CO_2$ Monitor (`SCD40`):**
  - Monitor cabin $CO_2$ levels during long highway drives on AC recirculation mode.
  - Alert driver when $CO_2 > 1600\text{ ppm}$ to open fresh air vents and prevent highway drowsiness.
- [ ] **5.4 Direct CAN Bus Integration (`SN65HVD230`):**
  - Replace Bluetooth ELM327 with direct hardware connection to OBD2 Pins 6 (CAN-H) and 14 (CAN-L) using ESP32 TWAI.
  - Increase telemetry update rate from 15Hz to 100+Hz with zero Bluetooth pairing delay.

---

## Verification & Acceptance Checklist

| Phase | Core Deliverable | Acceptance Test |
| :---: | :--- | :--- |
| **Phase 0** | ELM327 Battery Protection | Current draw across Pin 16 is **0.00 mA** when ignition key is removed. |
| **Phase 1** | Steering Column OLED HUD | Live gear (1–5, N) and exact coolant temperature displayed accurately while driving. |
| **Phase 2** | Android Audio Coaching | Spotify volume smoothly ducks by 60% and speaker announces *"Downshift to 2nd"* when engine lugs below 1400 RPM under load. |
| **Phase 3** | Incline Assist & Sentry | Car sounds rapid warning chimes if rollback is detected on a $>5^\circ$ hill; footwell LEDs fade on upon entry. |
| **Phase 4** | Reverse, Handbrake & Temps | Speaker alarm sounds if driving with handbrake up; AC vent and outside ambient temperatures display live. |
| **Phase 5** | Radar BSM & Battery Health | Directional audio pulse sounds in left speaker when a scooter approaches left blind spot; battery cranking voltage report generated on startup. |
