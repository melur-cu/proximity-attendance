package att.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import att.android.R

/**
 * "Register book" design system shared by the Student and Teacher apps: ink on ruled paper,
 * with the four attendance marks as the only strong colours.
 */
object Ink {
    val Navy = Color(0xFF1D3557)
    val Paper = Color(0xFFF7F8F5)
    val Rule = Color(0xFFD6DEE3)
    val Present = Color(0xFF2D7A4F)
    val Late = Color(0xFFB7791F)
    val Absent = Color(0xFFB23A2E)
    val Excused = Color(0xFF5A6E8C)

    val NightPaper = Color(0xFF121A24)
    val NightSurface = Color(0xFF1A2431)
    val NightInk = Color(0xFFA9C1E6)
    val NightRule = Color(0xFF2C3A4A)
}

/** Colours for the attendance marks, tuned per light or dark mode. */
@Immutable
data class MarkColors(val present: Color, val late: Color, val absent: Color, val excused: Color, val rule: Color)

val LocalMarks = staticCompositionLocalOf {
    MarkColors(Ink.Present, Ink.Late, Ink.Absent, Ink.Excused, Ink.Rule)
}

private val Light = lightColorScheme(
    primary = Ink.Navy,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6F3),
    onPrimaryContainer = Color(0xFF0E1E33),
    secondary = Color(0xFF4F6072),
    secondaryContainer = Color(0xFFE3E9EE),
    onSecondaryContainer = Color(0xFF1B2833),
    background = Ink.Paper,
    onBackground = Color(0xFF17202A),
    surface = Ink.Paper,
    onSurface = Color(0xFF17202A),
    surfaceVariant = Color(0xFFE8ECEA),
    onSurfaceVariant = Color(0xFF4A5560),
    surfaceContainer = Color(0xFFEEF1EF),
    surfaceContainerHigh = Color(0xFFE8ECEA),
    surfaceContainerLow = Color.White,
    outline = Color(0xFF8A96A0),
    outlineVariant = Ink.Rule,
    error = Ink.Absent,
    errorContainer = Color(0xFFF6DEDA),
    onErrorContainer = Color(0xFF5A1610),
)

private val Dark = darkColorScheme(
    primary = Ink.NightInk,
    onPrimary = Color(0xFF0E1E33),
    primaryContainer = Color(0xFF2A4467),
    onPrimaryContainer = Color(0xFFDCE6F3),
    secondary = Color(0xFFB4C2CF),
    secondaryContainer = Color(0xFF2A3644),
    onSecondaryContainer = Color(0xFFDCE4EC),
    background = Ink.NightPaper,
    onBackground = Color(0xFFE3E8EC),
    surface = Ink.NightPaper,
    onSurface = Color(0xFFE3E8EC),
    surfaceVariant = Color(0xFF26313E),
    onSurfaceVariant = Color(0xFFAEB9C4),
    surfaceContainer = Ink.NightSurface,
    surfaceContainerHigh = Color(0xFF223040),
    surfaceContainerLow = Ink.NightSurface,
    outline = Color(0xFF6E7C8A),
    outlineVariant = Ink.NightRule,
    error = Color(0xFFF0A49A),
    errorContainer = Color(0xFF5A1F18),
    onErrorContainer = Color(0xFFF6DEDA),
)

val Atkinson = FontFamily(
    Font(R.font.atkinson_regular, FontWeight.Normal),
    Font(R.font.atkinson_bold, FontWeight.Bold),
)

private fun style(size: Int, line: Int, bold: Boolean = false) = TextStyle(
    fontFamily = Atkinson,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
)

private val Type = Typography(
    displayLarge = style(48, 52, bold = true),
    displayMedium = style(40, 44, bold = true),
    displaySmall = style(34, 40, bold = true),
    headlineLarge = style(30, 36, bold = true),
    headlineMedium = style(26, 32, bold = true),
    headlineSmall = style(22, 28, bold = true),
    titleLarge = style(21, 28, bold = true),
    titleMedium = style(17, 24, bold = true),
    titleSmall = style(15, 20, bold = true),
    bodyLarge = style(17, 26),
    bodyMedium = style(15, 22),
    bodySmall = style(13, 18),
    labelLarge = style(15, 20, bold = true),
    labelMedium = style(13, 18, bold = true),
    labelSmall = style(12, 16, bold = true),
)

@Composable
fun AppTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val marks = if (dark) {
        MarkColors(Color(0xFF7FC79D), Color(0xFFE6B565), Color(0xFFF0A49A), Color(0xFFA9B8CF), Ink.NightRule)
    } else {
        MarkColors(Ink.Present, Ink.Late, Ink.Absent, Ink.Excused, Ink.Rule)
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalMarks provides marks) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Type, content = content)
    }
}
