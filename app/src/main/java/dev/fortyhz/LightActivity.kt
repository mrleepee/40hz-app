package dev.fortyhz

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Full-screen 40 Hz light. Each display frame asks Choreographer for its expected
 * presentation time and draws the 40 Hz phase the audio clock will be at then, so light
 * and sound are locked to the same clock. Requests 120 Hz, where one 40 Hz cycle is
 * exactly 3 frames.
 */
class LightActivity : Activity() {

    companion object {
        const val EXTRA_LIGHT_MODE = "lightmode" // flash | swap | gentle
        const val EXTRA_MAX_BRIGHTNESS = "maxbright"
        fun parseMode(s: String?) = when (s) { "swap" -> LightMode.SWAP; "gentle" -> LightMode.GENTLE; else -> LightMode.FLASH }
    }

    private lateinit var yantra: YantraView
    private lateinit var overlay: LinearLayout
    private lateinit var info: TextView
    private val choreographer by lazy { Choreographer.getInstance() }
    private var active = false
    private var targetHz = 120f

    // stats
    private var lastFrameTime = 0L
    private var lastPresent = 0L
    private var lastPhase = Double.NaN
    private var statStart = 0L
    private var nFrames = 0
    private var nLate = 0
    private var sumInt = 0.0; private var sumInt2 = 0.0
    private var nSteps = 0; private var sumStepErr = 0.0; private var sumStepErr2 = 0.0; private var maxStepErr = 0.0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.also { lp ->
            if (intent.getBooleanExtra(EXTRA_MAX_BRIGHTNESS, true)) lp.screenBrightness = 1f
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // Prefer a mode whose refresh rate is a multiple of 40 Hz, highest first.
            val modes = display.supportedModes.filter { it.physicalWidth == display.mode.physicalWidth }
            val best = modes.filter { abs(it.refreshRate / 40f - Math.round(it.refreshRate / 40f)) < 0.01f }
                .maxByOrNull { it.refreshRate } ?: modes.maxBy { it.refreshRate }
            lp.preferredDisplayModeId = best.modeId
            lp.preferredRefreshRate = best.refreshRate
            targetHz = best.refreshRate
        }

        yantra = YantraView(this).apply { mode = parseMode(intent.getStringExtra(EXTRA_LIGHT_MODE)) }
        if (Build.VERSION.SDK_INT >= 35) yantra.requestedFrameRate = targetHz

        info = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER }
        val modeBtn = Button(this).apply {
            text = "Mode: ${yantra.mode.name.lowercase()}"
            setOnClickListener {
                yantra.mode = LightMode.entries[(yantra.mode.ordinal + 1) % LightMode.entries.size]
                text = "Mode: ${yantra.mode.name.lowercase()}"
            }
        }
        val stop = Button(this).apply {
            text = "Stop session"
            setOnClickListener { startService(ToneService.intent(this@LightActivity, ToneService.ACTION_STOP)); finish() }
        }
        val close = Button(this).apply { text = "Close light"; setOnClickListener { finish() } }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt()); setPadding(48, 48, 48, 48)
            addView(info); addView(modeBtn); addView(close); addView(stop)
            visibility = android.view.View.GONE
        }
        val root = FrameLayout(this)
        root.addView(yantra)
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 160 })
        yantra.setOnClickListener {
            overlay.visibility = if (overlay.visibility == android.view.View.VISIBLE) android.view.View.GONE else android.view.View.VISIBLE
        }
        setContentView(root)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onResume() {
        super.onResume()
        active = true
        statStart = 0L; lastFrameTime = 0L
        choreographer.postVsyncCallback(vsync)
    }

    override fun onPause() {
        super.onPause()
        active = false
        choreographer.removeVsyncCallback(vsync)
    }

    private val vsync = object : Choreographer.VsyncCallback {
        override fun onVsync(data: Choreographer.FrameData) {
            if (!active) return
            if (!ToneService.running) { finish(); return }
            val present = data.preferredFrameTimeline.expectedPresentationTimeNanos
            yantra.frame(present)
            record(data.frameTimeNanos, present)
            if (overlay.visibility == android.view.View.VISIBLE && nFrames % 15 == 0) {
                val s = ToneService.remainingMs / 1000
                info.text = String.format("%d:%02d left · display %.0f Hz · vibration: %s",
                    s / 60, s % 60, display.refreshRate, ToneService.vibeMethod)
            }
            choreographer.postVsyncCallback(this)
        }
    }

    /**
     * Frame-interval and phase statistics. With 120 Hz locked to a 40 Hz clock, the
     * phase must advance exactly 1/3 cycle (8.333 ms) per frame; "stepErr" is the deviation.
     */
    private var dumped = 0
    private fun record(frameTime: Long, present: Long) {
        val phase = StimClock.phaseAt(present)
        // A short burst of per-frame expected presentation times, to compare with
        // `dumpsys SurfaceFlinger --latency` (actual presentation times).
        if (statStart != 0L && frameTime - statStart > 3_000_000_000L && dumped < 240) {
            dumped++; Log.d(ToneService.TAG, "expectedPresent=$present")
        }
        if (lastFrameTime != 0L) {
            val dt = (frameTime - lastFrameTime) / 1e6
            sumInt += dt; sumInt2 += dt * dt; nFrames++
            if (dt > 1.5 * 1000 / targetHz) nLate++
            if (!phase.isNaN() && !lastPhase.isNaN()) {
                val frames = ((present - lastPresent) * targetHz / 1e9).roundToLong().coerceAtLeast(1)
                var step = (phase - lastPhase + 1) % 1.0 // cycles
                val expected = (frames * 40.0 / targetHz) % 1.0
                var err = (step - expected) * 25.0 // ms
                if (err > 12.5) err -= 25.0; if (err < -12.5) err += 25.0
                sumStepErr += err; sumStepErr2 += err * err; nSteps++
                if (abs(err) > maxStepErr) maxStepErr = abs(err)
            }
        } else statStart = frameTime
        lastFrameTime = frameTime; lastPresent = present; lastPhase = phase
        if (frameTime - statStart > 5_000_000_000L && nFrames > 0) {
            val mean = sumInt / nFrames
            val sd = sqrt((sumInt2 / nFrames - mean * mean).coerceAtLeast(0.0))
            val stepSd = if (nSteps > 0) sqrt((sumStepErr2 / nSteps - (sumStepErr / nSteps).let { it * it }).coerceAtLeast(0.0)) else Double.NaN
            Log.i(ToneService.TAG, String.format(java.util.Locale.US,
                "light: display=%.2f Hz requested=%.0f mode=%s frames=%d meanInterval=%.3f ms (sd %.3f) -> %.2f fps late=%d " +
                    "phaseStepErr mean=%.3f sd=%.3f max=%.3f ms phaseNow=%.3f presentLead=%.1f ms",
                display.refreshRate, targetHz, yantra.mode, nFrames, mean, sd, 1000 / mean, nLate,
                sumStepErr / maxOf(nSteps, 1), stepSd, maxStepErr, phase, (present - frameTime) / 1e6))
            statStart = frameTime; nFrames = 0; nLate = 0; sumInt = 0.0; sumInt2 = 0.0
            nSteps = 0; sumStepErr = 0.0; sumStepErr2 = 0.0; maxStepErr = 0.0
        }
    }
}
