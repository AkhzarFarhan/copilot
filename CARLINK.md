# Car Link: Head Unit ↔ Ubiverse Phone Protocol (version 1)

The contract between this head-unit app (`com.copilot.amaze`) and the **Ubiverse** phone app
(Car Hub). The head unit is the server; the phone is the client. Both repositories test against
the same golden files in [`carlink-fixtures/`](carlink-fixtures/), so a change on one side that
breaks the other fails a test.

> Replaces, for Ubiverse, the browser page of `web/PhoneServer.kt` ("Phone access"). That page
> still works for any browser; it may be retired later.

---

## 1. Connection

| Property | Value |
| :--- | :--- |
| Network | The head unit's Wi-Fi hotspot; the phone joins it. No internet needed |
| Discovery | The phone tries, in order: the Wi-Fi **gateway** address (the head unit is the hotspot), NSD/mDNS `_ubicar._tcp`, the last address that worked |
| NSD TXT | `v` (protocol version), `hu` (head-unit id), `fp` (first 16 hex chars of the certificate SHA-256) |
| Port | **47210** (if it is taken, any free port; NSD carries the real one) |
| Transport | TLS 1.2 or 1.3 over TCP. The head unit's certificate is self-signed (EC P-256), made once and kept in the app's private files |
| Trust | The phone **pins the certificate's SHA-256** at pairing. No CA. A changed certificate means "pair again" |
| Framing | UTF-8 JSON, **one object per line** (`\n`). At most **64 KB** per line; a longer line gets `{"t":"err","code":"too_long"}` and the connection closes |
| Keep-alive | The phone sends `ping` every 15 s. The head unit drops a connection that sends nothing for **45 s** |
| Connections | At most 4 at once |
| When | Only while the head-unit app's service runs (key-on), and only while a phone is paired or pairing is open |

**Rules for both sides:** every request carries an `id` (number or string) and its reply echoes it.
Unknown fields are ignored. An unknown `t` gets `{"t":"err","code":"unknown"}`. So either side can
be newer.

---

## 2. Pairing

1. On the head unit: **Settings → Ubiverse phone → Pair a phone**. A 6-digit code shows for 2 minutes.
2. In Ubiverse: Car Hub → connect. The phone sends `hello` (no token), then `pair` with the code.
   Spaces in the code are ignored.
3. The head unit asks the driver **Allow / Deny** with the phone's name. No answer in 60 s is Deny.
4. On Allow the head unit replies `paired` with a **token** (256 random bits, base64url). The phone
   keeps the token encrypted and the certificate SHA-256 it saw; later `hello`s carry the token.
5. Three wrong codes lock pairing for 60 s. A successful pairing closes the window.

The head unit keeps only a SHA-256 of each token (`phones.json`). **Forget** on the head unit
removes a phone; its next request gets `unauthorized`.

*Threat model:* the hotspot is WPA2 and in the car. The code and the Allow/Deny prompt stop another
phone on the hotspot from pairing silently; TLS keeps the data private on the air; pinning stops a
later impostor. The code is not a defence against an active attacker during the 2-minute window.

---

## 3. Messages

`P→H` = phone to head unit, `H→P` = head unit to phone.

| Dir | `t` | Fields | Reply / notes |
| :-: | :--- | :--- | :--- |
| P→H | `hello` | `v` (1), `app`, `ver`, `phone`, `token`?, `wall`?, `tz`? | `welcome`. `v` < 1 gets `err version` and the connection closes. `wall` (the phone's clock, ms) and `tz` (its time zone, such as `Asia/Kolkata`): since 27 Dec 2026, see 3.2 |
| H→P | `welcome` | `v`, `hu` (stable id), `name`, `ver`, `wall` (the head unit's best time, ms; see 3.2), `seqHead`, `paired`, `caps[]` | `paired:false` = no or unknown token: pair, or nothing else is allowed. `caps` lists optional features (now `"diag"`); missing on older head units = none |
| P→H | `pair` | `code`, `phoneName` | `paired` or `err` (`bad_code`, `locked` + `retryInS`, `pairing_closed`, `denied`, `hello_first`) |
| H→P | `paired` | `token`, `phone` (id), `seqHead` | The phone is signed in on this connection from now on |
| P→H | `pull` | `after`, `max` (1–200) | `batch` |
| H→P | `batch` | `items[]`, `last`, `more` | Items have `seq` > `after`, in order. `last` = the last item's `seq` (or `seqHead` when empty): pull again after it. `more` = there are more now. A batch may hold fewer than `max` items: it stops at about 48 KB so the line stays under 64 KB |
| P→H | `ack` | `upTo` | `ok`. The phone has stored everything up to `upTo`. `upTo` above `seqHead` gets `err bad_ack` + `seqHead` |
| P→H | `status` | — | `status`: `wall`, `usb`, `esp`, `obd`, `battery`, `lifetime`, `severe`, `service[]`, `dtc`, `problems[]`. Always the real car, never the demo. `usb` = head unit ↔ ESP32 link: `no_device`, `permission_needed`, `permission_pending`, `open`, `error`. `problems` = the console's warnings and errors of the last 30 minutes, newest first, at most 5: `{lvl, src, code, msg, detail, wall, count}` (see 3.1) |
| P→H | `live` | `on`, `hz` (1–5) | `ok`, then `snap` pushes at `hz` while on |
| H→P | `snap` | `gear`, `spd`, `rpm`, `ect`, `kml`, `lph`, `grade`, `batt`, `cut`, `brake`, `focus`, `tripKm`, `tripL`, `esp`, `obd`, `demo`; since 22 Dec 2026 also `thr`, `avgKml`, `tripRs`, `tripS`, `idleS`, `clutchKj`, `maxEct`, `cutKm`, `ventC`, `cabinC`, `ambC`, `ambIsIat`, `tripStartWall`, `seqHead`, `trip` | No `id`. `demo:true` while the demo drive plays. `trip` = the whole summary of the trip so far, the same object as the journal's `trip` data (section 4), or `null` before the first one. It stays there when the engine is off and `spd`, `rpm`… are `null` |
| P→H | `diag` | `rid` (default `"live"`), `off` (default 0) | `diag`: `rid`, `off`, `total`, `text`, `next`. One piece (at most 12 000 chars) of a console report. Ask again with `off = next` until `next` is `null`. `rid:"live"` makes a fresh report now: the reply's `rid` is `live:<wall>`, use it for the later pieces. Unknown or deleted report: `err not_found` |
| P→H | `ping` | — | `pong` |
| P→H | `file` | `name` | Phase 5 (drive logs, report). Now `err unsupported` |
| P→H | `cmd` | `op`, `rid`, `data` | Phase 5 (`fill`, `service_done` from the phone). Now `err unsupported` |
| H→P | `err` | `code`, maybe more | Codes: `bad` (not JSON), `unknown`, `hello_first`, `unauthorized`, `version`, `too_long`, plus the ones above |

Any field may be `null` when the head unit doesn't know it (no OBD, no lifetime counters yet).

### 3.1 Console reports (`diag`)

The head unit keeps a console of link problems: the USB link to the ESP32 (no device, refused permission,
port won't open, I/O error, unplugged), an ESP32 that is silent, unreadable or restarting, no engine data,
and the ESP32's own `LOG` lines about the OBD scanner and the car's ECU (see `PROTOCOL.md` 2.5.1). Each
entry has `lvl` (`E` error, `W` warning, `I` info), `src` (`USB`, `ESP32`, `OBD`, `APP`), a stable
`code`, a plain-words `msg`, maybe a `detail` and a `hint` (what to check).

On the head unit, Diagnostics → Console has **Copy**, **Share** and **Send to phone**. Send to phone saves
the report as text and journals a small `diag` record (section 4); the phone fetches the text with the
`diag` request. The phone can also ask for `rid:"live"` at any time. The text is meant for people: show
it as is (monospace), let the user copy or share it; don't parse it.

Report text: header lines (app, Android, device, ESP32 firmware / boot / reset, link states now), then
`Entries: N (E errors, W warnings)`, then per day `== yyyy-MM-dd ==` and one block per entry:

```
13:40:02  W  OBD   elm_not_found  OBD scanner not found over Bluetooth.
                  name OBDII; try 3, 14s · ESP32 boot 12, 14s after start
                  → Is the scanner plugged in and the ignition ON? …
```

### 3.2 Whose clock

A head unit's own clock can be hours or years off (battery unplugged, wrong time zone). So the head-unit
app takes the time of day from GPS, else from a paired phone's `hello`, else from the head unit, and every
`wall` it sends is that time. The phone's time counts only after its token was accepted. If the phone and
the head unit agree with each other but not with GPS, the phone's time wins (some GPS chips report a wrong
date). `tz` is only used to show times on the head unit's screen.

---

## 4. The journal (what `pull` returns)

Every record the phone should keep goes into an append-only journal with a `seq` number that only grows
(it survives restarts and never repeats). The phone pulls after the last `seq` it stored, stores the
batch, then `ack`s. The head unit forgets records once **every** paired phone has acked them. It also caps
the journal at 2000 records: alerts go first, then the oldest.

Item: `{"seq":7,"kind":"trip","rid":"trip:1765600000000","wall":1765601520400,"data":{…}}`

* **`rid` is the record's identity.** The phone **upserts by `rid`**: a later item with the same `rid`
  replaces the earlier one (a fault code moving from `stored` to `cleared`, the day's lifetime counters).
  Receiving the same item twice is normal and harmless.
* `wall` is the head unit's clock when the record happened (ms since 1970).

| `kind` | `rid` | `data` |
| :--- | :--- | :--- |
| `trip` | `trip:<tid>`, or `trip:<startWall>` for drives from before `tid` | `startWall`, `endWall`, `durationS`, `km`, `litres`, `rupees`, `idleS`, `cutPct`, `clutchKj`, `maxCoolant`, `p1`, `p2`, `p3` (alert counts by priority), `totalKmEnd` (ESP32 lifetime km at the end; `null` for trips saved before this version), `idleLitres`, `lugging`, `harshAccel`, `harshBrake`, `smooth` (0–100), `peakBrakeG`, `peakCornerG`, `score` (0–100), `grade` (`A`–`E`), `tid`? (the drive's random name), `clock`? (where `startWall` comes from: `gps`, `phone`, `unit` = the head unit's own clock, `unset` = that clock was reset), `demo`? See "Trip summary" below |
| `fill` | `fill:<wall>` | `litres`, `price` (₹/L), `kmSinceFill`, `full`, `realKml`, `newCal`, `totalKm` |
| `service` | `svc:<key>:<wall>` | `key` (`oil`, `air`, `brake`, `coolant`, `battery`), `title`, `km` |
| `dtc` | `dtc:<code>:<firstSeen>` | `code`, `text`, `state` (`pending` / `stored` / `cleared`), `firstSeen` |
| `alert` | `alert:<wall>:<id>` | `id`, `prio` (1 or 2 only), `msg`. At most one per `id` every 10 minutes |
| `diag` | `diag:<wall>` | `title`, `lines` (entries), `errors`, `warnings`, `chars` (report length). A console report sent from the head unit; fetch the text with `diag` (`rid` = this `rid`). The head unit keeps the last 10 |
| `lifetime` | `life:<yyyyMMdd>` | `total_km`, `eng_h`, `idle_h`, `cold_starts`, `short_trips` (the ESP32's LIFETIME counters; the latest of the day wins) |

**Trip summary.** A `trip` record holds everything the head unit's Trip Summary shows. While driving it is
journaled again every 15 s, at each stop, and when the engine data ends, always under the same `rid`, so the
phone's copy grows with the trip and is complete when the hotspot goes off. `litres` and `rupees` are the
fuel burnt and its cost at the price set on the head unit. Average (`km / litres`, from 0.05 L), ₹ per km and
clutch heat per km are left to the phone. `lugging`, `harshAccel`, `harshBrake`, `idleLitres`, `score` and
`grade` are `null` for trips saved before they were counted; `smooth` and the peak g values are `null` without
the motion sensor. When a head-unit update adds trip fields, it journals the saved trips once more.

**A drive's date can be corrected.** When a better clock turns up during a drive (or before the next one),
the head unit works out `startWall` and `endWall` again and journals the drive once more under the same
`rid`. `durationS` never depends on the time of day. So the phone must take the newest `startWall` and
`endWall`, even when they are earlier than what it has.

**`total_km` is the ESP32's counter, not the dashboard odometer.** The phone keeps its own offset
(dashboard − `total_km`) to turn it into odometer readings.

**Backfill.** When a phone pairs, the head unit adds what it had already saved: the trips in `trips.csv`
(the last 500), every fill-up in `fills.csv`, the last service of each kind, the fault codes present now,
and today's lifetime counters. Records that were already waiting are not added twice.

**Demo.** Demo drives never reach the journal. Debug builds have a "Journal demo trips" switch for testing;
those trips carry `"demo":true`.

Nothing is journaled while no phone is paired. Forgetting the last phone empties the journal.

---

## 5. Files on the head unit

All in the app's private storage, `files/copilot/carlink/`:

| File | What |
| :--- | :--- |
| `tls.key`, `tls.crt` | The TLS key (PKCS#8) and self-signed certificate (DER) |
| `phones.json` | Paired phones: id, name, token SHA-256, paired at, last sync, acked up to |
| `journal.ndjson`, `journal_meta.json` | The journal and its next `seq` / trimmed-up-to |
| `dtc.json` | Fault codes seen, with when each was first seen |
| `diag/<wall>.txt` | Console reports sent to the phone (the last 10) |

The console itself is `files/copilot/console.jsonl` (the last 400 entries).

`trips.csv` and `fills.csv` gained a last column, `total_km`; rows written before it still parse. `trips.csv`
now ends with `trip_id` and `clock` (the record's `tid` and `clock`), empty in older rows.

---

## 6. Fixtures

[`carlink-fixtures/`](carlink-fixtures/) holds the golden files. Each `NN-*.ndjson` is one conversation:

* line 1 `{"setup":{…}}`: the head unit's state: `hu`, `name`, `ver`, `wall`, `phones` (name + token),
  `journal` (entries, numbered 1, 2, … in order), `backfill` (what pairing adds), `pairing`
  (`code`, `allow`, `newToken`, or null when closed), `status`, `snap`, `diag` (report text by `rid`;
  `"live"` is what a live request returns, under `live:<wall>`);
* `{"p":{…}}` a line the phone sends; `{"raw":"…"}` a non-JSON line it sends;
* `{"h":{…}}` the line the head unit must send next (in order; nothing else may be sent);
* `{"tick":ms}` the head unit's monotonic clock moves to `ms` (pairing lock, live pushes);
* `{"journal":{…}}` a new record is journaled on the head unit;
* `{"expect":{…}}` checks: `journalSize`, `phones`, `closed`.

After a paired `hello` with a `wall`, the head unit in the fixture shows that time.

`records.ndjson` gives the exact `kind` / `rid` / `wall` / `data` the head unit produces for known inputs
(see `CarLinkFixturesTest`).

Desk test without the phone:

```bash
openssl s_client -connect <head-unit-ip>:47210 -quiet
{"t":"hello","id":1,"v":1,"app":"desk","ver":"0","phone":"Laptop"}
```
