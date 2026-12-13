# Honda Amaze Smart Co-Pilot — Phase 0 & Phase 1 Execution Guide

A complete, start-to-end field manual to build, wire, install, benchmark, and calibrate **Phase 0 (Bench Validation & Safe Power)** and **Phase 1 (Data Foundation)** for your **2013 Honda Amaze 1.2L i-VTEC Petrol Manual (L12B3)**.

> **Upstream References:** Built strictly around [**MASTER_PLAN.md**](MASTER_PLAN.md), [**IDEA_REVIEW_AND_SHORTLIST.md**](IDEA_REVIEW_AND_SHORTLIST.md), [**WIRING_AND_CONNECTIONS.md**](WIRING_AND_CONNECTIONS.md), and [**ELM327_BATTERY_DRAIN_FIX.md**](ELM327_BATTERY_DRAIN_FIX.md).  
> **Scope Boundary:** This system is **ignition-on (`ACC/IGN`) only**. Do **not** wire permanent `+12V` battery feeds to the ESP32 or sensors; parked features are explicitly out of scope so the Amaze's 35Ah battery stays protected.  
> **One allowed exception (Phase 5, optional):** the `INA226` `VBUS` sense pin may take permanent `+12V` from OBD wire 16 through a 1A fuse, because cranking-dip measurement needs a feed that stays live during `START`. It only leaks ~15 µA when parked; the INA226's own power still comes from the ESP32's switched `3V3`.  
> **What is verified:** OBD2 pin numbering comes from the SAE J1962 standard (true for every OBD2 car). Fuse 13 (accessory socket, 15A) comes from the 2013 Amaze owner's-manual fuse chart as reproduced by [StartMyCar](https://www.startmycar.com/honda/amaze/info/fusebox/2013); confirm it on your fuse-box lid. Wire colours behind the dash are only in Honda's non-public service manual, so identify every wire with a multimeter (Step 3.1).

---

## End-to-End Execution Map (Stages 1 to 7)

```mermaid
flowchart TD
    S0["Pre-Flight Check\n(Parts, Tools, Data USB Cable)"]
    S1["Stage 1: Bench Hardware & Power Mod\n(ELM327 Pin 16 ACC + Flat CAT6 Harness)"]
    S2["Stage 2: Desk Toolchain & I2C Check\n(100 kHz Scan: 0x3C OLED + 0x68 MPU-6050)"]
    S3["Stage 3: Clean In-Car Install & Crank Test\n(Fuse Tap + Rear USB + Binnacle + Console)"]
    CRANK{"ESP32 survives\nengine cranking?"}
    CRANK_YES["Yes -> Cabin INA226 VBUS\nusable later in Phase 5"]
    CRANK_NO["No (ACC drops on START) ->\nUse BLE Battery Monitor in Phase 5"]
    S4["Stage 4: BT Pairing & ECU Discovery\n(ELM327 MAC + ATDP + 0100/0120/0140/0600)"]
    S5["Stage 5: Fast Scheduler & Logger\n(Two-Lane OBD + 200 Hz IMU FIFO @ 921600)"]
    S6["Stage 6: Road Grade & Gear Calibration\n(Flat-Road Accel Test + 5-Speed Ratios)"]
    S7["Stage 7: Phase 1 Sign-Off\n(1-Week Drive Log Ready for Desk Replay)"]

    S0 --> S1 --> S2 --> S3 --> CRANK
    CRANK -->|"millis() keeps counting"| CRANK_YES --> S4
    CRANK -->|"millis() resets to 0"| CRANK_NO --> S4
    S4 --> S5 --> S6 --> S7
```

---

## Pre-Flight Checklist

Verify everything below is on your desk before heating up the soldering iron.

### A. Hardware & Starter Kit
- [ ] **ESP32 DevKit V1 / NodeMCU** (3.3V GPIO logic, `CP2102` or `CH340` USB-UART chip)
- [ ] **Mini ELM327 Bluetooth Classic (`SPP`)** dongle
- [ ] **I2C OLED Display (`0.96"` or `1.3"`, `0x3C`)** (`VCC`, `GND`, `SDA`, `SCL` pins)
- [ ] **MPU-6050 6-Axis IMU (`0x68`)** (`VCC`, `GND`, `SDA`, `SCL`, `INT`, `AD0` pins)
- [ ] **10m Flat Shielded 100% Bare Copper CAT6 Cable** (8 stranded cores in 4 foil-shielded twisted pairs)
- [ ] **Mini Add-A-Circuit Fuse Tap + 2A Fuse** (plus standard 15A fuse already in the car's `ACC` slot)
- [ ] **Heat-Shrink Tubing (2mm & 4mm), Cloth Harness Tape & Zip Ties**
- [ ] **3M VHB / High-Bond Thin Double-Sided Acrylic Tape** *(Do NOT use thick soft foam tape for the MPU-6050—foam dampens bumps and shifts mounting angle under heat!)*

### B. Tools & Software
- [ ] Soldering iron, lead/lead-free solder, rosin flux, flush wire cutter, precision flathead screwdriver
- [ ] Digital multimeter (continuity/beep mode, DC volts, DC mA) — ~₹300, required for every check in this guide
- [ ] *Optional:* OBD2 male-to-female extension (~₹150–200) if you'd rather cut wire 16 on a lead than open the ELM327; it also becomes the tap point for the Phase 5 `INA226`
- [ ] *Optional (Phase 5 `INA226` only):* 1A inline fuse holder
- [ ] **Data-capable** Micro-USB / USB-C cable (test on your laptop first—many charging cables lack `D+`/`D-` data wires!)
- [ ] Laptop with **Arduino IDE 2.x** or **PlatformIO** (VS Code) and ESP32 board package installed

---

## Complete Wiring Diagram

![Phase 0–1 wiring diagram](diagrams/phase1_wiring.svg)

**Dashboard blueprint set (where everything goes in the car):**

- [Bird's-eye view (top-down)](diagrams/dashboard_birdview.svg) — whole-car layout, all runs at a glance
- [Driver's-eye view](diagrams/dashboard_driver_view.svg) — what you see: binnacle OLED + HU pill
- [Detail: ESP32 hub behind glovebox](diagrams/detail_esp32_hub.svg)
- [Detail: driver footwell — fuse 13, OBD, ELM327](diagrams/detail_driver_footwell.svg)
- [Detail: binnacle OLED + console MPU-6050](diagrams/detail_binnacle_console.svg)
- [How to run the wires (routing strip chart)](diagrams/harness_routing.svg)

**Power paths:**
* **ELM327:** pin 16 prong isolated; its `+12V` pad is fed from fuse 13 (accessory socket, `ACC`) through the **2A** upper slot of an add-a-circuit tap (Run C). Grounds and CAN still come through pins 4, 5, 6 and 14.
* **ESP32 + sensors:** powered by the head unit's rear USB, which follows `ACC`. Shield drains to ESP32 `GND` only.
* **`INA226` (optional, Phase 5, only if Step 3.3 passes):** `VBUS` must see the **permanent** `+12V` to capture the cranking dip. Take it from wire 16 of an OBD2 extension lead through a **1A inline fuse**; an `ACC` feed goes dead exactly while cranking.

---

## Stage 1: Bench Hardware & Safe Power Prep (`Phase 0.1` & `0.2`)

### Step 1.1 — Apply the ELM327 Pin 16 ACC Battery-Drain Fix
The Amaze's OBD2 **Pin 16** stays at $+12\text{V}$ permanently—even with the key removed—draining a 35Ah battery within 5–7 days. Follow [**ELM327_BATTERY_DRAIN_FIX.md**](ELM327_BATTERY_DRAIN_FIX.md):

1. Pop open the Mini ELM327 shell along the seam with a small flathead screwdriver.
2. Locate **Pin 16**. Where it appears depends on which side you look at:

   ![OBD2 pin 16 orientation](diagrams/obd2_pin16_orientation.svg)

   Always hold the connector with the **wider row on top**:

   | What you are looking at | Pin 1 | Pin 16 |
   | :--- | :---: | :---: |
   | **Car's socket** (female), face-on under the dash | Top-left | **Bottom-right** |
   | **ELM327 plug, looking at the metal prongs** (a photo of the pins) | Top-right | **Bottom-left** |
   | **ELM327 opened, looking at the circuit board / solder side** | Top-left | **Bottom-right** |

   The prong face is a mirror image of the car's socket because the two faces meet each other; the circuit side flips it back.

   **Orientation-proof rule** (works on any photo, any angle): find the **CAN pair** (6 stacked above 14). **Pins 4 and 5** are the side-by-side pair in the wide row, on the other side of pin 6. **Pin 16** is the **corner pin of the narrow row, at the same end as the CAN pair**; on a mini ELM327 the narrow row usually has only 14, 15, 16 fitted, and 16 is the outermost.

   With the dongle open, you are on the **circuit-board side**:
   ```text
             Wide Top Edge
       ┌───┬───┬───┬───┬───┬───┬───┬───┐
       │ 1 │ 2 │ 3 │ 4 │ 5 │ 6 │ 7 │ 8 │
       ├───┼───┼───┼───┼───┼───┼───┼───┤
       │ 9 │ 10│ 11│ 12│ 13│ 14│ 15│ 16│  <-- CUT / ISOLATE PIN 16 PRONG HERE
       └───┴───┴───┴───┴───┴───┴───┴───┘
            Narrow Bottom Edge
   ```
3. **Confirm before cutting** (continuity mode): pins 4 and 5 beep to each other; pin 16 does **not** beep to 4 or 5 and its trace leads to a diode. Then snip or desolder the metal leg connecting Pin 16 to the PCB pad. Never cut Grounds (Pins 4 & 5).
4. Cut **~0.5 m** of your flat CAT6 cable for **Run C** (you only need 2 wires—e.g., **Green + White-Green twisted together** for strength). Tin them and solder directly onto the **PCB `+12V` pad where Pin 16 used to connect**. Flat CAT6 is often solid-core even when sold as stranded, so zip-tie Run C 2–3 cm from each joint so the joint itself never flexes. (Run C only carries ~45 mA, so the thin conductors are fine electrically.)
5. File/notch a tiny groove in the plastic housing for the wire exit, add heat-shrink strain relief inside the notch, and snap the shell shut.
6. **Bench Multimeter Check:**
   * Continuity mode: Touch one probe to **male Pin 16** and the other to your new ACC wire $\rightarrow$ **MUST read Open Loop (`OL`) / infinite resistance**.
   * $12\text{V}$ bench power (if available): Connect Pin 4/5 to `GND` and your ACC wire to `+12V` $\rightarrow$ power LED lights up (`~45 mA`). Disconnect ACC wire $\rightarrow$ **`0.00 mA`** immediately.

---

### Step 1.2 — Build the Flat Shielded CAT6 Harness (`Run A` & `Run B`)

Because flat shielded CAT6 uses thin bare copper conductors (`28–30 AWG`), treat every joint gently and follow these **four automotive I2C rules**:
1. **Never put `SDA` and `SCL` on the same twisted pair** (causes capacitive crosstalk and hangs the bus).
2. **Pair `SDA` with `GND` (Blue pair)** and **`SCL` with `3V3` (Orange pair)**.
3. **Ground the aluminum foil shield at the ESP32 end ONLY.** Tape/insulate the foil at the OLED and MPU-6050 ends to avoid ground loops.
4. **Add heat-shrink tubing + a tiny strain-relief loop** at every solder joint so road vibration cannot flex the bare copper strands. Flat CAT6 is often solid-core even when sold as stranded, so also zip-tie the cable 2–3 cm from every joint so the joint itself never flexes.

* **Pull-ups:** the OLED and MPU-6050 modules each carry pull-up resistors; together they should come to roughly 2.2–4.7 kΩ. If you see I2C errors over the full run, add 4.7 kΩ pull-ups at the ESP32 end.
* **Never put 12V in the I2C runs:** the ELM327 feed (Run C) is a **separately cut** piece of cable. If a chafed cable let 12V touch `SDA`/`SCL`, it would destroy the ESP32 and both sensors.

Cut two lengths of your flat CAT6 cable:
* **Run A (~1.2 m):** ESP32 enclosure (behind glovebox) $\rightarrow$ Instrument Binnacle (`I2C OLED 0x3C`).
* **Run B (~0.6 m):** ESP32 enclosure $\rightarrow$ Center Console Floor (`MPU-6050 0x68`).

#### Exact Color-Coded Wiring Diagram (Runs A, B & C)

```text
                       RUN A (~1.2 m) -> Steering Binnacle (I2C OLED 0x3C)
                    ┌─────────────────────────────────────────────────────┐
                    │ [Blue]         ───────────────────────────────────► │ SDA
                    │ [White-Blue]   ───────────────────────────────────► │ GND
                    │ [Orange]       ───────────────────────────────────► │ SCL
                    │ [White-Orange] ───────────────────────────────────► │ VCC (3.3V)
                    │ [Green/Brown]  ── Cap/Tape ends (Spare)             │
                    │ [Foil Shield]  ── TAPE OFF AT OLED END!             │
                    └─────────────────────────────────────────────────────┘
                       ▲
                       │ (Join Run A + Run B + Foil Shields cleanly at ESP32)
┌──────────────────────┴───────┐
│        ESP32 HUB             │
│  GPIO 21 (SDA)  ◄─── Blue    │
│  GND            ◄─── W-Blue  │
│                 ◄─── W-Brown │
│                 ◄─── Foil    │  (Foil connected at ESP32 end ONLY)
│  GPIO 22 (SCL)  ◄─── Orange  │
│  3V3            ◄─── W-Orng  │
│  GPIO 19 (INT)  ◄─── Brown   │
└──────────────────────┬───────┘
                       │
                       ▼
                       RUN B (~0.6 m) -> Center Console Floor (MPU-6050 0x68)
                    ┌─────────────────────────────────────────────────────┐
                    │ [Blue]         ───────────────────────────────────► │ SDA
                    │ [White-Blue]   ───────────────────┬───────────────► │ GND
                    │ [White-Brown]  ───────────────────┘ (Parallel GND)  │ (AD0 open/GND = 0x68)
                    │ [Orange]       ───────────────────────────────────► │ SCL
                    │ [White-Orange] ───────────────────────────────────► │ VCC (3.3V)
                    │ [Brown]        ───────────────────────────────────► │ INT
                    │ [Green/W-Grn]  ── Cap/Tape ends (Spare)             │
                    │ [Foil Shield]  ── TAPE OFF AT MPU END!              │
                    └─────────────────────────────────────────────────────┘

                       RUN C (~0.5 m) -> ELM327 ACC Power
  [15A ACC Fuse Tap (2A Upper)] ──► [Green + White-Green Twisted] ──► ELM327 "+12V Pad"
```

| Wire Color | Pair Role | ESP32 Pin | Run A (`OLED 0x3C`) | Run B (`MPU-6050 0x68`) | Run C (`ELM327`) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Blue** | Pair 1 Solid | `GPIO 21` (`SDA`) | `SDA` | `SDA` | — |
| **White-Blue** | Pair 1 Stripe | `GND` | `GND` | `GND` | — |
| **Orange** | Pair 2 Solid | `GPIO 22` (`SCL`) | `SCL` | `SCL` | — |
| **White-Orange** | Pair 2 Stripe | `3V3` ($3.3\text{V}$) | `VCC` | `VCC` | — |
| **Brown** | Pair 4 Solid | `GPIO 19` | *Spare* | `INT` (200 Hz FIFO Ready) | — |
| **White-Brown** | Pair 4 Stripe | `GND` | *Spare* | `GND` (parallel return) | — |
| **Green + W-Green** | Pair 3 | *Unconnected on A/B* | *Spare* | *Spare* | Twisted together $\rightarrow$ `ELM327 +12V` |
| **Foil Shield** | Drain / Shield | `GND` (**ESP32 end only**) | *Insulate/Float* | *Insulate/Float* | — |

---

### Step 1.3 — Note the MPU-6050 Axis Orientation Before Mounting
Even though Phase 1.5 self-calibrates the small mounting tilt $\varphi_{\text{mount}}$, the **axis directions must match the car's body axes** so $f_x$ represents forward acceleration and $+Z$ points up:

```text
                 FRONT OF HONDA AMAZE (Headlights / Bumper)
                                    ▲
                                    │  +X Axis (Forward Acceleration)
                        ┌───────────┴───────────┐
                        │  [ X ↑ ]   [ Y ← ]    │
   Passenger Side       │   MPU-6050 (Flat)     ├──────►  Driver Side
   (Left)               │     Addr: 0x68        │         (Right-Hand Drive)
                        └───────────────────────┘
                              (Chips facing UP = +Z)
                            Center Console Floor
```
* Verify the silkscreen arrows (`X`, `Y`) printed on your MPU-6050 PCB! If your board's printed `+Y` points forward instead of `+X`, note that now so you map/rotate it cleanly in firmware (`fx = ay`) before logging.

---

## Stage 2: Desk Toolchain & I2C Bus Verification (`Phase 0.2`)

Do **not** install anything in the car until the **full-length** CAT6 harness passes on your desk!

1. **Install USB Drivers & Libraries:**
   * Check Windows Device Manager (`Ports (COM & LPT)`) when plugging the ESP32 into your laptop (`CP210x` or `CH340` COM port must appear).
   * Install libraries:
     * `Adafruit SSD1306` + `Adafruit GFX` (or `U8g2`) for OLED
     * `MPU6050` / `I2Cdevlib` (for 200 Hz DMP/FIFO reading) or `Adafruit MPU6050` for Stage 2 sanity check
     * `ELMduino` (or direct `BluetoothSerial` AT parser—often cleaner and faster for `010C1` & multi-PID `010C0D1104`)
2. **Run a `100 kHz` I2C Scanner over the Full Harness (`Run A` + `Run B` plugged in):**
   * Force Standard I2C clock speed in `setup()`:
     ```cpp
     Wire.begin(21, 22);
     Wire.setClock(100000); // 100 kHz for reliable signaling over 1.8m combined CAT6
     ```
   * Confirm Serial Monitor prints **both** `0x3C` (OLED) and `0x68` (MPU-6050) continuously for 60 seconds while you **gently wiggle both CAT6 cables** near the solder joints. Any dropout now = fix the solder joint before touching the car!
3. **OLED + MPU-6050 Desk Sanity Check:**
   * Display `OLED OK` and live `ax`, `ay`, `az` values on the OLED screen.
   * Lay the MPU-6050 flat on your desk: vertical axis $a_z \approx +1.00g$ ($\approx +9.81\text{ m/s}^2$).
   * Tilt the `+X` (front bumper) edge upward by ~$30^\circ$: confirm **$f_x$ increases positively** ($\approx +0.50g$). If it goes negative, flip your sign convention in code (`fx = -raw_ax`) now.

---

## Stage 3: Clean In-Car Installation & Crank Survival Test (`Phase 0.3` & `0.4`)

### Physical Layout & Power Architecture in the 2013 Amaze

```mermaid
flowchart LR
    subgraph Driver_Footwell ["Under Driver Dash (Right-Hand Side)"]
        OBD["OBD2 16-Pin Port\n(Pins 4,5 GND / 6,14 CAN)"]
        FUSE["Cabin Fuse Box\n(15A ACC Slot -> Add-A-Circuit + 2A)"]
        ELM["Modified Mini ELM327\n(Pin 16 Cut; ACC Wire Connected)"]
        FUSE -->|"Run C: 0.5m CAT6\nSwitched +12V ACC"| ELM
        OBD ---|"CAN & GND"| ELM
    end

    subgraph HeadUnit_Glovebox ["Head Unit & Glovebox"]
        HU["Android Head Unit\n(Wi-Fi Hotspot + BT Phone Untouched)"]
        USB["Rear USB Pigtail\n(5V ACC Power + 921600 Serial)"]
        ESP["ESP32 Hub Box\n(Behind Glovebox / Upper Tray)"]
        HU <-->|"Data USB Cable"| USB ==>|"Powers ESP32"| ESP
    end

    subgraph Cabin_Targets ["Cabin Sensors & Display"]
        OLED["I2C OLED (0x3C)\nInside Instrument Binnacle"]
        MPU["MPU-6050 (0x68)\nCenter Console Floor (VHB Tape)"]
        ESP ==>|"Run A: 1.2m Flat CAT6"| OLED
        ESP ==>|"Run B: 0.6m Flat CAT6"| MPU
    end

    ELM -.->|"Isolated BT Classic (SPP)"| ESP
```

### Step 3.1 — Fuse Tap & ELM327 Power Test (Key OFF vs Key ACC)

**Multimeter checks first** (key out unless stated):

| # | Check | Expected |
| :---: | :--- | :--- |
| 1 | OBD socket pin 16 to pin 4, key OFF | ~12.5V (permanent battery). Other pins read near 0V (CAN pins 6/14 may show up to ~2.5V if a module is awake). |
| 2 | Fuse 13 test points, key OFF | 0V on both sides |
| 3 | Fuse 13 test points, key in `ACC` | ~12V on both sides → this is an `ACC` fuse |
| 4 | Fuse 13 while a helper cranks the engine | Note whether it drops to 0V: tells you if `ACC` is cut during `START` |
| 5 | After the ELM327 mod, current draw with key OUT | 0.00 mA (meter in series on Run C) |
| 6 | After the ELM327 mod, key in `ACC` | ELM327 LED on; ESP32 connects within a few seconds |

1. Locate the **driver-side under-dash fuse box** (pull down the coin/storage flap above your right knee; check the fuse map printed on the back of the lid).
2. Identify the **15A `ACCESSORY` / `ACC` (Cigarette Lighter Socket)** fuse: **fuse 13** on the 2013 Amaze owner's-manual chart. Confirm it on the lid label, and with a multimeter: 0V on both test points with the key out, ~12V with the key in `ACC`.
3. Pull that 15A fuse out and insert it into the **lower slot** of your Mini Add-A-Circuit tap (keeps the factory circuit protected).
4. Insert the new **2A fuse** into the **upper slot** of the tap (protects your Run C wire).
   * **Orientation matters:** with the fuse pulled and key in `ACC`, one terminal of the empty slot reads 12V (supply side). Insert the tap so its pigtail sits on the **other (load) side**, otherwise the 2A fuse does not protect Run C.
5. Crimp/solder Run C (twisted Green + White-Green from your modified ELM327) to the fuse tap's blue butt-splice pigtail and wrap with heat-shrink/cloth tape.
6. **Verify Power Before Plugging into OBD2:**
   * With **Key OUT**: confirm the ELM327's LEDs are **100% OFF** (`0V` on the fuse tap).
   * Turn **Key to `ACC` (`I`)**: confirm the ELM327 power LED turns **ON**.
   * Turn **Key OFF**, plug the modified ELM327 firmly into the OBD2 port, tuck the excess Run C neatly with zip ties so it cannot dangle near the brake/accelerator pedals!

### Step 3.2 — Route CAT6 Harnesses & Mount Modules
1. **ESP32 Hub:** Place the ESP32 inside a small ventilated plastic box behind the glovebox or upper console recess, plugged into one of the **Android Head Unit's rear USB pigtails** (make sure it's a **data-capable** rear USB port!).
2. **Steering-Column OLED (`Run A`):** Tuck the flat CAT6 ribbon along the lower dash lip up into the steering column shroud and mount the OLED inside the **lower instrument binnacle**, directly below the speedometer glass. *(Avoid windshield reflection—it is unreadable and mirrored in daylight.)*
3. **Center Console MPU-6050 (`Run B`):** Clean a flat metal or rigid lower-plastic spot on the center console floor (under the shifter console or inside the lower storage cubby) with rubbing alcohol, orient `+X` straight toward the front bumper, and press down firmly with **thin 3M VHB tape**.
4. Wrap any visible slack loops in **cloth harness tape** and secure with **zip ties** so nothing rattles over potholes.

### Step 3.3 — Run the Crank Survival Test (`Phase 0.3`)
Do **not** skip this test—Hondas often cut the `ACC` line momentarily during `START (III)` cranking!

1. Flash a tiny test sketch to the ESP32 that prints `UP: <millis()/1000> s` on the OLED every `100 ms`.
2. Turn the key to **`ACC` (`I`)** $\rightarrow$ **`ON` (`II`)**, watch the OLED counter climb (e.g., `UP: 5.2 s`).
3. **Start the engine (`START III`)** while watching the OLED counter carefully:

```mermaid
flowchart LR
    TEST["Turn Key ON -> Crank Engine\nWatch millis() on OLED"] --> CHECK{"Did OLED counter\nreset to 0.0 s?"}
    CHECK -->|"No, kept counting (e.g. 5.2 -> 7.8 s)"| KEEP["Head Unit USB stays alive!\nESP32 CAN observe cranking\n(Phase 5 INA226 VBUS viable)"]
    CHECK -->|"Yes, screen blanked & restarted at 0.0 s"| CUT["ACC cuts during START\n(Normal Honda behavior)\nUse BLE Battery Monitor in Phase 5"]
```

4. **If it survived and you plan the Phase 5 `INA226`:** surviving the crank is necessary but not enough. `VBUS` must sit on the permanent feed drawn in the wiring diagram (OBD wire 16 → 1A fuse), and `IN+`/`IN−` must be tied to `VBUS` so no current flows through the module's on-board shunt. `VBUS` is rated to 36V; the fuse plus the car's own suppression is normally enough, and a 24V TVS diode to ground adds margin. Judge charging voltage against your Phase 2.8 baseline, not a fixed 13.8–14.4V range: Hondas of this era can run at 12.6–13.2V while cruising.
5. **Record your result** in Stage 7! Also confirm **Phase 0.4**: pull the key out and verify within 10–30 seconds (once the Head Unit shuts down) that both the ESP32 OLED and the ELM327 LEDs are completely dark.

---

## Stage 4: ESP32 $\leftrightarrow$ ELM327 Bluetooth Pairing & ECU Discovery (`Phase 1.1` & `1.2`)

### Step 4.1 — Capture ELM327 MAC Address Once (Without Breaking Android Auto)
1. Turn Key to `ON (II)` (engine off is fine, or idling).
2. **Preferred:** flash a short ESP32 `BluetoothSerial` discovery sketch (`SerialBT.discover()`) that prints every nearby device's **name** (`OBDII` / `V-LINK`) and **MAC address** (e.g., `00:1D:A5:xx:xx:xx`) to the serial monitor. No phone pairing needed. The PIN is usually `1234` or `0000`.
   * *Fallback:* scan with your phone. Many phones hide the MAC address in the device list; it may appear only under the paired device's details.
3. **CRITICAL:** Immediately tap **"Forget / Unpair"** on your phone! Neither your Phone nor your Head Unit should stay paired to the ELM327—the **ESP32 owns the ELM327 exclusively** so Wireless Android Auto (`Head Unit <-> Phone`) stays 100% conflict-free.

### Step 4.2 — Connect ESP32 as Bluetooth Classic Master & Run ECU Discovery

```mermaid
sequenceDiagram
    autonumber
    participant ESP as "ESP32 Core 0 (BT Master)"
    participant ELM as "Mini ELM327 (SPP Slave)"
    participant ECU as "Honda L12B3 ECU (CAN 500k)"

    ESP->>ELM: "Connect SPP via MAC + PIN (1234/0000)"
    ELM-->>ESP: "RFCOMM Link Established"
    ESP->>ELM: "ATZ -> ATE0 -> ATL0 -> ATS0 -> ATH0 -> ATSP0 -> ATAT2"
    ELM-->>ESP: "OK (Echo off, Spaces off, Adaptive Timing)"
    ESP->>ELM: "ATDP (Active Protocol) & ATRV (Voltage)"
    ELM-->>ESP: "ISO 15765-4 (CAN 11/500) & 12.6V"
    ESP->>ELM: "0100, 0120, 0140, 0600, 03, 07"
    ELM->>ECU: "CAN Diagnostic Requests"
    ECU-->>ELM: "Supported PID Bitmasks + Codes"
    ELM-->>ESP: "4100..., 4120..., 4140..., 4600..."
```

1. **Initialization Sequence** (send with `\r`, wait for `>` prompt):
   * `ATZ` (reset) $\rightarrow$ `ATE0` (echo off) $\rightarrow$ `ATL0` (linefeeds off) $\rightarrow$ `ATS0` (spaces off—saves bytes!) $\rightarrow$ `ATH0` (headers off) $\rightarrow$ `ATSP0` (auto-detect CAN protocol) $\rightarrow$ `ATAT2` (aggressive adaptive timing).
2. **One-Time Capability Discovery Commands (Save every reply to a text file!):**
   * `ATDP` — confirm protocol (2013 Amaze is expected to be `AUTO, ISO 15765-4 (CAN 11/500)`). Once confirmed, you can use `ATSP6` on future boots for faster connect!
   * `ATRV` — adapter voltage reading (answered directly by ELM327, zero CAN bus delay).
   * `0100`, `0120`, `0140` — 32-bit ECU supported-PID bitmasks. Check specifically for:
     * `0103` (Fuel system status — detects **Decel Fuel Cut** for Phase 5!)
     * `0104` (Calculated Engine Load), `0105` (Coolant Temp), `0106`/`0107` (Short/Long Fuel Trims)
     * `010B` (Intake MAP), `010C` (RPM), `010D` (Speed), `010F` (IAT), `0111` (Throttle Position)
     * **`0110` (MAF Air Flow):** Usually unsupported on MAP-based L12B3 Hondas; confirm now so you know whether fuel flow uses **Speed-Density (`MAP` + `IAT` + `RPM`)**!
   * `0600` — Mode 06 supported MIDs (tells us whether per-cylinder misfire counters `A2`–`A5` are available for Phase 3 Engine Doctor).
   * `03` and `07` — verify stored and pending DTC queries work cleanly without error.

---

## Stage 5: Two-Lane Scheduler, 200 Hz IMU Logger & Replay Harness (`Phase 1.3` & `1.4`)

### Dual-Core ESP32 Firmware Architecture

```mermaid
flowchart LR
    subgraph Core0 ["ESP32 Core 0 (Blocking BT I/O)"]
        OBD_SCHED["Two-Lane ELM327 Scheduler\nFast: RPM, Speed, Throttle, Load\nSlow: ECT, IAT, MAP, Trims, ATRV"]
    end

    subgraph Core1 ["ESP32 Core 1 (Deterministic Timing)"]
        IMU_FIFO["MPU-6050 FIFO Drainer\n200 Hz (Read burst every 25 ms)"]
        OLED_UI["I2C OLED Updater\n5 Hz Status Display"]
        USB_TX["USB CDC Serial Stream\n921600 baud JSONL"]
    end

    ELM_BT["Mini ELM327 BT"] <-->|"SPP (~5-20 replies/s)"| OBD_SCHED
    OBD_SCHED -->|"FreeRTOS Queue\n(Fresh replies ONLY)"| USB_TX
    MPU_HW["MPU-6050 (0x68)"] -->|"I2C 100 kHz"| IMU_FIFO --> USB_TX
    OBD_SCHED -.->|"Latest RPM/Speed/ECT"| OLED_UI
    USB_TX ==>|"USB Cable"| LOGGER["Laptop or Android Head Unit\nLog File + GPS Rows"]
```

> **Why `921600` baud for logging instead of `115200`?**  
> At `200 Hz`, each JSON IMU line below is ~75 bytes, so the IMU alone needs ~15 KB/s ≈ **150,000 bit/s** (10 bits per byte on the serial line). That already overflows `115200`, and `230400` would leave only ~1.5× headroom. **`921600` baud** (supported by both `CP2102` and `CH340`) gives ~6× headroom. Alternative: send IMU samples as compact CSV (`I,10452,21,-8,994,12,-35,4`, ~30 bytes, raw integer counts), which fits even `230400`.  
> **Storage:** a week of 200 Hz JSON (~1.5 h of driving per day) is roughly **0.5 GB**; CSV is under half that. Check the head unit's free space.

### Step 5.1 — Benchmark & Tune the Two-Lane OBD Scheduler
Do **not** poll 10 PIDs equally! Benchmark these three steps in order while the engine idles:

1. **Baseline Test:** Poll `010C`, `010D`, `0111`, `0104` sequentially and count total replies per second.
2. **Response-Count Suffix (`1`) Test:** Send **`010C1`**, **`010D1`**, **`01111`**, **`01041`**. The trailing `1` tells the ELM327 to return immediately after 1 ECU answers instead of waiting out the `ATAT` timeout—on many clones this doubles your sample rate.
3. **CAN Multi-PID Frame Test:** Send **`010C0D1104`** (asks for RPM + Speed + Throttle + Load in a single CAN request!).
   * If the ECU returns a valid multi-byte `41 0C ... 0D ... 11 ... 04 ...` response, **use multi-PID requests for your Fast Lane!**
   * If your clone returns `NO DATA` or `ERROR` on multi-PIDs, fall back cleanly to single PIDs with the `1` suffix.
4. **Add the Slow Lane:** Interleave **one** slow-lane query every $N$ fast cycles:
   * Every `1 s`: `01051` (Coolant), `010F1` (IAT), `010B1` (MAP), `ATRV` (Voltage) — round-robin 1 per second or every few fast loops.
   * Every `3–5 s`: `01061` (STFT), `01071` (LTFT), `01031` (Fuel System Status).
   * Record your measured **Fast-Lane Hz** in the Stage 7 sheet (expect ~5–20 total replies/sec on BT clones).

### Step 5.2 — Timestamped Logging & Desk Replay Format
Emit each data source **only when a fresh sample arrives** (never duplicate stale OBD readings across 200 Hz IMU ticks!):

* **IMU Sample (`I`, 200 Hz):**  
  `{"t":10452,"k":"I","ax":0.021,"ay":-0.008,"az":0.994,"gx":0.12,"gy":-0.35,"gz":0.04}`
* **Fresh OBD Reply (`O`, on arrival):**  
  `{"t":10468,"k":"O","rpm":1840,"spd":38,"thr":19.6,"lod":34.1}` *(or `"ect":87`, `"map":48`, `"v":14.1` as each slow PID returns)*
* **Head Unit GPS Row (`G`, 1 Hz appended by Android logger):**  
  `{"t":10500,"k":"G","lat":12.9716,"lon":77.5946,"gspd":37.4,"brg":142.0}`

> **One clock for everything:** `t` is the ESP32's `millis()`. The Android logger must write GPS rows in that same time base: for each incoming ESP32 line, record `offset = android_elapsedRealtime - t` (keep the smallest offset seen over the last few seconds, since USB delay only ever adds time), then stamp each GPS fix as `t = location.getElapsedRealtimeNanos()/1e6 - offset`. Without this, speed breakers get geotagged at the wrong spot in Phase 4.

> **Logger app needed now:** the full companion app is Phase 2.2, but the week-long log needs a **minimal Android logger** in Phase 1: open the USB serial port (`usb-serial-for-android`), append every line plus 1 Hz GPS rows to a `.jsonl` file, start on `USB_DEVICE_ATTACHED`. Until it exists, record the 15-minute calibration drive on a laptop.

**Workflow:**
1. Record a **15-minute calibration drive** on your laptop serial terminal (or Android USB logger) first.
2. Once verified, let the Android Head Unit silently log **1 full week of normal driving** (commutes, flyovers, speed breakers, basement ramps) to a `.jsonl` folder on internal storage so every Phase 2–4 feature can be built and verified by replaying real logs at your desk!

---

## Stage 6: OBD-Corrected Road Grade & 5-Speed Gear Calibration (`Phase 1.5` & `1.6`)

### Step 6.1 — Implement & Verify OBD-Corrected Road Grade

```mermaid
flowchart LR
    OBD_V["OBD Speed v(t)"] -->|"Smoothed Derivative\n(1 s window)"| ADOT["Car Accel v_dot"]
    MPU_FX["MPU-6050 Forward f_x"] --> SUB["Compute (f_x - v_dot) / g"]
    ADOT --> SUB
    SUB --> ASIN["arcsin(...) - phi_mount"]
    TRIP["Out-and-Back Round Trip\n(Distance-Weighted Avg)"] -.->|"Self-calibrates\nphi_mount"| ASIN
    ASIN --> GRADE["True Road Grade theta_road"]
    MPU_FX --> FORCE["Save m * f_x Signal\n(Reused in Phase 4)"]
```

1. **Formula:**
   $$\theta_{\text{road}} = \arcsin\left(\frac{f_x - \dot v}{g}\right) - \varphi_{\text{mount}}$$
   * $f_x$: MPU-6050 forward accelerometer reading ($\text{m/s}^2$, low-pass filtered to reject engine/pothole vibration).
   * $\dot v$: time-derivative of OBD vehicle speed (converted to $\text{m/s}$ first!). **Do not take a raw difference:** speed arrives in whole km/h, so a single 1 km/h step over 1 s looks like 0.28 m/s², i.e. about **1.6° of fake grade**. Fit a straight line (least squares) to the last ~2 s of speed samples and use its slope.
   * **Align the two signals in time:** OBD speed reaches the ESP32 100–300 ms late over Bluetooth. Delay the low-passed $f_x$ by the same amount before subtracting (find the lag once by cross-correlating $f_x$ with $\dot v$ on a stop-and-go log). Without this, the grade spikes every time you start or stop accelerating.
   * $\varphi_{\text{mount}}$: constant mounting pitch offset of the MPU-6050 inside your center console.
2. **Self-Calibrate $\varphi_{\text{mount}}$:** Drive an **out-and-back loop** starting and ending at the exact same parking spot (net elevation change $= 0$). Compute the **distance-weighted average** of $(f_x - \dot v)/g$ across the round trip (discarding stationary/crawling segments $< 5\text{ km/h}$); that average is your exact $\varphi_{\text{mount}}$.
3. **Critical Acceptance Test (Desk Replay on Stage 5 Log):**
   * Find a **flat stretch** in your log where you accelerated briskly in 1st or 2nd gear.
   * Confirm the raw accelerometer alone would falsely spike to $+5^\circ$ to $+8^\circ$ (or more), while your corrected $\theta_{\text{road}}$ stays within **$\pm 1.0^\circ$ of $0^\circ$** in steady acceleration (allow up to $\pm 2^\circ$ for a second at the start and end of a gear change).
   * Confirm a known flyover ramp reads consistently positive climbing up and equally negative coming down the other side.

---

### Step 6.2 — 5-Speed Gear Calibration Drive
Find a quiet, flat, open stretch of road (morning/late evening) and cruise steadily for **3–5 seconds in each gear** above $10\text{ km/h}$. Only sample ratio $R = \frac{\text{RPM}}{\text{Speed (km/h)}}$ when `Speed >= 10` and acceleration is low ($|\dot v| < 0.3\text{ m/s}^2$):

| Gear | Safe Test Speed | Expected Amaze L12B3 Ratio ($R = \text{RPM}/\text{Speed}$) | Your Measured Band ($R_{\min} \text{--} R_{\max}$) |
| :---: | :---: | :---: | :---: |
| **1st** | $12\text{--}20\text{ km/h}$ | `125 – 145` | `_____ – _____` |
| **2nd** | $25\text{--}40\text{ km/h}$ | `68 – 78` | `_____ – _____` |
| **3rd** | $35\text{--}55\text{ km/h}$ | `45 – 52` | `_____ – _____` |
| **4th** | $50\text{--}70\text{ km/h}$ | `34 – 39` | `_____ – _____` |
| **5th** | $65\text{--}85\text{ km/h}$ | `27 – 31` | `_____ – _____` |
| **Neutral / Clutch In** | Any speed | $R$ outside all 5 bands (or drops toward idle) | Verified? `[ ]` |

* **Rule for Phase 2+:** Never trust the calculated gear below `10 km/h` (OBD speed is reported in coarse $1\text{ km/h}$ integer steps, making $R$ noisy at crawling speeds). Gear bands never need recalibrating for tyre wear (the ratio depends only on gear ratios). Do log `GPS Speed / OBD Speed` on a steady highway cruise: that ratio is `speed_cal`, which corrects distance, fuel economy and force maths (`{"cmd":"set","key":"speed_cal","val":1.03}`).

---

## Stage 7: Phase 1 Sign-Off Sheet & Troubleshooting

### A. Your Car's Recorded Phase 1 Baseline
Fill this in once and keep it in the repo (or firmware header) before starting Phase 2:

* **ELM327 BT Name / MAC / PIN:** `______________________` / `____`
* **Crank Survival Result (`Phase 0.3`):** `[ ] Survived (millis kept counting)` / `[ ] Reset (ACC cut during START)`
* **Active OBD Protocol (`ATDP`):** `______________________`
* **Supported PIDs (`0100` / `0120` / `0140`):** `__________` / `__________` / `__________`
* **PID `0110` (MAF) Supported?** `[ ] Yes` / `[ ] No (Use Speed-Density: MAP + IAT + RPM)`
* **PID `0600` (Mode 06 Misfire) Supported?** `[ ] Yes` / `[ ] No`
* **Trailing `1` (`010C1`) Works?** `[ ] Yes` / `[ ] No` | **Multi-PID (`010C0D1104`) Works?** `[ ] Yes` / `[ ] No`
* **Measured Fast-Lane Rate:** `______ replies/sec`
* **Calibrated Mounting Offset ($\varphi_{\text{mount}}$):** `________°`

### B. Common Phase 1 Issues & Quick Fixes

| Symptom | Likely Cause | Fix |
| :--- | :--- | :--- |
| **ESP32 powers on but no COM port on laptop** | Using a **charge-only** USB cable (missing `D+`/`D-` wires) or missing driver | Swap to a known data-sync USB cable; install `CP2102` or `CH340` driver. |
| **I2C scanner misses `0x3C`/`0x68` or freezes randomly** | `SDA` & `SCL` in the same CAT6 pair, `400 kHz` clock too fast, or shield grounded at both ends | Keep `SDA` (Blue) & `SCL` (Orange) in separate pairs, set `Wire.setClock(100000);`, ground foil at ESP32 end only. |
| **ELM327 returns `?` or `NO DATA` on `010C1` or `010C0D1104`** | Clone ELM327 firmware ignores trailing `1` or multi-PID frames | Drop multi-PID / trailing `1` in the scheduler and fall back to standard `010C`, `010D`, `0111`, `0104`. |
| **Flat-road hard acceleration shows negative or huge positive grade** | MPU-6050 `+X` axis pointed backward/sideways, or OBD speed $\dot v$ sign/units wrong | Convert OBD `km/h` to `m/s` (`/ 3.6`), verify desk tilt check (`+X` nose up gives `+fx`), then recompute $f_x - \dot v$. |
| **Head Unit does not see USB Serial after sleep** | Chinese Head Unit puts USB OTG port to sleep or re-enumerates slowly | Trigger USB permission/reconnect on `USB_DEVICE_ATTACHED` **and** a periodic check when `SCREEN_ON` fires. |
| **ESP32 fails to connect to ELM327 even with right MAC** | Phone or Android Head Unit auto-connected to `OBDII` first | Turn off BT temporarily on phone/HU, **"Forget"** `OBDII` permanently on both, then reboot ESP32. |
