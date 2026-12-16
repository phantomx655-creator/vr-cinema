package com.vrcinema.player

import android.content.Context

/** How many seconds the forward / back buttons jump. */
const val SEEK_SECONDS = 30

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
) {
    companion object {
        const val PREFS = "vr_settings"
        const val KEY_DWELL = "dwell_x10"
        const val KEY_SCREEN = "screen_pct"
        const val KEY_LENS = "lens_pct"
        const val KEY_ZOOM = "zoom_pct"

        fun load(ctx: Context): VrSettings {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return VrSettings(
                dwellSeconds = p.getInt(KEY_DWELL, 50) / 10f,
                screenScale = p.getInt(KEY_SCREEN, 100) / 100f,
                lensStrength = p.getInt(KEY_LENS, 100) / 100f,
                zoom = p.getInt(KEY_ZOOM, 100) / 100f,
            )
        }
    }
}
