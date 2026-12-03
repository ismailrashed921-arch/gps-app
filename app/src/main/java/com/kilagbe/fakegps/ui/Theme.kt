package com.kilagbe.fakegps.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// V2 palette — "Deep Slate + Emerald, Warmed Up"
val Emerald = Color(0xFF10B981)
val DeepTeal = Color(0xFF0D9488)
val Amber = Color(0xFFF59E0B)
val Coral = Color(0xFFFB7185)
val Violet = Color(0xFF8B5CF6)
val BgDeep = Color(0xFF0A1120)
val GlassCard = Color(0xFF16233A)
val SurfaceRaised = Color(0xFF1C2C46)
val Ink = Color(0xFFF1F5F9)
val Muted = Color(0xFF94A3B8)
val Danger = Color(0xFFF43F5E)
val GlassBorder = Color(0x1AFFFFFF)
val EmeraldGlow = Color(0x5910B981)

// Backwards-compatible aliases used across the app
val Teal = DeepTeal
val TealDark = Emerald
val TealSoft = Color(0xFF0F2A26)
val BgColor = BgDeep
val SurfaceColor = GlassCard
val TextPrimary = Ink
val TextSecondary = Muted
val BorderColor = GlassBorder

// Gradient brushes — primary CTA, FAB, icon tiles, toggles
val PrimaryGradient: Brush
    get() = Brush.linearGradient(listOf(Emerald, DeepTeal))
val DangerGradient: Brush
    get() = Brush.linearGradient(listOf(Color(0xFFF43F5E), Color(0xFFE11D48)))

fun glassBorder(): BorderStroke = BorderStroke(1.dp, GlassBorder)

val GlassCardShape = RoundedCornerShape(20.dp)
val SheetShape = RoundedCornerShape(28.dp)

private val colorScheme = darkColorScheme(
    primary = Emerald,
    onPrimary = Color.White,
    secondary = DeepTeal,
    tertiary = Amber,
    background = BgDeep,
    surface = GlassCard,
    surfaceVariant = SurfaceRaised,
    onSurface = Ink,
    onBackground = Ink,
    error = Danger,
    outline = GlassBorder
)

private val typography = Typography(
    titleLarge = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        color = Ink,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink),
    bodyMedium = TextStyle(fontSize = 14.sp, color = Ink),
    bodySmall = TextStyle(fontSize = 12.sp, color = Muted),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = Muted,
        letterSpacing = 1.2.sp
    )
)

@Composable
fun darkTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Ink,
    unfocusedTextColor = Ink,
    disabledTextColor = Muted,
    focusedBorderColor = Emerald,
    unfocusedBorderColor = GlassBorder,
    cursorColor = Emerald,
    focusedLabelColor = Emerald,
    unfocusedLabelColor = Muted,
    focusedPlaceholderColor = Muted,
    unfocusedPlaceholderColor = Muted
)

@Composable
fun FakeGPSTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        content = content
    )
}
