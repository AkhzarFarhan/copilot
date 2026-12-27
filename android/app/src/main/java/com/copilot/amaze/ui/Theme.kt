package com.copilot.amaze.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import com.copilot.amaze.core.Sun
import com.copilot.amaze.core.TrustedClock
import com.copilot.amaze.engine.Prefs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Colour tokens (ANDROID_UI_SPEC 2.1 / 2.2). The only place colours are defined. */
class Palette(
    val bg: Int, val surface: Int, val surfaceSunken: Int, val line: Int, val lineStrong: Int,
    val ink: Int, val ink2: Int, val ink3: Int, val stale: Int,
    val accent: Int, val accentTint: Int, val accentPressed: Int,
    val good: Int, val goodTint: Int,
    val warn: Int, val warnText: Int, val warnTint: Int,
    val crit: Int, val critText: Int, val critTint: Int,
    val info: Int, val infoTint: Int,
    val onAccent: Int, val onCrit: Int,
    val pillBg: Int, val shadow: Int, val scrim: Int,
    val night: Boolean
)

object Theme {
    private fun c(hex: Long): Int = hex.toInt()

    val DAY = Palette(
        bg = c(0xFFF2F4F7), surface = c(0xFFFFFFFF), surfaceSunken = c(0xFFF8F9FB), line = c(0xFFE4E7EC),
        lineStrong = c(0xFFD0D5DD), ink = c(0xFF0B1220), ink2 = c(0xFF475467), ink3 = c(0xFF667085),
        stale = c(0xFF98A2B3), accent = c(0xFF0F766E), accentTint = c(0xFFE6F4F2), accentPressed = c(0xFF0D6861),
        good = c(0xFF067647), goodTint = c(0xFFE7F6EC), warn = c(0xFFF79009), warnText = c(0xFF93370D),
        warnTint = c(0xFFFFF6E5), crit = c(0xFFD92D20), critText = c(0xFFC4320A), critTint = c(0xFFFEECEB),
        info = c(0xFF175CD3), infoTint = c(0xFFEAF2FF), onAccent = c(0xFFFFFFFF), onCrit = c(0xFFFFFFFF),
        pillBg = c(0xF5FFFFFF), shadow = c(0x2E000000), scrim = c(0x660B1220), night = false
    )

    val NIGHT = Palette(
        bg = c(0xFF0C1117), surface = c(0xFF141B24), surfaceSunken = c(0xFF10161E), line = c(0xFF222C38),
        lineStrong = c(0xFF2E3A48), ink = c(0xFFE6EAF0), ink2 = c(0xFFA9B4C2), ink3 = c(0xFF8592A3),
        stale = c(0xFF556170), accent = c(0xFF2DD4BF), accentTint = c(0xFF0F2E2B), accentPressed = c(0xFF27BBA8),
        good = c(0xFF47CD89), goodTint = c(0xFF0F2A1D), warn = c(0xFFFDB022), warnText = c(0xFFFDB022),
        warnTint = c(0xFF2E2410), crit = c(0xFFF04438), critText = c(0xFFF97066), critTint = c(0xFF331716),
        info = c(0xFF53B1FD), infoTint = c(0xFF0F2238), onAccent = c(0xFF0C1117), onCrit = c(0xFFFFFFFF),
        pillBg = c(0xF0141B24), shadow = c(0x00000000), scrim = c(0x99000000), night = true
    )

    @Volatile var p: Palette = DAY
        private set

    /** Picks the palette from the setting, the head unit's night mode and sunset. Returns true if it changed. */
    fun refresh(context: Context, prefs: Prefs, time: TrustedClock.Reading): Boolean {
        val night = when (prefs.theme) {
            "light" -> false
            "dark" -> true
            else -> {
                val ui = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                val lat = prefs.lastLat
                val lon = prefs.lastLon
                ui == Configuration.UI_MODE_NIGHT_YES ||
                    (lat != null && lon != null && time.known && Sun.isNight(lat, lon, time.wall))
            }
        }
        val next = if (night) NIGHT else DAY
        if (next === p) return false
        p = next
        return true
    }
}

/** Sizes: dp scaled so the 1024×600 dp design fits smaller screens (phones). */
object Ui {
    var density = 1f
        private set
    var scale = 1f
        private set

    private val sysMedium: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    @Volatile private var fRegular: Typeface? = null
    @Volatile private var fMedium: Typeface? = null
    @Volatile private var fBold: Typeface? = null

    /** True while the bundled Barlow Semi Condensed font is in use (Settings → Display → Font). */
    val customFont: Boolean get() = fBold != null

    val medium: Typeface get() = fMedium ?: sysMedium
    val bold: Typeface get() = fBold ?: Typeface.DEFAULT_BOLD
    val regular: Typeface get() = fRegular ?: Typeface.DEFAULT

    /**
     * Picks the app font: "barlow" (bundled Barlow Semi Condensed, narrow and very legible,
     * the default) or "system". Characters the font lacks (₹, ▲) fall back to the system font.
     */
    fun setFont(context: Context, key: String?) {
        if (key == "system") {
            fRegular = null; fMedium = null; fBold = null
            return
        }
        if (fBold != null) return
        try {
            val a = context.assets
            fRegular = Typeface.createFromAsset(a, "fonts/barlow-regular.ttf")
            fMedium = Typeface.createFromAsset(a, "fonts/barlow-medium.ttf")
            fBold = Typeface.createFromAsset(a, "fonts/barlow-bold.ttf")
        } catch (_: Exception) {
            fRegular = null; fMedium = null; fBold = null
        }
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

    fun paint(color: Int, sizeDp: Float = 15f, face: Typeface = regular, align: Paint.Align = Paint.Align.LEFT): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = dp(sizeDp)
            typeface = face
            textAlign = align
            fontFeatureSettings = "tnum"
        }

    /** Shrinks [p]'s text size until [text] fits [maxWidth] (never below 40 % of [baseSize]). */
    fun fit(p: Paint, text: String, maxWidth: Float, baseSize: Float) {
        p.textSize = baseSize
        var w = p.measureText(text)
        var guard = 0
        while (w > maxWidth && p.textSize > baseSize * 0.4f && guard++ < 30) {
            p.textSize = p.textSize * 0.92f
            w = p.measureText(text)
        }
    }
}
