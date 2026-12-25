package dev.heikki.translator

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TranslatorTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> darkColorScheme()
        else -> expressiveLightColorScheme()
    }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

/**
 * Who speaks: blue = the user, orange = the coworker. iOS's system blue and orange instead of the theme's colors, which
 * change with the wallpaper, so the app reads the same on every phone.
 */
@Composable
fun sideColor(side: Side): Color {
    val dark = isSystemInDarkTheme()
    return when (side) {
        Side.Me -> if (dark) Color(0xFF0091FF) else Color(0xFF0088FF)
        Side.Coworker -> if (dark) Color(0xFFFF9230) else Color(0xFFFF8D28)
    }
}

/** The same color, faint, for that side's bubbles. */
@Composable
fun sideBubbleColor(side: Side): Color =
    sideColor(side).copy(alpha = if (side == Side.Me) 0.16f else 0.18f).compositeOver(MaterialTheme.colorScheme.background)
