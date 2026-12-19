package com.lusansapkota.phonecam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.opengl.GLES30
import android.opengl.GLUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** The eight reactions a Mac offers. [wire] is the name the laptop sends to ask for it. */
enum class Reaction(val emoji: String) {
    Like("👍"), Dislike("👎"), Love("❤️"), Balloons("🎈"), Confetti("🎊"), Fireworks("🎆"), Rain("🌧️"), Lasers("🤘");

    val wire get() = name.lowercase()
}

/**
 * One moving sprite. x and y are fractions of the picture with y up; motion, [w] and [h] are in frame heights,
 * so shapes keep their proportions on any frame. [w] and [h] are half sizes. Times are in seconds.
 */
private class Sprite(
    val tex: String,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float = w,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val life: Float,
    val delay: Float = 0f,
    val gravity: Float = 0f,
    val sway: Float = 0f,
    val angle: Float = 0f,
    val spin: Float = 0f,
    val tumble: Float = 0f,
    val color: Int = Color.WHITE,
    val glow: Boolean = false,
    val pop: Boolean = false,
    val shrink: Boolean = false,
    /** Swings around its foot by this many radians, like a laser beam. */
    val sweep: Float = 0f,
    val fadeIn: Float = 0f,
    val phase: Float = Random.nextFloat() * 6.28f,
)

/** Animated reactions drawn over the picture, one at a time like on a Mac. GL thread only. */
class ReactionLayer {
    private val sprites = ArrayList<Sprite>()
    private val textures = HashMap<String, Int>()
    private var program: Program? = null
    private var started = 0L
    private var length = 0f
    /** How dark the picture gets behind the effect, for rain, fireworks and lasers. */
    private var dim = 0f

    private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)

    /** [atX], [atY] place a reaction made by hand next to that hand. */
    fun spawn(r: Reaction, atX: Float = -1f, atY: Float = -1f) {
        if (sprites.isNotEmpty() && (System.nanoTime() - started) / 1e9f < length) return
        sprites.clear()
        dim = 0f
        val hand = atX >= 0
        when (r) {
            Reaction.Like, Reaction.Dislike -> {
                val x = if (hand) (atX + 0.15f).coerceIn(0.2f, 0.8f) else 0.74f
                val y = if (hand) (atY + 0.12f).coerceIn(0.3f, 0.75f) else 0.68f
                sprites += Sprite(r.emoji, x, y, 0.24f, vy = 0.05f, life = 2.6f, pop = true, angle = if (r == Reaction.Like) 0.12f else -0.12f)
            }
            Reaction.Love -> {
                val x = if (hand) atX else 0.5f
                val y = if (hand) atY else 0.35f
                repeat(11) {
                    val big = it == 0
                    sprites += Sprite(
                        "❤️", x, y, if (big) 0.24f else rnd(0.09f, 0.17f), vx = if (big) 0f else rnd(-0.25f, 0.25f),
                        vy = rnd(0.25f, 0.4f), life = 2.8f, delay = if (big) 0f else rnd(0.05f, 0.6f),
                        sway = 0.02f, pop = true, angle = rnd(-0.25f, 0.25f),
                    )
                }
            }
            Reaction.Balloons -> {
                val colors = intArrayOf(0xFFE84855.toInt(), 0xFF3A86FF.toInt(), 0xFFFFBE0B.toInt(), 0xFF8338EC.toInt(), 0xFF06D6A0.toInt(), 0xFFFF7A00.toInt())
                repeat(10) {
                    // kept to the sides so the face stays clear
                    val x = if (it % 2 == 0) rnd(0f, 0.3f) else rnd(0.7f, 1f)
                    sprites += Sprite(
                        "balloon:${colors[it % colors.size]}", x, -0.12f, 0.13f, 0.236f,
                        vy = rnd(0.33f, 0.45f), life = 4.5f, delay = rnd(0f, 0.9f), sway = 0.025f, angle = rnd(-0.12f, 0.12f),
                    )
                }
            }
            Reaction.Confetti -> {
                val colors = intArrayOf(0xFFFF4D6D.toInt(), 0xFFFFC93C.toInt(), 0xFF4CC9F0.toInt(), 0xFF7BE495.toInt(), 0xFFB388FF.toInt(), 0xFFFFFFFF.toInt())
                repeat(170) {
                    sprites += Sprite(
                        "paper", rnd(-0.02f, 1.02f), rnd(1.0f, 1.12f), rnd(0.016f, 0.024f), rnd(0.028f, 0.042f),
                        vy = rnd(-0.42f, -0.28f), life = 4f, delay = rnd(0f, 1.4f), sway = rnd(0.01f, 0.03f),
                        angle = rnd(0f, 6.28f), spin = rnd(-4f, 4f), tumble = rnd(4f, 9f), color = colors[it % colors.size],
                    )
                }
            }
            Reaction.Fireworks -> {
                dim = 0.35f
                val colors = intArrayOf(0xFFFFD166.toInt(), 0xFFFF5C8A.toInt(), 0xFF5CE1E6.toInt(), 0xFFB8F35C.toInt(), 0xFFC77DFF.toInt())
                repeat(5) { b ->
                    val bx = rnd(0.15f, 0.85f)
                    val by = rnd(0.55f, 0.85f)
                    val at = b * 0.55f + rnd(0f, 0.2f)
                    val c = colors[b % colors.size]
                    sprites += Sprite("dot", bx, by, 0.2f, life = 0.4f, delay = at, color = c, glow = true, shrink = true)
                    repeat(64) {
                        val a = it / 64f * 2 * PI.toFloat() + rnd(-0.05f, 0.05f)
                        val speed = rnd(0.22f, 0.34f)
                        sprites += Sprite(
                            "dot", bx, by, rnd(0.026f, 0.036f), vx = cos(a) * speed, vy = sin(a) * speed, life = rnd(1.2f, 1.7f),
                            delay = at, gravity = -0.16f, color = c, glow = true, shrink = true,
                        )
                    }
                }
            }
            Reaction.Rain -> {
                dim = 0.4f
                repeat(220) {
                    sprites += Sprite(
                        "beam", rnd(-0.1f, 1.15f), rnd(1.05f, 1.4f), 0.004f, rnd(0.05f, 0.08f), vx = -0.18f, vy = rnd(-1.6f, -1.2f),
                        life = 1.2f, delay = rnd(0f, 2.6f), angle = -0.12f, color = 0xBBD0DCEE.toInt(), glow = true,
                    )
                }
            }
            Reaction.Lasers -> {
                dim = 0.55f
                val colors = intArrayOf(0xFF39FF14.toInt(), 0xFFFF2BD6.toInt(), 0xFF00E5FF.toInt())
                repeat(9) {
                    val x = it / 8f * 1.2f - 0.1f
                    val c = colors[it % colors.size]
                    // shone down from above, like stage lights behind the speaker
                    sprites += Sprite(
                        "beam", x, 1.02f, 0.013f, 1.6f, life = 3.6f, delay = rnd(0f, 0.25f), angle = PI.toFloat() + (x - 0.5f) * 0.8f,
                        spin = rnd(1.4f, 2.4f), sweep = rnd(0.35f, 0.6f), color = c, glow = true, fadeIn = 0.3f,
                    )
                    sprites += Sprite("dot", x, 1.02f, 0.07f, life = 3.6f, color = c, glow = true, fadeIn = 0.3f)
                }
            }
        }
        started = System.nanoTime()
        length = sprites.maxOf { it.delay + it.life }
    }

    /**
     * Draws into the current viewport of [width] x [height] pixels. The picture fills [left], [bottom], [w], [h]
     * of it, as fractions; the rest is black bars the effects stay out of.
     */
    fun draw(width: Int, height: Int, left: Float = 0f, bottom: Float = 0f, w: Float = 1f, h: Float = 1f) {
        if (sprites.isEmpty()) return
        val now = (System.nanoTime() - started) / 1e9f
        if (now > length) {
            sprites.clear()
            return
        }
        val p = program ?: Program(SPRITE_VERTEX, SPRITE_FRAGMENT).also { program = it }
        val aspect = height.toFloat() / width
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor((left * width).toInt(), (bottom * height).toInt(), (w * width).toInt(), (h * height).toInt())
        p.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1i(p.loc("uImage"), 0)
        GLES30.glUniform1f(p.loc("uAspect"), aspect)

        if (dim > 0f) {
            val level = dim * minOf(1f, now / 0.4f, (length - now) / 0.6f).coerceIn(0f, 1f)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture("paper"))
            GLES30.glUniform4f(p.loc("uRect"), (left + w / 2) * 2 - 1, (bottom + h / 2) * 2 - 1, w / aspect, h)
            GLES30.glUniform1f(p.loc("uAngle"), 0f)
            GLES30.glUniform4f(p.loc("uTint"), 0f, 0f, 0f, level)
            p.drawQuad(flipY = false)
        }

        for (s in sprites) {
            val t = now - s.delay
            if (t < 0 || t > s.life) continue
            val fadeOut = if (t > s.life * 0.75f) 1f - (t - s.life * 0.75f) / (s.life * 0.25f) else 1f
            val fade = (if (s.fadeIn > 0) minOf(1f, t / s.fadeIn) else 1f) * fadeOut
            var scale = if (s.pop && t < 0.35f) popIn(t / 0.35f) else 1f
            if (s.shrink) scale *= 1f - 0.6f * t / s.life
            val angle = s.angle + if (s.sweep > 0) s.sweep * sin(s.phase + s.spin * t) else s.spin * t
            var x = ((left + s.x * w) * 2 - 1) + (s.vx * t + s.sway * sin(s.phase + t * 2.5f)) * 2 * aspect
            var y = ((bottom + s.y * h) * 2 - 1) + (s.vy * t + 0.5f * s.gravity * t * t) * 2
            if (s.sweep > 0) {
                // turns around its foot, so the centre moves along the beam
                x += -sin(angle) * s.h * aspect
                y += cos(angle) * s.h
            }
            val sw = s.w * scale * if (s.tumble > 0) abs(cos(s.phase + s.tumble * t)).coerceAtLeast(0.15f) else 1f
            if (s.glow) GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE) else GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture(s.tex))
            GLES30.glUniform4f(p.loc("uRect"), x, y, sw, s.h * scale)
            GLES30.glUniform1f(p.loc("uAngle"), angle)
            val c = s.color
            val a = fade.coerceIn(0f, 1f) * Color.alpha(c) / 255f
            GLES30.glUniform4f(p.loc("uTint"), Color.red(c) / 255f * a, Color.green(c) / 255f * a, Color.blue(c) / 255f * a, if (s.glow) 0f else a)
            p.drawQuad(flipY = false)
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    // overshoots a little, like it bounces into place
    private fun popIn(f: Float): Float {
        val c = 1.7f
        val g = f - 1
        return 1 + (c + 1) * g * g * g + c * g * g
    }

    private fun texture(key: String) = textures.getOrPut(key) {
        val bitmap = when {
            key == "paper" -> Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            key == "dot" -> dot()
            key == "beam" -> beam()
            key.startsWith("balloon:") -> balloon(key.substringAfter(':').toInt())
            else -> emoji(key)
        }
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
        t[0]
    }
}

private fun emoji(text: String): Bitmap {
    val size = 256
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 200f
        textAlign = Paint.Align.CENTER
    }
    val fm = paint.fontMetrics
    Canvas(bitmap).drawText(text, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2, paint)
    return bitmap
}

/** A soft round glow, white so it can take any color. */
private fun dot(): Bitmap {
    val size = 64
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = size / 2f
    val paint = Paint().apply {
        shader = RadialGradient(c, c, c, intArrayOf(Color.WHITE, 0xAAFFFFFF.toInt(), 0), floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP)
    }
    Canvas(bitmap).drawCircle(c, c, c, paint)
    return bitmap
}

/** A thin line, bright in the middle and soft at the edges, fading toward its top end. */
private fun beam(): Bitmap {
    val w = 32
    val h = 256
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
        shader = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(0, Color.WHITE, 0), null, Shader.TileMode.CLAMP)
    })
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
        shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x22FFFFFF, Color.WHITE, Shader.TileMode.CLAMP)
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    })
    return bitmap
}

/** A glossy balloon with a knot and a string, in [color]. */
private fun balloon(color: Int): Bitmap {
    val w = 160
    val h = 290
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val body = RectF(10f, 6f, w - 10f, 196f)
    canvas.drawOval(body, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            body.centerX() - 30f, body.top + 55f, 170f,
            intArrayOf(mix(color, Color.WHITE, 0.45f), color, mix(color, Color.BLACK, 0.45f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
    })
    val knot = Path().apply {
        moveTo(w / 2f - 10f, body.bottom + 12f)
        lineTo(w / 2f + 10f, body.bottom + 12f)
        lineTo(w / 2f, body.bottom - 4f)
        close()
    }
    canvas.drawPath(knot, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = mix(color, Color.BLACK, 0.3f) })
    val string = Path().apply {
        moveTo(w / 2f, body.bottom + 12f)
        cubicTo(w / 2f - 14f, body.bottom + 40f, w / 2f + 14f, body.bottom + 62f, w / 2f, h.toFloat())
    }
    canvas.drawPath(string, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        this.color = 0xCCFFFFFF.toInt()
    })
    canvas.drawOval(RectF(body.left + 32f, body.top + 26f, body.left + 62f, body.top + 70f), Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = 0x66FFFFFF
    })
    return bitmap
}

private fun mix(a: Int, b: Int, f: Float) = Color.rgb(
    (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
)

private const val SPRITE_VERTEX = """#version 300 es
in vec2 aPos;
uniform vec4 uRect;
uniform float uAngle;
uniform float uAspect;
out vec2 vUv;
void main() {
    vUv = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5);
    float c = cos(uAngle);
    float s = sin(uAngle);
    vec2 q = aPos * uRect.zw;
    vec2 p = vec2(q.x * c - q.y * s, q.x * s + q.y * c);
    gl_Position = vec4(uRect.x + p.x * uAspect, uRect.y + p.y, 0.0, 1.0);
}"""

// textures are premultiplied; glow sprites pass alpha 0 so they add light instead of covering
private const val SPRITE_FRAGMENT = """#version 300 es
precision mediump float;
uniform sampler2D uImage;
uniform vec4 uTint;
in vec2 vUv;
out vec4 color;
void main() {
    vec4 t = texture(uImage, vUv);
    color = vec4(t.rgb * uTint.rgb, t.a * uTint.a);
}"""
