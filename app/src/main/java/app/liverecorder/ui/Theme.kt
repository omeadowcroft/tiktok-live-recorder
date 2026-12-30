package app.liverecorder.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Red = Color(0xFFD7263D)

private val Light = lightColorScheme(
    primary = Red, onPrimary = Color.White,
    secondary = Color(0xFF1B1C1E), onSecondary = Color.White,
    background = Color(0xFFF6F6F4), onBackground = Color(0xFF1B1C1E),
    surface = Color(0xFFF6F6F4), onSurface = Color(0xFF1B1C1E),
    surfaceVariant = Color.White, onSurfaceVariant = Color(0xFF5E6166),
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerLow = Color.White,
    outline = Color(0xFFC9CBCF), outlineVariant = Color(0xFFE4E5E7), error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFE5485B), onPrimary = Color.White,
    secondary = Color(0xFFEDEDEB), onSecondary = Color(0xFF17181A),
    background = Color(0xFF121314), onBackground = Color(0xFFEDEDEB),
    surface = Color(0xFF121314), onSurface = Color(0xFFEDEDEB),
    surfaceVariant = Color(0xFF1C1D1F), onSurfaceVariant = Color(0xFFA2A5AB),
    surfaceContainer = Color(0xFF1C1D1F), surfaceContainerHigh = Color(0xFF242528), surfaceContainerLow = Color(0xFF1C1D1F),
    outline = Color(0xFF44474C), outlineVariant = Color(0xFF2C2E31), error = Color(0xFFF2B8B5),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Dark else Light,
    shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(12.dp), extraLarge = RoundedCornerShape(16.dp)),
    content = content,
)
