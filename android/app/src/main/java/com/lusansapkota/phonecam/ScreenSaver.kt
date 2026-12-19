package com.lusansapkota.phonecam

import android.app.Activity
import android.content.Context
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.delay

/** The "Keep screen on while live" setting, read once at start and changed from either side. */
var keepScreenOn by mutableStateOf(false)
    private set

fun loadKeepScreen(context: Context) {
    keepScreenOn = settings(context).getBoolean("keep_screen", false)
}

fun setKeepScreen(context: Context, on: Boolean) {
    settings(context).edit().putBoolean("keep_screen", on).apply()
    keepScreenOn = on
}

/**
 * Keeps the screen on while live over Wi-Fi, since Wi-Fi holds packets back once the screen goes off.
 * After a while untouched it goes fully black at lowest brightness with the bars hidden, so nothing lights an OLED
 * screen; a tap brings everything back.
 */
@Composable
fun ScreenSaver(content: @Composable BoxScope.() -> Unit) {
    val live = Link.state as? LinkState.Live
    val on = keepScreenOn && live != null && !live.usb
    val view = LocalView.current
    var touched by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var dark by remember { mutableStateOf(false) }

    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(on, touched) {
        dark = false
        if (on) {
            delay(15_000)
            dark = true
        }
    }
    DisposableEffect(dark) {
        val window = (view.context as Activity).window
        val bars = WindowCompat.getInsetsController(window, view)
        window.attributes = window.attributes.apply {
            screenBrightness = if (dark) 0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        if (dark) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
        onDispose {}
    }

    Box(
        Modifier
            .fillMaxSize()
            // sees every touch first without taking it, so the app works as usual
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        touched = System.currentTimeMillis()
                    }
                }
            },
    ) {
        content()
        if (dark) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    },
            )
        }
    }
}
