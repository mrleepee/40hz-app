package dev.fortyhz

internal object SessionSafety {
    // No remembered bypass: each request to open the light requires a UI decision.
    fun withConsent(light: Boolean, prompt: (() -> Unit) -> Unit, proceed: () -> Unit) {
        if (!light) { proceed(); return }
        var accepted = false
        prompt { if (!accepted) { accepted = true; proceed() } }
    }

    // -1 delegates to the user's normal system brightness; independent of the effect.
    fun brightness(maxRequested: Boolean): Float = if (maxRequested) 1f else -1f
}

internal class StopGate {
    var stopped = false
        private set

    fun stop(blank: () -> Unit, stopPlayback: () -> Unit, close: () -> Unit) {
        if (stopped) return
        stopped = true
        try { blank() } finally { try { stopPlayback() } finally { close() } }
    }
}
