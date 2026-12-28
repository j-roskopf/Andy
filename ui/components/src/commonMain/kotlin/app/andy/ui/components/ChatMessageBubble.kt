package app.andy.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.rememberCopyText
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.Green
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import app.andy.ui.theme.andyTokens
import kotlinx.coroutines.delay

enum class ChatBubbleSender {
    User,
    Assistant,
    System,
}

enum class ChatBubbleGroup {
    Single,
    First,
    Middle,
    Last,
}

/**
 * Conversation turn.
 *
 * User turns sit right-aligned in a `rounded-2xl` message-surface bubble capped at 80%;
 * assistant turns are open prose on the canvas with no container. Optional metadata sits
 * just under the bubble in quiet 11sp type.
 */
@Composable
fun ChatMessageBubble(
    modifier: Modifier = Modifier,
    sender: ChatBubbleSender = ChatBubbleSender.Assistant,
    group: ChatBubbleGroup = ChatBubbleGroup.Single,
    variant: ChatBubbleVariant = ChatBubbleVariant.Filled,
    alignEnd: Boolean = sender == ChatBubbleSender.User,
    testTag: String? = null,
    name: String? = null,
    metadata: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = andyTokens()
    val ghost = variant == ChatBubbleVariant.Ghost || sender == ChatBubbleSender.Assistant
    val background = when {
        ghost -> Color.Transparent
        sender == ChatBubbleSender.User -> tokens.palette.neutral750
        sender == ChatBubbleSender.System -> tokens.neutralFill
        else -> tokens.palette.surfaceRaised
    }
    val shape = chatBubbleShape(group, alignEnd)
    val widthModifier = when {
        ghost -> Modifier.fillMaxWidth()
        sender == ChatBubbleSender.User -> Modifier.widthIn(max = 560.dp)
        else -> Modifier.fillMaxWidth(0.85f)
    }
    val groupPullUp = when (group) {
        ChatBubbleGroup.Middle, ChatBubbleGroup.Last -> -ChatBubbleGroupPullUp
        else -> 0.dp
    }
    val horizontalPad = if (ghost) 0.dp else 16.dp
    val verticalPadding = when {
        ghost -> androidx.compose.foundation.layout.PaddingValues(0.dp)
        else -> androidx.compose.foundation.layout.PaddingValues(
            horizontal = horizontalPad,
            vertical = 12.dp,
        )
    }
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        Column(
            widthModifier.offset(y = groupPullUp),
            horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        ) {
            if (name != null) {
                Text(
                    name,
                    color = TextSecondary,
                    fontFamily = DisplayFont,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Column(
                Modifier
                    .then(testTag?.let { Modifier.testTag(it) } ?: Modifier)
                    // Ghost bubbles have no container chrome; clipping them to the rounded
                    // bubble shape would crop the first/last glyph at the rounded corners.
                    .then(
                        if (ghost) {
                            Modifier
                        } else {
                            Modifier.clip(shape).background(background, shape)
                        },
                    )
                    .padding(verticalPadding),
                verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                content = content,
            )
            if (metadata != null) {
                Box(
                    Modifier.padding(
                        start = if (alignEnd) 0.dp else 2.dp,
                        end = if (alignEnd) 4.dp else 0.dp,
                        top = 6.dp,
                        bottom = 2.dp,
                    ),
                ) {
                    metadata()
                }
            }
        }
    }
}

enum class ChatBubbleVariant {
    Filled,
    Ghost,
}

/** How far middle/last grouped user turns draw into the previous item. */
val ChatBubbleGroupPullUp = 2.dp

@Composable
fun ChatBubbleText(
    text: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    ChatBubbleText(
        text = AnnotatedString(text),
        modifier = modifier,
        emphasized = emphasized,
    )
}

@Composable
fun ChatBubbleText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    Text(
        text,
        modifier = modifier,
        color = TextPrimary,
        fontFamily = DisplayFont,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        fontWeight = if (emphasized) FontWeight.Medium else FontWeight.Normal,
    )
}

/** Quiet metadata row — `timestamp · footer · status`. */
@Composable
fun ChatMessageMetadata(
    modifier: Modifier = Modifier,
    timestamp: String? = null,
    status: String? = null,
    reverse: Boolean = false,
    footer: @Composable (() -> Unit)? = null,
) {
    val hasContent = timestamp != null || footer != null || status != null
    if (!hasContent) return
    Row(
        modifier,
        horizontalArrangement = if (reverse) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (timestamp != null) {
                MetaLabel(timestamp)
                if (footer != null || status != null) MetaDot()
            }
            footer?.invoke()
            if (footer != null && status != null) MetaDot()
            if (status != null) MetaLabel(status)
        }
    }
}

private const val CopiedFeedbackMillis = 1_400L

/** Icon-only copy control for [ChatMessageMetadata] footer. */
@Composable
fun ChatMessageCopyAction(
    text: String,
    modifier: Modifier = Modifier,
) {
    if (text.isBlank()) return
    val copyText = rememberCopyText()
    var justCopied by remember { mutableStateOf(false) }
    LaunchedEffect(justCopied) {
        if (!justCopied) return@LaunchedEffect
        delay(CopiedFeedbackMillis)
        justCopied = false
    }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Tooltip(text = "Copied", forceVisible = justCopied, delayMillis = 0) {
            Box(
                modifier
                    .size(16.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics {
                        role = Role.Button
                        contentDescription = if (justCopied) "Copied" else "Copy message"
                    }
                    .clickable(onClickLabel = "Copy message", enabled = !justCopied) {
                        copyText(text)
                        justCopied = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (justCopied) {
                    LucideIcon(Lucide.Check, Green, Modifier.size(12.dp))
                } else {
                    LucideIcon(Lucide.Copy, AndyColors.TextTertiary, Modifier.size(12.dp))
                }
            }
        }
    }
}

@Composable
private fun MetaLabel(text: String) {
    Text(
        text,
        color = TextSecondary,
        fontFamily = DisplayFont,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    )
}

@Composable
private fun MetaDot() {
    Text("·", color = AndyColors.TextTertiary, fontSize = 11.sp)
}

private fun chatBubbleShape(@Suppress("UNUSED_PARAMETER") group: ChatBubbleGroup, @Suppress("UNUSED_PARAMETER") alignEnd: Boolean): RoundedCornerShape =
    RoundedCornerShape(AndyRadius.Chat)
