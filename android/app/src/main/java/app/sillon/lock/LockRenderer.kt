package app.sillon.lock

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.min

/**
 * Draws the wallpaper with the graphics chip, on its own thread: the backdrop over the whole screen, and in the
 * middle the cover (still, slowly breathing, or its video) melting into it. A photo alone is drawn once, then
 * nothing moves and nothing is spent.
 */
class LockRenderer(private val surface: Surface, private val onVideoSurface: (Surface) -> Unit) {
    private class Scene(val back: Int, val art: Int)

    private val thread = HandlerThread("lock-wallpaper").apply { start() }
    private val gl = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var ready = false

    private var picture = Program(false)
    private var movie = Program(true)
    private var videoTex = 0
    private var frames: SurfaceTexture? = null
    private var videoOut: Surface? = null
    private val videoMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private var w = 0
    private var h = 0
    private var visible = false
    private var scene: Scene? = null
    private var before: Scene? = null
    private var sceneAt = 0L
    private var videoOn = false
    private var videoAt = 0L
    private var newFrame = false
    private var waiting = false
    private var last = 0L

    init { gl.post { guarded { start() } } }

    fun resize(width: Int, height: Int) { gl.post { w = width; h = height; ask() } }
    fun run(on: Boolean) { gl.post { visible = on; if (on) ask() } }

    fun show(back: Bitmap, art: Bitmap?) {
        gl.post {
            guarded {
                if (!ready) return@guarded
                before?.let { drop(it) }
                before = scene
                scene = Scene(texture(back), art?.let { texture(it) } ?: 0)
                sceneAt = SystemClock.uptimeMillis()
                videoOn = false
                if (visible) ask()
                else { // drawn at once, so that the screen comes on with it already there
                    before?.let { drop(it) }
                    before = null
                    last = 0
                    frame()
                }
            }
        }
    }

    fun video(on: Boolean) {
        gl.post {
            if (videoOn != on) { videoOn = on; videoAt = SystemClock.uptimeMillis(); ask() }
        }
    }

    fun release() {
        gl.post {
            runCatching { videoOut?.release(); frames?.release() }
            if (display !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, window)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
            ready = false
            visible = false
            thread.quitSafely()
        }
        // The surface goes away when this returns: nothing may be drawing on it any more
        runCatching { thread.join(1000) }
    }

    // ---- on the drawing thread

    private inline fun guarded(work: () -> Unit) { try { work() } catch (e: Exception) { Log.w("SillonLock", "drawing", e) } }

    private fun start() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
        check(n[0] > 0) { "eglChooseConfig" }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "eglMakeCurrent" }
        picture.build()
        movie.build()
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        videoTex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex)
        smooth(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val st = SurfaceTexture(videoTex)
        st.setOnFrameAvailableListener({ newFrame = true; ask() }, gl)
        frames = st
        ready = true
        val s = Surface(st)
        videoOut = s
        onVideoSurface(s)
    }

    private fun ask() {
        if (waiting || !visible || !ready) return
        waiting = true
        Choreographer.getInstance().postFrameCallback { waiting = false; if (visible && ready) guarded { frame() } }
    }

    private fun frame() {
        val now = SystemClock.uptimeMillis()
        if (newFrame) { newFrame = false; frames?.updateTexImage(); frames?.getTransformMatrix(videoMatrix) }
        val s = scene ?: return
        if (w == 0) return
        val old = before
        val t = ((now - sceneAt) / 600f).coerceIn(0f, 1f)
        val film = ((now - videoAt) / 500f).coerceIn(0f, 1f).let { if (videoOn) it else 1 - it }
        // Thirty pictures a second are enough for the slow movement; a video gives its own rhythm
        val fading = t < 1 || (film > 0 && film < 1)
        if (!fading && !(videoOn && film == 1f) && now - last < 30) return ask()
        last = now
        GLES20.glViewport(0, 0, w, h)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        if (old != null && t < 1) draw(old, 1f, 0f, now)
        else { GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT) }
        draw(s, if (old == null) 1f else t, film, now)
        EGL14.eglSwapBuffers(display, window)
        if (t >= 1 && old != null) { drop(old); before = null }
        // A photo alone does not move; a film asks by itself for its next picture
        if (fading || old != null || (s.art != 0 && !(videoOn && film == 1f))) ask()
    }

    private fun draw(s: Scene, alpha: Float, film: Float, now: Long) {
        picture.draw(s.back, -1f, -1f, 1f, 1f, alpha, 0f, 0f, upright(1f))
        if (s.art == 0) return
        val side = min(w, h).toFloat()
        val x = side / w
        val y = side / h
        val fx = if (w > h) LockArt.FADE else 0f
        val fy = if (w > h) 0f else LockArt.FADE
        // A slow breath: 3 to 10 % closer, back and forth in half a minute
        val zoom = 1.065f - 0.035f * cos(now % 28_000 / 28_000.0 * 2 * Math.PI).toFloat()
        if (film < 1) picture.draw(s.art, -x, -y, x, y, alpha, fx, fy, upright(zoom))
        if (film > 0) movie.draw(videoTex, -x, -y, x, y, alpha * film, fx, fy, videoMatrix)
    }

    private val m = FloatArray(16)

    /** Bitmaps have their first line at the top, the graphics chip at the bottom. */
    private fun upright(zoom: Float): FloatArray {
        Matrix.setIdentityM(m, 0)
        Matrix.translateM(m, 0, 0.5f, 0.5f, 0f)
        Matrix.scaleM(m, 0, 1 / zoom, -1 / zoom, 1f)
        Matrix.translateM(m, 0, -0.5f, -0.5f, 0f)
        return m
    }

    private fun texture(b: Bitmap): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        smooth(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
        return t[0]
    }

    private fun smooth(target: Int) {
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun drop(s: Scene) = GLES20.glDeleteTextures(2, intArrayOf(s.back, s.art), 0) // 0 is ignored

    /** Draws a picture (or the current frame of the video) in a rectangle, melting at its edges. */
    private class Program(private val film: Boolean) {
        private var id = 0
        private val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }

        fun build() {
            val vertex = """
                attribute vec2 p; uniform vec4 r; uniform mat4 m; varying vec2 uv; varying vec2 q;
                void main() { q = p; uv = (m * vec4(p, 0.0, 1.0)).xy; gl_Position = vec4(mix(r.xy, r.zw, p), 0.0, 1.0); }"""
            val fragment = (if (film) "#extension GL_OES_EGL_image_external : require\n" else "") + """
                precision highp float; varying vec2 uv; varying vec2 q; uniform float a; uniform vec2 f;
                uniform ${if (film) "samplerExternalOES" else "sampler2D"} t;
                float edge(float x, float w) { return w <= 0.0 ? 1.0 : smoothstep(0.0, w, x) * smoothstep(0.0, w, 1.0 - x); }
                void main() { gl_FragColor = vec4(texture2D(t, uv).rgb, a * edge(q.x, f.x) * edge(q.y, f.y)); }"""
            id = GLES20.glCreateProgram()
            for ((type, source) in listOf(GLES20.GL_VERTEX_SHADER to vertex, GLES20.GL_FRAGMENT_SHADER to fragment)) {
                val s = GLES20.glCreateShader(type)
                GLES20.glShaderSource(s, source)
                GLES20.glCompileShader(s)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { GLES20.glGetShaderInfoLog(s) }
                GLES20.glAttachShader(id, s)
            }
            GLES20.glLinkProgram(id)
        }

        fun draw(texture: Int, x0: Float, y0: Float, x1: Float, y1: Float, alpha: Float, fadeX: Float, fadeY: Float, matrix: FloatArray) {
            GLES20.glUseProgram(id)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(if (film) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D, texture)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(id, "t"), 0)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(id, "r"), x0, y0, x1, y1)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(id, "a"), alpha)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(id, "f"), fadeX, fadeY)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(id, "m"), 1, false, matrix, 0)
            val p = GLES20.glGetAttribLocation(id, "p")
            GLES20.glEnableVertexAttribArray(p)
            GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, corners)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
    }
}
