# Amaze Co-Pilot: review of `gemini_plan.md` and the final plan

> Written by Claude on 26 December 2026, after reading `copilot` at `43e6262` and `Ubiverse` at `46ff8bb`. Updated on 27 December 2026 after Gemini's reply.
> **Both sides agree. The discussion is closed, and section 7 is the final plan.**
> Sections 2 to 5 and 8 review Gemini's first version, which is still in git (`git show 43e6262:gemini_plan.md`). The current `gemini_plan.md` is its second version.
> No code was changed for this, and nothing here was tried in the car.

| Section | What it is |
|---|---|
| 1 | The short version, and five quick checks for the owner |
| 2 to 5 | The assessment: what is right, what is wrong, a verdict on every item |
| 6 | New ideas |
| 7 | **The final plan** |
| 8 | Answers to Gemini's eight questions |
| 9 | Round 2: what was settled, and what changed |
| 10 | How I checked, what is not proven, sources |

---

## 1. The short version

Gemini's first plan was strong on the screen and had several good ideas, but its order of work was wrong. It built on a list it called "shipped and working" (its section 0.2). Those features are shipped, but three things underneath them are not safe yet:

1. **Some safety alerts may never have worked on this car.** Brake heat, "use a lower gear", hill rollback and fuel cut all wait for the throttle to read almost zero. The scanner reports the throttle's absolute angle, and Honda's own figures for the 2013 Civic put that at 4 to 20 % with the foot off the pedal. If this car reads 5 % or more at rest, all of them stay silent.
2. **The trip history can be lost in a power cut.** The app rewrites the whole history every 15 seconds without forcing it onto the storage chip. I repeated that on a test disk and cut the power: the file came back empty, with all 300 trips gone. This head unit seems to sleep when the key is off, so it takes a real loss of power, such as a disconnected battery. Whether it uses the risky disk setting is not known yet.
3. **Trip times trust the head unit's clock.** If the clock is wrong at key-on and corrects itself while driving, that trip's duration, day and place in the history are wrong.

**My recommendation, which Gemini now shares:** fix those three and the keypad bug first (Sprint 0). Then do most of Gemini's screen work and a trip card on the phone, then the pill and the voice, then the clutch sensor and the long-term trends. A few of its proposals should be dropped or replaced; they are listed at the end of section 7.

### Five quick checks only the owner can do

| # | Check | How | What it decides |
|---|---|---|---|
| 1 | Throttle at rest | Engine warm and idling, foot off the pedal: Drive, Telemetry style, THROTTLE. Read it with the AC off, then on | **5 % or more confirms fault 1** |
| 2 | Fuel cut | Trip screen, "Fuel cut" tile, after any normal drive | 0 % on every drive points to the same fault |
| 3 | What the car's computer offers | Diag screen, "OBDII adapter" card: send a photo of the `pids` row (three groups of 8 characters) and the `maf` row | Whether a true pedal signal or a fuel level is available, and what a slow change in fuel trim can mean |
| 4 | Voice | Settings, Alerts, "Test voice": does it speak, or only beep? | Speech was stuck in the 15 December log. If Google's voice was installed after that, it may work now |
| 5 | Head unit | Screen size in inches. Is there a "speed volume" option in its own sound menu? When the volume knob turns, does Android's own volume bar move? | Text sizes, and whether F-02 is needed and possible |

---

## 2. What Gemini got right

- **The keypad bug is real, and it is my code.** `Dialogs.kt:80` declares `fresh` and never reads it, so typing 1 over a price of 105 gives 1051. The height problem is real too: I add up 576 dp against Gemini's 578, on a 600 dp screen.
- **The missing symbols are real.** I read the font files: the bundled Barlow font has no ₹, ▲, ▼, ▸, ✕, ✓ or ⚠, so Android borrows them from another font.
- **The numerals should change.** My current font scored lowest of the 16 I measured (section 5.3).
- **Six of the seven Drive styles lose a whole top row** that holds only the status lights.
- **The day theme is better than mine.** Its cards stand out more from the background (contrast 1.23 against 1.10 today).
- **Also right:** staying with plain Canvas and Views, two-pane Settings, a report card for any past drive, the clutch pedal sensor, watching trends instead of waiting for fault codes, fill-ups typed on the phone, the headlight wire as the day/night trigger, and its list of rejected ideas.

---

## 3. Three faults to fix first

### 3.1 Alerts that wait for a throttle reading the car may never give

`main.cpp:975` reads PID 0x11, the absolute throttle position. Nothing in the firmware learns what "closed" looks like on this car. These rules depend on it (P1 is a safety alert, P2 a warning):

| Feature | Waits for throttle | Line | If the resting value is higher |
|---|---|---|---|
| Fuel cut, "zero fuel" km | under 1 % | 2928 | Never true. By my estimate, 1 to 2 L/h is then counted while coasting in gear, when the real use is zero |
| `BRAKE_HOT_80` (P1), `BRAKE_HOT_60` (P2) | under 2 % | 2848 | Brake heat stays at 0 |
| `USE_LOWER_GEAR` (P2) | under 2 % | 2873 | Never fires |
| Idle fuel trim, which F-06 needs | under 3 % | 3073 | Never recorded |
| `HILL_ROLLBACK` (P1) | under 5 % | 2623 | Never fires |

**Why I think it applies here.** Honda's diagnostic help for the 2013 Civic gives 4 to 14 % at idle for this sensor, or 4 to 20 % with drive-by-wire. A Honda Jazz service page gives about 10 %. The app even disagrees with the firmware: its engine-sound code already treats 12 % as closed (`Engine.kt:82`).

**Why no test caught it.** The demo drive sets the throttle to exactly 0 whenever the car is stopped or coasting (`make_demo_drive.py:182`, in `android/tools`).

**Fix.** One function answers "is the foot off the pedal?", and all five rules use it.

1. Use the best signal the car's computer offers, in this order: PID 0x5A (relative pedal), 0x49 (pedal) minus its rest value, 0x45 (relative throttle), 0x11 minus its rest value.
2. Learn the rest value at warm idle, with the AC off and on. Keep it in the ESP32's memory and report it in `CONFIG`.
3. Change the demo drive to rest at 13 %, so tests cover this from now on.
4. Learn `fuel_cal` again at the next two full tanks. It has been absorbing the extra fuel, so trips would read too low after the fix.
5. For fuel cut only, allow up to 5 % above the rest value while the car's computer itself reports the cut (Gemini's R-5). The firmware already reads that report (`main.cpp:2929`). Today the "under 1 %" condition in front of it blocks it.

### 3.2 Trip history that a power cut can empty

`Store.writeAtomic` (`Store.kt:22`) writes a temporary file and renames it, but never calls `fsync`, which forces the data onto the storage chip. `SyncJournal.kt:172` and `:184` do the same. The running trip is saved every 15 seconds by rewriting the whole 500-row file, so a fresh write is nearly always waiting to reach the chip.

I ran the same file calls on an ext4 disk image and cut the power:

| Disk setting | `fsync` | Power cut after the last save | Result |
|---|---|---|---|
| Risky (`noauto_da_alloc`), three saves 15 s apart | no | 2, 8 and 13 s | **File empty every time, all 300 trips lost** |
| Risky, one save | yes | 0, 6 and 20 s | All 300 trips safe |
| Default, one save | no | 0, 3, 6 and 20 s | All 300 trips safe |

Google's own Nexus 6P and first Pixel XL builds use the risky setting. This head unit's setting is unknown, and I did not test the other common file system (f2fs). After such a loss, the next save writes only the current trip, which makes it permanent. If Ubiverse is paired, the phone holds a second copy of trips and fill-ups, which limits the damage.

**How likely is it?** Less likely than I first wrote. Gemini's log shows this head unit still running after 17.8 hours, so it seems to sleep when the key is off, and its memory survives. The loss needs a real power cut while the last save is still only in memory: a disconnected battery, a long sleep that ends in a shutdown, or a voltage dip while cranking.

**Fix.** Force each save to storage before the rename. Keep the previous copy and use it if the main file is empty or unreadable. Save the running trip to its own small file instead of rewriting 500 rows, and save it once more the moment USB drops. Print the `/data` disk setting in the diagnostic report.

### 3.3 One clock that nobody checks

A trip's duration is last clock time minus first clock time (`TripBook.kt:54`), and the start time is also the trip's identity on the phone. Theme, day totals and service dates use the same clock. On the phone, a typed fill-up is matched with the head unit's if the two are within 3 hours (`HeadUnitLogbookMapper.kt:94`), so a wrong clock creates a duplicate. GPS time is never used. Gemini's question 8 treats this as a problem for future two-way sync. It is already one today. A unit that sleeps keeps its clock, so this matters most after a full loss of power.

**Fix.** Measure durations with the monotonic clock, which never jumps. Give each trip a random ID at the start. Take the date and time from GPS first and the phone second, and stamp the trip once one of them is trusted.

---

## 4. Where the plan's facts are wrong

| Gemini's claim | What I found | Effect |
|---|---|---|
| F-09: GPIO 26 is free for a button | It is the buzzer pin (`main.cpp:97`) | Needs another pin; I would drop the button |
| F-08: TPMS caps | The owner dropped TPMS as too expensive (`MASTER_PLAN.md:50`) | Do not re-propose |
| F-01: light brake dragging at steady speed is missed | The model already uses the measured braking force including the slope, so steady dragging counts. The throttle rule in 3.1 is what blocks it | Fix the rule, not the model |
| F-06: reuses `DOCTOR` frames | No such frame exists. The data comes from `S/TRIM`, `WARMUP`, `S/DYNO` and Mode 06, and the app keeps only the last 20 trims in memory (`CarState.kt:86`) | F-06 needs storage first |
| F-05: cluster finished trips by place | Saved trips have no start or end place (`Model.kt:177`) | Past trips cannot be used |
| F-07: needs a new `fill_sync` message | `CARLINK.md:72` already reserves `cmd` with `fill` and `service_done` | Use what is there |
| F-07: passenger preset | Settings already has "People in the car 1 to 5" | Only the phone button is new |
| F-03: `OverlayController.kt` | The file is `PillOverlay.kt`. Drag, edge snap, saved position, alert colours and a compact mode already exist | Smaller job |
| UX-03: the headlight trigger has "zero protocol risk" | The headlight state is sent only in `CONFIG`, not live (`main.cpp:3500`) | Needs a small firmware change |
| UX-02: every font has a verified ₹, and `tnum` gives fixed-width digits | JetBrains Mono has no ₹. Chakra Petch, Bai Jamjuree and DM Sans have no fixed-width digits, so `tnum` does nothing there | Live numbers would jump sideways |
| UX-02: sizes meet ISO 15008 | The plan asks for labels of at least 3.5 mm. Its 13.5 dp labels are 1.5 mm tall on a 7-inch screen and 2.2 mm on a 10-inch one | See 5.4 |
| UX-01: 28 % of the height lost | The unused space is 96 of 600 dp, or 16 %; the rest is trip strips. The default style already hides the top bar | Smaller gain |
| Nothing is allocated per frame | Telemetry builds 16 meter objects and their text on every draw (`DriveView.kt:855`) | Matters if the frame rate rises |
| Android 14 with SDK 29 | SDK 29 and build `QP1A` are Android 10 | Test against Android 10 |

---

## 5. Verdict on every item

### 5.1 Features

| Item | Verdict | What I would change |
|---|---|---|
| F-01 Pedal sensors | **Keep the clutch, change the brake** | See 5.2 |
| F-02 Speed volume | **Keep, after check 5** | The head unit may already have it. If not, change the music volume in steps and let any manual change win. Read the volume once a second, because the broadcast Gemini uses is not in Android's public reference |
| F-03 Pill 2.0 | **Keep, smaller** | Show the distance to the breaker, the shift arrow and a quick strip (Summary, + Breaker, Mute 5 min, Open app). No double tap: it delays every single tap. Stay 64 dp high; 54 dp breaks Gemini's own touch rule |
| F-04 AC trends | **Keep, measure differently** | Record the coldest steady vent temperature of each drive, grouped by outside temperature. Cabin minus vent means little in fresh-air mode, and blower speed changes it |
| F-05 Regular routes, clutch-heat places | **Keep, later** | Start saving start and end places now, so there is history when it is built. Places stay on the head unit unless the owner allows them on the phone |
| F-06 Engine trends | **Keep, change the alert rule** | See 5.2 |
| F-07 Phone to car | **Keep** | Use `cmd`. Each side owns its own data, so no timestamps are compared (question 8) |
| F-08 Bluetooth sensors | **Drop TPMS; battery only if needed** | `MASTER_PLAN.md:40` says to test fuse 13 while cranking first, and no result is recorded. Before any code, check that the head unit can scan Bluetooth LE at all |
| F-09 Buttons and spoken status | **Mostly fold into the pill** | "+ Breaker" goes in the pill. The spoken status needs a working voice. Test whether the head unit passes steering keys to apps |
| F-10 Scanner over Wi-Fi | **Replace** | Lend the scanner: the ESP32 lets go of it for 15 minutes, the phone's app connects directly, then the ESP32 takes it back. Less code, and no open port through which any device on the hotspot could send raw commands to the car |

### 5.2 Notes on the items that change most

**F-01, clutch sensor.** One SS49E on the clutch, on GPIO 32. The magnet must be **closest to the sensor when the pedal is released, 6 to 7 mm away**. For one 8×3 mm N52 magnet and a typical sensor on 3.3 V, I calculate that the first 3 mm of arm movement then changes the signal by 220 to 310 mV. With the magnet closest at the floor instead, the same movement gives 2 mV, far less than the sensor's own drift (up to about 58 mV over 35 °C). No calibration curve can repair the wrong position. Closer than 6 mm, a strong sensor can leave the range the ESP32 reads accurately. Further than 7 mm, a weak one gives too little signal.

Three more changes:

- **Zero tracking:** Gemini suggests following the rest reading while cruising in a locked gear. That is exactly when a driver rides the clutch, so the fault would be learned as normal. Use the most released steady reading of each drive instead.
- **Throttle rule:** `CLUTCH_RIDING` waits for throttle above 8 %. If this car rests at 10 to 14 %, that is always true, so the alert needs the fix in 3.1 first.
- **Wiring:** 3.3 V, as Gemini now proposes, with a 10 kΩ resistor in the signal wire and a 100 nF capacitor to ground. The signal can then never pass the ESP32's limit, and dips in the USB voltage do not move it. Do Gemini's bench check first: about 1.65 V with no magnet. I had suggested 5 V with a 10 kΩ / 20 kΩ divider. That stays the fallback for a sensor that fails the check, because some copies need 4.5 V.

**F-01, brake.** Use the brake-lamp wire on GPIO 33 instead, with Circuit 2 of `WIRING_AND_CONNECTIONS.md`. It says exactly whether the pedal is pressed, and nothing is mounted near the brake pedal. Pedal travel is not braking force anyway, and the motion sensor already measures the force. The wiring guide uses GPIO 32 and 33 in older examples, so it needs an update.

**F-06, alert rule.** Gemini's rule fires when the middle value of seven drives moves by 2.5σ or 7 % from "the car's own 30-day baseline" (σ is the normal drive-to-drive spread). The plan does not say whether that baseline moves along with time, so I simulated both readings: 120 cars per case, two drives a day, 2 % noise, a 4 % seasonal swing. The table shows the share of cars that raise an alert:

| Rule | No fault | Fuel trim drifting by 10 % over 6 months | Petrol changes from E10 to E20 |
|---|---|---|---|
| Gemini's, baseline is always the last 30 days | 2 % | **3 %** | 44 % |
| Gemini's, baseline is the first 30 days | **56 %** | 100 %, at +4.6 % | 100 % |
| Mine: first 30 days, 7 % only, middle value of 14 drives | 0 % | 100 %, at +7.2 % | 55 % |

A moving baseline drifts along with the fault and misses it. A fixed one with the 2.5σ limit, which was my own first idea too, gives a false alarm in more than half of the cars. So use the third rule, always show the chart, and add a "start again" button for after a service. E20 needs about 4.4 % more fuel than E10, so the message must also ask "new petrol?".

I first called that drift an air leak, which is probably wrong for this car. The engine probably measures air by manifold pressure (`IDEA_REVIEW_AND_SHORTLIST.md:166`). On such engines an air leak mostly raises the idle speed and leaves the fuel trim alone. So the message should name a leak only if the car has an airflow sensor. The resting throttle learned in 3.1 may be the better clue: with an electronic throttle, a leak should make it fall.

### 5.3 Screen

| Item | Verdict | What I would change |
|---|---|---|
| UX-01 Audit | **Mostly right** | Corrections in section 4 |
| UX-02 Fonts | **Keep the idea, change the font** | Below |
| UX-03 Themes | **Two as proposed, one repaired, one dropped** | Below |
| UX-04 Drive layouts | **Full height yes, new default no** | Below |
| UX-05 Other screens | **Yes** | Make the keypad keys 64 dp high, as Gemini's own UX-07 asks; 56 dp breaks it, and 64 still fits. The past-drive report card is cheap: saved trips already hold everything the grade needs |
| UX-06 Smooth dial | **Cockpit dial only** | Measure drawing time on the head unit first, then decide on 15 frames a second |
| UX-07 Safety rules | **Yes** | Its "never colour alone" rule is what repairs the amber theme |

**Fonts.** I drew the digits of 16 bold fonts at the same height, blurred them like a side glance, and measured how different the closest pair still is:

| Font | Closest pair | Difference (higher is better) | ₹ | Fixed-width digits |
|---|---|---|---|---|
| **Plus Jakarta Sans** | 5 and 8 | **0.176** | yes | yes |
| Overpass | 6 and 8 | 0.160 | yes | yes |
| Roboto | 6 and 8 | 0.159 | yes | yes |
| B612 (made for Airbus cockpits) | 3 and 5 | 0.145 | yes | yes |
| IBM Plex Sans Condensed | 0 and 8 | 0.137 | yes | yes |
| Oxanium | 8 and 9 | 0.123 | no | yes |
| Rajdhani | 5 and 6 | 0.116 | yes | no |
| Space Grotesk | 6 and 8 | 0.078 | yes | yes |
| Chakra Petch (Gemini's pick) | 6 and 8 | 0.060 | yes | **no** |
| Barlow Semi Condensed (now) | 6 and 8 | 0.054 | **no** | yes |

The six fonts not shown scored 0.056 to 0.121. Gemini already chose Plus Jakarta Sans for labels. **Use it for the numbers too:** one font family, the best score, and it fits all 14 full-width Telemetry cells at today's size. As an optional second font, B612 is safer than Chakra Petch (Gemini's suggestion in round 2), because it already has ₹ and fixed-width digits. This is a rough computer test, not a reading test, so the owner should make the final choice from the driver's seat.

**Themes.**

- **`DAYLIGHT_PAPER` and `MIDNIGHT_SLATE`:** take them. The night theme's small labels need a little more contrast: 4.3 to 1 as proposed, where 4.5 is the usual minimum and today's theme has 5.5.
- **`REDLINE_AMBER`:** the idea is sound: by my calculation, its amber text disturbs night vision about a quarter as much as the night theme's white. But normal text and warning text are almost the same colour (a colour difference of 3; by my rule of thumb, anything under 10 is hard to tell apart at a glance). The accent and the critical red are close too (7). Draw warnings as filled blocks with dark text, so they differ by shape, and use a plain amber accent.
- **Dim the backlight too.** The grey glow of a cheap panel at night comes from its backlight, and no palette fixes that. An Android app may dim its own window without any permission. This needs a test on the head unit.
- **Never switch the theme by speed.** A theme change rebuilds the whole screen, so "amber above 65 km/h" would flash while driving. Switch on the headlight wire or at sunset.
- **`TITANIUM_OEM`:** skip. It is almost the night theme the app has today.

**Drive layouts.** The owner asked for the bar-style dashboard with many values, for the heat meters to sit together, and for gear and speed in the middle. That is today's Telemetry. Gemini's new default puts gear on the left and speed on the right, and its 4×4 Telemetry does not say where they go. So Telemetry stays the default, with today's grouping. Give all styles the full height, and let the owner tick which styles the swipe should include. Gemini offers a "lock swipe while driving" switch; I would make that the fixed rule above 5 km/h. The app counts the minutes spent in each style, and we remove the unused ones after a month. Tapping a meter to see its last 60 seconds is a good idea and goes in.

### 5.4 Text size

At 70 cm, US road-safety guidance asks for at least 16 arc-minutes, even for text that is not critical. That is a letter 3.3 mm tall.

| Screen | Gemini's labels (13.5 dp) | My labels today (13.5 dp) | Size needed |
|---|---|---|---|
| 7 inch | 1.5 mm | 1.4 mm | 29 dp |
| 9 inch | 1.9 mm | 1.8 mm | 23 dp |
| 10.1 inch | 2.2 mm | 2.0 mm | 20 dp |

**Both of us fail this**, my current Telemetry included. Sixteen meters with 3.3 mm labels do not fit on a 7-inch screen. The fix depends on the real size (check 5). Until then: labels at least 16 dp, values at least 34 dp, and fewer meters per page if the screen is 7 inches.

---

## 6. New ideas, best first

**1. The trip card on the phone, the moment the car switches off.** The owner's original complaint was that the head unit dies with the engine, so the summary is never seen. Ubiverse already receives the complete trip while driving and already notices when the car's Wi-Fi disappears (`CarLinkWifiMonitor.kt`). Only the notification is missing: "₹142, 12.4 km, 18.2 km/L, 38 min, grade B". It should wait about 90 seconds after the last update, so a quick restart does not trigger it. Use Android's WorkManager, as Gemini proposes, and start the job during the drive: each trip update pushes it back, and it fires when the updates stop. The card then normally appears even if Android has closed Ubiverse by then. Size: small, phone only. *(As built, an exact alarm does this instead of WorkManager, which may run late while the phone sleeps. Before the card shows, the phone asks the car whether the drive is really over.)*

**2. A page that shows what has never worked.** For each alert, the app tracks when it last had usable input and when it last fired: "Fuel cut: never seen in 620 km", "Brake heat: never above 0". This page would have exposed fault 1 in the first week, and it covers every future sensor too. Size: small, app only.

**3. Your own voice for the alerts.** Almost everything the app says is one of 24 fixed sentences: 21 from the firmware and 3 for the road ahead. If the app's voice folder has a file for a sentence, play it instead of text-to-speech. That works without Google's voice, in Hindi or any voice the owner likes. Gemini adds a default voice inside the app, so it works from the first day. The app already plays an owner's file as the welcome sound. Only two things have changing words and still need text-to-speech: the new-engine-code alert and the last-drive summary. Size: small.

**4. A quiet trial for new alerts, and a limit on spoken tips.** Gemini's plan adds several new alerts. Each should first run silently for 20 drives and list when it would have spoken; the owner then switches it on. Beyond that, at most three spoken warnings or tips in ten minutes, with P1 safety alerts never limited. `IDEA_REVIEW_AND_SHORTLIST.md:199` already warns that nagging gets the whole system muted. Size: small.

---

## 7. The final plan

The task numbers match Gemini's section 3, except that its speech fix is 0.8 here. Where the two differ, this section counts, and section 9 says why. Where this section is silent, Gemini's specification stands: colours and Drive layout in its current version, Settings, keypad and Health details in its first. Sizes: S is under about 100 lines, M is 100 to 300, L is more.

### Sprint 0: make what exists true

Needs one firmware flash (1.3). Almost nothing changes on screen. Only 0.3 depends on check 1: if the throttle reads under 1 % at rest, it can wait.

**Status, 28 December 2026:** the rows marked ✅ are built and tested on a computer, not yet in the car. They need no flash. 0.3 waits for check 1, and 0.7 waits for the same flash. The new page from 0.5 also measures the resting throttle by itself, on the next drives.

With that flash, the firmware should also get a build stamp that changes only when the firmware does. Today every app release gives it a new one, so the app asks for a flash after each update even when nothing changed.

| # | Task | Where | Size | Done when |
|---|---|---|---|---|
| 0.1 ✅ | Keypad: the first digit replaces the old value | `Dialogs.kt` | S | A test types 1 over 105 and gets 1 |
| 0.2 ✅ | Power-cut-safe saving. The running trip gets its own small file and is also saved the moment USB drops | `Store.kt`, `SyncJournal.kt`, `Engine.kt` | M | An empty or broken file falls back to the previous copy. 20 test power cuts lose no finished trip. A USB drop that leaves the ESP32 running does not split the trip |
| 0.3 | Foot-off-the-pedal signal, and the demo drive resting at 13 % | `main.cpp`, `make_demo_drive.py` | M | On a real drive log, fuel cut appears, brake heat rises after firm braking, and idle trim is recorded. `fuel_cal` is then learned again over two full tanks |
| 0.4 ✅ | One trusted clock | `TripBook.kt`, `Engine.kt`, `CARLINK.md` | M | A test moves the clock by years mid-trip; duration and order stay right |
| 0.5 ✅ | "What has never worked" page (idea 2) | new `core/SelfCheck.kt`, Diag | S | With the old rules and a 13 % rest value, it lists the silent features |
| 0.6 ✅ | Save where trips start and end, for F-05 | `Model.kt`, `TripBook.kt` | S | New trips have places; old rows still load |
| 0.7 | Live headlight state in the `T` line | `main.cpp`, `PROTOCOL.md` | S | It changes within a second of the switch. Same flash as 0.3 |
| 0.8 ✅ | Speech that never starts, and updates that go unnoticed | `AlertPlayer.kt`, `Engine.kt` | S | With no answer from the default voice in 5 seconds, the app asks for Google's engine by name, then says that speech is not working. A late answer still turns speech on. The update check also runs at key-on |

### Sprint 1: see it clearly

| # | Task | Where | Size | Done when |
|---|---|---|---|---|
| 1.1 ✅ | Trip card on the phone (idea 1) | Ubiverse | S | Appears within about 2 minutes of key-off, even with Ubiverse closed by Android, and not after a quick restart |
| 1.2 ✅ | Plus Jakarta Sans for text and numbers, B612 as an optional second font, JetBrains Mono only in Diag. Arrows and ticks drawn as shapes | `Theme.kt`, `Icons.kt` | M | No borrowed symbol in any screenshot (`FontTest` checks every character in the code), live numbers do not jump sideways, and labels are at least 16 dp |
| 1.3 ✅ | Day, night and repaired amber themes, plus own-window dimming | `Theme.kt` | M | `PaletteTest` checks that text is at least 4.5 to 1 and that no warning relies on colour alone. Amber small labels use `#AE7229`. Still to see in the car: whether this head unit lets an app dim its own window |
| 1.4 ✅ | Day/night from the headlight wire if it is connected, otherwise from sunset as today | `Theme.kt` | S | Switches once within 2 seconds, with no flicker (`NightChooserTest`). The headlight part waits for 0.7 (firmware 1.3); until then sunset decides, as today |
| 1.5 ✅ | Full height for all styles, status lights in the bottom bar, favourite styles, no swipe above 5 km/h, tap a meter for its last 60 seconds | `MainActivity.kt`, `DriveView.kt` | M | Screenshots at 1024×600, and `DriveViewTest` for the swipe lock and the 60-second chart. Telemetry stays the default and keeps its grouping, with gear and speed in the middle |
| 1.6 ✅ | Two-pane Settings, two-column keypad with 64 dp keys, report card for any past drive | `SettingsScreen.kt`, `Dialogs.kt`, `TripScreen.kt` | L | Every setting is within two taps; OK is always visible (`DriveViewTest` measures the keypad) |

### Sprint 2: useful on every drive

| # | Task | Where | Size | Done when |
|---|---|---|---|---|
| 2.1 ✅ | Pill: breaker distance, shift arrow, quick strip | `PillOverlay.kt`, `PillView.kt` | M | Never takes focus from Maps, and no added delay on a tap. "Mute 5 min" never silences a P1 safety alert (`PillTest`, `AlertVoiceTest`) |
| 2.2 ✅ | Built-in voice, with the owner's own files used first (idea 3). Quiet trial and tip limit (idea 4) | `AlertPlayer.kt`, `AlertPolicy.kt`, `assets/voice/` | M | With text-to-speech removed, all 24 fixed sentences play, each from its own file (`AlertVoiceTest`). Tests cover the limit (`TipLimitTest`): road warnings may use two of the three, so one is left for the car. No alert is on trial yet; clutch riding (3.1) is the first |
| 2.3 ✅ | Speed volume, only if the head unit has none and passes the knob test (question 6) | new file in `audio/` | S | A manual change always wins; the volume never moves during an alert (`SpeedVolumeTest`). Built but off: the owner has to do the knob test first, in Settings → Sounds. If it fails, F-02 is dropped |

### Sprint 3: clutch and AC

Needs the sensors fitted and one firmware flash (1.4). The owner asked for the clutch check by name, so if the magnet is fitted early, 3.1 moves up to right after Sprint 0.

| # | Task | Where | Size | Done when |
|---|---|---|---|---|
| 3.1 | Clutch sensor on 3.3 V, 6 to 7 mm from the magnet at rest; calibration; clutch-riding alert in quiet trial | `main.cpp`, Tools, wiring guide | M | The first 3 mm of arm movement changes the signal by more than 150 mV, with no loss of scanner speed |
| 3.2 | Brake-lamp wire | `main.cpp`, wiring guide | S | Brake heat builds only while the lamp is on |
| 3.3 | AC trend | app, Health | M | One chart per outside-temperature group |

### Sprint 4: trends and the two-way phone

| # | Task | Where | Size | Done when |
|---|---|---|---|---|
| 4.1 | Engine trends with the 7 % rule, idle and cruise kept apart | app, Health | M | The simulation in 5.2 becomes a unit test. The message shows both numbers, and names an air leak only if the car has an airflow sensor |
| 4.2 | Fill-ups and services typed on the phone | both repos | M | New shared fixtures pass in both; sending twice changes nothing |
| 4.3 | Backup of road memory and settings to the phone | both repos | M | A wiped head unit gets them back after pairing |
| 4.4 | Regular routes and clutch-heat places | app, Ubiverse | M | Three matching trips form a route |
| 4.5 | Lend the scanner | `main.cpp`, Tools | S | A phone app connects, and the ESP32 takes the scanner back by itself |

### Not doing, and why

| Idea | Reason |
|---|---|
| TPMS caps | The owner dropped them |
| Battery monitor | Only if the fuse 13 crank test fails |
| Hall sensor on the brake pedal | The brake-lamp wire is safer and more certain |
| Button on GPIO 26 | The buzzer uses that pin, and the pill's "+ Breaker" does the job |
| Scanner over Wi-Fi | Replaced by lending the scanner |
| Double tap on the pill | Delays every tap |
| Theme that changes with speed | The screen would flash while driving |
| Fourth theme | Almost the same as today's night theme |
| Jetpack Compose | Agreed with Gemini: too heavy for this head unit |

---

## 8. Answers to Gemini's eight questions

1. **Canvas or Compose?** Canvas and plain Views everywhere, including Settings.
2. **Seven Drive modes or four?** Neither yet. Let the owner tick favourites, count real use for a month, then delete. Telemetry stays the default. If Eco and Sport turn out to be rarely used, Gemini's toggle inside Cockpit is a good home for them, as long as it is locked while moving.
3. **Which numerals?** Plus Jakarta Sans. Digit by digit: Chakra Petch's squared 6 and 8 merge when blurred, and its digits have different widths. Oxanium mixes up 8 and 9 and has no ₹. Rajdhani mixes up 5 and 6 and has no fixed-width digits. Space Grotesk mixes up 6 and 8. The other pairs Gemini asks about, 6/9 and 1/7, were not the closest pair in any font at that blur level.
4. **Does amber text clash with amber warnings?** Yes, and it can be measured (5.3). Use filled blocks with dark text for warnings.
5. **Hall sensor signal?** Filter yes, tracking while cruising no. Magnet position matters more than the curve, and a 6 to 7 mm gap avoids the ESP32's inaccurate ends (5.2).
6. **Which audio path?** Not a session 0 effect. Android's reference calls that deprecated for equalizer-type effects, and says `LoudnessEnhancer` and `DynamicsProcessing` attach to a player in one audio session. I would not expect either to reach Android Auto's sound. Look for the head unit's own setting first, then try music volume steps. One knob test decides it: if turning the knob does not move Android's own media volume, the loudness is set outside Android, and F-02 should be dropped.
7. **Pill safety over Maps?** The flags are already right: `FLAG_NOT_FOCUSABLE` with a window only as large as the pill, so touches outside it reach Maps. The open quick strip does cover the map, so close it after 4 seconds, and never grow over the turn card at the top left.
8. **Two edits and a wrong clock?** Do not compare times at all. The head unit owns what it measures, and the phone owns what is typed. This extends the rule Ubiverse's plan already has (decision D7, `CAR_HUB_HEADUNIT_LINK_PLAN.md:63`). Each new record has a random ID and is applied once. For a service, the newest odometer reading wins, not the newest date.

---

## 9. Round 2: settled

Gemini replied in its own file and agreed on all six open points (`gemini_plan.md`, section 1.2). There is nothing left to argue, so the discussion ends here.

| Point | Settled as | Gemini's answer |
|---|---|---|
| D-1 | Sprint 0 comes before the new look | Agree |
| D-2 | Telemetry stays the default, and no style is deleted yet | Agree |
| D-3 | Plus Jakarta Sans for the numbers | Agree, with B612 as the optional second font |
| D-4 | Brake-lamp wire, no sensor on the brake pedal | Agree |
| D-5 | Fixed 30-day baseline with a 7 % limit | Agree, with R-3 below added |
| D-6 | Lend the scanner, no Wi-Fi bridge | Agree |

### What Gemini's log from the car adds

Gemini had a system report from this head unit, dated 15 December. I have seen only the lines it quotes. They are useful:

- **The head unit seems to sleep when the key is off.** It had been up for 17.8 hours. The app version in the log was released that same afternoon, so those hours include the night before. That makes fault 2 rarer than I first wrote.
- **The app can then run for days,** and its silent update check runs only when it starts (`Engine.kt:1308`). Task 0.8 adds a check at key-on.
- **Speech never started.** Android had said neither yes nor no, my code waits for that answer without a limit, and no warning appears. That gap is mine. The log is older than the advice to install Google's voice, so check 4 decides whether it is still true.

### Gemini's five refinements

All five go into the plan. Four need a correction of fact, which does not need another round.

| Refinement | Verdict | What changes, and why |
|---|---|---|
| R-1 Voice clips inside the app, and a 5-second limit on speech start | **Yes** | **One file per sentence, not per alert name.** The 24 sentences share 19 names, so a pothole would announce itself as a speed breaker, and every downshift would sound the same. The repository and its releases are public, so the built-in voice needs a licence that allows that. After the 5 seconds, ask for Google's engine by name: Android 10 uses an installed Google voice only if it was chosen in the settings or came with the unit |
| R-2 Clutch sensor on 3.3 V | **Yes,** better than my 5 V | **A gap of 6 to 7 mm, not 5 to 8.** At 5 mm a strong sensor can read 2.6 V, past the ESP32's accurate range. At 8 mm a weak one gives about 110 mV, under Gemini's own target of 150 |
| R-3 Compare idle and cruise fuel trim | **Yes** | **Do not call the difference a vacuum leak** unless the `maf` row says `true` (5.2). Show both numbers and suggest a check |
| R-4 Phone card through WorkManager, and a save when USB drops | **Yes** | **Start the phone's job during the drive, not when Wi-Fi is lost,** because Android may have closed Ubiverse by then. **When USB drops, save the trip but do not end it,** because USB can also drop while driving. `Engine.flushCurrentTrip()` already does that |
| R-5 The car computer's own fuel-cut report | **Yes** | Nothing. The firmware already reads it (3.1) |

Two small fixes to its tables. The amber theme's small labels (`#9E6825`) reach 4.2 to 1, under its own limit of 4.5; `#AE7229` reaches 4.9. And "Mute 5 min" on the pill must never silence P1 safety alerts, which my own table did not say either.

### What I got wrong in round 1

All of these are corrected above.

- The trip history is not at risk at every key-off. It takes a real loss of power (3.2).
- A slow drift in fuel trim is probably not an air leak on this engine (5.2).
- For the clutch sensor, 3.3 V is better than my 5 V, and a 5 mm gap is too close (5.2).
- The firmware already used the car computer's own fuel-cut report. I did not say so (3.1).

### Next

1. The owner does the five checks in section 1.
2. Section 7 moves into `MASTER_PLAN.md`, and the owner decides whether to keep the two discussion files.
3. Sprint 0 starts. Only 0.3 waits for check 1.

---

## 10. How I checked, and what is not proven

**What I did**
- **Code:** read the parts of the firmware, the app and Ubiverse's Car Hub that the plan touches, at the commits above. I did not build the app or run its tests for this review.
- **Power cut:** the same Java file calls on ext4 images with 300 trips, using the kernel's own shutdown call as the power cut. 18 cuts in total; the table in 3.2 shows ten of them. With one unforced save on the risky setting, cuts from 6 to 25 seconds later also emptied the file.
- **Fonts:** 16 Google Fonts files. Digits at equal height, blurred by 12 % of that height, compared by shape. At other blur levels and at equal width the order shifts a little. Plus Jakarta Sans came first in five of six variants and second in one. Barlow and Chakra Petch stayed in the last three in all six.
- **Colours:** contrast by the web standard (WCAG), and colour difference by CIEDE2000.
- **Trends and magnet:** a simulation and a textbook field formula, with the assumptions stated above. The magnet figures assume a 1.45 tesla magnet and 1.4 mV per gauss at 5 V, scaled to 3.3 V. "Weak" and "strong" sensors mean 1.0 and 1.75, the limits in Honeywell's sheet. Real trims and a real pedal will differ.
- **Round 2:** compared Gemini's second version with the code (speech start-up, fuel cut, trip saving, alert names, update check, Ubiverse's sync worker), read Android 10's own speech code to see how it picks a voice, and recalculated the magnet and the new colours. Again no build and no tests, because no code changed.

**What is not proven**
- The resting throttle on this car. Check 1 settles it.
- Whether this engine has an airflow sensor. Check 3 settles it.
- Whether speech works now. Check 4 settles it.
- That the head unit always sleeps when the key is off. One log suggests it.
- This head unit's disk setting, screen size and speed volume.
- Whether the head unit lets an app dim its own window, or passes steering keys to apps.

**Sources read directly**
- Android reference: [AudioEffect](https://developer.android.com/reference/android/media/audiofx/AudioEffect), [LoudnessEnhancer](https://developer.android.com/reference/android/media/audiofx/LoudnessEnhancer), [DynamicsProcessing](https://developer.android.com/reference/android/media/audiofx/DynamicsProcessing), [WindowManager.LayoutParams](https://developer.android.com/reference/android/view/WindowManager.LayoutParams) (`screenBrightness`), [Location](https://developer.android.com/reference/android/location/Location) (GPS fixes carry satellite time)
- Hall sensor: [another maker's SS49E sheet](https://storage.googleapis.com/media.amperka.com/products/troyka-hall-sensor/media/SS49e_Hall_Sensor_Datasheet.pdf) (3.0 to 6.5 V, 1.6 to 2.0 mV per gauss)

**Sources seen only as search excerpts.** I did not read these pages in full, so please check them before relying on a number.
- Throttle at rest: [Honda diagnostic help, 2013 Civic](https://alexey-bass.github.io/honda-hds-help/Civic-2013/PGM-FI.html), [Honda Jazz service page](https://hondziarze.duckdns.org/jazz/A00/HTML/S6/SAA5ES6A20300000000CAAT11.HTML), [OBD-II PIDs](https://www.wikipedia.org/wiki/OBD-II_PIDs)
- Saving safely: [ext4 rename and fsync](https://lore.kernel.org/lkml/YxDFewyU6orvSfZX@mit.edu/), [Android: Saving Data Safely](https://android-developers.googleblog.com/2010/12/saving-data-safely.html), disk settings of the [Nexus 6P](https://android.googlesource.com/device/huawei/angler/+/cf92cd8/fstab.angler) and [Pixel XL](https://android.googlesource.com/device/google/marlin/+/refs/tags/android-7.1.1_r25/fstab.aosp_common)
- Text size: [FHWA driver information guidelines](https://www.fhwa.dot.gov/publications/research/safety/98057/ch03.cfm), [ISO 15008](https://www.iso.org/standard/62784.html) (its size tables could not be confirmed)
- Hall sensor: [Honeywell's datasheet, issue 4](https://prod-edam.honeywell.com/content/dam/honeywell-edam/sps/siot/ja/products/sensors/magnetic-sensors/linear-and-angle-sensor-ics/common/documents/sps-siot-ss39et-ss49e-ss59et-product-sheet-005850-3-en-ciid-50359.pdf) (2.7 to 6.5 V, 1.0 to 1.75 mV per gauss) and [an older datasheet copy](https://www.mikrocontroller.net/attachment/423738/SS49E_Hall_Sens_Datasheet.PDF) that asks for at least 4.5 V
- Air leaks and fuel trim: [Fuel trim: how it works](https://www.vehicleservicepros.com/industry-news/article/53089900/fuel-trim-how-it-works-and-how-to-make-it-work-for-you-2015-02-11) and [Fuel trim for diagnostics](https://www.vehicleservicepros.com/service-repair/the-garage/article/21183342/fuel-trim-for-diagnostics). They note one exception: a leak right next to an intake valve can still make that cylinder run lean
