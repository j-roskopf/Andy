package app.andy.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.andy.loadImageBitmap
import app.andy.model.AgentAttachment
import app.andy.model.metadataLabel
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyLayout
import app.andy.ui.theme.AndyOverlay
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.PaneDividerTint
import app.andy.ui.theme.Red
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import app.andy.ui.theme.Yellow
import app.andy.ui.theme.andyTokens

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Removable chip shown in the Astryx ChatComposerDrawer (files, skills, context). */
data class ChatComposerDrawerItem(
    val id: String,
    val label: String,
    val onRemove: () -> Unit,
    /** When set, the drawer renders a thumbnail preview instead of a text-only chip. */
    val imagePath: String? = null,
    /** Secondary line — e.g. `8.3 MB · 90768 lines` for text attachments. */
    val subtitle: String? = null,
    val pending: Boolean = false,
    val error: String? = null,
    val onClick: (() -> Unit)? = null,
)

/**
 * Full-featured Astryx ChatComposer shell — drawer sheet, top action row, input, bottom selectors.
 *
 * Layout mirrors [astryx ChatComposer](https://astryx.atmeta.com/components/ChatComposer):
 * attachment drawer above, @ / attach + context progress on top, model + settings below the input.
 *
 * [contextBar] and attachment chips sit chrome-less above the input frame (no second panel fill)
 * so the text field stays the only raised surface when switching between new and existing chats.
 */
@Composable
fun ChatComposerLayout(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    drawerItems: List<ChatComposerDrawerItem> = emptyList(),
    /** Always-on strip above the input frame — e.g. new-chat git / temporary controls. */
    contextBar: (@Composable () -> Unit)? = null,
    contextFraction: Float? = null,
    /** Hover label for the context-window gauge; omitted when blank or null. */
    contextTooltip: String? = null,
    onMentionClick: (() -> Unit)? = null,
    onAttachClick: (() -> Unit)? = null,
    attachEnabled: Boolean = true,
    mentionEnabled: Boolean = true,
    topBarTrailing: (@Composable RowScope.() -> Unit)? = null,
    bottomBarLeading: @Composable RowScope.() -> Unit,
    bottomBarTrailing: @Composable RowScope.() -> Unit,
    wrapBottomControls: Boolean = false,
    input: @Composable () -> Unit,
    belowInput: (@Composable ColumnScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val hasAttachmentDrawer = drawerItems.isNotEmpty()
    val hasContextBar = contextBar != null
    val hasUpperArea = hasAttachmentDrawer || hasContextBar
    Column(modifier) {
        if (hasUpperArea) {
            ChatComposerHeaderArea(
                modifier = Modifier
                    .fillMaxWidth(0.96f)
                    .align(Alignment.CenterHorizontally),
            ) {
                if (contextBar != null) {
                    contextBar()
                }
                if (hasAttachmentDrawer) {
                    ChatComposerAttachmentItems(
                        items = drawerItems,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        ChatComposerFrame(
            modifier = Modifier.fillMaxWidth(),
            highlighted = highlighted,
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = 10.dp,
                bottom = 10.dp,
            ),
        ) {
            input()
            belowInput?.invoke(this)
            ChatComposerBottomBar(
                leading = {
                    // Keep the attach control in the bottom toolbar, left of the
                    // provider/model chips, so the prompt area stays calm.
                    if (onAttachClick != null) {
                        ComposerAttachButton(
                            onClick = onAttachClick,
                            enabled = attachEnabled,
                        )
                    }
                    if (onMentionClick != null) {
                        ComposerMentionButton(
                            onClick = onMentionClick,
                            enabled = mentionEnabled,
                        )
                    }
                    bottomBarLeading()
                },
                trailing = {
                    if (contextFraction != null) {
                        val progressModifier = Modifier
                            .widthIn(min = 44.dp, max = 72.dp)
                            .padding(vertical = 6.dp)
                        val tooltip = contextTooltip?.takeIf { it.isNotBlank() }
                        if (tooltip != null) {
                            Tooltip(text = tooltip) {
                                ChatComposerContextProgress(
                                    fraction = contextFraction,
                                    modifier = progressModifier,
                                )
                            }
                        } else {
                            ChatComposerContextProgress(
                                fraction = contextFraction,
                                modifier = progressModifier,
                            )
                        }
                    }
                    topBarTrailing?.invoke(this)
                    bottomBarTrailing()
                },
                wrapControls = wrapBottomControls,
            )
            footer?.invoke(this)
        }
    }
}

/** Fixed header area above the input frame for context (git/temporary) and attachments (images/skills). */
@Composable
private fun ChatComposerHeaderArea(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.padding(bottom = 6.dp, start = 4.dp, end = 4.dp),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        content = content,
    )
}

/** Collapsible flow row for referenced files, skills, and images in the composer header area. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatComposerAttachmentItems(
    items: List<ChatComposerDrawerItem>,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            when {
                item.imagePath != null -> {
                    ChatComposerDrawerImageChip(
                        label = item.label,
                        imagePath = item.imagePath,
                        onRemove = item.onRemove,
                    )
                }
                item.subtitle != null || item.pending || item.error != null || item.onClick != null -> {
                    ChatComposerDrawerTextAttachmentChip(item = item)
                }
                else -> {
                    ChatComposerDrawerChip(
                        label = item.label,
                        onRemove = item.onRemove,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatComposerDrawerImageChip(
    label: String,
    imagePath: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, imagePath) {
        value = withContext(Dispatchers.Default) {
            runCatching { loadImageBitmap(imagePath) }.getOrNull()
        }
    }
    var previewOpen by remember(imagePath) { mutableStateOf(false) }
    val image = bitmap
    val chipShape = RoundedCornerShape(AndyRadius.Interactive)
    Row(
        modifier
            .clip(chipShape)
            .background(AndyColors.Neutral800, chipShape)
            .border(1.dp, PaneDividerTint, chipShape)
            .padding(horizontal = AndySpace.Space1, vertical = AndySpace.Space1),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(AndyColors.Neutral900.copy(alpha = 0.65f))
                .then(
                    if (image != null) {
                        Modifier
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { previewOpen = true }
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = label,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(1.dp),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    label.take(1).uppercase(),
                    color = TextSecondary,
                    fontFamily = DisplayFont,
                    fontSize = 11.sp,
                )
            }
        }
        Text(
            label,
            color = TextPrimary.copy(alpha = 0.88f),
            fontFamily = DisplayFont,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = 160.dp)
                .then(
                    if (image != null) {
                        Modifier
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { previewOpen = true }
                    } else {
                        Modifier
                    },
                ),
        )
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(AndyLayout.ControlHeightSm),
            contentDescription = "Remove $label",
        ) {
            LucideIcon(Lucide.X, TextSecondary.copy(alpha = 0.75f), Modifier.size(10.dp))
        }
    }
    if (previewOpen && image != null) {
        ChatComposerImagePreviewDialog(
            bitmap = image,
            fileName = label,
            onDismiss = { previewOpen = false },
        )
    }
}

@Composable
private fun ChatComposerImagePreviewDialog(
    bitmap: ImageBitmap,
    fileName: String,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .widthIn(max = 1100.dp)
                .heightIn(max = 860.dp)
                .background(
                    AndyColors.Neutral900.copy(alpha = AndyOverlay.Strong),
                    RoundedCornerShape(AndyRadius.Control),
                )
                .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Control))
                .clickable(onClick = onDismiss)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                fileName.ifBlank { "image" },
                color = TextSecondary,
                fontFamily = MonoFont,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Image(
                bitmap = bitmap,
                contentDescription = fileName,
                modifier = Modifier
                    .widthIn(max = 1060.dp)
                    .heightIn(max = 780.dp),
                contentScale = ContentScale.Fit,
            )
            Text(
                "click to close",
                color = TextSecondary.copy(alpha = 0.8f),
                fontFamily = MonoFont,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun ChatComposerDrawerTextAttachmentChip(
    item: ChatComposerDrawerItem,
    modifier: Modifier = Modifier,
) {
    var previewOpen by remember(item.id) { mutableStateOf(false) }
    val chipShape = RoundedCornerShape(AndyRadius.Interactive)
    val subtitle = when {
        item.pending -> "Staging…"
        item.error != null -> item.error
        else -> item.subtitle
    }
    val subtitleColor = when {
        item.error != null -> Red.copy(alpha = 0.9f)
        item.pending -> TextSecondary.copy(alpha = 0.75f)
        else -> TextSecondary.copy(alpha = 0.78f)
    }
    Row(
        modifier
            .clip(chipShape)
            .background(AndyColors.Neutral800, chipShape)
            .border(1.dp, PaneDividerTint, chipShape)
            .then(
                if (item.onClick != null && !item.pending) {
                    Modifier
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { item.onClick?.invoke() ?: run { previewOpen = true } }
                } else {
                    Modifier
                },
            )
            .padding(start = AndySpace.Space2, end = AndySpace.Space1, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(
            Modifier.widthIn(max = 220.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                item.label,
                color = TextPrimary.copy(alpha = if (item.pending) 0.65f else 0.88f),
                fontFamily = DisplayFont,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    color = subtitleColor,
                    fontFamily = MonoFont,
                    fontSize = 10.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = item.onRemove,
            modifier = Modifier.size(AndyLayout.ControlHeightSm),
            contentDescription = "Remove ${item.label}",
        ) {
            LucideIcon(Lucide.X, TextSecondary.copy(alpha = 0.75f), Modifier.size(10.dp))
        }
    }
    if (previewOpen) {
        ChatTextAttachmentPreviewDialog(
            label = item.label,
            subtitle = item.subtitle,
            onDismiss = { previewOpen = false },
        )
    }
}

@Composable
fun ChatTextAttachmentPreviewDialog(
    label: String,
    subtitle: String?,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .widthIn(max = 520.dp)
                .background(
                    AndyColors.Neutral900.copy(alpha = AndyOverlay.Strong),
                    RoundedCornerShape(AndyRadius.Control),
                )
                .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Control))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                label.ifBlank { "attachment" },
                color = TextPrimary,
                fontFamily = DisplayFont,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 12.sp,
                )
            }
            Text(
                "Sent as a managed text file — the agent reads it incrementally from disk.",
                color = TextSecondary.copy(alpha = 0.85f),
                fontFamily = DisplayFont,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            Text(
                "click to close",
                color = TextSecondary.copy(alpha = 0.8f),
                fontFamily = MonoFont,
                fontSize = 11.sp,
                modifier = Modifier
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onDismiss),
            )
        }
    }
}

@Composable
private fun ChatComposerDrawerChip(
    label: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chipShape = RoundedCornerShape(AndyRadius.Interactive)
    Row(
        modifier
            .clip(chipShape)
            .background(AndyColors.Neutral800, chipShape)
            .border(1.dp, PaneDividerTint, chipShape)
            .padding(start = AndySpace.Space2, end = AndySpace.Space1)
            .height(AndyLayout.ControlHeightSm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            label,
            color = TextPrimary.copy(alpha = 0.88f),
            fontFamily = DisplayFont,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 220.dp),
        )
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(AndyLayout.ControlHeightSm),
            contentDescription = "Remove $label",
        ) {
            LucideIcon(Lucide.X, TextSecondary.copy(alpha = 0.75f), Modifier.size(10.dp))
        }
    }
}

@Composable
private fun ComposerAttachButton(
    onClick: () -> Unit,
    enabled: Boolean,
) {
    Box(
        Modifier
            .size(AndyLayout.ToolbarButtonSize)
            .clip(AndyShape.Interactive)
            .semantics { contentDescription = "Attach file" }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LucideIcon(
            Lucide.Paperclip,
            if (enabled) TextSecondary else AndyColors.TextDisabled,
            Modifier.size(16.dp),
        )
    }
}

@Composable
private fun ComposerMentionButton(
    onClick: () -> Unit,
    enabled: Boolean,
) {
    val contentColor = if (enabled) TextSecondary else AndyColors.TextDisabled
    Box(
        Modifier
            .size(AndyLayout.ToolbarButtonSize)
            .clip(AndyShape.Interactive)
            .semantics { contentDescription = "Mention" }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "@",
            color = contentColor,
            fontFamily = DisplayFont,
            fontWeight = FontWeight.Medium,
            fontSize = 16.sp,
            lineHeight = 20.sp,
        )
    }
}

/** Compact horizontal context-window gauge for the composer top bar. */
@Composable
fun ChatComposerContextProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    val clamped = fraction.coerceIn(0f, 1f)
    val fillColor = when {
        clamped >= 0.9f -> Red
        clamped >= 0.75f -> Yellow
        else -> tokens.accent
    }
    val trackColor = if (AndyColors.isLight) {
        Color(0xFFE4E4E7)
    } else {
        Color(0xFF262626)
    }
    val shape = RoundedCornerShape(AndyRadius.Pill)
    Box(
        modifier
            .height(4.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(trackColor),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(clamped)
                .clip(shape)
                .background(fillColor),
        )
    }
}

@Composable
private fun ChatComposerBottomBar(
    leading: @Composable RowScope.() -> Unit,
    trailing: @Composable RowScope.() -> Unit,
    wrapControls: Boolean,
) {
    if (wrapControls) {
        Column(verticalArrangement = Arrangement.spacedBy(AndySpace.Space2)) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                leading()
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                trailing()
            }
        }
    } else {
        ComposerToolbarRow(leading = leading, trailing = trailing)
    }
}

/** Model selector chip — label + chevron (Astryx full-featured composer). */
@Composable
fun ComposerModelChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    ComposerChip(
        text = text,
        selected = true,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        showBackground = false,
    )
}

/** Permissions / access selector chip. */
@Composable
fun ComposerPermissionsChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    ComposerChip(
        text = text,
        selected = true,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        showBackground = false,
    )
}

/** Reasoning effort selector chip. */
@Composable
fun ComposerEffortChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    ComposerChip(
        text = text,
        selected = true,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        showBackground = false,
    )
}

/** Provider selector chip — optional leading icon + label + chevron. */
@Composable
fun ComposerProviderChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
) {
    ComposerChip(
        text = text,
        selected = true,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        showBackground = false,
        leadingContent = leadingContent,
    )
}

@Composable
fun ComposerSparkleGlyph(color: Color, modifier: Modifier = Modifier) {
    LucideIcon(Lucide.Sparkles, color, modifier)
}

fun chatComposerDrawerItemsFromPaths(
    skillLabels: List<Pair<String, () -> Unit>>,
    imagePaths: List<String>,
    onRemoveImage: (String) -> Unit,
    attachments: List<AgentAttachment> = emptyList(),
    onRemoveAttachment: (AgentAttachment) -> Unit = {},
    onPreviewAttachment: (AgentAttachment) -> Unit = {},
    pendingAttachmentLabels: List<Pair<String, () -> Unit>> = emptyList(),
    attachmentErrors: List<Pair<String, String>> = emptyList(),
): List<ChatComposerDrawerItem> = chatComposerDrawerItems(
    skillLabels = skillLabels,
    imagePaths = imagePaths,
    onRemoveImage = onRemoveImage,
    attachments = attachments,
    onRemoveAttachment = onRemoveAttachment,
    onPreviewAttachment = onPreviewAttachment,
    pendingAttachmentLabels = pendingAttachmentLabels,
    attachmentErrors = attachmentErrors,
)

fun chatComposerDrawerItems(
    skillLabels: List<Pair<String, () -> Unit>>,
    imagePaths: List<String>,
    onRemoveImage: (String) -> Unit,
    attachments: List<AgentAttachment> = emptyList(),
    onRemoveAttachment: (AgentAttachment) -> Unit = {},
    onPreviewAttachment: (AgentAttachment) -> Unit = {},
    pendingAttachmentLabels: List<Pair<String, () -> Unit>> = emptyList(),
    attachmentErrors: List<Pair<String, String>> = emptyList(),
): List<ChatComposerDrawerItem> = buildList {
    skillLabels.forEach { (label, onRemove) ->
        add(ChatComposerDrawerItem(id = "skill:$label", label = label, onRemove = onRemove))
    }
    attachments.forEach { attachment ->
        add(
            ChatComposerDrawerItem(
                id = "attachment:${attachment.id}",
                label = attachment.displayName,
                subtitle = attachment.metadataLabel(),
                onRemove = { onRemoveAttachment(attachment) },
                onClick = { onPreviewAttachment(attachment) },
            ),
        )
    }
    pendingAttachmentLabels.forEachIndexed { index, (label, onRemove) ->
        add(
            ChatComposerDrawerItem(
                id = "attachment-pending:$index:$label",
                label = label,
                pending = true,
                onRemove = onRemove,
            ),
        )
    }
    attachmentErrors.forEachIndexed { index, (label, error) ->
        add(
            ChatComposerDrawerItem(
                id = "attachment-error:$index:$label",
                label = label,
                error = error,
                onRemove = {},
            ),
        )
    }
    imagePaths.forEach { path ->
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        add(
            ChatComposerDrawerItem(
                id = "image:$path",
                label = name,
                imagePath = path,
                onRemove = { onRemoveImage(path) },
            ),
        )
    }
}


/**
 * Chat input shell — Astryx ChatComposer: `--radius-chat`, popover surface, low elevation.
 */
@Composable
fun ChatComposerFrame(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = AndyShape.Chat
    val tokens = andyTokens()
    val outline = if (highlighted) tokens.accent else PaneDividerTint
    Box(
        modifier
            .clip(shape)
            .background(AndyColors.SurfaceRaised, shape)
            .border(if (highlighted) 2.dp else 1.dp, outline, shape),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            content = content,
        )
    }
}

/** Quiet ghost chip for the composer toolbar (model, effort, access). */
@Composable
fun ComposerChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    showChevron: Boolean = true,
    showBackground: Boolean = false,
) {
    val tokens = andyTokens()
    val contentColor = when {
        !enabled -> AndyColors.TextDisabled
        selected -> TextSecondary
        else -> AndyColors.TextTertiary
    }
    val container = when {
        !showBackground -> Color.Transparent
        selected -> tokens.palette.surfaceHover
        else -> Color.Transparent
    }
    val chipRadius = AndyRadius.Interactive
    Row(
        modifier
            .height(AndyLayout.ControlHeightSm)
            .clip(RoundedCornerShape(chipRadius))
            .background(container, RoundedCornerShape(chipRadius))
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        leadingContent?.invoke()
        Text(
            text,
            color = contentColor,
            fontFamily = DisplayFont,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showChevron) {
            LucideIcon(Lucide.ChevronDown, contentColor.copy(alpha = 0.7f), Modifier.size(12.dp))
        }
    }
}

@Composable
fun ComposerToolbarRow(
    modifier: Modifier = Modifier,
    leading: @Composable RowScope.() -> Unit,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = leading,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = trailing,
        )
    }
}

@Composable
fun ComposerPlaceholderHint(
    text: String,
    highlighted: Boolean = false,
    focusHint: String? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text,
            color = if (highlighted) tokens.accent else AndyColors.TextTertiary,
            fontFamily = DisplayFont,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            modifier = Modifier.weight(1f).padding(end = AndySpace.Space3),
        )
        if (focusHint != null) {
            Text(
                focusHint,
                color = AndyColors.TextDisabled,
                fontFamily = DisplayFont,
                fontSize = 12.sp,
                lineHeight = 20.sp,
            )
        }
    }
}

@Composable
fun ComposerStatusDot(
    color: Color,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    val variant = when (color) {
        tokens.success, AndyColors.Green -> StatusDotVariant.Success
        tokens.warning, AndyColors.Warning -> StatusDotVariant.Warning
        tokens.error, AndyColors.Error -> StatusDotVariant.Error
        else -> StatusDotVariant.Info
    }
    StatusDot(modifier = modifier, variant = variant)
}
