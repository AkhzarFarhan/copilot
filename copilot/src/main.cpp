// Firmware copilot-1.2 · code last changed 2026-12-15 12:40 IST (paced status replay & build stamp)
/*
* Honda Amaze (2013 1.2L i-VTEC, L12B3) Smart Co-Pilot — full ESP32 firmware
* ===========================================================================
* Covers every ESP32-side task in MASTER_PLAN.md, Phases 0–6:
*
*   Phase 1  ELM327 Bluetooth link, ECU discovery, two-lane OBD scheduler with
*            response-count + multi-PID auto-detect, 200 Hz IMU FIFO logger,
*            OBD-corrected road grade (+ mount self-calibration), gear calibration.
*   Phase 2  OLED (gear / coolant / volts, pixel shift), telemetry + event lines
*            for the head-unit app, lugging / cold-rev / redline-prediction cues,
*            learned radiator-fan overheat warning, voltage baseline, local
*            buzzer for P1 alarms (silent while the app sends heartbeats).
*   Phase 3  Engine Doctor: stored + pending DTCs, freeze frame, Mode 06 misfire
*            counters, fuel-trim fingerprint, thermostat warm-up timing, clear-DTC.
*   Phase 4  Road-feature detector (breaker / pothole / scrape) for the app's
*            GPS memory, clutch heat meter + worn-clutch check, ghat descent coach
*            with brake-heat model, hill rollback alarm.
*   Phase 5  Fuel flow (MAF or speed-density) + fuel-cut + trip cost, service
*            counters, fatigue reminder, virtual dyno, DS18B20 vent/outside temps,
*            handbrake-on alarm, optional INA226 cranking monitor.
*   Phase 6  Optional listen-only CAN sniffer (TWAI) — off by default.
*
* What is NOT on the ESP32 (it lives in the Android head-unit app): GPS, the
* speed-breaker map/clustering/warnings, BLE TPMS, BLE battery monitor, audio
* (chimes, TTS, ducking, debounce), 7-day trend storage, speed-sensitive volume.
*
* Optional hardware is auto-detected (INA226, DS18B20) or switched on with the
* "set" command (handbrake input, CAN sniffer), so the same build runs with only
* the core parts fitted (ESP32 + ELM327 + OLED + MPU-6050).
*
* ---------------------------------------------------------------------------
* SERIAL PROTOCOL (USB, 921600 baud, one line per message)
*   I,t,ax,ay,az,gx,gy,gz          IMU, 200 Hz, raw sensor counts (±4 g = 8192/g,
*                                  ±500 dps = 65.5/dps), sensor axes (see "D" cfg)
*   {"k":"O",...}                  fresh OBD reply (only when it arrives)
*   {"k":"T",...}                  derived state, 5 Hz (gear, grade, fuel, ...)
*   {"k":"E","event":...,"prio":1-3,"msg":...,"chime":...}  event / audio cue
*                                  ("audio":false = log/app logic only)
*   {"k":"D",...}                  discovery, config and status
*   {"k":"S",...}                  summaries (trip, trims, DTCs, Mode 06, dyno)
*   {"k":"C",...}                  CAN sniffer summary (Phase 6, optional)
* Commands from the app (JSON line):  {"cmd":"<name>", ...}
*   status | read_dtc | clear_dtc (needs "confirm":true) | cal_mount_start |
*   cal_mount_stop | cal_gear_start | cal_gear_stop |
*   ds_list | ds_role {"role":"vent"|"outside"|"cabin","idx":<n from ds_list>} |
*   set {"key":"<cfg key>","val":<number>} | elm_mac {"mac":"AA:BB:CC:DD:EE:FF"} |
*   reset_trip | oled_page {"page":0-2} (0 gauges, 1 trip, 2 diagnostics) |
*   heartbeat (app sends every ~3 s; buzzer stays silent while it arrives) |
*   reboot (restart the ESP32; the current trip survives)
* Full field-by-field reference: PROTOCOL.md in the repository root.
* ---------------------------------------------------------------------------
* PIN MAP (ESP32-WROOM DevKit V1 / esp32dev)
*   21 SDA, 22 SCL ........ I2C: OLED 0x3C, MPU-6050 0x68, INA226 0x40 (optional)
*   19 ..................... MPU-6050 INT (wired, not required: FIFO is polled)
*   18 ..................... DS18B20 1-Wire bus, up to 3 probes: AC vent, outside,
*                            cabin (4.7 kΩ pull-up to 3V3)
*   27 ..................... Handbrake switch reader (Circuit 2 NPN, INPUT_PULLUP)
*   26 ..................... 5 V active buzzer via NPN low-side switch (1 kΩ base)
*   25 ..................... ILL-wire reader (Circuit 2 NPN, INPUT_PULLUP); dims OLED
*    4, 5 .................. CAN TX, RX → SN65HVD230 (only if sniffer enabled)
* ---------------------------------------------------------------------------
* Thresholds marked TUNE are starting points: tune them on replayed logs.
*/
#include <Arduino.h>
#include <Wire.h>
#include <Preferences.h>
#include <BluetoothSerial.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include <OneWire.h>
#include <DallasTemperature.h>
#include <ArduinoJson.h>
#include <driver/twai.h>
#include <freertos/ringbuf.h>
#include <esp_system.h>
#include <esp_heap_caps.h>
#include <esp_rom_crc.h>
#include <stddef.h>
#include <math.h>
#include <algorithm>
#if __has_include("build_stamp.h")
#include "build_stamp.h"
#endif
#ifndef COPILOT_BUILD
#define COPILOT_BUILD __DATE__ " " __TIME__
#endif
#if !defined(CONFIG_BT_ENABLED) || !defined(CONFIG_BLUEDROID_ENABLED)
#error "Bluetooth Classic is not enabled for this board"
#endif
// =============================================================================
// Pins & constants
// =============================================================================
static const int PIN_SDA = 21, PIN_SCL = 22;
static const int PIN_ONEWIRE = 18;
static const int PIN_HANDBRAKE = 27;
static const int PIN_BUZZER = 26;
static const int PIN_ILL = 25;
static const int PIN_CAN_TX = 4, PIN_CAN_RX = 5;

static const uint8_t OLED_ADDR = 0x3C, MPU_ADDR = 0x68, INA_ADDR = 0x40;
static const uint32_t SERIAL_BAUD = 921600;
static const float G = 9.80665f;
static const float DISPLACEMENT_M3 = 0.001198f;   // L12B3 1.198 L
static const float WHEELBASE_M = 2.405f;          // 1st-gen Amaze
static const float FUEL_DENSITY_G_L = 745.0f;
static const float AFR_STOICH = 14.7f;

// =============================================================================
// Persistent configuration (NVS). Change at runtime: {"cmd":"set","key":..,"val":..}
// =============================================================================
struct Config
{
  float massKg = 1050;          // car + driver; app updates with passengers
  float cdA = 0.70f;            // drag area m²
  float crr = 0.012f;           // rolling resistance coefficient
  float wheelRadius = 0.29f;    // 175/65 R14 ≈ 0.292 m
  float driveEff = 0.90f;
  float ve = 0.80f;             // volumetric efficiency (speed-density)
  float fuelCal = 1.00f;        // fill-up correction factor
  float fuelPrice = 105.0f;     // ₹ per litre
  float obdLatencyMs = 200;     // delay applied to IMU before mixing with OBD speed
  float phiMountRad = 0;        // MPU mounting pitch offset (self-calibrated)
  float bandLo[5] = {125, 68, 45, 34, 27};
  float bandHi[5] = {145, 78, 52, 39, 31};
  float redlineRpm = 5700;
  float fanPeakC = 0;           // learned idle sawtooth peak (0 = not learned)
  int axisFwd = 0, axisLeft = 2, axisUp = 4;   // 0:+X 1:-X 2:+Y 3:-Y 4:+Z 5:-Z
  int handbrakeEnabled = 0;     // 1 only after Circuit 2 is fitted
  int canSniff = 0;             // 1 only with SN65HVD230 fitted (Phase 6)
  uint8_t dsRole[3][8] = {};    // ROM address per role: 0 vent, 1 outside, 2 cabin
  int protoKnown = 0;           // 1 → use ATSP6 directly
  char elmMac[18] = "";         // "" → connect by name
  char elmName[16] = "OBDII";
  // Speed correction: true speed = OBD speed × speedCal (from GPS on a steady cruise).
  // Applies to distance, fuel economy, grade and force maths — never to gear ratios.
  float speedCal = 1.0f;
  int buzzerEnabled = 1;
  int illEnabled = 0;           // 1 once the Circuit 2 ILL-wire reader is fitted on D25
  // Detector thresholds (TUNE on replays; change with "set", no reflash needed)
  float roadThrBase = 0.18f;    // g, vertical spike threshold at 0 km/h
  float roadThrPerKmh = 0.004f; // g added per km/h
  float scrapeThr = 0.5f;       // high-frequency energy marking a scrape
  float rbDropG = 0.06f;        // rollback: forward-force drop below the stopped baseline
  float rbHoldMs = 150;         // rollback: how long the drop must last
  float acDelta = 4;            // AC "cooling" when vent is this far below cabin (°C)
  float acVentMax = 14;         // weak AC if vent stays above this (°C) ...
  float acCabinMin = 27;        // ... while the cabin is above this (°C)
  float brakeK1 = 1.9e-4f;      // brake heat model: °C per joule into the brakes
  float brakeK2 = 0.004f;       // brake heat model: cooling rate (1/s)
  int imuOut = 1;               // 1 = stream raw IMU lines (app turns off when not logging)
  int elmChan = 0;              // cached RFCOMM channel (1..30) to skip SDP; 0 = run SDP
};
Config cfg;
Preferences prefs;

void saveConfig()
{
  prefs.begin("cfg", false);
  prefs.putBytes("c", &cfg, sizeof(cfg));
  prefs.end();
}

void loadConfig()
{
  prefs.begin("cfg", true);
  size_t n = prefs.getBytesLength("c");
  if (n > 0)
  {
    Config fresh;                       // defaults; a shorter old blob keeps the new tail at defaults
    size_t got = prefs.getBytes("c", &fresh, min(n, sizeof(fresh)));
    bool shortBlob = got < sizeof(fresh);
    if (got == sizeof(fresh) || shortBlob) cfg = fresh;
    // Range-check fields that may be zero/uninitialised after migration or corruption
    if (!(cfg.speedCal >= 0.8f && cfg.speedCal <= 1.2f)) cfg.speedCal = 1.0f;
    if (cfg.buzzerEnabled != 0 && cfg.buzzerEnabled != 1) cfg.buzzerEnabled = 1;
    if (cfg.illEnabled != 0 && cfg.illEnabled != 1) cfg.illEnabled = 0;
    if (cfg.massKg < 500 || cfg.massKg > 3000) cfg.massKg = 1050;
    if (cfg.wheelRadius < 0.2f || cfg.wheelRadius > 0.45f) cfg.wheelRadius = 0.29f;
    if (cfg.roadThrBase <= 0 || cfg.roadThrBase > 1.0f) cfg.roadThrBase = 0.18f;
    if (cfg.roadThrPerKmh < 0 || cfg.roadThrPerKmh > 0.05f) cfg.roadThrPerKmh = 0.004f;
    if (cfg.scrapeThr <= 0) cfg.scrapeThr = 0.5f;
    if (cfg.rbDropG <= 0 || cfg.rbDropG > 0.5f) cfg.rbDropG = 0.06f;
    if (cfg.rbHoldMs < 0 || cfg.rbHoldMs > 5000) cfg.rbHoldMs = 150;
    if (cfg.acDelta <= 0) cfg.acDelta = 4;
    if (cfg.acVentMax <= 0) cfg.acVentMax = 14;
    if (cfg.acCabinMin <= 0) cfg.acCabinMin = 27;
    if (cfg.brakeK1 <= 0) cfg.brakeK1 = 1.9e-4f;
    if (cfg.brakeK2 < 0) cfg.brakeK2 = 0.004f;
    if (cfg.imuOut != 0 && cfg.imuOut != 1) cfg.imuOut = 1;
    if (cfg.elmName[0] == 0) strcpy(cfg.elmName, "OBDII");
    cfg.elmMac[sizeof(cfg.elmMac) - 1] = 0;
    if (cfg.elmChan < 0 || cfg.elmChan > 30) cfg.elmChan = 0;
    if (shortBlob)
    {
      prefs.end(); saveConfig(); return;
    } // persist migrated config
  }

  prefs.end();
}

// Lifetime / service counters (NVS, saved every 60 s)
struct Counters
{
  uint32_t engineSec = 0, idleSec = 0, coldStarts = 0, shortTrips = 0, boots = 0;
  float lastTripKm = 0, totalKm = 0, clutchKJ = 0;
};
Counters ctr;
void saveCounters()
{
  prefs.begin("ctr", false); prefs.putBytes("c", &ctr, sizeof(ctr)); prefs.end();
}

void loadCounters()
{
  prefs.begin("ctr", true);
  if (prefs.getBytesLength("c") == sizeof(ctr)) prefs.getBytes("c", &ctr, sizeof(ctr));
  prefs.end();
}

// =============================================================================
// Output: every line goes through one ring buffer → written by loop() on core 1.
// NOSPLIT: a line is stored whole or dropped whole (counted in droppedLines).
// =============================================================================
static const int OUT_LINE_MAX = 768;   // CONFIG line alone is ~680 chars
RingbufHandle_t outRb = nullptr;
uint32_t droppedLines = 0;           // lines refused since boot (ring full / oversize)
volatile uint32_t linesOut = 0;      // lines queued for USB since boot
portMUX_TYPE dropMux = portMUX_INITIALIZER_UNLOCKED;
void noteDropped()
{
  portENTER_CRITICAL(&dropMux); droppedLines++; portEXIT_CRITICAL(&dropMux);
}

void emitLine(const char* s)
{
  if (!outRb) return;
  size_t len = strlen(s);
  if (len >= OUT_LINE_MAX) { len = OUT_LINE_MAX - 1; noteDropped(); }
  if (xRingbufferSend(outRb, s, len, 0) != pdTRUE) noteDropped();   // drop if full, as before
  else linesOut++;
}

void emitJson(JsonDocument& d)
{
  char buf[OUT_LINE_MAX];
  size_t n = serializeJson(d, buf, sizeof(buf));
  if (n > 0 && n < sizeof(buf)) emitLine(buf);
  else
  {
    noteDropped();
    JsonDocument o;   // make the loss visible instead of silent (the CONFIG split should prevent this firing)
    o["k"] = "D"; o["type"] = "OVERSIZE";
    const char* what = d["type"] | d["k"] | "unknown";
    o["what"] = what;
    o["len"] = (int)measureJson(d);
    char ob[128];
    size_t m = serializeJson(o, ob, sizeof(ob));
    if (m > 0 && m < sizeof(ob)) emitLine(ob);
  }
}

// One-time lines replayed on {"cmd":"status"} (the app attaches long after boot).
// Serialized into a local buffer first; the cache copy happens under the mux,
// never serialize or emit inside the critical section.
char lastBoot[OUT_LINE_MAX] = "", lastDiscovery[OUT_LINE_MAX] = "", lastDtc[OUT_LINE_MAX] = "";
portMUX_TYPE cacheMux = portMUX_INITIALIZER_UNLOCKED;

void emitJsonCached(JsonDocument& d, char* cache)
{
  char buf[OUT_LINE_MAX];
  size_t n = serializeJson(d, buf, sizeof(buf));
  if (n == 0 || n >= sizeof(buf)) { emitJson(d); return; }   // oversize path stays in emitJson (counts + OVERSIZE)
  portENTER_CRITICAL(&cacheMux);
  memcpy(cache, buf, n + 1);
  portEXIT_CRITICAL(&cacheMux);
  emitLine(buf);
}

void emitCachedAgain(char* cache)
{
  char buf[OUT_LINE_MAX];
  portENTER_CRITICAL(&cacheMux);
  if (cache[0] == 0) { portEXIT_CRITICAL(&cacheMux); return; }
  memcpy(buf, cache, strlen(cache) + 1);
  portEXIT_CRITICAL(&cacheMux);
  char out[OUT_LINE_MAX + 16];
  const char* flag = "{\"again\":true,";
  size_t fl = strlen(flag);
  if (fl + strlen(buf) - 1 < OUT_LINE_MAX)
  {
    memcpy(out, flag, fl);
    strcpy(out + fl, buf + 1);   // drop the original '{'
    emitLine(out);
  }
  else emitLine(buf);            // would not fit: emit without the flag, never truncate JSON
}

// =============================================================================
// Diagnostic log: connection problems in plain words, for the head-unit console
// (and a PC serial monitor). Each entry is one {"k":"D","type":"LOG"} line.
// The last LOG_KEEP entries live in RTC memory: they survive a crash, watchdog
// or brownout restart (not a power-on) and are replayed on {"cmd":"logs"} and
// {"cmd":"status"}, so a problem that happened while the USB link to the head
// unit was down still reaches the app once it is back.
// =============================================================================
enum LogLvl : uint8_t { LOG_I = 0, LOG_W = 1, LOG_E = 2 };
struct LogEntry
{
  uint32_t t;          // millis() when it happened
  uint32_t n;          // number since the ring was created (survives soft restarts)
  uint16_t boot;       // ctr.boots of the boot it happened in
  uint8_t lvl;
  uint8_t pad;
  char code[20];
  char detail[48];
};
static const int LOG_KEEP = 24;
struct LogRing
{
  uint32_t magic;
  uint32_t total;      // entries ever written; next index = total % LOG_KEEP
  LogEntry e[LOG_KEEP];
};
RTC_NOINIT_ATTR LogRing logRing;
static const uint32_t LOG_MAGIC = 0x10C0B0A7;
portMUX_TYPE logMux = portMUX_INITIALIZER_UNLOCKED;
uint32_t logReplayNext = 0, logReplayEnd = 0;
char lastLogCode[20] = "";   // for the OLED diagnostics page

struct LogText
{
  const char* code; const char* msg; const char* hint;
};
// Message and what to check, by code. The app shows them as sent, so the
// wording lives here and a firmware update can improve it.
static const LogText LOG_TEXTS[] = {
  {"boot_brownout", "ESP32 restarted: its supply voltage dipped (brownout).",
   "The head unit's USB port may sag while cranking. Power the ESP32 from a steady 5 V supply (buck converter or powered hub)."},
  {"boot_panic", "ESP32 restarted after a firmware crash.",
   "The trip carried over. Send this log with the firmware version so the crash can be found."},
  {"boot_wdt", "ESP32 restarted by its watchdog: a task froze.",
   "The trip carried over. If it repeats, send this log."},
  {"boot_sw", "ESP32 restarted on request.", ""},
  {"app_never", "No heartbeat from the head-unit app since the ESP32 started.",
   "Check the USB cable from the ESP32 to the head unit, that the Co-Pilot app is running and that USB access was allowed. P1 alarms use the ESP32 buzzer meanwhile."},
  {"app_lost", "The head-unit app stopped answering over USB.",
   "USB cable loose or unplugged, the app was closed or killed by Android, or the head unit cut USB power. P1 alarms use the ESP32 buzzer meanwhile."},
  {"app_back", "The head-unit app is back over USB.", ""},
  {"elm_not_found", "OBD scanner not found over Bluetooth.",
   "Is it plugged into the OBD port under the dashboard with the ignition ON, and is its light on? A phone paired to it can hold it: turn that phone's Bluetooth off. If its name is not OBDII, set its address with elm_mac."},
  {"elm_connect_failed", "Could not connect to the OBD scanner over Bluetooth.",
   "Make sure it is plugged in with the ignition ON and not held by a phone. If a wrong address was saved, clear it with elm_mac \"\"."},
  {"elm_no_at", "Bluetooth connected, but the scanner does not answer commands.",
   "Unplug the scanner for 10 s and plug it back in. If the saved address belongs to another device, clear it with elm_mac \"\"."},
  {"ecu_no_reply", "The scanner answers, but the car's ECU does not.",
   "Turn the ignition ON or start the engine. UNABLE TO CONNECT or NO DATA usually means ignition off; CAN ERROR or BUS INIT means a wiring or protocol problem at the OBD port."},
  {"elm_low_volt", "The OBD port voltage is low.",
   "Below 11.8 V with the engine off means a weak battery or a scanner left draining it; with the engine running, check the charging."},
  {"elm_lost_bt", "The Bluetooth link to the OBD scanner dropped.",
   "The scanner was unplugged or lost power (ignition off), or the OBD socket is loose. It reconnects by itself."},
  {"elm_lost_silent", "The OBD scanner stopped answering requests.",
   "The ECU went to sleep (ignition off) or the scanner hung. It reconnects by itself; unplug it for 10 s if it doesn't."},
  {"elm_ok", "OBD scanner connected.", ""},
  {"elm_auth_failed", "The OBD scanner refused the Bluetooth PIN (tried 1234 and 0000).",
   "Check the scanner's PIN in its manual. Remove it from any phone it is paired with, then unplug it for 10 s."},
  {"elm_name_mismatch", "A Bluetooth device that looks like an OBD scanner has another name; using it.",
   "Set the scanner's real name (shown in detail) with elm_name, or its address with elm_mac, so the right device is always picked."},
  {"elm_scan_empty", "The ESP32's Bluetooth scan found no devices at all.",
   "The scanner is off, out of range, or Bluetooth Low Energy only (the ESP32 needs a Classic Bluetooth ELM327). Is it plugged in with the ignition ON and its light on?"},
};

const LogText* logText(const char* code)
{
  for (auto& x : LOG_TEXTS) if (!strcmp(x.code, code)) return &x;
  return nullptr;
}

void emitLogEntry(const LogEntry& e, bool again)
{
  JsonDocument d;
  d["k"] = "D"; d["type"] = "LOG";
  if (again) d["again"] = true;
  d["t"] = e.t; d["boot"] = e.boot; d["n"] = e.n;
  d["lvl"] = e.lvl == LOG_E ? "E" : e.lvl == LOG_W ? "W" : "I";
  d["code"] = e.code;
  const LogText* x = logText(e.code);
  if (x)
  {
    d["msg"] = x->msg;
    if (x->hint[0]) d["hint"] = x->hint;
  }
  if (e.detail[0]) d["detail"] = e.detail;
  emitJson(d);
}

// Safe from either core. detail is short context ("try 10, 2 min", raw reply).
void diagLog(LogLvl lvl, const char* code, const char* detail = "")
{
  LogEntry e;
  memset(&e, 0, sizeof(e));
  e.t = millis(); e.boot = (uint16_t)ctr.boots; e.lvl = lvl;
  strncpy(e.code, code, sizeof(e.code) - 1);
  strncpy(e.detail, detail ? detail : "", sizeof(e.detail) - 1);
  portENTER_CRITICAL(&logMux);
  e.n = ++logRing.total;
  logRing.e[(e.n - 1) % LOG_KEEP] = e;
  if (lvl != LOG_I) memcpy(lastLogCode, e.code, sizeof(lastLogCode));
  else if (!strcmp(code, "elm_ok") && strcmp(lastLogCode, "elm_low_volt") &&
           (!strncmp(lastLogCode, "elm_", 4) || !strncmp(lastLogCode, "ecu_", 4))) lastLogCode[0] = 0;
  else if (!strcmp(code, "app_back") && !strncmp(lastLogCode, "app_", 4)) lastLogCode[0] = 0;
  portEXIT_CRITICAL(&logMux);
  emitLogEntry(e, false);
}

// Called once in setup(): keep the ring across soft restarts, start fresh on power-on.
void diagLogInit(esp_reset_reason_t why)
{
  bool kept = why != ESP_RST_POWERON && why != ESP_RST_EXT && why != ESP_RST_UNKNOWN;
  if (!kept || logRing.magic != LOG_MAGIC || logRing.total > 100000000UL)
  {
    memset(&logRing, 0, sizeof(logRing));
    logRing.magic = LOG_MAGIC;
  }
  switch (why)
  {
    case ESP_RST_BROWNOUT: diagLog(LOG_E, "boot_brownout"); break;
    case ESP_RST_PANIC: diagLog(LOG_E, "boot_panic"); break;
    case ESP_RST_INT_WDT: case ESP_RST_TASK_WDT: case ESP_RST_WDT: diagLog(LOG_E, "boot_wdt"); break;
    case ESP_RST_SW: diagLog(LOG_I, "boot_sw"); break;
    default: break;
  }
}

// Schedules a paced replay of kept LOG entries (oldest first, flagged "again").
void diagLogReplay()
{
  portENTER_CRITICAL(&logMux);
  uint32_t total = logRing.total;
  if (total == 0)
  {
    logReplayNext = logReplayEnd = 0;
  }
  else
  {
    logReplayEnd = total;
    logReplayNext = total > LOG_KEEP ? total - LOG_KEEP + 1 : 1;
  }
  portEXIT_CRITICAL(&logMux);
}

// =============================================================================
// Trace: every step, for the head unit's diagnostic report. One
// {"k":"D","type":"TRC","c":"BT","m":"..."} line per step. A RAM ring keeps the
// last TRC_KEEP for {"cmd":"trace"} / {"cmd":"status"}. trace() is safe from any
// task and from Bluetooth callbacks: it only formats and copies under a
// spinlock; loop() emits.
// =============================================================================
struct TraceEntry
{
  uint32_t t, n;
  char c[4];
  char m[92];
};
static const int TRC_KEEP = 96;
TraceEntry trcRing[TRC_KEEP];
uint32_t trcTotal = 0, trcEmitted = 0, trcLost = 0;
portMUX_TYPE trcMux = portMUX_INITIALIZER_UNLOCKED;
uint32_t trcReplayNext = 0, trcReplayEnd = 0;

void trace(const char* c, const char* fmt, ...) __attribute__((format(printf, 2, 3)));
void trace(const char* c, const char* fmt, ...)
{
  char m[92];
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(m, sizeof(m), fmt, ap);
  va_end(ap);
  uint32_t t = millis();
  portENTER_CRITICAL(&trcMux);
  uint32_t n = ++trcTotal;
  TraceEntry& e = trcRing[(n - 1) % TRC_KEEP];
  e.t = t; e.n = n;
  strncpy(e.c, c, sizeof(e.c) - 1); e.c[sizeof(e.c) - 1] = 0;
  memcpy(e.m, m, sizeof(e.m));
  portEXIT_CRITICAL(&trcMux);
}

// Printable copy of a raw reply: CR → '|', other control bytes → '.'.
const char* esc(const String& in, char* out, size_t cap)
{
  size_t j = 0;
  for (size_t i = 0; i < in.length() && j + 1 < cap; i++)
  {
    char ch = in[i];
    if (ch == '\n') continue;
    out[j++] = ch == '\r' ? '|' : (ch < 32 || ch > 126) ? '.' : ch;
  }
  out[j] = 0;
  return out;
}

void emitTrace(const TraceEntry& e, bool again)
{
  JsonDocument d;
  d["k"] = "D"; d["type"] = "TRC";
  if (again) d["again"] = true;
  d["t"] = e.t; d["n"] = e.n; d["c"] = e.c; d["m"] = e.m;
  emitJson(d);
}

// From loop(): emits new entries, a few per pass, while the output ring has room.
void traceDrain()
{
  for (int i = 0; i < 3; i++)
  {
    if (outRb && xRingbufferGetCurFreeSize(outRb) < 3072) return;
    TraceEntry e;
    bool have = false;
    portENTER_CRITICAL(&trcMux);
    if (trcTotal - trcEmitted > TRC_KEEP)
    {
      trcLost += trcTotal - trcEmitted - TRC_KEEP;
      trcEmitted = trcTotal - TRC_KEEP;
    }
    if (trcEmitted < trcTotal)
    {
      e = trcRing[trcEmitted % TRC_KEEP];
      trcEmitted++;
      have = true;
    }
    portEXIT_CRITICAL(&trcMux);
    if (!have) return;
    emitTrace(e, false);
  }
}

// Schedules a paced replay of the trace ring, oldest first, flagged "again".
void traceReplay()
{
  portENTER_CRITICAL(&trcMux);
  uint32_t total = trcTotal;
  if (total == 0)
  {
    trcReplayNext = trcReplayEnd = 0;
  }
  else
  {
    trcReplayEnd = total;
    trcReplayNext = total > TRC_KEEP ? total - TRC_KEEP + 1 : 1;
  }
  portEXIT_CRITICAL(&trcMux);
}

// From loop(): drains pending LOG and TRC replays a few entries per pass while outRb has room.
void replayDrain()
{
  for (int i = 0; i < 2; i++)
  {
    if (outRb && xRingbufferGetCurFreeSize(outRb) < 3072) return;
    LogEntry e;
    uint32_t n = 0;
    bool have = false;
    bool more = false;
    portENTER_CRITICAL(&logMux);
    if (logReplayNext > 0 && logReplayNext <= logReplayEnd)
    {
      n = logReplayNext++;
      e = logRing.e[(n - 1) % LOG_KEEP];
      have = true;
      if (logReplayNext > logReplayEnd) logReplayNext = logReplayEnd = 0;
      more = logReplayNext > 0;
    }
    else
    {
      logReplayNext = logReplayEnd = 0;
    }
    portEXIT_CRITICAL(&logMux);
    if (!have) break;
    if (e.n == n) emitLogEntry(e, true);
    if (!more) break;
  }

  portENTER_CRITICAL(&logMux);
  bool logPending = logReplayNext > 0;
  portEXIT_CRITICAL(&logMux);
  if (logPending) return;

  for (int i = 0; i < 2; i++)
  {
    if (outRb && xRingbufferGetCurFreeSize(outRb) < 3072) return;
    TraceEntry e;
    uint32_t n = 0;
    bool have = false;
    bool more = false;
    portENTER_CRITICAL(&trcMux);
    if (trcReplayNext > 0 && trcReplayNext <= trcReplayEnd)
    {
      n = trcReplayNext++;
      e = trcRing[(n - 1) % TRC_KEEP];
      have = true;
      if (trcReplayNext > trcReplayEnd) trcReplayNext = trcReplayEnd = 0;
      more = trcReplayNext > 0;
    }
    else
    {
      trcReplayNext = trcReplayEnd = 0;
    }
    portEXIT_CRITICAL(&trcMux);
    if (!have) return;
    if (e.n == n) emitTrace(e, true);
    if (!more) return;
  }
}

// What the OBD task is doing now (DIAG, OLED, trace on change).
volatile const char* obdPhase = "start";
void setPhase(const char* p)
{
  if (strcmp((const char*)obdPhase, p) == 0) return;
  obdPhase = p;
  trace("OBD", "phase %s", p);
}

// Counters for DIAG and the 30 s pulse
volatile uint32_t obdReq = 0, obdFail = 0, cmdsRx = 0, cmdsBad = 0;
char elmLastReply[25] = "", elmLastErr[20] = "";
portMUX_TYPE elmInfoMux = portMUX_INITIALIZER_UNLOCKED;
void noteElmReply(const char* reply)
{
  portENTER_CRITICAL(&elmInfoMux);
  strncpy(elmLastReply, reply, sizeof(elmLastReply) - 1);
  elmLastReply[sizeof(elmLastReply) - 1] = 0;
  portEXIT_CRITICAL(&elmInfoMux);
}
void noteElmErr(const char* code)
{
  portENTER_CRITICAL(&elmInfoMux);
  strncpy(elmLastErr, code, sizeof(elmLastErr) - 1);
  elmLastErr[sizeof(elmLastErr) - 1] = 0;
  portEXIT_CRITICAL(&elmInfoMux);
}

// Last Bluetooth scan (filled after each connect-by-name attempt)
uint32_t btScanAt = 0;
int btScanN = -1;                 // -1: no scan yet
char elmSeen[56] = "";            // "NAME MAC rssi" of the chosen device
char guessMac[18] = "";           // a likely scanner under another name (RAM only)
bool guessNameless = false;        // guessMac came from a device that gave no name
bool lastConnByScan = false;       // the current session was opened via guessMac
char lastConnMac[18] = "";        // MAC string of the current BT connection attempt
volatile int lastSdpChan = 0;     // RFCOMM channel reported by ESP_SPP_DISCOVERY_COMP_EVT
int lastUsedChan = 0;             // channel argument passed to SerialBT.connect(mac, chan)
int directChanFails = 0;          // consecutive direct-channel failures; >=1 falls back to SDP
int macFailStreak = 0;            // consecutive saved-MAC failures; every 4th triggers a scan
char badMac[4][18];                // nameless devices that turned out not to be the scanner
int badMacN = 0;
bool isBadMac(const char* m) { for (int i = 0; i < badMacN; i++) if (!strcasecmp(badMac[i], m)) return true; return false; }
void rejectGuess(const char* why)
{
  if (!guessNameless || !guessMac[0]) return;
  trace("BT", "%s is not the scanner (%s): next search tries another", guessMac, why);
  strncpy(badMac[badMacN % 4], guessMac, 17); badMac[badMacN % 4][17] = 0;
  if (badMacN < 4) badMacN++;
  guessMac[0] = 0;
  guessNameless = false;
}
volatile int authResult = -1;     // -1 none, 0 failed, 1 ok (from the GAP callback)

// Event cooldowns (ESP-side; the app has its own debounce too)
struct Cool
{
  const char* id; uint32_t last;
};
Cool cools[40];
int nCools = 0;
bool cooldownOk(const char* id, uint32_t ms)
{
  uint32_t now = millis();
  for (int i = 0; i < nCools; i++)
  if (strcmp(cools[i].id, id) == 0)
  {
    if (now - cools[i].last < ms) return false;
    cools[i].last = now;
    return true;
  }

  if (nCools < 40) cools[nCools++] = {id, now};
  return true;
}

void oledAlert(const char* txt);  // fwd

// -----------------------------------------------------------------------------
// Local buzzer for P1 alarms. Patterns: on/off durations in ms, 0-terminated.
// Silent while the app's heartbeat is fresh (the app plays the alarm instead).
// -----------------------------------------------------------------------------
uint32_t lastHeartbeat = 0;
bool appAlive()
{
  return lastHeartbeat && millis() - lastHeartbeat < 10000;
}

struct BuzzPattern
{
  const char* event; uint16_t steps[8]; uint8_t repeats;
};
static const BuzzPattern BUZZ[] = {
{"HILL_ROLLBACK",     {100, 100, 0},                     8},   // rapid pips
{"COOLANT_OVERHEAT",  {800, 400, 0},                     3},   // long tones
{"FAN_NOT_RUNNING",   {800, 400, 0},                     3},
{"OVERHEAT_HIGHWAY",  {800, 400, 0},                     3},
{"HANDBRAKE_DRIVING", {120, 120, 120, 600, 0},           3},   // double beeps
{"BRAKE_HOT_80",      {120, 120, 120, 120, 120, 600, 0}, 2},   // triple beeps
};
static const BuzzPattern BUZZ_DEFAULT = {"", {300, 300, 0}, 2};
static const BuzzPattern BUZZ_BOOT = {"", {60, 0}, 1};           // wiring check

const BuzzPattern* buzzCur = nullptr;
int buzzStep = 0, buzzRep = 0;
uint32_t buzzT0 = 0;

void buzzStart(const BuzzPattern* p)
{
  if (!cfg.buzzerEnabled || buzzCur) return;   // don't restart a pattern still sounding
  buzzCur = p; buzzStep = 0; buzzRep = 0; buzzT0 = millis();
  digitalWrite(PIN_BUZZER, HIGH);
}

void buzzForEvent(const char* id)
{
  if (appAlive()) return;
  const BuzzPattern* p = &BUZZ_DEFAULT;
  for (const BuzzPattern& b : BUZZ) if (!strcmp(b.event, id)) p = &b;
  buzzStart(p);
}

void serviceBuzzer()
{
  if (!buzzCur) return;
  uint32_t now = millis();
  if (now - buzzT0 < buzzCur->steps[buzzStep]) return;
  buzzT0 = now;
  buzzStep++;
  if (buzzCur->steps[buzzStep] == 0)
  { // end of one pass
    buzzStep = 0;
    if (++buzzRep >= buzzCur->repeats)
    {
      digitalWrite(PIN_BUZZER, LOW); buzzCur = nullptr; return;
    }
  }

  digitalWrite(PIN_BUZZER, (buzzStep % 2 == 0) ? HIGH : LOW);   // even steps = on
}

void emitEvent(const char* id, int prio, const char* msg, const char* chime,
uint32_t cooldownMs, bool audio = true, JsonDocument* extra = nullptr)
{
  if (cooldownMs && !cooldownOk(id, cooldownMs)) return;
  JsonDocument d;
  d["k"] = "E";
  d["t"] = millis();
  d["event"] = id;
  d["prio"] = prio;
  if (msg && *msg) d["msg"] = msg;
  if (chime && *chime) d["chime"] = chime;
  if (!audio) d["audio"] = false;
  if (extra) for (JsonPair kv : extra->as<JsonObject>()) d[kv.key()] = kv.value();
  emitJson(d);
  if (audio && msg && *msg) oledAlert(msg);
  if (prio == 1 && audio) buzzForEvent(id);
}

// =============================================================================
// Shared OBD state (written by OBD task on core 0, read on core 1)
// =============================================================================
struct ObdState
{
  bool connected = false;
  uint32_t seq = 0;              // increments on every fresh fast-lane sample
  uint32_t tFast = 0;
  float rpm = NAN, speed = NAN, thr = NAN, load = NAN, map = NAN;
  float ect = NAN, iat = NAN, volt = NAN, stft = NAN, ltft = NAN, maf = NAN, baro = NAN;
  int fuelStatus = -1;
  uint32_t trimSeq = 0;
  float fastHz = 0;
  bool hasMaf = false;
  int dtcStored = 0, dtcPending = 0;
};
ObdState obd;
portMUX_TYPE obdMux = portMUX_INITIALIZER_UNLOCKED;
ObdState obdSnapshot()
{
  ObdState s;
  portENTER_CRITICAL(&obdMux);
  s = obd;
  portEXIT_CRITICAL(&obdMux);
  return s;
}

// Never let a dropped ELM327 leave old readings looking live: fast-lane values go
// unknown after 2 s without a reply, and everything goes unknown once disconnected.
// Every consumer already treats NAN as "no data".
static const uint32_t OBD_STALE_MS = 2000;
ObdState obdFreshen(ObdState s)
{
  bool fastStale = !s.connected || !s.tFast || millis() - s.tFast > OBD_STALE_MS;
  if (fastStale)
  {
    s.rpm = s.speed = s.thr = s.load = s.map = s.maf = NAN;
  }
  if (!s.connected)
  {
    s.ect = s.iat = s.volt = s.stft = s.ltft = s.baro = NAN;
    s.fuelStatus = -1;
  }
  return s;
}

volatile bool reqReadDtc = false, reqClearDtc = false;

// =============================================================================
// ELM327 over Bluetooth Classic (core 0 task)
// =============================================================================
BluetoothSerial SerialBT;
bool useCountSuffix = false, useMulti = false;
uint32_t pidMask[3] = {0, 0, 0};   // PIDs 01-20, 21-40, 41-60
uint32_t mode06MaskA0 = 0;          // MIDs A1-C0

bool pidSupported(uint8_t pid)
{
  if (pid == 0) return true;
  int blk = (pid - 1) / 32;
  if (blk > 2) return false;
  int bit = 31 - ((pid - 1) % 32);
  return (pidMask[blk] >> bit) & 1;
}

bool elmReplyOk(const String& r);

// Tracing of ELM traffic: every command while elmVerbose (init, discovery,
// engine doctor); in the fast loop only failures (first 5 of a session, then
// every 50th) so a 10 Hz loop doesn't flood the line.
bool elmVerbose = true;
uint32_t elmSessFails = 0;

void elmTraceCmd(const char* cmd, const String& out, bool prompt, uint32_t ms)
{
  bool good = prompt && elmReplyOk(out);
  obdReq++;
  if (!good) obdFail++;
  char e[64];
  esc(out, e, sizeof(e));
  if (good) noteElmReply(e);
  if (elmVerbose)
  {
    trace("ELM", "%s > %s (%lums%s)", cmd, e[0] ? e : "-", (unsigned long)ms, prompt ? "" : ", no prompt");
    return;
  }
  if (good) return;
  uint32_t n = ++elmSessFails;
  if (n <= 5 || n % 50 == 0)
    trace("ELM", "fail #%lu %s > %s (%lums%s)", (unsigned long)n, cmd, e[0] ? e : "-", (unsigned long)ms, prompt ? "" : ", timeout");
}

// Send a command, collect the reply up to the '>' prompt. Returns cleaned lines.
bool elmCmd(const char* cmd, String& out, uint32_t timeoutMs = 600)
{
  while (SerialBT.available()) SerialBT.read();
  char tx[48];
  int n = snprintf(tx, sizeof(tx), "%s\r", cmd);
  if (n > 0 && n < (int)sizeof(tx))
  {
    SerialBT.write((const uint8_t*)tx, (size_t)n);
  }
  else
  {
    SerialBT.print(cmd);
    SerialBT.print('\r');
  }
  out = "";
  out.reserve(128);   // one alloc per reply instead of one per char past the SSO
  uint32_t t0 = millis();
  while (millis() - t0 < timeoutMs)
  {
  while (SerialBT.available())
    {
      char c = SerialBT.read();
      if (c == '>')
      {
        out.replace("SEARCHING...", "");
        out.trim();
        while (SerialBT.available()) SerialBT.read();
        elmTraceCmd(cmd, out, true, millis() - t0);
        return true;
      }

      if (c != ' ' && c != 0) out += c;
    }

    vTaskDelay(1);
  }

  out.trim();
  elmTraceCmd(cmd, out, false, millis() - t0);
  return false;
}

bool elmReplyOk(const String& r)
{
  if (r.length() == 0) return false;
  static const char* bad[] = {"NODATA", "?", "ERROR", "STOPPED", "UNABLE", "CANERROR", "BUSINIT", "BUFFERFULL"};
  for (auto b : bad) if (r.indexOf(b) >= 0) return false;
  return true;
}

// Join a (possibly multi-frame, ISO-TP) reply into one hex string.
String elmJoin(const String& r)
{
  String out;
  bool multi = r.indexOf("0:") >= 0;
  int start = 0;
  while (start < (int)r.length())
  {
    int end = r.indexOf('\r', start);
    if (end < 0) end = r.length();
    String ln = r.substring(start, end);
    ln.trim();
    start = end + 1;
    if (ln.length() == 0) continue;
    int colon = ln.indexOf(':');
    if (multi)
    {
      if (colon < 0) continue;            // byte-count header line
      ln = ln.substring(colon + 1);
    }

    out += ln;
  }

  return out;
}

int hexByte(const String& h, int i)
{
  if (i + 1 >= (int)h.length()) return -1;
  char b[3] = {h[i], h[i + 1], 0};
  return (int)strtol(b, nullptr, 16);
}

int pidLen(uint8_t pid)
{
  switch (pid)
  {
    case 0x03: case 0x0C: case 0x10: return 2;
    case 0x00: case 0x20: case 0x40: return 4;
    default: return 1;
  }
}

float decodePid(uint8_t pid, const int* b)
{
  switch (pid)
  {
    case 0x04: return b[0] * 100.0f / 255;
    case 0x05: return b[0] - 40.0f;
    case 0x06: case 0x07: return (b[0] - 128) * 100.0f / 128;
    case 0x0B: return b[0];
    case 0x0C: return (b[0] * 256 + b[1]) / 4.0f;
    case 0x0D: return b[0];
    case 0x0F: return b[0] - 40.0f;
    case 0x10: return (b[0] * 256 + b[1]) / 100.0f;
    case 0x11: return b[0] * 100.0f / 255;
    case 0x33: return b[0];
    case 0x03: return b[0];
  }

  return NAN;
}

// Parse a mode-01 reply (single or multi-PID). Calls store() per PID.
int parseMode01(const String& joined, float* outVals, uint8_t* outPids, int maxN)
{
  int i = joined.indexOf("41");
  if (i < 0) return 0;
  i += 2;
  int n = 0;
  while (i + 2 <= (int)joined.length() && n < maxN)
  {
    int pid = hexByte(joined, i);
    if (pid < 0) break;
    int len = pidLen(pid);
    int b[4] = {0, 0, 0, 0};
    for (int k = 0; k < len; k++)
    {
      b[k] = hexByte(joined, i + 2 + k * 2);
      if (b[k] < 0) return n;
    }

    outPids[n] = pid;
    outVals[n] = decodePid(pid, b);
    n++;
    i += 2 + len * 2;
    // Multi-frame CAN replies may repeat "41" between PIDs on some clones
    if (i + 2 <= (int)joined.length() && joined.substring(i, i + 2) == "41") i += 2;
  }

  return n;
}

void storePid(uint8_t pid, float v)
{
  portENTER_CRITICAL(&obdMux);
  switch (pid)
  {
    case 0x04: obd.load = v; break;
    case 0x05: obd.ect = v; break;
    case 0x06: obd.stft = v; obd.trimSeq++; break;
    case 0x07: obd.ltft = v; obd.trimSeq++; break;
    case 0x0B: obd.map = v; break;
    case 0x0C: obd.rpm = v; break;
    case 0x0D: obd.speed = v; break;
    case 0x0F: obd.iat = v; break;
    case 0x10: obd.maf = v; break;
    case 0x11: obd.thr = v; break;
    case 0x33: obd.baro = v; break;
    case 0x03: obd.fuelStatus = (int)v; break;
  }

  portEXIT_CRITICAL(&obdMux);
}

const char* pidKey(uint8_t pid)
{
  switch (pid)
  {
    case 0x04: return "lod"; case 0x05: return "ect"; case 0x06: return "stft";
    case 0x07: return "ltft"; case 0x0B: return "map"; case 0x0C: return "rpm";
    case 0x0D: return "spd"; case 0x0F: return "iat"; case 0x10: return "maf";
    case 0x11: return "thr"; case 0x33: return "baro"; case 0x03: return "fsys";
  }

  return "x";
}

// Query one or several mode-01 PIDs; store + emit an "O" line.
bool queryPids(const uint8_t* pids, int n, bool fast)
{
  char cmd[24] = "01";
  for (int i = 0; i < n; i++) sprintf(cmd + strlen(cmd), "%02X", pids[i]);
  if (useCountSuffix) strcat(cmd, "1");
  String r;
  if (!elmCmd(cmd, r, 500) || !elmReplyOk(r)) return false;
  float vals[8];
  uint8_t got[8];
  int m = parseMode01(elmJoin(r), vals, got, 8);
  if (m == 0) return false;
  JsonDocument d;
  d["k"] = "O";
  d["t"] = millis();
  for (int i = 0; i < m; i++)
  {
    storePid(got[i], vals[i]);
    d[pidKey(got[i])] = roundf(vals[i] * 10) / 10;
  }

  emitJson(d);
  if (fast)
  {
    portENTER_CRITICAL(&obdMux);
    obd.seq++;
    obd.tFast = millis();
    portEXIT_CRITICAL(&obdMux);
  }

  return true;
}

bool queryVoltage()
{
  String r;
  if (!elmCmd("ATRV", r, 400)) return false;
  float v = r.toFloat();
  if (v < 5 || v > 20) return false;
  portENTER_CRITICAL(&obdMux);
  obd.volt = v;
  portEXIT_CRITICAL(&obdMux);
  JsonDocument d;
  d["k"] = "O"; d["t"] = millis(); d["v"] = v;
  emitJson(d);
  return true;
}

// ---- DTCs, freeze frame, Mode 06 -------------------------------------------
int readDtcs(const char* mode, JsonArray arr)
{
  String r;
  if (!elmCmd(mode, r, 2500)) return -1;
  if (r.indexOf("NODATA") >= 0) return 0;
  if (!elmReplyOk(r)) return -1;
  String h = elmJoin(r);
  String want = String("4") + mode[1];       // "43" or "47"
  int i = h.indexOf(want);
  if (i < 0) return 0;
  i += 2;
  // CAN replies carry a DTC count byte after the mode byte
  int count = hexByte(h, i);
  if (count < 0) return 0;
  i += 2;
  int n = 0;
  for (int k = 0; k < count && i + 4 <= (int)h.length(); k++, i += 4)
  {
    int b0 = hexByte(h, i), b1 = hexByte(h, i + 2);
    if (b0 <= 0 && b1 <= 0) continue;
    char code[6];
    snprintf(code, sizeof(code), "%c%d%X%02X", "PCBU"[b0 >> 6], (b0 >> 4) & 3, b0 & 0xF, b1);
    arr.add(code);
    n++;
  }

  return n;
}

void readFreezeFrame()
{
  static const uint8_t ff[] = {0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x11};
  JsonDocument d;
  d["k"] = "S"; d["type"] = "FREEZE_FRAME"; d["t"] = millis();
  String r;
  if (elmCmd("020200", r, 1500) && elmReplyOk(r))
  {
    String h = elmJoin(r);
    int i = h.indexOf("4202");
    if (i >= 0)
    {
      int b0 = hexByte(h, i + 6), b1 = hexByte(h, i + 8);
      if (b0 > 0 || b1 > 0)
      {
        char code[6];
        snprintf(code, sizeof(code), "%c%d%X%02X", "PCBU"[b0 >> 6], (b0 >> 4) & 3, b0 & 0xF, b1);
        d["dtc"] = code;
      }
    }
  }

  if (!d["dtc"].is<const char*>()) return;     // no freeze frame stored
  for (uint8_t pid : ff)
  {
    if (!pidSupported(pid)) continue;
    char cmd[8];
    sprintf(cmd, "02%02X00", pid);
    if (!elmCmd(cmd, r, 1000) || !elmReplyOk(r)) continue;
    String h = elmJoin(r);
    char hdr[5];
    sprintf(hdr, "42%02X", pid);
    int i = h.indexOf(hdr);
    if (i < 0) continue;
    int b[4] = {0};
    for (int k = 0; k < pidLen(pid); k++) b[k] = hexByte(h, i + 6 + k * 2);
    d[pidKey(pid)] = roundf(decodePid(pid, b) * 10) / 10;
  }

  emitJson(d);
}

void readMode06()
{
  if (!((mode06MaskA0 >> (31 - (0xA2 - 0xA1))) & 1)) return;   // A2 not supported
  JsonDocument d;
  d["k"] = "S"; d["type"] = "MISFIRE"; d["t"] = millis();
  JsonArray cyl = d["cyl"].to<JsonArray>();
  for (int c = 0; c < 4; c++)
  {
    char cmd[8];
    sprintf(cmd, "06%02X", 0xA2 + c);
    String r;
    JsonObject o = cyl.add<JsonObject>();
    o["n"] = c + 1;
    if (!elmCmd(cmd, r, 1200) || !elmReplyOk(r)) continue;
    String h = elmJoin(r);
    int i = h.indexOf("46");
    if (i < 0) continue;
    i += 2;
    // Records: MID TID UASID VAL(2) MIN(2) MAX(2)
  while (i + 18 <= (int)h.length())
    {
      int tid = hexByte(h, i + 2);
      int val = hexByte(h, i + 6) * 256 + hexByte(h, i + 8);
      if (tid == 0x0B) o["ewma"] = val;      // EWMA of last 10 driving cycles
      if (tid == 0x0C) o["cur"] = val;       // last/current driving cycle
      i += 18;
    }
  }

  emitJson(d);
}

// Pending codes already announced this boot (a flaky ELM link reconnects often;
// each reconnect re-reads codes but must not repeat the spoken announcement).
char announcedDtc[16][6];
int nAnnouncedDtc = 0;

// full = false on reconnects: codes only, no freeze frame / Mode 06 (same drive).
void runEngineDoctor(bool announce, bool full)
{
  JsonDocument d;
  d["k"] = "S"; d["type"] = "DTC"; d["t"] = millis();
  int ns = readDtcs("03", d["stored"].to<JsonArray>());
  int np = readDtcs("07", d["pending"].to<JsonArray>());
  d["ok"] = (ns >= 0 && np >= 0);
  emitJsonCached(d, lastDtc);
  portENTER_CRITICAL(&obdMux);
  obd.dtcStored = max(ns, 0);
  obd.dtcPending = max(np, 0);
  portEXIT_CRITICAL(&obdMux);
  if (announce && np > 0)
  {
    JsonDocument x;
    JsonArray fresh = x["codes"].to<JsonArray>();
    for (JsonVariant c : d["pending"].as<JsonArray>())
    {
      const char* code = c.as<const char*>();
      bool seen = false;
      for (int i = 0; i < nAnnouncedDtc; i++) if (!strcmp(announcedDtc[i], code)) seen = true;
      if (seen) continue;
      fresh.add(code);
      if (nAnnouncedDtc < 16)
      {
        strncpy(announcedDtc[nAnnouncedDtc], code, 5);
        announcedDtc[nAnnouncedDtc][5] = 0;
        nAnnouncedDtc++;
      }
    }
    if (fresh.size() > 0)
      emitEvent("DTC_PENDING", 3, "New pending engine code. Check the dashboard for details.", "soft_bell", 600000, true, &x);
  }

  if (!full) return;
  if (ns > 0 || np > 0) readFreezeFrame();
  readMode06();
}

// ---- Connection, init, discovery ------------------------------------------
bool parseMac(const char* s, uint8_t* mac)
{
  int v[6];
  if (sscanf(s, "%x:%x:%x:%x:%x:%x", &v[0], &v[1], &v[2], &v[3], &v[4], &v[5]) != 6) return false;
  for (int i = 0; i < 6; i++) mac[i] = v[i];
  return true;
}

void emitStatus(const char* s)
{
  JsonDocument d;
  d["k"] = "D"; d["t"] = millis(); d["elm"] = s;
  emitJson(d);
}

// Consecutive failed connects or inits, and when the streak started: a dead
// scanner is logged at tries 1, 3 and 10, then every 20th, not every 2-15 s.
uint32_t elmFailStreak = 0, elmFailSince = 0;

void elmFailed(const char* code, const char* extra = "")
{
  uint32_t n = ++elmFailStreak;
  if (n == 1) elmFailSince = millis();
  noteElmErr(code);
  if (n != 1 && n != 3 && n != 10 && n % 20 != 0) return;
  char detail[48];
  uint32_t s = (millis() - elmFailSince) / 1000;
  if (extra[0]) snprintf(detail, sizeof(detail), "%s; try %lu, %lus", extra, (unsigned long)n, (unsigned long)s);
  else snprintf(detail, sizeof(detail), "try %lu, %lus", (unsigned long)n, (unsigned long)s);
  diagLog(n >= 10 ? LOG_E : LOG_W, code, detail);
}

// Case-insensitive name compare, and names that are probably an ELM327.
bool sameNameCI(const char* a, const char* b)
{
  return a && b && strcasecmp(a, b) == 0;
}

bool looksLikeElm(const char* name)
{
  static const char* keys[] = {"OBD", "ELM", "VLINK", "V-LINK", "VGATE", "ICAR", "KONNWEI", "CAR SCANNER"};
  char up[40];
  size_t i = 0;
  for (; name[i] && i < sizeof(up) - 1; i++) up[i] = toupper((unsigned char)name[i]);
  up[i] = 0;
  for (auto k : keys) if (strstr(up, k)) return true;
  return false;
}

// After an inquiry (connect by name): trace every device seen, remember the
// scanner's address, and pick a likely scanner with another name.
// Returns the failure code to log if the connect failed.
const char* traceScan(bool connected, bool scanOnly = false)
{
  BTScanResults* r = SerialBT.getScanResults();
  int n = r ? r->getCount() : 0;
  btScanAt = millis();
  btScanN = n;
  trace("BT", "scan saw %d device(s)", n);
  int exact = -1, guess = -1, nameless = -1, namelessRssi = -1000;
  for (int i = 0; i < n && i < 20; i++)
  {
    BTAdvertisedDevice* dev = r->getDevice(i);
    if (!dev) continue;
    std::string nm = dev->haveName() ? dev->getName() : std::string();
    String mac = dev->getAddress().toString();
    trace("BT", "  %d: '%s' %s rssi %d cod %06lx", i + 1, nm.empty() ? "(no name)" : nm.c_str(), mac.c_str(),
          dev->haveRSSI() ? (int)dev->getRSSI() : 0, dev->haveCOD() ? (unsigned long)dev->getCOD() : 0UL);
    if (exact < 0 && sameNameCI(nm.c_str(), cfg.elmName)) exact = i;
    else if (guess < 0 && !nm.empty() && looksLikeElm(nm.c_str())) guess = i;
    else if (nm.empty() && !isBadMac(mac.c_str()))
    {
      // The library matches names only from the search itself; an old
      // Bluetooth 2.0 scanner may not send its name there. Keep the strongest
      // nameless device as a candidate; the AT commands confirm it.
      int rs = dev->haveRSSI() ? (int)dev->getRSSI() : -999;
      if (rs > namelessRssi) { namelessRssi = rs; nameless = i; }
    }
  }
  int pick = exact >= 0 ? exact : guess;
  if (pick < 0 && nameless >= 0 && !connected)
  {
    String mac = r->getDevice(nameless)->getAddress().toString();
    strncpy(guessMac, mac.c_str(), sizeof(guessMac) - 1);
    guessMac[sizeof(guessMac) - 1] = 0;
    guessNameless = true;
    snprintf(elmSeen, sizeof(elmSeen), "(no name) %s %d", guessMac, namelessRssi);
    trace("BT", "no '%s' by name; trying the strongest device without a name, %s (rssi %d), next", cfg.elmName, guessMac, namelessRssi);
    return "elm_not_found";
  }
  if (pick < 0)
  {
    elmSeen[0] = 0;
    if (!connected) trace("BT", "no device named '%s'%s", cfg.elmName, n ? " and none looks like a scanner" : "");
    return n == 0 ? "elm_scan_empty" : "elm_not_found";
  }
  BTAdvertisedDevice* dev = r->getDevice(pick);
  std::string nm = dev->getName();
  String mac = dev->getAddress().toString();
  snprintf(elmSeen, sizeof(elmSeen), "%.24s %s %d", nm.c_str(), mac.c_str(), dev->haveRSSI() ? (int)dev->getRSSI() : 0);
  if (connected)
  {
    strncpy(lastConnMac, mac.c_str(), sizeof(lastConnMac) - 1);
    lastConnMac[sizeof(lastConnMac) - 1] = 0;
    return "";
  }
  // Seen but not connected: next time connect by its address (the library's
  // name match is case-sensitive, and a guessed scanner has another name).
  strncpy(guessMac, mac.c_str(), sizeof(guessMac) - 1);
  guessMac[sizeof(guessMac) - 1] = 0;
  guessNameless = false;
  if (pick == guess)
  {
    trace("BT", "no '%s', but '%s' looks like a scanner: trying %s next", cfg.elmName, nm.c_str(), guessMac);
    static bool told = false;
    if (!told)
    {
      told = true;
      char detail[48];
      snprintf(detail, sizeof(detail), "%.24s %s", nm.c_str(), guessMac);
      diagLog(LOG_W, "elm_name_mismatch", detail);
    }
  }
  else if (scanOnly) trace("BT", "found '%s' at %s: connecting", nm.c_str(), guessMac);
  else trace("BT", "'%s' seen at %s but the connect failed: trying its address next", nm.c_str(), guessMac);
  return "elm_connect_failed";
}

portMUX_TYPE scanHitMux = portMUX_INITIALIZER_UNLOCKED;
char scanHitMac[18] = "";
volatile bool scanHitExact = false;

bool fastScanForElm(uint32_t maxMs = 8000)
{
  portENTER_CRITICAL(&scanHitMux);
  scanHitMac[0] = 0;
  scanHitExact = false;
  portEXIT_CRITICAL(&scanHitMux);
  SerialBT.discoverClear();
  if (!SerialBT.discoverAsync([](BTAdvertisedDevice* dev) {
    if (!dev || !dev->haveName()) return;
    std::string nm = dev->getName();
    if (!sameNameCI(nm.c_str(), cfg.elmName)) return;
    String mac = dev->getAddress().toString();
    portENTER_CRITICAL(&scanHitMux);
    if (!scanHitExact)
    {
      strncpy(scanHitMac, mac.c_str(), sizeof(scanHitMac) - 1);
      scanHitMac[sizeof(scanHitMac) - 1] = 0;
      scanHitExact = true;
    }
    portEXIT_CRITICAL(&scanHitMux);
  }, (int)maxMs))
  {
    return false;
  }
  uint32_t t0 = millis();
  while (!scanHitExact && millis() - t0 < maxMs) vTaskDelay(pdMS_TO_TICKS(50));
  SerialBT.discoverAsyncStop();
  vTaskDelay(pdMS_TO_TICKS(150));
  return true;
}

const char* elmPin = "1234";
int authFails = 0;

bool elmConnect()
{
  static uint32_t tries = 0;
  tries++;
  uint8_t mac[6];
  bool ok = false;
  bool forceScan = (macFailStreak >= 3 && (macFailStreak % 4) == 3);
  bool byMac = !forceScan && cfg.elmMac[0] && parseMac(cfg.elmMac, mac);
  // A scanned address is used until every 10th try, which searches by name again.
  bool byScan = !byMac && !forceScan && guessMac[0] && tries % 10 != 0 && parseMac(guessMac, mac);
  lastSdpChan = 0;
  lastUsedChan = 0;
  lastConnMac[0] = 0;
  emitStatus("connecting");
  setPhase(byMac || byScan ? "connect" : "scan");
  authResult = -1;
  const char* failCode = byMac ? "elm_connect_failed" : "elm_not_found";
  bool scanTraced = false;
  uint32_t t0 = millis();
  if (byMac || byScan)
  {
    const char* target = byMac ? cfg.elmMac : guessMac;
    strncpy(lastConnMac, target, sizeof(lastConnMac) - 1);
    lastConnMac[sizeof(lastConnMac) - 1] = 0;
    int useChan = (byMac && cfg.elmChan >= 1 && cfg.elmChan <= 30 && directChanFails == 0) ? cfg.elmChan : 0;
    lastUsedChan = useChan;
    if (useChan > 0)
      trace("BT", "try %lu: connect to %s (%s ch %d), PIN %s", (unsigned long)tries, target,
            byMac ? "elm_mac" : "from scan", useChan, elmPin);
    else
      trace("BT", "try %lu: connect to %s (%s), PIN %s", (unsigned long)tries, target,
            byMac ? "elm_mac" : "from scan", elmPin);
    ok = SerialBT.connect(mac, useChan);
    if (!ok)
    {
      if (useChan > 0) directChanFails++;
      if (byMac) macFailStreak++;
    }
    else
    {
      directChanFails = 0;
    }
  }
  else
  {
    trace("BT", "try %lu: fast scan for '%s' (up to 8 s), PIN %s", (unsigned long)tries, cfg.elmName, elmPin);
    if (fastScanForElm(8000))
    {
      scanTraced = true;
      failCode = traceScan(false, true);
      portENTER_CRITICAL(&scanHitMux);
      bool gotExact = scanHitExact && scanHitMac[0];
      if (gotExact)
      {
        strncpy(guessMac, scanHitMac, sizeof(guessMac) - 1);
        guessMac[sizeof(guessMac) - 1] = 0;
        guessNameless = false;
      }
      portEXIT_CRITICAL(&scanHitMux);
      if (guessMac[0] && parseMac(guessMac, mac))
      {
        byScan = true;
        setPhase("connect");
        strncpy(lastConnMac, guessMac, sizeof(lastConnMac) - 1);
        lastConnMac[sizeof(lastConnMac) - 1] = 0;
        trace("BT", "connect to scanned %s, PIN %s", guessMac, elmPin);
        ok = SerialBT.connect(mac, 0);
      }
    }
    else
    {
      trace("BT", "try %lu: search for '%s' and connect (up to 32 s), PIN %s", (unsigned long)tries, cfg.elmName, elmPin);
      SerialBT.discoverClear();
      ok = SerialBT.connect(String(cfg.elmName));
    }
  }
  int auth = authResult;
  trace("BT", "connect %s after %lu ms%s", ok ? "ok" : "failed", (unsigned long)(millis() - t0),
        auth == 0 ? ", PIN refused" : auth == 1 ? ", PIN accepted" : "");
  lastConnByScan = byScan;
  char failedScanMac[18] = "";
  if (byScan && !ok)
  {
    strncpy(failedScanMac, guessMac, sizeof(failedScanMac) - 1);
    failedScanMac[sizeof(failedScanMac) - 1] = 0;
    rejectGuess("connect failed");
  }
  if (!byMac && !byScan && !scanTraced) failCode = traceScan(ok);

  if (auth == 0)
  {
    authFails++;
    elmPin = strcmp(elmPin, "1234") == 0 ? "0000" : "1234";
    SerialBT.setPin(elmPin);
    trace("BT", "PIN refused (%d time(s)): next try uses %s", authFails, elmPin);
    if (authFails >= 2) failCode = "elm_auth_failed";
  }
  else if (auth == 1) authFails = 0;

  if (!ok)
  {
    emitStatus("connect_failed");
    char detail[40];
    if (!strcmp(failCode, "elm_auth_failed"))
      snprintf(detail, sizeof(detail), "%s", byMac ? cfg.elmMac : failedScanMac[0] ? failedScanMac : guessMac[0] ? guessMac : cfg.elmName);
    else if (byMac) snprintf(detail, sizeof(detail), "%s", cfg.elmMac);
    else if (byScan) snprintf(detail, sizeof(detail), "scanned %s", failedScanMac[0] ? failedScanMac : lastConnMac);
    else snprintf(detail, sizeof(detail), "name %.15s, %d seen", cfg.elmName, btScanN);
    elmFailed(failCode, detail);
    return false;
  }

  emitStatus("connected");
  return true;
}

// Bluetooth stack events (SPP) and pairing results: traced as they happen.
void sppEvent(esp_spp_cb_event_t ev, esp_spp_cb_param_t* p)
{
  switch (ev)
  {
    case ESP_SPP_INIT_EVT: trace("BT", "spp init, status %d", (int)p->init.status); break;
    case ESP_SPP_DISCOVERY_COMP_EVT:
    {
      if (p->disc_comp.status == ESP_SPP_SUCCESS && p->disc_comp.scn_num > 0)
        lastSdpChan = (int)p->disc_comp.scn[0];
      char ch[48] = "";
      size_t len = 0;
      for (int i = 0; i < p->disc_comp.scn_num && len < sizeof(ch) - 8; i++)
        len += snprintf(ch + len, sizeof(ch) - len, " %d", (int)p->disc_comp.scn[i]);
      trace("BT", "sdp done, status %d, %d channel(s):%s", (int)p->disc_comp.status, (int)p->disc_comp.scn_num, ch);
      break;
    }
    case ESP_SPP_CL_INIT_EVT: trace("BT", "spp client init, status %d", (int)p->cl_init.status); break;
    case ESP_SPP_OPEN_EVT: trace("BT", "spp open, status %d", (int)p->open.status); break;
    case ESP_SPP_CLOSE_EVT: trace("BT", "spp close, status %d, async %d", (int)p->close.status, (int)p->close.async); break;
    case ESP_SPP_CONG_EVT: trace("BT", "spp congested %d", (int)p->cong.cong); break;
    case ESP_SPP_START_EVT: trace("BT", "spp server start, status %d", (int)p->start.status); break;
    case ESP_SPP_SRV_OPEN_EVT: trace("BT", "spp server open (a device connected to us), status %d", (int)p->srv_open.status); break;
    default: break;
  }
}

// The ECU didn't answer 0100: log the scanner's own words and the port voltage.
void ecuNoReply(const String& reply)
{
  String v;
  elmCmd("ATRV", v, 800);
  char extra[40];
  snprintf(extra, sizeof(extra), "%.18s %.8s", reply.length() ? reply.c_str() : "no reply", v.c_str());
  elmFailed("ecu_no_reply", extra);
}

uint32_t parseBitmap(const String& r, const char* hdr)
{
  String h = elmJoin(r);
  int i = h.indexOf(hdr);
  if (i < 0) return 0;
  uint32_t m = 0;
  for (int k = 0; k < 4; k++)
  {
    int b = hexByte(h, i + 4 + k * 2);
    if (b < 0) return 0;
    m = (m << 8) | b;
  }

  return m;
}

bool discoveryDone = false;      // full discovery + speed tests done this boot
uint32_t elmReconnects = 0;      // successful connections after the first

bool elmInit()
{
  String r;
  vTaskDelay(pdMS_TO_TICKS(200));
  while (SerialBT.available()) SerialBT.read();

  bool zOk = elmCmd("ATZ", r, 1800);
  vTaskDelay(pdMS_TO_TICKS(200));
  while (SerialBT.available()) SerialBT.read();
  if (!zOk)
  {
    vTaskDelay(pdMS_TO_TICKS(150));
    zOk = elmCmd("ATWS", r, 1500);
    vTaskDelay(pdMS_TO_TICKS(200));
    while (SerialBT.available()) SerialBT.read();
  }

  bool e0Ok = elmCmd("ATE0", r, 1200);
  if (!e0Ok)
  {
    vTaskDelay(pdMS_TO_TICKS(150));
    e0Ok = elmCmd("ATE0", r, 1200);
  }
  if (!e0Ok && !zOk && !elmCmd("ATI", r, 1200))
  {
    elmFailed("elm_no_at", "ATE0");
    return false;
  }
  vTaskDelay(pdMS_TO_TICKS(20));

  const char* optInit[] = {"ATL0", "ATS0", "ATH0", "ATCAF1", "ATAT2"};
  for (auto c : optInit)
  {
    if (!elmCmd(c, r, 500))
    {
      trace("ELM", "optional %s ignored; continuing", c);
      vTaskDelay(pdMS_TO_TICKS(50));
      while (SerialBT.available()) SerialBT.read();
    }
    else
    {
      vTaskDelay(pdMS_TO_TICKS(20));
    }
  }
  elmCmd(cfg.protoKnown ? "ATSP6" : "ATSP0", r, 1200);
  vTaskDelay(pdMS_TO_TICKS(20));

  // Reconnect after a dropout: the ECU and adapter haven't changed, so reuse the
  // discovery and speed-test results from this boot. Only confirm the ECU answers.
  if (discoveryDone)
  {
    if (elmCmd("0100", r, 6000) && elmReplyOk(r) && parseBitmap(r, "4100")) return true;
    emitStatus("ecu_no_reply");
    ecuNoReply(r);
    return false;
  }

  setPhase("discovery");
  JsonDocument d;
  d["k"] = "D"; d["type"] = "DISCOVERY"; d["t"] = millis();
  elmCmd("ATI", r, 800);      d["elm_ver"] = r;
  if (elmCmd("0100", r, 6000) && elmReplyOk(r)) pidMask[0] = parseBitmap(r, "4100");
  if (!pidMask[0])
  {
    emitStatus("ecu_no_reply");
    ecuNoReply(r);
    return false;
  }

  elmCmd("ATDP", r, 800);     d["proto"] = r;
  if (r.indexOf("15765") >= 0 && r.indexOf("11/500") >= 0 && !cfg.protoKnown)
  {
    cfg.protoKnown = 1;
    saveConfig();
  }

  elmCmd("ATRV", r, 800);     d["volt"] = r;
  {
    float volts = r.toFloat();      // "12.4V" -> 12.4
    if (volts > 3 && volts < 11.5)
    {
      char detail[16]; snprintf(detail, sizeof(detail), "%.1f V", volts);
      diagLog(LOG_W, "elm_low_volt", detail);
    }
  }
  if (pidSupported(0x20) && elmCmd("0120", r, 1500)) pidMask[1] = parseBitmap(r, "4120");
  if (pidSupported(0x40) && elmCmd("0140", r, 1500)) pidMask[2] = parseBitmap(r, "4140");
  char hex[12];
  for (int i = 0; i < 3; i++)
  {
    sprintf(hex, "%08lX", (unsigned long)pidMask[i]); d["pids"][i] = hex;
  }

  if (elmCmd("0600", r, 1500) && elmReplyOk(r))
  {
    d["m06"] = elmJoin(r);
    if (elmCmd("06A0", r, 1500) && elmReplyOk(r)) mode06MaskA0 = parseBitmap(r, "46A0");
  }

  d["m06_misfire"] = (bool)((mode06MaskA0 >> 30) & 1);
  portENTER_CRITICAL(&obdMux); obd.hasMaf = pidSupported(0x10); portEXIT_CRITICAL(&obdMux);
  d["maf"] = obd.hasMaf;

  // Speed tests: plain vs response-count suffix vs multi-PID
  uint32_t t0 = millis(); int okPlain = 0;
  for (int i = 0; i < 3; i++) if (elmCmd("010C", r, 500) && elmReplyOk(r)) okPlain++;
  uint32_t tPlain = millis() - t0;
  t0 = millis(); int okSfx = 0;
  for (int i = 0; i < 3; i++)
  {
    if (elmCmd("010C1", r, 500) && elmReplyOk(r) && r.indexOf("410C") >= 0) okSfx++;
    else break;
  }
  uint32_t tSfx = millis() - t0;
  useCountSuffix = (okSfx == 3 && tSfx < tPlain);
  float v[8]; uint8_t p[8];
  useMulti = elmCmd(useCountSuffix ? "010C0D1104" "1" : "010C0D1104", r, 800) && elmReplyOk(r) &&
  parseMode01(elmJoin(r), v, p, 8) >= 4;
  d["ms_plain5"] = (tPlain * 5 + 1) / 3;
  d["ms_suffix5"] = okSfx == 3 ? (tSfx * 5 + 1) / 3 : tSfx;
  d["suffix"] = useCountSuffix; d["multi"] = useMulti;
  emitJsonCached(d, lastDiscovery);
  discoveryDone = true;
  return true;
}

void obdTask(void*)
{
  setPhase("bt_start");
  SerialBT.register_callback(sppEvent);
  SerialBT.onAuthComplete([](boolean ok) {
    authResult = ok ? 1 : 0;
    trace("BT", "pairing %s", ok ? "accepted" : "refused (PIN or bond)");
  });
  bool btOk = SerialBT.begin("AmazeCoPilot", true);     // master mode
  SerialBT.setPin(elmPin);
  trace("BT", "begin (master) %s, own address %s, free heap %u", btOk ? "ok" : "FAILED",
        SerialBT.getBtAddressString().c_str(), (unsigned)ESP.getFreeHeap());
  uint32_t backoff = 2000;
  for (;;)
  {
    if (!SerialBT.connected(10) && !elmConnect())
    {
      portENTER_CRITICAL(&obdMux); obd.connected = false; portEXIT_CRITICAL(&obdMux);
      setPhase("backoff");
      trace("OBD", "next try in %lu s", (unsigned long)(backoff / 1000));
      vTaskDelay(pdMS_TO_TICKS(backoff));
      backoff = min<uint32_t>(backoff * 2, 15000);
      continue;
    }

    backoff = 2000;
    setPhase("init");
    elmVerbose = true;
    elmSessFails = 0;
    if (!elmInit())
    {
      trace("OBD", "init failed: disconnecting, retry in 3 s");
      if (lastConnByScan) rejectGuess("no reply to AT commands");
      SerialBT.disconnect(); vTaskDelay(pdMS_TO_TICKS(3000)); continue;
    }

    macFailStreak = 0;
    directChanFails = 0;
    {
      int learnedChan = lastSdpChan > 0 ? lastSdpChan : lastUsedChan;
      bool changed = false;
      if (lastConnMac[0] && strcasecmp(lastConnMac, cfg.elmMac) != 0)
      {
        strncpy(cfg.elmMac, lastConnMac, sizeof(cfg.elmMac) - 1);
        cfg.elmMac[sizeof(cfg.elmMac) - 1] = 0;
        changed = true;
      }
      if (learnedChan >= 1 && learnedChan <= 30 && learnedChan != cfg.elmChan)
      {
        cfg.elmChan = learnedChan;
        changed = true;
      }
      if (changed)
      {
        saveConfig();
        trace("BT", "saved scanner %s ch %d for fast connect", cfg.elmMac, cfg.elmChan);
      }
    }

    static bool firstSession = true;
    if (!firstSession) elmReconnects++;
    {
      char detail[48] = "";
      if (elmFailStreak) snprintf(detail, sizeof(detail), "after %lu failed tries, %lus",
                                  (unsigned long)elmFailStreak, (unsigned long)((millis() - elmFailSince) / 1000));
      diagLog(LOG_I, "elm_ok", detail);
      elmFailStreak = 0;
    }
    portENTER_CRITICAL(&obdMux); obd.connected = true; portEXIT_CRITICAL(&obdMux);
    setPhase("run");
    elmVerbose = false;
    bool needInitialDoctor = true, didFirstFast = false;
    uint32_t sumAt = millis(), sumReq = obdReq, sumFail = obdFail;

    // Two-lane scheduler
    static const uint8_t fastAll[] = {0x0C, 0x0D, 0x11, 0x04, 0x0B};
    uint8_t fast[5]; int nFast = 0;
    for (uint8_t pid : fastAll) if (pidSupported(pid)) fast[nFast++] = pid;
    struct Slow
    {
      uint8_t pid; uint32_t every; uint32_t last;
    };
    Slow slow[] = {{0x05, 1000, 0}, {0xFF, 1000, 0}, {0x0F, 2000, 0}, {0x03, 2000, 0},
    {0x06, 3000, 0}, {0x07, 3000, 0}, {0x10, 0, 0}, {0x33, 60000, 0}};
    if (obd.hasMaf) slow[6].every = 1;           // MAF goes in the fast lane below
    int fails = 0, fastCount = 0, singleIdx = 0;
    uint32_t rateT0 = millis();

  while (SerialBT.connected(0) && fails < 8)
    {
      if (millis() - sumAt >= 30000)
      {
        char last[25];
        portENTER_CRITICAL(&elmInfoMux); memcpy(last, elmLastReply, sizeof(last)); portEXIT_CRITICAL(&elmInfoMux);
        trace("ELM", "30 s: %lu requests, %lu failed, %.1f Hz fast lane, last reply %s",
              (unsigned long)(obdReq - sumReq), (unsigned long)(obdFail - sumFail), obdSnapshot().fastHz, last);
        sumAt = millis(); sumReq = obdReq; sumFail = obdFail;
      }

      if (reqClearDtc)
      {
        elmVerbose = true;
        reqClearDtc = false;
        readFreezeFrame();                       // keep the evidence first
        String r;
        bool ok = elmCmd("04", r, 3000) && elmReplyOk(r);
        emitEvent("DTC_CLEARED", 3, ok ? "Engine codes cleared." : "Could not clear engine codes.", "", 0);
        reqReadDtc = true;
      }

      if (reqReadDtc)
      {
        elmVerbose = true;
        reqReadDtc = false; runEngineDoctor(false, true);
      }
      if (needInitialDoctor && didFirstFast)
      {
        needInitialDoctor = false;
        setPhase("doctor");
        elmVerbose = true;
        runEngineDoctor(true, firstSession);
        firstSession = false;
        setPhase("run");
        rateT0 = millis();
        fastCount = 0;
      }
      elmVerbose = false;

      // Fast lane
      bool ok;
      if (useMulti)
      {
        uint8_t req[6]; int n = 0;
        for (int i = 0; i < nFast; i++) req[n++] = fast[i];
        if (obd.hasMaf && n < 6) req[n++] = 0x10;
        ok = queryPids(req, n, true);
      }
    else
      {
        // Without multi-PID, RPM + speed every cycle, others in rotation
        static const uint8_t core[] = {0x0C, 0x0D};
        ok = queryPids(&core[0], 1, false) && queryPids(&core[1], 1, true);
        if (nFast > 2)
        {
          uint8_t extra = fast[2 + (singleIdx++ % (nFast - 2))];
          queryPids(&extra, 1, false);
        }
        if (obd.hasMaf)
        {
          uint8_t m = 0x10; queryPids(&m, 1, false);
        }
      }

      fails = ok ? 0 : fails + 1;
      if (ok && ++fastCount >= 20)
      {
        float hz = fastCount * 1000.0f / (millis() - rateT0);
        portENTER_CRITICAL(&obdMux); obd.fastHz = hz; portEXIT_CRITICAL(&obdMux);
        fastCount = 0; rateT0 = millis();
      }

      // Slow lane: run the most overdue item (at most one per fast cycle)
      uint32_t now = millis();
      int pick = -1; uint32_t worst = 0;
      for (int i = 0; i < 8; i++)
      {
        if (slow[i].every <= 1) continue;
        if (slow[i].pid != 0xFF && !pidSupported(slow[i].pid)) continue;
        uint32_t late = now - slow[i].last;
        if (late >= slow[i].every && late - slow[i].every >= worst)
        {
          worst = late - slow[i].every; pick = i;
        }
      }

      if (pick >= 0)
      {
        slow[pick].last = now;
        if (slow[pick].pid == 0xFF) queryVoltage();
      else queryPids(&slow[pick].pid, 1, false);
      }
      didFirstFast = true;
    }

    portENTER_CRITICAL(&obdMux); obd.connected = false; portEXIT_CRITICAL(&obdMux);
    setPhase("lost");
    trace("OBD", "session ended: bt %s, %d failed requests in a row", SerialBT.connected(0) ? "up" : "down", fails);
    emitStatus("lost");
    {
      char detail[32];
      snprintf(detail, sizeof(detail), "%lu failed requests", (unsigned long)fails);
      diagLog(LOG_W, fails >= 8 ? "elm_lost_silent" : "elm_lost_bt", fails >= 8 ? detail : "");
    }
    SerialBT.disconnect();
    vTaskDelay(pdMS_TO_TICKS(1000));
  }
}

// =============================================================================
// MPU-6050 (200 Hz FIFO)
// =============================================================================
bool mpuOk = false;
uint32_t i2cErrors = 0, imuOverflows = 0;
uint32_t i2cRecoveries = 0;        // I2C driver restarts after a stuck-bus streak
int oledDimState = -1;             // cached OLED dim state (-1 unknown)
TaskHandle_t obdHandle = nullptr;
esp_reset_reason_t bootReset = ESP_RST_UNKNOWN;
int oledInit(bool splash);         // fwd: (re)initialise the display

bool i2cWrite(uint8_t addr, uint8_t reg, uint8_t val)
{
  Wire.beginTransmission(addr);
  Wire.write(reg); Wire.write(val);
  return Wire.endTransmission() == 0;
}

bool i2cRead(uint8_t addr, uint8_t reg, uint8_t* buf, uint8_t n)
{
  Wire.beginTransmission(addr);
  Wire.write(reg);
  if (Wire.endTransmission(false) != 0) return false;
  if (Wire.requestFrom((uint16_t)addr, n, true) != n) return false;
  for (int i = 0; i < n; i++) buf[i] = Wire.read();
  return true;
}

bool mpuInit()
{
  bool ok = i2cWrite(MPU_ADDR, 0x6B, 0x80);          // reset
  delay(100);
  ok = i2cWrite(MPU_ADDR, 0x6B, 0x01);               // wake, PLL on gyro X
  ok &= i2cWrite(MPU_ADDR, 0x1A, 0x03);              // DLPF 44 Hz → 1 kHz internal
  ok &= i2cWrite(MPU_ADDR, 0x19, 4);                 // 1 kHz / (1+4) = 200 Hz
  ok &= i2cWrite(MPU_ADDR, 0x1B, 0x08);              // gyro ±500 dps (65.5 LSB/dps)
  ok &= i2cWrite(MPU_ADDR, 0x1C, 0x08);              // accel ±4 g (8192 LSB/g)
  ok &= i2cWrite(MPU_ADDR, 0x6A, 0x04);              // FIFO reset
  ok &= i2cWrite(MPU_ADDR, 0x6A, 0x40);              // FIFO enable
  ok &= i2cWrite(MPU_ADDR, 0x23, 0x78);              // accel + gyro xyz into FIFO
  return ok;
}

// Body-frame sample in g and deg/s
struct Imu
{
  uint32_t t; float fwd, left, up, rollRate, pitchRate, yawRate;
};

float pickAxis(int code, const float* v)
{
  float s = (code % 2) ? -1.0f : 1.0f;
  return s * v[code / 2];
}

// Called for every 200 Hz sample — defined after the detectors
void onImu(const Imu& s);

// True if a device acknowledges its address (one short transaction).
bool i2cProbe(uint8_t addr)
{
  Wire.beginTransmission(addr);
  return Wire.endTransmission() == 0;
}

// SDA held low with no transaction running = a device is stuck mid-byte, or an
// unpowered module's input clamps are pulling the bus down.
bool i2cBusStuck()
{
  for (int i = 0; i < 3; i++)
  {
    if (digitalRead(PIN_SDA) == HIGH) return false;
    delayMicroseconds(10);
  }
  return true;
}

// Standard I2C bus clear: clock SCL up to 9 times until the stuck slave
// releases SDA, then send a STOP. Runs with the I2C driver detached.
void i2cBusClear()
{
  Wire.end();
  pinMode(PIN_SDA, INPUT_PULLUP);
  pinMode(PIN_SCL, OUTPUT_OPEN_DRAIN);
  digitalWrite(PIN_SCL, HIGH);
  delayMicroseconds(10);
  for (int i = 0; i < 9 && digitalRead(PIN_SDA) == LOW; i++)
  {
    digitalWrite(PIN_SCL, LOW);  delayMicroseconds(10);
    digitalWrite(PIN_SCL, HIGH); delayMicroseconds(10);
  }
  pinMode(PIN_SDA, OUTPUT_OPEN_DRAIN);   // STOP: SDA low → high while SCL high
  digitalWrite(PIN_SDA, LOW);  delayMicroseconds(10);
  digitalWrite(PIN_SCL, HIGH); delayMicroseconds(10);
  digitalWrite(PIN_SDA, HIGH); delayMicroseconds(10);
  pinMode(PIN_SDA, INPUT);
  pinMode(PIN_SCL, INPUT);
}

uint32_t mpuNextTry = 0, mpuBackoff = 1000;   // re-detection schedule while the MPU is absent
uint32_t lastImuSampleMs = 0;                  // millis() of the last IMU sample processed
bool oledNeedsInit = false;                    // set after a bus restart; drawOled re-inits

// Restart the I2C driver after the bus jammed. Devices are re-detected by
// their own paths (MPU: pollImu probe; OLED: drawOled), never by a busy loop.
void i2cRecover()
{
  i2cRecoveries++;
  i2cBusClear();
  Wire.begin(PIN_SDA, PIN_SCL);
  Wire.setClock(100000);
  Wire.setTimeOut(20);
  oledNeedsInit = true;
  mpuOk = false;
  mpuNextTry = millis();          // probe the MPU straight away
  mpuBackoff = 1000;
}

// Called every loop: restart the driver if SDA is jammed, at most every 2 s,
// backing off to 30 s while it stays jammed (e.g. a module lost its power).
void i2cMaintain()
{
  static uint32_t nextRecover = 0, recoverBackoff = 2000;
  if (!i2cBusStuck())
  {
    recoverBackoff = 2000;
    return;
  }
  uint32_t now = millis();
  if ((int32_t)(now - nextRecover) < 0) return;
  i2cRecover();
  nextRecover = now + recoverBackoff;
  recoverBackoff = min<uint32_t>(recoverBackoff * 2, 30000);
}

void pollImu()
{
  static uint32_t lastPoll = 0;
  static uint32_t failStreak = 0;
  uint32_t now0 = millis();
  if (!mpuOk)
  {
    // Absent or unpowered MPU: one cheap address probe, backing off 1 → 30 s.
    // Only a probe that answers pays for mpuInit() (which has a 100 ms reset delay).
    if ((int32_t)(now0 - mpuNextTry) < 0) return;
    if (i2cProbe(MPU_ADDR) && mpuInit())
    {
      mpuOk = true;
      mpuBackoff = 1000;
      failStreak = 0;
    }
    else
    {
      mpuNextTry = now0 + mpuBackoff;
      mpuBackoff = min<uint32_t>(mpuBackoff * 2, 30000);
      return;
    }
  }
  if (now0 - lastPoll < 20) return;   // FIFO holds 425 ms of data; gating loses nothing
  lastPoll = now0;
  uint8_t c[2];
  if (!i2cRead(MPU_ADDR, 0x72, c, 2))
  {
    i2cErrors++;
    if (++failStreak >= 10)
    {
      // 10 failures in a row: MPU gone or bus jammed. i2cMaintain() handles a
      // jammed bus; here the MPU just goes back to probe-and-backoff.
      failStreak = 0;
      mpuOk = false;
      mpuNextTry = now0;
      mpuBackoff = 1000;
    }
    return;
  }
  failStreak = 0;

  uint16_t count = (c[0] << 8) | c[1];
  if (count >= 1008)
  { // overflow → reset FIFO
    imuOverflows++;
    i2cWrite(MPU_ADDR, 0x6A, 0x44);
    return;
  }

  uint16_t samples = count / 12;
  static uint32_t tLast = 0;
  uint32_t now = millis();
  if (tLast == 0 || now - tLast > 500) tLast = now - samples * 5;
  while (samples > 0)
  {
    uint8_t take = min<uint16_t>(samples, 10);         // ≤120 bytes per I2C read
    uint8_t buf[120];
    if (!i2cRead(MPU_ADDR, 0x74, buf, take * 12))
    {
      i2cErrors++;
      if (++failStreak >= 10)
      {
        failStreak = 0;
        mpuOk = false;
        mpuNextTry = now;
        mpuBackoff = 1000;
      }
      return;
    }

    for (int k = 0; k < take; k++)
    {
      int16_t r[6];
      for (int j = 0; j < 6; j++) r[j] = (int16_t)((buf[k * 12 + j * 2] << 8) | buf[k * 12 + j * 2 + 1]);
      tLast += 5;
      if (cfg.imuOut != 0)
      {
        char line[64];
        snprintf(line, sizeof(line), "I,%lu,%d,%d,%d,%d,%d,%d", (unsigned long)tLast, r[0], r[1], r[2], r[3], r[4], r[5]);
        emitLine(line);
      }
      float a[3] = {r[0] / 8192.0f, r[1] / 8192.0f, r[2] / 8192.0f};
      float g[3] = {r[3] / 65.5f, r[4] / 65.5f, r[5] / 65.5f};
      Imu s;
      s.t = tLast;
      s.fwd = pickAxis(cfg.axisFwd, a);
      s.left = pickAxis(cfg.axisLeft, a);
      s.up = pickAxis(cfg.axisUp, a);
      s.rollRate = pickAxis(cfg.axisFwd, g);
      s.pitchRate = pickAxis(cfg.axisLeft, g);
      s.yawRate = pickAxis(cfg.axisUp, g);
      onImu(s);
    }

    samples -= take;
  }
}

// =============================================================================
// Optional peripherals: INA226, DS18B20, handbrake, CAN sniffer
// =============================================================================
bool inaOk = false;
float inaVolt = NAN;
bool inaLeadOff = false;      // module answers but its 12 V lead reads ~0 V
bool inaProbe()
{
  uint8_t id[2];
  if (!i2cRead(INA_ADDR, 0xFE, id, 2) || ((id[0] << 8) | id[1]) != 0x5449) return false;
  Wire.beginTransmission(INA_ADDR);
  Wire.write(0x00); Wire.write(0x40); Wire.write(0x06);   // avg 1, 140 µs, bus-only continuous
  return Wire.endTransmission() == 0;
}

// Crank capture state (file scope so it can be reset when the INA226 drops out)
bool inaCranking = false;
float inaVMin = 99;
uint32_t inaCrankStart = 0;

void pollIna()
{
  static uint32_t last = 0, nextProbe = 0;
  static int failStreak = 0;
  uint32_t now = millis();
  if (!inaOk)
  {
    // Absent or unplugged module: re-probe every 5 s (re-applies its config).
    if ((int32_t)(now - nextProbe) < 0) return;
    nextProbe = now + 5000;
    if (!i2cProbe(INA_ADDR) || !inaProbe()) return;
    inaOk = true;
    failStreak = 0;
  }
  // 100 Hz for the first 20 s after boot (cranking window) or when sagging, else 2 Hz
  uint32_t period = (now < 20000 || inaVolt < 12.0f) ? 10 : 500;
  if (now - last < period) return;
  last = now;
  uint8_t b[2];
  if (!i2cRead(INA_ADDR, 0x02, b, 2))
  {
    i2cErrors++;
    if (++failStreak >= 3)
    {
      // Gone: no stale voltage on the OLED or in the charging alarms
      inaOk = false;
      inaVolt = NAN;
      inaCranking = false;
      nextProbe = now + 5000;
    }
    return;
  }
  failStreak = 0;

  inaVolt = ((b[0] << 8) | b[1]) * 0.00125f;

  // Crank capture: dip below 11.0 V, then recovery above 12.5 V
  if (!inaCranking && inaVolt < 11.0f)
  {
    inaCranking = true; inaVMin = inaVolt; inaCrankStart = now;
  }

  if (inaCranking)
  {
    inaVMin = min(inaVMin, inaVolt);
    if (inaVolt > 12.5f && now - inaCrankStart > 200)
    {
      inaCranking = false;
      // A real crank lasts a few seconds and never dips below ~6 V. Anything
      // else is the 12 V lead coming loose and back: no event.
      uint32_t ms = now - inaCrankStart;
      if (ms > 5000 || inaVMin < 6.0f) return;
      JsonDocument x;
      x["vmin"] = roundf(inaVMin * 100) / 100;
      x["ms"] = ms;
      bool weak = inaVMin < 9.5f;
      emitEvent(weak ? "BATTERY_WEAK" : "CRANK", 3,
      weak ? "Battery dipped below 9.5 volts while cranking. Have it tested." : "",
      weak ? "soft_bell" : "", 0, weak, &x);
    }
  }
}

// Battery voltage for display and alarms: the INA226 when it reads plausibly,
// else the ELM327's ATRV. Below 5 V while the ELM sees >11 V means the INA's
// 12 V lead is off, so it is ignored (and reported in DIAG).
float battVolt(const ObdState& o)
{
  inaLeadOff = inaOk && !isnan(inaVolt) && inaVolt < 5.0f && !isnan(o.volt) && o.volt > 11.0f;
  if (inaOk && !isnan(inaVolt) && !inaLeadOff) return inaVolt;
  return o.volt;
}

OneWire oneWire(PIN_ONEWIRE);
DallasTemperature ds(&oneWire);
static const int DS_MAX = 4;
static const char* DS_ROLES[3] = {"vent", "outside", "cabin"};
int dsCount = 0;
DeviceAddress dsAddr[DS_MAX];
float dsLast[DS_MAX] = {NAN, NAN, NAN, NAN};
int dsRoleIdx[3] = {-1, -1, -1};      // role → index in dsAddr
float ventC = NAN, outsideC = NAN, cabinC = NAN;

bool romEmpty(const uint8_t* a)
{
  for (int i = 0; i < 8; i++)
  {
    if (a[i]) return false;
  }
  return true;
}

// Map saved role addresses to the probes found on the bus. Roles never
// assigned fall back to bus order (0 vent, 1 outside, 2 cabin).
void dsResolveRoles()
{
  bool used[DS_MAX] = {false, false, false, false};
  for (int r = 0; r < 3; r++)
  {
    dsRoleIdx[r] = -1;
    if (romEmpty(cfg.dsRole[r])) continue;
    for (int i = 0; i < dsCount; i++)
    if (!memcmp(cfg.dsRole[r], dsAddr[i], 8))
    {
      dsRoleIdx[r] = i; used[i] = true;
    }
  }

  for (int r = 0; r < 3; r++)
  {
    if (dsRoleIdx[r] >= 0 || !romEmpty(cfg.dsRole[r])) continue;
    for (int i = 0; i < dsCount; i++) if (!used[i])
    {
      dsRoleIdx[r] = i; used[i] = true; break;
    }
  }
}

void dsList()
{
  JsonDocument d;
  d["k"] = "D"; d["type"] = "DS18B20"; d["t"] = millis();
  JsonArray a = d["probes"].to<JsonArray>();
  for (int i = 0; i < dsCount; i++)
  {
    char rom[17];
    for (int k = 0; k < 8; k++) sprintf(rom + k * 2, "%02X", dsAddr[i][k]);
    JsonObject o = a.add<JsonObject>();
    o["idx"] = i; o["rom"] = rom;
    if (!isnan(dsLast[i])) o["c"] = roundf(dsLast[i] * 10) / 10;
    for (int r = 0; r < 3; r++) if (dsRoleIdx[r] == i) o["role"] = DS_ROLES[r];
  }

  emitJson(d);
}

// Re-scan the 1-Wire bus: picks up probes plugged in after boot, or
// replaced/removed ones. Roles stay tied to ROM addresses.
void dsRescan()
{
  DeviceAddress found[DS_MAX];
  ds.begin();
  ds.setWaitForConversion(false);
  int n = min(DS_MAX, (int)ds.getDeviceCount());
  for (int i = 0; i < n; i++) ds.getAddress(found[i], i);
  bool changed = n != dsCount;
  for (int i = 0; i < n && !changed; i++) changed = memcmp(found[i], dsAddr[i], 8) != 0;
  if (changed)
  {
    dsCount = n;
    for (int i = 0; i < n; i++) memcpy(dsAddr[i], found[i], 8);
    for (int i = 0; i < DS_MAX; i++) dsLast[i] = NAN;
    dsResolveRoles();
    dsList();
  }
  if (dsCount) ds.requestTemperatures();
}

void pollDs(float speedKmh)
{
  static uint32_t last = 0, fastSince = 0, lastScan = 0;
  static int outsideMisses = 0;
  uint32_t now = millis();
  if (now - lastScan >= 30000)
  {
    lastScan = now;
    dsRescan();
    return;   // conversion just requested; next 1 Hz tick reads it (last untouched)
  }
  if (dsCount == 0) return;
  if (now - last < 1000) return;
  last = now;
  for (int i = 0; i < dsCount; i++)
  {
    float c = ds.getTempC(dsAddr[i]);
    dsLast[i] = (c > -50 && c < 125 && c != 85.0f) ? c : NAN;   // 85.0 = power-on value
  }

  ds.requestTemperatures();                     // non-blocking; read next second
  float v[3];
  for (int r = 0; r < 3; r++) v[r] = dsRoleIdx[r] >= 0 ? dsLast[dsRoleIdx[r]] : NAN;
  ventC = v[0];
  cabinC = v[2];
  // Outside probe heat-soaks in traffic: update only after 60 s above 30 km/h
  if (speedKmh > 30)
  {
    if (!fastSince) fastSince = now;
  }
  else fastSince = 0;
  if (!isnan(v[1]) && (isnan(outsideC) || (fastSince && now - fastSince > 60000))) outsideC = v[1];
  // Unplugged outside probe: don't keep showing its last reading forever
  outsideMisses = isnan(v[1]) ? outsideMisses + 1 : 0;
  if (outsideMisses >= 10) outsideC = NAN;

  // AC health: while the AC is clearly cooling (vent ≥4 °C below cabin) for 5 min,
  // a healthy Amaze AC delivers well under 14 °C at the centre vent.  TUNE
  static uint32_t coolingSince = 0, weakSince = 0;
  bool cooling = !isnan(ventC) && !isnan(cabinC) && ventC < cabinC - cfg.acDelta;
  if (cooling)
  {
    if (!coolingSince) coolingSince = now;
  }
  else coolingSince = 0;
  bool weak = cooling && now - coolingSince > 300000 && ventC > cfg.acVentMax && cabinC > cfg.acCabinMin;
  if (weak)
  {
    if (!weakSince) weakSince = now;
  }
  else weakSince = 0;
  if (weakSince && now - weakSince > 120000)
  {
    JsonDocument x; x["vent_c"] = ventC; x["cabin_c"] = cabinC;
    emitEvent("AC_WEAK", 3, "AC is not cooling well. Check the refrigerant gas and cabin filter.", "soft_bell", 1800000, true, &x);
  }
}

bool hbFault = false;          // handbrake input judged broken this boot (alarm muted)
bool handbrakeRaw()
{
  return cfg.handbrakeEnabled && digitalRead(PIN_HANDBRAKE) == HIGH;
}
bool handbrakeOn()
{
  return handbrakeRaw() && !hbFault;
}

bool canOk = false;
struct CanId
{
  uint32_t id; uint32_t n; uint8_t len; uint8_t data[8];
};
CanId canIds[64];
int nCanIds = 0;
void canStart()
{
  twai_general_config_t g = TWAI_GENERAL_CONFIG_DEFAULT((gpio_num_t)PIN_CAN_TX, (gpio_num_t)PIN_CAN_RX, TWAI_MODE_LISTEN_ONLY);
  twai_timing_config_t t = TWAI_TIMING_CONFIG_500KBITS();
  twai_filter_config_t f = TWAI_FILTER_CONFIG_ACCEPT_ALL();
  canOk = twai_driver_install(&g, &t, &f) == ESP_OK && twai_start() == ESP_OK;
}

void pollCan()
{
  if (!canOk) return;
  twai_message_t m;
  while (twai_receive(&m, 0) == ESP_OK)
  {
    int i = 0;
  while (i < nCanIds && canIds[i].id != m.identifier) i++;
    if (i == nCanIds)
    {
      if (nCanIds >= 64) continue;
      canIds[nCanIds++] = {m.identifier, 0, 0, {0}};
    }

    canIds[i].n++;
    canIds[i].len = m.data_length_code;
    memcpy(canIds[i].data, m.data, 8);
  }

  static uint32_t last = 0;
  if (millis() - last < 5000) return;
  float dt = (millis() - last) / 1000.0f;
  last = millis();
  JsonDocument d;
  d["k"] = "C"; d["t"] = last;
  JsonArray a = d["ids"].to<JsonArray>();
  for (int i = 0; i < nCanIds && i < 12; i++)
  { // 12 per line keeps lines short
    char hex[17] = {0};
    for (int k = 0; k < canIds[i].len && k < 8; k++) sprintf(hex + k * 2, "%02X", canIds[i].data[k]);
    JsonArray e = a.add<JsonArray>();
    e.add(canIds[i].id); e.add(roundf(canIds[i].n / dt)); e.add(hex);
    canIds[i].n = 0;
  }

  emitJson(d);
}

int oledPage = 0;
uint32_t alertUntil = 0;

// =============================================================================
// Derived signals: grade, gear, forces (core 1)
// =============================================================================
struct Derived
{
  float fxLp = 0;          // forward specific force (g), ~0.5 s low-pass
  float fxFast = 0;        // ~0.1 s low-pass (rollback)
  float fxDelayed = 0;     // fxLp delayed by OBD latency
  float fyLp = 0;          // sideways specific force (g, + = left), ~0.5 s low-pass
  float vdot = 0;          // m/s² from OBD speed (least squares, 2 s)
  float gradeDeg = 0;
  int gear = 0;            // 1..5, -1 = neutral/clutch, 0 = unknown/slow
  int recGear = 0;
  const char* shift = "";
  float forceN = 0;        // tyre force minus resistances ≈ m·fx (aligned)
  float fuelLph = 0, kml = NAN;
  bool fuelCut = false;
  float brakeIdx = 0;
  float rpmRate = 0;
};
Derived dv;

// Delay line for fx (50 Hz)
float fxHist[64];
int fxHistIdx = 0;

// OBD speed history for vdot
struct SpdPt
{
  uint32_t t; float v;
};
SpdPt spdHist[32];
int spdN = 0;

void addSpeed(uint32_t t, float kmh)
{
  if (spdN == 32)
  {
    memmove(spdHist, spdHist + 1, sizeof(SpdPt) * 31); spdN = 31;
  }

  spdHist[spdN++] = {t, kmh / 3.6f};
  // Least-squares slope over the last 2 s
  float st = 0, sv = 0, stt = 0, stv = 0;
  int n = 0;
  for (int i = 0; i < spdN; i++)
  {
    if (t - spdHist[i].t > 2000) continue;
    float x = (spdHist[i].t - t) / 1000.0f;
    st += x; sv += spdHist[i].v; stt += x * x; stv += x * spdHist[i].v; n++;
  }

  float den = n * stt - st * st;
  dv.vdot = (n >= 3 && fabsf(den) > 1e-6f) ? (n * stv - st * sv) / den : 0;
}

int gearFromRatio(float rpm, float kmh, float tol)
{
  if (isnan(rpm) || isnan(kmh) || kmh < 1) return 0;
  float R = rpm / kmh;
  for (int g = 0; g < 5; g++)
  if (R >= cfg.bandLo[g] * (1 - tol) && R <= cfg.bandHi[g] * (1 + tol)) return g + 1;
  return -1;
}

float bandCenter(int gear)
{
  return (cfg.bandLo[gear - 1] + cfg.bandHi[gear - 1]) / 2;
}

// Overall gear ratio from the RPM-per-km/h band:  G = R · 60 · circumference / 1000
float overallRatio(int gear)
{
  return bandCenter(gear) * 60.0f * (2 * PI * cfg.wheelRadius) / 1000.0f;
}

float dragN(float v)
{
  return 0.5f * 1.2f * cfg.cdA * v * v;
}

float rollN()
{
  return cfg.crr * cfg.massKg * G;
}

// =============================================================================
// Phase 4 detectors fed at 200 Hz
// =============================================================================
// Road features (breaker / pothole / scrape) — TUNE on replays
struct RoadDet
{
  float upLp = 1;           // slow LP of vertical (gravity)
  float prevUp = 1;
  float hfEnergy = 0;       // high-frequency energy (scrape)
  bool armed = true;
  uint32_t t1 = 0;
  float p1 = 0, roll1 = 0, pitch1 = 0, hf1 = 0;
  float speedAtHit = 0;
};
RoadDet road;
float curSpeedKmh = NAN;   // physical speed for the IMU detectors; NAN = unknown

void roadDetect(const Imu& s)
{
  road.upLp += (s.up - road.upLp) * 0.005f;            // τ ≈ 1 s at 200 Hz
  float hp = s.up - road.upLp;
  float d = s.up - road.prevUp;
  road.prevUp = s.up;
  road.hfEnergy = road.hfEnergy * 0.9f + d * d;        // ~50 ms window
  if (!(curSpeedKmh >= 3))
  {
    road.t1 = 0; return;
  } // ignore door slams at rest; NAN (OBD stale) also pauses the detector

  float thr = cfg.roadThrBase + cfg.roadThrPerKmh * curSpeedKmh;
  float v = curSpeedKmh / 3.6f;
  uint32_t gap = (uint32_t)(1000.0f * WHEELBASE_M / max(v, 0.5f));

  if (road.t1 == 0)
  {
    if (fabsf(hp) > thr)
    {
      road.t1 = s.t; road.p1 = fabsf(hp);
      road.roll1 = fabsf(s.rollRate); road.pitch1 = fabsf(s.pitchRate);
      road.hf1 = road.hfEnergy; road.speedAtHit = curSpeedKmh;
    }

    return;
  }

  uint32_t dt = s.t - road.t1;
  if (dt < 150)
  { // collect peak of first hit
    road.p1 = max(road.p1, fabsf(hp));
    road.roll1 = max(road.roll1, fabsf(s.rollRate));
    road.pitch1 = max(road.pitch1, fabsf(s.pitchRate));
    road.hf1 = max(road.hf1, road.hfEnergy);
    return;
  }

  bool second = dt > gap * 0.7f && dt < gap * 1.3f && fabsf(hp) > thr * 0.7f;
  bool timeout = dt > gap * 1.3f + 100;
  if (!second && !timeout) return;
  const char* type = second ? "BREAKER" : (road.roll1 > 15 && road.roll1 > 1.2f * road.pitch1 ? "POTHOLE" : "BUMP");
  JsonDocument x;
  x["type"] = type;
  x["t_hit"] = road.t1;
  x["peak_g"] = roundf(road.p1 * 100) / 100;
  x["spd"] = road.speedAtHit;
  x["roll_dps"] = roundf(road.roll1);
  x["scrape"] = road.hf1 > cfg.scrapeThr;
  emitEvent("ROAD", 3, "", "", 0, false, &x);
  road.t1 = 0;
}

// Hill rollback: stopped on an incline, then forward force drops (rolling back)
struct Rollback
{
  uint32_t stoppedSince = 0; float base = 0; int baseN = 0; uint32_t below = 0;
};
Rollback rb;
float curThr = 0;
void rollbackDetect(const Imu& s)
{
  if (!(curSpeedKmh <= 0.5f))
  {
    rb = Rollback(); return;   // moving, or speed unknown (OBD stale): never arm
  }

  if (!rb.stoppedSince) rb.stoppedSince = s.t;
  if (s.t - rb.stoppedSince < 1000) return;
  if (rb.baseN < 100)
  {
    rb.base += dv.fxFast; rb.baseN++; return;
  } // 0.5 s baseline

  float base = rb.base / rb.baseN;
  if (!(dv.gradeDeg >= 3)) return;                     // flat, or grade unknown
  if (dv.fxFast < base - cfg.rbDropG && curThr < 5)
  {
    if (!rb.below) rb.below = s.t;
    if (s.t - rb.below > (uint32_t)cfg.rbHoldMs)
    {
      emitEvent("HILL_ROLLBACK", 1, "Rolling back!", "radar_beep", 5000);
      rb.below = 0;
    }
  }
  else rb.below = 0;
}

bool imuFresh()
{
  return mpuOk && lastImuSampleMs && millis() - lastImuSampleMs < 250;
}

void onImu(const Imu& s)
{
  // After a gap (MPU unplugged / bus jammed) the filters and detectors hold
  // stale state: re-seed them from the first new sample instead.
  if (!lastImuSampleMs || millis() - lastImuSampleMs > 250)
  {
    dv.fxLp = dv.fxFast = dv.fxDelayed = s.fwd;
    dv.fyLp = s.left;
    for (int i = 0; i < 64; i++) fxHist[i] = s.fwd;
    road.upLp = road.prevUp = s.up;
    road.hfEnergy = 0;
    road.t1 = 0;
    rb = Rollback();
  }
  lastImuSampleMs = millis();
  dv.fxLp += (s.fwd - dv.fxLp) * 0.01f;                // τ ≈ 0.5 s
  dv.fxFast += (s.fwd - dv.fxFast) * 0.05f;            // τ ≈ 0.1 s
  dv.fyLp += (s.left - dv.fyLp) * 0.01f;               // τ ≈ 0.5 s
  static int dec = 0;
  if (++dec >= 4)
  { // 50 Hz delay line
    dec = 0;
    fxHist[fxHistIdx] = dv.fxLp;
    fxHistIdx = (fxHistIdx + 1) % 64;
    int lag = constrain((int)(cfg.obdLatencyMs / 20), 0, 63);
    dv.fxDelayed = fxHist[(fxHistIdx - 1 - lag + 64) % 64];
  }

  roadDetect(s);
  rollbackDetect(s);
}

// =============================================================================
// Calibration state (mount offset, gear bands)
// =============================================================================
bool calMount = false, calGear = false;
double calSumW = 0, calSumD = 0;
float gearSamples[5][64];
int gearN[5] = {0};

// =============================================================================
// Per-fast-sample logic (Phase 2–5), runs when a fresh OBD sample arrives
// =============================================================================
struct ClutchBuf
{
  uint32_t t; float rpm, kmh, F;
};
ClutchBuf cbuf[64];
int cbufN = 0, lockCount = 0, lockGear = 0;
float tripClutchKJ = 0;

struct Trip
{
  float km = 0, fuelL = 0, idleS = 0, engineS = 0, maxEct = 0, cutKm = 0;
  uint32_t lastT = 0;
}
trip;

// Trip continuity across ESP32 restarts (crash, watchdog, brownout, reboot
// command). RTC slow memory keeps its contents through those resets but not
// through a real power-off, so a key cycle still starts a fresh trip.
// Stored as raw bytes: a C++ object here would be re-constructed (zeroed) at boot.
struct RtcSave
{
  uint32_t magic;
  Trip trip;
  float clutchKJ;
  Counters ctr;
  uint32_t crc;
};
RTC_NOINIT_ATTR uint8_t rtcBuf[sizeof(RtcSave)];
static const uint32_t RTC_MAGIC = 0xA3A2E013;
bool tripRestored = false;

uint32_t rtcCrc(const RtcSave& r)
{
  return esp_rom_crc32_le(0, (const uint8_t*)&r, offsetof(RtcSave, crc));
}

void rtcStore()
{
  RtcSave r;
  memset((void*)&r, 0, sizeof(r));        // deterministic padding for the CRC
  r.magic = RTC_MAGIC;
  r.trip = trip;
  r.clutchKJ = tripClutchKJ;
  r.ctr = ctr;
  r.crc = rtcCrc(r);
  memcpy(rtcBuf, &r, sizeof(r));
}

// Restores trip + counters only after a restart that kept RTC memory.
bool rtcRestore(esp_reset_reason_t why)
{
  bool kept = why == ESP_RST_PANIC || why == ESP_RST_INT_WDT || why == ESP_RST_TASK_WDT ||
              why == ESP_RST_WDT || why == ESP_RST_BROWNOUT || why == ESP_RST_SW;
  RtcSave r;
  memcpy((void*)&r, rtcBuf, sizeof(r));
  memset(rtcBuf, 0, sizeof(rtcBuf));      // one-shot: never restore the same snapshot twice
  if (!kept || r.magic != RTC_MAGIC || r.crc != rtcCrc(r)) return false;
  trip = r.trip;
  tripClutchKJ = r.clutchKJ;
  ctr = r.ctr;                             // fresher than NVS (saved every 1 s, NVS every 60 s)
  return true;
}

// Dyno run
struct DynoBin
{
  float kw; int n;
};
DynoBin dyno[8];       // 2500..6500 rpm in 500 rpm bins
bool dynoActive = false;

void clutchMeter(const ObdState& o, uint32_t t)
{
  float kmh = o.speed, rpm = o.rpm;
  // Slip heat needs live IMU force; without it the buffered phase is discarded
  // (the worn-clutch check below uses OBD only and keeps running).
  bool imuOk = imuFresh();
  if (!imuOk) cbufN = 0;
  int gLock = (kmh >= 5) ? gearFromRatio(rpm, kmh, 0.06f) : 0;
  if (gLock > 0)
  {
    if (gLock == lockGear) lockCount++; else
    {
      lockGear = gLock; lockCount = 1;
    }
  }
  else lockCount = 0;

  if (lockCount >= 3 && cbufN > 0)
  { // just locked: settle the slip phase
    float Gr = overallRatio(lockGear);
    float rW = cfg.wheelRadius;
    double e = 0;
    for (int i = 1; i < cbufN; i++)
    {
      float dtS = (cbuf[i].t - cbuf[i - 1].t) / 1000.0f;
      if (dtS <= 0 || dtS > 1.0f) continue;
      float slipRpm = cbuf[i].rpm - cbuf[i].kmh * bandCenter(lockGear);
      if (slipRpm <= 0 || cbuf[i].F <= 0) continue;
      float torque = cbuf[i].F * rW / (Gr * cfg.driveEff);
      e += torque * slipRpm * 2 * PI / 60.0f * dtS;
    }

    float kj = e / 1000.0f;
    if (kj > 0.5f)
    {
      tripClutchKJ += kj;
      ctr.clutchKJ += kj;
      JsonDocument x;
      x["kj"] = roundf(kj * 10) / 10;
      x["gear"] = lockGear;
      x["trip_kj"] = roundf(tripClutchKJ);
      emitEvent("CLUTCH_SLIP", 3, "", "", 0, false, &x);
    }

    cbufN = 0;
  }

  if (lockCount == 0 && imuOk)
  {
    if (kmh < 1 && rpm < 1100)
    {
      cbufN = 0; return;
    } // standing still, nothing to log

    if (cbufN == 64)
    {
      memmove(cbuf, cbuf + 1, sizeof(ClutchBuf) * 63); cbufN = 63;
    }

    float F = cfg.massKg * dv.fxDelayed * G + rollN() + dragN(kmh * cfg.speedCal / 3.6f);
    cbuf[cbufN++] = {t, rpm, kmh, F};
  }

  // Worn clutch: locked gear ≥3, full throttle, ratio creeping above its band
  static int creep = 0;
  if (lockGear >= 3 && o.thr > 80 && kmh >= 20)
  {
    float R = rpm / kmh;
    if (R > cfg.bandHi[lockGear - 1] * 1.03f && R < cfg.bandHi[lockGear - 1] * 1.15f) creep++;
  else creep = 0;
    if (creep >= 3)
    {
      JsonDocument x; x["gear"] = lockGear; x["ratio"] = roundf(R * 10) / 10;
      emitEvent("CLUTCH_WORN", 3, "Clutch may be slipping under full throttle. Get it inspected.", "soft_bell", 600000, true, &x);
      creep = 0;
    }
  }
  else creep = 0;
}

void ghatCoach(const ObdState& o, float dtS)
{
  float v = o.speed * cfg.speedCal / 3.6f;
  // Brake power estimate (throttle closed). Without live IMU force no heat is
  // added — the model only cools — so a frozen braking reading can't build up
  // a false BRAKE_HOT alarm.
  float Fret = imuFresh() ? -cfg.massKg * dv.fxDelayed * G : 0;   // total retarding force
  float Feng = 0;
  if (dv.gear >= 1 && o.thr < 2 && !isnan(o.rpm))
  {
    float Tf = 10 + 0.004f * o.rpm;                       // Nm, motoring friction + pumping (rough)
    Feng = Tf * overallRatio(dv.gear) * cfg.driveEff / cfg.wheelRadius;
  }

  float Fbrake = (o.thr < 2) ? max(0.0f, Fret - dragN(v) - rollN() - Feng) : 0;
  float Pb = Fbrake * v;
  // Lumped thermal model: ΔT above ambient (TUNE k1, k2 with an IR thermometer)
  static float dT = 0;
  const float k1 = cfg.brakeK1, k2 = cfg.brakeK2, c = 0.08f;
  dT += (k1 * Pb - k2 * (1 + c * v) * dT) * dtS;
  dT = max(0.0f, dT);
  dv.brakeIdx = constrain(dT / 300.0f * 100.0f, 0.0f, 100.0f);
  if (dv.brakeIdx >= 80) emitEvent("BRAKE_HOT_80", 1, "Brakes very hot. Pull over safely and let them cool.", "alert_urgent", 120000);
  else if (dv.brakeIdx >= 60) emitEvent("BRAKE_HOT_60", 2, "Brakes getting hot. Use a lower gear.", "double_marimba", 180000);

  // v1 rules: sustained descent, closed throttle, braking, high gear or neutral
  static float descentS = 0;
  static uint32_t brakeTimes[8];
  static int bi = 0;
  descentS = (dv.gradeDeg < -2.3f) ? descentS + dtS : 0;  // −4 % grade
  static bool braking = false;
  if (Fbrake > 300 && !braking)
  {
    brakeTimes[bi++ % 8] = millis(); braking = true;
  }

  if (Fbrake < 100) braking = false;
  int recent = 0;
  for (auto bt : brakeTimes) if (bt && millis() - bt < 60000) recent++;
  if (descentS > 30 && o.thr < 2 && recent >= 3 && (dv.gear == -1 || dv.gear >= 4))
  emitEvent("USE_LOWER_GEAR", 2, "Long descent. Use third gear and let the engine brake.", "double_marimba", 120000);
}

void dynoUpdate(const ObdState& o)
{
  if (!imuFresh())
  {
    dynoActive = false;          // abort the run: its power figures need live IMU force
    return;
  }
  bool cond = o.thr >= 85 && (dv.gear == 2 || dv.gear == 3) && o.rpm >= 2500 && o.rpm < 6500;
  if (cond)
  {
    if (!dynoActive)
    {
      memset(dyno, 0, sizeof(dyno)); dynoActive = true;
    }

    float v = o.speed * cfg.speedCal / 3.6f;
    float kw = v * (cfg.massKg * dv.fxDelayed * G + rollN() + dragN(v)) / 1000.0f;
    int b = (int)((o.rpm - 2500) / 500);
    if (b >= 0 && b < 8 && kw > 0)
    {
      dyno[b].kw += kw; dyno[b].n++;
    }
  }
  else if (dynoActive && o.thr < 70)
  {
    dynoActive = false;
    int bins = 0;
    for (auto& d : dyno) if (d.n) bins++;
    if (bins < 3) return;
    float iatK = (isnan(o.iat) ? 30 : o.iat) + 273.15f;
    float baro = isnan(o.baro) ? 99 : o.baro;
    float cf = sqrtf(iatK / 298.0f) * (99.0f / baro);   // SAE J1349-style correction
    JsonDocument d;
    d["k"] = "S"; d["type"] = "DYNO"; d["t"] = millis(); d["gear"] = dv.gear; d["cf"] = roundf(cf * 1000) / 1000;
    JsonArray a = d["kw_by_500rpm_from_2500"].to<JsonArray>();
    for (auto& b : dyno) a.add(b.n ? roundf(b.kw / b.n * cf * 10) / 10 : 0);
    emitJson(d);
  }
}

void fuelUpdate(const ObdState& o, float dtS)
{
  float airGs = NAN;
  if (o.hasMaf && !isnan(o.maf)) airGs = o.maf;
  else if (!isnan(o.map) && !isnan(o.iat) && !isnan(o.rpm))
  {
    float rho = o.map * 1000.0f / (287.05f * (o.iat + 273.15f));      // kg/m³
    airGs = rho * (DISPLACEMENT_M3 / 2) * (o.rpm / 60.0f) * cfg.ve * 1000.0f;
  }

  // Decel fuel cut: fuel-system status bit 2 (or heuristic if PID 03 unsupported)
  bool cut = !isnan(o.thr) && o.thr < 1 && o.rpm > 1200 &&
  ((o.fuelStatus >= 0) ? (o.fuelStatus & 0x04) : (o.load < 20));
  dv.fuelCut = cut;
  float trim = 1 + ((isnan(o.stft) ? 0 : o.stft) + (isnan(o.ltft) ? 0 : o.ltft)) / 100.0f;
  float fuelGs = (cut || isnan(airGs)) ? 0 : airGs / AFR_STOICH * trim * cfg.fuelCal;
  dv.fuelLph = fuelGs * 3600.0f / FUEL_DENSITY_G_L;
  float kmh = isnan(o.speed) ? 0 : o.speed * cfg.speedCal;
  dv.kml = (dv.fuelLph > 0.05f && kmh > 3) ? kmh / dv.fuelLph : NAN;
  trip.fuelL += dv.fuelLph * dtS / 3600.0f;
  trip.km += kmh * dtS / 3600.0f;
  if (cut) trip.cutKm += kmh * dtS / 3600.0f;
}

// Coaching cues (Phase 2)
void coach(const ObdState& o)
{
  // Lugging: gear ≥3, low RPM, real demand, for 1.2 s
  static uint32_t lugSince = 0;
  float grade = isnan(dv.gradeDeg) ? 0 : dv.gradeDeg;   // unknown grade (IMU stale) → treat as flat
  bool lug = dv.gear >= 3 && o.rpm < 1450 && (o.load > 65 || o.thr > 35 || grade > 3.5f);
  bool gradeKnown = imuFresh();   // eco-upshift must not fire on a guessed-flat grade
  if (lug)
  {
    if (!lugSince) lugSince = millis();
    if (millis() - lugSince > 1200)
    {
      char msg[32];
      snprintf(msg, sizeof(msg), "Downshift to %s", dv.gear == 3 ? "second" : (dv.gear == 4 ? "third" : "fourth"));
      JsonDocument x; x["gear"] = dv.gear; x["rec_gear"] = dv.gear - 1;
      emitEvent("LUG_DOWNSHIFT", 2, msg, "double_marimba", 30000, true, &x);
    }
  }
  else lugSince = 0;

  // Eco upshift: visual only (telemetry fields)
  static uint32_t ecoSince = 0;
  bool eco = gradeKnown && dv.gear >= 1 && dv.gear < 5 && o.rpm > 2350 && o.load < 45 && o.thr < 30 && grade < 2;
  if (eco)
  {
    if (!ecoSince) ecoSince = millis();
  }
  else ecoSince = 0;
  dv.recGear = 0; dv.shift = "";
  if (lug)
  {
    dv.recGear = dv.gear - 1; dv.shift = "DOWN";
  }

  else if (ecoSince && millis() - ecoSince > 2500)
  {
    dv.recGear = dv.gear + 1; dv.shift = "UP";
  }

  // Cold engine
  if (!isnan(o.ect) && o.ect < 50 && o.rpm > 2600)
  emitEvent("COLD_ENGINE_REV", 2, "Engine cold, keep under 2500 RPM", "gentle", 60000);

  // Redline with latency prediction
  float pred = o.rpm + dv.rpmRate * 0.25f;
  if (o.thr > 65 && pred >= cfg.redlineRpm) emitEvent("REDLINE_BEEP", 2, "", "redline_beep", 3000);

  // Handbrake on while moving. A broken Circuit 2 wire also reads "engaged",
  // so after 3 alarms, 60 s more of "engaged" above 20 km/h is treated as a
  // sensor fault: one P2 notice, then this alarm is muted until next boot.
  // (A real dragging handbrake gets three loud alarms first.)
  static uint32_t hbSince = 0, hbLastAlarm = 0, hbLastT = 0, hbFastMs = 0;
  static int hbAlarms = 0;
  uint32_t now = millis();
  uint32_t dtMs = hbLastT ? now - hbLastT : 0;
  hbLastT = now;
  if (handbrakeOn() && o.speed > 3)
  {
    if (!hbSince) hbSince = now;
    if (now - hbSince > 1000 && now - hbLastAlarm >= 5000)
    {
      hbLastAlarm = now;
      hbAlarms++;
      emitEvent("HANDBRAKE_DRIVING", 1, "Handbrake is engaged!", "alert_urgent", 0);
    }
    if (o.speed > 20 && hbAlarms >= 3 && dtMs < 2000) hbFastMs += dtMs;
    if (hbFastMs >= 60000)
    {
      hbFault = true;
      emitEvent("HANDBRAKE_SENSOR_FAULT", 2, "Handbrake sensor reads engaged while driving. Check its wire.", "soft_bell", 0);
    }
  }
  else
  {
    hbSince = 0;
    if (!handbrakeRaw()) { hbFastMs = 0; hbFault = false; }   // wire reads released: sensor works again
  }
}

// Learned radiator-fan check (Phase 2.5), called at 1 Hz
void fanCheck(const ObdState& o)
{
  if (isnan(o.ect)) return;
  static float hist[90];
  static int n = 0;
  if (n == 90)
  {
    memmove(hist, hist + 1, sizeof(float) * 89); n = 89;
  }

  hist[n++] = o.ect;
  float slope = (n >= 60) ? (hist[n - 1] - hist[n - 60]) / 60.0f : 0;     // °C/s over 60 s

  // Learn the idle sawtooth peak
  static float runMax = 0;
  static int peaks = 0;
  if (!(o.speed >= 5) && o.ect >= 85)   // slow, or speed unknown (OBD dropout): still learn
  {
    runMax = max(runMax, o.ect);
    if (runMax - o.ect >= 2 && runMax > 88)
    {
      cfg.fanPeakC = (cfg.fanPeakC == 0) ? runMax : cfg.fanPeakC * 0.9f + runMax * 0.1f;
      if (++peaks % 5 == 0) saveConfig();
      runMax = o.ect;
    }
  }
  else runMax = 0;

  float peak = cfg.fanPeakC > 0 ? cfg.fanPeakC : 97;
  if (o.ect >= 103) emitEvent("COOLANT_OVERHEAT", 1, "Coolant temperature critical. AC off, heater full hot, blower full. Pull over safely.", "alert_urgent", 60000);
  else if (!(o.speed >= 5) && o.ect > peak + 3 && slope > 0.02f)
  emitEvent("FAN_NOT_RUNNING", 1, "Radiator fan may not be running. AC off, heater full hot, blower full.", "alert_urgent", 120000);
  else if (o.speed > 60 && o.ect > peak + 3 && slope > 0.02f)
  emitEvent("OVERHEAT_HIGHWAY", 1, "Engine heating at speed. Pull over safely and switch off.", "alert_urgent", 120000);
}

// Fuel-trim fingerprint, thermostat, voltage, fatigue, counters (1 Hz)
struct TrimAcc
{
  float sum = 0; int n = 0;
};
TrimAcc trimIdle, trimCruise;
void slowLogic(const ObdState& o)
{
  uint32_t now = millis();
  // Trims (only fresh trim samples)
  static uint32_t lastTrimSeq = 0;
  if (o.trimSeq != lastTrimSeq && !isnan(o.stft) && !isnan(o.ltft) && o.ect >= 80)
  {
    lastTrimSeq = o.trimSeq;
    float tot = o.stft + o.ltft;
    if (o.speed == 0 && o.rpm < 1100 && o.thr < 3)
    {
      trimIdle.sum += tot; trimIdle.n++;
    }

    if (o.speed >= 60 && o.speed <= 80 && fabsf(dv.vdot) < 0.3f)
    {
      trimCruise.sum += tot; trimCruise.n++;
    }
  }

  static uint32_t lastTrimEmit = 0;
  if (now - lastTrimEmit > 300000 && (trimIdle.n >= 10 || trimCruise.n >= 10))
  {
    lastTrimEmit = now;
    JsonDocument d;
    d["k"] = "S"; d["type"] = "TRIM"; d["t"] = now;
    if (trimIdle.n)
    {
      d["idle"] = roundf(trimIdle.sum / trimIdle.n * 10) / 10; d["idle_n"] = trimIdle.n;
    }

    if (trimCruise.n)
    {
      d["cruise"] = roundf(trimCruise.sum / trimCruise.n * 10) / 10; d["cruise_n"] = trimCruise.n;
    }

    emitJson(d);
  }

  // Thermostat warm-up time and cold-start counter
  static int warm = 0;              // 0 unknown, 1 timing, 2 done
  static uint32_t warmT0 = 0;
  static float ambAtStart = NAN;
  if (warm == 0 && !isnan(o.ect) && o.rpm > 400)
  {
    if (o.ect < 45)
    {
      warm = 1; warmT0 = now; ctr.coldStarts++;
      ambAtStart = !isnan(outsideC) ? outsideC : o.iat;
    }
  else warm = 2;
  }

  if (warm == 1 && o.ect >= 80)
  {
    warm = 2;
    JsonDocument x; x["sec"] = (now - warmT0) / 1000; x["amb_c"] = ambAtStart;
    emitEvent("WARMUP", 3, "", "", 0, false, &x);
  }

  // Charging voltage (Honda can run 12.6–13.2 V normally: alert only well outside)
  float volt = battVolt(o);
  static uint32_t lowSince = 0, highSince = 0;
  if (o.rpm > 500 && !isnan(volt))
  {
    if (volt < 12.2f)
    {
      if (!lowSince) lowSince = now;
    }
  else lowSince = 0;
    if (volt > 15.0f)
    {
      if (!highSince) highSince = now;
    }
  else highSince = 0;
    if (lowSince && now - lowSince > 60000) emitEvent("CHARGING_LOW", 2, "Battery not charging. Check the alternator belt and battery.", "soft_bell", 600000);
    if (highSince && now - highSince > 5000) emitEvent("CHARGING_HIGH", 2, "Charging voltage too high. Have the alternator checked.", "soft_bell", 600000);
  }

  // Fatigue: 2 h of driving without a 15 min stop, repeat every 30 min
  static uint32_t driveS = 0, stopS = 0, nextAt = 7200;
  if (o.rpm > 400)
  {
    if (o.speed > 0)
    {
      driveS++; stopS = 0;
    }
  else if (++stopS > 900)
    {
      driveS = 0; nextAt = 7200;
    }

    if (driveS >= nextAt)
    {
      emitEvent("BREAK_REMINDER", 3, "You have been driving for two hours. Time for a short break.", "soft_bell", 0); nextAt += 1800;
    }
  }

  // Engine / idle counters
  if (o.rpm > 400)
  {
    ctr.engineSec++; trip.engineS++;
    if (o.speed == 0)
    {
      ctr.idleSec++; trip.idleS++;
    }
  }

  if (!isnan(o.ect)) trip.maxEct = max(trip.maxEct, o.ect);
  static uint32_t lastSave = 0;
  if (now - lastSave > 60000)
  {
    lastSave = now;
    ctr.lastTripKm = trip.km;
    saveCounters();
  }
}

void emitTelemetry(const ObdState& o)
{
  JsonDocument d;
  d["k"] = "T";
  d["t"] = millis();
  d["gear"] = dv.gear;
  if (!isnan(o.speed)) d["spd"] = roundf(o.speed * cfg.speedCal * 10) / 10;   // corrected
  if (dv.recGear) d["rec_gear"] = dv.recGear;
  if (dv.shift[0]) d["shift"] = dv.shift;
  if (!isnan(dv.gradeDeg)) d["grade"] = roundf(dv.gradeDeg * 10) / 10;   // absent while IMU stale
  if (imuFresh()) d["fx"] = roundf(dv.fxDelayed * 1000) / 1000;
  if (imuFresh()) d["fy"] = roundf(dv.fyLp * 1000) / 1000;
  d["vdot"] = roundf(dv.vdot * 100) / 100;
  d["lph"] = roundf(dv.fuelLph * 100) / 100;
  if (!isnan(dv.kml)) d["kml"] = roundf(dv.kml * 10) / 10;
  d["cut"] = dv.fuelCut;
  d["brake_idx"] = roundf(dv.brakeIdx);
  d["trip_km"] = roundf(trip.km * 100) / 100;
  d["trip_l"] = roundf(trip.fuelL * 1000) / 1000;
  d["trip_rs"] = roundf(trip.fuelL * cfg.fuelPrice);
  d["cut_km"] = roundf(trip.cutKm * 100) / 100;
  d["idle_s"] = (uint32_t)trip.idleS;
  d["clutch_kj"] = roundf(tripClutchKJ);
  if (!isnan(ventC)) d["vent_c"] = roundf(ventC * 10) / 10;
  if (!isnan(outsideC)) d["amb_c"] = roundf(outsideC * 10) / 10;
  if (!isnan(cabinC)) d["cabin_c"] = roundf(cabinC * 10) / 10;
  if (inaOk && !isnan(inaVolt) && !inaLeadOff) d["vbat"] = roundf(inaVolt * 100) / 100;
  if (cfg.handbrakeEnabled) { d["hb"] = handbrakeRaw(); d["hb_fault"] = hbFault; }
  d["obd_hz"] = roundf(o.fastHz * 10) / 10;
  d["bt"] = o.connected;
  emitJson(d);
}

void onFastSample(const ObdState& o)
{
  static uint32_t lastT = 0;
  static float lastRpm = NAN;
  uint32_t t = o.tFast;
  float dtS = lastT ? (t - lastT) / 1000.0f : 0;
  if (dtS > 2) dtS = 0;
  lastT = t;
  if (isnan(o.speed) || isnan(o.rpm)) return;
  if (dtS > 0 && !isnan(lastRpm)) dv.rpmRate = dv.rpmRate * 0.5f + 0.5f * (o.rpm - lastRpm) / dtS;
  lastRpm = o.rpm;
  float trueKmh = o.speed * cfg.speedCal;       // physical speed (gear maths keep raw o.speed)
  curSpeedKmh = trueKmh;
  curThr = isnan(o.thr) ? 0 : o.thr;
  addSpeed(t, trueKmh);

  // Grade: arcsin((fx − v̇) / g) − φ_mount. Unknown (NAN) while the IMU is stale.
  bool imuOk = imuFresh();
  float x = dv.fxDelayed - dv.vdot / G;
  dv.gradeDeg = imuOk ? (asinf(constrain(x, -0.5f, 0.5f)) - cfg.phiMountRad) * 180.0f / PI : NAN;
  if (calMount && imuOk && trueKmh > 5 && dtS > 0)
  {
    double ds = trueKmh / 3.6 * dtS;
    calSumW += x * ds; calSumD += ds;
  }

  // Gear (trusted ≥10 km/h)
  int g = (o.speed >= 10) ? gearFromRatio(o.rpm, o.speed, 0.02f) : 0;
  if (g == -1 && o.rpm < 1000) g = -1; else if (g == -1) g = 0;
  dv.gear = g;
  if (calGear && o.speed >= 10 && fabsf(dv.vdot) < 0.3f && o.rpm > 1000)
  {
    float R = o.rpm / o.speed;
    int best = 0; float bd = 1e9;
    for (int i = 0; i < 5; i++)
    {
      float dd = fabsf(R - bandCenter(i + 1)); if (dd < bd)
      {
        bd = dd; best = i;
      }
    }

    if (bd < bandCenter(best + 1) * 0.15f && gearN[best] < 64) gearSamples[best][gearN[best]++] = R;
  }

  coach(o);
  clutchMeter(o, t);
  if (dtS > 0)
  {
    ghatCoach(o, dtS); fuelUpdate(o, dtS);
  }

  dynoUpdate(o);
}

// =============================================================================
// OLED
// =============================================================================
Adafruit_SSD1306 display(128, 64, &Wire, -1);
bool oledOk = false;
char alertText[64] = "";
void oledAlert(const char* txt)
{
  strncpy(alertText, txt, sizeof(alertText) - 1);
  alertUntil = millis() + 3000;
}

// (Re)initialise the SSD1306. The splash shows only at boot; re-inits after a
// reconnect stay silent and the next frame redraws the dashboard.
int oledInit(bool splash)
{
  static bool begun = false;
  oledOk = false;
  if (!i2cProbe(OLED_ADDR)) return 0;
  // First call lets the library start Wire; later calls only resend the init sequence.
  if (!display.begin(SSD1306_SWITCHCAPVCC, OLED_ADDR, true, !begun)) return 0;
  begun = true;
  oledOk = true;
  oledDimState = -1;
  if (splash)
  {
    display.clearDisplay();
    display.setTextSize(1);
    display.setTextColor(SSD1306_WHITE);
    display.setCursor(0, 0);
    display.println(F("Amaze Co-Pilot"));
    display.println(F("Starting..."));
    display.display();
  }
  return 1;
}

const char* resetName(esp_reset_reason_t r)
{
  switch (r)
  {
    case ESP_RST_POWERON: return "POWERON";
    case ESP_RST_SW: return "SW";
    case ESP_RST_PANIC: return "PANIC";
    case ESP_RST_INT_WDT: return "INT_WDT";
    case ESP_RST_TASK_WDT: return "TASK_WDT";
    case ESP_RST_WDT: return "WDT";
    case ESP_RST_DEEPSLEEP: return "DEEPSLEEP";
    case ESP_RST_BROWNOUT: return "BROWNOUT";
    case ESP_RST_SDIO: return "SDIO";
    case ESP_RST_EXT: return "EXT";
    default: return "UNKNOWN";
  }
}

void emitDiag()
{
  JsonDocument d;
  d["k"] = "D"; d["type"] = "DIAG"; d["t"] = millis();
  d["rst"] = (int)bootReset; d["rst_name"] = resetName(bootReset);
  portENTER_CRITICAL(&dropMux); uint32_t dr = droppedLines; portEXIT_CRITICAL(&dropMux);
  d["drop"] = dr;
  d["heap"] = (int)ESP.getFreeHeap();
  d["heap_min"] = (int)ESP.getMinFreeHeap();
  d["heap_max"] = (int)heap_caps_get_largest_free_block(MALLOC_CAP_8BIT);
  d["stk_obd"] = obdHandle ? (int)uxTaskGetStackHighWaterMark(obdHandle) : -1;
  d["stk_loop"] = (int)uxTaskGetStackHighWaterMark(nullptr);
  d["i2c_err"] = i2cErrors; d["i2c_rec"] = i2cRecoveries; d["imu_ovf"] = imuOverflows;
  // Which parts are live right now (disconnect / reconnect testing)
  ObdState o = obdSnapshot();
  d["imu_ok"] = imuFresh();
  d["oled_ok"] = oledOk;
  d["ina_ok"] = inaOk;
  d["ina_lead"] = inaOk ? !inaLeadOff : false;
  d["ds_n"] = dsCount;
  d["obd_age_ms"] = (o.connected && o.tFast) ? (int32_t)(millis() - o.tFast) : -1;
  d["elm_reconn"] = elmReconnects;
  d["hb_fault"] = hbFault;
  d["trip_restored"] = tripRestored;
  // Where the chain stands (head-unit Findings)
  d["up_s"] = millis() / 1000;
  d["obd_phase"] = (const char*)obdPhase;
  d["bt"] = SerialBT.connected(0);
  d["app_alive"] = appAlive();
  d["hb_age_s"] = lastHeartbeat ? (int32_t)((millis() - lastHeartbeat) / 1000) : -1;
  d["cmds_rx"] = (uint32_t)cmdsRx; d["cmds_bad"] = (uint32_t)cmdsBad;
  d["tx_lines"] = (uint32_t)linesOut;
  d["bt_scan"] = btScanN;
  d["bt_scan_age_s"] = btScanAt ? (int32_t)((millis() - btScanAt) / 1000) : -1;
  if (elmSeen[0]) d["elm_seen"] = elmSeen; else d["elm_seen"] = nullptr;
  d["elm_try"] = elmFailStreak;
  d["elm_pin"] = elmPin;
  {
    char last[25], err[20];
    portENTER_CRITICAL(&elmInfoMux);
    memcpy(last, elmLastReply, sizeof(last)); memcpy(err, elmLastErr, sizeof(err));
    portEXIT_CRITICAL(&elmInfoMux);
    d["elm_reply"] = last; d["elm_err"] = err;
  }
  d["obd_req"] = (uint32_t)obdReq; d["obd_fail"] = (uint32_t)obdFail;
  d["obd_hz"] = o.fastHz;
  d["trc_n"] = trcTotal; d["trc_lost"] = trcLost;
  emitJson(d);
}

void drawOled(const ObdState& o)
{
  static uint32_t last = 0, lastReinit = 0;
  if (millis() - last < 500) return;        // 2 Hz: a full frame costs ~95 ms at 100 kHz I2C
  last = millis();

  // Presence check every frame (one short transaction). A missing OLED is skipped
  // instead of having ~33 chunked writes thrown at it; when it answers again it
  // is re-initialised. The init sequence is also resent every 30 s, because an
  // OLED that lost power between two frames still ACKs but shows nothing.
  if (!i2cProbe(OLED_ADDR))
  {
    oledOk = false;
    return;
  }
  if (!oledOk || oledNeedsInit || millis() - lastReinit > 30000)
  {
    lastReinit = millis();
    oledNeedsInit = false;
    if (!oledInit(false)) return;
  }
  {
    int wantDim = cfg.illEnabled && digitalRead(PIN_ILL) == LOW ? 1 : 0;
    if (wantDim != oledDimState) { display.dim(wantDim != 0); oledDimState = wantDim; }
  }
  int sx = (millis() / 60000) % 3 - 1;      // pixel shift against burn-in
  int sy = (millis() / 180000) % 3 - 1;
  display.clearDisplay();
  display.setTextColor(SSD1306_WHITE);
  if (millis() < alertUntil)
  {
    display.setTextSize(1);
    display.setCursor(0 + sx, 0 + sy);
    display.print(F("! "));
    display.print(alertText);
    display.display();
    return;
  }

  char buf[24];
  if (oledPage == 0)
  {
    display.setTextSize(5);
    display.setCursor(2 + sx, 8 + sy);
    if (!o.connected) display.print('-');
  else if (dv.gear == -1) display.print('N');
  else if (dv.gear == 0) display.print('-');
  else display.print(dv.gear);
    if (dv.shift[0])
    {
      display.setTextSize(2);
      display.setCursor(36 + sx, 4 + sy);
      display.print(dv.shift[0] == 'U' ? "^" : "v");
    }

    display.setTextSize(2);
    display.setCursor(56 + sx, 4 + sy);
    if (isnan(o.ect)) display.print("--C"); else
    {
      snprintf(buf, sizeof(buf), "%dC", (int)o.ect); display.print(buf);
    }

    display.setCursor(56 + sx, 26 + sy);
    float volt = battVolt(o);
    if (isnan(volt)) display.print("--.-V"); else
    {
      snprintf(buf, sizeof(buf), "%.1fV", volt); display.print(buf);
    }

    display.setTextSize(1);
    display.setCursor(56 + sx, 50 + sy);
    if (isnan(dv.gradeDeg)) snprintf(buf, sizeof(buf), "--%c %s", 247, dv.fuelCut ? "CUT" : "");
    else snprintf(buf, sizeof(buf), "%+.1f%c %s", dv.gradeDeg, 247, dv.fuelCut ? "CUT" : "");
    display.print(buf);
  }
  else if (oledPage == 1)
  {
    display.setTextSize(1);
    display.setCursor(sx, sy);
    display.printf("Trip %.1f km\n", trip.km);
    display.printf("Fuel %.2f L  Rs%.0f\n", trip.fuelL, trip.fuelL * cfg.fuelPrice);
    if (!isnan(dv.kml)) display.printf("Now %.1f km/L\n", dv.kml); else display.println("Now --");
    display.printf("Clutch %.0f kJ\n", tripClutchKJ);
    display.printf("Brake heat %.0f%%\n", dv.brakeIdx);
    if (!isnan(ventC)) display.printf("Vent%.0f ", ventC);
    if (!isnan(cabinC)) display.printf("Cab%.0f ", cabinC);
    if (!isnan(outsideC)) display.printf("Out%.0f", outsideC);
  }
  else
  {
    display.setTextSize(1);
    display.setCursor(sx, sy);
    display.printf("ELM %s %.1fHz\n", o.connected ? "OK" : "--", o.fastHz);
    display.printf("sfx:%d multi:%d maf:%d\n", useCountSuffix, useMulti, o.hasMaf);
    display.printf("DTC s:%d p:%d\n", o.dtcStored, o.dtcPending);
    display.printf("I2C err:%lu ovf:%lu rec:%lu\n", (unsigned long)i2cErrors, (unsigned long)imuOverflows, (unsigned long)i2cRecoveries);
    display.printf("rst:%s drop:%lu\n", resetName(bootReset), (unsigned long)droppedLines);
    display.printf("INA:%d DS:%d CAN:%d\n", inaOk, dsCount, canOk);
    display.printf("phi %.1f fan %.0fC\n", cfg.phiMountRad * 180 / PI, cfg.fanPeakC);
    display.printf("obd:%.8s %.10s\n", (const char*)obdPhase, lastLogCode[0] ? lastLogCode : "ok");
  }

  display.display();
}

// =============================================================================
// Commands from the head-unit app
// =============================================================================
void emitConfig()
{
  JsonDocument d;
  d["k"] = "D"; d["type"] = "CONFIG"; d["t"] = millis();
  d["mass"] = cfg.massKg; d["ve"] = cfg.ve; d["fuel_cal"] = cfg.fuelCal; d["price"] = cfg.fuelPrice;
  d["latency_ms"] = cfg.obdLatencyMs; d["phi_deg"] = (float)(cfg.phiMountRad * 180 / PI);
  d["axis"][0] = cfg.axisFwd; d["axis"][1] = cfg.axisLeft; d["axis"][2] = cfg.axisUp;
  d["acc_lsb_g"] = 8192; d["gyro_lsb_dps"] = 65.5;
  for (int i = 0; i < 5; i++)
  {
    d["bands"][i][0] = cfg.bandLo[i]; d["bands"][i][1] = cfg.bandHi[i];
  }

  d["fan_peak"] = cfg.fanPeakC; d["hb"] = cfg.handbrakeEnabled;
  d["can"] = cfg.canSniff;
  d["speed_cal"] = cfg.speedCal; d["wheel_r"] = cfg.wheelRadius; d["redline"] = cfg.redlineRpm;
  d["buzzer"] = cfg.buzzerEnabled; d["app_alive"] = appAlive();
  d["ill"] = cfg.illEnabled; d["ill_on"] = cfg.illEnabled && digitalRead(PIN_ILL) == LOW;
  JsonObject th = d["thr"].to<JsonObject>();
  th["road_thr"] = cfg.roadThrBase; th["road_thr_kmh"] = cfg.roadThrPerKmh; th["scrape_thr"] = cfg.scrapeThr;
  th["rb_drop"] = cfg.rbDropG; th["rb_hold_ms"] = cfg.rbHoldMs;
  th["ac_delta"] = cfg.acDelta; th["ac_vent_max"] = cfg.acVentMax; th["ac_cabin_min"] = cfg.acCabinMin;
  th["brake_k1"] = cfg.brakeK1; th["brake_k2"] = cfg.brakeK2; d["elm_mac"] = cfg.elmMac; d["elm_chan"] = cfg.elmChan; d["elm_name"] = cfg.elmName;
  d["ina"] = inaOk; d["ds"] = dsCount; d["mpu"] = mpuOk; d["oled"] = oledOk;
  d["imu_out"] = cfg.imuOut;
  emitJson(d);
}

// Lifetime counters moved out of CONFIG (worst-case CONFIG overflowed 767 chars).
// Emitted right after CONFIG, same triggers.
void emitLifetime()
{
  JsonDocument d;
  d["k"] = "D"; d["type"] = "LIFETIME"; d["t"] = millis();
  d["eng_h"] = ctr.engineSec / 3600.0f; d["idle_h"] = ctr.idleSec / 3600.0f;
  d["cold_starts"] = ctr.coldStarts; d["short_trips"] = ctr.shortTrips;
  d["total_km"] = ctr.totalKm; d["clutch_kj_life"] = ctr.clutchKJ;
  emitJson(d);
}

void emitConfigLifetime()
{
  emitConfig();
  emitLifetime();
}

void handleCommand(const char* line)
{
  JsonDocument d;
  cmdsRx++;
  if (deserializeJson(d, line))
  {
    cmdsBad++;
    trace("APP", "unreadable command: %.48s", line);
    return;
  }
  const char* cmd = d["cmd"] | "";
  if (!strcmp(cmd, "heartbeat")) { lastHeartbeat = millis(); return; }
  trace("APP", "command %s", cmd[0] ? cmd : "(none)");
  if (!strcmp(cmd, "status"))
  {
    emitCachedAgain(lastBoot);
    emitConfigLifetime();
    emitCachedAgain(lastDiscovery);
    emitCachedAgain(lastDtc);
    dsList();
    diagLogReplay();
    traceReplay();
  }
  else if (!strcmp(cmd, "logs")) diagLogReplay();
  else if (!strcmp(cmd, "trace")) traceReplay();
  else if (!strcmp(cmd, "read_dtc")) reqReadDtc = true;
  else if (!strcmp(cmd, "clear_dtc") && (d["confirm"] | false)) reqClearDtc = true;
  else if (!strcmp(cmd, "cal_mount_start"))
  {
    calMount = true; calSumW = calSumD = 0;
  }

  else if (!strcmp(cmd, "cal_mount_stop"))
  {
    calMount = false;
    if (calSumD > 500)
    { // need ≥0.5 km of driving
      cfg.phiMountRad = asinf(constrain((float)(calSumW / calSumD), -0.5f, 0.5f));
      saveConfig();
    }

    emitConfigLifetime();
  }
  else if (!strcmp(cmd, "cal_gear_start"))
  {
    calGear = true; memset(gearN, 0, sizeof(gearN));
  }

  else if (!strcmp(cmd, "cal_gear_stop"))
  {
    calGear = false;
    for (int g = 0; g < 5; g++)
    {
      if (gearN[g] < 10) continue;        // keep defaults for gears not driven
      std::sort(gearSamples[g], gearSamples[g] + gearN[g]);
      float med = gearSamples[g][gearN[g] / 2];
      cfg.bandLo[g] = med * 0.96f; cfg.bandHi[g] = med * 1.04f;
    }

    saveConfig();
    emitConfigLifetime();
  }
  else if (!strcmp(cmd, "ds_list")) dsList();
  else if (!strcmp(cmd, "ds_role"))
  {
    const char* role = d["role"] | "";
    int idx = d["idx"] | -1;
    int r = -1;
    for (int i = 0; i < 3; i++) if (!strcmp(role, DS_ROLES[i])) r = i;
    if (r < 0 || idx < 0 || idx >= dsCount) return;
    for (int i = 0; i < 3; i++) if (i != r && !memcmp(cfg.dsRole[i], dsAddr[idx], 8)) memset(cfg.dsRole[i], 0, 8);
    memcpy(cfg.dsRole[r], dsAddr[idx], 8);
    saveConfig();
    dsResolveRoles();
    dsList();
  }

  else if (!strcmp(cmd, "elm_mac"))
  {
    strncpy(cfg.elmMac, d["mac"] | "", sizeof(cfg.elmMac) - 1);
    cfg.elmMac[sizeof(cfg.elmMac) - 1] = 0;
    cfg.elmChan = 0;
    directChanFails = 0;
    macFailStreak = 0;
    guessMac[0] = 0;
    saveConfig();
    trace("APP", "elm_mac set to '%s'", cfg.elmMac);
    emitConfigLifetime();
  }
  else if (!strcmp(cmd, "elm_name"))
  {
    const char* nm = d["name"] | "";
    if (!nm[0]) nm = "OBDII";
    strncpy(cfg.elmName, nm, sizeof(cfg.elmName) - 1);
    cfg.elmName[sizeof(cfg.elmName) - 1] = 0;
    cfg.elmChan = 0;
    directChanFails = 0;
    macFailStreak = 0;
    guessMac[0] = 0;
    saveConfig();
    trace("APP", "elm_name set to '%s'", cfg.elmName);
    emitConfigLifetime();
  }
  else if (!strcmp(cmd, "reset_trip"))
  {
    trip = Trip(); tripClutchKJ = 0;
  }

  else if (!strcmp(cmd, "reboot"))
  {
    Serial.flush();
    ESP.restart();                         // trip survives (RTC memory), see rtcRestore()
  }
  else if (!strcmp(cmd, "oled_page"))
  {
    oledPage = constrain((int)(d["page"] | 0), 0, 2); alertUntil = 0;
  }

  else if (!strcmp(cmd, "set"))
  {
    const char* k = d["key"] | "";
    float v = d["val"] | NAN;
    if (isnan(v)) return;
    if (!strcmp(k, "mass")) cfg.massKg = v;
  else if (!strcmp(k, "ve")) cfg.ve = v;
  else if (!strcmp(k, "fuel_cal")) cfg.fuelCal = v;
  else if (!strcmp(k, "price")) cfg.fuelPrice = v;
  else if (!strcmp(k, "latency_ms")) cfg.obdLatencyMs = v;
  else if (!strcmp(k, "redline")) cfg.redlineRpm = v;
  else if (!strcmp(k, "axis_fwd")) cfg.axisFwd = (int)v;
  else if (!strcmp(k, "axis_left")) cfg.axisLeft = (int)v;
  else if (!strcmp(k, "axis_up")) cfg.axisUp = (int)v;
  else if (!strcmp(k, "handbrake")) cfg.handbrakeEnabled = (int)v;
  else if (!strcmp(k, "can_sniff")) cfg.canSniff = (int)v;      // applies after reboot
  else if (!strcmp(k, "wheel_r")) cfg.wheelRadius = v;
  else if (!strcmp(k, "speed_cal")) cfg.speedCal = constrain(v, 0.8f, 1.2f);
  else if (!strcmp(k, "buzzer")) cfg.buzzerEnabled = (int)v;
  else if (!strcmp(k, "ill_dim")) cfg.illEnabled = (int)v;
  else if (!strcmp(k, "imu_out")) cfg.imuOut = (int)v != 0;
  else if (!strcmp(k, "road_thr")) cfg.roadThrBase = v;
  else if (!strcmp(k, "road_thr_kmh")) cfg.roadThrPerKmh = v;
  else if (!strcmp(k, "scrape_thr")) cfg.scrapeThr = v;
  else if (!strcmp(k, "rb_drop")) cfg.rbDropG = v;
  else if (!strcmp(k, "rb_hold_ms")) cfg.rbHoldMs = v;
  else if (!strcmp(k, "ac_delta")) cfg.acDelta = v;
  else if (!strcmp(k, "ac_vent_max")) cfg.acVentMax = v;
  else if (!strcmp(k, "ac_cabin_min")) cfg.acCabinMin = v;
  else if (!strcmp(k, "brake_k1")) cfg.brakeK1 = v;
  else if (!strcmp(k, "brake_k2")) cfg.brakeK2 = v;
  else
  {
    trace("APP", "unknown setting '%s'", k);
    return;
  }
    trace("APP", "set %s = %g", k, (double)v);
    saveConfig();
    emitConfigLifetime();
  }
  else trace("APP", "unknown command '%s'", cmd);
}

void readCommands()
{
  static char buf[256];
  static int n = 0;
  while (Serial.available())
  {
    char c = Serial.read();
    if (c == '\n' || c == '\r')
    {
      if (n)
      {
        buf[n] = 0;
        const char* json = strchr(buf, '{');
        handleCommand(json ? json : buf);
        n = 0;
      }
    }
  else if (n < 255) buf[n++] = c;
  }
}

// Logs when the head-unit app's heartbeats stop and start again. The ESP32
// can't see the USB cable itself (the USB-UART chip hides it), so heartbeats
// are the only sign the app is reading.
void watchApp(uint32_t now)
{
  static bool wasAlive = false, everAlive = false, toldNever = false;
  static uint32_t lostAt = 0;
  bool alive = appAlive();
  if (alive && !wasAlive)
  {
    if (everAlive)
    {
      char detail[32]; snprintf(detail, sizeof(detail), "after %lus", (unsigned long)((now - lostAt) / 1000));
      diagLog(LOG_I, "app_back", detail);
    }
    trace("APP", "heartbeat %s", everAlive ? "back" : "first seen");
    everAlive = true;
  }
  else if (!alive && wasAlive)
  {
    lostAt = now;
    trace("APP", "heartbeat lost (none for 10 s)");
    diagLog(LOG_W, "app_lost");
  }
  else if (!alive && !everAlive && !toldNever && now > 60000)
  {
    toldNever = true;
    diagLog(LOG_W, "app_never", "60s since start");
  }
  wasAlive = alive;
}

// =============================================================================
// setup / loop (core 1)
// =============================================================================
void setup()
{
  Serial.setTxBufferSize(8192);
  Serial.begin(SERIAL_BAUD);
  bootReset = esp_reset_reason();
  enableLoopWDT();   // loop() restart if it ever wedges; OBD task excluded (BT may block >10 s)
  outRb = xRingbufferCreate(12288, RINGBUF_TYPE_NOSPLIT);
  loadConfig();
  loadCounters();
  tripRestored = rtcRestore(bootReset);
  ctr.boots++;
  if (!tripRestored)
  {
    // Real key-on: close out the previous trip
    if (ctr.lastTripKm > 0 && ctr.lastTripKm < 5) ctr.shortTrips++;
    ctr.totalKm += ctr.lastTripKm;
    ctr.lastTripKm = 0;
  }
  saveCounters();

  pinMode(PIN_HANDBRAKE, INPUT_PULLUP);
  pinMode(PIN_ILL, INPUT_PULLUP);       // Circuit 2: ILL high (12 V) → pin pulled LOW
  pinMode(PIN_BUZZER, OUTPUT);
  digitalWrite(PIN_BUZZER, LOW);

  Wire.begin(PIN_SDA, PIN_SCL);
  Wire.setClock(100000);                    // long flat-CAT6 runs
  Wire.setTimeOut(20);

  oledInit(true);

  mpuOk = mpuInit();
  inaOk = inaProbe();

  ds.begin();
  ds.setWaitForConversion(false);
  dsCount = min(DS_MAX, (int)ds.getDeviceCount());
  for (int i = 0; i < dsCount; i++) ds.getAddress(dsAddr[i], i);
  dsResolveRoles();
  if (dsCount) ds.requestTemperatures();

  if (cfg.canSniff) canStart();

  JsonDocument d;
  d["k"] = "D"; d["type"] = "BOOT"; d["t"] = millis();
  d["fw"] = "copilot-1.2"; d["build"] = COPILOT_BUILD; d["boots"] = ctr.boots;
  d["rst"] = (int)bootReset; d["rst_name"] = resetName(bootReset);
  d["trip_restored"] = tripRestored;
  emitJsonCached(d, lastBoot);
  diagLogInit(bootReset);          // after BOOT: logs the restart reason if it was abnormal
  trace("SYS", "copilot-1.2 on %s rev %d, %lu MHz, flash %lu MB, IDF %s", ESP.getChipModel(), (int)ESP.getChipRevision(),
        (unsigned long)ESP.getCpuFreqMHz(), (unsigned long)(ESP.getFlashChipSize() >> 20), esp_get_idf_version());
  trace("SYS", "reset %s, boot %lu, trip restored %d, heap %u", resetName(bootReset), (unsigned long)ctr.boots,
        (int)tripRestored, (unsigned)ESP.getFreeHeap());
  trace("SYS", "cfg elm_name '%s' elm_mac '%s' proto_known %d can %d imu_out %d buzzer %d", cfg.elmName,
        cfg.elmMac, cfg.protoKnown, cfg.canSniff, cfg.imuOut, cfg.buzzerEnabled);
  {
    char found[80] = "";
    size_t len = 0;
    for (uint8_t a = 0x08; a < 0x78 && len < sizeof(found) - 6; a++)
      if (i2cProbe(a)) len += snprintf(found + len, sizeof(found) - len, " %02X", a);
    trace("SYS", "i2c:%s", found[0] ? found : " nothing answers");
  }
  trace("SYS", "oled %d mpu %d ina %d ds18b20 %d can %d", (int)oledOk, (int)mpuOk, (int)inaOk, dsCount, (int)canOk);
  emitConfigLifetime();
  if (dsCount) dsList();
  buzzStart(&BUZZ_BOOT);                     // 60 ms chirp at boot = buzzer wired correctly

  xTaskCreatePinnedToCore(obdTask, "obd", 12288, nullptr, 2, &obdHandle, 0);
}

void loop()
{
  // 1. Drain output ring buffer to USB (paced so 64-byte USB-UART FIFOs don't drop chunks)
  bool burstMore = false;
  if (outRb)
  {
    size_t sentBytes = 0;
    size_t itemLen = 0;
    void* item = xRingbufferReceive(outRb, &itemLen, 0);
    while (item)
    {
      Serial.write((const uint8_t*)item, itemLen);
      Serial.write("\r\n", 2);
      sentBytes += itemLen + 2;
      vRingbufferReturnItem(outRb, item);   // item is borrowed ring storage: return it before the next receive
      if (sentBytes >= 220)
      {
        burstMore = true;
        break;
      }
      item = xRingbufferReceive(outRb, &itemLen, 0);
    }
  }

  replayDrain();
  traceDrain();

  // 2. Sensors
  i2cMaintain();
  pollImu();
  pollIna();
  pollCan();
  readCommands();
  serviceBuzzer();

  // 3. Fresh OBD sample → per-sample logic
  ObdState o = obdFreshen(obdSnapshot());
  if (isnan(o.speed))
  {
    curSpeedKmh = NAN;     // road and rollback detectors pause until OBD speed returns
    curThr = 0;
  }
  static uint32_t lastSeq = 0;
  if (o.seq != lastSeq)
  {
    lastSeq = o.seq; onFastSample(o);
  }

  // 4. 1 Hz and 5 Hz work
  uint32_t now = millis();
  static uint32_t last1 = 0, last5 = 0, lastDiag = 0;
  if (now - lastDiag >= 5000) { lastDiag = now; emitDiag(); }
  if (now - last1 >= 1000)
  {
    last1 = now;
    pollDs(isnan(o.speed) ? 0 : o.speed * cfg.speedCal);
    if (o.connected)
    {
      fanCheck(o); slowLogic(o);
    }
    rtcStore();   // after slowLogic: snapshot includes this second's counters
    watchApp(now);
    static uint32_t lastPulse = 0;
    if (now - lastPulse >= 30000)
    {
      lastPulse = now;
      portENTER_CRITICAL(&dropMux); uint32_t dr = droppedLines; portEXIT_CRITICAL(&dropMux);
      trace("SYS", "up %lus heap %u min %u blk %u stk obd %d loop %d", (unsigned long)(now / 1000),
            (unsigned)ESP.getFreeHeap(), (unsigned)ESP.getMinFreeHeap(), (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_8BIT),
            obdHandle ? (int)uxTaskGetStackHighWaterMark(obdHandle) : -1, (int)uxTaskGetStackHighWaterMark(nullptr));
      trace("SYS", "obd %s bt %d app %d out %lu drop %lu cmds %lu/%lu trc lost %lu", (const char*)obdPhase,
            (int)SerialBT.connected(0), (int)appAlive(), (unsigned long)linesOut, (unsigned long)dr,
            (unsigned long)cmdsRx, (unsigned long)cmdsBad, (unsigned long)trcLost);
    }
  }

  if (now - last5 >= 200)
  {
    last5 = now;
    if (o.connected) emitTelemetry(o);
  }

  drawOled(o);
  delay(burstMore ? 3 : 1);
}

