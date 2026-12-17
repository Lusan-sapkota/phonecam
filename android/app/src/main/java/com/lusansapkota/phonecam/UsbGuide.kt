package com.lusansapkota.phonecam

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun UsbGuide(developerOptions: Boolean) {
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(32.dp))
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        Arrangement.spacedBy(24.dp),
    ) {
        Text(
            stringResource(R.string.usb_title),
            modifier = Modifier.padding(end = 48.dp),
            style = MaterialTheme.typography.headlineSmall,
        )
        Step(1, stringResource(R.string.usb_developer_title), stringResource(R.string.usb_developer_body)) {
            if (developerOptions) {
                Text(stringResource(R.string.usb_done), color = MaterialTheme.colorScheme.primary)
            } else {
                FilledTonalButton({ context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }) {
                    Text(stringResource(R.string.usb_open_about))
                }
            }
        }
        Step(2, stringResource(R.string.usb_debugging_title), stringResource(R.string.usb_debugging_body)) {
            FilledTonalButton(
                onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                },
                enabled = developerOptions,
            ) {
                Text(stringResource(R.string.usb_open_developer))
            }
        }
        Step(3, stringResource(R.string.usb_plug_title), stringResource(R.string.usb_plug_body)) {}
    }
}

@Composable
private fun Step(number: Int, title: String, body: String, action: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            "$number",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            action()
        }
    }
}
