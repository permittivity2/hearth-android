package hearth.android.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The suite's stock skin (hearthd `share/theme/default/theme.css`) as a Material 3 scheme: near-black grounds,
 * silver text, a steel accent, sharp corners (2-4 px). Dark by design; the light scheme follows the system when
 * the person's phone asks for it. A fork sets `hearth.accent` in gradle.properties for its own accent.
 */
object Skin {
    val BlackPrimary = Color(0xFF0A0A0A)
    val BlackSecondary = Color(0xFF1A1A1A)
    val BlackTertiary = Color(0xFF252525)
    val Surface = Color(0xFF121212)
    val SurfaceRaised = Color(0xFF1A1A1A)
    val SurfaceHover = Color(0xFF202020)
    val SilverBright = Color(0xFFE8E8E8)
    val SilverMedium = Color(0xFFC0C0C0)
    val SilverDim = Color(0xFF808080)
    val TextPrimary = Color(0xFFD0D0D0)
    val TextSecondary = Color(0xFFA0A0A0)
    val TextMuted = Color(0xFF707070)
    val AccentSteel = Color(0xFF4A5D6E)
    val Error = Color(0xFFD85C5C)
    val Success = Color(0xFF5C9E7C)
    val Warning = Color(0xFFD9A441)
    val Info = Color(0xFF6F94B8)
    val Border = Color(0x1AC0C0C0)
    val BorderStrong = Color(0x38C0C0C0)

    fun parseAccent(hex: String?): Color {
        val s = hex?.trim()?.removePrefix("#") ?: return AccentSteel
        return runCatching {
            when (s.length) {
                6 -> Color(0xFF000000 or s.toLong(16))
                8 -> Color(s.toLong(16))
                else -> AccentSteel
            }
        }.getOrDefault(AccentSteel)
    }
}

private fun darkScheme(accent: Color) = darkColorScheme(
    primary = Skin.SilverBright,
    onPrimary = Skin.BlackPrimary,
    primaryContainer = accent,
    onPrimaryContainer = Skin.SilverBright,
    secondary = accent,
    onSecondary = Skin.SilverBright,
    secondaryContainer = Skin.BlackTertiary,
    onSecondaryContainer = Skin.TextPrimary,
    tertiary = Skin.Info,
    onTertiary = Skin.BlackPrimary,
    background = Skin.BlackPrimary,
    onBackground = Skin.TextPrimary,
    surface = Skin.BlackPrimary,
    onSurface = Skin.TextPrimary,
    surfaceVariant = Skin.Surface,
    onSurfaceVariant = Skin.TextSecondary,
    surfaceContainer = Skin.Surface,
    surfaceContainerLow = Skin.Surface,
    surfaceContainerHigh = Skin.SurfaceRaised,
    surfaceContainerHighest = Skin.BlackTertiary,
    surfaceContainerLowest = Skin.BlackPrimary,
    inverseSurface = Skin.SilverBright,
    inverseOnSurface = Skin.BlackPrimary,
    outline = Skin.SilverDim,
    outlineVariant = Skin.BorderStrong,
    error = Skin.Error,
    onError = Color.White,
    errorContainer = Color(0xFF3A1F1F),
    onErrorContainer = Skin.Error,
)

private fun lightScheme(accent: Color) = lightColorScheme(
    primary = Color(0xFF1F1F1F),
    onPrimary = Color(0xFFF5F5F5),
    primaryContainer = accent,
    onPrimaryContainer = Color.White,
    secondary = accent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E2E2),
    onSecondaryContainer = Color(0xFF1F1F1F),
    background = Color(0xFFF7F7F7),
    onBackground = Color(0xFF1F1F1F),
    surface = Color(0xFFF7F7F7),
    onSurface = Color(0xFF1F1F1F),
    surfaceVariant = Color(0xFFEDEDED),
    onSurfaceVariant = Color(0xFF555555),
    surfaceContainer = Color(0xFFEFEFEF),
    surfaceContainerLow = Color(0xFFF2F2F2),
    surfaceContainerHigh = Color(0xFFE8E8E8),
    surfaceContainerHighest = Color(0xFFE0E0E0),
    outline = Color(0xFF8A8A8A),
    outlineVariant = Color(0xFFD0D0D0),
    error = Color(0xFFB03A3A),
    onError = Color.White,
)

val HearthShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(2.dp),
    medium = RoundedCornerShape(4.dp),
    large = RoundedCornerShape(4.dp),
    extraLarge = RoundedCornerShape(6.dp),
)

private val base = Typography()
val HearthTypography = Typography(
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Medium),
    bodyLarge = base.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
    labelSmall = base.labelSmall.copy(letterSpacing = 0.8.sp),
)

val MonoText = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)

@Composable
fun HearthTheme(accent: Color = Skin.AccentSteel, darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) darkScheme(accent) else lightScheme(accent),
        shapes = HearthShapes,
        typography = HearthTypography,
    ) {
        // the page ground under every screen: without it the window's own colour shows through the Compose tree
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground, content = content)
    }
}
