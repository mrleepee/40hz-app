package dev.fortyhz

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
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
import android.widget.CheckBox
import android.widget.Switch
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
    private lateinit var soundSw: Switch
    private lateinit var lightSw: Switch
    private lateinit var vibeSw: Switch
    private lateinit var lightModeGroup: RadioGroup
    private lateinit var maxBright: CheckBox
    private lateinit var paletteGroup: RadioGroup
    private lateinit var depthBox: CheckBox
    private lateinit var depthAmountGroup: RadioGroup
    private lateinit var depthSpeedGroup: RadioGroup
    private lateinit var openLight: Button
    private val prefs by lazy { getSharedPreferences("fortyhz", MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())

    private val carrierMin = 400
    private val carrierMax = 1000

    private val mode get() = if (modeGroup.checkedRadioButtonId == R_CLICK) "click" else "am"
    private val carrier get() = (carrierMin + carrierBar.progress).toDouble()
    private val volume get() = volumeBar.progress / 100f
    private val lightMode get() = when (lightModeGroup.checkedRadioButtonId) { R_MAX -> "max"; R_FLASH -> "flash"; R_STROBE -> "strobe"; R_SWAP -> "swap"; else -> "gentle" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    override fun onResume() { super.onResume(); tick.run() }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    private val tick = object : Runnable {
        override fun run() {
            if (ToneService.running) {
                val s = ToneService.remainingMs / 1000
                status.text = String.format("Playing · %d:%02d left", s / 60, s % 60)
                startStop.text = "Stop"
                openLight.visibility = if (lightSw.isChecked) View.VISIBLE else View.GONE
            } else {
                openLight.visibility = View.GONE
                status.text = "Stopped"
                startStop.text = "Start"
            }
            ui.postDelayed(this, 250)
        }
    }

    private fun start() {
        if (!soundSw.isChecked && !lightSw.isChecked && !vibeSw.isChecked) { status.text = "Turn on sound, light or vibration"; return }
        val includeLight = lightSw.isChecked
        SessionSafety.withConsent(includeLight, ::showWarning) { startConfirmed(includeLight) }
    }

    private fun startConfirmed(includeLight: Boolean) {
        val minutes = minutesField.text.toString().toDoubleOrNull()?.takeIf { it > 0 } ?: 30.0
        startForegroundService(ToneService.intent(this, ToneService.ACTION_START)
            .putExtra(ToneService.EXTRA_MODE, mode)
            .putExtra(ToneService.EXTRA_CARRIER, carrier)
            .putExtra(ToneService.EXTRA_VOLUME, volume)
            .putExtra(ToneService.EXTRA_MINUTES, minutes)
            .putExtra(ToneService.EXTRA_SOUND, soundSw.isChecked)
            .putExtra(ToneService.EXTRA_VIBE, vibeSw.isChecked))
        if (includeLight) openLightScreen()
    }

    private fun openLightScreen() {
        startActivity(Intent(this, LightActivity::class.java)
            .putExtra(LightActivity.EXTRA_LIGHT_MODE, lightMode)
            .putExtra(LightActivity.EXTRA_MAX_BRIGHTNESS, maxBright.isChecked))
    }

    private fun showWarning(onAccept: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Photosensitivity warning")
            .setMessage("The light mode flickers at 40 Hz. Flickering light can trigger seizures in people with " +
                "photosensitive epilepsy, including people who have never had a seizure before.\n\n" +
                "Do not use it if you or a close family member has epilepsy or a seizure history, or if you have " +
                "migraines triggered by light. Flashing red is the most likely colour to provoke a seizure, so take " +
                "extra care with the Red/Green palette. Stop at once if you feel dizzy, sick, notice twitching, altered vision " +
                "or disorientation.\n\nUse it in a lit room, at arm's length, and don't stare at it for long at first.")
            .setPositiveButton("I understand") { _, _ -> onAccept() }
            .setNegativeButton("Cancel") { _, _ -> lightSw.isChecked = false }
            .setCancelable(false)
            .show()
    }

    private fun pushUpdate() {
        if (!ToneService.running) return
        startService(ToneService.intent(this, ToneService.ACTION_UPDATE)
            .putExtra(ToneService.EXTRA_MODE, mode)
            .putExtra(ToneService.EXTRA_CARRIER, carrier)
            .putExtra(ToneService.EXTRA_VOLUME, volume)
            .putExtra(ToneService.EXTRA_SOUND, soundSw.isChecked)
            .putExtra(ToneService.EXTRA_VIBE, vibeSw.isChecked))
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

        fun sw(t: String, on: Boolean) = Switch(this).apply { text = t; textSize = 18f; isChecked = on; setPadding(0, px(8), 0, px(8)) }
        soundSw = sw("Sound", true).also { root.addView(it); it.setOnCheckedChangeListener { _, _ -> pushUpdate() } }
        vibeSw = sw("Vibration", false).also { root.addView(it); it.setOnCheckedChangeListener { _, _ -> pushUpdate() } }
        lightSw = sw("Light (screen)", false).also { root.addView(it) }
        lightSw.setOnCheckedChangeListener { _, on ->
            lightModeGroup.visibility = if (on) View.VISIBLE else View.GONE
            maxBright.visibility = lightModeGroup.visibility
            paletteGroup.visibility = lightModeGroup.visibility
            depthBox.visibility = lightModeGroup.visibility
            depthAmountGroup.visibility = if (on && depthBox.isChecked) View.VISIBLE else View.GONE
            depthSpeedGroup.visibility = depthAmountGroup.visibility
        }
        lightModeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL; visibility = View.GONE
            addView(RadioButton(this@MainActivity).apply { id = R_MAX; text = "Max" })
            addView(RadioButton(this@MainActivity).apply { id = R_FLASH; text = "Flash" })
            addView(RadioButton(this@MainActivity).apply { id = R_STROBE; text = "Strobe" })
            addView(RadioButton(this@MainActivity).apply { id = R_SWAP; text = "Swap" })
            addView(RadioButton(this@MainActivity).apply { id = R_GENTLE; text = "Gentle" })
            check(R_GENTLE)
        }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(lightModeGroup) })
        paletteGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL; visibility = View.GONE; isSaveEnabled = false
            val saved = Palette.of(prefs.getString(LightActivity.PREF_PALETTE, null))
            Palette.entries.forEach { p ->
                addView(RadioButton(this@MainActivity).apply { id = PALETTE_IDS[p.ordinal]; text = p.label.replace(" / ", "/"); isSaveEnabled = false })
            }
            check(PALETTE_IDS[saved.ordinal])
            setOnCheckedChangeListener { _, id ->
                val p = Palette.entries[PALETTE_IDS.indexOf(id)]
                prefs.edit().putString(LightActivity.PREF_PALETTE, p.key).apply()
            }
        }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(paletteGroup) })
        // Stereokinetic 3D depth: on/off, amount and orbit speed, all remembered
        fun steps(prefKey: String, labels: Array<String>, ids: List<Int>, prefix: String) = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL; visibility = View.GONE; isSaveEnabled = false
            addView(TextView(this@MainActivity).apply { text = prefix; setPadding(0, 0, px(8), 0) })
            labels.forEachIndexed { i, l -> addView(RadioButton(this@MainActivity).apply { id = ids[i]; text = l; isSaveEnabled = false }) }
            check(ids[prefs.getInt(prefKey, 1).coerceIn(0, 2)])
            setOnCheckedChangeListener { _, id -> prefs.edit().putInt(prefKey, ids.indexOf(id)).apply() }
        }
        depthBox = CheckBox(this).apply {
            text = "3D depth (stereokinetic motion)"; visibility = View.GONE
            isSaveEnabled = false // prefs are the source of truth; restored view state must not overwrite them
            isChecked = prefs.getBoolean(LightActivity.PREF_DEPTH_ON, true)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(LightActivity.PREF_DEPTH_ON, on).apply()
                depthAmountGroup.visibility = if (on) View.VISIBLE else View.GONE
                depthSpeedGroup.visibility = depthAmountGroup.visibility
            }
        }
        root.addView(depthBox)
        depthAmountGroup = steps(LightActivity.PREF_DEPTH_AMOUNT, LightActivity.AMOUNT_LABELS, DEPTH_AMOUNT_IDS, "Depth")
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(depthAmountGroup) })
        depthSpeedGroup = steps(LightActivity.PREF_DEPTH_SPEED, LightActivity.SPEED_LABELS, DEPTH_SPEED_IDS, "Orbit")
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(depthSpeedGroup) })
        maxBright = CheckBox(this).apply { text = "Max brightness during light"; isChecked = false; visibility = View.GONE }
        root.addView(maxBright)

        root.addView(label("Sound"))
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

        openLight = Button(this).apply { text = "Show light"; visibility = View.GONE; setOnClickListener {
            SessionSafety.withConsent(true, ::showWarning) { if (ToneService.running) openLightScreen() }
        } }
        root.addView(openLight)
        status = TextView(this).apply { textSize = 18f; gravity = Gravity.CENTER; setPadding(0, px(16), 0, 0) }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "Start at a low volume. Light mode is not for people with epilepsy or a seizure history."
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
        setContentView(android.widget.ScrollView(this).apply { addView(root) })
    }

    private fun refreshLabels() {
        carrierLabel.text = "Carrier: ${carrier.toInt()} Hz"
        volumeLabel.text = "Volume: ${volumeBar.progress}%"
    }

    companion object {
        private val R_AM = View.generateViewId()
        private val R_CLICK = View.generateViewId()
        private val R_MAX = View.generateViewId()
        private val R_FLASH = View.generateViewId()
        private val R_STROBE = View.generateViewId()
        private val R_SWAP = View.generateViewId()
        private val R_GENTLE = View.generateViewId()
        private val PALETTE_IDS = Palette.entries.map { View.generateViewId() }
        private val DEPTH_AMOUNT_IDS = List(3) { View.generateViewId() }
        private val DEPTH_SPEED_IDS = List(3) { View.generateViewId() }
    }
}
