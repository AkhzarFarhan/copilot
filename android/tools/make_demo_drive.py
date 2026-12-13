#!/usr/bin/env python3
"""Generates the app's demo drive (assets/demo_drive.jsonl + demo_road.csv).

A synthetic ~5.4 minute drive in the PROTOCOL.md line format: T at 5 Hz,
O lines like the ELM327 fast/slow lanes, G (GPS) at 1 Hz, DIAG every 5 s, and
events. It covers every Focus panel mode and every "unknown data" path
(ANDROID_APP_PLAN 11.2):

  0-5 s     boot: BOOT, CONFIG, LIFETIME, DISCOVERY, DTC + DTC_PENDING, probes, crank
  5-75      cruising 40-60 km/h (EFFICIENCY), 50-70 s fuel cut (FUEL CUT)
  75-110    climb +3..+7 deg, lugging + LUG_DOWNSHIFT (CLIMB)
  110-175   descent -3..-6 deg in 5th, brake heat past 60 (DESCENT, "Use 3rd gear")
  180-192   IMU stale: T without grade/fx (-- shown)
  192-215   approaching a remembered speed breaker (ROAD AHEAD) + ROAD event
  218-228   ELM327 lost: no T, then reconnect (empty state, recovery)
  245-275   idle stop (IDLE)
  275-325   coolant 96 -> 104 while stopped, FAN_NOT_RUNNING then COOLANT_OVERHEAT (COOLANT, P1)

Run from android/:  python3 tools/make_demo_drive.py
"""
import json
import math
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets")

LAT0, LON0 = 12.9716, 77.5946       # route start; the route runs east
PRICE = 105.0
T0 = 1_200                          # ESP32 millis() at the first line
END = 325.0

lines = []


def emit(sec, obj):
    obj = dict(obj)
    obj["t"] = int(T0 + sec * 1000)
    lines.append((obj["t"], len(lines), json.dumps(obj, separators=(",", ":"))))


def r1(x):
    return round(x, 1)


# ---------------------------------------------------------------- the script

def speed_at(s):
    if s < 5: return 0.0
    if s < 15: return (s - 5) * 4.5                       # pull away
    if s < 50: return 45 + 12 * math.sin((s - 15) / 6)    # cruising 33..57
    if s < 70: return 55 - (s - 50) * 0.75                # coasting in gear: fuel cut
    if s < 75: return 40
    if s < 110: return 30 if not (85 <= s < 95) else 24   # climb, lugging dip
    if s < 175: return 35                                 # descent
    if s < 192: return 38
    if s < 215: return 35                                 # towards the breaker
    if s < 218: return 33
    if s < 235: return 30
    if s < 245: return max(0.0, 30 - (s - 235) * 3)       # slowing to a stop
    return 0.0                                            # idle + coolant


def grade_at(s):
    if 75 <= s < 110: return 3 + 4 * math.sin((s - 75) / 35 * math.pi)
    if 110 <= s < 175: return -3 - 3 * math.sin((s - 110) / 65 * math.pi)
    return 0.4 * math.sin(s / 9)


def gear_at(s, v):
    if 110 <= s < 175: return 5                           # coasting down in 5th
    if v < 10: return 0
    if v < 20: return 2
    if v < 33: return 3
    if v < 48: return 4
    return 5


def ect_at(s):
    if s < 60: return 70 + s * 0.3                        # warming up
    if s < 275: return 88 + 1.5 * math.sin(s / 20)
    return min(104.0, 96 + (s - 275) * 0.2)               # fan not running


def lph_at(s, v, cut):
    if cut: return 0.0
    if v == 0: return 0.8
    base = 1.2 + v * 0.035
    if 75 <= s < 110: base += 2.2
    if 110 <= s < 175: base = 0.9
    return base


# ---------------------------------------------------------------- boot lines

emit(0.0, {"k": "D", "type": "BOOT", "fw": "copilot-1.0", "boots": 214, "rst": 1, "rst_name": "POWERON", "trip_restored": False})
emit(0.02, {"k": "D", "type": "CONFIG", "mass": 1125, "ve": 0.8, "fuel_cal": 1.0, "price": PRICE, "latency_ms": 200,
            "phi_deg": 1.8, "axis": [0, 2, 4], "acc_lsb_g": 8192, "gyro_lsb_dps": 65.5,
            "bands": [[118, 128], [66, 72], [44, 48], [33, 36], [27, 29.5]], "fan_peak": 96.5, "hb": 0, "can": 0,
            "elm_mac": "", "elm_name": "OBDII", "speed_cal": 1.0, "wheel_r": 0.29, "redline": 5700, "buzzer": 1,
            "app_alive": False, "ill": 0, "ill_on": False,
            "thr": {"road_thr": 0.18, "road_thr_kmh": 0.004, "scrape_thr": 0.5, "rb_drop": 0.06, "rb_hold_ms": 150,
                    "ac_delta": 4, "ac_vent_max": 14, "ac_cabin_min": 27, "brake_k1": 0.00019, "brake_k2": 0.004},
            "ina": True, "ds": 3, "mpu": True, "oled": True, "imu_out": 0})
emit(0.03, {"k": "D", "type": "LIFETIME", "eng_h": 412.6, "idle_h": 96.1, "cold_starts": 640, "short_trips": 182,
            "total_km": 18420.4, "clutch_kj_life": 61200})
emit(0.05, {"k": "D", "type": "DS18B20", "probes": [{"idx": 0, "rom": "28FF4A1B6316031C", "c": 14.2, "role": "vent"},
                                                   {"idx": 1, "rom": "28FF9C2E63160344", "c": 31.4, "role": "outside"},
                                                   {"idx": 2, "rom": "28FF11A56316039A", "c": 26.8, "role": "cabin"}]})
emit(0.4, {"k": "D", "elm": "connecting"})
emit(1.0, {"k": "E", "event": "CRANK", "prio": 3, "vmin": 9.86, "ms": 640, "audio": False})
emit(2.2, {"k": "D", "elm": "connected"})
emit(2.3, {"k": "D", "type": "DISCOVERY", "elm_ver": "ELM327 v1.5", "proto": "ISO 15765-4 (CAN 11/500)", "volt": 14.1,
           "pids": ["BE3EB813", "8005B015", "FED08500"], "m06": "4600C0000001", "m06_misfire": True, "maf": False,
           "ms_plain5": 410, "ms_suffix5": 260, "suffix": True, "multi": True})
emit(3.0, {"k": "S", "type": "DTC", "stored": [], "pending": ["P0302"], "ok": True})
emit(3.1, {"k": "S", "type": "FREEZE_FRAME", "dtc": "P0302", "lod": 41.2, "ect": 86, "stft": 3.1, "ltft": 5.5, "map": 52, "rpm": 2210, "spd": 46, "thr": 22.0})
emit(3.2, {"k": "S", "type": "MISFIRE", "cyl": [{"n": 1, "ewma": 3, "cur": 2}, {"n": 2, "ewma": 14, "cur": 31},
                                                 {"n": 3, "ewma": 2, "cur": 1}, {"n": 4, "ewma": 4, "cur": 3}]})
emit(3.3, {"k": "E", "event": "DTC_PENDING", "prio": 3, "msg": "New pending engine code. Check the dashboard.",
           "chime": "soft_bell", "codes": ["P0302"]})

# ---------------------------------------------------------------- 5 Hz loop

trip_km = trip_l = cut_km = idle_s = clutch = 0.0
brake = 0.0
lat, lon = LAT0, LON0
heading = 90.0
breaker = None                       # (lat, lon) of the remembered breaker
elm_lost = (218.0, 228.0)
step = 0.2
s = 0.0
last_g = -1.0
road_sent = False
events = {
    60.0: {"k": "E", "event": "WARMUP", "prio": 3, "sec": 55, "amb_c": 31.4, "audio": False},
    88.0: {"k": "E", "event": "LUG_DOWNSHIFT", "prio": 2, "msg": "Downshift to second", "chime": "double_marimba", "gear": 3, "rec_gear": 2},
    150.0: {"k": "S", "type": "TRIM", "idle": 4.1, "idle_n": 60, "cruise": 2.6, "cruise_n": 140},
    296.0: {"k": "E", "event": "FAN_NOT_RUNNING", "prio": 1, "msg": "Coolant rising and the fan may not be running. Pull over safely.", "chime": "alert_urgent"},
    310.0: {"k": "E", "event": "COOLANT_OVERHEAT", "prio": 1, "msg": "Coolant critical. Stop and switch off the engine.", "chime": "alert_urgent"},
}
brake_hot_sent = False

while s <= END + 1e-9:
    v = speed_at(s)
    cut = 50 <= s < 70
    lph = lph_at(s, v, cut)
    g = grade_at(s)
    gear = gear_at(s, v)
    ect = ect_at(s)
    rpm = 780.0 if v == 0 else (v * [0, 0, 68, 46, 34.5, 28][gear] if gear > 0 else 1100)

    # integrate trip values (as the firmware does)
    dist = v / 3600 * step
    trip_km += dist
    trip_l += lph / 3600 * step
    if cut: cut_km += dist
    if v == 0 and rpm > 400: idle_s += step
    if 5 <= s < 15: clutch += 0.6 * step
    if 110 <= s < 175: brake = min(68.0, brake + 1.05 * step)
    else: brake = max(0.0, brake - 0.5 * step)

    # move along the route
    d_m = v / 3.6 * step
    lat += d_m * math.cos(math.radians(heading)) / 110_540
    lon += d_m * math.sin(math.radians(heading)) / (111_320 * math.cos(math.radians(lat)))
    if breaker is None and s >= 204.6:
        breaker = (lat, lon)

    lost = elm_lost[0] <= s < elm_lost[1]
    if abs(s - elm_lost[0]) < 1e-6:
        emit(s, {"k": "D", "elm": "lost"})
    if abs(s - (elm_lost[1] - 2)) < 1e-6:
        emit(s, {"k": "D", "elm": "connecting"})
    if abs(s - elm_lost[1]) < 1e-6:
        emit(s, {"k": "D", "elm": "connected"})
        emit(s + 0.05, {"k": "D", "type": "DISCOVERY", "elm_ver": "ELM327 v1.5", "proto": "ISO 15765-4 (CAN 11/500)", "volt": 14.0,
                        "pids": ["BE3EB813", "8005B015", "FED08500"], "m06_misfire": True, "maf": False, "suffix": True, "multi": True})

    if not lost:
        # fast lane O line
        emit(s + 0.01, {"k": "O", "rpm": round(rpm), "spd": round(v), "thr": r1(0 if cut or v == 0 else 14 + v * 0.2),
                        "lod": r1(18 if v == 0 else (12 if cut else 30 + g * 4)), "map": round(30 if cut else 45 + g * 3)})
        k = round(s * 5)
        if k % 5 == 1: emit(s + 0.02, {"k": "O", "ect": round(ect, 1)})
        if k % 5 == 3: emit(s + 0.03, {"k": "O", "v": 14.1 if v > 0 else 13.9})
        if k % 10 == 2: emit(s + 0.04, {"k": "O", "iat": 38})
        if k % 30 == 4: emit(s + 0.05, {"k": "O", "stft": 2.3})
        if k % 30 == 19: emit(s + 0.05, {"k": "O", "ltft": 4.7})

        t = {"k": "T", "gear": gear, "spd": r1(v)}
        if 85 <= s < 95:
            t["rec_gear"] = 2
            t["shift"] = "DOWN"
        elif 20 <= s < 30 and v > 45:
            t["rec_gear"] = 5
            t["shift"] = "UP"
        imu_stale = 180 <= s < 192
        if not imu_stale:
            t["grade"] = r1(g)
            t["fx"] = round(math.sin(s) * 0.03, 3)
        t["vdot"] = round((speed_at(s + 1) - speed_at(s - 1)) / 2 / 3.6, 2)
        t["lph"] = round(lph, 2)
        if v > 3 and lph > 0.3:
            t["kml"] = r1(v / lph)
        t["cut"] = cut
        t["brake_idx"] = round(brake)
        t["trip_km"] = round(trip_km, 2)
        t["trip_l"] = round(trip_l, 3)
        t["trip_rs"] = round(trip_l * PRICE)
        t["cut_km"] = round(cut_km, 2)
        t["idle_s"] = int(idle_s)
        t["clutch_kj"] = round(clutch)
        t["vent_c"] = 13.8 if v > 0 else 15.2
        t["amb_c"] = 31.4
        t["cabin_c"] = 26.6
        t["vbat"] = 14.08 if rpm > 400 else 12.6
        t["obd_hz"] = 7.4
        t["bt"] = True
        emit(s + 0.06, t)
        if brake >= 60 and not brake_hot_sent:
            brake_hot_sent = True
            emit(s + 0.07, {"k": "E", "event": "BRAKE_HOT_60", "prio": 2, "msg": "Brakes getting hot. Use a lower gear.", "chime": "double_marimba"})

    if s - last_g >= 1.0 - 1e-9:
        last_g = s
        emit(s + 0.08, {"k": "G", "lat": round(lat, 7), "lon": round(lon, 7), "gspd": r1(v), "brg": round(heading), "acc": 6})

    if round(s * 5) % 25 == 0:
        emit(s + 0.09, {"k": "D", "type": "DIAG", "rst": 1, "rst_name": "POWERON", "drop": 0, "heap": 182340,
                        "heap_min": 171220, "heap_max": 110580, "stk_obd": 5120, "stk_loop": 3900, "i2c_err": 0,
                        "i2c_rec": 0, "imu_ovf": 0, "imu_ok": not (180 <= s < 192), "oled_ok": True, "ina_ok": True,
                        "ina_lead": True, "ds_n": 3, "obd_age_ms": -1 if lost else 140, "elm_reconn": 1 if s >= 228 else 0,
                        "hb_fault": False, "trip_restored": False})

    for at, ev in list(events.items()):
        if s <= at < s + step - 1e-9:
            emit(at, ev)
            del events[at]

    if not road_sent and s >= 205.0 and breaker is not None:
        road_sent = True
        emit(s + 0.1, {"k": "E", "event": "ROAD", "prio": 3, "type": "BREAKER", "t_hit": T0 + 204600, "peak_g": 0.46,
                       "spd": 34, "roll_dps": 3.1, "scrape": False, "audio": False})

    s = round(s + step, 4)

lines.sort()
os.makedirs(ASSETS, exist_ok=True)
with open(os.path.join(ASSETS, "demo_drive.jsonl"), "w") as f:
    for _, _, text in lines:
        f.write(text + "\n")

# The demo's road memory: the same breaker, already confirmed on 3 earlier passes.
with open(os.path.join(ASSETS, "demo_road.csv"), "w") as f:
    f.write("%.7f,%.7f,90.0,BREAKER,3,3,0.450,0,22.0,0\n" % breaker)

print("demo_drive.jsonl: %d lines, %.0f s" % (len(lines), END))
