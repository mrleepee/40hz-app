package dev.fortyhz

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

enum class Mode { CLICK, AM }

/**
 * 40 Hz signal source. Phase 0 of each cycle is the stimulus peak for every output:
 * the click starts there, the AM envelope is loudest there, the haptic burst is centred
 * there, and the light is brightest there.
 *
 * Two ways of keeping time:
 *  - exact (default, [rateHz] == 40): phase comes from an integer counter, so a cycle is
 *    exactly 1200 frames at 48 kHz with no drift at all;
 *  - follow ([rateHz] set to something else, e.g. 40.06 Hz to match a 120.18 Hz display):
 *    phase is a double accumulator, which [nudgePhase] can also shift.
 */
class FortyHzGenerator(val sampleRate: Int = 48_000, val stimHz: Int = 40) {

    @Volatile var mode: Mode = Mode.AM
    @Volatile var carrierHz: Double = 440.0
    /** Stimulation frequency. Exactly [stimHz] selects the drift-free integer path. */
    @Volatile var rateHz: Double = stimHz.toDouble()

    /**
     * Haptic carrier, cycles per 40 Hz period. 4 -> 160 Hz. Measured with the accelerometer on a
     * Pixel 9 (LRA resonance 133 Hz), 160 Hz gave the strongest buzz with ~0.8 pulse depth at 40 Hz.
     */
    var hapticCyclesPerPeriod = 4

    /** Frames generated so far. */
    var frame: Long = 0
        private set

    private var exact = true
    private var pos: Long = 0     // exact mode: phase = pos / sampleRate
    private var ph = 0.0          // follow mode: phase in cycles [0, 1)
    private var carrierPhase = 0.0

    /** Phase (cycles) of the next frame to be generated. */
    val phase: Double get() = if (exact) pos.toDouble() / sampleRate else ph

    // Click: one cycle of a 1 kHz sine, 1 ms long, zero-mean, starts and ends at 0.
    private val clickLen = sampleRate / 1000
    private val click = FloatArray(clickLen) { i -> sin(2 * PI * i / clickLen).toFloat() }

    /** Shift the phase by [dp] cycles (follow mode only). */
    fun nudgePhase(dp: Double) {
        if (exact) return
        ph = frac(ph + dp)
    }

    /** Fill [audio] (and [haptic] if given) with [frames] mono samples each. */
    fun fill(audio: FloatArray, frames: Int = audio.size, haptic: FloatArray? = null) {
        val m = mode
        val fc = carrierHz / sampleRate
        val r = rateHz
        val wantExact = r == stimHz.toDouble()
        if (wantExact != exact) {
            if (wantExact) pos = (ph * sampleRate).roundToLong() % sampleRate else ph = pos.toDouble() / sampleRate
            exact = wantExact
        }
        val step = r / sampleRate
        val cycleLen = sampleRate / r
        for (i in 0 until frames) {
            val p = if (exact) pos.toDouble() / sampleRate else ph
            audio[i] = when (m) {
                Mode.CLICK -> {
                    val idx = if (exact) (pos / stimHz).toInt() else (p * cycleLen).toInt()
                    if (idx < clickLen) click[idx] else 0f
                }
                Mode.AM -> {
                    val env = 0.5 * (1.0 + cos(2 * PI * p))
                    val s = sin(2 * PI * carrierPhase)
                    carrierPhase += fc
                    if (carrierPhase >= 1.0) carrierPhase -= 1.0
                    (env * s).toFloat()
                }
            }
            if (haptic != null) {
                // half-cycle burst centred on phase 0: from -1/4 to +1/4
                val q = frac(p + 0.25)
                haptic[i] = if (q < 0.5) sin(2 * PI * hapticCyclesPerPeriod * q).toFloat() else 0f
            }
            if (exact) pos = (pos + stimHz) % sampleRate else { ph += step; if (ph >= 1.0) ph -= 1.0 }
            frame++
        }
    }

    companion object {
        fun frac(x: Double): Double { val f = x - kotlin.math.floor(x); return if (f >= 1.0) 0.0 else f }
    }
}
