#!/usr/bin/env python3
"""Generate the synthetic sample drive used by the debug replay (plan section 11.2).

Writes android/app/src/debug/assets/sample_drive.jsonl: about 5.5 minutes with
T, O and I rows at 5 Hz and G rows at 1 Hz. The segments, in order:

  1. boot: BOOT, CONFIG, LIFETIME, DISCOVERY, DTC summary and a DTC_PENDING event
  2. cruise at 40-60 km/h with changing km/l and 20 s of fuel cut (cut_km rising)
  3. climb at +3..+7 degrees with shift DOWN and a LUG_DOWNSHIFT event
  4. descent at -3..-6 degrees in 5th, brake index past 60 (BRAKE_HOT_60)
  5. stop and idle for over 20 s (rpm ~780, lph ~0.8, idle_s rising)
  6. coolant 96 -> 104 while stopped with FAN_NOT_RUNNING
  7. 10 s of T without grade/fx and no I lines (stale IMU)
  8. ELM lost, 10 s with no T or O, ELM connected, T again
  9. a speed breaker ROAD event with G rows before and after t_hit
Run it from anywhere; the output is deterministic.
"""
import json
import math
import os

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                   "..", "app", "src", "debug", "assets", "sample_drive.jsonl")

T0 = 1000          # ESP32 ms of the first telemetry row
STEP = 200         # 5 Hz
END_S = 345        # seconds of driving after T0

rows = []


def emit(obj):
    """JSON rows are dicts; IMU rows are already plain "I,..." text."""
    rows.append(obj if isinstance(obj, str) else json.dumps(obj, separators=(",", ":")))


def r(x, n=2):
    return round(x, n)


# ---- 1. boot ---------------------------------------------------------------
emit({"k": "D", "type": "BOOT", "t": 100, "fw": "copilot-1.0", "boots": 12,
      "rst_name": "POWERON", "trip_restored": False})
emit({"k": "D", "type": "CONFIG", "t": 120, "mass": 1050, "price": 105, "fan_peak": 96.5,
      "imu_out": 1, "speed_cal": 1.0})
emit({"k": "D", "type": "LIFETIME", "t": 121, "eng_h": 120.5, "idle_h": 31.0, "cold_starts": 210,
      "short_trips": 44, "total_km": 18420.0, "clutch_kj_life": 6200.0})
emit({"k": "D", "type": "DISCOVERY", "t": 130, "proto": "ISO 15765-4", "suffix": True,
      "multi": True, "maf": False, "m06_misfire": True})
emit({"k": "S", "type": "DTC", "t": 140, "stored": [], "pending": ["P0302"], "ok": True})
emit({"k": "E", "t": 150, "event": "DTC_PENDING", "prio": 3,
      "msg": "New pending engine code. Check the dashboard.", "chime": "soft_bell",
      "codes": ["P0302"]})


def profile(s):
    """Return the car's intended state at second s after T0."""
    p = {"spd": 50.0, "grade": 0.3, "gear": 4, "brake": 0.0, "cut": False, "ect": 88.0,
         "rpm": None, "shift": None, "rec_gear": None, "imu": True, "telemetry": True}
    if s < 40:                                   # 2. cruise, fuel cut 18-38 s
        p["spd"] = 50 + 10 * math.sin(s / 6.0)
        p["gear"] = 3 if p["spd"] < 45 else 4
        p["grade"] = 0.4 * math.sin(s / 9.0)
        p["cut"] = 18 <= s < 38
    elif s < 80:                                 # 3. climb
        k = (s - 40) / 40.0
        p["grade"] = 3 + 4 * math.sin(math.pi * k)
        p["spd"] = 38 - 6 * math.sin(math.pi * k)
        p["gear"] = 4 if s < 52 else 3
        if 50 <= s < 52:
            p["shift"] = "DOWN"
            p["rec_gear"] = 3
    elif s < 86:                                 # crest
        p["grade"] = 0.2
        p["spd"] = 40
        p["gear"] = 4
    elif s < 146:                                # 4. descent
        k = (s - 86) / 60.0
        p["grade"] = -(3 + 3 * math.sin(math.pi * k))
        p["spd"] = 48 + 5 * math.sin(s / 5.0)
        p["gear"] = 5
        p["brake"] = min(78.0, 10 + 68 * k * 1.15)
    elif s < 156:                                # slow to a stop
        k = (s - 146) / 10.0
        p["grade"] = 0.0
        p["spd"] = max(0.0, 45 * (1 - k))
        p["gear"] = 2 if p["spd"] > 10 else 0
        p["brake"] = max(5.0, 78 - 60 * k)
    elif s < 202:                                # 5./6. idle, then overheat while stopped
        p["grade"] = 0.0
        p["spd"] = 0.0
        p["gear"] = 0
        p["brake"] = max(0.0, 18 - (s - 156))
        p["rpm"] = 780 + 15 * math.sin(s)
        if s >= 172:
            p["ect"] = min(104.0, 96 + (s - 172) * 0.5)
        else:
            p["ect"] = 92 + (s - 156) * 0.25
    else:                                        # back on the road
        p["grade"] = 0.3 * math.sin(s / 7.0)
        p["spd"] = 30 + min(25.0, (s - 202) * 3) + 4 * math.sin(s / 6.0)
        p["gear"] = 2 if p["spd"] < 22 else (3 if p["spd"] < 40 else 4)
        p["ect"] = max(90.0, 104 - (s - 202) * 0.6)
        if 270 <= s < 292:                       # 9. slow for the speed breaker
            p["spd"] = 30.0 - 6 * math.exp(-((s - 282) ** 2) / 8.0)
            p["gear"] = 2
        if 230 <= s < 240:                       # 7. stale IMU
            p["imu"] = False
        if 250 <= s < 260:                       # 8. ELM lost
            p["telemetry"] = False
    return p


RATIOS = {1: 140, 2: 82, 3: 55, 4: 41, 5: 33}
lat, lon, brg = 12.9716, 77.5946, 90.0
trip_km = trip_l = cut_km = idle_s = clutch_kj = 0.0
last_gear = None
BREAKER_S = 282.0

steps = int(END_S * 1000 / STEP)
for i in range(steps + 1):
    t = T0 + i * STEP
    s = (t - T0) / 1000.0
    p = profile(s)
    spd = p["spd"]
    dt_h = STEP / 3_600_000.0

    # rpm, fuel
    gear = p["gear"]
    if gear and spd > 0:
        rpm = max(900.0, spd * RATIOS[gear])
    else:
        rpm = p["rpm"] or 780.0
    if p["cut"]:
        lph = 0.0
    elif spd == 0:
        lph = 0.8
    else:
        lph = 1.2 + spd * 0.03 + max(0.0, p["grade"]) * 0.45
    kml = spd / lph if lph > 0 and spd > 0 else (99.9 if spd > 0 else 0.0)

    # accumulators
    trip_km += spd * dt_h
    trip_l += lph * dt_h
    if p["cut"]:
        cut_km += spd * dt_h
    if spd == 0:
        idle_s += STEP / 1000.0
    if last_gear is not None and gear != last_gear and gear:
        clutch_kj += 1.6
    last_gear = gear

    # position
    dist_m = spd / 3.6 * STEP / 1000.0
    lat += dist_m * math.cos(math.radians(brg)) / 111_320.0
    lon += dist_m * math.sin(math.radians(brg)) / (111_320.0 * math.cos(math.radians(lat)))
    if 90 < s < 140:
        brg = (brg + 0.05) % 360

    if p["telemetry"]:
        emit({"k": "O", "t": t, "rpm": int(rpm), "ect": r(p["ect"], 1), "spd": int(round(spd)),
              "thr": 0 if p["cut"] else int(12 + max(0.0, p["grade"]) * 6 + spd * 0.2),
              "lod": 0 if p["cut"] else int(20 + max(0.0, p["grade"]) * 7 + spd * 0.3),
              "map": 28 if p["cut"] else int(35 + max(0.0, p["grade"]) * 5),
              "iat": 31, "stft": 1.6, "ltft": 3.1})
        row = {"k": "T", "t": t, "gear": gear, "spd": r(spd, 1)}
        if p["imu"]:
            row["grade"] = r(p["grade"], 2)
            row["fx"] = r(math.sin(math.radians(p["grade"])), 3)
        row.update({"vdot": 0.0, "lph": r(lph, 2), "kml": r(kml, 1), "cut": p["cut"],
                    "brake_idx": r(p["brake"], 1), "trip_km": r(trip_km, 3), "trip_l": r(trip_l, 4),
                    "trip_rs": r(trip_l * 105, 2), "cut_km": r(cut_km, 3), "idle_s": int(idle_s),
                    "clutch_kj": r(clutch_kj, 1), "obd_hz": 7.4, "bt": True})
        if p["shift"]:
            row["shift"] = p["shift"]
            row["rec_gear"] = p["rec_gear"]
        emit(row)
    if p["imu"]:
        ax = r(math.sin(math.radians(p["grade"])) * 9.81, 3)
        az = 9.81
        if abs(s - BREAKER_S) < 0.3:
            az = 9.81 + 8.5
        emit(f"I,{t},{ax},0.02,{r(az, 3)},0.1,{r(-p['grade'] * 0.1, 3) + 0.0},0.0")
    if i % 5 == 0:
        emit({"k": "G", "t": t, "lat": r(lat, 6), "lon": r(lon, 6), "gspd": r(spd, 1),
              "brg": r(brg, 1), "acc": 6.0})

    # events at their moments
    if t == T0 + 50_000:
        emit({"k": "E", "t": t, "event": "LUG_DOWNSHIFT", "prio": 2,
              "msg": "Engine lugging. Shift down to 3rd.", "chime": "double_marimba",
              "gear": 4, "rec_gear": 3})
    if t == T0 + 125_000:
        emit({"k": "E", "t": t, "event": "BRAKE_HOT_60", "prio": 2,
              "msg": "Brakes are heating up. Use a lower gear.", "chime": "double_marimba",
              "brake_idx": 61})
    if t == T0 + 184_000:
        emit({"k": "E", "t": t, "event": "FAN_NOT_RUNNING", "prio": 1,
              "msg": "Coolant 102 and the fan is not running. Pull over and switch off.",
              "chime": "alert_urgent", "ect": 102})
    if t == T0 + 250_000:
        emit({"k": "D", "t": t, "elm": "lost"})
    if t == T0 + 260_000:
        emit({"k": "D", "t": t, "elm": "connected"})
    if t == T0 + int(BREAKER_S * 1000) + 400:
        emit({"k": "E", "t": t, "event": "ROAD", "prio": 3, "type": "BREAKER",
              "t_hit": T0 + int(BREAKER_S * 1000), "peak_g": 0.87, "spd": 24.0,
              "roll_dps": 4.2, "scrape": False, "audio": False,
              "msg": "Speed breaker recorded."})

# The I lines are plain text; everything else is JSON.
with open(OUT, "w", encoding="utf-8", newline="\n") as f:
    for row in rows:
        f.write(row + "\n")
print(f"wrote {len(rows)} lines to {os.path.normpath(OUT)}")
