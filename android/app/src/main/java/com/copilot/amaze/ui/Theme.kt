package com.copilot.amaze.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import com.copilot.amaze.core.NightChooser
import com.copilot.amaze.core.Sun
import com.copilot.amaze.core.TrustedClock
import com.copilot.amaze.engine.Prefs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What a value or message means. The palette decides how it looks. */
enum class Tone { NONE, GOOD, INFO, WARN, CRIT }

/** One complete card: everything drawn on [fill] uses only these colours. */
class Look(val fill: Int, val ink: Int, val ink2: Int, val track: Int, val bar: Int, val border: Int)

/**
 * Colour tokens (ANDROID_UI_SPEC 2.1 to 2.3). The only place colours are defined.
 * `PaletteTest` checks every text/background pair used by the app (4.5 : 1 or more).
 */
class Palette(
    val name: String, val night: Boolean,
    val bg: Int, val surface: Int, val surfaceSunken: Int,
    val line: Int, val lineStrong: Int, val track: Int,
    val ink: Int, val ink2: Int, val ink3: Int, val stale: Int,
    val accent: Int, val accentTint: Int, val accentPressed: Int, val onAccent: Int,
    val good: Int, val goodTint: Int,
    val info: Int, val infoTint: Int,
    /** Bars and lines in the warning colour; [warnText] is the readable version on a plain surface. */
    val warn: Int, val warnText: Int,
    val crit: Int, val critText: Int, val onCrit: Int,
    /** A card, chip or banner that warns: tinted by day and in slate, a solid block in amber. */
    val warnCard: Look,
    /** A critical card: always a solid block. */
    val critCard: Look,
    val pillBg: Int, val shadow: Int, val scrim: Int,
    /** Card outline, dp. Thicker by day, because sunlight eats hairlines. */
    val border: Float
) {
    private val plain = Look(surface, ink, ink3, track, accent, line)

    /** Small rounded labels that don't warn; warning ones use [warnCard] and [critCard]. */
    val quietChip = Look(surfaceSunken, ink2, ink2, track, ink2, surfaceSunken)
    val goodChip = Look(goodTint, good, good, track, good, goodTint)
    val infoChip = Look(infoTint, info, info, track, info, infoTint)

    /** The card for [t]. Good and info stay plain cards; only their value or bar is coloured. */
    fun look(t: Tone): Look = when (t) {
        Tone.WARN -> warnCard
        Tone.CRIT -> critCard
        else -> plain
    }

    /** Text in tone [t] on a plain surface. */
    fun text(t: Tone): Int = when (t) {
        Tone.NONE -> ink
        Tone.GOOD -> good
        Tone.INFO -> info
        Tone.WARN -> warnText
        Tone.CRIT -> critText
    }

    /** Bars, arcs and lines in tone [t] on a plain surface. */
    fun mark(t: Tone): Int = when (t) {
        Tone.NONE -> accent
        Tone.GOOD -> good
        Tone.INFO -> info
        Tone.WARN -> warn
        Tone.CRIT -> crit
    }
}

object Theme {
    private fun c(hex: Long): Int = hex.toInt()

    /** Daylight Paper. */
    val DAY = Palette(
        name = "day", night = false,
        bg = c(0xFFE3E8F0), surface = c(0xFFFFFFFF), surfaceSunken = c(0xFFEDF1F7),
        line = c(0xFFC5CEDB), lineStrong = c(0xFF9AA7BA), track = c(0xFFDCE3EC),
        ink = c(0xFF0A0F17), ink2 = c(0xFF334054), ink3 = c(0xFF56647A), stale = c(0xFF7F8CA0),
        accent = c(0xFF0057CC), accentTint = c(0xFFDCEAFE), accentPressed = c(0xFF0047A6), onAccent = c(0xFFFFFFFF),
        good = c(0xFF0B6B39), goodTint = c(0xFFDDF3E6),
        info = c(0xFF0B6A80), infoTint = c(0xFFD8F1F6),
        warn = c(0xFFB85C00), warnText = c(0xFF8F4700),
        crit = c(0xFFC91D22), critText = c(0xFFB0161B), onCrit = c(0xFFFFFFFF),
        warnCard = Look(c(0xFFFFEFD6), c(0xFF6F3600), c(0xFF8A4A08), c(0xFFF0D3A6), c(0xFFB85C00), c(0xFFB85C00)),
        critCard = Look(c(0xFFC91D22), c(0xFFFFFFFF), c(0xFFFFE3E3), c(0xFFA3151A), c(0xFFFFFFFF), c(0xFFC91D22)),
        pillBg = c(0xF5FFFFFF), shadow = c(0x2E000000), scrim = c(0x730A0F17), border = 1.5f
    )

    /** Midnight Slate. */
    val SLATE = Palette(
        name = "slate", night = true,
        bg = c(0xFF080C11), surface = c(0xFF111722), surfaceSunken = c(0xFF0B1018),
        line = c(0xFF1F2A3C), lineStrong = c(0xFF34465F), track = c(0xFF222D40),
        ink = c(0xFFF2F6FC), ink2 = c(0xFFA9B6C9), ink3 = c(0xFF8494AC), stale = c(0xFF5D6C82),
        accent = c(0xFF4DA3FF), accentTint = c(0xFF13263E), accentPressed = c(0xFF3B87D8), onAccent = c(0xFF06101C),
        good = c(0xFF4AE396), goodTint = c(0xFF0E2C1E),
        info = c(0xFF3FD2E8), infoTint = c(0xFF0B2B33),
        warn = c(0xFFF5A524), warnText = c(0xFFFFC04D),
        crit = c(0xFFFF4D4F), critText = c(0xFFFF8583), onCrit = c(0xFF160405),
        warnCard = Look(c(0xFF33260D), c(0xFFFFC85E), c(0xFFE0BC7A), c(0xFF55421B), c(0xFFF5A524), c(0xFFF5A524)),
        critCard = Look(c(0xFFFF4D4F), c(0xFF160405), c(0xFF2E0809), c(0xFFC93336), c(0xFF160405), c(0xFFFF4D4F)),
        pillBg = c(0xF0111722), shadow = c(0x00000000), scrim = c(0xA6000000), border = 1f
    )

    /** Redline Amber: critical cards stay solid red blocks; P2 warnings use a low-glare bronze fill with a bold amber frame. */
    val AMBER = Palette(
        name = "amber", night = true,
        bg = c(0xFF040405), surface = c(0xFF0D0A09), surfaceSunken = c(0xFF070606),
        line = c(0xFF2A1D14), lineStrong = c(0xFF51371F), track = c(0xFF2A1D14),
        ink = c(0xFFFFB04A), ink2 = c(0xFFD18E38), ink3 = c(0xFFAE7229), stale = c(0xFF7D521F),
        accent = c(0xFFFFB04A), accentTint = c(0xFF2B1A09), accentPressed = c(0xFFD18E38), onAccent = c(0xFF090706),
        good = c(0xFFA9C24F), goodTint = c(0xFF181D0A),
        info = c(0xFFC9A98A), infoTint = c(0xFF1C1510),
        warn = c(0xFFFFB04A), warnText = c(0xFFFFB04A),
        crit = c(0xFFFF3B2F), critText = c(0xFFFF6A5C), onCrit = c(0xFF090706),
        warnCard = Look(c(0xFF1F1406), c(0xFFFFCC80), c(0xFFE5A249), c(0xFF3B260C), c(0xFFFFB04A), c(0xFFFFB04A)),
        critCard = Look(c(0xFFFF3B2F), c(0xFF090706), c(0xFF2A0906), c(0xFFC02A20), c(0xFF090706), c(0xFFFF3B2F)),
        pillBg = c(0xF00D0A09), shadow = c(0x00000000), scrim = c(0xB3000000), border = 1f
    )

    @Volatile var p: Palette = DAY
        private set

    private val chooser = NightChooser()

    /**
     * Picks the palette: the Theme setting first; on Auto the headlights (if the
     * ESP32 reports them), the head unit's night mode, then sunset. Returns true if it changed.
     */
    fun refresh(context: Context, prefs: Prefs, time: TrustedClock.Reading, headlights: Boolean? = null): Boolean {
        chooser.headlights(headlights, SystemClock.elapsedRealtime())
        val ui = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val lat = prefs.lastLat
        val lon = prefs.lastLon
        val sunDown = if (lat != null && lon != null && time.known) Sun.isNight(lat, lon, time.wall) else null
        val night = chooser.night(prefs.theme, ui == Configuration.UI_MODE_NIGHT_YES, sunDown)
        val next = if (!night) DAY else if (prefs.nightLook == "amber") AMBER else SLATE
        if (next === p) return false
        p = next
        return true
    }
}

/** Sizes and fonts: dp scaled so the 1024×600 dp design fits smaller screens (phones). */
object Ui {
    var density = 1f
        private set
    var scale = 1f
        private set

    @Volatile private var loaded: String? = null
    @Volatile private var fRegular: Typeface? = null
    @Volatile private var fMedium: Typeface? = null
    @Volatile private var fBold: Typeface? = null
    @Volatile private var fNum: Typeface? = null
    @Volatile private var fMono: Typeface? = null
    @Volatile private var fMonoBold: Typeface? = null
    private val sysMedium: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    val regular: Typeface get() = fRegular ?: Typeface.DEFAULT
    val medium: Typeface get() = fMedium ?: sysMedium
    val bold: Typeface get() = fBold ?: Typeface.DEFAULT_BOLD
    /** The big live numbers on Drive and the pill: B612 when chosen, otherwise the text font in bold. */
    val num: Typeface get() = fNum ?: bold
    /** Diagnostics only. */
    val mono: Typeface get() = fMono ?: Typeface.MONOSPACE
    val monoBold: Typeface get() = fMonoBold ?: Typeface.MONOSPACE

    /**
     * Picks the fonts: Plus Jakarta Sans for everything (the default, also for the old "barlow"
     * setting), the same with B612 for the live numbers ("b612"), or the head unit's own ("system").
     */
    fun setFont(context: Context, key: String?) {
        val want = if (key == "b612" || key == "system") key else "jakarta"
        if (want == loaded) return
        val a = context.assets
        fun face(file: String): Typeface? = try { Typeface.createFromAsset(a, "fonts/$file.ttf") } catch (_: Exception) { null }
        if (want == "system") {
            fRegular = null; fMedium = null; fBold = null; fNum = null
        } else {
            fRegular = face("jakarta-regular"); fMedium = face("jakarta-medium"); fBold = face("jakarta-bold")
            fNum = if (want == "b612") face("b612-bold") else null
        }
        fMono = face("jetbrainsmono-regular"); fMonoBold = face("jetbrainsmono-bold")
        loaded = want
    }

    /** Call from the activity / service with a context whose configuration matches the screen. */
    fun init(context: Context) {
        val dm = context.resources.displayMetrics
        density = dm.density
        val cfg = context.resources.configuration
        val w = cfg.screenWidthDp.takeIf { it > 0 } ?: (dm.widthPixels / dm.density).roundToInt()
        val h = cfg.screenHeightDp.takeIf { it > 0 } ?: (dm.heightPixels / dm.density).roundToInt()
        val long = max(w, h).toFloat()
        val short = min(w, h).toFloat()
        scale = min(long / 1024f, short / 600f).coerceIn(0.55f, 1f)
    }

    fun dp(v: Float): Float = v * density * scale
    fun dp(v: Int): Int = (v * density * scale).roundToInt()

    /** Unscaled dp, for the floating pill. */
    fun raw(v: Float): Float = v * density

    /** Shrinks [p]'s text size until [text] fits [maxWidth] (never below 40 % of [baseSize]). */
    fun fit(p: Paint, text: String, maxWidth: Float, baseSize: Float) {
        p.textSize = baseSize
        var w = p.measureText(text)
        var guard = 0
        while (w > maxWidth && p.textSize > baseSize * 0.4f && guard++ < 30) {
            p.textSize = p.textSize * 0.95f
            w = p.measureText(text)
        }
    }
}
