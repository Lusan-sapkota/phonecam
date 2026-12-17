package dev.phonecam.app

import androidx.camera.core.CameraSelector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview

@Preview(name = "Permission", device = "spec:width=411dp,height=914dp")
@Composable
private fun PermissionPreview() = PhoneCamTheme { PermissionScreen(onAllow = {}) }

@Preview(name = "Camera", device = "spec:width=411dp,height=914dp")
@Preview(name = "Camera landscape", device = "spec:width=914dp,height=411dp,orientation=landscape")
@Composable
private fun CameraPreviews() = PhoneCamTheme {
    var front by remember { mutableStateOf(false) }
    CameraScreen(
        controller = null,
        selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA
        else CameraSelector.DEFAULT_BACK_CAMERA,
        hasFront = true,
        hasBack = true,
        onSelectFront = { front = it },
    )
}
