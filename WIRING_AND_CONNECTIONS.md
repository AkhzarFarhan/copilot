# Complete Wiring, Bluetooth, Wi-Fi & USB Connection Architecture

This document defines the exact **wireless pairing topology** (preserving **Wireless Android Auto** between your Phone and the Chinese Head Unit) and the **pin-by-pin physical wiring** for the 2013 Honda Amaze Smart Co-Pilot.

---

## 1. Wireless & USB Connection Matrix (Android Auto Safe!)

### Why Your Wireless Android Auto Setup Changes Everything
On Chinese Android Head Units (running *ZLink*, *TLink*, *CarLetter*, or *Headunit Reloaded* for Wireless Android Auto):
1. Your **Android Phone** connects to the **Head Unit's Bluetooth** (for handshake & hands-free calls).
2. The **Android Head Unit starts a Wi-Fi Hotspot (Access Point)**, and your **Android Phone connects as a client** to that hotspot to stream Google Maps video & music (while your phone uses its own 4G/5G mobile data for internet).

**Golden Rule:** Neither the Head Unit nor your Phone should ever be forced to disconnect from each other to talk to the ESP32 or ELM327!

### Who Starts What & Who Connects to Whom

```mermaid
flowchart LR
    subgraph Phone_System ["Your Android Phone"]
        PH["Android Phone\n(4G/5G Mobile Data\n+ Google Maps)"]
    end

    subgraph HeadUnit_System ["Chinese Android Head Unit"]
        HU_WIFI["Head Unit Wi-Fi\n(HOTSPOT / AP HOST)"]
        HU_BT["Head Unit Bluetooth\n(Hands-Free / AA Handshake)"]
        HU_USB["Head Unit Rear USB Port\n(5V Power + USB Serial Host)"]
        HU_APP["Kotlin Co-Pilot Service\n(Floating Overlay over AA\n+ Car Speaker Chimes)"]
    end

    subgraph Car_Hardware ["ESP32 Hub & Car Sensors"]
        ESP["ESP32 Controller\n(BT Master + USB Device)"]
        ELM["Mini ELM327 OBD2\n(BT Classic Slave)"]
        I2C["I2C Bus + GPIO Sensors\n(MPU-6050, VL53L0X,\nOLED, Radar, 433MHz)"]
    end

    PH == "1. Wi-Fi Client\n(Wireless Android Auto Video/Audio)" ==> HU_WIFI
    PH -. "2. Bluetooth Pair\n(AA Handshake & Calls)" .-> HU_BT
    ELM -. "3. Isolated BT Classic SPP\n(PID Polling @ 15-20Hz)" .-> ESP
    ESP == "4A. Primary: USB Cable\n(Power + 115200 Baud JSON)" ==> HU_USB
    ESP -. "4B. Optional Wireless Backup:\nJoins Head Unit Hotspot (UDP)" .-> HU_WIFI
    I2C === ESP
```

### Detailed Pairing & Connection Pairs Table

| Link # | Connection Pair | Protocol / Band | Who is Host / Master (Starts It)? | Who is Client / Slave (Connects)? | Purpose & Why It Never Breaks Android Auto |
| :---: | :--- | :--- | :--- | :--- | :--- |
| **Link 1** | **Head Unit $\leftrightarrow$ Your Phone** | **Wi-Fi** (Hotspot) | **Android Head Unit** (Creates Wi-Fi Hotspot AP) | **Your Android Phone** (Connects to Head Unit AP) | Runs **Wireless Android Auto (Google Maps)** via ZLink/TLink. Untouched by our system! |
| **Link 2** | **Head Unit $\leftrightarrow$ Your Phone** | **Bluetooth** (HFP / A2DP) | **Android Head Unit** | **Your Android Phone** | Triggers Wireless Android Auto startup & handles phone calls. Untouched by our system! |
| **Link 3** | **ESP32 $\leftrightarrow$ Mini ELM327** | **Bluetooth Classic** (`SPP` Profile, 2.4 GHz) | **ESP32** (`BluetoothSerial` Master mode; initiates connection using ELM327 MAC address, PIN `1234` or `0000`) | **Mini ELM327 OBD2** (Passive Slave plugged into OBD2 port) | Completely isolated Bluetooth link! The Head Unit and Phone never have to pair with the ELM327. |
| **Link 4A (Primary)** | **Head Unit $\leftrightarrow$ ESP32** | **Wired USB 2.0** (`CP2102` / `CH340` Serial @ `115200` baud) | **Android Head Unit** (USB Host via spare Rear USB pigtail cable) | **ESP32** (USB Device; powered by the same cable!) | **100% Zero-Wireless-Conflict.** Powers the ESP32 on `ACC ON`, auto-launches the Kotlin service, and streams live JSON telemetry with `<2 ms` latency. |
| **Link 4B (Backup)** | **Head Unit $\leftrightarrow$ ESP32** | **Wi-Fi UDP / WebSocket** (2.4 GHz) | **Android Head Unit** (Uses the *same* Hotspot AP it already runs for Android Auto!) | **ESP32** (`WiFi.begin(HU_SSID, HU_PASS)` joins as a 2nd client alongside your phone) | If you ever don't want a USB data cable to the head unit, the ESP32 simply joins the Head Unit's *existing* hotspot and broadcasts UDP JSON packets to `255.255.255.255:4210`. |
| **Link 5** | **ESP32 $\leftrightarrow$ Home Receiver** | **433 MHz Sub-GHz RF** | **ESP32** (433 MHz Transmitter on `GPIO 25`) | **Home/Gate 433 MHz Receiver** | Triggers porch light / gate on arrival or sends parked hit-and-run alarm. Zero interference with 2.4 GHz Wi-Fi/BT. |

> [!IMPORTANT]
> **How the Kotlin App Shows Data While Wireless Android Auto is Full-Screen:**
> When *ZLink / TLink* is projecting Google Maps from your phone, it runs as a full-screen Android activity on the Head Unit. Because our Native Kotlin app uses Android's `SYSTEM_ALERT_WINDOW` (`TYPE_APPLICATION_OVERLAY`), its **Floating Telemetry Pill (`[ 3rd Gear | 88°C | 17.5 km/L ]`) floats directly on top of Android Auto's Google Maps**, and its **Shift Chimes play directly through the Head Unit's hardware audio mixer** right alongside your Android Auto music and navigation voice!

---

## 2. Power Distribution & Battery Protection Wiring

The 2013 Honda Amaze Petrol has a compact **35Ah 12V battery**. Wiring power properly ensures the system turns ON and OFF automatically with your key and never drains your battery.

```mermaid
flowchart LR
    subgraph Car_Power ["Honda Amaze Power Sources"]
        OBD_P["OBD2 Port (Under Driver Dash)\nPin 16: +12V Always-On\nPin 4 & 5: Chassis/Signal GND"]
        HU_USB_P["Head Unit Rear USB Port\n+5V ACC Switched (Turns OFF with Key)"]
        ACC_12V["12V Accessory Socket / Fuse Box\n+12V ACC Switched (For LEDs/Buzzer)"]
    end

    OBD_P -->|"Powers ELM327"| ELM_D["Mini ELM327 BT"]
    HU_USB_P ==>|"USB Cable: +5V & GND & Data"| ESP_P["ESP32 Board (VIN & USB)"]
    ESP_P -->|"Onboard 3.3V Regulator"| BUS_3V3["3.3V Rail:\n- I2C OLED\n- MPU-6050\n- VL53L0X"]
    ESP_P -->|"5V (VIN Pin)"| BUS_5V["5V Rail:\n- Microwave Radar (VIN)\n- 433 MHz RF TX (VCC)"]
    ACC_12V -->|"12V Positive"| LOAD_12V["12V Footwell LEDs / Piezo Buzzer\n(Switched by NPN Transistor on GND side)"]
```

### Power Rules to Follow
1. **ESP32 Power (`5V`):** Powered directly via the **USB cable connected to the Android Head Unit's rear USB port**. When you take the key out of the ignition, the Head Unit cuts USB 5V power, shutting down the ESP32, OLED, and sensors cleanly.
2. **3.3V Logic Sensors (`I2C OLED`, `MPU-6050`, `VL53L0X`):** Connect their `VCC` pins to the **ESP32's `3V3` pin** and their `GND` pins to **ESP32 `GND`**.
3. **5V Modules (`Microwave Radar RCWL-0516`, `433 MHz RF TX`):** Connect their `VIN`/`VCC` pins to the **ESP32's `VIN` (`5V`) pin** (which receives 5V from the USB cable).
4. **Solving the Mini ELM327 Battery Drain Permanently (See 3 Automatic Solutions Below):**
   * OBD2 **Pin 16** is wired to the Amaze's permanent $+12\text{V}$ battery rail. Left directly connected, a Mini ELM327 draws $35\text{--}65\text{ mA}$ nonstop and will drain the Amaze's small 35Ah battery in 5–7 days.
   * **Never switch the Ground pins (Pin 4/5)** of an OBD2 dongle (current can back-feed through the CAN bus pins). Always switch the **$+12\text{V}$ High-Side (Pin 16)** using one of the three automatic methods below!

### 3 Automatic Fixes for ELM327 Battery Drain (Set & Forget)

#### Method A: Use Your NPN + PNP Transistors as an Automatic High-Side Power Switch (Cost: ₹0)
Since your Mini ELM327 only draws $\sim 45\text{ mA}$ at $12\text{V}$, you can use **1 PNP transistor** (e.g., `BC557`, `2N2907`, `S8550`) + **1 NPN transistor** (e.g., `BC547`, `2N2222`, `S8050`) to automatically turn the ELM327 ON only when the **ESP32 has 5V USB power from the Android Head Unit**!

```text
OBD2 Pin 16 (+12V Permanent Battery)
        │
        ├───────────────────────────► Emitter (E)
        │                                │
  [ 10kΩ Pull-up ]                     [ PNP Transistor: BC557 / 2N2907 / S8550 ]
        │                                │
        ├──────[ 2.2kΩ Resistor ]───► Base (B)
        │                                │
        │                             Collector (C) ──► To Mini ELM327 Pin 16 (+12V Input)
        ▼
  Collector (C)
        │
ESP32 5V (VIN) or GPIO ──[ 4.7kΩ ]──► Base (B)         [ NPN Transistor: BC547 / 2N2222 ]
        │
  Emitter (E)
        │
       GND (Common Ground: ESP32 GND + OBD2 Pin 4/5)
```
* **How it works automatically:**
  * **Car Key OFF:** ESP32 has $0\text{V}$ $\rightarrow$ NPN is OFF $\rightarrow$ the $10\text{ k}\Omega$ resistor holds the PNP Base at $+12\text{V}$ $\rightarrow$ PNP is **100% OFF ($0.00\text{ mA}$ battery drain!)**.
  * **Car Key ON (`ACC`):** Head Unit USB powers ESP32 (`5V`) $\rightarrow$ NPN turns ON $\rightarrow$ pulls PNP Base current through the $2.2\text{ k}\Omega$ resistor $\rightarrow$ PNP switches ON and delivers $+12\text{V}$ to the Mini ELM327!

#### Method B: The 5-Inch "Fuse Box ACC Tap" on Pin 16 (Cleanest 1-Wire Mod)
In the 2013 Honda Amaze, the **interior under-dash fuse box** is located right beside the OBD2 port (above the driver's right shin).
1. Snap open the plastic shell of the Mini ELM327 (or use a cheap OBD2 male-to-female extension cable).
2. Disconnect/cut the internal pin going to **OBD2 Pin 16** (so it no longer touches permanent battery $+12\text{V}$).
3. Solder a short $15\text{ cm}$ wire from the ELM327's $+12\text{V}$ PCB pad to a **switched `12V ACC` fuse** (such as the Accessory Socket fuse) in the adjacent fuse box (or to the $+12\text{V}$ wire of the cigarette lighter socket).
4. **Result:** The ELM327 turns ON and OFF directly with your car key—zero transistors, zero relays, zero battery drain.

#### Method C: Tiny 5V Relay Module on an OBD2 Extension Cable
Wire a standard 5V relay module's coil to the ESP32's **`VIN` (`5V`)** and **`GND`**, and route **OBD2 Pin 16 ($+12\text{V}$)** through the relay's **Normally Open (`NO`)** and **Common (`COM`)** contacts. When the Android Head Unit powers the ESP32 over USB, the relay clicks ON and powers the ELM327.

---

## 3. Complete Pin-by-Pin Wiring Table (ESP32 NodeMCU / DevKit V1)

### A. Shared I2C Bus (`I2C OLED` + `MPU-6050` + `VL53L0X`)
All three I2C devices have different hardware addresses (`0x3C`, `0x68`, `0x29`), so they connect **in parallel** to the exact same four wires!

| Wire Color (Suggested) | ESP32 Pin | I2C OLED (`0x3C`) | MPU-6050 (`0x68`) | VL53L0X (`0x29`) | Placement in Car |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Red** | **`3V3`** ($3.3\text{V}$) | `VCC` / `VDD` | `VCC` | `VIN` / `VCC` | — |
| **Black** | **`GND`** | `GND` | `GND` (`AD0` left open or `GND`) | `GND` | — |
| **Blue** | **`GPIO 21`** (`SDA`) | `SDA` | `SDA` | `SDA` | Twisted pair with `SCL` if wire $> 40\text{ cm}$ |
| **Yellow** | **`GPIO 22`** (`SCL`) | `SCL` | `SCL` | `SCL` | Twisted pair with `SDA` |
| **Green** *(Optional)* | **`GPIO 19`** | — | `INT` (Interrupt) | — | For wake-on-impact / pothole spike |

* **Where to mount each I2C module:**
  * **I2C OLED:** Top of the steering column shroud (right in front of the speedometer glass) or corner of the dashboard.
  * **MPU-6050:** Double-sided tape **flat and level** inside the center console behind the gear shifter (`X-axis` pointing toward front bumper, `Y-axis` pointing left/right, `Z-axis` pointing up).
  * **VL53L0X:** Either right under the Android Head Unit bezel (for **touchless hand-wave volume/screen control**) OR under the driver's dash pointing down at the **clutch pedal arm** ($50\text{--}220\text{ mm}$ range).

---

### B. Direct GPIO Modules (`Microwave Radar` & `433 MHz RF`)

| Module | Module Pin | ESP32 Pin | Important Wiring Note |
| :--- | :--- | :--- | :--- |
| **Microwave Radar (`RCWL-0516`)** | `VIN` | **`VIN` (`5V`)** | Needs $4\text{--}28\text{V}$ input; `5V` from ESP32 `VIN` is ideal. |
| | `GND` | **`GND`** | Common ground with ESP32. |
| | `OUT` | **`GPIO 27`** | Outputs $3.3\text{V}$ `HIGH` when human motion is detected (safe for ESP32 GPIO directly). Hide behind plastic dash trim! |
| | `CDS` / `3V3` | *Leave unconnected* | Do not connect `3V3` on RCWL-0516 (that is an output, not an input). |
| **433 MHz RF Transmitter (`FS1000A` / `WL102`)** | `VCC` | **`VIN` (`5V`)** | Runs off 5V (or 12V for extra range). |
| | `GND` | **`GND`** | Common ground. |
| | `DATA` / `ATAD` | **`GPIO 25`** | Sends encoded 433 MHz packets via `rc-switch` library. |
| | `ANT` | **$17.3\text{ cm}$ Wire** | Solder a $17.3\text{ cm}$ quarter-wave wire to `ANT` for $40\text{--}60\text{ m}$ range. |
| **433 MHz RF Receiver** *(Optional in car, or keep at home)* | `VCC`, `GND`, `DATA` | `5V`, `GND`, `GPIO 33` *(via $10\text{k}/20\text{k}$ divider)* | Usually better used inside your house to receive alerts from the car! |

---

### C. Transistor Driver Circuits (Using Your NPN & PNP Transistors)

Never connect a 12V car wire, buzzer, or LED strip directly to an ESP32 pin ($3.3\text{V}$, max $20\text{ mA}$). Use your **NPN** (e.g., `BC547`, `2N2222`, `S8050`) and **PNP** (e.g., `BC557`, `2N3906`, `S8550`) transistors as shown below:

#### Circuit 1: NPN Low-Side Switch (Drives 5V/12V Buzzer or Footwell LED Strip)
Use this on **`GPIO 26`** for the **5 V active buzzer** (P1 alarms; boot chirp confirms wiring — note `GPIO 18` is the DS18B20 bus, do not use it):

```text
   +5V or +12V (Accessory Socket)
        │
        ▼
  [ + Buzzer OR 12V LED Strip - ]
        │
        ├──────────► Collector (C)
        │              │
ESP32 GPIO 26 ──[ 1kΩ Resistor ]──► Base (B)   [ NPN Transistor: 2N2222 / BC547 ]
                       │
                     Emitter (E)
                       │
                      GND (Common Ground: ESP32 GND + Car 12V GND)
```
* **How it works:** When `GPIO 26` outputs $3.3\text{V}$ (or PWM), the NPN transistor switches ON and connects the negative lead of the LED strip/buzzer to Ground.

#### Circuit 2: Safe 12V Car Signal Reader (Optional — Reads Door Switch, Reverse Gear Lamp, or Parking Lights)
For the **ILL dimming** reader (headlight illumination wire behind the Android stereo → `GPIO 25`, dims the OLED) and the handbrake reader (`GPIO 27`), without risking $14.4\text{V}$ spikes reaching the ESP32:

```text
Car 12V Wire (e.g., Reverse / Illumination Wire behind Head Unit)
        │
  [ 10kΩ Resistor ]
        │
        ├──────────► Base (B)
        │              │
  [ 10kΩ Pulldown ]    ├── Collector (C) ──────► ESP32 GPIO 32 (Configured as INPUT_PULLUP)
        │              │
        ▼            Emitter (E)
       GND ────────────┴───────────────────────► ESP32 GND
```
* **How it works:** The ESP32 pin (`GPIO 32`) only ever sees its own internal $3.3\text{V}$ pull-up or $0\text{V}$ (`GND`). When the car's $12\text{V}\text{--}14.4\text{V}$ wire goes HIGH, the NPN transistor pulls `GPIO 32` cleanly to `GND` (`LOW`), providing 100% voltage isolation!

---

## 4. Physical Placement Map in the 2013 Honda Amaze

> 📐 **Visual blueprints:** [bird's-eye view](diagrams/dashboard_birdview.svg) · [driver's-eye view](diagrams/dashboard_driver_view.svg) · [ESP32 hub detail](diagrams/detail_esp32_hub.svg) · [footwell/fuse/OBD detail](diagrams/detail_driver_footwell.svg) · [binnacle+console detail](diagrams/detail_binnacle_console.svg) · [harness routing chart](diagrams/harness_routing.svg) — drawn to the current firmware pin map (D21/D22 I2C, D18 DS, D25 ILL, D26 buzzer, D27 handbrake).

1. **OBD2 Port (Driver Footwell, right side near hood release):** Plug in the **Mini ELM327 Bluetooth**.
2. **Behind the Android Head Unit / Inside Glovebox:**
   * Route one of the Head Unit's **Rear USB cables** into the space behind the glovebox or center console tray.
   * Place the **ESP32 enclosure** here (along with the **Microwave Radar**, which sees right through the thin plastic console wall, and the **433 MHz RF TX**).
   * Plug the ESP32 into that Rear USB cable.
3. **Center Console (Flat Floor beneath AC controls):** Stick the **MPU-6050** flat inside the console box so it measures true vehicle pitch (hill incline) and G-forces without dashboard vibration.
4. **Steering Column Shroud (or Dash Corner):** Run a thin 4-core cable (`3V3`, `GND`, `SDA`, `SCL`) to the **I2C OLED**.
5. **Under Android Screen Bezel (or Above Clutch Pedal):** Mount the tiny **VL53L0X** on the same 4-wire I2C bus.
