package dev.fortyhz

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var modeGroup: RadioGroup
    private lateinit var carrierBar: SeekBar
    private lateinit var carrierLabel: TextView
    private lateinit var volumeBar: SeekBar
    private lateinit var volumeLabel: TextView
    private lateinit var minutesField: EditText
    private lateinit var startStop: Button
    private lateinit var status: TextView
    private val ui = Handler(Looper.getMainLooper())

    private val carrierMin = 400
    private val carrierMax = 1000

    private val mode get() = if (modeGroup.checkedRadioButtonId == R_CLICK) "click" else "am"
    private val carrier get() = (carrierMin + carrierBar.progress).toDouble()
    private val volume get() = volumeBar.progress / 100f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        handleAutostart(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAutostart(intent)
    }

    /** For testing over adb: am start -n dev.fortyhz/.MainActivity --ez autostart true --es mode am --ef minutes 1 */
    private fun handleAutostart(i: Intent?) {
        if (i?.getBooleanExtra("autostart", false) != true) return
        i.getStringExtra("mode")?.let { modeGroup.check(if (it == "click") R_CLICK else R_AM) }
        if (i.hasExtra("carrier")) carrierBar.progress = i.getIntExtra("carrier", 440) - carrierMin
        if (i.hasExtra("minutes")) minutesField.setText(i.getFloatExtra("minutes", 30f).toString())
        if (i.hasExtra("volume")) volumeBar.progress = i.getIntExtra("volume", 50)
        if (!ToneService.running) start()
    }

    override fun onResume() { super.onResume(); tick.run() }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    private val tick = object : Runnable {
        override fun run() {
            if (ToneService.running) {
                val s = ToneService.remainingMs / 1000
                status.text = String.format("Playing · %d:%02d left", s / 60, s % 60)
                startStop.text = "Stop"
            } else {
                status.text = "Stopped"
                startStop.text = "Start"
            }
            ui.postDelayed(this, 250)
        }
    }

    private fun start() {
        val minutes = minutesField.text.toString().toDoubleOrNull()?.takeIf { it > 0 } ?: 30.0
        startForegroundService(ToneService.intent(this, ToneService.ACTION_START)
            .putExtra(ToneService.EXTRA_MODE, mode)
            .putExtra(ToneService.EXTRA_CARRIER, carrier)
            .putExtra(ToneService.EXTRA_VOLUME, volume)
            .putExtra(ToneService.EXTRA_MINUTES, minutes))
    }

    private fun pushUpdate() {
        if (!ToneService.running) return
        startService(ToneService.intent(this, ToneService.ACTION_UPDATE)
            .putExtra(ToneService.EXTRA_MODE, mode)
            .putExtra(ToneService.EXTRA_CARRIER, carrier)
            .putExtra(ToneService.EXTRA_VOLUME, volume))
    }

    private fun buildUi() {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun label(t: String, size: Float = 16f) = TextView(this).apply { text = t; textSize = size; setPadding(0, px(16), 0, px(4)) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(48), px(24), px(24))
        }
        root.addView(TextView(this).apply {
            text = "40 Hz"; textSize = 40f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        })

        root.addView(label("Mode"))
        modeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(RadioButton(this@MainActivity).apply { id = R_AM; text = "AM tone" })
            addView(RadioButton(this@MainActivity).apply { id = R_CLICK; text = "Click train" })
            check(R_AM)
            setOnCheckedChangeListener { _, _ ->
                carrierBar.isEnabled = mode == "am"; pushUpdate()
            }
        }
        root.addView(modeGroup)

        carrierLabel = label("")
        root.addView(carrierLabel)
        carrierBar = SeekBar(this).apply { max = carrierMax - carrierMin; progress = 440 - carrierMin }
        root.addView(carrierBar)

        volumeLabel = label("")
        root.addView(volumeLabel)
        volumeBar = SeekBar(this).apply { max = 100; progress = 50 }
        root.addView(volumeBar)

        root.addView(label("Session length (minutes)"))
        minutesField = EditText(this).apply {
            setText("30"); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        root.addView(minutesField)

        startStop = Button(this).apply {
            text = "Start"; textSize = 22f
            setOnClickListener {
                if (ToneService.running) startService(ToneService.intent(this@MainActivity, ToneService.ACTION_STOP))
                else start()
            }
        }
        root.addView(startStop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(72)).apply { topMargin = px(24) })

        status = TextView(this).apply { textSize = 18f; gravity = Gravity.CENTER; setPadding(0, px(16), 0, 0) }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "Start at a low volume. Not for people with epilepsy or seizure history."
            textSize = 12f; alpha = 0.7f; setPadding(0, px(24), 0, 0)
        })

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { refreshLabels(); if (fromUser) pushUpdate() }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        }
        carrierBar.setOnSeekBarChangeListener(listener)
        volumeBar.setOnSeekBarChangeListener(listener)
        refreshLabels()
        setContentView(root)
    }

    private fun refreshLabels() {
        carrierLabel.text = "Carrier: ${carrier.toInt()} Hz"
        volumeLabel.text = "Volume: ${volumeBar.progress}%"
    }

    companion object {
        private val R_AM = View.generateViewId()
        private val R_CLICK = View.generateViewId()
    }
}
