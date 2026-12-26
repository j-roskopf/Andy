package app.andy.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import app.andy.ui.theme.andyTokens

enum class BadgeVariant {
    Neutral,
    Info,
    Success,
    Warning,
    Error,
    Blue,
    Green,
    Red,
    Yellow,
}

/** Badge — compact 4dp-radius label with a quiet tinted fill. */
@Composable
fun Badge(
    label: String,
    modifier: Modifier = Modifier,
    variant: BadgeVariant = BadgeVariant.Neutral,
    leading: (@Composable () -> Unit)? = null,
) {
    val (background, foreground) = badgeColors(variant)
    Row(
        modifier
            .height(20.dp)
            .background(background, RoundedCornerShape(AndyRadius.Tag))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        leading?.invoke()
        Text(
            label,
            color = foreground,
            fontFamily = DisplayFont,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun badgeColors(variant: BadgeVariant): Pair<Color, Color> {
    val tokens = andyTokens()
    val isLight = AndyColors.isLight
    return when (variant) {
        BadgeVariant.Neutral -> tokens.neutralFill to TextSecondary
        BadgeVariant.Info, BadgeVariant.Blue ->
            tokens.accent.copy(alpha = 0.14f) to if (isLight) Color(0xFF1B4ED8) else Color(0xFF8AB4FF)
        BadgeVariant.Success, BadgeVariant.Green ->
            tokens.success.copy(alpha = 0.13f) to if (isLight) Color(0xFF047857) else tokens.success
        BadgeVariant.Warning, BadgeVariant.Yellow ->
            tokens.warning.copy(alpha = 0.13f) to if (isLight) Color(0xFFB45309) else tokens.warning
        BadgeVariant.Error, BadgeVariant.Red ->
            tokens.error.copy(alpha = 0.13f) to if (isLight) Color(0xFFB91C1C) else tokens.error
    }
}
