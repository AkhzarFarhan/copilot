# Idea Review & Shortlist — What's Actually Worth Building

A critical pass over **every idea in this repository** (README, MASTER_PLAN, both sensor documents, the audio engine spec) plus the follow-up brainstorm. Each idea was checked against four filters:

1. **Physics:** does the sensor actually work in a moving car, in Indian sun, rain, dust and heat?
2. **Power:** is the hardware even switched on at the moment the feature needs to run?
3. **Data rate:** can a Bluetooth ELM327 deliver the data fast enough?
4. **Value:** does it solve a real problem on *this* car better than a cheap off-the-shelf product?

## The Conclusion in One Paragraph

The existing plan mostly grows by adding sensors, and about half of those sensors fail one of the filters above. The strongest ideas need **almost no new hardware**. The ELM327, the MPU-6050, the head unit's own GPS and **memory over time** can do things no single sensor can: learn which speed breakers on your routes scrape your car, notice your engine drifting away from its own normal, measure how much heat your clutch absorbs, and estimate how hot your brakes are on a ghat descent. **Sensors tell you what is happening now; memory tells you what is changing.** That is where this project can beat factory cars.

---

## Part 1 — Fix These First (They Break Several Existing Ideas)

### Problem 1: Parked features have no power

The battery-drain design ([WIRING_AND_CONNECTIONS.md](WIRING_AND_CONNECTIONS.md) §2) powers the ESP32 from the head unit's USB port, which switches off with the key. That is right for the 35Ah battery, but it means the ESP32 is **off whenever the car is parked and before the key turns**. These planned features cannot work as written:

| Planned Feature | Where | Why It Cannot Work |
| :--- | :--- | :--- |
| Radar sentry / parked intrusion alert | README Idea H, MASTER_PLAN 3.3 | ESP32 is unpowered when parked. |
| Parked hit-and-run alert over 433 MHz | README Idea H | Same, and cheap 433 MHz ASK modules are unreliable through the concrete of a basement or stilt parking. |
| Footwell "welcome" fade when the door opens | MASTER_PLAN 3.2 | The door opens before the key turns. |
| Door-edge anti-ding sensor | SENSOR_ASSESSMENT §1 | Doors open after the key comes out. |
| Pre-crank battery check & cranking-dip analysis | README Idea F, MASTER_PLAN 5.2 | The ELM327 needs seconds to connect, and on most cars (Hondas included) the ACC circuit is cut while cranking. Whether your head unit keeps USB alive through a crank must be tested: log `millis()` across an engine start. |

**Recommendation:** keep the co-pilot an **ignition-on system** and remove parked features from the core plan.
* **Battery health:** buy an always-on BLE battery monitor (BM2/BM6-style, ~1–2 mA). It records crank dips and overnight drain on its own, and the head unit app can read its history over BLE every time you start the car.
* **If you really want parked alerts,** treat it as a separate project: an always-on low-quiescent supply, a low-voltage cutoff (stop at 12.2V), and a link that actually reaches your home (LoRa on India's licence-free 865–867 MHz band, not 433 MHz ASK). Or buy a dashcam with parking mode and a hardwire kit.

### Problem 2: The ELM327 is slower than the plan assumes

The README streams 10 Hz JSON frames with 15+ fields, but a clone Bluetooth ELM327 delivers roughly **5–20 PID replies per second in total**, shared across every PID. Poll ten PIDs equally and each one updates about once or twice a second. Most frames would repeat stale values, and anything that needs tight timing (shift beeps, rev-matching, synthesized engine sound) arrives 100–300 ms late.

Fixes, in order of payoff:
1. **Two-lane scheduler:** RPM, speed, throttle and load on every cycle; coolant, IAT and MAP once a second; fuel trims every few seconds; battery voltage via `ATRV` (answered by the ELM327 itself, no CAN round trip).
2. **Response-count suffix:** send `010C1` instead of `010C`. The trailing `1` tells the ELM327 to return as soon as one ECU answers instead of waiting out its timeout. On many clones this alone doubles the rate.
3. **Multi-PID requests:** on CAN, `010C0D1104` asks for four PIDs in one frame (up to six are allowed). Test whether your clone and ECU support it.
4. **Later:** passive CAN listening (Part 4).

### Problem 3: The incline math is wrong whenever the car accelerates

An accelerometer cannot tell a slope from acceleration. Accelerating at 0.1 g on a flat road reads as a **+5.7° incline**, and a complementary filter with a ~1 s time constant converges to that error within a couple of seconds. So the existing rules misfire exactly when they matter: `Incline > +3.5°` triggers the lugging alarm during ordinary acceleration, and `Incline < +2°` blocks upshift advice while you accelerate in a low gear.

Fix: subtract the car's real acceleration, which OBD speed provides:

$$\theta_{\text{road}} = \arcsin\left(\frac{f_x - \dot v}{g}\right) - \varphi_{\text{mount}}$$

where $f_x$ is the accelerometer's forward reading and $\dot v$ is the smoothed derivative of OBD speed. The mounting offset $\varphi_{\text{mount}}$ calibrates itself: over any round trip your net elevation change is zero, so the **distance-weighted average** of $(f_x - \dot v)/g$ is exactly the mounting angle. The MPU-6050 no longer needs to be mounted perfectly flat.

A bonus from the same physics: $f_x$ already contains gravity's pull along the slope, so $m \cdot f_x$ is the total non-gravity force on the car (tyre force minus drag and rolling resistance), with the slope already accounted for. The clutch, brake and power ideas below are all built on it.

### Process: log first, then build on replays

Every idea below is an algorithm over the same streams: OBD PIDs, ~200 Hz IMU, and head-unit GPS. Build the logger first, record a week of normal driving to the head unit, and develop each algorithm at your desk by replaying the logs. Debugging a clutch-slip detector while driving is slow and unsafe; on a replay it takes minutes.

On day one, also ask the ECU what it supports, because Indian-market ECUs from 2013 vary: `0100`, `0120`, `0140` (supported PIDs), `0600` (self-test results), `03` / `07` (stored / pending codes), `ATDP` (protocol), `ATRV` (voltage). Save the answers; several ideas below depend on them.

---

## Part 2 — The Shortlist

Ranked by value for this car on Indian roads. Five of the seven need **no new hardware**.

| # | Idea | Problem It Solves | New Hardware | Effort |
| :---: | :--- | :--- | :---: | :---: |
| 1 | **Engine Doctor** | The check-engine lamp is a mystery, and slow faults go unnoticed until it lights. | None | Medium |
| 2 | **Overheat Early Warning** | No temperature gauge; a dead radiator fan cooks engines in traffic. | None | Low |
| 3 | **Speed-Breaker Memory** | Unmarked breakers scrape a loaded Amaze. | None | Medium |
| 4 | **Clutch Heat Meter** | Clutch life depends on habits you cannot see. | None (₹30 optional) | Medium |
| 5 | **Ghat Descent Coach** | Brake fade on long hill descents. | None | Medium |
| 6 | **Tactile Control Knob** | Touch-only head unit volume needs eyes off the road. | ₹100 | Low |
| 7 | **Tyre Slow-Leak Detection** | Punctures are common; driving on a flat ruins the tyre. | ₹2,000–4,000 | Low |

### 1. Engine Doctor — the car notices when it drifts from its own normal

**Problem:** when the check-engine lamp lights, you get a code with no context; before it lights, you get nothing. And because the ESP32 owns the ELM327, phone apps like Car Scanner cannot connect without unpairing it.

**What it does:**
* **Codes in plain language, with context.** Reads stored (`03`), pending (`07`) and freeze-frame (`02`) data. Pending codes matter most: many Honda faults need two consecutive drives to light the lamp, so a pending code is a one-drive early warning. At key-on: *"New pending code P0302, cylinder 2 misfire. Not urgent. If it repeats, swap the ignition coils of cylinders 2 and 3 and see whether the code follows."* Always save the freeze frame before clearing (`04`), because clearing erases it.
* **Per-cylinder misfire counters** (if `0600` shows support). The ECU counts misfires per cylinder (Mode 06, MIDs `A2`–`A5`) long before they cross the lamp threshold. A rising count on one cylinder means a plug or coil, weeks early. This replaces the "engine-mounted second IMU" idea.
* **Fuel-trim fingerprint.** Once a day, log long-term + short-term fuel trim at warm idle and at a steady 60–80 km/h. The pattern tells the story:
  * Lean at idle, normal at cruise → vacuum leak (PCV hose, intake gasket).
  * Lean everywhere → fuel delivery (filter, pump, injectors) or a weak MAP sensor.
  * Drifting rich → leaking injector or tired O2 sensor.

  Flag when the 7-day average moves more than ~5% from your car's own baseline.
* **Thermostat check.** Log warm-up time to 80°C against outside temperature. If warm-up gets much slower, or highway temperature sags in cool weather, the thermostat is sticking open.

**Why it's good:** zero hardware, it catches the most common faults of an ageing petrol engine (coils, plugs, vacuum leaks, thermostats), and it compares the car to **itself** instead of generic thresholds.

### 2. Overheat Early Warning that learns your radiator fan

**Problem:** the Amaze only lights the red `H` lamp when coolant is already past ~112°C. The planned fix (a numeric gauge plus an alarm at 103°C) helps, but the most common cause of overheating in city traffic (a dead radiator fan, relay or fuse) shows up earlier as a **pattern**.

**How:** in idling traffic, a healthy cooling system makes a sawtooth: temperature climbs to the fan's switch-on point, the fan pulls it down a few degrees, and it repeats. The system learns your car's sawtooth (for example 92 → 97 → 92°C) over the first weeks. Then:
* **Past your learned peak +3°C while stationary and still rising** → *"Radiator fan may not be running."* This fires around 100°C, minutes before the `H` lamp.
* **Rising at highway speed,** where airflow alone should cool the engine → coolant loss, water pump, or thermostat stuck shut → *"Pull over safely and switch off."*
* The spoken advice includes what buys time: *"AC off, heater full hot, blower full"*, which dumps engine heat into the cabin.

**Why it's good:** it turns the car's biggest missing gauge into a warning that knows the likely cause, not just the number.

### 3. Speed-Breaker & Pothole Memory

**Problem:** Indian roads are full of unmarked speed breakers. A loaded Amaze (165 mm clearance) scrapes many of them, and Google Maps does not warn. The planned under-bumper ToF sensor cannot help: at 10 km/h its beam lands about **0.1 s** ahead of the bumper, far less than human reaction time.

**How:** detect road features with the MPU-6050 (~200 Hz from its FIFO) and remember where they are using the head unit's GPS.
* **Breaker signature:** a vertical spike, then a second spike exactly *wheelbase ÷ speed* later (front axle, then rear axle: 2.405 m ÷ 5.6 m/s ≈ 0.43 s at 20 km/h). This double-hit pattern rejects door slams, passengers shifting in their seats, and engine shudder.
* **Pothole vs. breaker:** a breaker pitches the car symmetrically; a pothole hits one side, so the gyro shows a roll spike. Store the type.
* **Scrape detection:** a sharp high-frequency burst at the moment of the hit marks that breaker as "scrapes".
* **Clustering:** merge events within ~15 m that share a heading (±30°). Confidence grows with every repeat hit and decays when you pass at speed with no hit (the breaker was removed, or the monsoon pothole was filled). Use a speed-adaptive threshold, since a breaker crossed slowly gives a smaller spike.
* **Warning:** about 5 s before a known breaker, and **only if you are faster than the speed you previously crossed it comfortably**. Scrape-marked ones get *"Scraper ahead — crawl."* No nagging when you are already slow.

Mappls (MapmyIndia) warns about some mapped breakers; this learns the unmarked ones on *your* routes and their severity *for your car's clearance*. After two or three drives, it knows every breaker on your commute.

### 4. Clutch Heat Meter

**Problem:** a clutch replacement is one of the biggest bills on a city-driven manual, and the wear depends almost entirely on habits you cannot see: slow launches, slipping the clutch on ramps, crawling on the half-clutch in traffic.

**How:** whenever the clutch slips, it turns power into heat. That power is the torque through the clutch times the speed difference across it, and both can be computed:
* **Slip speed** = engine RPM − the RPM the wheels imply in the gear being engaged. The gear is only known **after** lock-up, when the RPM/speed ratio settles into its band, so buffer the slip phase and compute it retroactively. This also catches starts in 2nd gear.
* **Clutch torque** from the accelerometer rather than the ECU's rough load %: tyre force = $m f_x + F_{\text{roll}} + F_{\text{drag}}$ (slope already included), times wheel radius, divided by the overall gear ratio.

$$E_{\text{slip}} = \int T_{\text{clutch}} \cdot (\omega_{\text{engine}} - \omega_{\text{gearbox}})\,dt$$

Rough numbers for this car: a normal flat launch ≈ 3–6 kJ; a slow start on a steep basement ramp ≈ 20–40 kJ; 30 s of crawling on the half-clutch ≈ 15–25 kJ. Show **kJ per km** as a trend, a per-trip number, and the few **places** where you heat the clutch most (geotagged, like the breaker map). A 1.5 s launch sampled at ~5 Hz gives 7–8 points, which is enough.

**Also detects a worn clutch:** in a locked gear at full throttle, an RPM/speed ratio that creeps 3–5% above its band (and returns when you lift off) means the clutch is slipping, months before it fails.

**Optional ₹30 upgrade:** a linear Hall sensor (SS49E) plus a small magnet on the clutch pedal arm. Unlike the planned footwell ToF laser, which your own foot blocks, it is immune to feet and light. It adds clutch-riding detection (pedal 5–15% down for > 5 s at speed) and clean neutral detection.

### 5. Ghat Descent Coach

**Problem:** on long hill descents, riding the brakes in neutral or 5th heats them until they fade, a real cause of accidents on ghat roads. A lower gear lets the engine absorb much of that energy.

**Scale of the problem:** a 1,100 kg car descending an 8% grade at 30 km/h releases about **7 kW** of gravitational power. Without engine braking, roughly 6 kW of that goes into the brakes, heating the front discs by about **1°C every second** before cooling. A 1.2L engine in 2nd or 3rd at ~3,500 rpm absorbs several kilowatts just by pumping air, the same order of magnitude.

**How:**
* **v1 (rules):** sustained descent (corrected grade below −4% for 30+ s) + throttle 0 + frequent braking + neutral or 4th/5th → *"Use 3rd gear."* Neutral shows up as an RPM/speed ratio outside every gear band with RPM near idle.
* **v2 (heat model):** brake power = speed × (retarding force $-m f_x$ − drag − rolling resistance − estimated engine braking). Feed it into a simple thermal model, $\dot T = k_1 P_{\text{brake}} - k_2 (1 + c\,v)(T - T_{\text{amb}})$, and alert on a **brake heat index**: 60% → "use a lower gear", 80% → "pull over and let the brakes cool". Calibrate $k_1$ and $k_2$ once with a ₹800 IR thermometer at a stop after a descent.
* **After a hot descent,** remind the driver to leave the car in gear rather than pulling the handbrake hard on hot rear drums, which can stick as they cool.

### 6. Tactile Control Knob (replaces air gestures)

**Problem:** most Chinese Android head units are touch-only, so adjusting volume means looking at the screen and aiming. The planned VL53L0X air gestures do not solve this: reaching for the AC controls or the gear lever triggers them, sunlight interferes, and you still have to aim at an invisible zone.

**How:** a ₹60 EC11 rotary encoder with a push switch, plus one extra button, mounted where your hand already rests (beside the gear lever). Rotate = volume, press = mute/pause, double-press = next track, long-press = spoken status (*"Coolant 89, tyres OK, service due in 1,200 km"*).

**Best wiring: emulate the head unit's steering-wheel-control input.** These units read steering buttons as resistors switched to ground on the `KEY1` wire, and have a "steering wheel key learning" menu. Three or four NPN transistors, each with a different series resistor and driven by the ESP32, appear as native steering buttons. They work in every app, even when the companion app is not running, with no Android permission problems. (If your steering wheel has audio buttons, wire those to `KEY1` first.)

### 7. Tyre Slow-Leak Detection

**Problem:** nail punctures are common, tubeless tyres hide them for days, and driving on a deflating tyre destroys the sidewall.

**How:** four BLE TPMS sensors (internal valve-type preferred; external caps get stolen). Let the **head unit app** scan their BLE broadcasts, which keeps the ESP32's radio free for the ELM327. Pick a model whose BLE format has already been decoded by open-source projects.

The smart part is comparing each tyre with **the average of the other three**. Weather and temperature change all four tyres equally, so they cancel out with no gas-law correction. A tyre whose difference drifts down by more than ~1 psi/day has a slow puncture, caught days before it looks flat. A drop of several psi per minute while driving is a P1 alert.

---

## Part 3 — Small but Good (Mostly ₹0)

* **Real fuel cost:** if PID `10` (MAF) is unsupported, which is likely on this MAP-sensor engine, estimate fuel flow by speed-density (MAP, IAT, RPM) and correct it with two or three full-tank fill-ups → ₹ per trip and ₹ per km. Add a "fuel cut" indicator while engine braking in gear (fuel system status `0103` reports decel fuel cut). It shows that coasting in neutral burns **more** fuel than coasting in gear.
* **Usage-based service reminders:** count engine hours, idle hours, cold starts and short trips. Indian city driving usually falls under the severe-service schedule.
* **Honest fatigue reminder:** after ~2 hours of continuous driving, or any driving between 1 and 5 AM, suggest a break. Drowsiness detection from steering or yaw cannot be validated with this hardware, and a false sense of safety is worse than none.
* **Virtual dyno trend:** whenever you naturally floor it in 2nd or 3rd (an overtake), log wheel power $= v \cdot (m f_x + F_{\text{roll}} + F_{\text{drag}})$ against RPM, corrected for intake air temperature. A power curve that slides 8–10% over months points to the air filter, plugs, injectors or a clogging catalytic converter.
* **ELM327 pass-through:** when the ESP32 is on the head unit's Wi-Fi, expose a TCP port that bridges to the ELM327 (pausing its own polling). Car Scanner or Torque can then run deep diagnostics without unpairing anything.
* **Handbrake-on alarm from the existing switch wire:** the lever's switch already lights the `BRAKE` lamp. Read that wire with Circuit 2 in [WIRING_AND_CONNECTIONS.md](WIRING_AND_CONNECTIONS.md) instead of adding a magnet and Hall sensor. Use a 47–100 kΩ series resistor so the `BRAKE` lamp does not glow faintly through the reader.
* **AC health:** one DS18B20 in the centre vent (₹80), kept from the existing plan, but compared only under fixed conditions (recirculation, maximum blower, after 5 minutes). Otherwise blower speed dominates the reading.

---

## Part 4 — Experimental: Only After the Shortlist Works

* **Passive CAN listening:** an SN65HVD230 on OBD pins 6/14, with the ESP32's TWAI controller in `TWAI_MODE_LISTEN_ONLY`, can never transmit or acknowledge, so it cannot disturb the car. **Remove the 120 Ω termination resistor that most breakout boards carry**; the car's bus is already terminated. If the ECU, ABS and instrument cluster broadcast on this bus, you get 50–100 Hz data with no polling at all. If the ABS broadcasts four wheel speeds, you could even build an indirect TPMS (a deflated tyre spins slightly faster; the gyro filters out corners), the same principle as Honda's Deflation Warning System on newer models. Nobody knows until you log the bus for an evening.
* **Left-side two-wheeler squeeze guard (`HLK-LD2450`):** this is an indoor presence radar. While the car moves, every parked car and railing looks like a moving target, so highway blind-spot detection is not realistic. But stopped or crawling below 10 km/h, which is exactly when a scooter squeezes in on your left during a left turn, clutter is low and it may work. Test it through your bumper first (metallic paint attenuates 24 GHz). Meanwhile, a ₹150 convex blind-spot mirror on the left wing mirror solves most of this problem.
* **Cabin air balance (`SCD40` CO₂ + `PMS5003` PM2.5):** useful on long highway trips and in winter smog. The coach says when to switch recirculation off (CO₂ rising) and back on (PM rising). One claim in [SENSORS_RESEARCH_AND_JUSTIFICATION.md](SENSORS_RESEARCH_AND_JUSTIFICATION.md) needs correcting: 2,000–3,000 ppm CO₂ does not cause hypoxia, because oxygen barely changes. It is linked to stuffiness, headaches and drowsiness, which is still a good reason. Mount both sensors low in the cabin, away from dashboard heat.

---

## Part 5 — Verdict on Every Existing Idea

### Keep (as planned)
* **Gear indicator from RPM/speed:** the core feature. Only trust it above ~10 km/h (OBD speed is whole km/h, so ratios are noisy when slow), No tyre-wear recalibration is needed for gear detection (RPM ÷ OBD speed depends only on gear ratios); GPS speed corrects true speed and distance instead (`speed_cal`).
* **Lugging (downshift) warning:** the most useful coaching cue in the plan. Needs the grade fix (Part 1).
* **Uphill smart hold:** keep; it also depends on the grade fix.
* **Cold-engine rev guard:** keep.
* **Speed-sensitive volume:** keep, and treat a manual volume change as a new offset so it never fights you.
* **Floating pill over Android Auto:** keep.
* **Anti-fatigue priority queue** ([AUDIO_EVENT_ENGINE_ARCHITECTURE.md](AUDIO_EVENT_ENGINE_ARCHITECTURE.md)): the right design. Keep the cue budget strict.
* **Hill-start rollback alarm:** keep for steep ramps, with the corrected grade. Drop the RPM-based stall predictor: at ELM327 rates the stall happens between samples.
* **AC vent and outside DS18B20 probes:** keep. Update the outside reading only above ~30 km/h, since heat soak in traffic makes it read high.
* **From the follow-up brainstorm:** fuel cost meter, fuel-cut coaching and usage-based service reminders (all in Part 3).

### Keep, but fix
* **Eco-upshift chime →** make it visual only. An audio nag every few minutes gets the whole system muted, and the lugging alarm goes with it. Its "15–25% fuel saving" claim is also overstated; expect a few percent.
* **Steering-column OLED →** keep it in the instrument binnacle, but drop the windshield-reflection HUD: a 0.96" OLED reflected in glass is unreadable in daylight, and mirrored. Shift the image by a pixel occasionally to avoid burn-in.
* **Overtake / redline shift beep →** only with RPM prediction (current RPM + rate × latency); otherwise it beeps a few hundred rpm late.
* **Coolant alarm at a fixed 103°C →** upgrade to the learned fan check (Shortlist #2).
* **Battery voltage alerts →** many Hondas of this era let the ECU lower the alternator voltage to save fuel, so 12.6–13.2V while cruising can be normal. Log a week of your car's normal range before setting thresholds.
* **End-of-trip voice summary →** its trigger (handbrake + idle for 5 s) fires at every long red light. Save the summary and show it on a trip screen or at the next start.
* **Clutch riding & bite-point bar →** keep, but sense the pedal with a linear Hall sensor instead of the ToF laser (Shortlist #4).
* **Handbrake-on alarm →** read the existing switch wire instead of adding a Hall sensor (Part 3).
* **433 MHz gate / porch light on arrival →** works only if your gate remote is fixed-code (if the RX module decodes the same code on every press, it is); rolling-code remotes cannot be copied. Trigger it from a head-unit GPS geofence instead of a hand wave.
* **Direct CAN (MASTER_PLAN 5.4) →** start in listen-only mode (Part 4).
* **24 GHz radar blind-spot monitoring →** rescope to low speed (Part 4).
* **CO₂ monitor →** correct the hypoxia rationale (Part 4).
* **Engine trends, DTC explainer, clutch slip detector, breaker map** from the follow-up brainstorm → promoted into Shortlist #1, #3 and #4.

### Buy instead of build
* **Ultrasonic parking sensors (`JSN-SR04T`):** a ₹1,000–1,500 parking-sensor kit is tuned, sealed, and comes with the hole saw.
* **`INA226` cranking monitor:** an always-on BLE battery monitor (Part 1). The INA226 design also has a sizing problem: a 100A / 75mV shunt saturates on the starter's 150–300A inrush.
* **GPS / 4G tracker:** an off-the-shelf tracker with its own app.
* **Crash-triggered video clips:** every dashcam with a G-sensor already does this.

### Drop
* **Active engine sound synthesis:** 100–300 ms of ELM327 latency makes it sound fake, it masks engine noises you need to hear, and it is tiring on long drives.
* **Rev-match harmony:** needs RPM feedback within ~50 ms; Bluetooth OBD cannot deliver that, and heel-and-toe downshifts are rare in city traffic.
* **VL53L0X air gestures (single and dual):** replaced by the knob (Shortlist #6).
* **Under-bumper ToF scraper guard:** a 0.1 s warning at 10 km/h, the ground ahead of the bumper is often sunlit, and mud and monsoon water blind it. Replaced by breaker memory (Shortlist #3).
* **External VL53L0X array:** [SENSOR_ASSESSMENT_AND_EXPANSION.md](SENSOR_ASSESSMENT_AND_EXPANSION.md) already rejects it; agreed.
* **RCWL-0516 radars in the bumpers for blind spots:** once the car moves, the road itself produces Doppler returns, so they trigger constantly.
* **TF-Luna forward-collision LiDAR:** its 8 m maximum range (less in sun and on dark cars) is about 0.6 s at 50 km/h, while collision warning needs 25+ m. The 2° beam also misses targets on slopes and curves.
* **Radar parked sentry, parked bump alerts over 433 MHz, welcome fade on door open, door anti-ding, pre-crank radar check:** no power when parked (Part 1). The cabin radar would also fire on everyone walking past the windows. If you want footwell lights, wire them to the courtesy-lamp circuit.
* **"Engine at optimal temperature" chime:** the factory blue `C` lamp already does this, and every redundant chime costs attention.
* **Dual-IMU engine-mount / misfire analysis and dual-IMU pitch filtering:** engine-bay heat exceeds the MPU-6050's rating, I2C through the firewall is fragile, Mode 06 misfire counters do the job better (Shortlist #1), and the OBD-corrected grade (Part 1) replaces the pitch filtering.
* **Oil pressure transducer:** teeing into the oil gallery adds a leak point that can destroy the engine. Poor risk/benefit for a healthy engine with regular oil changes.
* **Radiator-neck DS18B20:** duplicates the OBD coolant reading.
* **`BH1750` light sensor:** dim from the head unit's illumination (`ILL`) wire or from sunset time; the headlight reminder needs the `ILL` wire anyway.
* **Reverse-gear Hall sensor:** the head unit's reverse-camera trigger wire already does this.
* **Second OLED and the `TCA9548A` multiplexer:** more screens mean more distraction, and after the drops above there are no same-address sensors left to multiplex.
* **Fire-Boltt smartwatch screen salvage:** unknown pinout, often MIPI or QSPI. A ₹250–400 `ST7789` or `GC9A01` module gives the same result without days of reverse engineering.
* **From the follow-up brainstorm:** voice queries through Google Assistant (unreliable on these units; use the knob's long-press), home Wi-Fi sync (keep history on the head unit, where you will look at it), phone-proximity sentry and follow-me-home lights (no parked power), fuel-pump immobiliser (adds a way for your own electronics to stop the engine on the road), 0–100 timers (superseded by the virtual dyno).

---

## Part 6 — Build Order

1. **Foundation (1–2 weekends):** PID discovery → logger and replay → two-lane ELM327 scheduler → corrected grade. The existing Phase 0–1 OLED, gear and coolant work fits here.
2. **Daily wins:** tactile knob (#6), learned fan check (#2), lugging alarm and floating pill.
3. **Engine Doctor (#1).**
4. **Speed-breaker memory (#3):** reuses the logger and GPS plumbing from step 1.
5. **Clutch heat meter (#4),** then **ghat descent coach (#5):** both reuse the $m f_x$ force estimate.
6. **Tyre slow-leak detection (#7)** once you buy the sensors.
7. **Experimental ideas (Part 4)** only after everything above works.
