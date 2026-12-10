package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.ThemePreference

private val JarvisDarkColorScheme = darkColorScheme(
    primary = JarvisCyanPrimary,
    onPrimary = JarvisObsidian,
    primaryContainer = JarvisCyanContainerDark,
    onPrimaryContainer = JarvisCyanPrimary,
    secondary = JarvisAmberSecondary,
    onSecondary = JarvisObsidian,
    secondaryContainer = JarvisAmberContainerDark,
    onSecondaryContainer = JarvisAmberSecondary,
    tertiary = JarvisTealTertiary,
    onTertiary = JarvisObsidian,
    background = JarvisObsidian,
    onBackground = JarvisTextPrimaryDark,
    surface = JarvisSlateDark,
    onSurface = JarvisTextPrimaryDark,
    surfaceVariant = JarvisSurfaceVariantDark,
    onSurfaceVariant = JarvisTextSecondaryDark,
    outline = JarvisOutlineDark,
    error = JarvisErrorDark,
    onError = Color(0xFF33080C),
    errorContainer = JarvisErrorContainerDark,
    onErrorContainer = JarvisErrorDark,
)

private val JarvisLightColorScheme = lightColorScheme(
    primary = JarvisCyanLight,
    onPrimary = Color.White,
    primaryContainer = JarvisCyanContainerLight,
    onPrimaryContainer = JarvisCyanLight,
    secondary = JarvisAmberLight,
    onSecondary = Color.White,
    secondaryContainer = JarvisAmberContainerLight,
    onSecondaryContainer = JarvisAmberLight,
    tertiary = JarvisTealLight,
    onTertiary = Color.White,
    background = JarvisLightBackground,
    onBackground = JarvisTextPrimaryLight,
    surface = JarvisLightSurface,
    onSurface = JarvisTextPrimaryLight,
    surfaceVariant = JarvisLightSurfaceVariant,
    onSurfaceVariant = JarvisTextSecondaryLight,
    outline = JarvisOutlineLight,
    error = JarvisErrorLight,
    onError = Color.White,
    errorContainer = JarvisErrorContainerLight,
    onErrorContainer = JarvisErrorLight,
)

val JarvisShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun JarvisTheme(
    themePreference: ThemePreference = ThemePreference.DARK,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themePreference) {
        ThemePreference.DARK -> true
        ThemePreference.LIGHT -> false
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> JarvisDarkColorScheme
        else -> JarvisLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = JarvisTypography,
        shapes = JarvisShapes,
        content = content,
    )
}
