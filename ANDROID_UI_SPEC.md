# Android Head-Unit App — UI / UX Specification (light theme)

**Status: mandatory.** This file is the authority for everything visual in the app described in [ANDROID_APP_PLAN.md](ANDROID_APP_PLAN.md). Content (which values, which buttons, which commands) comes from that plan's §9; **how it looks and behaves comes from here.** Where they disagree on visuals, this file wins. Message fields come from [PROTOCOL.md](PROTOCOL.md).

**Visual target:** [`diagrams/app_ui_mockup.svg`](diagrams/app_ui_mockup.svg) — the Drive screen at 1024×600 (Focus panel in Efficiency mode), thumbnails of the other Focus panel modes, the overlay pill, banners and core components. Match it.

![App UI mockup](diagrams/app_ui_mockup.svg)

---

## 1. Design direction

**"Instrument, not app."** A calm, precise, light cockpit: white surfaces on a cool grey canvas, near-black numerals, hairline borders, one teal accent, and colour used **only** to signal state. It should look like a premium car's instrument cluster rendered in paper-white, never like a generic settings app.

Five rules that define the style:
1. **Numbers are the heroes.** Values are big, bold and tabular; labels and units are small, grey and quiet.
2. **Flat and crisp.** No shadows (one exception: the pill), no gradients, no glass, no blur. Depth comes from 1 dp borders and spacing.
3. **One accent.** Teal marks *selection and primary actions only*. Green / amber / red / blue mean *state* and nothing else.
4. **Generous, rigid grid.** Everything sits on an 8 dp grid with fixed gutters. Nothing floats, nothing is centred "by eye".
5. **Silence by default.** No decoration, no illustrations, no emoji, no animation. When nothing is wrong, the screen is calm and nearly monochrome.

---

## 2. Design tokens (the only allowed values)

All colours, sizes and radii live in `res/values/colors.xml`, `res/values/dimens.xml` and a Kotlin `object Ui` (pre-built `Paint`s for Canvas views). **No literal colour or size anywhere else in the code.** Reviewers reject any hex value outside these files.

### 2.1 Colour — Day (default, light theme)

| Token | Hex | Use | Contrast on white |
| :--- | :--- | :--- | :---: |
| `bg` | `#F2F4F7` | Screen canvas behind cards | — |
| `surface` | `#FFFFFF` | Cards, rail, tiles, dialogs | — |
| `surfaceSunken` | `#F8F9FB` | Inputs, segmented-control track, gauge track fill | — |
| `line` | `#E4E7EC` | 1 dp borders and dividers | — |
| `lineStrong` | `#D0D5DD` | Outlined buttons, pill border, focused input | — |
| `ink` | `#0B1220` | Primary numbers and text | 18.7 : 1 |
| `ink2` | `#475467` | Secondary text, units under big values | 7.7 : 1 |
| `ink3` | `#667085` | Labels, captions (minimum for any readable text) | 5.0 : 1 |
| `stale` | `#98A2B3` | **Only** for `--` placeholders and disabled icons | 2.6 : 1 (placeholder) |
| `accent` | `#0F766E` | Selected nav item, primary buttons, toggles on, links | 5.5 : 1 |
| `accentTint` | `#E6F4F2` | Selected nav item background, accent chip background | — |
| `good` | `#067647` | Healthy state text / icon | 5.7 : 1 |
| `goodTint` | `#E7F6EC` | Healthy chip background, eco-shift badge | — |
| `warn` | `#F79009` | **Fill only** (bars, banner, badge) — never text on white | text on it: `ink` 8.0 : 1 |
| `warnText` | `#93370D` | Amber-state text on white or `warnTint` | 7.5 : 1 |
| `warnTint` | `#FFF6E5` | Amber chip / banner background | — |
| `crit` | `#D92D20` | Critical fills (P1 banner, pill, gauge zone) | white on it 4.8 : 1 |
| `critText` | `#C4320A` | Critical text on white | 5.5 : 1 |
| `critTint` | `#FEECEB` | Critical chip background | — |
| `info` | `#175CD3` | P3 info, "cold" coolant zone | 6.0 : 1 |
| `infoTint` | `#EAF2FF` | Info chip / banner background | — |

### 2.2 Colour — Night (automatic)

A white screen at night dazzles the driver. Night palette switches **automatically**: when the head unit reports night mode (`Configuration.uiMode` night flag — most units set it from the headlight wire), otherwise between local sunset and sunrise (computed from the last GPS fix with the standard NOAA formula). Setting: **Theme: Auto (default) / Light / Dark.**

| Token | Night hex |
| :--- | :--- |
| `bg` | `#0C1117` |
| `surface` | `#141B24` |
| `surfaceSunken` | `#10161E` |
| `line` / `lineStrong` | `#222C38` / `#2E3A48` |
| `ink` / `ink2` / `ink3` | `#E6EAF0` / `#A9B4C2` / `#8592A3` |
| `stale` | `#556170` |
| `accent` / `accentTint` | `#2DD4BF` / `#0F2E2B` |
| `good` / `goodTint` | `#47CD89` / `#0F2A1D` |
| `warn` / `warnText` / `warnTint` | `#FDB022` / `#FDB022` / `#2E2410` |
| `crit` / `critText` / `critTint` | `#F04438` / `#F97066` / `#331716` |
| `info` / `infoTint` | `#53B1FD` / `#0F2238` |

Theme switching = swap the token set and redraw; no activity recreation, no fade. This requires `android:configChanges="uiMode|…"` on `MainActivity` and handling the swap in `onConfigurationChanged()` (see ANDROID_APP_PLAN §3) — otherwise Android recreates the activity every time the head unit toggles night mode.

### 2.3 Typography

System sans-serif (Roboto on most units); **no bundled fonts**. All numerals use **tabular figures** (`fontFeatureSettings = "tnum"`) so values never jitter. Sizes in sp; line height = 1.15× for numbers, 1.3× for text.

| Token | Size / weight | Use |
| :--- | :--- | :--- |
| `display` | 168 sp / Bold | Gear digit only |
| `valueXL` | 72 sp / Bold | Focus panel hero number (km/L, grade, ₹, distance, coolant when warning) |
| `valueL` | 48 sp / Bold | Tile primary values |
| `valueM` | 32 sp / Bold | Secondary values, speed under the gauge |
| `title` | 24 sp / Medium | Screen titles, card titles |
| `body` | 20 sp / Regular | Sentences, list rows, banner text uses 22 sp Medium |
| `label` | 15 sp / Medium, UPPERCASE, letter-spacing 0.08 em, `ink3` | Labels above values ("COOLANT", "NOW") |
| `unit` | 40 % of its value size, Medium, `ink2`, baseline-aligned, 4 dp gap | "km/L", "°C", "V" |
| `mono` | 15 sp / Regular, monospace | Diag screen only |

Minimum anywhere: **15 sp** (labels), **20 sp** for anything a driver should read while moving. Test at system font scale 1.3: nothing may clip or overlap (values shrink to fit using a measured `textSize`, never wrap).

### 2.4 Spacing, shape, borders

* **Grid:** 8 dp. Allowed spacings: 4, 8, 12, 16, 24, 32, 48.
* **Screen padding:** 24 dp. **Gutter** between cards/tiles: 16 dp.
* **Radii:** cards 20 dp, tiles 16 dp, buttons 14 dp, chips/pill fully rounded (height/2), inputs 12 dp.
* **Borders:** every card, tile and the rail have a 1 dp `line` border. No shadows anywhere **except the floating pill** (one soft shadow so it separates from the map).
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
| **Segmented control** | Track `surfaceSunken`, radius 14, height 56 dp; selected segment `surface` with 1 dp `lineStrong` border and `ink` text; others `ink2`. Used for Voice level, Theme, Log mode, OLED page. |
| **Chip** | Height 36 dp, radius full, 12 dp horizontal padding, 15 sp Medium. Variants: neutral (`surfaceSunken`/`ink2`), good (`goodTint`/`good`), warn (`warnTint`/`warnText`), crit (`critTint`/`critText`), info (`infoTint`/`info`). |
| **List row** | Height ≥ 72 dp, 20 sp text, optional 15 sp `ink3` secondary line, value or chevron right-aligned, 1 dp `line` divider inset 24 dp. |
| **Numeric keypad dialog** | Full-height sheet from the right (no animation), 3×4 keys of 88×72 dp, big 48 sp entry field, min/max shown under it, OK = primary button, Cancel = secondary. Never the system keyboard. |
| **Confirm dialog** | Centered card 560 dp wide, `title`, one sentence of consequence, buttons right-aligned: Cancel (secondary) then the action (primary or danger). |
| **Feedback state** (every command button) | Idle → **pending**: 20 dp spinner (thin `accent` arc rotating, the only continuous animation allowed) replaces the icon → **done**: `ic_check` in `good` for 1.5 s → idle; or **failed**: label becomes "No reply" in `critText` for 3 s. |
| **Sparkline** | Canvas, 2 dp `ink2` line, no axes, last point as a 6 dp dot; optional band (e.g. ±5 % trims) as a `goodTint` rectangle behind. Max 60 points. |
| **Bar** (brake heat, misfire) | Track `surfaceSunken` radius full, height 16 dp; fill `good`/`warn`/`crit` by thresholds; value text right of the bar. |
| **Gauge arc** (coolant) | See §5.1. |

---

## 5. Screens

Content lists are in ANDROID_APP_PLAN §9.3–§9.10; this section fixes the visual structure.

### 5.1 Drive (default screen) — see the mockup
```
┌──────┬───────────────────────────────────────────────────────────────────────┐
│ rail │ [ESP32●] [OBD 7.4 Hz●] [IMU●] [REC●]                    (status, 40dp) │
│      │ [ALERT BANNER — 88 dp, only when an alert is active]                  │
│ Drive├──────────────┬───────────────────────────────┬───────────────────────┤
│ Trip │ GEAR card    │ FOCUS PANEL (adaptive)        │ COOLANT  88 °C Normal │
│ Health│   3         │ EFFICIENCY                    │ ●───────────|──▬▬     │
│ Tools│  (168sp)     │   17.2 km/L    ₹6.1 per km    │ TRIP AVG 15.9 km/L    │
│ Settings│ ▲ 4 eco   │   ▓▓▓▓▓▓▓▓▓|░░░░  (vs avg)    │ GRADE    +1.2°        │
│ Diag │              │   42 km/h · 2,450 rpm         │ BATTERY  13.9 V       │
│      ├──────────────┴───────────────────────────────┴───────────────────────┤
│      │ TRIP ₹24 · 4.1 km · 0:18               [brake bar]       [OLED ▸ 2] │
└──────┴───────────────────────────────────────────────────────────────────────┘
```
* **Column weights:** gear 26 % · Focus panel 40 % · tiles 34 % of the content width. Main row fills the height between the status row and the bottom strip.
* **Gear card:** digit 168 sp `ink`, centred horizontally, upper two-thirds. `N` for neutral, `–` (en dash, `stale`) for unknown. Shift advice below as a chip: eco `▲ 4` = good chip; lugging `▼ 2` = warn chip. Nothing else in this card.

#### Focus panel (centre card) — shows the one thing that matters right now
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
* **Footer** (all modes except COOLANT): speed (`valueM`) + `km/h` + `· 2,450 rpm` (`body`, `ink2`) on the card's bottom line.
* **Stability rules:** a mode must hold for 8 s before a *lower-priority* mode may replace it (prevents flicker on rolling roads); a *higher-priority* mode replaces immediately. No animation on change — the label and content just switch. Missing data → that mode's hero shows `--`, never a stale value.
* **Setting:** Focus panel **Auto** (default) / **Always efficiency**. COOLANT still takes over in both (safety).
* **Coolant gauge** (mode 1 only): 240° arc, 40→120 °C, stroke 18 dp, round caps; track `line`; zone ticks 4 dp just **outside** the arc: `info` 40–60, `warn` 100–103, `crit` 103–120; value arc and number in the zone colour; learned fan peak (`CONFIG.fan_peak`) as a small `ink3` tick on the outer edge.

#### Tiles column
* **COOLANT tile** (tall, ≈ 31 % of the column): label `COOLANT` with a right-aligned state word — `Cold` (`info`, < 60), `Normal` (`good`), `Hot` (`warnText`, 100–102), `Overheat` (`critText`, ≥ 103); value `valueL` 48 sp + `°C`; below it a **mini band**: 8 dp track `line` for 40–120 °C with the 100–103 segment `warn` and 103–120 `crit` painted on the track, a 16 dp `ink` marker dot (2.5 dp white ring) at the current value (dot takes the zone colour outside normal), and the learned fan peak as a 2 dp `ink3` tick.
* `TRIP AVG` km/L, `GRADE` (signed; `--` when absent) and `BATTERY` (V; `warnText` < 12.4 V running, `critText` < 12.0 V) share the rest equally with `valueM` 32 sp.

#### Bottom strip
Card, height 104 dp (so its 72 dp button fits with 16 dp padding): trip summary text 22 sp (`₹24 · 4.1 km · 0:18`), then right-aligned: brake-heat bar 200 dp (only when `brake_idx ≥ 20` **and** the Focus panel is not in DESCENT, which already shows it) and a secondary button `OLED ▸ 2` (cycles pages; label shows the next page number). No fuel-cut chip here — the Focus panel shows it.

* **Empty states** (centre of the content area, replacing the three cards): large `ic_drive` in `stale`, 24 sp `ink2` sentence: "Waiting for ESP32…" or "ESP32 connected — waiting for engine data", plus the ELM status in 15 sp `ink3` ("Connecting to OBDII…", "Car's computer not answering").

### 5.2 Alert banner
Full content width, height 88 dp, radius 16, sits directly under the status row and pushes nothing — it **overlays** the top of the cards (cards don't reflow).

| Priority | Background | Text | Left icon | Lifetime |
| :--- | :--- | :--- | :--- | :--- |
| P1 | `crit` | white 24 sp Bold | `ic_alert` white | until tapped or 15 s; border pulses (2 dp white inner stroke on/off at 1 Hz) |
| P2 | `warnTint`, 2 dp `warn` left bar (8 dp wide) | `ink` 22 sp Medium | `ic_alert` `warnText` | 6 s |
| P3 | `infoTint`, 2 dp `info` left bar | `ink` 22 sp Medium | `ic_info` `info` | 6 s |

Text = the event `msg` (or the app's phrase for `DTC_PENDING` / road warnings). One line, ellipsised; a small `✕` at the right (48 dp target). Only one banner at a time; a higher priority replaces a lower one immediately.

### 5.3 Floating pill (overlay over Android Auto)
Maps is light in the day, so the pill must stand out without being loud.
* Size: height 64 dp, width wraps content (≈ 320 dp full, ≈ 150 dp compact). Radius full.
* Day: `surface` at 96 % opacity, 1 dp `lineStrong` border, **one** soft shadow (y 2 dp, blur 8 dp, black 18 %). Night: night `surface` 94 %, night `lineStrong` border, no shadow.
* Content (left→right, 16 dp padding, 1 dp `line` vertical dividers 32 dp tall between groups): gear 34 sp Bold `ink` · coolant 24 sp Bold (zone colour) + `°` · km/L 24 sp Bold + `km/L` unit 15 sp `ink3` · grade 20 sp Medium `ink2`. Compact = gear + coolant only.
* P1: whole pill `crit` fill, white text = short alert text (max ~22 chars, e.g. "BRAKES VERY HOT") for 10 s, then back. P2: 2 dp `warn` border for 6 s. Disconnected: values replaced by `ESP32 –` or `OBD –` in `ink3`.
* Default position: top-right, 16 dp from the edges. Drag anywhere; on release snaps to the nearest left/right edge. Tap → open app; long-press (600 ms) → compact/full.

### 5.4 Trip
Title "Trip". Grid of tiles, 3 columns × 3 rows (each tile `label` + `valueL`): Distance, Fuel used, Cost (with `₹/km` caption), Average km/L, Duration, Idle (time + litres caption), Fuel cut % of moving time, Clutch heat (kJ + kJ/km caption), Max coolant. Under the grid, a chip row: `Lugging 3`, `Harsh accel 1`, `Harsh braking 0` (neutral chips; warn variant when > 0). Bottom-right: secondary button **Reset trip** (driving-locked). Phase C: the trip history card below (list rows: date · km · ₹ · km/L).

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
Title "Settings". Two-pane on ≥ 1024 dp width: left = section list (Car, Inputs fitted, Alerts, Overlay, Logging, Display, Advanced, App) as list rows with the selected one in `accentTint`; right = that section's rows. Rows: label 20 sp + current value right-aligned in `ink2` + chevron; toggles inline; numbers open the keypad dialog. Advanced section header shows a warn chip "For tuning from logs". Every ESP32-backed row shows the feedback state after a change. **Display** section: Theme (Auto/Light/Dark segmented), Pill on/off, Compact by default.

### 5.8 Diag
Title "Diagnostics". Two cards side by side: **ESP32** (DIAG + BOOT fields) and **App** (counters), each a 2-column table in `mono`; values that indicate a problem (`drop > 0`, `i2c_rec > 0`, `hb_fault`, `imu_ok:false`…) in `critText`. Below: DISCOVERY card. Button **Send status** (secondary, with feedback state).

### 5.9 Onboarding
Single card, centered, max 760 dp wide. Title "Set up Co-Pilot" + one sentence. Checklist rows (72 dp): status icon (`ic_check` good / `ic_alert` warn / pending spinner) + 20 sp sentence + right-aligned **Fix** secondary button (hidden once done). Footer: primary button **Done** enabled when the required rows (overlay, location, battery, ESP32 connected) are green.

---

## 6. Interaction rules

1. **Touch targets** ≥ 72 dp tall (rail items 88 dp, primary actions 88 dp), ≥ 16 dp apart. Hit area may exceed the visual (e.g. `✕` icon 24 dp, target 48 dp).
2. **One tap does one thing.** No double-tap, no swipe gestures, no long-press except on the pill. No pull-to-refresh.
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
| Colour only for state (good/warn/crit/info) | Coloured headers, coloured card backgrounds for decoration |
| `--` in `stale` for unknown values | `0`, `NaN`, `null`, blank space, or a frozen last value |
| Teal accent for selection & primary action | Teal for warnings; several accent colours |
| Line icons from the listed set | Emoji, clip-art, PNG icons, icon fonts |
| Consistent 8 dp grid, 24 dp padding, 16 dp gutters | Ad-hoc margins, centred-by-eye layouts |
| Instant, still screens | Material ripples, transitions, bouncing, shimmer, skeleton loaders |
| One banner, one message | Stacked toasts, snackbars for alerts, dialogs for alerts |
| Night palette after dark | A white screen at night |

---

## 9. Acceptance checklist (attach screenshots to the commit)

1. Screenshots of every screen at **1024×600**, plus Drive at **1280×720** and **1920×720**, in **Light and Dark**, and the pill over Google Maps (day and night).
2. Drive side-by-side with `diagrams/app_ui_mockup.svg`: same structure, proportions within ±10 %, same tokens.
3. Focus panel: replay `sample_drive.jsonl` (ANDROID_APP_PLAN §11.2 — it contains a segment for every mode plus stale-IMU and ELM-drop stretches); screenshot each mode (coolant ≥ 100 °C, descent, climb, idle stop, fuel cut, cruising) and confirm the mode order, the 8 s hold rule and `--` for missing data. The same rules are unit-tested in `FocusModeTest` (ANDROID_APP_PLAN §11.1); both must pass.
4. No colour or dimension literals outside the token files (grep the source for `#[0-9A-Fa-f]{6}` and `Color.rgb` outside `res/values` and `Ui.kt`).
5. Font scale 1.3: no clipping or overlap on any screen.
6. Every touch target ≥ 72 dp (rail 88 dp) — verify with layout bounds (`Developer options → Show layout bounds`).
7. Every unknown value renders as `--` (test with Replay: unplug-ESP32 and stale-IMU segments).
8. Driving lock: Replay a moving segment; all locked controls show the disabled style and helper text.
9. Night switch: toggling system night mode (or Theme = Dark) swaps palettes without recreating the activity and without a flash.
10. `adb shell dumpsys gfxinfo com.copilot.amaze`: no frame > 32 ms on Drive with the banner showing.
