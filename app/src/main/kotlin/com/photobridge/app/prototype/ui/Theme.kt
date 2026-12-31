package com.photobridge.app.prototype.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object PB {
    const val TABLET_UI_SCALE = 1f
    const val PHONE_UI_SCALE = 0.715f
    const val TABLET_MIN_WIDTH_DP = 600

    fun isTablet(smallestWidthDp: Int): Boolean = smallestWidthDp >= TABLET_MIN_WIDTH_DP

    fun uiScaleFor(smallestWidthDp: Int): Float =
        if (isTablet(smallestWidthDp)) TABLET_UI_SCALE else PHONE_UI_SCALE

    val Bg = Color(0xFF0B0E13)
    val Panel = Color(0xFF151A21)
    val Panel2 = Color(0xFF1B212A)
    val Panel3 = Color(0xFF202836)
    val Line = Color(0xFF252D38)
    val LineStrong = Color(0xFF334052)
    val Text = Color(0xFFE8EDF5)
    val Muted = Color(0xFF9AA7B8)
    val Dim = Color(0xFF6C7A8D)
    val Accent = Color(0xFF3EA6FF)
    val AccentPressed = Color(0xFF2B87D5)
    val OnAccent = Color(0xFF04121F)
    val Warning = Color(0xFFFFB020)
    val Danger = Color(0xFFFF5C5C)
    val Success = Color(0xFF3DDC97)
    val Canvas = Color(0xFF0F1319)
}

val pbColorScheme = darkColorScheme(
    primary = PB.Accent,
    onPrimary = PB.OnAccent,
    secondary = PB.Muted,
    background = PB.Bg,
    onBackground = PB.Text,
    surface = PB.Panel,
    onSurface = PB.Text,
    surfaceVariant = PB.Panel2,
    onSurfaceVariant = PB.Muted,
    outline = PB.Line,
    error = PB.Danger,
)

object T {
    val pageTitle = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, color = PB.Text)
    val sectionTitle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = PB.Text)
    val body = TextStyle(fontSize = 14.sp, color = PB.Text)
    val control = TextStyle(fontSize = 13.sp, color = PB.Text)
    val caption = TextStyle(fontSize = 12.sp, color = PB.Muted)
    val micro = TextStyle(fontSize = 10.5.sp, color = PB.Dim)
    val numeric = TextStyle(
        fontSize = 13.sp,
        color = PB.Text,
        fontFamily = FontFamily.Monospace,
    )
}
