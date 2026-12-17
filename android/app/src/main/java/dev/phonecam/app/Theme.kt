package dev.phonecam.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

private val PhoneCamColors = darkColorScheme(
    primary = Color(0xFFF1F4FA),
    onPrimary = Color.Black,
    surface = Color.Black,
    onSurface = Color(0xFFF1F4FA),
    onSurfaceVariant = Color(0xFFA3ABBA),
    surfaceContainer = Color(0xFF1E222B),
)

@Composable
fun PhoneCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = PhoneCamColors) {
        Surface(Modifier.fillMaxSize(), content = content)
    }
}
