package com.vrcinema.player

import android.content.Context
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer

class VrPlayerActivity : AppCompatActivity(), PlayerControl {

    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: VrRenderer
    private lateinit var tracker: HeadTracker
    private lateinit var videoUri: Uri

    private var player: ExoPlayer? = null
    private var currentSurface: Surface? = null
    private val main = Handler(Looper.getMainLooper())

    @Volatile override var isPlaying = false
    @Volatile override var positionMs = 0L
    @Volatile override var durationMs = 0L

    private val poll = object : Runnable {
        override fun run() {
            player?.let {
                isPlaying = it.playWhenReady && it.playbackState != Player.STATE_ENDED
                positionMs = it.currentPosition
                durationMs = if (it.duration == C.TIME_UNSET) 0L else it.duration
            }
            main.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)

        val grid = intent?.getBooleanExtra(EXTRA_GRID, false) == true
        val uri = intent?.data
        if (uri == null && !grid) {
            finish()
            return
        }
        if (uri != null) videoUri = uri

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        tracker = HeadTracker(this) {
            renderer.requestToggleMenu()
            buzz(60)
        }
        if (!tracker.isAvailable) {
            Toast.makeText(this, "This phone has no gyroscope, so VR head tracking cannot work.", Toast.LENGTH_LONG).show()
        }

        renderer = VrRenderer(tracker, this, VrSettings.load(this), grid) { surface ->
            currentSurface = surface
            main.post { player?.setVideoSurface(surface) }
        }

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 0, 0, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        setContentView(glView)
    }

    override fun onStart() {
        super.onStart()
        if (!::videoUri.isInitialized) return
        createPlayer()
    }

    override fun onResume() {
        super.onResume()
        if (!::glView.isInitialized) return
        hideSystemBars()
        glView.onResume()
        tracker.start()
        main.post(poll)
    }

    override fun onPause() {
        if (::glView.isInitialized) {
            main.removeCallbacks(poll)
            tracker.stop()
            player?.let {
                savePosition(it)
                it.pause()
                it.clearVideoSurface()
            }
            currentSurface = null
            glView.onPause()
        }
        super.onPause()
    }

    override fun onStop() {
        player?.release()
        player = null
        super.onStop()
    }

    private fun createPlayer() {
        val p = ExoPlayer.Builder(this).build()
        p.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        p.setHandleAudioBecomingNoisy(true)
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0 && videoSize.width > 0) {
                    renderer.videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(this@VrPlayerActivity, "Cannot play this video: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
            }
        })
        p.setMediaItem(MediaItem.fromUri(videoUri), loadPosition())
        p.playWhenReady = true
        p.prepare()
        currentSurface?.let { p.setVideoSurface(it) }
        player = p
    }

    // ------------------------------------------------------------------ PlayerControl

    override fun togglePlayPause() {
        main.post {
            val p = player ?: return@post
            when {
                p.playbackState == Player.STATE_ENDED -> {
                    p.seekTo(0)
                    p.play()
                }
                p.playWhenReady -> p.pause()
                else -> p.play()
            }
            buzz(40)
        }
    }

    override fun seekBy(deltaMs: Long) {
        main.post {
            val p = player ?: return@post
            var target = (p.currentPosition + deltaMs).coerceAtLeast(0L)
            if (p.duration != C.TIME_UNSET) target = target.coerceAtMost(p.duration)
            p.seekTo(target)
            buzz(40)
        }
    }

    // ------------------------------------------------------------------ helpers

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Volume keys re-center the screen in front of you.
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            renderer.requestRecenter()
            buzz(30)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hideSystemBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    @Suppress("DEPRECATION")
    private fun buzz(ms: Long) {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            v.vibrate(ms)
        }
    }

    private val posPrefs get() = getSharedPreferences("positions", Context.MODE_PRIVATE)

    private fun loadPosition(): Long {
        val saved = posPrefs.getLong(videoUri.toString(), 0L)
        return if (saved > 5_000L) saved - 2_000L else 0L
    }

    private fun savePosition(p: ExoPlayer) {
        val dur = p.duration
        val pos = p.currentPosition
        val edit = posPrefs.edit()
        if (dur != C.TIME_UNSET && pos < dur - 10_000L) edit.putLong(videoUri.toString(), pos)
        else edit.remove(videoUri.toString())
        edit.apply()
    }
}
