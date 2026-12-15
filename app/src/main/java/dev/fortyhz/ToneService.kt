package dev.fortyhz

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/** Foreground service that streams the 40 Hz signal so playback survives screen-off. */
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
        const val SAMPLE_RATE = 48_000
        private const val CHANNEL_ID = "playback"
        private const val NOTIF_ID = 1

        /** Read by the UI. */
        @Volatile var running = false
        @Volatile var remainingMs = 0L

        fun intent(ctx: Context, action: String) = Intent(ctx, ToneService::class.java).setAction(action)
    }

    private val gen = FortyHzGenerator(SAMPLE_RATE)
    @Volatile private var volume = 0.5f
    @Volatile private var stopRequested = false
    private var thread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> { applyExtras(intent); start(intent.getDoubleExtra(EXTRA_MINUTES, 30.0)) }
            ACTION_UPDATE -> applyExtras(intent)
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    private fun applyExtras(i: Intent) {
        i.getStringExtra(EXTRA_MODE)?.let { gen.mode = if (it == "click") Mode.CLICK else Mode.AM }
        if (i.hasExtra(EXTRA_CARRIER)) gen.carrierHz = i.getDoubleExtra(EXTRA_CARRIER, 440.0).coerceIn(100.0, 4000.0)
        if (i.hasExtra(EXTRA_VOLUME)) volume = i.getFloatExtra(EXTRA_VOLUME, 0.5f).coerceIn(0f, 1f)
    }

    private fun start(minutes: Double) {
        if (thread != null) return
        startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FortyHz:playback")
            .apply { acquire((minutes * 60_000).toLong() + 60_000) }
        stopRequested = false
        running = true
        val totalFrames = (minutes * 60 * SAMPLE_RATE).toLong()
        thread = Thread({ playLoop(totalFrames) }, "FortyHzAudio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun playLoop(totalFrames: Long) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val nativeRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        val minBytes = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes, 4 * 4800)) // >= 100 ms
            .build()
        Log.i(TAG, "start: rate=$SAMPLE_RATE nativeOutputRate=$nativeRate minBuf=${minBytes / 4} frames " +
            "trackBuf=${track.bufferSizeInFrames} frames mode=${gen.mode} carrier=${gen.carrierHz} totalFrames=$totalFrames")

        val chunk = 1200 // exactly one 40 Hz cycle per write
        val buf = FloatArray(chunk)
        val ts = AudioTimestamp()
        var firstTs: Pair<Long, Long>? = null
        var lastLog = 0L
        var gain = 0f
        val ramp = 1f / (0.02f * SAMPLE_RATE) // 20 ms fade in/out
        track.play()
        try {
            while (gen.frame < totalFrames) {
                val stopping = stopRequested
                gen.fill(buf)
                for (i in buf.indices) {
                    val target = if (stopping) 0f else volume
                    gain = if (gain < target) minOf(target, gain + ramp) else maxOf(target, gain - ramp)
                    buf[i] *= gain
                }
                track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
                remainingMs = (totalFrames - gen.frame) * 1000 / SAMPLE_RATE
                if (stopping && gain == 0f) break

                if (track.getTimestamp(ts)) {
                    if (firstTs == null && ts.framePosition > SAMPLE_RATE) firstTs = ts.framePosition to ts.nanoTime
                    val now = System.nanoTime()
                    if (firstTs != null && ts.nanoTime > firstTs!!.second && now - lastLog > 5_000_000_000L) {
                        lastLog = now
                        val (f0, t0) = firstTs!!
                        val rate = (ts.framePosition - f0) * 1e9 / (ts.nanoTime - t0)
                        Log.i(TAG, String.format(java.util.Locale.US,
                            "timing: written=%d played=%d measuredRate=%.3f Hz -> stim=%.5f Hz cycles=%d underruns=%d",
                            gen.frame, ts.framePosition, rate, rate * gen.stimHz / SAMPLE_RATE,
                            ts.framePosition / (SAMPLE_RATE / gen.stimHz), track.underrunCount))
                    }
                }
            }
            if (!stopRequested) track.stop() // let buffered audio drain
        } finally {
            Log.i(TAG, "end: written=${gen.frame} underruns=${track.underrunCount}")
            track.release()
            running = false
            remainingMs = 0
            thread = null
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
