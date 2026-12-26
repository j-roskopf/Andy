package app.andy.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyLayout
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import app.andy.ui.theme.andyPressScale
import app.andy.ui.theme.andyTokens

private val ButtonShapeMac = RoundedCornerShape(7.dp)
private val ButtonShapeWindows = RoundedCornerShape(4.dp)

private fun defaultButtonShape(): Shape = when (currentButtonPlatform()) {
    AndyButtonPlatform.Android -> AndyShape.Interactive
    AndyButtonPlatform.Windows -> ButtonShapeWindows
    else -> ButtonShapeMac
}

private fun nativeButtonHeight(): Dp = if (currentButtonPlatform() == AndyButtonPlatform.MacOs) {
    24.dp
} else {
    AndyLayout.ControlHeightSm
}

/** Default macOS system accent (dark/light appearance). */
private fun macButtonAccent(isLight: Boolean): Color = if (isLight) {
    Color(0xFF0088FF)
} else {
    Color(0xFF0091FF)
}

private enum class ButtonEmphasis {
    Filled,
    Quiet,
}

private data class NativeButtonVisual(
    val fillBrush: Brush? = null,
    val fillColor: Color = Color.Transparent,
    val borderColor: Color = Color.Transparent,
    val borderWidth: Dp = 0.dp,
    val shadowElevation: Dp = 0.dp,
)

/** Primary filled CTA — native beveled control on desktop, Material on Android. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = defaultButtonShape(),
    colors: ButtonColors = primaryButtonColors(),
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) {
    if (currentButtonPlatform() == AndyButtonPlatform.Android) {
        androidx.compose.material3.Button(
            onClick = onClick,
            modifier = modifier
                .height(AndyLayout.ControlHeightMd)
                .defaultMinSize(minHeight = AndyLayout.ControlHeightMd, minWidth = 1.dp)
                .andyPressScale(interactionSource, enabled),
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            content = content,
        )
    } else {
        NativeButtonSurface(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            emphasis = ButtonEmphasis.Filled,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            heightModifier = nativeHeightModifier(fixedHeight = true),
            content = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    content = content,
                )
            },
        )
    }
}

/** Secondary quiet filled action — compact native secondary control. */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fixedHeight: Boolean = true,
    shape: Shape = defaultButtonShape(),
    colors: ButtonColors = secondaryButtonColors(),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) {
    if (currentButtonPlatform() == AndyButtonPlatform.Android) {
        val heightModifier = if (fixedHeight) {
            Modifier
                .height(AndyLayout.ControlHeightMd)
                .defaultMinSize(minHeight = AndyLayout.ControlHeightMd, minWidth = 1.dp)
        } else {
            Modifier
                .defaultMinSize(minHeight = AndyLayout.ControlHeightMd)
                .heightIn(min = AndyLayout.ControlHeightMd)
        }
        androidx.compose.material3.Button(
            onClick = onClick,
            modifier = modifier
                .then(heightModifier)
                .andyPressScale(interactionSource, enabled),
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            content = content,
        )
    } else {
        NativeButtonSurface(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            emphasis = ButtonEmphasis.Filled,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            heightModifier = nativeHeightModifier(fixedHeight),
            border = border,
            content = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    content = content,
                )
            },
        )
    }
}

/** Quiet text action — borderless native text control. */
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = defaultButtonShape(),
    colors: ButtonColors = ButtonDefaults.textButtonColors(
        contentColor = TextPrimary,
        disabledContentColor = AndyColors.TextDisabled,
    ),
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) {
    if (currentButtonPlatform() == AndyButtonPlatform.Android) {
        androidx.compose.material3.TextButton(
            onClick = onClick,
            modifier = modifier
                .height(AndyLayout.ControlHeightMd)
                .defaultMinSize(minHeight = AndyLayout.ControlHeightMd, minWidth = 1.dp)
                .andyPressScale(interactionSource, enabled),
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            content = content,
        )
    } else {
        NativeButtonSurface(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            emphasis = ButtonEmphasis.Quiet,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            heightModifier = nativeHeightModifier(fixedHeight = true),
            content = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    content = content,
                )
            },
        )
    }
}

/** Transparent ghost — hover fill only, for toolbars and secondary chrome. */
@Composable
fun GhostButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = defaultButtonShape(),
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) {
    val colors = ButtonDefaults.textButtonColors(
        containerColor = Color.Transparent,
        contentColor = TextSecondary,
        disabledContainerColor = Color.Transparent,
        disabledContentColor = AndyColors.TextDisabled,
    )
    if (currentButtonPlatform() == AndyButtonPlatform.Android) {
        androidx.compose.material3.TextButton(
            onClick = onClick,
            modifier = modifier
                .defaultMinSize(
                    minWidth = AndyLayout.IconHitArea,
                    minHeight = AndyLayout.IconHitArea,
                )
                .andyPressScale(interactionSource, enabled),
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            content = content,
        )
    } else {
        NativeButtonSurface(
            onClick = onClick,
            modifier = modifier.defaultMinSize(
                minWidth = AndyLayout.IconHitArea,
                minHeight = AndyLayout.IconHitArea,
            ),
            enabled = enabled,
            shape = shape,
            colors = colors,
            emphasis = ButtonEmphasis.Quiet,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            heightModifier = Modifier,
            content = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    content = content,
                )
            },
        )
    }
}

/** Square icon-only control — ghost icon button (28dp). */
@Composable
fun IconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = defaultButtonShape(),
    contentDescription: String? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable () -> Unit,
) {
    val colors = ButtonDefaults.buttonColors(
        containerColor = Color.Transparent,
        contentColor = TextSecondary,
        disabledContainerColor = Color.Transparent,
        disabledContentColor = AndyColors.TextDisabled,
    )
    val sizedModifier = modifier
        .size(AndyLayout.ToolbarButtonSize)
        .then(
            if (contentDescription != null) {
                Modifier.semantics { this.contentDescription = contentDescription }
            } else {
                Modifier
            },
        )
    if (currentButtonPlatform() == AndyButtonPlatform.Android) {
        androidx.compose.material3.Button(
            onClick = onClick,
            modifier = sizedModifier.andyPressScale(interactionSource, enabled),
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = PaddingValues(0.dp),
            interactionSource = interactionSource,
        ) {
            Box(Modifier.size(AndyLayout.IconMd), contentAlignment = Alignment.Center) {
                content()
            }
        }
    } else {
        NativeButtonSurface(
            onClick = onClick,
            modifier = sizedModifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            emphasis = ButtonEmphasis.Quiet,
            contentPadding = PaddingValues(0.dp),
            interactionSource = interactionSource,
            heightModifier = Modifier,
            content = {
                Box(Modifier.size(AndyLayout.IconMd), contentAlignment = Alignment.Center) {
                    content()
                }
            },
        )
    }
}

@Composable
private fun NativeButtonSurface(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    shape: Shape,
    colors: ButtonColors,
    emphasis: ButtonEmphasis,
    contentPadding: PaddingValues,
    interactionSource: MutableInteractionSource,
    heightModifier: Modifier,
    border: BorderStroke? = null,
    content: @Composable () -> Unit,
) {
    val platform = currentButtonPlatform()
    val isLight = AndyColors.isLight
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val containerColor = if (enabled) colors.containerColor else colors.disabledContainerColor
    val contentColor = if (enabled) colors.contentColor else colors.disabledContentColor
    val visual = resolveNativeButtonVisual(
        platform = platform,
        isLight = isLight,
        enabled = enabled,
        hovered = enabled && hovered,
        pressed = enabled && pressed,
        emphasis = emphasis,
        container = containerColor,
        content = contentColor,
    )
    val interactiveModifier = modifier
        .then(heightModifier)
        .hoverable(interactionSource = interactionSource, enabled = enabled)
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
    val shadowed = if (visual.shadowElevation > 0.dp) {
        interactiveModifier.shadow(
            elevation = visual.shadowElevation,
            shape = shape,
            clip = false,
        )
    } else {
        interactiveModifier
    }
    val filled = if (visual.fillBrush != null) {
        shadowed.background(visual.fillBrush, shape)
    } else {
        shadowed.background(visual.fillColor, shape)
    }
    val bordered = if (border != null) {
        filled.border(border.width, border.brush, shape)
    } else if (visual.borderWidth > 0.dp) {
        filled.border(visual.borderWidth, visual.borderColor, shape)
    } else {
        filled
    }
    // Native controls center their label inside the control height; vertical content padding
    // from Material-era call sites would otherwise clip labels in compact desktop controls.
    val layoutDirection = LocalLayoutDirection.current
    val nativePadding = PaddingValues(
        start = contentPadding.calculateStartPadding(layoutDirection),
        top = 0.dp,
        end = contentPadding.calculateEndPadding(layoutDirection),
        bottom = 0.dp,
    )
    Box(
        modifier = bordered.padding(nativePadding),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides contentColor,
            LocalTextStyle provides MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Normal),
        ) {
            content()
        }
    }
}

private fun resolveNativeButtonVisual(
    platform: AndyButtonPlatform,
    isLight: Boolean,
    enabled: Boolean,
    hovered: Boolean,
    pressed: Boolean,
    emphasis: ButtonEmphasis,
    container: Color,
    content: Color,
): NativeButtonVisual {
    if (platform == AndyButtonPlatform.MacOs) {
        return resolveMacButtonVisual(
            isLight = isLight,
            enabled = enabled,
            hovered = hovered,
            pressed = pressed,
            emphasis = emphasis,
            container = container,
        )
    }
    val neutralOverlay = if (isLight) Color.Black else Color.White
    if (emphasis == ButtonEmphasis.Quiet) {
        val fill = when {
            !enabled -> container
            container.alpha > 0.001f -> when {
                pressed -> lerp(container, neutralOverlay, 0.08f)
                hovered -> lerp(container, neutralOverlay, 0.04f)
                else -> container
            }
            pressed -> neutralOverlay.copy(alpha = 0.14f)
            hovered -> neutralOverlay.copy(alpha = 0.08f)
            else -> Color.Transparent
        }
        return NativeButtonVisual(fillColor = fill)
    }

    if (container.alpha <= 0.001f) {
        val fill = when {
            !enabled -> Color.Transparent
            pressed -> content.copy(alpha = 0.16f)
            hovered -> content.copy(alpha = 0.09f)
            else -> Color.Transparent
        }
        return NativeButtonVisual(
            fillColor = fill,
            borderColor = content.copy(alpha = if (enabled) 0.30f else 0.14f),
            borderWidth = 1.dp,
        )
    }

    val opaque = container.alpha >= 0.99f
    val liftNearBlack = enabled && opaque && !isLight && container.luminance() < 0.03f
    val rawBase = if (liftNearBlack) lerp(container, Color.White, 0.08f) else container
    val base = when {
        !enabled -> container
        pressed -> if (!opaque) {
            container.copy(alpha = (container.alpha + 0.10f).coerceAtMost(1f))
        } else {
            lerp(rawBase, Color.Black, if (isLight) 0.10f else 0.15f)
        }
        hovered -> if (!opaque) {
            container.copy(alpha = (container.alpha + 0.05f).coerceAtMost(1f))
        } else {
            lerp(rawBase, neutralOverlay, if (isLight) 0.035f else 0.07f)
        }
        else -> rawBase
    }
    val darkNeutral = !isLight && opaque && base.luminance() < 0.06f
    val borderColor = when {
        !enabled -> if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.07f)
        !opaque -> if (isLight) Color.Black.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.16f)
        darkNeutral -> lerp(base, Color.White, 0.15f)
        else -> lerp(base, Color.Black, if (isLight) 0.16f else 0.22f)
    }

    val beveled = platform == AndyButtonPlatform.MacOs && opaque && enabled
    if (!beveled) {
        return NativeButtonVisual(
            fillColor = base,
            borderColor = borderColor,
            borderWidth = 1.dp,
            shadowElevation = if (platform == AndyButtonPlatform.Windows && opaque && enabled) 0.5.dp else 0.dp,
        )
    }

    val veryLight = base.luminance() > 0.78f
    val top = when {
        isLight && veryLight -> base
        isLight -> lerp(base, Color.White, 0.16f)
        else -> lerp(base, Color.White, 0.10f)
    }
    val bottom = if (isLight) {
        lerp(base, Color.Black, if (veryLight) 0.045f else 0.06f)
    } else {
        lerp(base, Color.Black, 0.12f)
    }
    return NativeButtonVisual(
        fillBrush = Brush.verticalGradient(listOf(top, bottom)),
        borderColor = borderColor,
        borderWidth = 1.dp,
        shadowElevation = 1.dp,
    )
}

/** Flat macOS push-button appearance: solid system accent or translucent neutral fill. */
private fun resolveMacButtonVisual(
    isLight: Boolean,
    enabled: Boolean,
    hovered: Boolean,
    pressed: Boolean,
    emphasis: ButtonEmphasis,
    container: Color,
): NativeButtonVisual {
    val neutralOverlay = if (isLight) Color.Black else Color.White
    if (emphasis == ButtonEmphasis.Quiet) {
        val fill = when {
            !enabled -> container
            container.alpha > 0.001f -> when {
                pressed -> container.copy(alpha = (container.alpha + 0.06f).coerceAtMost(1f))
                hovered -> container.copy(alpha = (container.alpha + 0.03f).coerceAtMost(1f))
                else -> container
            }
            pressed -> neutralOverlay.copy(alpha = 0.12f)
            hovered -> neutralOverlay.copy(alpha = 0.07f)
            else -> Color.Transparent
        }
        return NativeButtonVisual(fillColor = fill)
    }
    if (container.alpha <= 0.001f) {
        val fill = when {
            !enabled -> Color.Transparent
            pressed -> neutralOverlay.copy(alpha = 0.12f)
            hovered -> neutralOverlay.copy(alpha = 0.07f)
            else -> Color.Transparent
        }
        return NativeButtonVisual(fillColor = fill)
    }
    val opaque = container.alpha >= 0.99f
    val fill = when {
        !enabled -> container
        pressed -> if (opaque) {
            lerp(container, neutralOverlay, if (isLight) 0.08f else 0.12f)
        } else {
            container.copy(alpha = (container.alpha + 0.05f).coerceAtMost(1f))
        }
        hovered -> if (opaque) {
            lerp(container, neutralOverlay, if (isLight) 0.04f else 0.06f)
        } else {
            container.copy(alpha = (container.alpha + 0.03f).coerceAtMost(1f))
        }
        else -> container
    }
    return NativeButtonVisual(fillColor = fill)
}

private fun nativeHeightModifier(fixedHeight: Boolean): Modifier = if (fixedHeight) {
    val height = nativeButtonHeight()
    Modifier
        .height(height)
        .defaultMinSize(minHeight = height, minWidth = 1.dp)
} else {
    val height = nativeButtonHeight()
    Modifier
        .defaultMinSize(minHeight = height)
        .heightIn(min = height)
}

@Composable
fun primaryButtonColors(): ButtonColors {
    if (currentButtonPlatform() == AndyButtonPlatform.MacOs) {
        val accent = macButtonAccent(AndyColors.isLight)
        return ButtonDefaults.buttonColors(
            containerColor = accent,
            contentColor = Color.White,
            disabledContainerColor = accent.copy(alpha = 0.43f),
            disabledContentColor = Color.White.copy(alpha = 0.50f),
        )
    }
    val tokens = andyTokens()
    return ButtonDefaults.buttonColors(
        containerColor = tokens.accent,
        contentColor = tokens.onAccent,
        disabledContainerColor = AndyColors.SurfaceHover,
        disabledContentColor = AndyColors.TextDisabled,
    )
}

@Composable
fun secondaryButtonColors(): ButtonColors {
    if (currentButtonPlatform() == AndyButtonPlatform.MacOs) {
        val isLight = AndyColors.isLight
        val tint = if (isLight) Color.Black else Color.White
        return ButtonDefaults.buttonColors(
            containerColor = tint.copy(alpha = 0.075f),
            contentColor = if (isLight) Color(0xFF242424) else Color.White,
            disabledContainerColor = tint.copy(alpha = 0.04f),
            disabledContentColor = tint.copy(alpha = 0.26f),
        )
    }
    return ButtonDefaults.buttonColors(
        containerColor = AndyColors.SurfaceRaised,
        contentColor = TextPrimary,
        disabledContainerColor = AndyColors.SurfaceHover,
        disabledContentColor = AndyColors.TextDisabled,
    )
}

@Composable
fun destructiveButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.error,
    contentColor = MaterialTheme.colorScheme.onError,
    disabledContainerColor = AndyColors.SurfaceHover,
    disabledContentColor = AndyColors.TextDisabled,
)

@Composable
fun dangerOutlinedButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = Color.Transparent,
    contentColor = MaterialTheme.colorScheme.error,
    disabledContainerColor = Color.Transparent,
    disabledContentColor = AndyColors.TextDisabled,
)

@Composable
fun accentTextButtonColors(): ButtonColors {
    val isMac = currentButtonPlatform() == AndyButtonPlatform.MacOs
    val accent = if (isMac) macButtonAccent(AndyColors.isLight) else MaterialTheme.colorScheme.primary
    return ButtonDefaults.textButtonColors(
        contentColor = accent,
        disabledContentColor = if (isMac) accent.copy(alpha = 0.43f) else AndyColors.TextDisabled,
    )
}

@Composable
fun mutedTextButtonColors(): ButtonColors = ButtonDefaults.textButtonColors(
    contentColor = TextPrimary,
    disabledContentColor = AndyColors.TextDisabled,
)

/** High-contrast CTA on dark overlays (import sheets, etc.). */
@Composable
fun contrastPrimaryButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = TextPrimary,
    contentColor = AndyColors.WindowBg,
    disabledContainerColor = AndyColors.SurfaceHover,
    disabledContentColor = AndyColors.TextDisabled,
)

/** Outlined control on dark hardware overlay panels. */
@Composable
fun overlayOutlinedButtonColors(): ButtonColors = ButtonDefaults.outlinedButtonColors(
    containerColor = AndyColors.Neutral900.copy(alpha = 0.42f),
    contentColor = TextPrimary,
    disabledContentColor = AndyColors.TextDisabled,
)

/** Segmented/on-off primary control (e.g. live logcat toggle). */
@Composable
fun togglePrimaryButtonColors(active: Boolean): ButtonColors {
    if (currentButtonPlatform() == AndyButtonPlatform.MacOs) {
        val isLight = AndyColors.isLight
        val tint = if (isLight) Color.Black else Color.White
        val accent = macButtonAccent(isLight)
        return ButtonDefaults.buttonColors(
            containerColor = if (active) accent else tint.copy(alpha = 0.075f),
            contentColor = if (active) Color.White else if (isLight) Color(0xFF242424) else Color.White,
            disabledContainerColor = if (active) accent.copy(alpha = 0.43f) else tint.copy(alpha = 0.04f),
            disabledContentColor = if (active) Color.White.copy(alpha = 0.50f) else tint.copy(alpha = 0.26f),
        )
    }
    return ButtonDefaults.buttonColors(
        containerColor = if (active) MaterialTheme.colorScheme.primary else AndyColors.SurfaceRaised,
        contentColor = if (active) andyTokens().onAccent else TextPrimary,
        disabledContainerColor = AndyColors.SurfaceHover,
        disabledContentColor = AndyColors.TextDisabled,
    )
}
