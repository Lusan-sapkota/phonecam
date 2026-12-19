package com.lusansapkota.phonecam

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val LiveGreen = Color(0xFF34C759)
private const val DOCS_URL = "https://phonecam.lusansapkota.com.np/docs"

/** Shown over the picture only when the user has something to do. */
@Composable
fun LinkHint(wifi: Boolean, modifier: Modifier) {
    val text = when (val state = Link.state) {
        LinkState.Searching -> if (wifi) return else stringResource(R.string.usb_plug_hint)
        is LinkState.Denied -> stringResource(R.string.link_denied, state.laptop)
        is LinkState.Busy -> stringResource(R.string.link_busy, state.laptop)
        else -> return
    }
    Text(
        text,
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}

/** One quiet line under the picture; its arrow hints at the connection page to the right. */
@Composable
fun StatusLine(wifi: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val state = Link.state
    val text = when (state) {
        is LinkState.Live -> stringResource(R.string.link_live, state.laptop)
        is LinkState.Pairing -> stringResource(R.string.link_pairing, state.laptop)
        else -> stringResource(if (wifi) R.string.link_searching else R.string.link_waiting_usb)
    }
    Row(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = stringResource(R.string.connection), onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(8.dp).background(
                if (state is LinkState.Live) LiveGreen else MaterialTheme.colorScheme.outlineVariant,
                CircleShape,
            )
        )
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Both screens show the same code only when nothing sits between phone and laptop. */
@Composable
fun PairingDialog() {
    val state = Link.state as? LinkState.Pairing ?: return
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.pair_title, state.laptop)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.pair_body, state.laptop))
                Text(
                    state.code,
                    style = MaterialTheme.typography.displaySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        },
        confirmButton = { TextButton(onClick = { Link.confirm(true) }) { Text(stringResource(R.string.pair_confirm)) } },
        dismissButton = { TextButton(onClick = { Link.confirm(false) }) { Text(stringResource(R.string.pair_cancel)) } },
    )
}

/** Second page: which laptop gets the video and how, every paired laptop, and where to learn more. */
@Composable
fun ConnectionPage(wifi: Boolean, onSelectWifi: (Boolean) -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(stringResource(R.string.connection), style = MaterialTheme.typography.headlineSmall)
        val live = Link.state as? LinkState.Live
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(10.dp).background(if (live != null) LiveGreen else MaterialTheme.colorScheme.outlineVariant, CircleShape))
            Column(Modifier.weight(1f)) {
                Text(live?.laptop ?: stringResource(R.string.connection_none), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(if (wifi) R.string.connection_wifi else R.string.connection_usb),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { onSelectWifi(!wifi) }) {
                Text(stringResource(if (wifi) R.string.switch_to_usb else R.string.switch_to_wifi))
            }
        }
        Link.detail?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            stringResource(R.string.this_phone, remember { deviceName(context) }),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider()
        LaptopList(live?.laptop)
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { context.startActivity(Intent(context, AboutActivity::class.java)) },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.about_title)) }
            OutlinedButton(
                onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOCS_URL))) },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.docs)) }
        }
    }
}

@Composable
private fun LaptopList(live: String?) {
    val context = LocalContext.current
    // re-read when the live laptop changes, since connecting saves a new one
    var laptops by remember(live) { mutableStateOf(Link.laptops(context)) }
    var forgetting by remember { mutableStateOf<Laptop?>(null) }
    forgetting?.let { laptop ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text(stringResource(R.string.forget_title, laptop.name)) },
            text = { Text(stringResource(R.string.forget_body)) },
            confirmButton = {
                TextButton(onClick = {
                    Link.forget(context, laptop)
                    laptops = Link.laptops(context)
                    forgetting = null
                }) { Text(stringResource(R.string.laptop_forget)) }
            },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text(stringResource(R.string.pair_cancel)) } },
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.laptops), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (laptops.isEmpty()) {
            Text(stringResource(R.string.laptops_none), style = MaterialTheme.typography.bodySmall)
        }
        for (laptop in laptops) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(laptop.name)
                    val connected = laptop.name == live
                    Text(
                        listOfNotNull(
                            stringResource(R.string.laptop_connected).takeIf { connected },
                            laptop.host,
                        ).joinToString(" · ").ifEmpty { stringResource(R.string.laptop_usb_only) },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { forgetting = laptop }) { Text(stringResource(R.string.laptop_forget)) }
            }
        }
    }
}
