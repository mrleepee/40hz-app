package dev.fortyhz

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Diagnostic: measures the phone's own vibration with the accelerometer and reports,
 * every 5 s, the strength of the 40 Hz component, its frequency, and its phase lag
 * relative to the audio clock ([StimClock]). A stable lag means vibration is locked to
 * the sound; a changing lag means drift.
 */
class VibeProbe(ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val thread = HandlerThread("VibeProbe").apply { start() }
    private val handler = Handler(thread.looper)
    private val t = LongArray(20_000)
    private val x = FloatArray(20_000)
    private var n = 0
    private var windowStart = 0L
    // SensorEvent.timestamp is elapsedRealtimeNanos; StimClock uses CLOCK_MONOTONIC.
    private var bootOffset = 0L
    private var lastLag = Double.NaN

    fun start() {
        bootOffset = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(this, acc, SensorManager.SENSOR_DELAY_FASTEST, handler)
    }

    fun stop() {
        sm.unregisterListener(this)
        thread.quitSafely()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val mono = e.timestamp - bootOffset
        if (n == 0) windowStart = mono
        if (n < t.size) {
            t[n] = mono
            x[n] = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
            n++
        }
        if (mono - windowStart >= 5_000_000_000L) { analyse(); n = 0 }
    }

    private fun analyse() {
        if (!StimClock.isLocked || n < 100) return
        // Buzz envelope: first difference (keeps the 80-200 Hz carrier, suppresses gravity and
        // slow motion), squared. Its 40 Hz component, referenced to the audio clock, is the
        // 40 Hz pulsing of the vibration.
        val m = n - 1
        val e = DoubleArray(m) { val d = (x[it + 1] - x[it]).toDouble(); d * d }
        val eMean = e.average()
        var re = 0.0; var im = 0.0
        for (k in 0 until m) {
            val ph = 2 * PI * StimClock.phaseAt(t[k + 1])
            re += (e[k] - eMean) * cos(ph); im -= (e[k] - eMean) * sin(ph)
        }
        val depth = 2 * hypot(re, im) / m / eMean // 0 = steady buzz, 1 = fully pulsed
        val lagMs = ((-atan2(im, re) / (2 * PI) + 1) % 1.0) * 25.0
        // Frequency of the envelope's strongest component near 40 Hz (absolute time).
        var bestF = 0.0; var bestM = -1.0
        var f = 38.0
        while (f <= 42.0) {
            var r = 0.0; var i = 0.0
            for (k in 0 until m) { val w = 2 * PI * f * (t[k + 1] - t[0]) / 1e9; r += (e[k] - eMean) * cos(w); i -= (e[k] - eMean) * sin(w) }
            val mm = hypot(r, i); if (mm > bestM) { bestM = mm; bestF = f }
            f += 0.01
        }
        val rate = (n - 1) * 1e9 / (t[n - 1] - t[0])
        val drift = if (lastLag.isNaN()) Double.NaN else ((lagMs - lastLag + 37.5) % 25.0) - 12.5 // wrap to ±12.5 ms
        lastLag = lagMs
        Log.i(ToneService.TAG, String.format(java.util.Locale.US,
            "vibe probe: accelRate=%.0f Hz buzz=%.3f m/s2 pulseDepth40=%.2f envelopePeak=%.2f Hz lagVsAudio=%.2f ms (change %+.2f ms in 5 s)",
            rate, sqrt(eMean), depth, bestF, lagMs, drift))
    }
}
