package com.vrcinema.player

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stereo VR renderer.
 *
 *  1. Each eye renders the scene (a big cinema screen floating in a dark room,
 *     plus the gaze menu) into its own square texture with a wide field of view.
 *  2. A distortion pass draws both textures side by side on the phone screen,
 *     pre-warping them (barrel distortion) so the VR box lenses un-warp them.
 */
class VrRenderer(
    private val tracker: HeadTracker,
    private val control: PlayerControl,
    private val cfg: VrSettings,
    private val gridMode: Boolean,
    private val onSurfaceReady: (Surface) -> Unit,
) : GLSurfaceView.Renderer {

    @Volatile var videoAspect = 16f / 9f
    @Volatile private var toggleRequested = false
    @Volatile private var recenterRequested = true

    fun requestToggleMenu() { toggleRequested = true }
    fun requestRecenter() { recenterRequested = true }

    // ---- GL objects
    private var videoProg = 0
    private var iconProg = 0
    private var overlayProg = 0
    private var distortProg = 0
    private var videoTex = 0
    private val iconTex = IntArray(4)
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private val frameAvailable = AtomicBoolean(false)
    private var hasFrame = false
    private val stMatrix = FloatArray(16)

    private var screenW = 1
    private var screenH = 1
    private var eyeSize = 1024
    private val eyeFbo = IntArray(2)
    private val eyeTex = IntArray(2)

    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        position(0)
    }

    // ---- matrices / scratch
    private val view = FloatArray(16)
    private val cinema = FloatArray(16)
    private val viewRot = FloatArray(16)
    private val tmp = FloatArray(16)
    private val viewEye = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val vpLocked = FloatArray(16)
    private var activeVp: FloatArray = vp

    /** At 100% the screen is glued to your eyes, whatever position you are in (sitting, lying down...). */
    private val locked: Boolean get() = cfg.follow >= 0.98f
    private val fwd = FloatArray(3)
    private val gazeR = FloatArray(3)
    private val gazeU = FloatArray(3)
    private var heading0 = 0f
    private var lastFrameMs = 0L

    // where the cinema screen currently sits (radians, relative to the recentered front)
    private var sYaw = 0f
    private var sPitch = 0f

    // ---- menu state (menu lives in "cinema" space, fixed in the room)
    private var menuOpen = false
    private val menuN = FloatArray(3)
    private val menuR = FloatArray(3)
    private val menuU = FloatArray(3)
    private var hoverIdx = -1
    private var dwell = 0f
    private var blocked = -1

    // ------------------------------------------------------------------ lifecycle

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glDisable(GLES20.GL_DITHER)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        videoProg = GlUtil.program(VIDEO_VS, "#extension GL_OES_EGL_image_external : require\n" + GlUtil.FRAG_PRECISION + VIDEO_FS)
        iconProg = GlUtil.program(ICON_VS, GlUtil.FRAG_PRECISION + ICON_FS)
        overlayProg = GlUtil.program(OVERLAY_VS, GlUtil.FRAG_PRECISION + OVERLAY_FS)
        distortProg = GlUtil.program(DISTORT_VS, GlUtil.FRAG_PRECISION + DISTORT_FS)

        // Video texture fed by the player
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        videoTex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        surfaceTexture?.release()
        surface?.release()
        val st = SurfaceTexture(videoTex)
        st.setOnFrameAvailableListener { frameAvailable.set(true) }
        surfaceTexture = st
        val s = Surface(st)
        surface = s
        hasFrame = false
        frameAvailable.set(false)
        onSurfaceReady(s)

        // Menu icons
        GLES20.glGenTextures(4, iconTex, 0)
        for (kind in 0..3) {
            val bmp = IconFactory.create(kind)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, iconTex[kind])
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            bmp.recycle()
        }

        eyeFbo.fill(0)
        eyeTex.fill(0)
        lastFrameMs = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenW = width
        screenH = height

        val maxTex = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        eyeSize = minOf(if (height >= 1000) 1536 else 1024, maxTex[0])

        if (eyeFbo[0] != 0) {
            GLES20.glDeleteFramebuffers(2, eyeFbo, 0)
            GLES20.glDeleteTextures(2, eyeTex, 0)
        }
        for (i in 0..1) {
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, eyeSize, eyeSize, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val fbo = IntArray(1)
            GLES20.glGenFramebuffers(1, fbo, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[0], 0,
            )
            eyeTex[i] = tex[0]
            eyeFbo[i] = fbo[0]
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        // Square frustum in tangent space: covers +-TAN_RANGE on both axes.
        val n = NEAR * TAN_RANGE
        Matrix.frustumM(proj, 0, -n, n, -n, n, NEAR, FAR)
    }

    // ------------------------------------------------------------------ frame

    override fun onDrawFrame(gl: GL10?) {
        if (frameAvailable.getAndSet(false)) {
            surfaceTexture?.let {
                it.updateTexImage()
                it.getTransformMatrix(stMatrix)
                hasFrame = true
            }
        }

        if (eyeFbo[0] == 0 || !tracker.copyView(view)) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, screenW, screenH)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }

        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 0f else ((now - lastFrameMs) / 1000f).coerceAtMost(0.1f)
        lastFrameMs = now

        if (recenterRequested) {
            heading0 = tracker.heading
            recenterRequested = false
            menuOpen = false
            sYaw = 0f
            sPitch = 0f
        }

        // cinema space -> world (East/North/Up), rotated so "straight ahead" is where you recentered
        val ch = cos(heading0)
        val sh = sin(heading0)
        java.util.Arrays.fill(cinema, 0f)
        cinema[0] = ch;   cinema[1] = -sh;  cinema[2] = 0f
        cinema[4] = 0f;   cinema[5] = 0f;   cinema[6] = 1f
        cinema[8] = -sh;  cinema[9] = -ch;  cinema[10] = 0f
        cinema[15] = 1f
        Matrix.multiplyMM(viewRot, 0, view, 0, cinema, 0)

        // direction the head is looking, in cinema space
        fwd[0] = -viewRot[2]
        fwd[1] = -viewRot[6]
        fwd[2] = -viewRot[10]

        updateScreenFollow(dt)

        if (toggleRequested) {
            toggleRequested = false
            if (menuOpen) closeMenu() else openMenu()
        }
        if (menuOpen) updateMenuGaze(dt)

        GLES20.glClearColor(0f, 0f, 0f, 1f)

        // ---- pass 1: scene per eye
        for (eye in 0..1) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, eyeFbo[eye])
            GLES20.glViewport(0, 0, eyeSize, eyeSize)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            val eyeOffset = if (eye == 0) -IPD / 2f else IPD / 2f
            Matrix.setIdentityM(tmp, 0)
            Matrix.translateM(tmp, 0, -eyeOffset, 0f, 0f)
            Matrix.multiplyMM(viewEye, 0, tmp, 0, viewRot, 0)
            Matrix.multiplyMM(vp, 0, proj, 0, viewEye, 0)
            // same eye offset but no head rotation: used for the head-locked screen
            Matrix.multiplyMM(vpLocked, 0, proj, 0, tmp, 0)

            if (gridMode) drawGrid() else if (hasFrame) drawVideo()
            if (menuOpen) drawMenu()
        }

        // ---- pass 2: lens distortion onto the phone screen
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, screenW, screenH)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val halfW = screenW / 2
        val halfAspect = halfW.toFloat() / screenH
        GLES20.glUseProgram(distortProg)
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(distortProg, "uLens"),
            halfAspect, BASE_VIEW / cfg.zoom, K1 * cfg.lensStrength, K2 * cfg.lensStrength,
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(distortProg, "uTan"), TAN_RANGE)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(distortProg, "uTex"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        for (eye in 0..1) {
            GLES20.glUniform1f(
                GLES20.glGetUniformLocation(distortProg, "uCenter"),
                if (eye == 0) -cfg.eyeSpacing else cfg.eyeSpacing,
            )
            GLES20.glViewport(eye * halfW, 0, halfW, screenH)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, eyeTex[eye])
            drawQuad(distortProg)
        }
    }

    // ------------------------------------------------------------------ scene

    private fun drawVideo() {
        activeVp = if (locked) vpLocked else vp
        setScreenModel(videoAspect)
        Matrix.multiplyMM(mvp, 0, activeVp, 0, model, 0)

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(videoProg)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(videoProg, "uMVP"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(videoProg, "uST"), 1, false, stMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(videoProg, "uTex"), 0)
        drawQuad(videoProg)
    }

    /** Model matrix of the cinema screen at its current (following) position. */
    private fun setScreenModel(aspect: Float) {
        val w = SCREEN_WIDTH * cfg.screenScale
        val h = w / aspect
        Matrix.setIdentityM(model, 0)
        if (!locked) {
            Matrix.rotateM(model, 0, Math.toDegrees(-sYaw.toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.rotateM(model, 0, Math.toDegrees(sPitch.toDouble()).toFloat(), 1f, 0f, 0f)
        }
        Matrix.translateM(model, 0, 0f, 0f, -SCREEN_DISTANCE)
        Matrix.scaleM(model, 0, w / 2f, h / 2f, 1f)
    }

    /**
     * Moves the screen toward where you look. With "follow" at 0 it never moves (fixed
     * in the room). In between, it only moves once you look far enough away from it.
     * At 100% it is locked in front of your face.
     */
    private fun updateScreenFollow(dt: Float) {
        val f = cfg.follow.coerceIn(0f, 1f)
        if (f <= 0f) return
        val headYaw = atan2(fwd[0], -fwd[2])
        val headPitch = asin(fwd[1].coerceIn(-1f, 1f))
        if (f >= 0.98f) {
            sYaw = headYaw
            sPitch = headPitch.coerceIn(-0.7f, 0.7f)
            return
        }
        val rate = 1f - exp(-dt * (1.5f + 20f * f * f))
        val yawDead = (1f - f) * 0.60f
        val pitchDead = (1f - f) * 0.35f

        var dy = headYaw - sYaw
        while (dy > Math.PI) dy -= (2 * Math.PI).toFloat()
        while (dy < -Math.PI) dy += (2 * Math.PI).toFloat()
        if (abs(dy) > yawDead) sYaw += (dy - sign(dy) * yawDead) * rate

        val dp = headPitch - sPitch
        if (abs(dp) > pitchDead) sPitch += (dp - sign(dp) * pitchDead) * rate
        sPitch = sPitch.coerceIn(-0.7f, 0.7f)
    }

    /** Lens test grid: straight lines, a border, a center cross and a circle. */
    private fun drawGrid() {
        activeVp = if (locked) vpLocked else vp
        setScreenModel(16f / 9f)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        drawOverlay(3f, 0f, 1f, 1f, 1f, 1f)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawMenu() {
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        activeVp = vp

        val d = MENU_DISTANCE
        for (i in 0..2) {
            val cx = menuN[0] * d + menuR[0] * BTN_U[i] + menuU[0] * BTN_V
            val cy = menuN[1] * d + menuR[1] * BTN_U[i] + menuU[1] * BTN_V
            val cz = menuN[2] * d + menuR[2] * BTN_U[i] + menuU[2] * BTN_V
            val hover = i == hoverIdx

            // progress ring
            val progress = if (hover && i != blocked) (dwell / cfg.dwellSeconds).coerceIn(0f, 1f) else 0f
            setModel(cx, cy, cz, menuR, menuU, menuN, RING_RADIUS, RING_RADIUS)
            drawOverlay(0f, progress, 0.30f, 0.80f, 1f, 1f)

            // icon
            val s = BTN_RADIUS * (if (hover) 1.08f else 1f)
            setModel(cx, cy, cz, menuR, menuU, menuN, s, s)
            val tex = when (i) {
                BTN_BACK -> iconTex[IconFactory.BACK]
                BTN_FWD -> iconTex[IconFactory.FWD]
                else -> if (control.isPlaying) iconTex[IconFactory.PAUSE] else iconTex[IconFactory.PLAY]
            }
            drawIcon(tex)
        }

        // movie progress bar under the buttons
        val dur = control.durationMs
        val frac = if (dur > 0) (control.positionMs.toFloat() / dur).coerceIn(0f, 1f) else 0f
        val by = -0.58f
        setModel(
            menuN[0] * d + menuU[0] * by,
            menuN[1] * d + menuU[1] * by,
            menuN[2] * d + menuU[2] * by,
            menuR, menuU, menuN, 1.0f, 0.02f,
        )
        drawOverlay(2f, frac, 1f, 1f, 1f, 1f)

        // gaze pointer (follows your head)
        axesFor(fwd, gazeR, gazeU)
        val pd = d * 0.98f
        setModel(fwd[0] * pd, fwd[1] * pd, fwd[2] * pd, gazeR, gazeU, fwd, 0.05f, 0.05f)
        drawOverlay(1f, 0f, 0f, 0f, 0f, 0.45f)
        setModel(fwd[0] * pd, fwd[1] * pd, fwd[2] * pd, gazeR, gazeU, fwd, 0.026f, 0.026f)
        drawOverlay(1f, 0f, 1f, 1f, 1f, 1f)

        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawOverlay(mode: Float, progress: Float, r: Float, g: Float, b: Float, a: Float) {
        Matrix.multiplyMM(mvp, 0, activeVp, 0, model, 0)
        GLES20.glUseProgram(overlayProg)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(overlayProg, "uMVP"), 1, false, mvp, 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(overlayProg, "uMode"), mode)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(overlayProg, "uProgress"), progress)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(overlayProg, "uColor"), r, g, b, a)
        drawQuad(overlayProg)
    }

    private fun drawIcon(tex: Int) {
        Matrix.multiplyMM(mvp, 0, activeVp, 0, model, 0)
        GLES20.glUseProgram(iconProg)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(iconProg, "uMVP"), 1, false, mvp, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(iconProg, "uTex"), 0)
        drawQuad(iconProg)
    }

    private fun drawQuad(prog: Int) {
        val a = GLES20.glGetAttribLocation(prog, "aPos")
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(a)
    }

    /** Model matrix: unit quad (-1..1) placed at (cx,cy,cz) spanned by axes r and u, scaled by sx / sy. */
    private fun setModel(
        cx: Float, cy: Float, cz: Float,
        r: FloatArray, u: FloatArray, n: FloatArray,
        sx: Float, sy: Float,
    ) {
        model[0] = r[0] * sx; model[1] = r[1] * sx; model[2] = r[2] * sx; model[3] = 0f
        model[4] = u[0] * sy; model[5] = u[1] * sy; model[6] = u[2] * sy; model[7] = 0f
        model[8] = n[0];      model[9] = n[1];      model[10] = n[2];     model[11] = 0f
        model[12] = cx;       model[13] = cy;       model[14] = cz;       model[15] = 1f
    }

    // ------------------------------------------------------------------ menu logic

    private fun axesFor(n: FloatArray, r: FloatArray, u: FloatArray) {
        // r = normalize(cross(n, up)), u = cross(r, n)
        val len = hypot(n[0], n[2])
        if (len < 1e-3f) {
            r[0] = 1f; r[1] = 0f; r[2] = 0f
        } else {
            r[0] = -n[2] / len; r[1] = 0f; r[2] = n[0] / len
        }
        u[0] = r[1] * n[2] - r[2] * n[1]
        u[1] = r[2] * n[0] - r[0] * n[2]
        u[2] = r[0] * n[1] - r[1] * n[0]
    }

    private fun openMenu() {
        // Put the menu a little below where you are looking right now, so the
        // pointer does not start on a button.
        // Works in any position (sitting, lying down): tilt the gaze direction down
        // by about 17 degrees, relative to your own head.
        val ca = cos(0.30f)
        val sa = sin(0.30f)
        val mx = fwd[0] * ca - viewRot[1] * sa
        val my = fwd[1] * ca - viewRot[5] * sa
        val mz = fwd[2] * ca - viewRot[9] * sa
        val ml = sqrt(mx * mx + my * my + mz * mz)
        menuN[0] = mx / ml
        menuN[1] = my / ml
        menuN[2] = mz / ml
        // menu "right" = your head's right, made perpendicular to the menu direction
        var rx = viewRot[0]
        var ry = viewRot[4]
        var rz = viewRot[8]
        val dr = rx * menuN[0] + ry * menuN[1] + rz * menuN[2]
        rx -= dr * menuN[0]
        ry -= dr * menuN[1]
        rz -= dr * menuN[2]
        val rl = sqrt(rx * rx + ry * ry + rz * rz)
        menuR[0] = rx / rl
        menuR[1] = ry / rl
        menuR[2] = rz / rl
        menuU[0] = menuR[1] * menuN[2] - menuR[2] * menuN[1]
        menuU[1] = menuR[2] * menuN[0] - menuR[0] * menuN[2]
        menuU[2] = menuR[0] * menuN[1] - menuR[1] * menuN[0]
        menuOpen = true
        hoverIdx = -1
        dwell = 0f
        blocked = -1
    }

    private fun closeMenu() {
        menuOpen = false
        hoverIdx = -1
        dwell = 0f
        blocked = -1
    }

    private fun updateMenuGaze(dt: Float) {
        var hit = -1
        val dotM = fwd[0] * menuN[0] + fwd[1] * menuN[1] + fwd[2] * menuN[2]
        if (dotM > 0.2f) {
            val t = MENU_DISTANCE / dotM
            val hx = fwd[0] * t
            val hy = fwd[1] * t
            val hz = fwd[2] * t
            val u = hx * menuR[0] + hy * menuR[1] + hz * menuR[2]
            val v = hx * menuU[0] + hy * menuU[1] + hz * menuU[2]
            var best = HIT_RADIUS
            for (i in 0..2) {
                val dist = hypot(u - BTN_U[i], v - BTN_V)
                if (dist < best) {
                    best = dist
                    hit = i
                }
            }
        }

        if (hit != blocked) blocked = -1
        if (hit == -1) {
            hoverIdx = -1
            dwell = 0f
            return
        }
        if (hit == blocked) {          // just pressed: look away before pressing again
            hoverIdx = hit
            dwell = 0f
            return
        }
        if (hit != hoverIdx) {
            hoverIdx = hit
            dwell = 0f
        } else {
            dwell += dt
        }
        if (dwell >= cfg.dwellSeconds) {
            when (hit) {
                BTN_BACK -> control.seekBy(-SEEK_SECONDS * 1000L)
                BTN_FWD -> control.seekBy(SEEK_SECONDS * 1000L)
                BTN_PLAY -> {
                    control.togglePlayPause()
                    blocked = BTN_PLAY
                }
            }
            dwell = 0f
        }
    }

    // ------------------------------------------------------------------ constants + shaders

    private companion object {
        const val SCREEN_DISTANCE = 3.0f
        const val SCREEN_WIDTH = 3.6f
        const val IPD = 0.064f
        const val NEAR = 0.1f
        const val FAR = 50f
        const val TAN_RANGE = 1.6f
        const val BASE_VIEW = 0.95f
        const val K1 = 0.30f
        const val K2 = 0.12f

        const val MENU_DISTANCE = 2.4f
        const val BTN_RADIUS = 0.27f
        const val RING_RADIUS = 0.34f
        const val HIT_RADIUS = 0.34f
        const val BTN_BACK = 0
        const val BTN_PLAY = 1
        const val BTN_FWD = 2
        val BTN_U = floatArrayOf(-0.8f, 0f, 0.8f)
        const val BTN_V = 0f

        const val VIDEO_VS = """
            uniform mat4 uMVP;
            uniform mat4 uST;
            attribute vec2 aPos;
            varying vec2 vUV;
            void main() {
                gl_Position = uMVP * vec4(aPos, 0.0, 1.0);
                vUV = (uST * vec4(aPos * 0.5 + 0.5, 0.0, 1.0)).xy;
            }
        """
        const val VIDEO_FS = """
            varying vec2 vUV;
            uniform samplerExternalOES uTex;
            void main() {
                gl_FragColor = vec4(texture2D(uTex, vUV).rgb, 1.0);
            }
        """

        const val ICON_VS = """
            uniform mat4 uMVP;
            attribute vec2 aPos;
            varying vec2 vUV;
            void main() {
                gl_Position = uMVP * vec4(aPos, 0.0, 1.0);
                vUV = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5);
            }
        """
        const val ICON_FS = """
            varying vec2 vUV;
            uniform sampler2D uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vUV);
            }
        """

        const val OVERLAY_VS = """
            uniform mat4 uMVP;
            attribute vec2 aPos;
            varying vec2 vP;
            void main() {
                gl_Position = uMVP * vec4(aPos, 0.0, 1.0);
                vP = aPos;
            }
        """
        // mode 0 = progress ring, 1 = filled circle, 2 = progress bar
        const val OVERLAY_FS = """
            varying vec2 vP;
            uniform float uMode;
            uniform float uProgress;
            uniform vec4 uColor;
            void main() {
                float a = 0.0;
                float r = length(vP);
                if (uMode < 0.5) {
                    float ring = smoothstep(0.80, 0.85, r) * (1.0 - smoothstep(0.96, 1.0, r));
                    float ang = atan(vP.x, vP.y);
                    if (ang < 0.0) ang += 6.2831853;
                    float fill = step(ang / 6.2831853, uProgress);
                    a = ring * mix(0.30, 1.0, fill);
                } else if (uMode < 1.5) {
                    a = (1.0 - smoothstep(0.85, 1.0, r)) * uColor.a;
                } else if (uMode < 2.5) {
                    float fill = step(vP.x * 0.5 + 0.5, uProgress);
                    a = mix(0.28, 0.95, fill);
                } else {
                    vec2 g = abs(fract(vec2(vP.x * 8.0, vP.y * 4.5) + 0.5) - 0.5);
                    float line = 1.0 - smoothstep(0.012, 0.03, min(g.x, g.y));
                    float axis = 1.0 - smoothstep(0.004, 0.012, min(abs(vP.x * 1.7778), abs(vP.y)));
                    float circ = 1.0 - smoothstep(0.012, 0.03, abs(length(vec2(vP.x * 1.7778, vP.y)) - 0.9));
                    float edge = smoothstep(0.975, 0.99, max(abs(vP.x), abs(vP.y)));
                    vec3 col = mix(vec3(0.07), vec3(0.85), line);
                    col = mix(col, vec3(0.3, 0.9, 0.4), edge);
                    col = mix(col, vec3(0.3, 0.8, 1.0), circ);
                    col = mix(col, vec3(1.0, 0.25, 0.2), axis);
                    gl_FragColor = vec4(col, 1.0);
                    return;
                }
                gl_FragColor = vec4(uColor.rgb * a, a);
            }
        """

        const val DISTORT_VS = """
            attribute vec2 aPos;
            varying vec2 vP;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vP = aPos;
            }
        """
        // uLens = (half-screen aspect, view size, k1, k2)
        const val DISTORT_FS = """
            varying vec2 vP;
            uniform sampler2D uTex;
            uniform vec4 uLens;
            uniform float uTan;
            uniform float uCenter;
            void main() {
                vec2 q = vec2((vP.x - uCenter) * uLens.x, vP.y) * uLens.y;
                float r2 = dot(q, q);
                vec2 s = q * (1.0 + uLens.z * r2 + uLens.w * r2 * r2);
                vec2 uv = s / (2.0 * uTan) + 0.5;
                if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                } else {
                    gl_FragColor = vec4(texture2D(uTex, uv).rgb, 1.0);
                }
            }
        """
    }
}
