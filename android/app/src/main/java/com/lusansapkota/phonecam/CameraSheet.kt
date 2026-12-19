package com.lusansapkota.phonecam

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { settings(context) }
    var exposure by remember { mutableFloatStateOf(prefs.getFloat("exposure", 0f)) }
    var mirror by remember { mutableStateOf(prefs.getBoolean("mirror", false)) }
    var hd by remember { mutableStateOf(prefs.getBoolean("hd", true)) }
    var antiflicker by remember { mutableIntStateOf(prefs.getInt("antiflicker", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)) }
    var whiteBalance by remember { mutableIntStateOf(prefs.getInt("white_balance", CaptureRequest.CONTROL_AWB_MODE_AUTO)) }
    var stabilize by remember { mutableIntStateOf(prefs.getInt("stabilize", CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)) }
    var fps by remember { mutableIntStateOf(prefs.getInt("fps", 30)) }
    var gestures by remember { mutableStateOf(prefs.getBoolean("gestures", false)) }

    // Read once: the camera does not change while the sheet is open.
    val exposureSupported = remember { CameraService.camera?.cameraInfo?.exposureState?.isExposureCompensationSupported != false }
    val antiflickerModes = remember { CameraService.available(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES) }
    val whiteBalanceModes = remember { CameraService.available(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) }
    val canStabilize = remember {
        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON in
            CameraService.available(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
    }
    val can60 = remember { CameraService.supportsFps(60) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(stringResource(R.string.camera_settings), style = MaterialTheme.typography.titleLarge)

            if (exposureSupported) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(R.string.brightness, Modifier.padding(end = 16.dp))
                    Slider(
                        value = exposure,
                        onValueChange = {
                            // snap to the middle so normal brightness is easy to find again
                            exposure = if (abs(it) < 0.06f) 0f else it
                            CameraService.setExposure(context, exposure)
                        },
                        valueRange = -1f..1f,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (CameraService.isFront) {
                Toggle(R.string.mirror, mirror) {
                    mirror = it
                    CameraService.setMirror(context, it)
                }
            }

            if (canStabilize) {
                Toggle(R.string.stabilization, stabilize == CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) {
                    stabilize = if (it) CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                    CameraService.setControl(context, "stabilize", stabilize)
                }
            }

            Toggle(R.string.hand_gestures, gestures) {
                gestures = it
                setGestures(context, it)
            }

            Toggle(R.string.keep_screen, keepScreenOn) { setKeepScreen(context, it) }

            Choice(R.string.quality, listOf(0 to "720p", 1 to "1080p"), if (hd) 1 else 0) {
                hd = it == 1
                CameraService.setHd(context, hd)
            }

            if (can60) {
                Choice(R.string.frame_rate, listOf(30 to "30 fps", 60 to "60 fps"), fps) {
                    fps = it
                    CameraService.setControl(context, "fps", it)
                }
            }

            val flicker = listOf(
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO to stringResource(R.string.auto),
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ to "50 Hz",
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_60HZ to "60 Hz",
            ).filter { it.first in antiflickerModes }
            if (flicker.size > 1) {
                Choice(R.string.antiflicker, flicker, antiflicker) {
                    antiflicker = it
                    CameraService.setControl(context, "antiflicker", it)
                }
            }

            val balance = listOf(
                CaptureRequest.CONTROL_AWB_MODE_AUTO to stringResource(R.string.auto),
                CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT to stringResource(R.string.wb_daylight),
                CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to stringResource(R.string.wb_cloudy),
                CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT to stringResource(R.string.wb_indoor),
            ).filter { it.first in whiteBalanceModes }
            if (balance.size > 1) {
                Choice(R.string.white_balance, balance, whiteBalance) {
                    whiteBalance = it
                    CameraService.setControl(context, "white_balance", it)
                }
            }
        }
    }
}

@Composable
private fun Label(text: Int, modifier: Modifier = Modifier) {
    Text(stringResource(text), modifier, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Toggle(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(label, Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

/** A label over a row of options; tapping the selected one again does nothing. */
@Composable
private fun Choice(label: Int, options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(label)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, (value, text) ->
                SegmentedButton(
                    selected = selected == value,
                    onClick = { if (selected != value) onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    // no check mark, so four options fit on a phone
                    icon = {},
                ) { Text(text, maxLines = 1) }
            }
        }
    }
}
