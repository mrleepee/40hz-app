package dev.fortyhz

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/**
 * Foreground service that owns the session: it streams audio (and, where the phone
 * supports it, a haptic channel in the same stream) and publishes the audio clock
 * through [StimClock] so the light screen can lock to it. Keeps running with the screen off.
 */
class ToneService : Service() {

    companion object {
        const val TAG = "FortyHz"
        const val ACTION_START = "dev.fortyhz.START"
        const val ACTION_UPDATE = "dev.fortyhz.UPDATE"
        const val ACTION_STOP = "dev.fortyhz.STOP"
        const val EXTRA_MODE = "mode"         // "click" | "am"
        const val EXTRA_CARRIER = "carrier"   // Hz
        const val EXTRA_VOLUME = "volume"     // 0..1
        const val EXTRA_MINUTES = "minutes"   // session length
        const val EXTRA_SOUND = "sound"       // boolean
        const val EXTRA_VIBE = "vibe"         // boolean
        const val EXTRA_FORCE_WAVEFORM = "forcewave" // debug: skip haptic-coupled audio
        const val EXTRA_PROBE = "probe"       // debug: accelerometer vibration probe
        const val SAMPLE_RATE = StimClock.SAMPLE_RATE
        private const val CHANNEL_OUT_HAPTIC_A = 0x20000000 // AudioFormat hidden constant
        private const val CHANNEL_ID = "playback"
        private const val NOTIF_ID = 1

        /** Read by the UI. */
        @Volatile var running = false
        @Volatile var remainingMs = 0L
        @Volatile var vibeMethod = "off"

        fun intent(ctx: Context, action: String) = Intent(ctx, ToneService::class.java).setAction(action)
    }

    private val gen = FortyHzGenerator(SAMPLE_RATE)
    @Volatile private var volume = 0.5f
    @Volatile private var soundOn = true
    @Volatile private var vibeOn = false
    @Volatile private var stopRequested = false
    private var forceWaveform = false
    private var probeOn = false

    private var thread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var waveVibe: WaveformVibe? = null
    private var probe: VibeProbe? = null
    private var hapticTrack = false
    @Volatile private var restartHapticsAt = 0L

    /**
     * Android cancels app vibrations that are running when the screen turns off (this also
     * mutes the haptic channel), but allows ones that start afterwards. So shortly after
     * screen-off we replace the track with a new one, which starts a fresh haptic session.
     * The generator's frame counter carries on, and [frameBase] keeps the clock continuous.
     */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (hapticTrack) restartHapticsAt = System.nanoTime() + 500_000_000L
            waveVibe?.let { it.stop(); it.start() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                forceWaveform = intent.getBooleanExtra(EXTRA_FORCE_WAVEFORM, false)
                probeOn = intent.getBooleanExtra(EXTRA_PROBE, false)
                applyExtras(intent)
                start(intent.getDoubleExtra(EXTRA_MINUTES, 30.0))
            }
            ACTION_UPDATE -> { applyExtras(intent); syncWaveformVibe() }
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    private fun applyExtras(i: Intent) {
        i.getStringExtra(EXTRA_MODE)?.let { gen.mode = if (it == "click") Mode.CLICK else Mode.AM }
        if (i.hasExtra(EXTRA_CARRIER)) gen.carrierHz = i.getDoubleExtra(EXTRA_CARRIER, 440.0).coerceIn(100.0, 4000.0)
        if (i.hasExtra(EXTRA_VOLUME)) volume = i.getFloatExtra(EXTRA_VOLUME, 0.5f).coerceIn(0f, 1f)
        if (i.hasExtra(EXTRA_SOUND)) soundOn = i.getBooleanExtra(EXTRA_SOUND, true)
        if (i.hasExtra("hapticcycles")) gen.hapticCyclesPerPeriod = i.getIntExtra("hapticcycles", 3)
        if (i.hasExtra(EXTRA_VIBE)) vibeOn = i.getBooleanExtra(EXTRA_VIBE, false)
    }

    private fun start(minutes: Double) {
        if (thread != null) return
        startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FortyHz:playback")
            .apply { acquire((minutes * 60_000).toLong() + 60_000) }
        stopRequested = false
        running = true
        if (probeOn) probe = VibeProbe(this).also { it.start() }
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        val totalFrames = (minutes * 60 * SAMPLE_RATE).toLong()
        thread = Thread({ playLoop(totalFrames) }, "FortyHzAudio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun buildTrack(withHaptics: Boolean): AudioTrack {
        val mask = AudioFormat.CHANNEL_OUT_MONO or (if (withHaptics) CHANNEL_OUT_HAPTIC_A else 0)
        val channels = if (withHaptics) 2 else 1
        val minBytes = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .apply { if (withHaptics) setHapticChannelsMuted(false) }
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(mask)
                .build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes * channels, 4 * channels * 4800)) // >= 100 ms
            .build()
    }

    /** Waveform vibration runs only when vibration is on and there is no haptic channel. */
    private fun syncWaveformVibe() {
        if (!running) return
        val want = vibeOn && !hapticTrack
        if (want && waveVibe == null) waveVibe = WaveformVibe(this).also { it.start() }
        if (!want) { waveVibe?.stop(); waveVibe = null }
        vibeMethod = when { !vibeOn -> "off"; hapticTrack -> "haptic audio channel"; else -> "vibrator waveform" }
    }

    private fun playLoop(totalFrames: Long) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val nativeRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        val hapticSupported = AudioManager.isHapticPlaybackSupported()
        val withHaptics = if (hapticSupported && !forceWaveform) {
            try { buildTrack(true) } catch (e: Exception) { Log.w(TAG, "haptic track failed: $e"); null }
        } else null
        hapticTrack = withHaptics != null
        var track: AudioTrack = withHaptics ?: buildTrack(false)
        var frameBase = 0L // generator frame at which the current track started
        val ch = if (hapticTrack) 2 else 1
        StimClock.reset()
        syncWaveformVibe()
        Log.i(TAG, "start: rate=$SAMPLE_RATE nativeOutputRate=$nativeRate hapticSupported=$hapticSupported " +
            "hapticTrack=$hapticTrack channels=${track.channelCount} trackBuf=${track.bufferSizeInFrames} frames " +
            "mode=${gen.mode} sound=$soundOn vibe=$vibeOn totalFrames=$totalFrames")

        val chunk = StimClock.FRAMES_PER_CYCLE // exactly one 40 Hz cycle per write
        val audio = FloatArray(chunk)
        val haptic = if (hapticTrack) FloatArray(chunk) else null
        val out = FloatArray(chunk * ch)
        val ts = AudioTimestamp()
        var firstTs: Pair<Long, Long>? = null
        var lastLog = 0L
        // Phase history of generated chunks, to know which phase the output is presenting.
        val hFrame = LongArray(64); val hPhase = DoubleArray(64); val hRate = DoubleArray(64); var hN = 0
        fun phaseAtFrame(f: Long): Pair<Double, Double>? {
            for (j in 0 until minOf(hN, 64)) {
                val k = (hN - 1 - j) % 64
                if (hFrame[k] <= f) return FortyHzGenerator.frac(hPhase[k] + (f - hFrame[k]) * hRate[k] / SAMPLE_RATE) to hRate[k]
            }
            return null
        }
        // Display-follow loop state
        var following = false
        var holdUntilFrame = 0L
        var errN = 0; var errSum = 0.0; var errMax = 0.0
        var gain = 0f; var sGain = 0f; var hGain = 0f
        val ramp = 1f / (0.02f * SAMPLE_RATE) // 20 ms fades
        fun toward(v: Float, target: Float) = if (v < target) minOf(target, v + ramp) else maxOf(target, v - ramp)
        track.play()
        try {
            while (gen.frame < totalFrames) {
                val stopping = stopRequested
                hFrame[hN % 64] = gen.frame; hPhase[hN % 64] = gen.phase; hRate[hN % 64] = gen.rateHz; hN++
                gen.fill(audio, chunk, haptic)
                val sTarget = if (soundOn) volume else 0f
                val hTarget = if (vibeOn) 1f else 0f
                for (i in 0 until chunk) {
                    gain = toward(gain, if (stopping) 0f else 1f)
                    sGain = toward(sGain, sTarget); hGain = toward(hGain, hTarget)
                    out[i * ch] = audio[i] * sGain * gain
                    if (haptic != null) out[i * ch + 1] = haptic[i] * hGain * gain
                }
                track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
                remainingMs = (totalFrames - gen.frame) * 1000 / SAMPLE_RATE
                if (stopping && gain == 0f) break
                val r = restartHapticsAt
                if (r != 0L && System.nanoTime() >= r) {
                    restartHapticsAt = 0L
                    track.pause(); track.flush(); track.release()
                    track = buildTrack(true)
                    frameBase = gen.frame
                    firstTs = null
                    track.play()
                    Log.i(TAG, "screen off: new track to keep haptics running, frameBase=$frameBase")
                }

                if (track.getTimestamp(ts)) {
                    val played = frameBase + ts.framePosition
                    val pr = phaseAtFrame(played)
                    if (pr != null) {
                        StimClock.update(ts.nanoTime, pr.first, pr.second)
                        // Follow the display when the light screen is master: steer the
                        // generator so the phase presented now matches the display grid.
                        val d = StimClock.display
                        if (d != null) {
                            val err = FortyHzGenerator.frac(d.phaseAt(ts.nanoTime) - pr.first + 0.5) - 0.5 // cycles
                            if (!following) {
                                following = true
                                gen.rateHz = d.rateHz
                                gen.fill(FloatArray(0), 0) // switch generator to follow mode
                                gen.nudgePhase(err)
                                holdUntilFrame = gen.frame
                                Log.i(TAG, String.format(java.util.Locale.US,
                                    "follow display: rate=%.4f Hz, initial jump %.2f ms", d.rateHz, err * 1000 / d.rateHz))
                            } else if (played > holdUntilFrame) {
                                // proportional correction, at most +-0.2 Hz; time constant ~1 s
                                gen.rateHz = d.rateHz + (err * 1.0).coerceIn(-0.2, 0.2)
                                val ms = err * 1000 / d.rateHz
                                errN++; errSum += kotlin.math.abs(ms); errMax = maxOf(errMax, kotlin.math.abs(ms))
                            }
                        } else if (following) {
                            following = false
                            gen.rateHz = StimClock.STIM_HZ.toDouble()
                            Log.i(TAG, "light closed: back to exact 40 Hz audio clock")
                        }
                    }
                    if (firstTs == null && ts.framePosition > SAMPLE_RATE) firstTs = played to ts.nanoTime
                    val now = System.nanoTime()
                    val f0 = firstTs
                    if (f0 != null && ts.nanoTime > f0.second && now - lastLog > 5_000_000_000L) {
                        lastLog = now
                        val rate = (played - f0.first) * 1e9 / (ts.nanoTime - f0.second)
                        Log.i(TAG, String.format(java.util.Locale.US,
                            "timing: written=%d played=%d outputRate=%.3f Hz stim=%.5f Hz master=%s lockErr mean=%.3f max=%.3f ms underruns=%d",
                            gen.frame, played, rate, gen.rateHz * rate / SAMPLE_RATE,
                            if (following) "display" else "audio", if (errN > 0) errSum / errN else Double.NaN,
                            if (errN > 0) errMax else Double.NaN, track.underrunCount))
                        errN = 0; errSum = 0.0; errMax = 0.0
                    }
                }
            }
            if (!stopRequested) track.stop() // let buffered audio drain
        } finally {
            Log.i(TAG, "end: written=${gen.frame} underruns=${track.underrunCount}")
            track.release()
            StimClock.reset()
            running = false
            remainingMs = 0
            thread = null
            runCatching { unregisterReceiver(screenOff) }
            waveVibe?.stop(); waveVibe = null
            probe?.stop(); probe = null
            vibeMethod = "off"
            wakeLock?.let { if (it.isHeld) it.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopPlayback() {
        if (thread == null) { stopSelf(); return }
        stopRequested = true
    }

    override fun onDestroy() {
        stopRequested = true
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("40 Hz stimulation running")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }
}
