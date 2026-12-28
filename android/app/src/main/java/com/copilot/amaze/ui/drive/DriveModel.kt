package com.copilot.amaze.ui.drive

import com.copilot.amaze.core.CarState
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.FocusMode
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.TripReport
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Levels
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.widgets.Chip
import java.util.Locale

/** What the Drive screen says, worked out from a snapshot when it arrives. No colours: styles pick those. */
class DriveModel(
    /** Nothing to show yet: a message, and maybe a button, instead of the dashboard. */
    val empty: Empty?,
    val gear: String, val gearKnown: Boolean, val shift: Shift?,
    val focus: Focus?,
    val status: Status,
    /** The trip line for the bottom bar, longest first; the bar shows the longest that fits. */
    val trip: List<String>, val tripKnown: Boolean,
    val report: TripReport?
) {
    class Empty(val title: String, val sub: String, val button: String?, val action: Int)

    /** Shift hint: up for economy, down when the engine is lugging. */
    class Shift(val up: Boolean, val gear: Int?)

    /** One light for all connections: the first thing that is wrong, in words. */
    class Status(val text: String, val tone: Tone, val demo: Boolean = false)

    enum class Ink { MAIN, SOFT, QUIET, GOOD }

    class Line(val text: String, val size: Float, val ink: Ink, val bold: Boolean = false)

    class Hint(val text: String, val kind: Chip.Kind, val icon: Icon? = null)

    class Bar(val fraction: Float, val tone: Tone, val marker: Float, val markerLabel: String?, val label: String?, val value: String?, val scale: Boolean)

    class Focus(
        val mode: FocusMode, val label: String,
        val hero: String, val heroKnown: Boolean, val heroTone: Tone, val heroSize: Float, val unit: String,
        /** +1 uphill, -1 downhill, 0 none. */
        val slope: Int,
        val lines: List<Line>, val bar: Bar?, val chip: Hint?, val note: Line?,
        /** Coolant gauge only. */
        val gauge: Double?, val fanPeak: Double?
    )

    companion object {
        fun of(s: Snapshot): DriveModel {
            val empty = empty(s)
            val t = s.t
            val gear = t?.gear
            return DriveModel(
                empty = empty,
                gear = Fmt.gear(gear),
                gearKnown = gear != null && gear != 0,
                shift = when {
                    t?.shift == "UP" && t.recGear != null -> Shift(true, t.recGear)
                    t?.shift == "DOWN" -> Shift(false, t.recGear)
                    else -> null
                },
                focus = if (empty == null) focus(s) else null,
                status = status(s),
                trip = trip(s), tripKnown = t?.tripKm != null || s.app.lastDrive != null || (s.app.currentTrip?.km ?: 0.0) >= 0.05,
                report = s.app.report
            )
        }

        private fun empty(s: Snapshot): Empty? = when {
            !s.espConnected && !s.demo -> when (s.link) {
                LinkState.PERMISSION_NEEDED -> Empty("Waiting for the ESP32", "USB access for the ESP32 was not allowed.", "Allow USB", 2)
                LinkState.PERMISSION_PENDING -> Empty("Waiting for the ESP32", "Tap OK on the USB permission question.", null, 0)
                LinkState.OPEN -> Empty("ESP32 connected, no data yet", "Check the ESP32 is powered and running.", null, 0)
                else -> Empty("Waiting for the ESP32", "Plug the ESP32 into the head unit's USB port, or try the demo drive.", "Play demo drive", 1)
            }
            !s.obdConnected && s.t?.spd == null -> Empty(
                "Waiting for engine data",
                when (s.elm) {
                    "connecting" -> "The ESP32 is connecting to the OBDII scanner."
                    "connect_failed" -> "Could not reach the OBDII scanner. Is the ignition on?"
                    "ecu_no_reply" -> "The car's computer is not answering. Turn the ignition on."
                    "lost" -> "OBDII connection lost. Trying again."
                    else -> "Turn the ignition on."
                }, null, 0
            )
            else -> null
        }

        fun status(s: Snapshot): Status {
            val hz = s.obdHz
            return when {
                s.demo -> Status("Demo", Tone.INFO, demo = true)
                !s.espConnected -> if (s.link == LinkState.OPEN || s.espEverSeen) Status("ESP32 lost", Tone.CRIT) else Status("No ESP32", Tone.NONE)
                !s.obdConnected -> Status(if (s.elm == "connecting") "OBD connecting" else "OBD lost", Tone.CRIT)
                s.imuState == CarState.IMU_LOST -> Status("Motion lost", Tone.WARN)
                hz != null && hz < 3.0 -> Status("OBD slow", Tone.WARN)
                s.app.phonePaired > 0 && !s.app.phoneLive && s.app.phoneConnected == 0 -> Status("Car connected", Tone.GOOD)
                else -> Status("All connected", Tone.GOOD)
            }
        }

        private fun trip(s: Snapshot): List<String> {
            val t = s.t
            if (t?.tripKm == null) {
                // Mid-drive without live data (scanner lost): what is saved of this trip so far
                s.app.currentTrip?.takeIf { it.km >= 0.05 }?.let {
                    return prefixes(listOf("This trip " + Fmt.money(it.rupees), "${Fmt.km(it.km)} km", Fmt.clock(it.durationS)))
                }
                val last = s.app.lastDrive ?: return listOf("No trip yet")
                return prefixes(listOf("Last drive " + Fmt.money(last.rupees), "${Fmt.km(last.km)} km", Fmt.duration(last.durationS), "${Fmt.one(last.kml)} km/L"))
            }
            return prefixes(buildList {
                add(Fmt.money(t.tripRs))
                add("${Fmt.km(t.tripKm)} km")
                add(Fmt.clock(s.app.trip.tripSeconds))
                t.tripL?.let { add(String.format(Locale.US, "%.2f L", it)) }
                t.idleS?.takeIf { it >= 60 }?.let { add("idle ${Fmt.duration(it)}") }
                t.cutKm?.takeIf { it >= 0.05 }?.let { add("zero fuel ${Fmt.one(it)} km") }
            })
        }

        /** "a · b · c", "a · b", "a". */
        private fun prefixes(parts: List<String>): List<String> =
            (parts.size downTo 1).map { n -> parts.take(n).joinToString("  ·  ") }

        private fun focus(s: Snapshot): Focus {
            val t = s.t
            val mode = s.app.focus
            fun base(
                hero: String, known: Boolean, unit: String = "", tone: Tone = Tone.NONE, size: Float = 72f, slope: Int = 0,
                lines: List<Line> = emptyList(), bar: Bar? = null, chip: Hint? = null, note: Line? = null,
                gauge: Double? = null, fanPeak: Double? = null
            ) = Focus(mode, mode.label, hero, known, tone, size, unit, slope, lines, bar, chip, note, gauge, fanPeak)

            return when (mode) {
                FocusMode.COOLANT -> {
                    val ect = s.ect
                    val cause = s.alerts.lastOrNull { it.id in COOLANT_ALERTS && s.now - it.rxMs < 120_000 }
                    base(Fmt.celsius(ect), ect != null, "°C", tone = Levels.coolant(ect), gauge = ect,
                        fanPeak = Sig.COOLANT.marker(s),
                        chip = when {
                            cause?.id == "FAN_NOT_RUNNING" -> Hint("Fan may not be running", Chip.Kind.CRIT)
                            cause?.id == "OVERHEAT_HIGHWAY" -> Hint("Overheating at speed", Chip.Kind.CRIT)
                            ect != null && ect >= Levels.COOLANT_CRIT -> Hint("Coolant critical", Chip.Kind.CRIT)
                            ect == null -> Hint("Coolant reading lost", Chip.Kind.WARN)
                            else -> Hint("Coolant hot", Chip.Kind.WARN)
                        })
                }
                FocusMode.ROAD_AHEAD -> {
                    val r = s.app.roadAhead
                    val type = when (r?.type) { "POTHOLE" -> "Pothole"; "BUMP" -> "Bump"; else -> "Speed breaker" }
                    base(r?.let { Fmt.int(it.distanceM) } ?: Fmt.DASH, r != null, "m",
                        lines = listOf(Line(type, 24f, Ink.MAIN, bold = true), Line("Slow to 15 km/h", 20f, Ink.SOFT)),
                        chip = if (r?.scrape == true) Hint("Scrapes when loaded", Chip.Kind.WARN) else null)
                }
                FocusMode.DESCENT -> {
                    val g = t?.grade
                    val b = t?.brakeIdx
                    val gear = t?.gear
                    base(Fmt.grade(g), g != null, slope = -1,
                        bar = Bar(((b ?: 0.0) / 100).toFloat(), Levels.brake(b).let { if (it == Tone.NONE) Tone.GOOD else it }, Float.NaN, null,
                            "BRAKE HEAT", b?.let { Fmt.int(it) } ?: Fmt.DASH, false),
                        chip = when {
                            gear != null && (gear >= 4 || gear == -1) -> Hint("Use 3rd gear", Chip.Kind.WARN)
                            gear != null && gear in 1..3 -> Hint("Engine braking in ${Fmt.ordinal(gear)}", Chip.Kind.GOOD)
                            else -> Hint("Use a lower gear", Chip.Kind.NEUTRAL)
                        })
                }
                FocusMode.CLIMB -> {
                    val g = t?.grade
                    base(Fmt.grade(g), g != null, slope = 1,
                        lines = listOfNotNull(s.app.steepestClimb?.let { Line("Steepest so far ${Fmt.grade(it)}", 20f, Ink.SOFT) }),
                        chip = if (t?.shift == "DOWN") Hint(t.recGear?.let { "Lugging, use ${Fmt.ordinal(it)}" } ?: "Lugging", Chip.Kind.WARN, Icon.SHIFT_DOWN)
                        else t?.gear?.takeIf { it > 0 }?.let { Hint("${Fmt.ordinal(it)}, right gear", Chip.Kind.GOOD) })
                }
                FocusMode.IDLE -> {
                    val tr = s.app.trip
                    val perMin = tr.idleRupeesPerMin
                    base(Fmt.moneySmall(tr.stopRupees), true,
                        lines = listOf(
                            Line("This stop · ${Fmt.minSec(tr.stopSeconds)} · ${Fmt.int(tr.stopLitres * 1000)} mL", 20f, Ink.SOFT),
                            Line(if (perMin != null) "${Fmt.RUPEE}${String.format(Locale.US, "%.2f", perMin)} per minute at idle" else "Idle cost per minute --", 20f, Ink.SOFT)
                        ),
                        note = Line("Today: ${Fmt.duration(tr.todayIdleSeconds)} idling · ${Fmt.money(tr.todayIdleRupees)}", 17f, Ink.QUIET))
                }
                FocusMode.EFFICIENCY -> {
                    val kml = t?.kml
                    val avg = s.tripAvgKml
                    val zero = t?.cutKm?.takeIf { it >= 0.05 }?.let { Line("+${Fmt.one(it)} km on zero fuel this trip", 17f, Ink.GOOD) }
                    if (t?.cut == true) {
                        base("FUEL CUT", true, tone = Tone.GOOD, size = 48f, lines = listOf(Line("0.0 L/h", 20f, Ink.SOFT)), note = zero)
                    } else {
                        base(Fmt.one(kml), kml != null, "km/L",
                            lines = listOf(Line("${Fmt.rupeesPerKm(s.price, kml)} per km", 20f, Ink.SOFT)),
                            bar = kml?.let {
                                Bar((it / 30.0).toFloat().coerceIn(0f, 1f), if (avg != null && it >= avg) Tone.GOOD else Tone.NONE,
                                    avg?.let { a -> (a / 30.0).toFloat().coerceIn(0f, 1f) } ?: Float.NaN,
                                    avg?.let { a -> "trip avg ${Fmt.one(a)}" }, null, null, true)
                            },
                            note = zero)
                    }
                }
            }
        }

        private val COOLANT_ALERTS = setOf("FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY", "COOLANT_OVERHEAT")
    }
}
