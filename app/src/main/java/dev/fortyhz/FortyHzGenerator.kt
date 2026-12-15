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

    /** Frames generated so far. */
    var frame: Long = 0
        private set

    private var carrierPhase = 0.0 // cycles, in [0, 1)

    // Click: one cycle of a 1 kHz sine, 1 ms long, zero-mean, starts and ends at 0.
    private val clickLen = sampleRate / 1000
    private val click = FloatArray(clickLen) { i -> sin(2 * PI * i / clickLen).toFloat() }

    /** Position in the current 40 Hz cycle, in frames within [0, sampleRate) scaled units. */
    private fun cyclePos(f: Long): Long = (f * stimHz) % sampleRate

    /** Fill [out] with [frames] mono samples. */
    fun fill(out: FloatArray, frames: Int = out.size) {
        val m = mode
        val fc = carrierHz / sampleRate
        for (i in 0 until frames) {
            val pos = cyclePos(frame)
            out[i] = when (m) {
                Mode.CLICK -> {
                    // index of this frame within the cycle, in frames
                    val idx = (pos / stimHz).toInt()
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
            frame++
        }
    }
}
