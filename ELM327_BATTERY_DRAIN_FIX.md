# Mini ELM327 OBD2 Battery Drain Fix: The "1-Wire ACC Reroute" Guide

This guide provides a detailed, step-by-step walkthrough for modifying your **Mini ELM327 Bluetooth OBD2 adapter** (or an OBD2 extension cable) so that it only powers on when your **2013 Honda Amaze** is in `ACC` or `ON` mode, completely eliminating parasitic battery drain when parked.

---

## 1. Why Does the Mini ELM327 Drain the Battery?

The standard 16-pin OBD2 port in most vehicles (including the 2013 Honda Amaze) provides unswitched, continuous battery power:
* **Pin 16:** Connected directly to the `+12V` battery rail (`BACK UP` / `OBD` line).
* **Pins 4 & 5:** Chassis Ground and Signal Ground.

```text
Factory Behavior:
Car Battery (+12V Continuous) ───► OBD2 Pin 16 ───► ELM327 Internal Regulator & Bluetooth (Always ON: 35–65 mA)
```

In the 2013 Honda Amaze (1.2L Petrol), the factory battery capacity is only **35Ah**. A constant parasitic draw of ~50 mA consumes ~1.2 Ah per day. Combined with the car's native ECU/alarm standby current (~20 mA), the battery will be severely drained or unable to crank after 5–7 days of parking.

---

## 2. The Solution: Switched +12V (ACC) Reroute

Instead of taking continuous power from Pin 16, we cut that connection and feed switched `+12V` (Accessory/Ignition power) into the ELM327.

```text
Modified Behavior:
Car Battery (+12V Continuous) ───► OBD2 Pin 16 ───► [DISCONNECTED / ISOLATED]

Car Key ACC/IGN (+12V Switched) ─────────────────► ELM327 Internal Regulator (0.00 mA when parked!)
```

> [!WARNING]
> **Never switch Ground (Pins 4/5) instead of +12V!**  
> If you disconnect Ground while leaving +12V connected, current can seek alternative return paths through the CAN bus lines (Pins 6 & 14) or K-line ESD clamping diodes into the car's ECU, risking bus errors or module damage. **Always switch the +12V line (High-Side).**

---

## 3. Implementation Options

### Option A: Internal Modification of the Mini ELM327 (Cleanest & Standalone)

#### Tools & Materials Needed:
* Mini ELM327 Bluetooth dongle
* Small flathead screwdriver or utility blade
* Soldering iron & solder
* ~1 meter of thin insulated wire (22–24 AWG)
* Wire stripper & insulation tape / heat-shrink tube

#### Step 1: Open the Plastic Casing
1. The plastic shell (blue or black) is secured with internal snap clips along the center seam.
2. Carefully insert a thin flathead screwdriver into the seam around the connector collar and twist gently.
3. The shell will separate into two halves, exposing the circuit board(s).

#### Step 2: Locate Pin 16 on the Connector
Hold the dongle with the **wider row on top**. Where pin 16 appears depends on which side you look at:

![OBD2 pin 16 orientation](diagrams/obd2_pin16_orientation.svg)

**Looking from the circuit-board side (opened dongle), or at the car's socket:**
```text
          Wide Top Edge
    ┌───┬───┬───┬───┬───┬───┬───┬───┐
    │ 1 │ 2 │ 3 │ 4 │ 5 │ 6 │ 7 │ 8 │
    ├───┼───┼───┼───┼───┼───┼───┼───┤
    │ 9 │ 10│ 11│ 12│ 13│ 14│ 15│ 16│ ◄── PIN 16 (bottom-right)
    └───┴───┴───┴───┴───┴───┴───┴───┘
         Narrow Bottom Edge
```

**Looking straight at the dongle's metal prongs (mirror image):**
```text
          Wide Top Edge
    ┌───┬───┬───┬───┬───┬───┬───┬───┐
    │ 8 │ 7 │ 6 │ 5 │ 4 │ 3 │ 2 │ 1 │
    ├───┼───┼───┼───┼───┼───┼───┼───┤
    │ 16│ 15│ 14│ 13│ 12│ 11│ 10│ 9 │
    └───┴───┴───┴───┴───┴───┴───┴───┘
      ▲ PIN 16 (bottom-left)
```
* **Orientation-proof rule:** pin 16 is the corner pin of the narrow row, at the same end as the vertically stacked CAN pair (6 above 14). On a mini ELM327 the narrow row usually has only 14, 15, 16 fitted; 16 is the outermost.
* **Confirm with a multimeter before cutting:** pins 4 and 5 beep to each other; pin 16 does not beep to them and leads to a diode. See Step 1.1 of [PHASE_1_EXECUTION_GUIDE.md](PHASE_1_EXECUTION_GUIDE.md).

#### Step 3: Disconnect Pin 16 Prong from the PCB
1. Trace the metal prong of Pin 16 to where it solders onto the PCB pad.
2. **Cut or Desolder:**
   * Cut the metal leg right above the PCB using small flush cutters, OR
   * Desolder the pin leg and bend it outward so it can no longer make contact with the pad.
3. Verify with a multimeter that there is **infinite resistance (open circuit)** between the Pin 16 male prong and the PCB pad.

#### Step 4: Solder the New ACC Input Wire
1. Solder your 1-meter wire directly to the **PCB pad where Pin 16 originally connected** (this trace leads to a reverse-polarity protection diode and the onboard step-down voltage regulator).
2. Cut a small relief notch in the edge of the plastic shell for the wire to pass through.
3. Reassemble the plastic casing.

---

### Option B: Modifying an OBD2 Extension Cable (Zero Modification to Dongle)

If you prefer not to open or solder inside the ELM327:
1. Purchase a standard **16-pin Male-to-Female Flat OBD2 Extension Cable** (~₹150–₹200).
2. Locate **Wire #16** in the ribbon cable.
3. **Cut only Wire #16:**
   * Insulate the cut end leading to the male plug (car port side) with heat-shrink or tape.
   * Strip the cut end leading to the female socket (ELM327 side).
4. Solder or crimp your 1-meter extension wire to this ELM327-facing wire.

---

## 4. Connecting to Switched +12V ACC in the 2013 Honda Amaze

In the 2013 Honda Amaze, the driver's under-dash cabin fuse box is located directly above and to the right of the OBD2 port (near the driver's right knee / hood release lever).

```mermaid
flowchart LR
    A["Fuse Box / ACC Line"] -->|"12V Switched"| B["Add-A-Circuit Fuse Tap\n(with 2A Fuse)"]
    B -->|"1-Meter Wire"| C["Modified Pin 16 Input\n(ELM327 or Extension Cable)"]
    D["OBD2 Port (Pins 4, 5, 6, 14)"] -->|"CAN & GND"| E["Mini ELM327"]
```

### Method 1: Using an Add-A-Circuit Fuse Tap (Recommended, Fully Reversible)
1. Get a **Mini / Low-Profile Mini Add-A-Circuit Fuse Tap** (~₹100).
2. Locate the **Accessory Socket / Cigarette Lighter** fuse on the fuse box diagram (typically labeled `ACC` / `ACCESSORY`, 15A).
3. Pull out the factory fuse and place it into the **lower slot** of the fuse tap (maintains the original circuit).
4. Insert a **2A or 3A fuse** into the **upper slot** of the fuse tap (protects the ELM327 wire).
5. Plug the fuse tap into the fuse box slot, and crimp your ELM327 wire to the tap's pigtail.

### Method 2: Tapping the 12V Accessory Socket Harness
1. Access the wiring behind the 12V power outlet located in the lower center console.
2. Identify the switched `+12V` wire (verify with a multimeter: `0V` when key is off, `12V` in `ACC`/`ON`).
3. Connect your wire using a T-tap or soldered splice, and add an **inline 2A fuse holder** near the connection point.

---

## 5. Verification Checklist

1. **Key OFF:**
   * Plug the modified ELM327 into the OBD2 port.
   * **Expected:** All LEDs on the ELM327 remain completely dark. Bluetooth scanner / ESP32 will not find the device. Current draw from battery is **0.00 mA**.
2. **Key in ACC or ON:**
   * **Expected:** Power LED on ELM327 lights up immediately. Bluetooth broadcast starts within 1–2 seconds. ESP32 pairs and begins polling engine data.
3. **Key OFF Again:**
   * **Expected:** ELM327 shuts down instantly.
