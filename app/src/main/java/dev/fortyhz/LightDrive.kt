package dev.fortyhz

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

enum class LightMode { MAX, FLASH, STROBE, SWAP, GENTLE }

/**
 * Colour pairs in the painter's (RYB) sense. A colours the upward shapes, B the downward ones.
 * Hues in degrees on the HSV wheel; both drift together by up to +-[drift] over a minute.
 */
enum class Palette(val label: String, val key: String, val hueA: Float, val hueB: Float, val drift: Float) {
    ORANGE_BLUE("Orange / Blue", "orange_blue", 28f, 208f, 14f),
    PURPLE_YELLOW("Purple / Yellow", "purple_yellow", 52f, 278f, 8f),
    RED_GREEN("Red / Green", "red_green", 0f, 130f, 8f);

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: ORANGE_BLUE
    }
}

/** Pure colour and modulation maths for the light screen (unit-tested on the JVM). */
object LightDrive {
    /**
     * 40 Hz drive level in [0, 1] at stimulation phase [phase] (cycles).
     * A raised cosine: at 120 Hz the display shows 3 samples per cycle, and a sampled
     * sinusoid below Nyquist keeps the same 40 Hz amplitude and mean whatever the
     * sampling offset, so the drive doesn't depend on how display and audio vsyncs line up.
     */
    fun level(phase: Double): Double = if (phase.isNaN()) 1.0 else 0.5 + 0.5 * cos(2 * PI * phase)

    /**
     * Hard on/off: on for the third of the cycle centred on the peak (phase 0). At 120 Hz
     * that is exactly one frame on, two frames off.
     */
    fun strobe(phase: Double): Double {
        if (phase.isNaN()) return 1.0
        val p = FortyHzGenerator.frac(phase + 1.0 / 6)
        return if (p < 1.0 / 3) 1.0 else 0.0
    }

    fun levelFor(mode: LightMode, phase: Double) =
        if (mode == LightMode.STROBE || mode == LightMode.MAX) strobe(phase) else level(phase)

    fun toLinear(c: Int): Double { val v = c / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
    fun toSrgb(l: Double): Int {
        val v = l.coerceIn(0.0, 1.0)
        val s = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055
        return (s * 255 + 0.5).toInt().coerceIn(0, 255)
    }

    /** Linear-light RGB triple. */
    class Lin(val r: Double, val g: Double, val b: Double) {
        val luminance get() = 0.2126 * r + 0.7152 * g + 0.0722 * b
        fun scale(k: Double) = Lin(r * k, g * k, b * k)
        fun mix(o: Lin, t: Double) = Lin(r + (o.r - r) * t, g + (o.g - g) * t, b + (o.b - b) * t)
        fun argb(alpha: Int = 255) = (alpha shl 24) or (toSrgb(r) shl 16) or (toSrgb(g) shl 8) or toSrgb(b)
        companion object {
            fun of(argb: Int) = Lin(toLinear((argb shr 16) and 255), toLinear((argb shr 8) and 255), toLinear(argb and 255))
        }
    }

    /** HSV (h in degrees, s and v in 0..1) to opaque ARGB, same maths as android.graphics.Color.HSVToColor. */
    fun hsvToArgb(h: Float, s: Float, v: Float): Int {
        val hh = ((h % 360f) + 360f) % 360f / 60f
        val i = hh.toInt(); val f = hh - i
        val p = v * (1 - s); val q = v * (1 - s * f); val t = v * (1 - s * (1 - f))
        val (r, g, b) = when (i) { 0 -> Triple(v, t, p); 1 -> Triple(q, v, p); 2 -> Triple(p, v, t)
            3 -> Triple(p, q, v); 4 -> Triple(t, p, v); else -> Triple(v, p, q) }
        fun c(x: Float) = (x * 255 + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    /** The palette's two base colours at [seconds] into the session, with the slow hue drift. */
    fun baseColours(palette: Palette, seconds: Double): Pair<Lin, Lin> {
        val d = palette.drift * sin(2 * PI * seconds / 60).toFloat()
        return Lin.of(hsvToArgb(palette.hueA + d, 0.92f, 1f)) to Lin.of(hsvToArgb(palette.hueB + d, 0.92f, 1f))
    }

    /**
     * Colours for Max mode: the screen is flooded with [field] and the yantra drawn in [figure].
     * Fully saturated, full value. Red is kept out of a full-field strobe (red flicker is the most
     * seizure-provoking colour), so Red/Green floods green and draws the figure in deep sky blue.
     */
    fun maxColours(palette: Palette, seconds: Double): Pair<Lin, Lin> {
        val d = palette.drift * sin(2 * PI * seconds / 60).toFloat()
        val (field, figure) = when (palette) {
            Palette.RED_GREEN -> palette.hueB to 200f
            else -> palette.hueA to palette.hueB
        }
        return Lin.of(hsvToArgb(field + d, 1f, 1f)) to Lin.of(hsvToArgb(figure + d, 1f, 1f))
    }

    /** Scale the brighter of two colours down so both have the same luminance. */
    fun equalise(a: Lin, b: Lin): Pair<Lin, Lin> {
        val la = a.luminance; val lb = b.luminance
        return if (la > lb) a.scale(lb / la) to b else a to b.scale(la / lb)
    }

    /**
     * The two colours actually drawn this frame for the "A" and "B" families
     * (e.g. upward and downward triangles), given the drive [level].
     */
    fun frameColours(mode: LightMode, a: Lin, b: Lin, level: Double): Pair<Lin, Lin> = when (mode) {
        // luminance flicker: whole pattern between full and 4 % brightness
        LightMode.FLASH -> { val k = 0.04 + 0.96 * level; a.scale(k) to b.scale(k) }
        // Max: hard 0/1 like strobe (the full-field drawing is in YantraView)
        LightMode.MAX -> a.scale(level) to b.scale(level)
        // same, but the level is a hard 0/1 (see [strobe])
        LightMode.STROBE -> { val k = 0.02 + 0.98 * level; a.scale(k) to b.scale(k) }
        // colour swap: A and B exchange places every half cycle
        LightMode.SWAP -> b.mix(a, level) to a.mix(b, level)
        // same swap with luminance-matched colours: mostly a chromatic flicker
        LightMode.GENTLE -> { val (ea, eb) = equalise(a, b); eb.mix(ea, level) to ea.mix(eb, level) }
    }
}
