package dev.fortyhz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class FortyHzGeneratorTest {

    private fun render(mode: Mode, seconds: Int): FloatArray {
        val g = FortyHzGenerator(48_000).apply { this.mode = mode; carrierHz = 440.0 }
        val out = FloatArray(48_000 * seconds)
        val chunk = FloatArray(1200)
        var i = 0
        while (i < out.size) { g.fill(chunk); chunk.copyInto(out, i); i += chunk.size }
        return out
    }

    /** Magnitude of the DFT bin at [hz] over the whole signal (Goertzel-style direct sum). */
    private fun mag(x: DoubleArray, hz: Double, sr: Int): Double {
        var re = 0.0; var im = 0.0
        for (n in x.indices) { val w = 2 * PI * hz * n / sr; re += x[n] * cos(w); im -= x[n] * sin(w) }
        return hypot(re, im) / x.size
    }

    @Test fun clickOnsetsEvery1200FramesWithNoDrift() {
        val x = render(Mode.CLICK, 600) // 10 minutes
        val onsets = (1 until x.size).filter { x[it - 1] == 0f && x[it] > 0f }
        assertEquals(40 * 600, onsets.size)
        onsets.forEachIndexed { k, n -> assertEquals(k * 1200 + 1, n) }
    }

    @Test fun amEnvelopeIsExactly40Hz() {
        val x = render(Mode.AM, 10)
        val sq = DoubleArray(x.size) { x[it].toDouble() * x[it] } // demodulate
        val at40 = mag(sq, 40.0, 48_000)
        assertTrue(at40 > 50 * mag(sq, 39.9, 48_000))
        assertTrue(at40 > 50 * mag(sq, 40.1, 48_000))
        // envelope period: energy pattern repeats every 1200 frames
        val a = (0 until 1200).sumOf { sq[it] }
        val b = (1200 * 399 until 1200 * 400).sumOf { sq[it] }
        assertEquals(a, b, 1e-3)
    }
}
