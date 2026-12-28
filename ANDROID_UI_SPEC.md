# Android Head-Unit App — UI / UX Specification

**Status: mandatory.** This file is the authority for everything visual in the app described in [ANDROID_APP_PLAN.md](ANDROID_APP_PLAN.md). Content (which values, which buttons, which commands) comes from that plan's §9; **how it looks and behaves comes from here.** Where they disagree on visuals, this file wins. Message fields come from [PROTOCOL.md](PROTOCOL.md).

**Visual target:** the screenshots the tests render (see [android/README.md](android/README.md), "Tests and screenshots"). The mockup below is the first design from before the new look; its structure still explains the Classic style, but its colours, fonts and sizes are out of date.

![App UI mockup](diagrams/app_ui_mockup.svg)

---

## 1. Design direction

**"Instrument, not app."** A calm, precise, light cockpit: white surfaces on a cool grey canvas, near-black numerals, thin borders, one blue accent, and colour used **only** to signal state. It should look like a premium car's instrument cluster rendered in paper-white by day and in slate blue or amber by night, never like a generic settings app.

Five rules that define the style:
1. **Numbers are the heroes.** Values are big, bold and tabular; labels and units are small, grey and quiet.
2. **Flat and crisp.** No shadows (one exception: the pill), no gradients, no glass, no blur. Depth comes from 1 dp borders and spacing.
3. **One accent.** The accent marks bars, *selection and primary actions*. Green / amber / red / teal mean *state* and nothing else, and **a warning is never only another colour**: the card itself changes, gets a frame and shows a triangle.
4. **Generous, rigid grid.** Everything sits on an 8 dp grid with fixed gutters. Nothing floats, nothing is centred "by eye".
5. **Silence by default.** No decoration, no illustrations, no emoji, no animation. When nothing is wrong, the screen is calm and nearly monochrome.

---

## 2. Design tokens (the only allowed values)

All colours live in `ui/Theme.kt` (three `Palette`s: `DAY`, `SLATE`, `AMBER`), fonts and the dp scale in `object Ui` in the same file. **No literal colour anywhere else in the code.** `PaletteTest` checks every text/background pair the app draws: 4.5 : 1 or more for text, 3 : 1 for bars.

### 2.1 Colour

| Token | Day | Slate blue (night) | Amber (night) | Use |
| :--- | :--- | :--- | :--- | :--- |
| `bg` | `#E3E8F0` | `#080C11` | `#040405` | Screen behind the cards |
| `surface` | `#FFFFFF` | `#111722` | `#0D0A09` | Cards, rail, dialogs |
| `surfaceSunken` | `#EDF1F7` | `#0B1018` | `#070606` | Inputs, segmented tracks, quiet chips |
| `line` / `lineStrong` | `#C5CEDB` / `#9AA7BA` | `#1F2A3C` / `#34465F` | `#2A1D14` / `#51371F` | Card outlines, button outlines |
| `track` | `#DCE3EC` | `#222D40` | `#2A1D14` | The empty part of a bar |
| `ink` / `ink2` / `ink3` | `#0A0F17` / `#334054` / `#56647A` | `#F2F6FC` / `#A9B6C9` / `#8494AC` | `#FFB04A` / `#D18E38` / `#AE7229` | Values / text / labels |
| `stale` | `#7F8CA0` | `#5D6C82` | `#7D521F` | **Only** `--` and disabled icons |
| `accent` | `#0057CC` | `#4DA3FF` | `#FFB04A` | Bars, selection, primary buttons |
| `good` | `#0B6B39` | `#4AE396` | `#A9C24F` | Healthy |
| `info` | `#0B6A80` | `#3FD2E8` | `#C9A98A` | Cold, AC cooling, hints |
| `warn` / `warnText` | `#B85C00` / `#8F4700` | `#F5A524` / `#FFC04D` | `#FFB04A` | Bars / text of a warning |
| `crit` / `critText` | `#C91D22` / `#B0161B` | `#FF4D4F` / `#FF8583` | `#FF3B2F` / `#FF6A5C` | Bars / text of a critical state |

**Warning cards** (`warnCard`, `critCard`) are complete looks: fill, text, track, bar and frame. By day and in slate a warning is a tinted card with a coloured frame; in amber, where normal numbers are already amber, it is a **solid amber block with dark text**. A critical card is always a solid block. Each shows the triangle icon.

### 2.2 Day or night

Setting **Theme: Auto (default) / Light / Dark**, and **Night colours: Slate blue (default) / Amber**. Auto goes dark when the ESP32 reports the headlights on (`T.ill_on`, coming with firmware 1.3 and only with the headlight wire fitted), when the head unit itself is in night mode, or between sunset and sunrise (last GPS fix). The headlight signal must hold for 1.5 s, so the switch comes once, within 2 seconds, and flashing the lights does nothing (`NightChooserTest`). Speed is never an input.

**Dim the screen at night** (off by default; 50, 30 or 15 %) sets the brightness of Co-Pilot's own window only. Some head units ignore it.

Switching swaps the palette and redraws; the activity is not recreated.

### 2.3 Typography

Bundled fonts (SIL Open Font License), cut down to the characters the app uses; `FontTest` fails when the app writes a character that is not in them.

| Font | Use |
| :--- | :--- |
| **Plus Jakarta Sans** (regular, medium, bold) | Everything, with tabular digits (`tnum`) so numbers never jump sideways |
| **B612 bold** (optional, Settings → Display → Font) | The numbers only; drawn for aircraft displays |
| **JetBrains Mono** | Diagnostics tables only |
| System font (optional) | For head units where the owner prefers it |

Sizes in dp. Labels are **16 dp** at least, on every screen. Meter values on Drive are 34 dp or more; gear and speed 60 to 190 dp depending on the style; tiles on other screens 34 to 48 dp; titles 24 dp; body 18 to 20 dp. The Diagnostics tables are 15 dp. Values shrink to fit, they never wrap.

**Arrows, ticks, crosses, triangles and the backspace key are drawn** (`ui/Icons.kt`), never typed: many head units have no such letters.

### 2.4 Spacing, shape, borders

* **Grid:** 8 dp. Allowed spacings: 4, 8, 12, 16, 24, 32, 48.
* **Screen padding:** 24 dp. **Gutter** between cards/tiles: 16 dp.
* **Radii:** cards 20 dp, tiles 16 dp, buttons 14 dp, chips/pill fully rounded (height/2), inputs 12 dp.
* **Borders:** every card, tile and the rail have a `line` border: 1.5 dp by day (sunlight eats hairlines), 1 dp at night. No shadows anywhere **except the floating pill** (one soft shadow so it separates from the map).
* **Icons:** line icons on a 24 dp grid, 2 dp stroke, round caps/joins, drawn at 28 dp in the rail and 24 dp elsewhere; colour `ink2`, `accent` when selected. Hand-written vector drawables: `ic_drive` (speedometer arc + needle), `ic_trip` (route with two dots), `ic_health` (heart with pulse line), `ic_tools` (wrench), `ic_settings` (three sliders), `ic_diag` (chip with pins), `ic_check`, `ic_alert` (triangle), `ic_info` (circle i), `ic_up`, `ic_down`, `ic_rec` (filled circle). No icon fonts, no PNGs.

### 2.5 Number formatting (consistent everywhere)

| Value | Format | Example |
| :--- | :--- | :--- |
| Coolant, temperatures | integer + `°C` | `88 °C` |
| Speed | integer `km/h` | `42 km/h` |
| RPM | integer with thousands separator | `2,450 rpm` |
| km/L, L/h, voltage | 1 decimal | `17.2 km/L`, `13.9 V` |
| Grade | signed, 1 decimal, degree sign | `+1.2°`, `−0.8°` (true minus sign) |
| Distance | 1 decimal below 100 km, integer above | `4.1 km`, `128 km` |
| Money | `₹` + integer, Indian grouping (`en-IN`) | `₹1,24,560` |
| Unknown / stale | `--` in `stale` colour, unit still shown in `ink3` | `-- °C` |
| Time | 24 h `HH:mm`, durations `1 h 12 min` | |

Never show more decimals than listed; never show `NaN`, `null`, `0` for unknown.

---

## 3. Layout system

* **Landscape only**, single activity. Reference canvas **1024×600 dp**; must also look right at 1280×720 and 1920×720 (ultra-wide: extra width goes to the centre column; columns use weights, never fixed pixels).
* **Structure:** `rail (96 dp) | content`. Content = 24 dp padding, then rows of cards on the 16 dp gutter.
* **Navigation rail** (`surface`, right border 1 dp `line`): 6 items, each 96×88 dp: icon 28 dp above a 13 sp label (the one place labels may be 13 sp because the icon carries the meaning). Selected item: `accentTint` rounded rectangle (radius 16, inset 8 dp) behind icon + label, icon and label `accent`. No ripple, no indicator animation.
* **Status cluster** (top-right of every screen, height 40 dp): chips `ESP32`, `OBD 7.4 Hz`, `IMU`, `REC`, each = 8 dp dot + 15 sp `ink2` text on `surface` with a 1 dp `line` border, radius full. Dot: `good` (ok), `warn` (degraded, e.g. OBD < 3 Hz), `crit` (lost), `stale` (not applicable). `REC` dot is `crit` while logging (recording convention) and `stale` when off. Tap → Diag.
* **Titles:** every screen except Drive shows a 24 sp title at top-left, baseline-aligned with the status cluster. Drive has no title — the gear is the title.

---

## 4. Components (build each once, reuse everywhere)

| Component | Spec |
| :--- | :--- |
| **Card** | `surface`, 1 dp `line`, radius 20, padding 24. Optional title row: 24 sp `title` + right-aligned small action (text button). |
| **Tile** | `surface`, 1 dp `line`, radius 16, padding 16–20. Top: `label` (uppercase, `ink3`). Below: value (`valueL` or `valueM`) + unit. Optional bottom caption 15 sp `ink3`. Fixed height per row; value auto-shrinks to fit width. |
| **Primary button** | Height 72 dp (88 dp for the main action on a screen), radius 14, `accent` fill, white 20 sp Medium text, optional 24 dp icon left. Pressed: fill darkened 12 %. |
| **Secondary button** | Same size, `surface` fill, 1.5 dp `lineStrong` border, `ink` text. Pressed: `surfaceSunken`. |
| **Danger button** | Secondary style with `critText` text and `crit` 1.5 dp border; used only for Clear codes, Delete, Quit. Always followed by a confirm dialog. |
| **Disabled (driving lock)** | 40 % opacity + one helper line under the control: "Available when parked" (15 sp `ink3`, lock icon). Tapping shows the same text in a 2 s toast-style snackbar at the bottom. |
| **Toggle** | Custom Canvas switch 64×36 dp, track `lineStrong` (off) / `accent` (on), white 28 dp knob. Whole row (≥ 72 dp) is the touch target. |
| **Segmented control** | Track `surfaceSunken`, radius 14, height 64 dp, segments at least 76 dp wide; selected segment `accentTint` with an `accent` border and text; others `ink2`. Used for Voice level, Theme, Log mode, OLED page. |
| **Chip** | Height 36 dp, radius full, 12 dp horizontal padding, 15 sp Medium. Variants: neutral, good, info, and warn / crit, which use the warning looks of 2.1 with a triangle. |
| **List row** | Height ≥ 72 dp, 20 sp text, optional 15 sp `ink3` secondary line, value or chevron right-aligned, 1 dp `line` divider inset 24 dp. |
| **Numeric keypad dialog** | Two columns: left the title, the entry field, the limits, up to three quick values (10 / 20 / 30 L for a fill-up), Cancel and OK; right 3×4 keys of 96×80 dp. Everything is visible at 1024×600 without scrolling; on a phone the keys shrink with the scale. The first digit replaces the old value. Never the system keyboard. |
| **Confirm dialog** | Centered card 560 dp wide, `title`, one sentence of consequence, buttons right-aligned: Cancel (secondary) then the action (primary or danger). |
| **Feedback state** (every command button) | Idle → **pending**: 20 dp spinner (thin `accent` arc rotating, the only continuous animation allowed) replaces the icon → **done**: `ic_check` in `good` for 1.5 s → idle; or **failed**: label becomes "No reply" in `critText` for 3 s. |
| **Sparkline** | Canvas, 2 dp `ink2` line, no axes, last point as a 6 dp dot; optional band (e.g. ±5 % trims) as a `goodTint` rectangle behind. Max 60 points. |
| **Bar** (brake heat, misfire) | Track `surfaceSunken` radius full, height 16 dp; fill `good`/`warn`/`crit` by thresholds; value text right of the bar, with a triangle when bad. |
| **Gauge arc** (coolant) | See §5.1. |

---

## 5. Screens

Content lists are in ANDROID_APP_PLAN §9.3–§9.10; this section fixes the visual structure.

### 5.1 Drive (default screen)

**Full height.** Drive has no title and no top row: the dashboard starts 14 dp from the top and ends at the bottom bar.

```
┌──────┬────────────────────────────────────────────────────────────────┐
│ rail │ RPM ▮▮▮▮▯▯▯▯▯▯      │ gear │ speed │  BATTERY                  │
│      │ THROTTLE            │ ECONOMY       │  COOLANT                  │
│      │ ENGINE LOAD         │ FUEL FLOW     │  BRAKE HEAT               │
│      │ MANIFOLD            │ TRIP AVERAGE  │  CLUTCH HEAT              │
│      │ INTAKE AIR          │ ACCELERATION  │  AC VENT                  │
│      │ FUEL TRIM           │ GRADE         │  OUTSIDE │ CABIN          │
│      │ [● All connected]  ₹24 · 4.1 km · 0:18     [Summary] [OLED 2 ›] │
└──────┴────────────────────────────────────────────────────────────────┘
```

* **Styles:** Telemetry (default, above), Cockpit, Sport, Cluster, Calm, Eco, Classic. In Telemetry gear and speed stay in the middle, and everything about heat stays together on the right.
* **Bottom bar:** one status chip **in words** ("All connected", "OBD lost", "Motion lost", "Demo") with a triangle when something is wrong; the trip line, shortened to what fits; Summary; OLED page. Touch targets are 64 dp and reach the screen edge.
* **A meter:** label, value, bar. On the bar: a pale band for the range of the last minute, thin marks for the warning and critical zones, a tick for the trip average (Economy) or the learned fan temperature (Coolant).
* **Tap a meter** (also in Cluster and on the tiles of the other styles): its last 60 seconds as a chart with lowest and highest, for 8 seconds, until the next tap, or until a new alert arrives.
* **Swipe** left or right changes the style, only while the car stands (≤ 5 km/h; otherwise a short note says so). It goes through the favourites ticked in Settings → Display; with none ticked, through all.
* The app counts the driving time per style (shown in Settings → Display), so unused ones are easy to see. No style is ever removed by itself.

#### Focus panel (Cockpit, Calm and Classic) — shows the one thing that matters right now
Coolant is steady at ~90 °C almost all the time, so it lives in a small tile and only takes the centre when it's going wrong. The centre card instead adapts to the driving situation. Exactly **one** mode is shown; the mode name is the card's label (top-left, `label` style). Modes in **priority order** (a higher one replaces a lower one as soon as its entry condition holds):

| # | Mode (label) | Enter when | Leave when | Hero (`valueXL` 72 sp) | Supporting content |
| :-: | :--- | :--- | :--- | :--- | :--- |
| 1 | **COOLANT** (label in `critText`) | `O.ect ≥ 100`, or a `COOLANT_OVERHEAT` / `FAN_NOT_RUNNING` / `OVERHEAT_HIGHWAY` event in the last 2 min — **immediately** | `ect < 98` for 30 s and no such event for 2 min | coolant °C in the zone colour inside the 240° gauge (spec below) | a crit/warn chip with the cause: "Fan may not be running", "Overheating at speed", "Coolant critical" |
| 2 | **ROAD AHEAD** (Phase D) | road-memory look-ahead returns a point ≤ 8 s ahead | point passed, or 10 s | distance `80 m` | type 22 sp ("Speed breaker" / "Pothole"), "Slow to 15 km/h" 20 sp `ink2`, warn chip "Scrapes when loaded" if `scrape` |
| 3 | **DESCENT** | `T.grade ≤ −2.3°` (≈ −4 %) for 5 s, or `T.brake_idx ≥ 40` | `grade > −1.2°` and `brake_idx < 30` for 10 s | grade `−5.4°` with a small down-slope glyph (filled `line` triangle) | BRAKE HEAT bar (20 dp, value right-aligned, `good` < 60 ≤ `warn` < 80 ≤ `crit`); chip: warn "Use 3rd gear" when `gear ≥ 4` or `gear = −1`, else good "Engine braking in 3rd" (actual gear) |
| 4 | **CLIMB** | `T.grade ≥ +2.3°` for 5 s | `grade < +1.2°` for 10 s | grade `+6.1°` with an up-slope glyph | "Steepest so far +8.3°" (max of this climb) 20 sp `ink2`; chip: warn "▼ 2 · lugging" when `shift = DOWN`, else good "2nd · right gear" |
| 5 | **IDLE** | `T.spd = 0` and `O.rpm > 400` for 10 s | `spd > 0` (immediately) | cost of this stop `₹0.9` | "this stop · 0:42 · 9 mL" 20 sp `ink2`; "₹1.30 per minute at idle" 20 sp `ink2`; "Today: 14 min idling · ₹18" 15 sp `ink3` (time from `T.idle_s` summed per day; ₹ from per-stop sums) |
| 6 | **EFFICIENCY** (default) | otherwise | — | instant `T.kml` + `km/L` unit | "₹6.1 per km" (= `CONFIG.price ÷ kml`) 20 sp `ink2`; efficiency bar (below); "+0.6 km on zero fuel this trip" (`T.cut_km`) 15 sp `good` |

* **Efficiency bar:** 16 dp track `line`, scale 0–30 km/L (values above 30 fill the bar), fill `good` when `kml ≥ trip average` else `ink2`; a 2.5 dp `ink` tick at the trip average (`trip_km ÷ trip_l`, shown once `trip_l ≥ 0.05`) with "trip avg 15.9" above it in 15 sp `ink3`; scale ends `0` / `30` in 15 sp `ink3`.
* **Fuel cut** (`T.cut = true`) inside Efficiency: the hero becomes `FUEL CUT` (48 sp Bold `good`) with "0.0 L/h" below; the bar hides. The zero-fuel distance comes from the firmware: `T.cut_km` (this trip; survives ESP32 restarts) — the app does not integrate it.
* **Idle money and time:** the cost of the current stop is integrated in the app from `T.lph × price × Δt` while stopped. Today's idle time = sum of each finished session's last `T.idle_s` + the current `T.idle_s`; today's idle cost = sum of per-stop costs. Both persist across app restarts and reset at local midnight.
* **Last minute:** where the panel has room to spare, it draws the last minute of the value it shows.
* **Footer** (Classic, all modes except COOLANT): speed (`valueM`) + `km/h` + `· 2,450 rpm` (`body`, `ink2`) on the card's bottom line.
* **Stability rules:** a mode must hold for 8 s before a *lower-priority* mode may replace it (prevents flicker on rolling roads); a *higher-priority* mode replaces immediately. No animation on change — the label and content just switch. Missing data → that mode's hero shows `--`, never a stale value.
* **Setting:** Focus panel **Auto** (default) / **Always efficiency**. COOLANT still takes over in both (safety).
* **Coolant gauge** (mode 1 only): 240° arc, 40→120 °C, stroke 18 dp, round caps; track `line`; zone ticks 4 dp just **outside** the arc: `info` 40–60, `warn` 100–103, `crit` 103–120; value arc and number in the zone colour; learned fan peak (`CONFIG.fan_peak`) as a small `ink3` tick on the outer edge.

* **Empty states** (centre of the content area, replacing the three cards): large `ic_drive` in `stale`, a 24 dp sentence ("Waiting for the ESP32", "Waiting for engine data") with one line on what to do or what is happening, and a button where one helps. After a lost scanner the bar keeps showing the trip so far.

### 5.2 Alert banner
Full content width. On Drive 74 dp high over the **bottom bar**, so no meter is covered; on the other screens 88 dp high under the title. It overlays; nothing reflows.

| Priority | Background | Text | Left icon | Lifetime |
| :--- | :--- | :--- | :--- | :--- |
| P1 | `crit` | white 24 sp Bold | `ic_alert` white | until tapped or 15 s; border pulses (2 dp white inner stroke on/off at 1 Hz) |
| P2 | `warnCard` with its frame | `warnCard` ink, 22 dp Medium | triangle | 6 s |
| P3 | `infoTint`, 2 dp `info` left bar | `ink` 22 sp Medium | `ic_info` `info` | 6 s |

Text = the event `msg` (or the app's phrase for `DTC_PENDING` / road warnings). One line, ellipsised; a small `✕` at the right (48 dp target). Only one banner at a time; a higher priority replaces a lower one immediately.

### 5.3 Floating pill (overlay over Android Auto)
Maps is light in the day, so the pill must stand out without being loud.
* Size: height 64 dp, width wraps content (≈ 320 dp full, ≈ 150 dp compact). Radius full.
* Day: `surface` at 96 % opacity, 1 dp `lineStrong` border, **one** soft shadow (y 2 dp, blur 8 dp, black 18 %). Night: night `surface` 94 %, night `lineStrong` border, no shadow.
* Content (left→right, 16 dp padding, 1 dp `line` vertical dividers 32 dp tall between groups): gear 34 sp Bold `ink` · coolant 24 sp Bold (zone colour) + `°` · km/L 24 sp Bold + `km/L` unit 15 sp `ink3` · grade 20 sp Medium `ink2`. Compact = gear + coolant only.
* Shift hint: a solid arrow and the gear to take, right after the gear digit; up in `good`, down in `warnText`.
* Road ahead: the sign of a breaker or a pothole and the distance in tens of metres come first, and km/L and grade make room, so the pill gets no wider over the map. This also shows in compact.
* Muted: a crossed-out speaker and the minutes left come last.
* P1: whole pill `crit` fill, white text = short alert text (max ~22 chars, e.g. "BRAKES VERY HOT") for 10 s, then back. P2: 2 dp `warn` border for 6 s. Disconnected: values replaced by `ESP32 –` or `OBD –` in `ink3`.
* Default position: top-right, 16 dp from the edges. Drag anywhere; on release snaps to the nearest left/right edge, and a pill that gets wider grows away from that edge. Tap → quick strip, at once (no double tap, which would delay every tap); long-press (600 ms) → compact/full.
* **Quick strip:** four buttons of 118 × 76 dp, icon over a 17 sp label: **Summary**, **+ Breaker**, **Mute 5 min** (**Unmute** while muted), **Open app**. It is a window of its own, opens under the pill (above it when there is no room), never on the top left 42 % × 45 % of the screen where Maps shows its turn card, and closes after 4 seconds, on a second tap of the pill, or when the pill is dragged. The pill answers "+ Breaker" with "Breaker saved" or "No GPS yet" for 2.5 seconds.
* Neither window can take the focus (`FLAG_NOT_FOCUSABLE`), and each is only as large as what it shows.
* "Mute 5 min" silences warnings and tips (P2, P3). P1 alerts and the redline beep always sound.

### 5.4 Trip
Title "Trip". Grid of tiles, 3 columns × 3 rows (each tile `label` + `valueL`): Distance, Fuel used, Cost (with `₹/km` caption), Average km/L, Duration, Idle (time + litres caption), Fuel cut % of moving time, Clutch heat (kJ + kJ/km caption), Max coolant. Under the grid, a chip row: `Lugging 3`, `Harsh accel 1`, `Harsh braking 0` (neutral chips; warn variant when > 0). Bottom-right: secondary button **Reset trip** (driving-locked). Below: past drives (date · km · ₹ · km/L). **Tap one for its report card**: grade, cost, distance, time, mileage and how it compares with the earlier drives.

### 5.5 Health
Title "Health". **While moving:** one summary card only — "Engine: 0 codes · Battery 13.9 V · AC cooling" with state chips. **When parked:** a vertical stack of cards (scroll allowed only when parked), each card 24 dp padding:
1. **Engine codes** — chips per code (crit = stored, warn = pending) + phrase on a list row; freeze frame as a 2-column key/value table (15 sp `ink3` keys, 20 sp `ink` values). Buttons: Read codes (secondary), Clear codes (danger).
2. **Misfire** — 4 bars labelled `CYL 1–4`, value `cur / ewma`.
3. **Fuel trims** — two tiles (Idle, Cruise) with signed % values and a sparkline each; ±5 % band shown.
4. **Battery** — charging voltage tile + last crank minimum tile with sparkline.
5. **Temperatures & AC** — Vent / Cabin / Outside tiles + AC state chip.
6. **Lifetime** — Engine hours, Idle %, Total km, Cold starts, Short trips, Clutch heat lifetime (from `LIFETIME`).
7. **Recent alerts** — list rows with a 8 dp priority dot, time, message.

### 5.6 Tools
Title "Tools". 2-column grid of **action cards** (each: `title`, one 20 sp `ink2` sentence, then its buttons at the bottom): OLED page (segmented control 0/1/2), Mount calibration (Start/Stop primary/secondary + live distance), Gear calibration (Start/Stop + band list after), Speed calibration (live GPS vs OBD numbers in `valueM`, **Use this value** primary button enabled only when steady), Temperature probes (list rows with live °C and a 3-segment role control), Restart ESP32 (secondary). Parked-only items show the driving-lock state.

### 5.7 Settings
Title "Settings". Two panes at every size: left the sections (Car, Sensors, Alerts, Display, Sounds, Phone, App, Advanced), right the rows of the selected one. Every setting is within two taps: the section, then the row. Rows: label 20 sp + current value right-aligned in `ink2` + chevron; toggles inline; numbers open the keypad dialog. Advanced section header shows a warn chip "For tuning from logs". Every ESP32-backed row shows the feedback state after a change. **Display** section: theme, night colours, night dimming, dashboard style (with "In swipe" switches), font, pill. **Sounds** section: voice of the warnings (a list of all sentences with **Play** and **Use my file**), welcome sound, engine sound, speed volume with its knob test.

### 5.8 Diag
Title "Diagnostics". Two cards side by side: **ESP32** (DIAG + BOOT fields) and **App** (counters), each a 2-column table in `mono`; values that indicate a problem (`drop > 0`, `i2c_rec > 0`, `hb_fault`, `imu_ok:false`…) in `critText`. Below: DISCOVERY card. Button **Send status** (secondary, with feedback state).

### 5.9 Onboarding
Single card, centered, max 760 dp wide. Title "Set up Co-Pilot" + one sentence. Checklist rows (72 dp): status icon (`ic_check` good / `ic_alert` warn / pending spinner) + 20 sp sentence + right-aligned **Fix** secondary button (hidden once done). Footer: primary button **Done** enabled when the required rows (overlay, location, battery, ESP32 connected) are green.

---

## 6. Interaction rules

1. **Touch targets** ≥ 64 dp tall (rail items 80 dp or more). Hit area may exceed the visual (e.g. `✕` icon 24 dp, target 48 dp).
2. **One tap does one thing.** No double-tap and no long-press except on the pill. The only swipe is the style change on Drive, and it is locked above 5 km/h. No pull-to-refresh.
3. **Driving lock** (corrected speed > 5 km/h): keypad, dialogs with text, probe roles, thresholds, Clear codes, Reset trip, Delete logs are disabled (§4 Disabled style). One-tap controls stay live.
4. **Feedback within 100 ms** for every press (pressed colour), and the §4 feedback state for anything that talks to the ESP32.
5. **Scrolling:** Drive never scrolls. Other screens fit at 1024×600 when moving; vertical scroll is allowed only when parked, with a plain 4 dp `lineStrong` scrollbar, no overscroll glow.
6. **No modal surprises:** alerts never open dialogs; only the user's own actions open dialogs.
7. **Copy:** sentence case, short, plain English (India). Labels are nouns ("Coolant"), buttons are verbs ("Read codes"). No exclamation marks except P1 messages from the firmware. No jargon on Drive/Trip/Health; PIDs, hex and counters only on Diag.

---

## 7. Motion and rendering

* **No animations** except: the pending spinner (1 rev/s) and the P1 banner border pulse (1 Hz). No screen transitions, no fades, no ripples (`android:background` state lists only), no animated value counters.
* Redraw only when a displayed value changed (compare against the last drawn snapshot). Drive ≤ 5 Hz, pill ≤ 2 Hz, other screens 2 Hz, nothing when not visible.
* Canvas views pre-allocate every `Paint`, `Path`, `RectF` and measured text width in `onSizeChanged`; **zero allocations in `onDraw`**.
* Hardware acceleration on; no `setLayerType(SOFTWARE)`; no alpha on large views (use colours with alpha in the token instead).

---

## 8. Do / Don't

| Do | Don't |
| :--- | :--- |
| Big tabular numerals, small grey units | Mixed font sizes inside one value, proportional digits |
| 1 dp hairline borders, flat white cards | Drop shadows on cards, gradients, glassmorphism, blur |
| State as colour **and** icon, word or block | Coloured headers, coloured card backgrounds for decoration |
| `--` in `stale` for unknown values | `0`, `NaN`, `null`, blank space, or a frozen last value |
| One accent for bars, selection & primary action | The accent for warnings; several accent colours |
| Line icons from the listed set | Emoji, clip-art, PNG icons, icon fonts |
| Consistent 8 dp grid, 24 dp padding, 16 dp gutters | Ad-hoc margins, centred-by-eye layouts |
| Instant, still screens | Material ripples, transitions, bouncing, shimmer, skeleton loaders |
| One banner, one message | Stacked toasts, snackbars for alerts, dialogs for alerts |
| Night palette after dark | A white screen at night |

---

## 9. Acceptance checklist

Checked by tests on every build: contrast and warning looks (`PaletteTest`), characters and digit widths of the fonts (`FontTest`), the day/night switch (`NightChooserTest`), meters and their last minute (`SignalsTest`), Focus panel rules (`FocusModeTest`). With `-Pscreenshots`, also the swipe lock, favourites, touch areas, keypad size and Settings (`DriveViewTest`), and pictures of every screen at 1024×600, 1280×720 and phone size, in all three palettes.

To look at by eye, on the pictures and then on the head unit:

1. No borrowed symbol, nothing clipped, nothing overlapping.
2. Every unknown value is `--`.
3. A warning is seen without colour (look at the picture in greyscale).
4. While moving, locked controls are disabled and say why.
5. On the head unit: the night switch does not flash, and `adb shell dumpsys gfxinfo com.copilot.amaze` shows no frame over 32 ms on Drive.
