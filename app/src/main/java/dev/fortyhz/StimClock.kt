package dev.fortyhz

/**
 * The one timebase for sound, light and vibration: the audio output clock.
 *
 * The audio thread publishes AudioTrack timestamps (frame N was presented at
 * CLOCK_MONOTONIC time T). Anyone can then ask which 40 Hz phase is being presented
 * at a given System.nanoTime()-based instant, e.g. a display frame's expected
 * presentation time.
 */
object StimClock {
    const val SAMPLE_RATE = 48_000
    const val STIM_HZ = 40
    const val FRAMES_PER_CYCLE = SAMPLE_RATE / STIM_HZ // 1200

    private class Anchor(val frame: Long, val nanos: Long)
    @Volatile private var anchor: Anchor? = null

    fun update(frame: Long, nanos: Long) { anchor = Anchor(frame, nanos) }
    fun reset() { anchor = null }
    val isLocked get() = anchor != null

    /** Audio frame position being presented at [nanos], or NaN if no timestamp yet. */
    fun frameAt(nanos: Long): Double {
        val a = anchor ?: return Double.NaN
        return a.frame + (nanos - a.nanos) * SAMPLE_RATE / 1e9
    }

    /** 40 Hz phase in cycles [0, 1) presented at [nanos], or NaN. */
    fun phaseAt(nanos: Long): Double = phaseOfFrame(frameAt(nanos))

    fun phaseOfFrame(f: Double): Double {
        if (f.isNaN()) return Double.NaN
        val p = (f / FRAMES_PER_CYCLE) % 1.0
        return if (p < 0) p + 1.0 else p
    }

    /** CLOCK_MONOTONIC time of the next cycle start (phase 0) at or after [nanos]. */
    fun nextCycleStart(nanos: Long): Long {
        val a = anchor ?: return -1
        val f = frameAt(nanos)
        val next = kotlin.math.ceil(f / FRAMES_PER_CYCLE) * FRAMES_PER_CYCLE
        return a.nanos + ((next - a.frame) * 1e9 / SAMPLE_RATE).toLong()
    }
}
