package dev.fortyhz

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class Mode { CLICK, AM }

/**
 * Sample-accurate 40 Hz signal source.
 *
 * Timing comes only from the frame counter [frame]: the position within the
 * 40 Hz cycle is (frame * 40) mod sampleRate, computed in integer arithmetic,
 * so there is no accumulated drift. At 48 kHz one cycle is exactly 1200 frames.
 */
class FortyHzGenerator(val sampleRate: Int = 48_000, val stimHz: Int = 40) {

    @Volatile var mode: Mode = Mode.AM
    @Volatile var carrierHz: Double = 440.0

    /**
     * Haptic carrier, cycles per 40 Hz period. 4 -> 160 Hz. Measured with the accelerometer on a
     * Pixel 9 (LRA resonance 133 Hz), 160 Hz gave the strongest buzz with ~0.8 pulse depth at 40 Hz.
     */
    var hapticCyclesPerPeriod = 4

    /** Frames generated so far. */
    var frame: Long = 0
        private set

    private var carrierPhase = 0.0 // cycles, in [0, 1)

    // Click: one cycle of a 1 kHz sine, 1 ms long, zero-mean, starts and ends at 0.
    private val clickLen = sampleRate / 1000
    private val click = FloatArray(clickLen) { i -> sin(2 * PI * i / clickLen).toFloat() }

    /** Position in the current 40 Hz cycle, in units of 1/sampleRate of a cycle. */
    private fun cyclePos(f: Long): Long = (f * stimHz) % sampleRate

    /**
     * Fill [audio] (and [haptic] if given) with [frames] mono samples each.
     * The haptic signal is a burst of [hapticCyclesPerPeriod]/2 carrier cycles during the
     * first half of every 40 Hz period, so it starts and ends at zero.
     */
    fun fill(audio: FloatArray, frames: Int = audio.size, haptic: FloatArray? = null) {
        val m = mode
        val fc = carrierHz / sampleRate
        for (i in 0 until frames) {
            val pos = cyclePos(frame)
            audio[i] = when (m) {
                Mode.CLICK -> {
                    val idx = (pos / stimHz).toInt() // frame index within the cycle
                    if (idx < clickLen) click[idx] else 0f
                }
                Mode.AM -> {
                    val env = 0.5 * (1.0 - cos(2 * PI * pos / sampleRate))
                    val s = sin(2 * PI * carrierPhase)
                    carrierPhase += fc
                    if (carrierPhase >= 1.0) carrierPhase -= 1.0
                    (env * s).toFloat()
                }
            }
            if (haptic != null) {
                val p = pos.toDouble() / sampleRate
                haptic[i] = if (p < 0.5) sin(2 * PI * hapticCyclesPerPeriod * p).toFloat() else 0f
            }
            frame++
        }
    }
}
