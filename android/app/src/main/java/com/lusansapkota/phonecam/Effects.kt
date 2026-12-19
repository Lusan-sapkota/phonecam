package com.lusansapkota.phonecam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import androidx.annotation.StringRes
import java.io.File

enum class EffectMode { Off, Blur, Background }

/** Saved after every change, so effects come back exactly as left. */
data class Effects(
    val mode: EffectMode = EffectMode.Off,
    val blur: Float = 0.6f,
    /** Index into [BACKGROUNDS], or [CUSTOM_BACKGROUND] for the user's own photo. */
    val background: Int = 0,
    val filter: Int = 0,
)

const val CUSTOM_BACKGROUND = -1

private const val PREFS = "settings"

fun loadEffects(context: Context): Effects {
    val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    return Effects(
        mode = EffectMode.entries.getOrElse(p.getInt("effect_mode", 0)) { EffectMode.Off },
        blur = p.getFloat("effect_blur", 0.6f),
        background = p.getInt("effect_background", 0),
        filter = p.getInt("effect_filter", 0).coerceIn(FILTERS.indices),
    )
}

fun saveEffects(context: Context, e: Effects) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putInt("effect_mode", e.mode.ordinal)
        .putFloat("effect_blur", e.blur)
        .putInt("effect_background", e.background)
        .putInt("effect_filter", e.filter)
        .apply()
}

fun settings(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

/** A color filter: out = matrix * rgb + offset, matrix in row-major order. */
class Filter(@StringRes val name: Int, val matrix: FloatArray, val offset: FloatArray = floatArrayOf(0f, 0f, 0f))

private fun saturation(s: Float, r: Float = 1f, g: Float = 1f, b: Float = 1f): FloatArray {
    val l = floatArrayOf(0.299f, 0.587f, 0.114f)
    val gain = floatArrayOf(r, g, b)
    return FloatArray(9) { i ->
        val row = i / 3
        val col = i % 3
        ((1 - s) * l[col] + if (row == col) s else 0f) * gain[row]
    }
}

val FILTERS = listOf(
    Filter(R.string.filter_none, saturation(1f)),
    Filter(R.string.filter_warm, saturation(1.05f, 1.08f, 1f, 0.88f), floatArrayOf(0.02f, 0.01f, 0f)),
    Filter(R.string.filter_cool, saturation(1f, 0.92f, 1f, 1.1f)),
    Filter(R.string.filter_vivid, saturation(1.35f)),
    Filter(R.string.filter_fade, saturation(0.75f, 0.85f, 0.85f, 0.85f), floatArrayOf(0.07f, 0.07f, 0.08f)),
    Filter(R.string.filter_mono, saturation(0f)),
)

/** Studio backdrops are a lit paper sweep: [top] is the spot color, [bottom] the edges. Others get soft lights in [glow]. */
class Backdrop(@StringRes val name: Int, val top: Int, val bottom: Int, val glow: Int = 0, val studio: Boolean = false)

/** Built-in backgrounds, drawn in code so no image files or licenses are needed. */
val BACKGROUNDS = listOf(
    Backdrop(R.string.bg_studio, 0xFF9A9EA6.toInt(), 0xFF34363C.toInt(), studio = true),
    Backdrop(R.string.bg_studio_light, 0xFFF4F3F0.toInt(), 0xFFB3B0AA.toInt(), studio = true),
    Backdrop(R.string.bg_studio_dark, 0xFF50535B.toInt(), 0xFF101114.toInt(), studio = true),
    Backdrop(R.string.bg_studio_warm, 0xFFE0CBAE.toInt(), 0xFF6A553F.toInt(), studio = true),
    Backdrop(R.string.bg_studio_blue, 0xFF5A86B3.toInt(), 0xFF14233A.toInt(), studio = true),
    Backdrop(R.string.bg_dusk, 0xFF3B2A6B.toInt(), 0xFFE07A5F.toInt(), 0x66FFC83D),
    Backdrop(R.string.bg_ocean, 0xFF0F4C5C.toInt(), 0xFF06202B.toInt(), 0x5532D3C4),
    Backdrop(R.string.bg_night, 0xFF231F3A.toInt(), 0xFF0B0A12.toInt(), 0x66FFC83D),
    Backdrop(R.string.bg_forest, 0xFF2F5D3A.toInt(), 0xFF0F2416.toInt(), 0x44D4F5A0),
)

fun drawBackdrop(b: Backdrop, width: Int, height: Int): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val w = width.toFloat()
    val h = height.toFloat()
    if (b.studio) {
        val spot = RadialGradient(0.5f * w, 0.4f * h, 0.85f * maxOf(w, h), b.top, b.bottom, Shader.TileMode.CLAMP)
        canvas.drawPaint(Paint().apply { shader = spot })
        // the floor sweep is a little darker than the wall
        canvas.drawRect(0f, 0.7f * h, w, h, Paint().apply {
            shader = LinearGradient(0f, 0.7f * h, 0f, h, 0, 0x33000000, Shader.TileMode.CLAMP)
        })
        return bmp
    }
    canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, h, b.top, b.bottom, Shader.TileMode.CLAMP) })
    // soft out-of-focus lights
    val m = minOf(w, h)
    listOf(Triple(0.18f, 0.25f, 0.30f), Triple(0.80f, 0.20f, 0.22f), Triple(0.65f, 0.75f, 0.35f), Triple(0.30f, 0.85f, 0.18f))
        .forEach { (x, y, r) ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(x * w, y * h, r * m, b.glow, 0, Shader.TileMode.CLAMP)
            }
            canvas.drawCircle(x * w, y * h, r * m, paint)
        }
    return bmp
}

private fun customFile(context: Context) = File(context.filesDir, "background.jpg")

fun hasCustomBackground(context: Context) = customFile(context).exists()

/** Copies a picked photo into app storage, so it still works after the picker's access ends. */
fun saveCustomBackground(context: Context, uri: Uri): Boolean = runCatching {
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
        val scale = minOf(1f, 1920f / maxOf(info.size.width, info.size.height))
        d.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    customFile(context).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
}.isSuccess

fun backgroundBitmap(context: Context, e: Effects): Bitmap? = when {
    e.mode != EffectMode.Background -> null
    e.background == CUSTOM_BACKGROUND -> BitmapFactory.decodeFile(customFile(context).path)
    else -> drawBackdrop(BACKGROUNDS.getOrElse(e.background) { BACKGROUNDS[0] }, 1280, 1280)
}
