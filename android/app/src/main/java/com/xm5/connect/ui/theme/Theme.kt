package com.xm5.connect.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import com.xm5.connect.model.HeadphoneColorway
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Xm5Colors {
    val Background = Color(0xFF0B0B0D)
    val BarSurface = Color(0xFF0D0D0F)
    val CardSurface = Color(0xFF141417)
    val CardSurfaceElevated = Color(0xFF1B1B1F)
    val CardBorder = Color(0xFF252528)
    var live by mutableStateOf(true)
        private set
    var finish by mutableStateOf(HeadphoneColorway.BLACK)
        private set
    val SonyBlue: Color get() = when (finish) {
        HeadphoneColorway.BLACK -> Color(0xFFE8E2D6)
        HeadphoneColorway.PLATINUM_SILVER -> Color(0xFFD9BF94)
        HeadphoneColorway.MIDNIGHT_BLUE -> Color(0xFF86A8E6)
        HeadphoneColorway.SMOKY_PINK -> Color(0xFFE7A69B)
    }
    val SonyBlueSoft get() = SonyBlue.copy(alpha = .16f)

    private fun prefs(context: Context) = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    fun restore(context: Context) {
        live = prefs(context).getBoolean("live", true)
        finish = HeadphoneColorway.entries.firstOrNull { it.name == prefs(context).getString("finish", null) }
            ?: HeadphoneColorway.BLACK
    }
    fun select(context: Context, value: HeadphoneColorway) {
        finish = value
        prefs(context).edit().putString("finish", value.name).apply()
    }
    fun enable3D(context: Context, enabled: Boolean) {
        live = enabled
        prefs(context).edit().putBoolean("live", enabled).apply()
    }
    val InactiveCircle = Color(0xFF35353A)
    val TextPrimary = Color(0xFFF2F2F4)
    val TextSecondary = Color(0xFF9C9CA3)
    val TextMuted = Color(0xFF717179)
    val WarningAmber = Color(0xFFF5A623)
    val WarningAmberSoft = Color(0x26F5A623)
    val DangerRed = Color(0xFFFF6B5E)
    val DangerRedSoft = Color(0x26FF6B5E)
    val HealthyGreen = Color(0xFF5FD38A)
    val HealthyGreenSoft = Color(0x265FD38A)
    val Divider = Color(0xFF2E2E33)
}

private val Xm5DarkColorScheme get() = darkColorScheme(
    primary = Xm5Colors.SonyBlue,
    onPrimary = Xm5Colors.Background,
    primaryContainer = Xm5Colors.SonyBlueSoft,
    onPrimaryContainer = Xm5Colors.TextPrimary,
    secondary = Xm5Colors.SonyBlue,
    onSecondary = Color(0xFF0A192F),
    secondaryContainer = Xm5Colors.InactiveCircle,
    onSecondaryContainer = Xm5Colors.TextPrimary,
    tertiary = Xm5Colors.WarningAmber,
    onTertiary = Color(0xFF1A1200),
    background = Xm5Colors.Background,
    onBackground = Xm5Colors.TextPrimary,
    surface = Xm5Colors.CardSurface,
    onSurface = Xm5Colors.TextPrimary,
    surfaceVariant = Xm5Colors.CardSurfaceElevated,
    onSurfaceVariant = Xm5Colors.TextSecondary,
    outline = Xm5Colors.CardBorder,
    outlineVariant = Xm5Colors.Divider,
    error = Xm5Colors.DangerRed,
    onError = Color.White,
    surfaceContainerLowest = Xm5Colors.Background,
    surfaceContainerLow = Xm5Colors.BarSurface,
    surfaceContainer = Xm5Colors.CardSurface,
    surfaceContainerHigh = Xm5Colors.CardSurfaceElevated,
    surfaceContainerHighest = Xm5Colors.InactiveCircle
)

private val Xm5Typography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = 26.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.2).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 17.sp,
        lineHeight = 23.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun Xm5ConnectTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Xm5DarkColorScheme,
        typography = Xm5Typography,
        content = content
    )
}
