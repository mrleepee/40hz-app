package dev.fortyhz

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow

enum class LightMode { FLASH, STROBE, SWAP, GENTLE }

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

    fun levelFor(mode: LightMode, phase: Double) = if (mode == LightMode.STROBE) strobe(phase) else level(phase)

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
        // same, but the level is a hard 0/1 (see [strobe])
        LightMode.STROBE -> { val k = 0.02 + 0.98 * level; a.scale(k) to b.scale(k) }
        // colour swap: A and B exchange places every half cycle
        LightMode.SWAP -> b.mix(a, level) to a.mix(b, level)
        // same swap with luminance-matched colours: mostly a chromatic flicker
        LightMode.GENTLE -> { val (ea, eb) = equalise(a, b); eb.mix(ea, level) to ea.mix(eb, level) }
    }
}
