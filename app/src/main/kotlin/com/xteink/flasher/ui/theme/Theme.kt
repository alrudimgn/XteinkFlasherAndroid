package com.xteink.flasher.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Blue80,
    secondary = BlueGrey80,
    tertiary = Teal80
)

private val LightColorScheme = lightColorScheme(
    primary = Blue40,
    secondary = BlueGrey40,
    tertiary = Teal40
)

data class LogColors(
    val info: Color,
    val ok: Color,
    val warn: Color,
    val error: Color,
    val background: Color
)

val LocalLogColors = staticCompositionLocalOf {
    LogColors(
        info = LogInfoDark,
        ok = LogOkDark,
        warn = LogWarnDark,
        error = LogErrorDark,
        background = LogBackgroundDark
    )
}

@Composable
fun XteinkFlasherTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    val logColors = if (darkTheme) {
        LogColors(
            info = LogInfoDark,
            ok = LogOkDark,
            warn = LogWarnDark,
            error = LogErrorDark,
            background = LogBackgroundDark
        )
    } else {
        LogColors(
            info = LogInfoLight,
            ok = LogOkLight,
            warn = LogWarnLight,
            error = LogErrorLight,
            background = LogBackgroundLight
        )
    }

    CompositionLocalProvider(LocalLogColors provides logColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
