package io.github.alexeygrigorev.openscan.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.alexeygrigorev.openscan.R

/**
 * NyxScan cyberpunk interface: near-black ground, a faint cyan grid feel,
 * neon red for action, neon cyan for information, cut corners everywhere.
 * Always dark, whatever the system setting: the look is the brand.
 */
object NyxColors {
    val Ground = Color(0xFF05070A)
    val Panel = Color(0xFF0A141A)
    val PanelHigh = Color(0xFF10202A)
    val Line = Color(0xFF1F3A44)
    val Red = Color(0xFFFF4655)
    val RedSoft = Color(0xFFFF7A85)
    val RedDeep = Color(0xFF3A1218)
    val Cyan = Color(0xFF5EF6FF)
    val CyanSoft = Color(0xFF8FE9F0)
    val CyanDeep = Color(0xFF0E3A42)
    val Text = Color(0xFFE8F1F5)
    val TextDim = Color(0xFFA9B8C0)
}

val ChakraPetch = FontFamily(
    Font(R.font.chakra_petch_regular, FontWeight.Normal),
    Font(R.font.chakra_petch_medium, FontWeight.Medium),
    Font(R.font.chakra_petch_semibold, FontWeight.SemiBold),
    Font(R.font.chakra_petch_bold, FontWeight.Bold),
)

val JetBrainsMono = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
)

private val NyxScheme = darkColorScheme(
    primary = NyxColors.Red,
    onPrimary = NyxColors.Ground,
    primaryContainer = NyxColors.RedDeep,
    onPrimaryContainer = NyxColors.RedSoft,
    secondary = NyxColors.Cyan,
    onSecondary = NyxColors.Ground,
    secondaryContainer = NyxColors.CyanDeep,
    onSecondaryContainer = NyxColors.CyanSoft,
    tertiary = NyxColors.Cyan,
    onTertiary = NyxColors.Ground,
    background = NyxColors.Ground,
    onBackground = NyxColors.Text,
    surface = NyxColors.Ground,
    onSurface = NyxColors.Text,
    surfaceVariant = NyxColors.Panel,
    onSurfaceVariant = NyxColors.TextDim,
    surfaceContainerLowest = NyxColors.Ground,
    surfaceContainerLow = NyxColors.Panel,
    surfaceContainer = NyxColors.Panel,
    surfaceContainerHigh = NyxColors.PanelHigh,
    surfaceContainerHighest = NyxColors.PanelHigh,
    outline = NyxColors.Line,
    outlineVariant = NyxColors.Line,
    error = NyxColors.RedSoft,
    onError = NyxColors.Ground,
)

private fun TextStyle.nyx(spacing: Float = 0.5f) =
    copy(fontFamily = ChakraPetch, letterSpacing = spacing.sp)

private val NyxTypography = Typography().let { t ->
    Typography(
        displayLarge = t.displayLarge.nyx(1f),
        displayMedium = t.displayMedium.nyx(1f),
        displaySmall = t.displaySmall.nyx(1f),
        headlineLarge = t.headlineLarge.nyx(1.5f).copy(fontWeight = FontWeight.Bold),
        headlineMedium = t.headlineMedium.nyx(1.5f).copy(fontWeight = FontWeight.Bold),
        headlineSmall = t.headlineSmall.nyx(1.5f).copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.nyx(2f).copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.nyx(1.5f).copy(fontWeight = FontWeight.SemiBold),
        titleSmall = t.titleSmall.nyx(1f).copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = t.bodyLarge.nyx(0.2f),
        bodyMedium = t.bodyMedium.nyx(0.2f),
        bodySmall = t.bodySmall.copy(fontFamily = JetBrainsMono),
        labelLarge = t.labelLarge.nyx(1.5f).copy(fontWeight = FontWeight.SemiBold),
        labelMedium = t.labelMedium.copy(fontFamily = JetBrainsMono, letterSpacing = 0.5.sp),
        labelSmall = t.labelSmall.copy(fontFamily = JetBrainsMono, letterSpacing = 0.5.sp),
    )
}

/** Cut corners instead of rounded ones, like a HUD panel. */
private val NyxShapes = Shapes(
    extraSmall = CutCornerShape(topEnd = 4.dp),
    small = CutCornerShape(topEnd = 8.dp),
    medium = CutCornerShape(topEnd = 12.dp, bottomStart = 12.dp),
    large = CutCornerShape(topEnd = 16.dp, bottomStart = 16.dp),
    extraLarge = CutCornerShape(topEnd = 24.dp, bottomStart = 24.dp),
)

@Composable
fun OpenScanTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NyxScheme,
        typography = NyxTypography,
        shapes = NyxShapes,
        content = content,
    )
}
