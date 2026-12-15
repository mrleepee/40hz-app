package dev.fortyhz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

class StimulusTimingTest {

    @Test fun hapticBurstsStartEvery1200FramesAndEndAtZero() {
        val g = FortyHzGenerator(48_000)
        val a = FloatArray(1200); val h = FloatArray(1200)
        repeat(40 * 60) { cycle -> // one minute
            g.fill(a, 1200, h)
            assertEquals("cycle $cycle starts at 0", 0f, h[0], 0f)
            assertTrue(h[1] > 0f)
            for (i in 600 until 1200) assertEquals(0f, h[i], 0f) // silent second half
            assertTrue(abs(h[599]) < 0.05f) // last sample before the burst ends at a zero crossing
        }
    }

    @Test fun clockPhaseFollowsAudioFrames() {
        StimClock.update(frame = 48_000, nanos = 1_000_000_000L)
        assertEquals(0.0, StimClock.phaseAt(1_000_000_000L), 1e-9)
        assertEquals(0.5, StimClock.phaseAt(1_012_500_000L), 1e-9) // +12.5 ms
        // next cycle start after +1 ms is +25 ms
        assertEquals(1_025_000_000L, StimClock.nextCycleStart(1_001_000_000L))
        // 120 Hz frames advance exactly a third of a cycle
        val step = (StimClock.phaseAt(1_008_333_333L) - StimClock.phaseAt(1_000_000_000L))
        assertEquals(1.0 / 3, step, 1e-6)
        StimClock.reset()
        assertTrue(StimClock.phaseAt(0).isNaN())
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
