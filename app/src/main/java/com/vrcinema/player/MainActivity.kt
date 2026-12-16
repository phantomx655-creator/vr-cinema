package com.vrcinema.player

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // not every provider allows persistable access; playing right now still works
            }
            startActivity(
                Intent(this, VrPlayerActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(48), px(24), px(32))
        }

        col.addView(TextView(this).apply {
            text = "VR Cinema  (v$BUILD_TAG)"
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt())
        })
        col.addView(TextView(this).apply {
            text = "Watch the movies on your phone inside your VR box.\n\n" +
                "1. Choose a movie below\n" +
                "2. Put the phone into the VR box\n" +
                "3. Shake your head twice (left-right-left-right) to show or hide the controls\n" +
                "4. Look at a button and hold your gaze to press it\n" +
                "5. Volume key = re-center the screen"
            textSize = 15f
            setTextColor(0xFFB8B8C4.toInt())
            setPadding(0, px(12), 0, px(24))
        })

        col.addView(Button(this).apply {
            text = "Choose a movie from your phone"
            textSize = 17f
            setOnClickListener { picker.launch(arrayOf("video/*")) }
        })

        col.addView(Button(this).apply {
            text = "Lens test grid (to adjust settings)"
            textSize = 14f
            setOnClickListener {
                startActivity(Intent(this@MainActivity, VrPlayerActivity::class.java).putExtra(EXTRA_GRID, true))
            }
        })

        col.addView(TextView(this).apply {
            text = "Settings"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, px(32), 0, px(8))
        })

        slider(col, "Hold gaze to press", VrSettings.KEY_DWELL, 10, 100, 50) { "%.1f s".format(it / 10f) }
        slider(col, "Screen size", VrSettings.KEY_SCREEN, 50, 160, 100) { "$it%" }
        slider(col, "Lens correction", VrSettings.KEY_LENS, 0, 160, 100) { "$it%" }
        slider(col, "Zoom (field of view)", VrSettings.KEY_ZOOM, 70, 140, 100) { "$it%" }
        slider(col, "Screen follows my head", VrSettings.KEY_FOLLOW, 0, 100, 100) {
            when {
                it == 0 -> "0% (fixed in the room)"
                it >= 100 -> "100% (locked in front of me)"
                else -> "$it% (follows softly)"
            }
        }
        slider(col, "Eye spacing (lens centers)", VrSettings.KEY_SPACING, -30, 30, 0) { "$it" }

        col.addView(Button(this).apply {
            text = "Reset all settings to default"
            textSize = 14f
            setOnClickListener {
                getSharedPreferences(VrSettings.PREFS, MODE_PRIVATE).edit().clear().apply()
                recreate()
            }
        })

        col.addView(TextView(this).apply {
            text = "Tip: if straight lines look curved at the edges, change Lens correction. " +
                "If the picture looks too big or too small in the lenses, change Zoom."
            textSize = 13f
            setTextColor(0xFF8A8A98.toInt())
            gravity = Gravity.START
            setPadding(0, px(16), 0, 0)
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xFF0B0B10.toInt())
            addView(col)
        })
    }

    private fun slider(
        parent: LinearLayout,
        title: String,
        key: String,
        min: Int,
        max: Int,
        def: Int,
        fmt: (Int) -> String,
    ) {
        val prefs = getSharedPreferences(VrSettings.PREFS, MODE_PRIVATE)
        val label = TextView(this).apply {
            setTextColor(0xFFCCCCD6.toInt())
            textSize = 15f
            setPadding(0, (14 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        val bar = SeekBar(this)
        val cur = prefs.getInt(key, def).coerceIn(min, max)
        bar.max = max - min
        bar.progress = cur - min
        label.text = "$title: ${fmt(cur)}"
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = progress + min
                label.text = "$title: ${fmt(v)}"
                prefs.edit().putInt(key, v).apply()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
        parent.addView(label)
        parent.addView(bar)
    }
}
