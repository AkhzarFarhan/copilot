# Phase 0–1 Wiring Guide — Diagrams, Pin 16 & Pre-Wiring Checks

Companion to Phase 0 and Phase 1 of [**MASTER_PLAN.md**](MASTER_PLAN.md). It covers:
1. Which way round the OBD2 pins are numbered (the Pin 16 question).
2. The full wiring diagram for the 2013 Honda Amaze.
3. The flat CAT6 harness pair assignment.
4. Multimeter checks to do before cutting or tapping anything.
5. Review notes on the latest MASTER_PLAN change.

**What is verified and what isn't:**
* **OBD2 pin numbering and functions** come from the SAE J1962 standard and apply to every OBD2 car.
* **Fuse 13 (accessory socket, 15 A)** comes from the 2013 Amaze owner's-manual fuse chart as reproduced by [StartMyCar](https://www.startmycar.com/honda/amaze/info/fusebox/2013). Confirm it on the label inside your fuse-box lid before tapping it.
* **Wire colours and connector numbers** behind the dash are only in Honda's service manual, which isn't publicly available. Identify every wire with a multimeter (section 4).

---

## 1. Pin 16: Circuit Side or Pin Side?

![OBD2 pin 16 orientation](diagrams/obd2_pin16_orientation.svg)

Always hold the connector with the **wider row on top**. Then:

| What you are looking at | Pin 1 | Pin 16 |
| :--- | :---: | :---: |
| **Car's socket** (female), face-on under the dash | Top-left | **Bottom-right** |
| **ELM327 plug, looking at the metal prongs** (a photo of the pins) | Top-right | **Bottom-left** |
| **ELM327 opened, looking at the circuit board / solder side** | Top-left | **Bottom-right** |

The plug's prong face is a mirror image of the car's socket, because the two faces meet each other. Looking at the plug from behind (the circuit side) flips it back, so it matches the car's socket.

The earlier chart in [ELM327_BATTERY_DRAIN_FIX.md](ELM327_BATTERY_DRAIN_FIX.md) showed the socket/circuit-side numbering but labelled it "male side". That mix-up is the source of the confusion; it is now corrected.

**Orientation-proof rule** (works on any photo, any angle):
1. Find the **CAN pair**: two pins stacked one above the other (6 on top, 14 below).
2. **Pins 4 and 5** are the two side-by-side pins in the wide row, on the other side of pin 6.
3. **Pin 16** is the **corner pin of the narrow row, at the same end as the CAN pair**. On a mini ELM327 the narrow row usually has only 14, 15 and 16 fitted next to each other; 16 is the outermost.

**Prove it before cutting:**
* **In the car (key OFF):** multimeter on DC volts, black probe on pin 4, red probe on pin 16 → about 12.5 V. Other pins read near 0 V (the CAN pins 6 and 14 may show up to ~2.5 V if a module is awake).
* **On the dongle (unplugged):** continuity mode. Pins 4 and 5 beep to each other. Pin 16 does **not** beep to 4 or 5, and its trace leads to a diode and the voltage regulator.

---

## 2. Wiring Diagram

![Phase 0–1 wiring diagram](diagrams/phase1_wiring.svg)

**Power paths:**
* **ELM327:** pin 16 prong isolated; its +12 V pad is fed from fuse 13 (accessory socket, ACC) through the **2 A** upper slot of an add-a-circuit tap. Grounds and CAN still come through pins 4, 5, 6 and 14.
* **ESP32 + sensors:** powered by the head unit's rear USB, which follows ACC.
* **INA226 (optional, only if Phase 0.3 passes):** `VBUS` must see the **permanent** +12 V to capture the cranking dip. Take it from wire 16 of an OBD2 extension lead through a **1 A inline fuse**. An ACC feed would go dead exactly while cranking.

---

## 3. Flat CAT6 Harness — Pair Assignment

Each signal shares a pair with a supply or ground return, as MASTER_PLAN 0.2 specifies.

| CAT6 Pair | Solid Colour | White-Stripe Colour | ESP32 End | Sensor End |
| :--- | :--- | :--- | :--- | :--- |
| **Blue** | `SDA` | `GND` | `GPIO 21` / `GND` | OLED + MPU-6050 `SDA` / `GND` |
| **Orange** | `SCL` | `3V3` | `GPIO 22` / `3V3` | OLED + MPU-6050 `SCL` / `VCC` |
| **Brown** | MPU `INT` (optional) | `GND` | `GPIO 19` / `GND` | MPU-6050 `INT` / `GND` |
| **Green** | Spare in Runs A/B | Spare | — | A separate 0.5 m piece is **Run C** (ELM327 12V); see [PHASE_1_EXECUTION_GUIDE.md](PHASE_1_EXECUTION_GUIDE.md) Step 1.2 |
| **Foil shield** | — | — | `GND` only | Cut back and insulate |

* Run the bus at `Wire.setClock(100000);`. The OLED and MPU-6050 modules each carry pull-up resistors; together they should come to roughly 2.2–4.7 kΩ. If you see I2C errors on a long run, add 4.7 kΩ pull-ups at the ESP32 end.
* Keep the **12 V ELM327 feed out of the I2C runs**: it goes in its own separately cut piece of cable (Run C), never as spare cores alongside `SDA`/`SCL` (see section 5).

---

## 4. Pre-Wiring Checks (Multimeter, Key Out Unless Stated)

| # | Check | Expected |
| :---: | :--- | :--- |
| 1 | OBD pin 16 to pin 4, key OFF | ~12.5 V (permanent battery) |
| 2 | Fuse 13 test points, key OFF | 0 V on both sides |
| 3 | Fuse 13 test points, key in ACC | ~12 V on both sides → this is an ACC fuse |
| 4 | Fuse 13, key cranking (helper turns the key) | Note whether it drops to 0 V: tells you if ACC is cut during START |
| 5 | Head unit USB 5 V while cranking (Phase 0.3) | ESP32 `millis()` keeps counting → no reset |
| 6 | After the ELM327 mod, current draw with key OUT | 0.00 mA (meter in series on the ACC lead) |
| 7 | After the ELM327 mod, key in ACC | ELM327 LED on; ESP32 connects within a few seconds |

On the add-a-circuit tap, the side of the fuse slot that reads 12 V with the fuse **removed** is the supply side. Insert the tap so its pigtail lead is on the other (load) side; otherwise the 2 A fuse doesn't protect the new wire.

---

## 5. Review of the Latest MASTER_PLAN Change

The starter shopping list, the CAT6 rules and the cabin-only INA226 option are good additions. Four refinements:

1. **Flat CAT6 is usually solid-core.** Solid copper cracks at solder joints under constant vibration. Heat-shrink helps; also anchor the cable with a zip tie 2–3 cm from every joint so the joint itself never flexes. If you can, use a stranded patch cable instead. Many cheap "flat CAT6" cables also have untwisted, parallel conductors; at 100 kHz over 1–2 m that's still fine.
2. **Don't run the ELM327's 12 V feed inside the I2C harness.** If the cable chafes, 12 V touching `SDA`/`SCL` destroys the ESP32 and both sensors. Use a separate wire for the 12 V run: either stranded 22–24 AWG or a separately cut piece of the CAT6 (Run C in the execution guide), strain-relieved at every joint.
3. **The INA226 needs a permanent +12 V source, not just "inside the cabin".** Phase 0.3 passing means the ESP32 survives cranking, but `VBUS` must also be on a feed that stays live while cranking: the OBD extension's wire 16 through a 1 A fuse, as drawn above. Tie `IN+` and `IN−` to `VBUS` so no current flows through the module's on-board shunt. `VBUS` is rated to 36 V, so the fuse plus the car's own transient suppression is normally enough; add a 24 V TVS diode to ground if you want extra margin.
4. **The 13.8–14.4 V alternator range conflicts with Phase 2.8.** Hondas of this era can lower charging voltage to save fuel, so 12.6–13.2 V while cruising may be normal. Use the baseline logged in Phase 2.8 instead of a fixed range.

**Missing from the starter list:** a basic digital multimeter (~₹300, required for every check in section 4), a 1 A inline fuse holder if you add the INA226, and an OBD2 male-to-female extension (~₹150–200) if you'd rather not open the ELM327.
