# ESP32 ↔ Head Unit Serial Protocol

The single reference for every message the firmware ([`copilot/src/main.cpp`](copilot/src/main.cpp)) sends and accepts. The Android app, the replay tools and future firmware changes must all follow this file.

> Replaces the message format in [AUDIO_EVENT_ENGINE_ARCHITECTURE.md](AUDIO_EVENT_ENGINE_ARCHITECTURE.md) (`"type":"EVENT"` / `"type":"TELEMETRY"`). That document's audio design (ducking, priorities, debounce) still applies; its message format does not.

---

## 1. Transport

| Property | Value |
| :--- | :--- |
| Link | USB cable, ESP32 DevKit's USB-UART chip (CP2102 / CH340) |
| Baud | **921600**, 8N1 |
| Framing | One message per line, terminated by `\n` (the firmware sends `\r\n`; strip both) |
| Direction | ESP32 → app: all line types below. App → ESP32: JSON commands (section 4). |
| Clock | Every `t` field is the ESP32's `millis()` (ms since boot). It restarts at 0 on every key-on. |
| Line length | ≤ 767 characters (CONFIG is ~680) |

**Parsing rule:** a line starting with `I,` is an IMU sample (CSV). A line starting with `{` is JSON; its `"k"` field gives the type. Ignore anything else (boot noise from the ESP32 ROM).

**Clock alignment for GPS:** for every received line, compute `offset = android_elapsedRealtime_ms − t` and keep the **smallest** offset seen over the last few seconds (USB delay only ever adds time). Stamp each GPS fix as `t = location.getElapsedRealtimeNanos() / 1e6 − offset`. Reset the offset whenever a `BOOT` line arrives.

---

## 2. Line types (ESP32 → app)

| `k` | Name | Rate | Purpose |
| :---: | :--- | :--- | :--- |
| `I` (CSV) | IMU sample | 200 Hz | Raw MPU-6050 data for logging and replay |
| `O` | OBD reply | When each reply arrives | Fresh engine values only, never repeated |
| `T` | Telemetry | 5 Hz while the ELM327 is connected | Derived state for the dashboard and pill |
| `E` | Event | When triggered | Alerts, cues, and detector outputs |
| `D` | Discovery / config / status | Boot, on change, on request | Capabilities and settings |
| `S` | Summary | Occasional | Fault codes, freeze frame, misfires, trims, dyno |
| `C` | CAN sniffer | Every 5 s, only if enabled | Phase 6 experiment |

### 2.1 `I` — IMU sample (CSV)

```
I,<t>,<ax>,<ay>,<az>,<gx>,<gy>,<gz>
I,10452,172,-66,8143,8,-23,3
```

| Field | Unit | Notes |
| :--- | :--- | :--- |
| `t` | ms | Synthesised at exact 5 ms spacing from the FIFO |
| `ax ay az` | raw counts | **±4 g range: 8192 counts = 1 g.** Sensor axes, not car axes. |
| `gx gy gz` | raw counts | **±500 °/s range: 65.5 counts = 1 °/s.** Sensor axes. |

Car axes come from the `axis` setting in the `CONFIG` line (section 2.5): `[forward, left, up]`, each coded `0:+X 1:−X 2:+Y 3:−Y 4:+Z 5:−Z`. Replays must apply that mapping. `I` lines are absent while `imu_out` = 0 (detectors still run).

### 2.2 `O` — fresh OBD reply

Only the fields that arrived in that reply are present. Values are rounded to 0.1. **Speed here is raw OBD speed** (not corrected by `speed_cal`).

```json
{"k":"O","t":10468,"rpm":1840,"spd":38,"thr":19.6,"lod":34.1,"map":48}
```

| Field | PID | Unit |
| :--- | :---: | :--- |
| `rpm` | `0C` | rpm |
| `spd` | `0D` | km/h (raw, whole numbers) |
| `thr` | `11` | % throttle |
| `lod` | `04` | % calculated load |
| `map` | `0B` | kPa |
| `ect` | `05` | °C coolant |
| `iat` | `0F` | °C intake air |
| `maf` | `10` | g/s (only if supported) |
| `stft` / `ltft` | `06` / `07` | % short / long-term fuel trim |
| `baro` | `33` | kPa |
| `fsys` | `03` | fuel-system status byte (bit `0x04` = decel fuel cut / open loop on load) |
| `v` | `ATRV` | V, read by the ELM327 at its supply input |

### 2.3 `T` — telemetry (5 Hz)

**Stale data is never sent as live.** Fast-lane OBD values (rpm, speed, throttle, load, MAP, MAF) count as unknown 2 s after the last reply, and every OBD value is unknown while the ELM327 is disconnected; unknown fields are simply absent. The OLED shows `--` for the same fields.

```json
{"k":"T","t":10600,"gear":3,"spd":39.9,"grade":1.2,"fx":0.041,"vdot":0.35,"lph":1.84,"kml":21.7,"cut":false,"brake_idx":0,"trip_km":4.12,"trip_l":0.231,"trip_rs":24,"clutch_kj":18,"obd_hz":7.4,"bt":true}
```

| Field | Unit | Notes |
| :--- | :--- | :--- |
| `gear` | — | `1`–`5`; `-1` = neutral / clutch in; `0` = unknown (below 10 km/h or between bands) |
| `rec_gear`, `shift` | — | Present only when coaching: `shift` = `"UP"` (eco, visual only) or `"DOWN"` (lugging) |
| `spd` | km/h | **Corrected** speed = raw × `speed_cal` |
| `grade` | ° | Road grade, OBD-corrected and mount-compensated; + = uphill. **Absent while the IMU is stale** (no sample for 250 ms) |
| `fx` | g | Forward specific force, low-passed and delayed to match OBD timing. Absent while the IMU is stale |
| `fy` | g | Sideways specific force, + = left, ~0.5 s low-pass (not delayed). Absent while the IMU is stale. Includes any mount roll or road camber; the app removes a slow baseline |
| `vdot` | m/s² | Acceleration from corrected speed (2 s least-squares slope) |
| `lph` | L/h | Instant fuel flow (0 during fuel cut) |
| `kml` | km/L | Instant economy; absent when stopped or at very low flow |
| `cut` | bool | Decel fuel cut active |
| `brake_idx` | 0–100 | Brake heat index (60 = use lower gear, 80 = pull over) |
| `trip_km`, `trip_l`, `trip_rs` | km, L, ₹ | Since key-on or `reset_trip`, using corrected speed and `price` |
| `cut_km` | km | Distance this trip with decel fuel cut active |
| `idle_s` | s | Engine running at 0 km/h this trip |
| `clutch_kj` | kJ | Clutch slip heat this trip |
| `vent_c`, `amb_c`, `cabin_c` | °C | DS18B20 probes, present only if fitted and assigned |
| `ill_on` | bool | Headlights on now. **Reserved: comes with firmware 1.3**, and only while `ill_dim` = 1. Until then it is absent, and the app switches its night colours at sunset |
| `vbat` | V | INA226 battery voltage, present only if fitted |
| `hb` | bool | Handbrake pin reads engaged (raw), present only if `handbrake` is enabled |
| `hb_fault` | bool | Handbrake input judged broken (alarm muted); present with `hb` |
| `obd_hz` | Hz | Measured fast-lane rate |
| `bt` | bool | ELM327 connected |

### 2.4 `E` — events

Common fields:

| Field | Notes |
| :--- | :--- |
| `t` | ms |
| `event` | Event ID (table below) |
| `prio` | `1` critical safety, `2` driving, `3` advisory |
| `msg` | Text to speak / show (absent for silent events) |
| `chime` | Sound name (absent if none) |
| `audio` | Present and `false` only for log-only events: the app must **not** play anything |
| other | Event-specific fields below |

The firmware already applies the cooldown listed; the app may add its own debounce. **P1 events also sound the ESP32's local buzzer unless a `heartbeat` arrived within the last 10 s** (section 4).

| Event | Prio | Chime | Cooldown | Extra fields | Trigger |
| :--- | :---: | :--- | :---: | :--- | :--- |
| `HILL_ROLLBACK` | 1 | `radar_beep` | 5 s | — | Stopped on > 3° incline, forward force drops (rolling back) |
| `HANDBRAKE_DRIVING` | 1 | `alert_urgent` | 5 s (hand-gated in `coach()`) | — | Handbrake on above 3 km/h for 1 s |
| `HANDBRAKE_SENSOR_FAULT` | 2 | `soft_bell` | once per boot | — | After 3 handbrake alarms, still "engaged" for 60 s above 20 km/h: a broken sensor wire reads as engaged. The handbrake alarm is muted until the next boot. |
| `COOLANT_OVERHEAT` | 1 | `alert_urgent` | 60 s | — | Coolant ≥ 103 °C |
| `FAN_NOT_RUNNING` | 1 | `alert_urgent` | 120 s | — | Stationary, above learned fan peak + 3 °C and rising |
| `OVERHEAT_HIGHWAY` | 1 | `alert_urgent` | 120 s | — | Above 60 km/h, above learned peak + 3 °C and rising |
| `BRAKE_HOT_80` | 1 | `alert_urgent` | 120 s | — | Brake heat index ≥ 80 |
| `BRAKE_HOT_60` | 2 | `double_marimba` | 180 s | — | Brake heat index ≥ 60 |
| `USE_LOWER_GEAR` | 2 | `double_marimba` | 120 s | — | Long descent, closed throttle, repeated braking, neutral or 4th/5th |
| `LUG_DOWNSHIFT` | 2 | `double_marimba` | 30 s | `gear`, `rec_gear` | Gear ≥ 3, < 1,450 rpm under load for 1.2 s |
| `COLD_ENGINE_REV` | 2 | `gentle` | 60 s | — | Coolant < 50 °C and > 2,600 rpm |
| `REDLINE_BEEP` | 2 | `redline_beep` | 3 s | — | Throttle > 65% and predicted rpm ≥ `redline` (no `msg`: beep only) |
| `CHARGING_LOW` | 2 | `soft_bell` | 10 min | — | Engine running, < 12.2 V for 60 s |
| `CHARGING_HIGH` | 2 | `soft_bell` | 10 min | — | > 15.0 V for 5 s |
| `DTC_PENDING` | 3 | `soft_bell` | 10 min | `codes` (array, only codes not yet announced this boot) | Pending codes found at connect; ELM327 reconnects re-read codes but never repeat an announcement |
| `DTC_CLEARED` | 3 | — | — | — | After `clear_dtc` (msg says success or failure) |
| `CLUTCH_WORN` | 3 | `soft_bell` | 10 min | `gear`, `ratio` | Ratio creeping 3–15% above its band at full throttle |
| `AC_WEAK` | 3 | `soft_bell` | 30 min | `vent_c`, `cabin_c` | AC cooling for 5 min but vent above `ac_vent_max` with cabin above `ac_cabin_min` |
| `BATTERY_WEAK` | 3 | `soft_bell` | — | `vmin`, `ms` | INA226 crank dip below 9.5 V |
| `BREAK_REMINDER` | 3 | `soft_bell` | every 30 min | — | 2 h driving without a 15-min stop |
| `CRANK` | 3 | — | — | `vmin` (V), `ms` | Every captured engine start (INA226). **`audio:false`** |
| `ROAD` | 3 | — | — | `type`, `t_hit`, `peak_g`, `spd`, `roll_dps`, `scrape` | Road feature for the app's GPS map. `type` = `BREAKER` / `POTHOLE` / `BUMP`; geotag with `t_hit`. **`audio:false`** |
| `CLUTCH_SLIP` | 3 | — | — | `kj`, `gear`, `trip_kj` | One clutch engagement's slip heat. **`audio:false`** |
| `WARMUP` | 3 | — | — | `sec`, `amb_c` | Cold start reached 80 °C. **`audio:false`** |

### 2.5 `D` — discovery, config and status

| `type` | When | Fields |
| :--- | :--- | :--- |
| *(none; has `elm`)* | ELM327 state change | `elm`: `connecting`, `connected`, `connect_failed`, `ecu_no_reply`, `lost` |
| `BOOT` | Every boot | `fw` (version), `build` (compile date and time, `copilot-1.2`+), `boots` (count), `rst` (reset-reason code), `rst_name` (e.g. `POWERON`, `BROWNOUT`, `PANIC`, `TASK_WDT`, `SW`, `UNKNOWN`), `trip_restored` (bool: trip and counters carried over from before a crash / watchdog / brownout / `reboot`; `POWERON` = key cycle never restores) |
| `DIAG` | Every 5 s | `rst`, `rst_name`, `drop` (lines refused since boot), `heap`, `heap_min`, `heap_max` (largest free block) — **bytes**; `stk_obd`, `stk_loop` (stack high-water marks, **bytes**; `-1` if unknown); `i2c_err` (failed I²C reads); `i2c_rec` (I²C driver restarts after SDA was found stuck low); `imu_ovf` (FIFO overflows); `imu_ok` (IMU sample within 250 ms); `oled_ok`; `ina_ok`; `ina_lead` (INA226 12 V lead reading plausibly); `ds_n` (DS18B20 probes found); `obd_age_ms` (ms since last fast-lane reply, `-1` if disconnected); `elm_reconn` (ELM327 reconnects this boot); `hb_fault` (handbrake input judged broken, alarm muted); `trip_restored`. Firmware `copilot-1.2`+ adds the chain fields in 2.5.3 |
| `CONFIG` | Boot, `status`, after any setting change or calibration | See below |
| `LIFETIME` | Boot, `status`, after any setting change or calibration (right after `CONFIG`) | `eng_h`, `idle_h`, `cold_starts`, `short_trips`, `total_km`, `clutch_kj_life` |
| `OVERSIZE` | When a serialized line exceeds 767 chars and is dropped | `what` (the dropped line's `type`, else `k`), `len` (measured length that would have been sent) |
| `DISCOVERY` | Each ELM327 connect | `elm_ver`, `proto`, `volt`, `pids` (3 hex bitmaps for PIDs 01–20, 21–40, 41–60), `m06` (raw `0600` reply), `m06_misfire` (bool), `maf` (bool), `ms_plain5`, `ms_suffix5` (ms for 5 requests), `suffix` (bool), `multi` (bool) |
| `DS18B20` | Boot, `ds_list`, `ds_role` | `probes`: `[{idx, rom, c, role}]` (`role` = `vent` / `outside` / `cabin` when assigned) |
| `LOG` | When a connection problem starts, repeats or clears; replayed by `logs` and `status` | See 2.5.1 |
| `TRC` | Every step the firmware takes on Bluetooth, the scanner, commands and the system (`copilot-1.2`+); replayed by `trace` and `status` | See 2.5.2 |

**`CONFIG` fields:** `mass`, `ve`, `fuel_cal`, `price`, `latency_ms`, `phi_deg` (mount offset), `axis` (`[fwd,left,up]` codes), `acc_lsb_g` (8192), `gyro_lsb_dps` (65.5), `bands` (5 × `[lo,hi]` rpm per km/h), `fan_peak` (learned °C, 0 = not learned), `hb`, `can`, `elm_mac`, `elm_name`, `speed_cal`, `wheel_r`, `redline`, `buzzer`, `app_alive`, `ill` (ILL-dim enabled), `ill_on` (headlight circuit live now), `thr` (object of detector thresholds, section 4), `ina`, `ds` (probe count), `mpu`, `oled`, `imu_out` (1 = stream `I` lines). Lifetime counters (`eng_h`, `idle_h`, `cold_starts`, `short_trips`, `total_km`, `clutch_kj_life`) are in the separate `LIFETIME` line, emitted right after `CONFIG`.

#### 2.5.1 `LOG` — connection problems in plain words (firmware `copilot-1.1`+)

```json
{"k":"D","type":"LOG","t":64012,"boot":212,"n":37,"lvl":"W","code":"elm_not_found","msg":"OBD scanner not found over Bluetooth.","hint":"Is it plugged into the OBD port ...","detail":"name OBDII; try 3, 14s"}
```

| Field | Notes |
| :--- | :--- |
| `t` | `millis()` **of the boot it happened in** (`boot`), not necessarily this one |
| `boot` | `boots` counter of that boot |
| `n` | Entry number; `(boot, n)` is unique, so the app drops entries it already has |
| `lvl` | `E` error, `W` warning, `I` info (recovered) |
| `code` | Stable id, table below. `msg` and `hint` are the firmware's wording for it |
| `detail` | Short context: try count and duration, the scanner's raw reply and port voltage, … |
| `again` | `true` on replays (`logs`, `status`): already sent once, maybe while nobody was listening |

The last 24 entries are kept in RTC memory: they survive a crash, watchdog, brownout or `reboot`
restart, not a power-on. A repeating failure is logged at tries 1, 3 and 10, then every 20th
(`W`, then `E` from try 10), not on every retry.

| `code` | `lvl` | When |
| :--- | :---: | :--- |
| `boot_brownout` / `boot_panic` / `boot_wdt` | E | At boot after that kind of restart |
| `boot_sw` | I | At boot after `reboot` |
| `app_never` | W | No `heartbeat` in the first 60 s after boot |
| `app_lost` | W | Heartbeats stopped (10 s). The ESP32 can't see the USB cable itself |
| `app_back` | I | Heartbeats again (`detail`: how long they were missing) |
| `elm_not_found` | W/E | Bluetooth connect by name failed |
| `elm_connect_failed` | W/E | Bluetooth connect to the saved `elm_mac` (or the scanned address) failed |
| `elm_scan_empty` | W/E | The Bluetooth search saw no devices at all (`copilot-1.2`+) |
| `elm_name_mismatch` | W | No device is called `elm_name`, but one looks like a scanner (`detail`: its real name and MAC); logged once (`copilot-1.2`+) |
| `elm_auth_failed` | W/E | The scanner refused the PIN, `1234` and `0000` both tried (`copilot-1.2`+) |
| `elm_no_at` | W/E | Bluetooth up, but an init AT command got no reply (`detail`: the command) |
| `ecu_no_reply` | W/E | Scanner answers, `0100` doesn't (`detail`: raw reply and `ATRV`) |
| `elm_low_volt` | W | `ATRV` below 11.5 V at discovery |
| `elm_lost_bt` | W | Bluetooth link dropped while reading |
| `elm_lost_silent` | W | 8 requests in a row unanswered while reading |
| `elm_ok` | I | Scanner connected and ECU answering (`detail`: failed tries before, if any) |

The OLED diagnostics page (page 2) shows the last `W`/`E` code, or `no problems`, and (`copilot-1.2`+)
the OBD phase.

#### 2.5.2 `TRC` — step-by-step trace (firmware `copilot-1.2`+)

```json
{"k":"D","type":"TRC","t":31544,"n":57,"c":"BT","m":"seen 'OBDII' 00:1D:A5:68:98:8B rssi -61 cod 0x1f00"}
```

| Field | Notes |
| :--- | :--- |
| `t` | `millis()` when the step happened (this boot) |
| `n` | Entry number this boot, from 1; the app drops `(boot, n)` it already has |
| `c` | Category: `SYS` (chip, reset, config, I²C scan, sensors, 30 s pulse), `BT` (each search result, connect attempt, PIN, SPP event, auth result), `OBD` (phase changes, back-off), `ELM` (every AT/OBD command with its raw reply and ms during init, discovery and the engine doctor; in the fast loop the first 5 failures, then every 50th, plus a 30 s summary), `APP` (every command received except `heartbeat`, bad JSON, heartbeats starting and stopping) |
| `m` | Free text, up to 91 chars. CR is shown as `\|`, other control characters as `.` |
| `again` | `true` on replays |

The newest 96 entries are kept in RAM (not across restarts). Entries are sent as they happen,
at most 16 per loop pass and only while the serial output buffer has room; entries the buffer
could not take before they were overwritten are counted in `DIAG.trc_lost`.

#### 2.5.3 `DIAG` chain fields (firmware `copilot-1.2`+)

| Field | Meaning |
| :--- | :--- |
| `up_s` | Seconds since boot |
| `obd_phase` | `start`, `bt_start`, `scan`, `connect`, `backoff`, `init`, `discovery`, `doctor`, `run`, `lost` |
| `bt` | Bluetooth link to the scanner up |
| `app_alive`, `hb_age_s` | Heartbeat fresh (< 10 s); seconds since the last one (`-1` = never) |
| `cmds_rx`, `cmds_bad` | Commands received, and lines that weren't valid JSON |
| `tx_lines` | Lines sent since boot |
| `bt_scan`, `bt_scan_age_s` | Devices the last Bluetooth search saw (`-1` = no search yet), and how long ago |
| `elm_seen` | The scanner it matched: `name MAC rssi`, or `null` |
| `elm_try`, `elm_pin` | Failed connect tries in a row; the PIN in use (`1234` or `0000`) |
| `elm_reply`, `elm_err` | Last raw reply from the scanner (24 chars); last failure code |
| `obd_req`, `obd_fail`, `obd_hz` | Fast-loop requests and failures since boot; replies per second |
| `trc_n`, `trc_lost` | `TRC` entries this boot, and how many were lost (buffer full) |

#### 2.5.4 Finding the scanner (firmware `copilot-1.2`+)

1. With `elm_mac` set: connect to that address.
2. Otherwise connect by `elm_name` (default `OBDII`); this runs a Bluetooth search, and every device
   it saw is traced (`BT`: name, MAC, RSSI, class of device).
3. If no device has that exact name (case-insensitive) but one looks like a scanner (its name holds
   OBD, ELM, VLINK, V-LINK, VGATE, ICAR, KONNWEI or CAR SCANNER), its address is kept in RAM and
   used for the next tries; every 10th try searches by name again. `elm_name_mismatch` is logged
   once with the real name.
4. If nothing matches by name, the strongest device that gave no name in the search (old
   Bluetooth 2.0 scanners often don't) is tried by address. If it refuses the connection or doesn't
   answer the AT commands, it is set aside (up to 4 such) and the next search tries another.
5. PIN `1234` first; on an authentication refusal it alternates with `0000`. Two refusals →
   `elm_auth_failed`.

### 2.6 `S` — summaries

| `type` | When | Fields |
| :--- | :--- | :--- |
| `DTC` | Each connect, `read_dtc` | `stored` (array of codes, e.g. `"P0302"`), `pending` (array), `ok` (bool: both reads succeeded) |
| `FREEZE_FRAME` | When codes exist, and before any clear | `dtc` (code that froze it) + any of `lod ect stft ltft map rpm spd thr` |
| `MISFIRE` | Each connect, only if Mode 06 misfire is supported | `cyl`: `[{n, ewma, cur}]` — per cylinder, `ewma` = average of last 10 drives, `cur` = current/last drive |
| `TRIM` | Every 5 min once ≥ 10 samples | `idle`, `idle_n`, `cruise`, `cruise_n` (STFT + LTFT %, warm engine) |
| `DYNO` | After a full-throttle run in 2nd/3rd | `gear`, `cf` (air correction), `kw_by_500rpm_from_2500` (8 values: 2,500–6,000 rpm bins, 0 = no data) |

### 2.7 `C` — CAN sniffer (optional)

Only with `can_sniff` = 1 and an SN65HVD230 fitted. Up to 12 IDs per line.

```json
{"k":"C","t":30000,"ids":[[344,50,"0000120A00000000"],[380,100,"..."]]}
```

Each entry: `[id, frames per second, last data as hex]`.

---

## 3. Speed: raw vs corrected

| Uses **raw** OBD speed | Uses **corrected** speed (raw × `speed_cal`) |
| :--- | :--- |
| Gear detection and gear calibration (RPM ÷ speed depends only on gear ratios, never on tyre size) | Trip km, L, ₹, km/L |
| Clutch slip speed (gearbox side) | `vdot`, road grade and mount calibration |
| `spd` in `O` lines | Clutch / ghat / dyno force and power maths |
| | Road-feature and rollback detectors, DS18B20 outside-probe gating, `spd` in `T` lines |

Set `speed_cal` from GPS on a steady, straight cruise: `speed_cal = GPS speed ÷ OBD speed`.

---

## 4. Commands (app → ESP32)

One JSON object per line. Unknown commands are ignored. `set`, `status`, `cal_mount_stop` and `cal_gear_stop` reply with `CONFIG` followed immediately by `LIFETIME`; `status` additionally replays the cached one-time lines (see below); `ds_list` and `ds_role` reply with a `DS18B20` line.

| Command | Fields | Effect |
| :--- | :--- | :--- |
| `heartbeat` | — | Marks the app alive. Send every ~3 s. While fresh (< 10 s), P1 alarms are **not** buzzed locally; the app plays them. |
| `status` | — | Replays the cached one-time lines in this order, each only if set: cached `BOOT`, `CONFIG`, `LIFETIME`, cached `DISCOVERY`, cached `DTC`, then `DS18B20`, then the kept `LOG` entries, then (`copilot-1.2`+) the kept `TRC` entries. Replayed `BOOT`/`DISCOVERY`/`DTC` lines carry `"again":true` (inserted right after the opening brace); they refresh state only and must not be treated as new occurrences. |
| `logs` | — | Replays the kept `LOG` entries (up to 24, oldest first, `"again":true`) |
| `trace` | — | Replays the kept `TRC` entries (up to 96, oldest first, `"again":true`) (`copilot-1.2`+). `status` also replays them, after the `LOG` entries |
| `read_dtc` | — | Re-reads codes, freeze frame and misfires (`S` lines) |
| `clear_dtc` | `"confirm":true` | Saves the freeze frame, clears codes, then re-reads. Ignored without `confirm`. |
| `cal_mount_start` / `cal_mount_stop` | — | Mount-angle calibration over an out-and-back drive (needs ≥ 0.5 km) |
| `cal_gear_start` / `cal_gear_stop` | — | Gear-band calibration (≥ 10 samples per gear; others keep defaults) |
| `ds_list` | — | Replies with the `DS18B20` line |
| `ds_role` | `role` (`vent`/`outside`/`cabin`), `idx` | Assigns a probe to a role, saved by ROM address |
| `elm_mac` | `mac` (`"AA:BB:CC:DD:EE:FF"`) | Connect to this ELM327 by address (empty = by `elm_name`). Replies with `CONFIG` |
| `elm_name` | `name` | The Bluetooth name to search for (empty = `OBDII`); saved. Replies with `CONFIG` (`copilot-1.2`+) |
| `reset_trip` | — | Zeroes trip km, fuel, cost and clutch heat |
| `oled_page` | `page` (0 gauges, 1 trip, 2 diagnostics) | Switches the OLED page and dismisses any alert |
| `reboot` | — | Restarts the ESP32 (e.g. after `can_sniff`). The current trip and counters survive the restart. |
| `set` | `key`, `val` (number) | Changes a saved setting (table below) |

**`set` keys** (all saved to flash):

| Key | Default | Meaning |
| :--- | :---: | :--- |
| `mass` | 1050 | kg, car + people |
| `ve` | 0.80 | Volumetric efficiency (speed-density fuel) |
| `fuel_cal` | 1.00 | Fuel correction from fill-ups: actual litres ÷ estimated litres |
| `price` | 105 | ₹ per litre |
| `speed_cal` | 1.00 | GPS ÷ OBD speed (clamped 0.8–1.2) |
| `wheel_r` | 0.29 | Wheel radius, m |
| `latency_ms` | 200 | IMU delay to align with OBD |
| `redline` | 5700 | rpm for `REDLINE_BEEP` |
| `axis_fwd`, `axis_left`, `axis_up` | 0, 2, 4 | MPU-6050 mounting (codes in 2.1) |
| `handbrake` | 0 | 1 once the Circuit 2 reader is fitted and its polarity checked |
| `can_sniff` | 0 | 1 to enable the CAN sniffer (after reboot) |
| `buzzer` | 1 | 0 to silence the local buzzer |
| `ill_dim` | 0 | 1 once the Circuit 2 ILL-wire reader is fitted on D25 (dims OLED when headlights are on) |
| `imu_out` | 1 | 0 stops `I` lines; detectors still run |
| `road_thr` | 0.18 | g, road-feature spike threshold at standstill |
| `road_thr_kmh` | 0.004 | g added per km/h |
| `scrape_thr` | 0.5 | High-frequency energy that marks a scrape |
| `rb_drop` | 0.06 | g, rollback force drop |
| `rb_hold_ms` | 150 | ms the drop must last |
| `ac_delta` | 4 | °C vent below cabin = AC cooling |
| `ac_vent_max` | 14 | °C, weak AC above this vent temperature … |
| `ac_cabin_min` | 27 | °C … while the cabin is above this |
| `brake_k1` | 0.00019 | Brake heat model input gain |
| `brake_k2` | 0.004 | Brake heat model cooling rate |

---

## 5. Local buzzer (GPIO 26)

5 V active buzzer through an NPN low-side switch. A 60 ms chirp at boot confirms the wiring. Only P1 events sound it, and only while no `heartbeat` has arrived in the last 10 s:

| Event | Pattern |
| :--- | :--- |
| `HILL_ROLLBACK` | Rapid pips (100 ms on/off × 8) |
| `COOLANT_OVERHEAT`, `FAN_NOT_RUNNING`, `OVERHEAT_HIGHWAY` | Long tones (800 ms on, 400 ms off × 3) |
| `HANDBRAKE_DRIVING` | Double beeps × 3 |
| `BRAKE_HOT_80` | Triple beeps × 2 |

A pattern can stretch by up to ~0.1 s while the OLED redraws; the alarm still sounds.
