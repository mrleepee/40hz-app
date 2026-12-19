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
 * Full-screen 40 Hz light. Requests 120 Hz. When the display runs at a whole multiple of
 * 40 Hz (e.g. 120 Hz: 3 frames per cycle), the display's vsync grid becomes the master clock:
 * frame n shows phase (n mod 3)/3, so every cycle is the same three frames, and the audio
 * thread steers sound and vibration onto that grid (published via [StimClock.display]).
 * The real panel runs at ~120.18 Hz, so the stimulus is then ~40.06 Hz.
 * On other refresh rates the audio clock stays master and each frame shows the phase the
 * audio will be at when that frame reaches the screen.
 */
class LightActivity : Activity() {

    companion object {
        const val EXTRA_LIGHT_MODE = "lightmode" // max | flash | strobe | swap | gentle
        const val EXTRA_MAX_BRIGHTNESS = "maxbright"
        const val PREF_PALETTE = "palette"
        const val PREF_DEPTH_ON = "depth_on"
        const val PREF_DEPTH_AMOUNT = "depth_amount" // 0..2
        const val PREF_DEPTH_SPEED = "depth_speed"   // 0..2
        val DEPTH_AMOUNTS = floatArrayOf(0.06f, 0.10f, 0.15f)  // bindu offset, fraction of yantra radius
        val DEPTH_SPEEDS = floatArrayOf(0.15f, 0.3f, 0.5f)     // orbit revolutions per second
        val AMOUNT_LABELS = arrayOf("Low", "Medium", "High")
        val SPEED_LABELS = arrayOf("Slow", "Medium", "Fast")
        fun parseMode(s: String?) = when (s) {
            "flash" -> LightMode.FLASH; "strobe" -> LightMode.STROBE; "swap" -> LightMode.SWAP
            "max" -> LightMode.MAX; else -> LightMode.GENTLE
        }
    }

    private lateinit var yantra: YantraView
    private lateinit var overlay: LinearLayout
    private lateinit var info: TextView
    private val choreographer by lazy { Choreographer.getInstance() }
    private val stopGate = StopGate()
    private var active = false
    private var targetHz = 120f
    private var framesPerCycle = 0      // > 0 when the display grid is master
    private var gridT0 = 0L
    private var gridPeriod = 0.0        // ns, refined from presentation times
    private var gridN = 0L
    private val cycleLevels = DoubleArray(8); private var cycleLen = 0
    private var refPattern: List<Long>? = null
    private var nCycles = 0; private var nSame = 0; private var nOdd = 0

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
            lp.screenBrightness = SessionSafety.brightness(intent.getBooleanExtra(EXTRA_MAX_BRIGHTNESS, false))
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // Prefer a mode whose refresh rate is a multiple of 40 Hz, highest first.
            val modes = display.supportedModes.filter { it.physicalWidth == display.mode.physicalWidth }
            val best = modes.filter { abs(it.refreshRate / 40f - Math.round(it.refreshRate / 40f)) < 0.01f }
                .maxByOrNull { it.refreshRate } ?: modes.maxBy { it.refreshRate }
            lp.preferredDisplayModeId = best.modeId
            lp.preferredRefreshRate = best.refreshRate
            targetHz = best.refreshRate
        }
        val fpc = Math.round(targetHz / 40f)
        framesPerCycle = if (fpc >= 2 && abs(targetHz / 40f - fpc) < 0.02f) fpc else 0

        val prefs = getSharedPreferences("fortyhz", MODE_PRIVATE)
        yantra = YantraView(this).apply {
            mode = parseMode(intent.getStringExtra(EXTRA_LIGHT_MODE))
            palette = Palette.of(prefs.getString(PREF_PALETTE, null))
        }
        fun applyDepth() {
            yantra.depthOn = prefs.getBoolean(PREF_DEPTH_ON, true)
            yantra.depthAmount = DEPTH_AMOUNTS[prefs.getInt(PREF_DEPTH_AMOUNT, 1).coerceIn(0, 2)]
            yantra.depthSpeed = DEPTH_SPEEDS[prefs.getInt(PREF_DEPTH_SPEED, 1).coerceIn(0, 2)]
        }
        applyDepth()
        fun depthLabel() = if (!prefs.getBoolean(PREF_DEPTH_ON, true)) "3D depth: off"
            else "3D depth: " + AMOUNT_LABELS[prefs.getInt(PREF_DEPTH_AMOUNT, 1).coerceIn(0, 2)]
        val depthBtn = Button(this).apply {
            text = depthLabel()
            // cycles off -> low -> medium -> high -> off
            setOnClickListener {
                val on = prefs.getBoolean(PREF_DEPTH_ON, true)
                val amt = prefs.getInt(PREF_DEPTH_AMOUNT, 1)
                val e = prefs.edit()
                when {
                    !on -> e.putBoolean(PREF_DEPTH_ON, true).putInt(PREF_DEPTH_AMOUNT, 0)
                    amt >= 2 -> e.putBoolean(PREF_DEPTH_ON, false)
                    else -> e.putInt(PREF_DEPTH_AMOUNT, amt + 1)
                }
                e.apply(); applyDepth(); text = depthLabel()
            }
        }
        val speedBtn = Button(this).apply {
            text = "Orbit: " + SPEED_LABELS[prefs.getInt(PREF_DEPTH_SPEED, 1).coerceIn(0, 2)]
            setOnClickListener {
                val v = (prefs.getInt(PREF_DEPTH_SPEED, 1) + 1) % 3
                prefs.edit().putInt(PREF_DEPTH_SPEED, v).apply(); applyDepth()
                text = "Orbit: " + SPEED_LABELS[v]
            }
        }
        if (Build.VERSION.SDK_INT >= 35) yantra.requestedFrameRate = targetHz

        info = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER }
        val paletteBtn = Button(this).apply {
            text = yantra.palette.label
            setOnClickListener {
                yantra.palette = Palette.entries[(yantra.palette.ordinal + 1) % Palette.entries.size]
                text = yantra.palette.label
                prefs.edit().putString(PREF_PALETTE, yantra.palette.key).apply()
            }
        }
        val modeBtn = Button(this).apply {
            text = "Mode: ${yantra.mode.name.lowercase()}"
            setOnClickListener {
                yantra.mode = LightMode.entries[(yantra.mode.ordinal + 1) % LightMode.entries.size]
                text = "Mode: ${yantra.mode.name.lowercase()}"
            }
        }
        val stop = Button(this).apply {
            text = "Stop session"
            setOnClickListener {
                stopGate.stop(
                    blank = {
                        active = false
                        choreographer.removeVsyncCallback(vsync)
                        StimClock.display = null
                        yantra.visibility = android.view.View.INVISIBLE
                        this@LightActivity.overlay.visibility = android.view.View.GONE
                    },
                    stopPlayback = {
                        val command = ToneService.intent(this@LightActivity, ToneService.ACTION_STOP)
                        try { startService(command) } catch (_: IllegalStateException) {
                            // If starting a command is restricted, service teardown also requests stop.
                            stopService(command)
                        }
                    },
                    close = { finish() }
                )
            }
        }
        val close = Button(this).apply { text = "Close light"; setOnClickListener { finish() } }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt()); setPadding(48, 48, 48, 48)
            addView(info); addView(modeBtn); addView(paletteBtn); addView(depthBtn); addView(speedBtn); addView(close)
            visibility = android.view.View.GONE
        }
        val root = FrameLayout(this)
        root.addView(yantra)
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 160 })
        yantra.setOnClickListener {
            overlay.visibility = if (overlay.visibility == android.view.View.VISIBLE) android.view.View.GONE else android.view.View.VISIBLE
        }
        // Stop stays outside the settings overlay and never covers or flashes with its canvas.
        root.setBackgroundColor(Color.BLACK)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            addView(root, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        setContentView(column)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onResume() {
        super.onResume()
        if (stopGate.stopped) return
        active = true
        gridT0 = 0L; refPattern = null; cycleLen = 0
        statStart = 0L; lastFrameTime = 0L
        choreographer.postVsyncCallback(vsync)
    }

    override fun onPause() {
        super.onPause()
        active = false
        StimClock.display = null
        choreographer.removeVsyncCallback(vsync)
    }

    private val vsync = object : Choreographer.VsyncCallback {
        override fun onVsync(data: Choreographer.FrameData) {
            if (!active) return
            if (!ToneService.running) { finish(); return }
            if (framesPerCycle > 0 && abs(display.refreshRate - targetHz) > 1f) {
                Log.w(ToneService.TAG, "display at ${display.refreshRate} Hz, not $targetHz: audio clock stays master")
                framesPerCycle = 0; StimClock.display = null
            }
            val present = data.preferredFrameTimeline.expectedPresentationTimeNanos
            val phase = if (framesPerCycle > 0) gridPhase(present) else StimClock.phaseAt(present)
            yantra.frame(present, phase)
            record(data.frameTimeNanos, present)
            if (framesPerCycle > 0) checkPattern(LightDrive.levelFor(yantra.mode, phase))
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
    /** Phase for the frame presented at [present] on the display grid; publishes the grid. */
    private fun gridPhase(present: Long): Double {
        val nominal = 1e9 / display.refreshRate
        if (gridT0 == 0L) { gridT0 = present; gridPeriod = nominal; gridN = 0 }
        gridN = Math.round((present - gridT0) / gridPeriod)
        if (gridN >= 240) gridPeriod = (present - gridT0).toDouble() / gridN // presentation times sit on the vsync grid
        if (gridN % 60 == 0L || StimClock.display == null)
            StimClock.display = StimClock.Display(gridT0, gridPeriod, framesPerCycle)
        return (gridN % framesPerCycle).toDouble() / framesPerCycle
    }

    /** Every 40 Hz cycle should show the same levels; count cycles that differ or have dropped frames. */
    private fun checkPattern(level: Double) {
        val k = (gridN % framesPerCycle).toInt()
        if (k == 0 && cycleLen > 0) {
            val pat = (0 until cycleLen).map { Math.round(cycleLevels[it] * 1000) }
            nCycles++
            if (cycleLen != framesPerCycle) nOdd++
            else if (refPattern == null) refPattern = pat
            else if (pat == refPattern) nSame++
            cycleLen = 0
        }
        if (cycleLen < cycleLevels.size) cycleLevels[cycleLen++] = level
    }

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
                    "phaseStepErr mean=%.3f sd=%.3f max=%.3f ms phaseNow=%.3f presentLead=%.1f ms " +
                    "master=%s cycles=%d identical=%d droppedFrameCycles=%d pattern=%s",
                display.refreshRate, targetHz, yantra.mode, nFrames, mean, sd, 1000 / mean, nLate,
                sumStepErr / maxOf(nSteps, 1), stepSd, maxStepErr, phase, (present - frameTime) / 1e6,
                if (framesPerCycle > 0) String.format(java.util.Locale.US, "display(%.4f Hz)", 1e9 / (gridPeriod * framesPerCycle)) else "audio",
                nCycles, nSame, nOdd, refPattern?.joinToString("/") { (it / 1000.0).toString() } ?: "-"))
            nCycles = 0; nSame = 0; nOdd = 0
            statStart = frameTime; nFrames = 0; nLate = 0; sumInt = 0.0; sumInt2 = 0.0
            nSteps = 0; sumStepErr = 0.0; sumStepErr2 = 0.0; maxStepErr = 0.0
        }
    }
}
