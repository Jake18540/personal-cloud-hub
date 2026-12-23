package online.liukoushuiblog.hub.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = PrimaryBlue,
    onPrimary = Color.White,
    secondary = SecondaryTeal,
    tertiary = TertiaryAmber,
    background = DarkBackground,
    onBackground = DarkTextPrimary,
    surface = DarkCard,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkRaised,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLowest = DarkDeepest,
    surfaceContainerLow = DarkCard,
    surfaceContainer = DarkCard,
    surfaceContainerHigh = DarkRaised,
    surfaceContainerHighest = DarkRaised,
    outline = DarkHairline,
    outlineVariant = DarkHairline
)

private val LightColorScheme = lightColorScheme(
    primary = PrimaryBlue,
    onPrimary = Color.White,
    secondary = SecondaryTeal,
    tertiary = TertiaryAmber,
    background = LightBackground,
    onBackground = LightTextPrimary,
    surface = LightCard,
    onSurface = LightTextPrimary,
    surfaceVariant = LightRaised,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = LightCard,
    surfaceContainerLow = LightBackground,
    surfaceContainer = LightCard,
    surfaceContainerHigh = LightRaised,
    surfaceContainerHighest = LightRaised,
    outline = LightHairline,
    outlineVariant = LightHairline
)

@Composable
fun LiukoushuiHubTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    brandAccentColor: Color? = null,
    content: @Composable () -> Unit
) {
    val baseScheme = when {
        dynamicColor && brandAccentColor == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) {
                dynamicDarkColorScheme(context).copy(
                    background = DarkBackground,
                    onBackground = DarkTextPrimary,
                    surface = DarkCard,
                    onSurface = DarkTextPrimary,
                    surfaceVariant = DarkRaised,
                    onSurfaceVariant = DarkTextSecondary,
                    surfaceContainerLowest = DarkDeepest,
                    surfaceContainerLow = DarkCard,
                    surfaceContainer = DarkCard,
                    surfaceContainerHigh = DarkRaised,
                    surfaceContainerHighest = DarkRaised,
                    outline = DarkHairline,
                    outlineVariant = DarkHairline
                )
            } else {
                dynamicLightColorScheme(context).copy(
                    background = LightBackground,
                    onBackground = LightTextPrimary,
                    surface = LightCard,
                    onSurface = LightTextPrimary,
                    surfaceVariant = LightRaised,
                    onSurfaceVariant = LightTextSecondary,
                    surfaceContainerLowest = LightCard,
                    surfaceContainerLow = LightBackground,
                    surfaceContainer = LightCard,
                    surfaceContainerHigh = LightRaised,
                    surfaceContainerHighest = LightRaised,
                    outline = LightHairline,
                    outlineVariant = LightHairline
                )
            }
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    val colorScheme = if (brandAccentColor != null) {
        baseScheme.copy(
            primary = brandAccentColor,
            primaryContainer = brandAccentColor.copy(alpha = 0.16f),
            onPrimaryContainer = brandAccentColor
        )
    } else {
        baseScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

fun parseBrandAccentColor(raw: String): Color? {
    val h = raw.trim().removePrefix("#")
    if (h.length != 6) return null
    val n = h.toLongOrNull(16) ?: return null
    return try { Color((0xFF000000L or n).toInt()) } catch (_: Exception) { null }
}
