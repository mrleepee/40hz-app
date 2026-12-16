package dev.fortyhz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {

    @Test fun gentleModeIsIsoluminantForEveryPaletteAndDrift() {
        for (p in Palette.entries) for (t in listOf(0.0, 7.5, 15.0, 30.0, 45.0)) {
            val (a, b) = LightDrive.baseColours(p, t)
            val lums = (0..10).map { LightDrive.frameColours(LightMode.GENTLE, a, b, it / 10.0) }
                .flatMap { listOf(it.first.luminance, it.second.luminance) }
            lums.forEach { assertEquals("$p at $t s", lums[0], it, 1e-9) }
            // matched level equals the dimmer colour of the pair, so nothing is boosted
            assertEquals(minOf(a.luminance, b.luminance), lums[0], 1e-9)
        }
    }

    @Test fun pairsNeedRealMatchingWhereExpected() {
        val (yellow, purple) = LightDrive.baseColours(Palette.PURPLE_YELLOW, 0.0)
        assertTrue("yellow far brighter than purple", yellow.luminance > 4 * purple.luminance)
        val (red, green) = LightDrive.baseColours(Palette.RED_GREEN, 0.0)
        assertTrue("green brighter than red", green.luminance > red.luminance)
    }

    @Test fun hsvMatchesKnownColours() {
        assertEquals(0xFFFF0000.toInt(), LightDrive.hsvToArgb(0f, 1f, 1f))
        assertEquals(0xFF00FF00.toInt(), LightDrive.hsvToArgb(120f, 1f, 1f))
        assertEquals(0xFF0000FF.toInt(), LightDrive.hsvToArgb(240f, 1f, 1f))
        assertEquals(0xFFFF0000.toInt(), LightDrive.hsvToArgb(-360f, 1f, 1f)) // wraps
        assertEquals(0xFF808080.toInt(), LightDrive.hsvToArgb(77f, 0f, 0.5f))
    }

    @Test fun paletteKeysRoundTrip() {
        Palette.entries.forEach { assertEquals(it, Palette.of(it.key)) }
        assertEquals(Palette.ORANGE_BLUE, Palette.of(null))
    }
}

class MaxModeTest {
    @Test fun maxIsOneFrameOnTwoOff() {
        assertEquals(listOf(1.0, 0.0, 0.0), (0 until 3).map { LightDrive.levelFor(LightMode.MAX, it / 3.0) })
    }

    @Test fun maxFieldIsBrightAndRedGreenAvoidsRed() {
        for (p in Palette.entries) for (t in listOf(0.0, 15.0, 45.0)) {
            val (field, figure) = LightDrive.maxColours(p, t)
            assertTrue("$p field bright", field.luminance > 0.15)
            if (p == Palette.RED_GREEN) {
                for (c in listOf(field, figure)) assertTrue("$p no red-dominant colour", c.r < maxOf(c.g, c.b))
            }
        }
    }
}
