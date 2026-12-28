# Amaze Co-Pilot — Android app

The head-unit app for the ESP32 co-pilot: dashboard, floating pill over Android
Auto, spoken alerts, drive logs, trip history, fill-up ledger, service ledger and
speed-breaker memory. It follows [`../ANDROID_APP_PLAN.md`](../ANDROID_APP_PLAN.md),
[`../ANDROID_UI_SPEC.md`](../ANDROID_UI_SPEC.md) and the serial format in
[`../PROTOCOL.md`](../PROTOCOL.md).

## Try it without the car

Open the app and tap **Play demo drive** on the Drive screen (or Settings → App,
or Diag). A 5½-minute recorded-style drive plays through the same code the car
uses: cruising, fuel cut, a climb with a lugging warning, a long descent with hot
brakes, a remembered speed breaker, a lost OBDII connection, an idle stop and a
coolant alarm. A blue **DEMO ✕** chip shows at the top right; tap it to stop.
Nothing is sent to the ESP32 and nothing is saved during the demo. The demo is
refused while the ESP32 is plugged in.

The layout scales to the screen: it is designed for a 1024×600 head unit and
shrinks proportionally on a phone in landscape.

## Build

* Android Studio (JDK 17, Android SDK 34). Open this `android/` folder.
* Or from a terminal in `android/`:

  ```bash
  ./gradlew testDebugUnitTest assembleDebug
  ```

  The APK is `app/build/outputs/apk/debug/app-debug.apk`.
* GitHub Actions builds a release APK for every push to `main` that touches
  `android/` and publishes it under **Releases**.

Install with Android Studio, `adb install -r app-debug.apk`, or copy the APK to a
USB stick and open it with the head unit's file manager. An APK signed with a
different key (for example a local debug build over a GitHub build) can't install
over the old one: uninstall the old app first.

## First start

The **Set up Co-Pilot** checklist asks for: display over other apps (the pill),
location (GPS logs, speed calibration, road memory; "Allow all the time" is
optional), notifications, and no battery optimisation. Nothing is mandatory:
**Finish later** opens the app anyway; the checklist is in Settings → App.

When the ESP32 is plugged in, Android asks whether to open Co-Pilot for it: tick
**Use by default** so it never asks again. The app then starts by itself at every
key-on.

## Dashboard and font

* **Telemetry** (default) fills the Drive screen with bar meters: revs, gear and
  speed on top (gear and speed in the middle), then throttle, load, manifold,
  intake air and fuel trim on the left, economy and motion in the middle, and
  everything about heat together on the right (coolant, brakes, clutch, AC vent,
  outside, cabin). The pale band on a bar is its range over the last minute.
* **Tap a meter** to see its last 60 seconds as a chart.
* **Other styles:** Cockpit, Sport, Cluster, Calm, Eco, Classic. Swipe left or
  right while the car stands, or choose in Settings → Display. The "In swipe"
  switches there pick the favourites a swipe goes through.
* **Bottom bar:** one status in words ("All connected", "OBD lost"; tap for
  Diagnostics), the trip so far, Summary and the OLED page.
* **Colours:** a day look and two night looks (slate blue, amber). Auto switches at
  sunset, or with the headlights once the ESP32 reports them. "Dim the screen at
  night" works only where the head unit lets an app change its own brightness.
* **Fonts** (bundled, SIL Open Font License, `app/src/main/assets/fonts/`, cut down
  to the characters used): Plus Jakarta Sans for everything, B612 as an option for
  the numbers, JetBrains Mono in Diagnostics. Writing a new character in the app
  that is not in the files makes `FontTest` fail.

## The floating pill

It floats over Android Auto and shows gear, shift arrow, coolant, km/L and slope;
with a remembered breaker or pothole ahead it shows the distance to it instead of
the last two. A tap opens four buttons for 4 seconds:

* **Summary** and **Open app** open Co-Pilot.
* **+ Breaker** saves a speed breaker where the car was when the strip opened, or
  at the bump the car has just felt. You are warned of it from the next time on.
  It stays until you remove it in Tools → Road memory → Forget nearest.
* **Mute 5 min** silences warnings and tips. Critical alerts always sound.

Hold it to make it smaller, drag it to move it.

## The voice

The warnings need no text-to-speech app: each of the 24 fixed sentences has a
sound file in the app. Only new engine codes and the last drive have changing
words and need text-to-speech; without it a new code gets a general sentence, and
the last drive isn't read out.

**Your own voice, in any language:** make a sound file (mp3, m4a, wav or ogg, up
to 12 seconds) for as many sentences as you like, copy them to the head unit, and
choose Settings → Sounds → **Add files by name**, with the names below. Or choose
**Sentences** and pick a file for one sentence, whatever its name is. Your file is
played first; if the head unit can't play it, the built-in one is.

| File name | Sentence |
| --- | --- |
| `rolling_back` | Rolling back! |
| `handbrake_on` | Handbrake is engaged! |
| `coolant_critical` | Coolant temperature critical. AC off, heater full hot, blower full. Pull over safely. |
| `fan_not_running` | Radiator fan may not be running. AC off, heater full hot, blower full. |
| `overheating_at_speed` | Engine heating at speed. Pull over safely and switch off. |
| `brakes_very_hot` | Brakes very hot. Pull over safely and let them cool. |
| `brakes_getting_hot` | Brakes getting hot. Use a lower gear. |
| `long_descent` | Long descent. Use third gear and let the engine brake. |
| `speed_breaker_ahead` | Speed breaker ahead |
| `pothole_ahead` | Pothole ahead |
| `scraper_ahead` | Scraper ahead, crawl |
| `downshift_to_second` | Downshift to second |
| `downshift_to_third` | Downshift to third |
| `downshift_to_fourth` | Downshift to fourth |
| `engine_cold` | Engine cold, keep under 2500 RPM |
| `clutch_slipping` | Clutch may be slipping under full throttle. Get it inspected. |
| `battery_weak` | Battery dipped below 9.5 volts while cranking. Have it tested. |
| `battery_not_charging` | Battery not charging. Check the alternator belt and battery. |
| `charging_too_high` | Charging voltage too high. Have the alternator checked. |
| `ac_weak` | AC is not cooling well. Check the refrigerant gas and cabin filter. |
| `handbrake_sensor` | Handbrake sensor reads engaged while driving. Check its wire. |
| `take_a_break` | You have been driving for two hours. Time for a short break. |
| `dtc_cleared` | Engine codes cleared. |
| `dtc_not_cleared` | Could not clear engine codes. |
| `new_engine_code` | New pending engine code. Check the dashboard for details. |

At most three warnings in ten minutes are spoken, two of them about the road. The
rest still chime and show their banner. Critical alerts are never limited. A new
kind of alert first runs silently for 20 drives and lists in Settings → Alerts
when it would have spoken; then you switch it on. No alert is on trial yet.

`tools/make_voice.py` makes the built-in files; `assets/voice/LICENSE.txt` says
where the voice comes from.

## Speed volume

Settings → Sounds → Speed volume turns the music up a little from 30 km/h on and
down again. It is off, and can only be switched on after **Test the knob**: turn
the volume knob while the test runs. If Android's own volume doesn't move, the
loudness is set outside Android and the app can't change it. If the head unit's
own sound menu has a speed volume, use that one. When you turn the knob yourself,
that level counts, and nothing moves while an alert sounds.

## Welcome sound, last drive and phone access

* **Welcome sound:** Settings → Welcome sound → Choose sound. Plays once when the
  key is turned to ACC (head unit start or wake, or the ESP32 powering up).
* **Last drive:** most head units switch off with the engine, before the trip
  report can show. So at the next key-on the report card of the drive that
  ended comes up straight away (without waiting for the engine), the Trip screen
  and the phone page show "Last drive" until new data arrives, and after the
  welcome sound the app says it once ("Last drive: 12.4 kilometres in 28
  minutes, 15.9 kilometres per litre, 82 rupees"; Settings → Welcome sound →
  Say the last drive). Pausing a few seconds at ACC before switching off also
  shows the card.
* **Phone access:** Settings → Phone access → Allow. A phone on the head unit's
  hotspot opens the address shown there (for example `http://192.168.43.1:8080`)
  and enters the 4-digit PIN: live data, this trip, recent drives, fill-ups,
  health and alerts, plus downloads (mechanic report, CSVs, drive logs). It is
  read-only. The head unit's hotspot switches off with the ignition, so open the
  page before switching off; the open tab keeps showing the last data afterwards.
* **Ubiverse phone (Car Link):** Settings → Ubiverse phone → Pair a phone, then
  type the 6-digit code in Ubiverse (Car Hub) and tap **Allow** on the head unit.
  From then on Ubiverse copies trips, fill-ups, service and fault codes over the
  hotspot by itself (TLS, port 47210), and can show live data. Contract:
  [`../CARLINK.md`](../CARLINK.md).

## How it is built

| Layer | Where | Notes |
| :--- | :--- | :--- |
| Pure logic (JVM-tested) | `core/` | line splitter, parser, car state, Focus panel rules, trip book, fuel ledger, road memory, alert policy, formatting |
| Engine | `engine/Engine.kt` | one per process; parses lines on its own thread, runs the rules, plays alerts, keeps ledgers; the UI only reads `snapshot()` |
| Service | `service/CopilotService.kt` | foreground service: USB link, GPS, floating pill, heartbeat |
| Car Link | `carlink/` | TLS server for the Ubiverse phone app: pairing, journal (`SyncJournal`), backfill, NSD; JVM-tested against `../carlink-fixtures/` |
| USB | `link/UsbLink.kt` | 921600 baud, never touches DTR/RTS (would reset the ESP32), asks USB permission once per plug-in |
| Audio | `audio/` | synthesized chimes, then the sentence from a sound file or text-to-speech; P1 interrupts everything; speed volume |
| UI | `ui/` | one activity, Canvas-drawn Drive screen and widgets, colour tokens in `ui/Theme.kt` |

Only one library: `usb-serial-for-android`. No AndroidX, Compose, Play Services
or images.

## Tests and screenshots

```bash
./gradlew testDebugUnitTest
```

runs the JVM tests for the core logic. Screenshots of every screen (head unit
1024×600 and 1280×720, a phone, day and night) are rendered with Robolectric:

```bash
./gradlew :app:testDebugUnitTest -Pscreenshots --tests '*ScreenshotTest*'
```

They land in `app/build/screenshots/` (about 140 pictures, four classes in
parallel). `DriveViewTest` checks touches on the real views: the swipe lock,
favourites, the bar, the last-minute chart, the keypad and Settings. With `-Pscreenshots` but without `--tests`,
`EngineDriveTest` runs too: whole drives through the real engine on Android 10, with
a dead clock, a restart, a silent speech engine and an internet that comes up late.
`AlertVoiceTest` follows each warning from the ESP32's line to the sound file that is
played, without text-to-speech, and `PillTest` taps the floating pill.

The demo drive is generated by `tools/make_demo_drive.py` (run it from `android/`
after changing the script).
