package dev.fortyhz

import org.junit.Assert.*
import org.junit.Test

class SessionSafetyTest {
    @Test fun audioOnlyDoesNotPromptForLight() {
        var started = false
        SessionSafety.withConsent(false, { fail("unexpected light prompt") }) { started = true }
        assertTrue(started)
    }
    @Test fun dismissedLightRequestDoesNotStart() {
        SessionSafety.withConsent(true, { /* user dismisses */ }) { fail("unexpected start") }
    }
    @Test fun everyLightEntryRequiresFreshDecisionAndStartsOnlyOnce() {
        var prompts = 0; var starts = 0
        repeat(2) {
            SessionSafety.withConsent(true, { allow -> prompts++; allow(); allow() }) { starts++ }
        }
        assertEquals(2, prompts); assertEquals(2, starts)
    }
    @Test fun brightnessIsOptIn() {
        assertEquals(-1f, SessionSafety.brightness(false), 0f)
        assertEquals(1f, SessionSafety.brightness(true), 0f)
    }
    @Test fun stopBlanksBeforeDispatchAndIgnoresRepeatedTap() {
        val events = mutableListOf<String>(); val gate = StopGate()
        repeat(2) {
            gate.stop({ events += "blank" }, { events += "stop" }, { events += "close" })
        }
        assertEquals(listOf("blank","stop","close"),events)
        assertTrue(gate.stopped)
    }
    @Test fun stopStillClosesOnDispatchFailure() {
        var closed = false
        runCatching { StopGate().stop({}, { error("unavailable") }, { closed = true }) }
        assertTrue(closed)
    }
}
