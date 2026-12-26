package com.joetr.andy.mobile.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.andy.ui.components.AndyHorizontalDivider
import app.andy.ui.components.Card
import app.andy.ui.components.CardVariant
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.components.TextField
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.andyTokens
import kotlinx.coroutines.launch

/**
 * Compact 52dp mobile screen header matching the Andy workspace chrome: one title row,
 * muted metadata underneath, and a quiet hairline at the bottom edge.
 */
@Composable
fun MobileTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val tokens = andyTokens()
    Column(
        modifier
            .fillMaxWidth()
            .background(tokens.palette.windowBg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(
                    start = if (onBack != null) AndySpace.Space1 else AndySpace.Space4,
                    end = AndySpace.Space2,
                    top = AndySpace.Space1,
                    bottom = AndySpace.Space1,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(40.dp),
                ) {
                    LucideIcon(
                        Lucide.ArrowLeft,
                        contentDescription = "Back",
                        modifier = Modifier.size(20.dp),
                        tint = tokens.palette.textPrimary,
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (actions != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AndySpace.Space1),
                    content = actions,
                )
            } else {
                Box(Modifier.padding(end = AndySpace.Space2))
            }
        }
        AndyHorizontalDivider(color = tokens.palette.border)
    }
}

/** Root-tab header (Hosts, Projects, Settings) — no back affordance. */
@Composable
fun MobileHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    MobileTopBar(
        title = title,
        subtitle = subtitle,
        modifier = modifier,
        actions = actions,
    )
}

/** Hairline workspace card used across mobile surfaces. */
@Composable
fun MobileCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(AndySpace.Space4),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(AndySpace.Space3),
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = andyTokens()
    Card(
        modifier = modifier,
        variant = CardVariant.Default,
        shape = AndyShape.Sheet,
        backgroundColor = tokens.palette.surfacePopover,
        borderColor = tokens.palette.borderMedium,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/** Compact accent FAB with hairline-friendly elevation-free chrome. */
@Composable
fun MobileFab(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.size(48.dp),
        containerColor = tokens.accent,
        contentColor = tokens.onAccent,
        shape = AndyShape.Interactive,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
        ),
    ) {
        LucideIcon(
            Lucide.Plus,
            contentDescription = contentDescription,
            modifier = Modifier.size(20.dp),
            tint = tokens.onAccent,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MobileField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    password: Boolean = false,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space1),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = DisplayFont,
            color = tokens.palette.textTertiary,
        )
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (singleLine) 44.dp else 88.dp)
                .bringIntoViewRequester(bringIntoView)
                .onFocusEvent { state ->
                    if (state.isFocused) {
                        scope.launch { bringIntoView.bringIntoView() }
                    }
                },
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 6,
            placeholder = {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = DisplayFont,
                    color = tokens.palette.textDisabled,
                )
            },
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = DisplayFont,
                color = tokens.palette.textPrimary,
            ),
            visualTransformation = if (password) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            shape = AndyShape.Interactive,
        )
    }
}
