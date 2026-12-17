package com.lusansapkota.phonecam

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

class AboutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        setContent { PhoneCamTheme { AboutScreen(version) } }
    }
}

@Composable
private fun AboutScreen(version: String) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeDrawingPadding()
            .padding(12.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.surfaceContainer, RoundedCornerShape(32.dp))
                .padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painterResource(R.drawable.ic_notification),
                contentDescription = null,
                modifier = Modifier.size(120.dp),
                tint = colors.primary,
            )
            Text(
                stringResource(R.string.app_name),
                modifier = Modifier.padding(top = 20.dp),
                style = MaterialTheme.typography.displaySmall,
            )
            Text(stringResource(R.string.about_version, version), color = colors.onSurfaceVariant)
            Text(
                stringResource(R.string.about_body),
                modifier = Modifier.padding(top = 16.dp),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
        Column(Modifier.clip(RoundedCornerShape(32.dp)), Arrangement.spacedBy(2.dp)) {
            LinkRow(R.string.about_website_title, R.string.about_website, "https://phonecam.lusansapkota.com.np")
            LinkRow(R.string.about_author_title, R.string.about_author, "https://github.com/Lusan-sapkota")
            LinkRow(R.string.about_license_title, R.string.about_license, "https://www.gnu.org/licenses/gpl-3.0.html")
            LinkRow(R.string.about_libraries_title, R.string.about_libraries, "https://www.apache.org/licenses/LICENSE-2.0")
        }
    }
}

@Composable
private fun LinkRow(title: Int, body: Int, url: String) {
    val uriHandler = LocalUriHandler.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            // openUri throws when the phone has no browser.
            .clickable { runCatching { uriHandler.openUri(url) } }
            .padding(horizontal = 24.dp, vertical = 16.dp),
        Arrangement.spacedBy(2.dp),
    ) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
