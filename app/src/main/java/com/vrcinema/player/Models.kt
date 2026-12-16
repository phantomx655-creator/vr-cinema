package com.vrcinema.player

import android.content.Context

/** How many seconds the forward / back buttons jump. */
const val SEEK_SECONDS = 30

/** Shown on the main screen so you can tell which build is installed. */
const val BUILD_TAG = "4"

/** Intent extra: open the lens test grid instead of a movie. */
const val EXTRA_GRID = "grid"

/** What the VR renderer needs from the video player. Safe to call from any thread. */
interface PlayerControl {
    val isPlaying: Boolean
    val positionMs: Long
    val durationMs: Long
    fun togglePlayPause()
    fun seekBy(deltaMs: Long)
}

data class VrSettings(
    val dwellSeconds: Float = 5f,   // how long you look at a button to press it
    val screenScale: Float = 1f,    // size of the cinema screen
    val lensStrength: Float = 1f,   // lens distortion correction strength
    val zoom: Float = 1f,           // field of view zoom (match your VR box)
    val follow: Float = 1f,      // 0 = screen fixed in the room, 1 = locked in front of your face
    val eyeSpacing: Float = 0f,     // moves both lens centers apart (+) or together (-)
) {
    companion object {
        const val PREFS = "vr_settings"
        const val KEY_DWELL = "dwell_x10"
        const val KEY_SCREEN = "screen_pct"
        const val KEY_LENS = "lens_pct"
        const val KEY_ZOOM = "zoom_pct"
        const val KEY_FOLLOW = "follow2_pct"
        const val KEY_SPACING = "spacing_pct"

        fun load(ctx: Context): VrSettings {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return VrSettings(
                dwellSeconds = p.getInt(KEY_DWELL, 50) / 10f,
                screenScale = p.getInt(KEY_SCREEN, 100) / 100f,
                lensStrength = p.getInt(KEY_LENS, 100) / 100f,
                zoom = p.getInt(KEY_ZOOM, 100) / 100f,
                follow = p.getInt(KEY_FOLLOW, 100) / 100f,
                eyeSpacing = p.getInt(KEY_SPACING, 0) / 100f,
            )
        }
    }
}
