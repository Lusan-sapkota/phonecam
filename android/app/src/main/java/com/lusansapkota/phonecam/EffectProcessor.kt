package com.lusansapkota.phonecam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "PhoneCamEffects"
private const val MASK = 256

class PhoneCamEffect(processor: EffectProcessor) : CameraEffect(
    CameraEffect.PREVIEW,
    CameraEffect.TRANSFORMATION_CAMERA_AND_SURFACE_ROTATION,
    processor.executor,
    processor,
    { Log.e(TAG, "Effect failed", it) },
)

/**
 * Applies filters, background blur and background replacement on the GPU.
 * Everything GL runs on one thread; the person cutout runs on a second one.
 */
class EffectProcessor(private val context: Context) : SurfaceProcessor {
    private val thread = HandlerThread("effects").apply { start() }
    private val handler = Handler(thread.looper)
    val executor = Executor { handler.post(it) }
    private val segExecutor = Executors.newSingleThreadExecutor()

    @Volatile var effects: Effects = Effects()
    @Volatile var mirror = false
    /** Quarter turns clockwise applied to the stream only, so viewers see it upright however the phone is held. */
    @Volatile var turn = 0
    private val reactions = ReactionLayer()
    /** Reactions from hand poses, looked for only while streaming. Off unless the user turns it on. */
    @Volatile var gestures = settings(context).getBoolean("gestures", false)
    private val hands = HandWatcher(context) { r, x, y -> handler.post { handReaction(r, x, y) } }
    private var handTarget: Target? = null
    private var handsAt = 0L

    /** Floats [r] over the picture, on screen and in the stream. */
    fun react(r: Reaction) {
        handler.post { reactions.spawn(r) }
    }
    @Volatile private var pendingBackground: Bitmap? = null
    @Volatile private var backgroundChanged = false

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE

    private var cameraTex = 0
    private var surfaceTexture: SurfaceTexture? = null
    private val outputs = LinkedHashMap<SurfaceOutput, EGLSurface>()
    private var encoderSurface: Surface? = null
    private var encoder: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderSize: Size? = null

    /** Size of the picture on screen; the stream encodes at this size. */
    @Volatile var frameSize: Size? = null
        private set

    private lateinit var copyProgram: Program
    private lateinit var blurProgram: Program
    private lateinit var compositeProgram: Program
    private var maskTex = 0
    private var bgTex = 0
    private var bgSize = Size(1, 1)
    private var segTarget: Target? = null
    private var blurA: Target? = null
    private var blurB: Target? = null

    private var interpreter: Interpreter? = null
    private val modelInput = ByteBuffer.allocateDirect(MASK * MASK * 3 * 4).order(ByteOrder.nativeOrder())
    private val modelOutput = ByteBuffer.allocateDirect(MASK * MASK * 4).order(ByteOrder.nativeOrder())
    private val segBusy = AtomicBoolean(false)
    private val segPixels = ByteBuffer.allocateDirect(MASK * MASK * 4).order(ByteOrder.nativeOrder())
    private val maskBytes = ByteBuffer.allocateDirect(MASK * MASK)
    private val smoothMask = FloatArray(MASK * MASK)
    @Volatile private var maskReady = false
    private var hasMask = false

    private val stMatrix = FloatArray(16)
    private val texMatrix = FloatArray(16)

    init {
        handler.post { initGl() }
    }

    fun setBackground(bitmap: Bitmap?) {
        pendingBackground = bitmap
        backgroundChanged = true
    }

    override fun onInputSurface(request: SurfaceRequest) {
        // a fresh texture per camera, the old one is freed when its camera lets go
        val tex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        cameraTex = tex
        val st = SurfaceTexture(tex)
        st.setDefaultBufferSize(request.resolution.width, request.resolution.height)
        val surface = Surface(st)
        request.provideSurface(surface, executor) {
            st.release()
            surface.release()
            GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
            if (surfaceTexture === st) surfaceTexture = null
        }
        st.setOnFrameAvailableListener({ draw(it) }, handler)
        surfaceTexture = st
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        val surface = output.getSurface(executor) {
            outputs.remove(output)?.let { EGL14.eglDestroySurface(display, it) }
            output.close()
        }
        val attrs = intArrayOf(EGL14.EGL_NONE)
        outputs[output] = EGL14.eglCreateWindowSurface(display, config, surface, attrs, 0)
    }

    /** Also draws every frame, fitted, into [surface], a video encoder input of [size]. */
    fun setEncoder(surface: Surface, size: Size) {
        handler.post {
            dropEncoder()
            encoderSurface = surface
            encoderSize = size
            encoder = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        }
    }

    /** Returns once [surface] is no longer drawn into, so its encoder can be released. */
    fun clearEncoder(surface: Surface) {
        val done = CountDownLatch(1)
        handler.post {
            if (encoderSurface === surface) dropEncoder()
            done.countDown()
        }
        // the GL thread is gone once released, and then nothing draws anyway
        done.await(1, TimeUnit.SECONDS)
    }

    private fun dropEncoder() {
        if (encoder != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, encoder)
        encoder = EGL14.EGL_NO_SURFACE
        encoderSurface = null
    }

    fun release() {
        handler.post {
            dropEncoder()
            outputs.values.forEach { EGL14.eglDestroySurface(display, it) }
            outputs.clear()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglTerminate(display)
            thread.quitSafely()
        }
        hands.release()
        segExecutor.execute { interpreter?.close() }
        segExecutor.shutdown()
    }

    private fun initGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(display, version, 0, version, 1)
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            // lets the same context draw into a video encoder surface later
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, IntArray(1), 0)
        config = configs[0]
        eglContext = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        pbuffer = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)

        maskTex = newTexture(GLES30.GL_TEXTURE_2D)
        bgTex = newTexture(GLES30.GL_TEXTURE_2D)
        copyProgram = Program(VERTEX, COPY_FRAGMENT)
        blurProgram = Program(VERTEX, BLUR_FRAGMENT)
        compositeProgram = Program(VERTEX, COMPOSITE_FRAGMENT)
    }

    private fun draw(st: SurfaceTexture) {
        if (st !== surfaceTexture) return
        st.updateTexImage()
        st.getTransformMatrix(stMatrix)
        val first = outputs.keys.firstOrNull() ?: return
        first.updateTransformMatrix(texMatrix, stMatrix)
        val size = first.size
        frameSize = size
        val e = effects

        if (backgroundChanged) {
            backgroundChanged = false
            pendingBackground?.let {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bgTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, it, 0)
                bgSize = Size(it.width, it.height)
            }
            pendingBackground = null
        }
        if (maskReady) {
            maskReady = false
            synchronized(maskBytes) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
                maskBytes.position(0)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, MASK, MASK, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, maskBytes)
            }
            hasMask = true
        }

        val cutout = e.mode != EffectMode.Off
        if (cutout && !segBusy.get()) segment()
        if (e.mode == EffectMode.Blur) blur(size, e.blur)
        // ten looks a second while a hand is in view, five while there is none
        val gap = if (hands.tracking) 100_000_000 else 200_000_000
        if (gestures && encoder != EGL14.EGL_NO_SURFACE && !hands.busy.get() && System.nanoTime() - handsAt > gap) {
            handsAt = System.nanoTime()
            lookForHands(size)
        }

        // shortcut: blur and mask are computed for the first output's shape, fine while every output is 16:9
        for ((output, surface) in outputs) {
            output.updateTransformMatrix(texMatrix, stMatrix)
            EGL14.eglMakeCurrent(display, surface, surface, eglContext)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, output.size.width, output.size.height)
            composite(e, output.size, cutout && hasMask)
            reactions.draw(output.size.width, output.size.height)
            EGLExt.eglPresentationTimeANDROID(display, surface, st.timestamp)
            EGL14.eglSwapBuffers(display, surface)
        }
        val out = encoderSize
        if (encoder != EGL14.EGL_NO_SURFACE && out != null) {
            first.updateTransformMatrix(texMatrix, stMatrix)
            EGL14.eglMakeCurrent(display, encoder, encoder, eglContext)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, out.width, out.height)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            // turned upright, then fitted whole and centred, so the call app never crops it
            val t = turn
            val turned = if (t % 2 == 1) Size(size.height, size.width) else size
            val scale = minOf(out.width.toFloat() / turned.width, out.height.toFloat() / turned.height)
            val w = (turned.width * scale).toInt()
            val h = (turned.height * scale).toInt()
            GLES30.glViewport((out.width - w) / 2, (out.height - h) / 2, w, h)
            composite(e, turned, cutout && hasMask, t)
            // over the whole frame, unturned, so reactions float up for the viewer
            GLES30.glViewport(0, 0, out.width, out.height)
            reactions.draw(
                out.width, out.height,
                (out.width - w) / 2f / out.width, (out.height - h) / 2f / out.height, w.toFloat() / out.width, h.toFloat() / out.height,
            )
            EGLExt.eglPresentationTimeANDROID(display, encoder, st.timestamp)
            EGL14.eglSwapBuffers(display, encoder)
        }
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)
    }

    private fun lookForHands(size: Size) {
        val target = handTarget ?: Target(HAND_SQUARE, HAND_SQUARE).also { handTarget = it }
        target.bind()
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val k = HAND_SQUARE.toFloat() / maxOf(size.width, size.height)
        val w = (size.width * k).toInt()
        val h = (size.height * k).toInt()
        GLES30.glViewport((HAND_SQUARE - w) / 2, (HAND_SQUARE - h) / 2, w, h)
        copyProgram.drawOes(cameraTex, texMatrix, flipY = true)
        hands.pixels.position(0)
        GLES30.glReadPixels(0, 0, HAND_SQUARE, HAND_SQUARE, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, hands.pixels)
        hands.look(size.width, size.height, turn)
    }

    /** [x], [y] are fractions of the upright picture, y down. */
    private fun handReaction(r: Reaction, x: Float, y: Float) = reactions.spawn(r, if (mirror) 1 - x else x, 1 - y)

    private fun segment() {
        val target = segTarget ?: Target(MASK, MASK).also { segTarget = it }
        target.bind()
        // flipped so the read-back rows are top first, as the model expects
        copyProgram.drawOes(cameraTex, texMatrix, flipY = true)
        segPixels.position(0)
        GLES30.glReadPixels(0, 0, MASK, MASK, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, segPixels)
        segBusy.set(true)
        segExecutor.execute {
            try {
                val model = interpreter ?: Interpreter(loadModel(), Interpreter.Options().setNumThreads(2))
                    .also { interpreter = it }
                // segPixels is not touched by the GL thread while segBusy is set
                modelInput.rewind()
                for (i in 0 until MASK * MASK) {
                    modelInput.putFloat((segPixels.get(i * 4).toInt() and 0xFF) / 255f)
                    modelInput.putFloat((segPixels.get(i * 4 + 1).toInt() and 0xFF) / 255f)
                    modelInput.putFloat((segPixels.get(i * 4 + 2).toInt() and 0xFF) / 255f)
                }
                modelInput.rewind()
                modelOutput.rewind()
                model.run(modelInput, modelOutput)
                modelOutput.rewind()
                val person = modelOutput.asFloatBuffer()
                synchronized(maskBytes) {
                    for (i in 0 until MASK * MASK) {
                        // light smoothing over time stops the edge from flickering
                        smoothMask[i] = smoothMask[i] * 0.35f + person.get(i) * 0.65f
                        maskBytes.put(i, (smoothMask[i].coerceIn(0f, 1f) * 255).toInt().toByte())
                    }
                }
                maskReady = true
            } catch (t: Throwable) {
                Log.e(TAG, "Segmentation failed", t)
            } finally {
                segBusy.set(false)
            }
        }
    }

    private fun loadModel(): ByteBuffer = context.assets.openFd("selfie_segmenter.tflite").use { fd ->
        FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
    }

    private fun blur(size: Size, strength: Float) {
        val w = maxOf(16, size.width / 4)
        val h = maxOf(16, size.height / 4)
        val a = blurA?.takeIf { it.width == w && it.height == h } ?: Target(w, h).also { blurA?.release(); blurA = it }
        val b = blurB?.takeIf { it.width == w && it.height == h } ?: Target(w, h).also { blurB?.release(); blurB = it }
        a.bind()
        copyProgram.drawOes(cameraTex, texMatrix, flipY = false)
        val radius = 0.5f + strength * 3.5f
        repeat(2) {
            b.bind()
            blurProgram.drawBlur(a.texture, radius / w, 0f)
            a.bind()
            blurProgram.drawBlur(b.texture, 0f, radius / h)
        }
    }

    /** [size] is the frame as shown, after [turn] quarter turns. */
    private fun composite(e: Effects, size: Size, useMask: Boolean, turn: Int = 0) {
        val p = compositeProgram
        p.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTex)
        GLES30.glUniform1i(p.loc("uCamera"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glUniform1i(p.loc("uMask"), 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (e.mode == EffectMode.Blur) blurA?.texture ?: 0 else bgTex)
        GLES30.glUniform1i(p.loc("uBack"), 2)
        GLES30.glUniformMatrix4fv(p.loc("uTexMatrix"), 1, false, texMatrix, 0)
        GLES30.glUniform1i(p.loc("uMode"), if (useMask) e.mode.ordinal else 0)
        // background image is scaled to cover the frame, like a wallpaper
        val frame = size.width.toFloat() / size.height
        val image = bgSize.width.toFloat() / bgSize.height
        val scale = if (e.mode == EffectMode.Background) {
            if (image > frame) floatArrayOf(frame / image, 1f) else floatArrayOf(1f, image / frame)
        } else floatArrayOf(1f, 1f)
        GLES30.glUniform2f(p.loc("uBackScale"), scale[0], scale[1])
        val f = FILTERS.getOrElse(e.filter) { FILTERS[0] }
        GLES30.glUniformMatrix3fv(p.loc("uFilter"), 1, true, f.matrix, 0)
        GLES30.glUniform3fv(p.loc("uFilterOffset"), 1, f.offset, 0)
        GLES30.glUniform1f(p.loc("uMirror"), if (mirror) 1f else 0f)
        GLES30.glUniform1f(p.loc("uTurn"), turn.toFloat())
        p.drawQuad(flipY = false)
    }

    private fun newTexture(target: Int): Int {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(target, t[0])
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private inner class Target(val width: Int, val height: Int) {
        val texture = newTexture(GLES30.GL_TEXTURE_2D)
        private val fbo = IntArray(1)

        init {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glGenFramebuffers(1, fbo, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        }

        fun bind() {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glViewport(0, 0, width, height)
        }

        fun release() {
            GLES30.glDeleteFramebuffers(1, fbo, 0)
            GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        }
    }
}

class Program(vertex: String, fragment: String) {
    private val id = GLES30.glCreateProgram()
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)

    init {
        GLES30.glAttachShader(id, compile(GLES30.GL_VERTEX_SHADER, vertex))
        GLES30.glAttachShader(id, compile(GLES30.GL_FRAGMENT_SHADER, fragment))
        GLES30.glLinkProgram(id)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] == GLES30.GL_TRUE) { GLES30.glGetProgramInfoLog(id) }
    }

    fun use() = GLES30.glUseProgram(id)

    fun loc(name: String) = GLES30.glGetUniformLocation(id, name)

    fun drawQuad(flipY: Boolean) {
        GLES30.glUniform1f(loc("uFlipY"), if (flipY) 1f else 0f)
        val pos = GLES30.glGetAttribLocation(id, "aPos")
        GLES30.glEnableVertexAttribArray(pos)
        GLES30.glVertexAttribPointer(pos, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun drawOes(texture: Int, texMatrix: FloatArray, flipY: Boolean) {
        use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES30.glUniform1i(loc("uCamera"), 0)
        GLES30.glUniformMatrix4fv(loc("uTexMatrix"), 1, false, texMatrix, 0)
        drawQuad(flipY)
    }

    fun drawBlur(texture: Int, dx: Float, dy: Float) {
        use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(loc("uImage"), 0)
        GLES30.glUniform2f(loc("uStep"), dx, dy)
        drawQuad(flipY = false)
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] == GLES30.GL_TRUE) { GLES30.glGetShaderInfoLog(s) }
        return s
    }
}

private const val VERTEX = """#version 300 es
in vec2 aPos;
uniform float uFlipY;
uniform float uMirror;
uniform float uTurn;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    if (uFlipY > 0.5) vUv.y = 1.0 - vUv.y;
    vec2 p = aPos;
    for (int i = 0; i < int(uTurn + 0.5); i++) p = vec2(p.y, -p.x);
    // mirrored after turning, so it flips left and right as the viewer sees them
    gl_Position = vec4(uMirror > 0.5 ? -p.x : p.x, p.y, 0.0, 1.0);
}"""

private const val COPY_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uCamera;
uniform mat4 uTexMatrix;
in vec2 vUv;
out vec4 color;
void main() {
    color = texture(uCamera, (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy);
}"""

private const val BLUR_FRAGMENT = """#version 300 es
precision mediump float;
uniform sampler2D uImage;
uniform vec2 uStep;
in vec2 vUv;
out vec4 color;
void main() {
    vec4 c = texture(uImage, vUv) * 0.227;
    c += (texture(uImage, vUv + uStep * 1.38) + texture(uImage, vUv - uStep * 1.38)) * 0.316;
    c += (texture(uImage, vUv + uStep * 3.23) + texture(uImage, vUv - uStep * 3.23)) * 0.070;
    color = c;
}"""

private const val COMPOSITE_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uCamera;
uniform sampler2D uMask;
uniform sampler2D uBack;
uniform mat4 uTexMatrix;
uniform int uMode;
uniform vec2 uBackScale;
uniform mat3 uFilter;
uniform vec3 uFilterOffset;
// highp to match the vertex shader, or the program fails to link
uniform highp float uTurn;
in vec2 vUv;
out vec4 color;
void main() {
    vec3 cam = texture(uCamera, (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy).rgb;
    vec3 c = cam;
    if (uMode != 0) {
        float person = smoothstep(0.35, 0.75, texture(uMask, vec2(vUv.x, 1.0 - vUv.y)).r);
        // the backdrop is turned with the picture, so it stays upright for the viewer
        vec2 q = vUv - 0.5;
        for (int i = 0; i < int(uTurn + 0.5); i++) q = vec2(q.y, -q.x);
        vec2 backUv = uMode == 2 ? vec2(q.x * uBackScale.x + 0.5, 0.5 - q.y * uBackScale.y) : vUv;
        c = mix(texture(uBack, backUv).rgb, cam, person);
    }
    color = vec4(clamp(uFilter * c + uFilterOffset, 0.0, 1.0), 1.0);
}"""
