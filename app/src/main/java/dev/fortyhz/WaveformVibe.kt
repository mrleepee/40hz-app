package dev.fortyhz

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log

/**
 * Fallback vibration when haptic-coupled audio isn't available: a repeating
 * 12 ms on / 13 ms off waveform started on an audio cycle boundary and re-aligned
 * to the audio clock every [realignSec] seconds, because the vibrator runs on its own timer.
 */
class WaveformVibe(ctx: Context, private val realignSec: Double = 10.0) {
    private val vibrator = ctx.getSystemService(VibratorManager::class.java).defaultVibrator
    @Volatile private var running = false
    private var thread: Thread? = null
    private val effect = VibrationEffect.createWaveform(longArrayOf(12, 13), intArrayOf(255, 0), 0)
    private val attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA)

    fun start() {
        if (running) return
        running = true
        thread = Thread({
            while (running) {
                val now = System.nanoTime()
                val target = StimClock.nextCycleStart(now + 5_000_000)
                if (target < 0) { try { Thread.sleep(20) } catch (_: InterruptedException) { break }; continue }
                sleepUntil(target)
                if (!running) break
                vibrator.vibrate(effect, attrs)
                Log.i(ToneService.TAG, String.format(java.util.Locale.US,
                    "waveform vibe (re)started, call late by %.2f ms", (System.nanoTime() - target) / 1e6))
                val until = System.nanoTime() + (realignSec * 1e9).toLong()
                try { while (running && System.nanoTime() < until) Thread.sleep(50) } catch (_: InterruptedException) { break }
            }
        }, "WaveformVibe").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    private fun sleepUntil(t: Long) {
        while (true) {
            val d = t - System.nanoTime()
            if (d <= 0) return
            if (d > 2_000_000) try { Thread.sleep((d - 1_000_000) / 1_000_000) } catch (_: InterruptedException) { return } else Thread.onSpinWait()
        }
    }

    fun stop() {
        running = false
        thread?.interrupt(); thread?.join(500); thread = null
        vibrator.cancel()
    }
}
