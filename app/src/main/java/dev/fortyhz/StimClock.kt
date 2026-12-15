package dev.fortyhz

import dev.fortyhz.FortyHzGenerator.Companion.frac

/**
 * The shared timebase for sound, light and vibration.
 *
 * Output side: the audio thread publishes "at CLOCK_MONOTONIC time T the output is presenting
 * stimulus phase P, advancing at R Hz" from AudioTrack timestamps. [phaseAt] answers what the
 * speaker and haptic actuator are presenting at any instant.
 *
 * Master side: while the light screen is showing on a display whose refresh rate is a whole
 * multiple of 40 Hz, the display's vsync grid becomes the master ([display]) and the audio
 * thread steers its output phase onto it, so every light cycle is the same set of frames.
 * Otherwise the audio clock is the master at exactly 40 Hz.
 */
object StimClock {
    const val SAMPLE_RATE = 48_000
    const val STIM_HZ = 40
    const val FRAMES_PER_CYCLE = SAMPLE_RATE / STIM_HZ // 1200

    private class Anchor(val nanos: Long, val phase: Double, val rateHz: Double)
    @Volatile private var anchor: Anchor? = null

    /** Display vsync grid: frame n is presented at t0 + n * framePeriodNs. */
    class Display(val t0: Long, val framePeriodNs: Double, val framesPerCycle: Int) {
        val rateHz get() = 1e9 / (framePeriodNs * framesPerCycle)
        fun phaseAt(nanos: Long): Double = frac((nanos - t0) / (framePeriodNs * framesPerCycle))
    }
    @Volatile var display: Display? = null

    fun update(nanos: Long, phase: Double, rateHz: Double) { anchor = Anchor(nanos, phase, rateHz) }
    fun reset() { anchor = null }
    val isLocked get() = anchor != null

    /** Stimulus phase in cycles [0, 1) being presented at [nanos], or NaN before the first timestamp. */
    fun phaseAt(nanos: Long): Double {
        val a = anchor ?: return Double.NaN
        return frac(a.phase + (nanos - a.nanos) * 1e-9 * a.rateHz)
    }

    /** CLOCK_MONOTONIC time of the next cycle start (phase 0) at or after [nanos], or -1. */
    fun nextCycleStart(nanos: Long): Long {
        val a = anchor ?: return -1
        val p = phaseAt(nanos)
        return nanos + (((1.0 - p) % 1.0) / a.rateHz * 1e9).toLong()
    }
}
