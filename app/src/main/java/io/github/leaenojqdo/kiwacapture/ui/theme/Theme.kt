package io.github.leaenojqdo.kiwacapture.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leaenojqdo.kiwacapture.R

val SpaceGroteskFamily = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold)
)

val PlusJakartaFamily = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium)
)

@Immutable
data class AeroGlassPalette(
    val isDark: Boolean,
    val backdropTop: Color,
    val backdropMid: Color,
    val backdropBottom: Color,
    val orbAqua: Color,
    val orbSky: Color,
    val orbMint: Color,
    val glassSurfaceTop: Color,
    val glassSurfaceBottom: Color,
    val glassBorderTop: Color,
    val glassBorderBottom: Color,
    val accentAqua: Color,
    val accentSky: Color,
    val accentMint: Color,
    val accentAmber: Color,
    val accentCoral: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val navContainer: Color
)

private val DarkAeroPalette = AeroGlassPalette(
    isDark = true,
    backdropTop = Color(0xFF07131E),
    backdropMid = Color(0xFF0C253A),
    backdropBottom = Color(0xFF082E3B),
    orbAqua = Color(0x3820D8E8),
    orbSky = Color(0x2E3F96FF),
    orbMint = Color(0x242EE0A1),
    glassSurfaceTop = Color(0x34C8EEFF),
    glassSurfaceBottom = Color(0x160D2A42),
    glassBorderTop = Color(0x66A8EEFF),
    glassBorderBottom = Color(0x1FFFFFFF),
    accentAqua = Color(0xFF2AD8E8),
    accentSky = Color(0xFF53A8FF),
    accentMint = Color(0xFF34E0A1),
    accentAmber = Color(0xFFF7B955),
    accentCoral = Color(0xFFFF637B),
    textPrimary = Color(0xFFF2FAFF),
    textSecondary = Color(0xFFA9C9DD),
    navContainer = Color(0xCC0A1D2D)
)

private val LightAeroPalette = AeroGlassPalette(
    isDark = false,
    backdropTop = Color(0xFFE7F5FC),
    backdropMid = Color(0xFFD2ECF9),
    backdropBottom = Color(0xFFDCF6F0),
    orbAqua = Color(0x4020C5D8),
    orbSky = Color(0x384DA8FF),
    orbMint = Color(0x302CD496),
    glassSurfaceTop = Color(0xCCFFFFFF),
    glassSurfaceBottom = Color(0x88E5F5FC),
    glassBorderTop = Color(0xEEFFFFFF),
    glassBorderBottom = Color(0x405AA8CE),
    accentAqua = Color(0xFF008FA3),
    accentSky = Color(0xFF0F6BD6),
    accentMint = Color(0xFF0A9868),
    accentAmber = Color(0xFFC47A0A),
    accentCoral = Color(0xFFD43855),
    textPrimary = Color(0xFF0B2235),
    textSecondary = Color(0xFF3C627C),
    navContainer = Color(0xDCEFF9FE)
)

val LocalAeroPalette = staticCompositionLocalOf { DarkAeroPalette }

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF2AD8E8),
    onPrimary = Color(0xFF04222D),
    secondary = Color(0xFF53A8FF),
    onSecondary = Color(0xFF061E3A),
    tertiary = Color(0xFF34E0A1),
    onTertiary = Color(0xFF04291C),
    background = Color(0xFF07131E),
    onBackground = Color(0xFFF2FAFF),
    surface = Color(0xFF0D2436),
    onSurface = Color(0xFFF2FAFF),
    surfaceVariant = Color(0xFF15344C),
    onSurfaceVariant = Color(0xFFA9C9DD),
    error = Color(0xFFFF637B),
    onError = Color(0xFF36000A),
    outline = Color(0x448AD8F5)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF008FA3),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF0F6BD6),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF0A9868),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFE7F5FC),
    onBackground = Color(0xFF0B2235),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0B2235),
    surfaceVariant = Color(0xFFDDF1FA),
    onSurfaceVariant = Color(0xFF3C627C),
    error = Color(0xFFD43855),
    onError = Color(0xFFFFFFFF),
    outline = Color(0x664694B8)
)

val KiwaTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = PlusJakartaFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = PlusJakartaFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    labelLarge = TextStyle(
        fontFamily = PlusJakartaFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

val KiwaShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun KiwaCaptureTheme(
    darkGlass: Boolean = true,
    content: @Composable () -> Unit
) {
    val palette = if (darkGlass) DarkAeroPalette else LightAeroPalette
    val colorScheme = if (darkGlass) DarkColorScheme else LightColorScheme

    CompositionLocalProvider(LocalAeroPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KiwaTypography,
            shapes = KiwaShapes,
            content = content
        )
    }
}
