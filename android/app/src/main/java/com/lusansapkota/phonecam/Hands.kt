package com.lusansapkota.phonecam

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** Side of the square picture the hands are looked for in, the frame fitted inside it. */
const val HAND_SQUARE = 768

/**
 * Turns hand poses into reactions, like a Mac does: thumbs up or down, a peace sign for balloons, heart hands,
 * and the two-handed versions. Runs a small palm finder, then reads the fingers of up to two hands.
 */
class HandWatcher(private val context: Context, private val onGesture: (Reaction, Float, Float) -> Unit) {
    /** The square picture, RGBA, top row first. Only written while [busy] is clear. */
    val pixels: ByteBuffer = ByteBuffer.allocateDirect(HAND_SQUARE * HAND_SQUARE * 4).order(ByteOrder.nativeOrder())
    val busy = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()
    private var palm: Interpreter? = null
    private var marks: Interpreter? = null
    private val palmIn = floats(192 * 192 * 3)
    private val palmBoxes = floats(2016 * 18)
    private val palmScores = floats(2016)
    private val markIn = floats(224 * 224 * 3)
    private val markOut = Array(4) { floats(63) }
    private val anchors = anchors()

    private val recent = ArrayDeque<Reaction?>()
    private var held: Reaction? = null
    private var firedAt = 0L
    /** Where each hand was last seen, as crops: centre x, centre y, size, angle. Following them skips the palm search. */
    private val tracks = ArrayList<FloatArray>()
    private var looks = 0

    /** True while a hand is in view, so the next look can come sooner. */
    val tracking get() = tracks.isNotEmpty()

    /** Looks at [pixels], which hold a [frameW] x [frameH] picture fitted in the square, shown turned by [turn] quarter turns. */
    fun look(frameW: Int, frameH: Int, turn: Int) {
        busy.set(true)
        executor.execute {
            try {
                val hands = find(frameW, frameH).map { turned(it, turn) }
                val (g, x, y) = gesture(hands) ?: Triple(null, 0f, 0f)
                // the picture, turned upright, sits centred in the square
                val (w, h) = if (turn % 2 == 1) frameH to frameW else frameW to frameH
                val pw = w.toFloat() / maxOf(w, h)
                val ph = h.toFloat() / maxOf(w, h)
                feed(g, (x - (1 - pw) / 2) / pw, (y - (1 - ph) / 2) / ph)
            } catch (t: Throwable) {
                Log.e("PhoneCamHands", "Hand check failed", t)
            } finally {
                busy.set(false)
            }
        }
    }

    fun release() {
        executor.execute {
            palm?.close()
            marks?.close()
            palm = null
            marks = null
        }
    }

    /** Fires when two of the last three looks agree, once per pose until the hand changes. */
    private fun feed(g: Reaction?, x: Float, y: Float) {
        recent.addLast(g)
        if (recent.size > 3) recent.removeFirst()
        if (held != null && recent.takeLast(2).none { it == held }) held = null
        val now = System.currentTimeMillis()
        if (g != null && g != held && recent.count { it == g } >= 2 && now - firedAt > 1500) {
            held = g
            firedAt = now
            onGesture(g, x, y)
        }
    }

    /** Up to two hands as 21 points each, x then y, as fractions of the square with y down. */
    private fun find(frameW: Int, frameH: Int): List<FloatArray> {
        looks++
        val crops = ArrayList(tracks)
        if (crops.size < 2 && (crops.isEmpty() || looks % 3 == 0)) {
            // every other search zooms into the middle of the picture, where a hand further away is still big enough
            val zoom = minOf(frameW, frameH).toFloat() / maxOf(frameW, frameH)
            val size = if (crops.isEmpty() && looks % 2 == 0) zoom else 1f
            for (c in palms(size)) {
                if (crops.size < 2 && crops.none { abs(it[0] - c[0]) < it[2] * 0.3f && abs(it[1] - c[1]) < it[2] * 0.3f }) crops += c
            }
        }
        tracks.clear()
        val m = marks ?: Interpreter(model("hand_landmark_lite.tflite"), Interpreter.Options().setNumThreads(2)).also { marks = it }
        return crops.mapNotNull { (cx, cy, size, r) ->
            sample(cx, cy, size, r, 224, markIn)
            markOut.forEach { it.rewind() }
            m.runForMultipleInputsOutputs(
                arrayOf(markIn),
                outputs(m, "Identity" to markOut[0], "Identity_1" to markOut[1], "Identity_2" to markOut[2], "Identity_3" to markOut[3]),
            )
            val present = (markOut[1].rewind() as ByteBuffer).asFloatBuffer()[0]
            if (present < 0.5f) return@mapNotNull null
            val raw = (markOut[0].rewind() as ByteBuffer).asFloatBuffer()
            val c = cos(r)
            val s = sin(r)
            val points = FloatArray(42) {
                val k = it / 2
                val lx = raw[k * 3] / 224 - 0.5f
                val ly = raw[k * 3 + 1] / 224 - 0.5f
                if (it % 2 == 0) cx + (lx * c - ly * s) * size else cy + (lx * s + ly * c) * size
            }
            val next = follow(points)
            if (tracks.none { abs(it[0] - next[0]) < it[2] * 0.3f && abs(it[1] - next[1]) < it[2] * 0.3f }) {
                tracks += next
                points
            } else {
                null
            }
        }
    }

    /** Palms found in a centred square crop [size] wide, as hand crops. */
    private fun palms(size: Float): List<FloatArray> {
        val p = palm ?: Interpreter(model("palm_detection_lite.tflite"), Interpreter.Options().setNumThreads(2)).also { palm = it }
        sample(0.5f, 0.5f, size, 0f, 192, palmIn)
        palmBoxes.rewind()
        palmScores.rewind()
        p.runForMultipleInputsOutputs(arrayOf(palmIn), outputs(p, "Identity" to palmBoxes, "Identity_1" to palmScores))
        val boxes = (palmBoxes.rewind() as ByteBuffer).asFloatBuffer()
        val scores = (palmScores.rewind() as ByteBuffer).asFloatBuffer()
        fun x(v: Float, i: Int) = 0.5f + (v / 192 + anchors[i * 2] - 0.5f) * size
        fun y(v: Float, i: Int) = 0.5f + (v / 192 + anchors[i * 2 + 1] - 0.5f) * size
        // a raw score above 0 is a sigmoid above one half
        return (0 until 2016).filter { scores[it] > 0f }.sortedByDescending { scores[it] }.take(4).map { i ->
            val b = i * 18
            val box = maxOf(boxes[b + 2], boxes[b + 3]) / 192 * size
            // wrist and middle finger knuckle give the hand's direction
            val r = angle(x(boxes[b + 4], i), y(boxes[b + 5], i), x(boxes[b + 8], i), y(boxes[b + 9], i))
            // the hand reaches past the palm toward the fingers
            floatArrayOf(x(boxes[b], i) + 0.5f * box * sin(r), y(boxes[b + 1], i) - 0.5f * box * cos(r), box * 2.6f, r)
        }
    }

    /** Fills [out] with an [n] x [n] crop of the square, centred at [cx], [cy], [size] wide, turned by [r] radians. */
    private fun sample(cx: Float, cy: Float, size: Float, r: Float, n: Int, out: ByteBuffer) {
        out.rewind()
        val c = cos(r)
        val s = sin(r)
        for (j in 0 until n) {
            val ly = ((j + 0.5f) / n - 0.5f) * size
            for (i in 0 until n) {
                val lx = ((i + 0.5f) / n - 0.5f) * size
                val x = (cx + lx * c - ly * s) * HAND_SQUARE - 0.5f
                val y = (cy + lx * s + ly * c) * HAND_SQUARE - 0.5f
                val x0 = floor(x).toInt()
                val y0 = floor(y).toInt()
                val fx = x - x0
                val fy = y - y0
                val w00 = (1 - fx) * (1 - fy)
                val w10 = fx * (1 - fy)
                val w01 = (1 - fx) * fy
                val w11 = fx * fy
                val i00 = index(x0, y0)
                val i10 = index(x0 + 1, y0)
                val i01 = index(x0, y0 + 1)
                val i11 = index(x0 + 1, y0 + 1)
                for (ch in 0 until 3) {
                    out.putFloat((w00 * at(i00, ch) + w10 * at(i10, ch) + w01 * at(i01, ch) + w11 * at(i11, ch)) / 255f)
                }
            }
        }
        out.rewind()
    }

    /** Byte offset of a pixel, or -1 outside the square, which reads as black. */
    private fun index(x: Int, y: Int) = if (x < 0 || y < 0 || x >= HAND_SQUARE || y >= HAND_SQUARE) -1 else (y * HAND_SQUARE + x) * 4

    private fun at(i: Int, ch: Int) = if (i < 0) 0 else pixels.get(i + ch).toInt() and 0xFF

    private fun model(name: String): ByteBuffer = context.assets.openFd(name).use { fd ->
        FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
    }
}

private fun floats(n: Int) = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())

private fun outputs(i: Interpreter, vararg named: Pair<String, ByteBuffer>): Map<Int, Any> =
    (0 until i.outputTensorCount).associateWith { k -> named.first { it.first == i.getOutputTensor(k).name() }.second }

/** The palm finder's 2016 anchor centres: a 24 x 24 grid with 2 each, then a 12 x 12 grid with 6 each. */
private fun anchors(): FloatArray {
    val out = ArrayList<Float>(4032)
    for ((grid, n) in listOf(24 to 2, 12 to 6)) {
        for (y in 0 until grid) for (x in 0 until grid) repeat(n) {
            out += (x + 0.5f) / grid
            out += (y + 0.5f) / grid
        }
    }
    return out.toFloatArray()
}

/** Turn that makes the line from wrist to knuckle point straight up. */
private fun angle(wx: Float, wy: Float, kx: Float, ky: Float): Float {
    val r = (PI / 2 - atan2(-(ky - wy), kx - wx)).toFloat()
    return ((r + PI) % (2 * PI) - PI).toFloat()
}

/** The crop for the next look: the hand's own box, upright, twice as big and nudged toward the fingers. */
private fun follow(p: FloatArray): FloatArray {
    val r = angle(p[0], p[1], p[18], p[19])
    val c = cos(r)
    val s = sin(r)
    var u0 = Float.MAX_VALUE
    var u1 = -Float.MAX_VALUE
    var v0 = Float.MAX_VALUE
    var v1 = -Float.MAX_VALUE
    for (k in 0 until 21) {
        val u = p[k * 2] * c + p[k * 2 + 1] * s
        val v = -p[k * 2] * s + p[k * 2 + 1] * c
        u0 = minOf(u0, u); u1 = maxOf(u1, u); v0 = minOf(v0, v); v1 = maxOf(v1, v)
    }
    val h = v1 - v0
    val cu = (u0 + u1) / 2
    val cv = (v0 + v1) / 2 - 0.1f * h
    return floatArrayOf(cu * c - cv * s, cu * s + cv * c, maxOf(u1 - u0, h) * 2f, r)
}

/** The hand's points as the viewer sees them, after the picture is turned upright. */
private fun turned(p: FloatArray, turn: Int): FloatArray {
    val q = p.copyOf()
    repeat(turn) {
        for (k in 0 until 21) {
            val x = q[k * 2]
            q[k * 2] = 1 - q[k * 2 + 1]
            q[k * 2 + 1] = x
        }
    }
    return q
}

private enum class Pose { Up, Down, Peace, Horns }

private fun dist(p: FloatArray, a: Int, b: FloatArray = p, c: Int = a) = hypot(p[a * 2] - b[c * 2], p[a * 2 + 1] - b[c * 2 + 1])

/** Fingers are read by how far each tip is from the wrist compared to its middle joint, so any hand angle works. */
private fun pose(p: FloatArray): Pose? {
    val toWrist = { k: Int -> dist(p, k, p, 0) }
    val out = intArrayOf(8, 12, 16, 20).map { toWrist(it) > toWrist(it - 2) * 1.12f }
    val curled = intArrayOf(8, 12, 16, 20).map { toWrist(it) < toWrist(it - 2) }
    val palm = dist(p, 0, p, 9)
    val thumb = dist(p, 4, p, 5) > palm * 0.6f && toWrist(4) > toWrist(3)
    val vx = p[8] - p[4]
    val vy = p[9] - p[5]
    if (thumb && curled.all { it } && abs(vy) > 1.3f * abs(vx)) return if (vy < 0) Pose.Up else Pose.Down
    if (out[0] && out[1] && curled[2] && curled[3]) return Pose.Peace
    if (out[0] && out[3] && curled[1] && curled[2]) return Pose.Horns
    return null
}

/** The reaction the hands ask for, and where: the middle of the hand making it, as square fractions. */
private fun gesture(hands: List<FloatArray>): Triple<Reaction, Float, Float>? {
    if (hands.isEmpty()) return null
    fun at(p: FloatArray) = p[18] to p[19]
    if (hands.size == 2) {
        val (a, b) = hands
        val palm = (dist(a, 0, a, 9) + dist(b, 0, b, 9)) / 2
        // heart hands: index tips touch above, thumb tips touch below
        if (dist(a, 8, b, 8) < palm * 0.6f && dist(a, 4, b, 4) < palm * 0.6f && a[17] < a[9] && b[17] < b[9]) {
            return Triple(Reaction.Love, (a[16] + b[16]) / 2, (a[17] + b[17] + a[9] + b[9]) / 4)
        }
        val pa = pose(a)
        if (pa != null && pa == pose(b)) {
            val both = when (pa) {
                Pose.Up -> Reaction.Fireworks
                Pose.Down -> Reaction.Rain
                Pose.Peace -> Reaction.Confetti
                Pose.Horns -> Reaction.Lasers
            }
            return Triple(both, 0.5f, 0.5f)
        }
    }
    for (h in hands) {
        val r = when (pose(h)) {
            Pose.Up -> Reaction.Like
            Pose.Down -> Reaction.Dislike
            Pose.Peace -> Reaction.Balloons
            else -> null
        } ?: continue
        val (x, y) = at(h)
        return Triple(r, x, y)
    }
    return null
}
