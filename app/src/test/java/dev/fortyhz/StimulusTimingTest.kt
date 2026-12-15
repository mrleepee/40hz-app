package dev.fortyhz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

class StimulusTimingTest {

    @Test fun hapticBurstIsCentredOnCyclePeak() {
        val g = FortyHzGenerator(48_000)
        val a = FloatArray(1200); val h = FloatArray(1200)
        repeat(40 * 60) { // one minute
            g.fill(a, 1200, h)
            for (i in 300 until 900) assertEquals("frame $i silent", 0f, h[i], 0f) // phase 1/4..3/4
            assertEquals(0f, h[900], 0f)   // burst starts at phase -1/4 ...
            assertTrue(h[901] > 0f)
            assertTrue(abs(h[299]) < 0.05f) // ... and ends near zero at +1/4
        }
    }

    @Test fun amEnvelopePeaksAtPhaseZero() {
        val g = FortyHzGenerator(48_000).apply { carrierHz = 1000.0 }
        val a = FloatArray(1200)
        g.fill(a)
        val peakNear0 = (0 until 30).maxOf { abs(a[it]) } // first 25 ms of cycle start
        val mid = (585 until 615).maxOf { abs(a[it]) }
        assertTrue(peakNear0 > 0.95f); assertTrue(mid < 0.01f)
    }

    @Test fun followModeRunsAtRequestedRateAndCanBeNudged() {
        val g = FortyHzGenerator(48_000).apply { rateHz = 40.06 }
        val a = FloatArray(48_000)
        g.fill(a) // 1 s
        assertEquals(0.06, g.phase, 1e-6) // 40.06 cycles in 1 s
        g.nudgePhase(0.1)
        assertEquals(0.16, g.phase, 1e-6)
        g.rateHz = 40.0 // back to the exact integer path
        g.fill(a)
        assertEquals(0.16, g.phase, 1e-4)
    }

    @Test fun clockPhaseFollowsPublishedAnchor() {
        StimClock.update(nanos = 1_000_000_000L, phase = 0.0, rateHz = 40.0)
        assertEquals(0.0, StimClock.phaseAt(1_000_000_000L), 1e-9)
        assertEquals(0.5, StimClock.phaseAt(1_012_500_000L), 1e-9) // +12.5 ms
        assertEquals(1_025_000_000.0, StimClock.nextCycleStart(1_001_000_000L).toDouble(), 2.0)
        StimClock.update(nanos = 2_000_000_000L, phase = 0.25, rateHz = 40.06)
        assertEquals(FortyHzGenerator.frac(0.25 + 40.06), StimClock.phaseAt(3_000_000_000L), 1e-6)
        StimClock.reset()
        assertTrue(StimClock.phaseAt(0).isNaN())
    }

    @Test fun displayGridGivesThirdsAt120Hz() {
        val d = StimClock.Display(t0 = 0, framePeriodNs = 1e9 / 120.18, framesPerCycle = 3)
        assertEquals(40.06, d.rateHz, 1e-9)
        for (n in 0 until 3000) {
            val diff = FortyHzGenerator.frac(d.phaseAt((n * 1e9 / 120.18).toLong()) - (n % 3) / 3.0 + 0.5) - 0.5
            assertEquals(0.0, diff, 1e-6)
        }
    }

    @Test fun strobeIsOneFrameOnTwoOffAt120Hz() {
        assertEquals(listOf(1.0, 0.0, 0.0), (0 until 3).map { LightDrive.strobe(it / 3.0) })
    }

    @Test fun lightLevelHasSameMeanAndDepthWhateverTheVsyncOffset() {
        // At 120 Hz the display samples 3 points per 40 Hz cycle.
        for (k in 0 until 50) {
            val off = k / 50.0
            val s = (0 until 3).map { LightDrive.level(off + it / 3.0) }
            assertEquals(0.5, s.average(), 1e-9)
            // 40 Hz component amplitude via 3-point DFT
            val re = s.indices.sumOf { s[it] * cos(2 * PI * (off + it / 3.0)) } * 2 / 3
            val im = s.indices.sumOf { s[it] * kotlin.math.sin(2 * PI * (off + it / 3.0)) } * 2 / 3
            assertEquals(0.5, kotlin.math.hypot(re, im), 1e-9)
        }
    }

    @Test fun gentleModeIsIsoluminant() {
        val orange = LightDrive.Lin.of(0xFFFF8C1A.toInt())
        val blue = LightDrive.Lin.of(0xFF1A8CFF.toInt())
        val lums = listOf(0.0, 0.25, 0.5, 1.0).map { LightDrive.frameColours(LightMode.GENTLE, orange, blue, it).first.luminance }
        lums.forEach { assertEquals(lums[0], it, 1e-9) }
        // flash mode does change luminance a lot
        val on = LightDrive.frameColours(LightMode.FLASH, orange, blue, 1.0).first.luminance
        val off = LightDrive.frameColours(LightMode.FLASH, orange, blue, 0.0).first.luminance
        assertTrue(on > 20 * off)
    }

    @Test fun srgbRoundTrip() {
        for (c in 0..255) assertEquals(c, LightDrive.toSrgb(LightDrive.toLinear(c)))
    }
}
