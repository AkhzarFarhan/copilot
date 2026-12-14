# Exhaustive diagnostics: one log, one look

**Goal:** a single report from the head unit (Diagnostics → Console → Copy / Share / Save / Send to phone) shows where the chain breaks and why. The chain runs head unit → USB → ESP32 → Bluetooth → OBD scanner → car ECU. No second round of "flash this, try that, send me the log again" should be needed.

**What we had (copilot-1.1 / app 2.0.11):** a console of about 25 hand-picked problem codes. It caught the CH9102 driver bug, but it couldn't say why the OBD scanner stays at "connecting". The firmware only logs the outcome of a connect attempt, not what the ESP32 saw over Bluetooth. The app also had no record of the raw lines, the USB descriptors, the commands it sent, its own lifecycle, or a per-stage summary.

## 1. The report (what the user copies)

```
== Co-Pilot diagnostic report ==        header: time, app, Android, device, ESP32 firmware/boot/reset
== Findings ==                          the chain, one line per stage, ✓ / ✗ / ?, with the evidence.
   ✓ USB device      1A86:55D4 USB Single Serial (CDC-ACM, 2 interfaces)
   ✓ USB permission  granted
   ✓ USB port        open 3 min, CdcAcmSerialDriver, 921600 8N1
   ✓ Bytes in        412 KB, last 0 s ago
   ✓ Readable lines  9 812 JSON, 0 junk, 0 parse errors
   ✓ ESP32 running   copilot-1.2, boot 34, reset POWERON, up 3 min, heap 61 KB
   ✓ App ↔ ESP32     heartbeats sent 180, ESP32 sees app: yes
   ✗ OBD scanner     not seen in last Bluetooth scan (4 devices seen, none named OBDII)   ← stops here
   ? ELM327 replies  –
   ? ECU replies     –
   ? Engine data     –
   → What to check: …
== Problems (console) ==                as before (code, message, detail, hint)
== System ==                            Android/device/USB host/battery/thermal/memory, app settings
== Last ESP32 state lines ==            raw BOOT, CONFIG, DIAG, DISCOVERY, elm status, DTC
== Trace (newest 800 of N) ==           every step from both sides, time-ordered
```

* Copy and Share send the report with the newest 800 trace lines (stays under Android's clipboard/intent limits).
* **Save full log** writes the report plus the whole trace (two files of up to 2 MB) through the system file picker.
* **Send to phone** uses the existing Car Link `diag` record (chunked), with the same text as Share.

## 2. ESP32 firmware `copilot-1.2`

### 2.1 Trace lines
New line type `{"k":"D","type":"TRC","t":ms,"n":seq,"c":"BT","m":"text"}`.
* They are kept in a 96-entry RAM ring (about 10 KB), lost on reset, and replayed by a new `trace` command (with `"again":true`). `status` also replays them.
* Callbacks from the Bluetooth stack only write into the ring under a spinlock. `loop()` emits them, at most 16 per pass.

| `c` | What is traced |
| :-- | :-- |
| `SYS` | Boot: firmware, chip model/revision, CPU MHz, flash size, IDF version, BT MAC, reset reason, boot count; config (ELM name, MAC, PIN, flags); I2C devices found, OLED / MPU / INA / DS18B20 / CAN init results; a pulse every 30 s (uptime, heap free / min / largest, stack high-water marks, lines out / dropped, commands in / bad, OBD phase, app alive). |
| `BT` | Every SPP event from `register_callback` (init, discovery-complete with channels, open, close, cl_init, start, srv_open, cong) with status codes; GAP authentication result (`onAuthComplete`); each Bluetooth scan: every device seen (name, MAC, RSSI, class of device) and which one matched; the SDP channel list of the chosen device; each connect attempt (by name / by MAC / by scanned MAC, channel) with its duration and result. |
| `ELM` | Every AT / OBD command during init, discovery and the engine doctor: command, raw reply (up to 60 chars, control chars escaped), ms, ok / timeout / error word. In the fast loop: the first 5 failures of a session with the raw reply, then every 50th, plus a 30 s summary (requests, fails, Hz, last good reply). |
| `APP` | Heartbeat seen / lost / back; every command received (name, not payload) and every bad command line (first 40 chars). |
| `OBD` | Phase changes: `bt_start` → `scan` → `connect` → `init` → `discovery` → `run` → `lost` / `backoff`. |

### 2.2 Connecting to the scanner (behaviour change, small)
With no `elm_mac` set:
1. Connect by name as before (`SerialBT.connect(elm_name)`). That call already runs a Bluetooth search; afterwards every device it saw (`getScanResults()`) is traced. `SerialBT.discover()` isn't used: in Arduino-ESP32 2.0.17 it returns nothing once a remote name is set.
2. If no device has the exact name (case-insensitive) but one contains `OBD`, `ELM`, `VLINK`, `V-LINK`, `VGATE`, `ICAR`, `KONNWEI` or `CAR SCANNER`, its address is kept in RAM and the next tries connect to it by address.
3. Every 10th try searches by name again, so behaviour is never worse than before.

A device matched by a guessed name is traced and logged once as `elm_name_mismatch`, with the name it really has, so the user can set `elm_name` (new `{"cmd":"elm_name","name":"…"}`).
* **PIN:** `1234` is tried first (as now). If authentication fails, the firmware retries once with `0000` and traces the result. `elm_auth_failed` is logged if both fail.

### 2.3 DIAG gains
* `obd_phase`, `up_s`, `app_alive`, `hb_age_s`.
* `cmds_rx` and `cmds_bad`.
* `bt_scan`: devices seen in the last scan, and when.
* `elm_seen`: the name, MAC and RSSI of the match, or `null`.
* `elm_try`, `elm_err` (last failure code), `elm_reply` (last raw reply, 24 chars).
* `obd_req`, `obd_fail`, `obd_hz`, `tx_lines`.

### 2.4 Other
* New LOG codes: `elm_auth_failed`, `elm_name_mismatch`, `elm_scan_empty` (the scan saw no Bluetooth devices at all).
* OLED page 2 shows the OBD phase.
* `PROTOCOL.md` documents `TRC`, `trace` and the new DIAG fields.

## 3. Head-unit app

### 3.1 Trace (new `core/Trace.kt`)
* A process-wide, thread-safe ring of 5000 entries `{wall, elapsedMs, cat, text}`.
* It is also appended to `files/copilot/trace.log` by a background writer that flushes every 2 s. The file rotates at 2 MB to `trace.1.log`.
* `Trace.init(dir)` runs from `App.onCreate`, so the trace starts before the engine and the service.

| Category | What is traced |
| :-- | :-- |
| `USB` | Every poll result (changes only), full device dump on attach and before each open: VID:PID, manufacturer, product, class, and for each interface the class/subclass/protocol and endpoints (type, direction, max packet). Also: permission state, probe result, each driver tried, open / setParameters steps with ms, the first 20 bytes of junk as hex, detach intents, close reason. |
| `RX` | The first 30 lines after each open (raw, 200 chars, escaped). After that, every non-telemetry line: `D` lines (BOOT, CONFIG, DIAG every 60 s, DISCOVERY, elm status, LOG), `E` events, `S` summaries. ESP32 `TRC` lines become `ESP.<c>` entries. Parse errors go in with a sample (first 10 per open, then counted). |
| `TX` | Every command sent (not heartbeats) and its result (sent / not connected / demo). |
| `HB` | Heartbeats starting and stopping, and why (sound not ready / demo / link closed). |
| `PULSE` | Every 30 s: link state, open time, bytes/s, lines/s by kind, junk, parse errors, last line age, OBD state, telemetry age, player / TTS ready, GPS fix age, recording, app heap, battery level / charging / temperature, thermal status. |
| `LIFE` | App, service and activity lifecycle (create, start command + action, task removed, destroy, resume / pause, trim memory level), screen on / off, boot / attach intents, demo start / stop. |
| `CARLINK` | Server start / stop, IP, port, NSD registration; each connection (peer address), hello / pair result, every request type with its reply or error code, close reason. |
| `CFG` | Settings snapshot at start and on each change (key = value; secrets and tokens left out). |

### 3.2 Findings (new `core/LinkChain.kt`)
* A pure function from a `ChainInput` (counters and latest state from Engine) to a list of stages: `name`, `state` (OK / FAIL / UNKNOWN / WARN), `evidence`, `hint`.
* The first FAIL stage is marked "stops here" and gets a hint.
* Unit-tested for each failure point: no device; no driver; permission refused; open failed; no bytes; junk only; no BOOT; firmware too old (stages below become `?` with "flash 1.2"); app not seen; scanner not seen in scan; auth failed; BT connect failed; ELM silent; ECU silent; engine data.

### 3.3 USB
* DTR and RTS are left as they are (UsbLink's design rule: touching them can reset the ESP32 through its auto-reset circuit). The trace says so.
* Counters: bytes in, lines, junk, parse errors since open; last junk sample as hex.

### 3.4 Report, buttons
* `Engine.fullReport(traceLines)` builds the sections in §1.
* Console card buttons become Copy, Share, Save full log, Send to phone, Ask ESP32 (sends `status`, which on 1.2 replays BOOT, CONFIG, LOG and TRC) and Clear (clears console and trace).
* A live Findings card on the Diagnostics screen shows the chain, refreshed every 2 s.
* `LinkDoctor`'s "ESP32 silent" threshold goes from 5 s to 12 s: with no scanner connected the ESP32 sends only DIAG every 5 s, so the old 5 s threshold reported a working ESP32 as silent.
* Car Link `diag` reports carry the same text as Share. No protocol change.

## 4. Tests
* `TraceTest`: ring cap, file rotation, escaping, hex, rendering.
* `LinkChainTest`: each failure point above.
* `Parser`: a `TRC` line reaches the sink.
* The existing tests stay green (132 in all now).
* The firmware is compile-checked with the ESP32 toolchain (`-Wall -Wextra`, no warnings).

## 5. How the user runs it
1. Install the APK and flash `copilot-1.2` (PlatformIO, `copilot/`).
2. Turn the ignition ON, wait 2 minutes, then Diagnostics → Console → **Share** (or **Save full log**).
3. Paste it. The Findings block names the failing stage.
