package com.lusansapkota.phonecam

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/** The effects in use; main thread only. */
var currentEffects by mutableStateOf(Effects())
    private set

/** Saves and applies effects, from the phone's own screen or from the laptop. Main thread only. */
fun applyEffects(context: Context, new: Effects, reloadBackground: Boolean = false) {
    val old = currentEffects
    currentEffects = new
    saveEffects(context, new)
    val processor = effectProcessor(context)
    processor.effects = new
    if (reloadBackground || new.mode != old.mode || new.background != old.background) {
        val app = context.applicationContext
        thread { processor.setBackground(backgroundBitmap(app, new)) }
    }
}

/**
 * Every setting the laptop can show, one per line: key, kind (section, toggle, choice or slider), label,
 * value and options, separated by tabs. Choice options are `value=label` joined by `;`, slider options `min;max`.
 * The laptop draws whatever arrives, so only what this phone supports is listed, in the phone's language.
 */
fun describeControls(context: Context): String {
    val p = settings(context)
    fun s(id: Int) = context.getString(id)
    val lines = mutableListOf<String>()
    fun add(key: String, kind: String, label: String, value: Any = "", options: String = "") {
        lines += listOf(key, kind, label, value.toString(), options).joinToString("\t")
    }
    fun choices(vararg o: Pair<Any, String>) = o.joinToString(";") { "${it.first}=${it.second}" }

    val front = CameraService.isFront
    add("", "section", s(R.string.camera_settings))
    val pm = context.packageManager
    if (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT) && pm.hasSystemFeature(PackageManager.FEATURE_CAMERA)) {
        add("camera", "choice", s(R.string.camera_settings), if (front) "front" else "back",
            choices("front" to s(R.string.camera_front), "back" to s(R.string.camera_back)))
    }
    CameraService.camera?.cameraInfo?.zoomState?.value?.let { z ->
        if (z.maxZoomRatio > z.minZoomRatio) add("zoom", "slider", s(R.string.zoom), CameraService.zoom.floatValue, "${z.minZoomRatio};${minOf(z.maxZoomRatio, 10f)}")
    }
    if (!front && CameraService.hasFlash) add("torch", "toggle", s(R.string.flashlight), if (CameraService.torch) 1 else 0)
    if (CameraService.camera?.cameraInfo?.exposureState?.isExposureCompensationSupported == true) {
        add("exposure", "slider", s(R.string.brightness), p.getFloat("exposure", 0f), "-1;1")
    }
    if (front) add("mirror", "toggle", s(R.string.mirror), if (p.getBoolean("mirror", false)) 1 else 0)
    if (CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON in CameraService.available(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)) {
        val on = p.getInt("stabilize", CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF) == CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
        add("stabilize", "toggle", s(R.string.stabilization), if (on) 1 else 0)
    }
    add("hd", "choice", s(R.string.quality), if (p.getBoolean("hd", true)) 1 else 0, choices(0 to "720p", 1 to "1080p"))
    if (CameraService.supportsFps(60)) add("fps", "choice", s(R.string.frame_rate), p.getInt("fps", 30), choices(30 to "30 fps", 60 to "60 fps"))
    val flicker = CameraService.available(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
    listOf(
        CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO to s(R.string.auto),
        CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ to "50 Hz",
        CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_60HZ to "60 Hz",
    ).filter { it.first in flicker }.takeIf { it.size > 1 }?.let {
        add("antiflicker", "choice", s(R.string.antiflicker), p.getInt("antiflicker", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO), choices(*it.toTypedArray()))
    }
    val balance = CameraService.available(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
    listOf(
        CaptureRequest.CONTROL_AWB_MODE_AUTO to s(R.string.auto),
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT to s(R.string.wb_daylight),
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to s(R.string.wb_cloudy),
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT to s(R.string.wb_indoor),
    ).filter { it.first in balance }.takeIf { it.size > 1 }?.let {
        add("wb", "choice", s(R.string.white_balance), p.getInt("white_balance", CaptureRequest.CONTROL_AWB_MODE_AUTO), choices(*it.toTypedArray()))
    }

    val e = currentEffects
    add("", "section", s(R.string.effects))
    add("effect", "choice", s(R.string.effects), e.mode.name.lowercase(), choices(
        "off" to s(R.string.effect_off), "blur" to s(R.string.effect_blur), "background" to s(R.string.effect_background),
    ))
    if (e.mode == EffectMode.Blur) add("blur", "slider", s(R.string.blur_strength), e.blur, "0;1")
    if (e.mode == EffectMode.Background) {
        val backdrops = BACKGROUNDS.mapIndexed { i, b -> i to s(b.name) } +
            if (hasCustomBackground(context)) listOf(CUSTOM_BACKGROUND to s(R.string.bg_your_photo)) else emptyList()
        add("background", "choice", s(R.string.effect_background), e.background, choices(*backdrops.toTypedArray()))
    }
    add("filter", "choice", s(R.string.filter), e.filter, choices(*FILTERS.mapIndexed { i, f -> i to s(f.name) }.toTypedArray()))
    add("", "section", s(R.string.phone_section))
    add("gestures", "toggle", s(R.string.hand_gestures), if (p.getBoolean("gestures", false)) 1 else 0)
    add("keep_screen", "toggle", s(R.string.keep_screen), if (keepScreenOn) 1 else 0)
    return lines.joinToString("\n")
}

/** A change sent from the paired laptop. Values come from the list above; anything else is ignored. Main thread only. */
fun applyRemote(context: Context, key: String, value: String) {
    val on = value == "1"
    val e = currentEffects
    when (key) {
        "camera" -> CameraService.switchCamera(context, value == "front")
        "zoom" -> value.toFloatOrNull()?.let { CameraService.setZoom(context, it) }
        "torch" -> CameraService.setTorch(context, on)
        "exposure" -> value.toFloatOrNull()?.let { CameraService.setExposure(context, it.coerceIn(-1f, 1f)) }
        "mirror" -> CameraService.setMirror(context, on)
        "stabilize" -> CameraService.setControl(
            context, "stabilize",
            if (on) CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
        )
        "hd" -> CameraService.setHd(context, on)
        "fps" -> value.toIntOrNull()?.takeIf { it == 30 || it == 60 }?.let { CameraService.setControl(context, "fps", it) }
        "antiflicker" -> value.toIntOrNull()?.let { CameraService.setControl(context, "antiflicker", it) }
        "wb" -> value.toIntOrNull()?.let { CameraService.setControl(context, "white_balance", it) }
        "effect" -> EffectMode.entries.find { it.name.lowercase() == value }?.let { applyEffects(context, e.copy(mode = it)) }
        "blur" -> value.toFloatOrNull()?.let { applyEffects(context, e.copy(blur = it.coerceIn(0f, 1f))) }
        "background" -> value.toIntOrNull()
            ?.takeIf { it in BACKGROUNDS.indices || (it == CUSTOM_BACKGROUND && hasCustomBackground(context)) }
            ?.let { applyEffects(context, e.copy(mode = EffectMode.Background, background = it)) }
        "gestures" -> setGestures(context, on)
        "keep_screen" -> setKeepScreen(context, on)
        "filter" -> value.toIntOrNull()?.takeIf { it in FILTERS.indices }?.let { applyEffects(context, e.copy(filter = it)) }
    }
}

fun setGestures(context: Context, on: Boolean) {
    settings(context).edit().putBoolean("gestures", on).apply()
    effectProcessor(context).gestures = on
}
