package com.joetr.andy.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import app.andy.ui.components.AndyHorizontalDivider
import app.andy.ui.components.Button
import app.andy.ui.components.Card
import app.andy.ui.components.ChatMarkdown
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.components.OutlinedButton
import app.andy.ui.components.StatusDot
import app.andy.ui.components.StatusDotVariant
import com.joetr.andy.mobile.data.networkaccess.ProviderAuthRecoveryDto
import com.joetr.andy.mobile.data.networkaccess.ProviderLoginResponse
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.andyTokens
import com.joetr.andy.mobile.data.SavedHost
import com.joetr.andy.mobile.data.attention.AttentionPushService
import com.joetr.andy.mobile.data.networkaccess.ChatDto
import com.joetr.andy.mobile.data.networkaccess.ChatEventDto
import com.joetr.andy.mobile.data.networkaccess.NetworkAccessClient
import com.joetr.andy.mobile.data.networkaccess.NetworkAccessException
import com.joetr.andy.mobile.data.networkaccess.PlanEntryDto
import com.joetr.andy.mobile.data.networkaccess.UserInputRequestDto
import com.joetr.andy.mobile.data.networkaccess.awaitingPlanConfirmation
import com.joetr.andy.mobile.data.networkaccess.coalesceStreams
import com.joetr.andy.mobile.data.networkaccess.displayStatusLabel
import com.joetr.andy.mobile.data.networkaccess.TranscriptSettingsDto
import com.joetr.andy.mobile.data.networkaccess.latestPlanHasPendingEntries
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.joetr.andy.mobile.data.networkaccess.loadChatInitialDataConcurrently
import com.joetr.andy.mobile.data.networkaccess.showImplementPlan
import app.andy.ui.theme.Yellow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    chatId: String,
    host: SavedHost,
    client: NetworkAccessClient,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var chat by remember { mutableStateOf<ChatDto?>(null) }
    var events by remember { mutableStateOf<List<ChatEventDto>>(emptyList()) }
    var pendingInput by remember { mutableStateOf<UserInputRequestDto?>(null) }
    var draft by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var authLoginNotice by remember { mutableStateOf<String?>(null) }
    var optimistic by remember { mutableStateOf<String?>(null) }
    var transcriptPrefs by remember { mutableStateOf(TranscriptSettingsDto()) }
    var expandedOverrides by remember { mutableStateOf(setOf<String>()) }
    val agentId = chat?.agent.orEmpty()
    val slashCommands = rememberSlashCommands(
        client = client,
        agentId = agentId,
        projectId = chat?.projectId?.takeIf { it.isNotBlank() },
        taskId = chat?.id?.takeIf { it.isNotBlank() },
    )
    val slashToken = remember(draft) { findActiveSlashToken(draft) }
    val hasPendingPlanEntries = remember(events) { events.latestPlanHasPendingEntries() }
    val awaitingPlan = chat?.awaitingPlanConfirmation(hasPendingPlanEntries) == true
    val showImplement = chat?.showImplementPlan(hasPendingPlanEntries) == true
    val statusLabel = chat?.displayStatusLabel(hasPendingPlanEntries).orEmpty()

    suspend fun loadOnce() {
        val detail = client.chatDetail(chatId)
        chat = detail.chat
        events = detail.events.coalesceStreams()
        pendingInput = detail.chat.userInputRequest
        loading = false
    }

    LaunchedEffect(chatId) {
        expandedOverrides = emptySet()
        try {
            val initial = loadChatInitialDataConcurrently(
                loadDetail = { client.chatDetail(chatId) },
                loadSettings = { runCatching { client.getTranscriptSettings() }.getOrNull() },
            )
            chat = initial.detail.chat
            events = initial.detail.events.coalesceStreams()
            pendingInput = initial.detail.chat.userInputRequest
            loading = false
            initial.settings?.let { transcriptPrefs = it }
        } catch (e: Exception) {
            error = e.message
            loading = false
        }
        // The compressed REST snapshot paints the chat first. WebSocket then supplies live deltas
        // without making the server serialize and send the full transcript twice at once.
        try {
            client.observeChat(chatId).collect { batch ->
                batch.chat?.let {
                    chat = it
                    error = null
                }
                if (batch.events.isNotEmpty()) {
                    val base = if (batch.replaceFrom != null) {
                        events.take(batch.replaceFrom)
                    } else {
                        events
                    }
                    events = (base + batch.events).coalesceStreams()
                }
                when {
                    batch.clearUserInput -> pendingInput = null
                    batch.userInputRequest != null -> pendingInput = batch.userInputRequest
                }
                optimistic = null
            }
        } catch (_: Exception) {
            while (isActive) {
                delay(2_500)
                runCatching { loadOnce() }
            }
        }
    }

    val displayItems = remember(events, transcriptPrefs) {
        wireTranscriptDisplayItems(
            events = events,
            collapseActivityBetweenMessages = transcriptPrefs.collapseActivityBetweenMessages,
            keepThinkingOnTimeline = transcriptPrefs.showThinkingOnTimeline,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.palette.windowBg)
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AndySpace.Space2, vertical = AndySpace.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.height(48.dp)) {
                LucideIcon(
                    Lucide.ArrowLeft,
                    contentDescription = "Back",
                    modifier = Modifier.size(24.dp),
                    tint = tokens.palette.textPrimary,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    chat?.title?.ifBlank { null } ?: host.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.palette.textPrimary,
                    maxLines = 1,
                )
                Text(
                    listOfNotNull(
                        chat?.agent,
                        statusLabel.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.palette.textTertiary,
                )
            }
        }
        AndyHorizontalDivider(color = tokens.palette.border)

        when {
            loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = tokens.accent)
            }
            else -> {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    state = listState,
                    reverseLayout = true,
                    contentPadding = PaddingValues(AndySpace.Space4),
                    verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                ) {
                    // reverseLayout puts index 0 at the visual bottom — declare newest first.
                    optimistic?.let { text ->
                        item(key = "optimistic") {
                            TranscriptBubble(ChatEventDto(type = "user", text = text))
                        }
                    }
                    items(
                        displayItems.size,
                        key = { reversedIndex ->
                            when (val item = displayItems[displayItems.lastIndex - reversedIndex]) {
                                is WireDisplayItem.Event ->
                                    "e-${item.index}-${item.event.type}-${item.event.atMillis}"
                                is WireDisplayItem.ToolGroup ->
                                    "g-${item.startIndex}-${item.events.firstOrNull()?.atMillis ?: 0}"
                            }
                        },
                        contentType = { reversedIndex ->
                            when (displayItems[displayItems.lastIndex - reversedIndex]) {
                                is WireDisplayItem.Event -> "event"
                                is WireDisplayItem.ToolGroup -> "group"
                            }
                        },
                    ) { reversedIndex ->
                        when (val item = displayItems[displayItems.lastIndex - reversedIndex]) {
                            is WireDisplayItem.ToolGroup -> {
                                val key = "group-${item.startIndex}"
                                ActivityRow(
                                    headline = wireCompactActivityHeadline(item.events),
                                    body = item.events.joinToString("\n\n") { wireActivityBody(it) },
                                    expanded = wireActivityExpanded(
                                        key,
                                        expandedOverrides,
                                        transcriptPrefs.autoExpandToolSections,
                                    ),
                                    onToggle = {
                                        expandedOverrides = if (key in expandedOverrides) {
                                            expandedOverrides - key
                                        } else {
                                            expandedOverrides + key
                                        }
                                    },
                                )
                            }
                            is WireDisplayItem.Event -> {
                                val event = item.event
                                when (event.type) {
                                    "plan" -> PlanDocumentCard(
                                        entries = event.entries,
                                        markdown = event.markdown,
                                        awaitingApproval = awaitingPlan,
                                    )
                                    "thinking" -> {
                                        val key = "thinking-${item.index}"
                                        ActivityRow(
                                            headline = "Thought",
                                            body = event.text,
                                            expanded = wireActivityExpanded(
                                                key,
                                                expandedOverrides,
                                                transcriptPrefs.showThinkingOnTimeline,
                                            ),
                                            onToggle = {
                                                expandedOverrides = if (key in expandedOverrides) {
                                                    expandedOverrides - key
                                                } else {
                                                    expandedOverrides + key
                                                }
                                            },
                                        )
                                    }
                                    "tool", "tool-result" -> {
                                        val key = "tool-${item.index}"
                                        ActivityRow(
                                            headline = wireToolHeadline(event),
                                            body = wireActivityBody(event),
                                            expanded = wireActivityExpanded(
                                                key,
                                                expandedOverrides,
                                                transcriptPrefs.autoExpandToolSections,
                                            ),
                                            onToggle = {
                                                expandedOverrides = if (key in expandedOverrides) {
                                                    expandedOverrides - key
                                                } else {
                                                    expandedOverrides + key
                                                }
                                            },
                                        )
                                    }
                                    else -> TranscriptBubble(event)
                                }
                            }
                        }
                    }
                }
            }
        }

        val authRecovery = chat?.providerAuthRecovery?.takeIf { it.needed && it.command.isNotBlank() }
        val taskError = chat?.errorMessage?.takeIf { it.isNotBlank() }

        if (taskError != null || authRecovery != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AndySpace.Space4, vertical = AndySpace.Space2),
                verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                taskError?.let {
                    Text(
                        it,
                        color = tokens.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                authRecovery?.let { recovery ->
                    Text(
                        "Sign-in has to finish on your Mac",
                        color = tokens.palette.textPrimary,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        recovery.remoteInstructions.ifBlank {
                            recovery.instructions.ifBlank {
                                "This phone can’t complete provider OAuth. Sign in on the Andy host, then retry here."
                            }
                        },
                        color = tokens.palette.textSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    authLoginNotice?.let { notice ->
                        Text(
                            notice,
                            color = tokens.palette.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2)) {
                        OutlinedButton(
                            onClick = {
                                copyToClipboard(context, recovery.command)
                                authLoginNotice = "Copied for your Mac: ${recovery.command}"
                            },
                        ) {
                            Text("Copy for Mac")
                        }
                        OutlinedButton(
                            onClick = {
                                copyToClipboard(context, recovery.command)
                                scope.launch {
                                    try {
                                        val result = client.openProviderLogin(chatId)
                                        authLoginNotice = providerLoginNotice(result, recovery)
                                    } catch (e: Exception) {
                                        authLoginNotice = e.message
                                            ?: "Couldn’t reach the host — on your Mac run: ${recovery.command}"
                                    }
                                }
                            },
                        ) {
                            Text("Open on Mac")
                        }
                    }
                }
            }
        }

        error?.let {
            Text(
                it,
                modifier = Modifier.padding(horizontal = AndySpace.Space4),
                color = tokens.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        pendingInput?.let { request ->
            PermissionCard(
                request = request,
                onSubmit = { answers ->
                    scope.launch {
                        try {
                            client.respond(chatId, request.id, answers)
                            pendingInput = null
                            AttentionPushService.ensureRunning(context)
                        } catch (e: Exception) {
                            error = e.message
                        }
                    }
                },
            )
        }

        if (awaitingPlan && pendingInput == null) {
            PlanApprovalCard(
                showImplementAction = showImplement,
                onImplement = {
                    scope.launch {
                        try {
                            client.implementPlan(chatId)
                            chat = chat?.copy(planMode = false, status = "Working")
                            AttentionPushService.ensureRunning(context)
                        } catch (e: Exception) {
                            error = e.message
                        }
                    }
                },
                onRefine = { feedback ->
                    scope.launch {
                        sending = true
                        error = null
                        optimistic = feedback
                        try {
                            client.reply(chatId, feedback)
                            AttentionPushService.ensureRunning(context)
                        } catch (e: Exception) {
                            optimistic = null
                            error = e.message
                        } finally {
                            sending = false
                        }
                    }
                },
            )
        }

        if (slashToken != null && agentId.isNotBlank()) {
            SlashCommandSuggestions(
                query = slashToken.query,
                commands = slashCommands,
                onSelect = { command ->
                    draft = insertSlashCommand(draft, slashToken, command.name)
                },
                modifier = Modifier.padding(horizontal = AndySpace.Space3),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(tokens.palette.sidebarBg),
        ) {
            AndyHorizontalDivider(color = tokens.palette.border)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AndySpace.Space3),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                MobileField(
                    label = "Message",
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = if (awaitingPlan) {
                        "Refine the plan…"
                    } else {
                        "Follow up… Type / for commands"
                    },
                    singleLine = false,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        val message = draft.trim()
                        if (message.isEmpty() || sending) return@IconButton
                        scope.launch {
                            sending = true
                            error = null
                            optimistic = message
                            draft = ""
                            try {
                                client.reply(chatId, message)
                                AttentionPushService.ensureRunning(context)
                            } catch (e: NetworkAccessException) {
                                optimistic = null
                                error = e.message
                            } catch (e: Exception) {
                                optimistic = null
                                error = e.message
                            } finally {
                                sending = false
                            }
                        }
                    },
                    enabled = draft.isNotBlank() && !sending,
                    modifier = Modifier.height(48.dp),
                ) {
                    LucideIcon(
                        Lucide.Send,
                        contentDescription = "Send",
                        modifier = Modifier.size(24.dp),
                        tint = if (draft.isNotBlank() && !sending) tokens.accent else tokens.palette.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlanDocumentCard(
    entries: List<PlanEntryDto>,
    markdown: String,
    awaitingApproval: Boolean,
) {
    val tokens = andyTokens()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AndyShape.Sheet)
            .background(tokens.palette.surfaceRaised)
            .border(1.dp, Yellow.copy(alpha = 0.85f), AndyShape.Sheet)
            .padding(AndySpace.Space3),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            Text("≡", color = Yellow, fontFamily = MonoFont, style = MaterialTheme.typography.labelMedium)
            Text(
                "Plan",
                style = MaterialTheme.typography.titleMedium,
                fontFamily = DisplayFont,
                fontWeight = FontWeight.SemiBold,
                color = tokens.palette.textPrimary,
            )
            if (awaitingApproval) {
                Text(
                    "Awaiting approval",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.palette.textSecondary,
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AndyShape.Interactive)
                .background(tokens.palette.surfaceHover)
                .padding(AndySpace.Space3),
            verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            if (markdown.isNotBlank()) {
                ChatMarkdown(markdown, lineHeight = 20.sp)
            }
            entries.forEachIndexed { index, entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                ) {
                    Text(
                        "${index + 1}.",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonoFont,
                        color = tokens.palette.textTertiary,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        ChatMarkdown(entry.content, lineHeight = 19.sp)
                        if (entry.status.isNotBlank() && !entry.status.equals("pending", ignoreCase = true)) {
                            Text(
                                entry.status,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFont,
                                color = tokens.palette.textTertiary,
                            )
                        }
                    }
                }
            }
            if (markdown.isBlank() && entries.isEmpty()) {
                Text(
                    "Plan ready",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.palette.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun PlanApprovalCard(
    showImplementAction: Boolean,
    onImplement: () -> Unit,
    onRefine: (String) -> Unit,
) {
    val tokens = andyTokens()
    var feedback by remember { mutableStateOf("") }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(AndySpace.Space3),
        shape = AndyShape.Sheet,
        backgroundColor = tokens.palette.surfaceRaised,
        borderColor = Yellow.copy(alpha = 0.85f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AndySpace.Space3),
            verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                Text("≡", color = Yellow, fontFamily = MonoFont, style = MaterialTheme.typography.labelMedium)
                Text(
                    "Plan",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.palette.textPrimary,
                )
                Text(
                    "Awaiting approval",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.palette.textSecondary,
                )
            }
            Text(
                if (showImplementAction) {
                    "This turn finished in plan mode. Nothing was changed. Implement when you're ready, or leave feedback and refine below."
                } else {
                    "This turn finished in plan mode. Nothing was changed. Review the plan in Projects, or leave feedback and refine below."
                },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.palette.textSecondary,
            )
            MobileField(
                label = "Feedback",
                value = feedback,
                onValueChange = { feedback = it },
                placeholder = "Optional feedback if refining…",
                singleLine = true,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2, Alignment.End),
            ) {
                OutlinedButton(
                    onClick = {
                        val trimmed = feedback.trim()
                        if (trimmed.isNotEmpty()) {
                            onRefine(trimmed)
                            feedback = ""
                        }
                    },
                    enabled = feedback.isNotBlank(),
                    shape = AndyShape.Interactive,
                ) {
                    Text("Refine")
                }
                if (showImplementAction) {
                    Button(onClick = onImplement, shape = AndyShape.Interactive) {
                        Text("Implement plan")
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityRow(
    headline: String,
    body: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val tokens = andyTokens()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = AndySpace.Space1),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            LucideIcon(
                if (expanded) Lucide.ChevronUp else Lucide.ChevronDown,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = tokens.palette.textTertiary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                headline,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.palette.textTertiary,
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (expanded && body.isNotBlank()) {
            Text(
                body,
                modifier = Modifier.padding(
                    start = AndySpace.Space8,
                    end = AndySpace.Space1,
                    bottom = AndySpace.Space2,
                ),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFont),
                color = tokens.palette.textSecondary,
            )
        }
    }
}

@Composable
private fun TranscriptBubble(event: ChatEventDto) {
    val tokens = andyTokens()
    val isUser = event.type == "user"
    val isThinking = event.type == "thinking"
    val isError = event.type == "error"
    val bg = when {
        isUser -> tokens.accent.copy(alpha = 0.18f)
        isError -> tokens.error.copy(alpha = 0.16f)
        isThinking -> tokens.palette.surfaceHover
        else -> tokens.palette.surfaceRaised
    }
    val fg = when {
        isError -> tokens.error
        isThinking -> tokens.palette.textTertiary
        else -> tokens.palette.textPrimary
    }
    val bubbleShape = RoundedCornerShape(
        topStart = AndyRadius.Chat,
        topEnd = AndyRadius.Chat,
        bottomStart = if (isUser) AndyRadius.Chat else 4.dp,
        bottomEnd = if (isUser) 4.dp else AndyRadius.Chat,
    )
    val borderStroke = when {
        isUser -> BorderStroke(1.dp, tokens.accent.copy(alpha = 0.35f))
        isError -> BorderStroke(1.dp, tokens.error.copy(alpha = 0.4f))
        else -> BorderStroke(1.dp, tokens.palette.border)
    }
    val message = event.text.ifBlank {
        when (event.type) {
            "permission-resolved" -> "Permission ${if (event.allowed == true) "allowed" else "rejected"}"
            else -> event.type
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .clip(bubbleShape)
                .border(borderStroke, bubbleShape)
                .background(bg)
                .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
        ) {
            if (event.type == "assistant") {
                ChatMarkdown(message, lineHeight = 20.sp)
            } else {
                Text(
                    text = message,
                    style = if (isThinking) {
                        MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFont)
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    color = fg,
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(
    request: UserInputRequestDto,
    onSubmit: (Map<String, String>) -> Unit,
) {
    val tokens = andyTokens()
    val permissionPrompt = request.origin.equals("AcpPermission", ignoreCase = true)
    var answers by remember(request.id) { mutableStateOf(mapOf<String, String>()) }
    var otherSelected by remember(request.id) { mutableStateOf(mapOf<String, Boolean>()) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(AndySpace.Space3),
        shape = AndyShape.Sheet,
        backgroundColor = tokens.palette.surfaceRaised,
        borderColor = tokens.palette.borderMedium,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AndySpace.Space3),
            verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                StatusDot(variant = StatusDotVariant.Warning)
                Text(
                    if (permissionPrompt) "Permission required" else "Needs your input",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.palette.textPrimary,
                )
            }
            request.questions.forEach { question ->
                Text(
                    question.header.ifBlank { question.question },
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.palette.textSecondary,
                )
                if (question.header.isNotBlank() && question.question.isNotBlank()) {
                    Text(
                        question.question,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.palette.textPrimary,
                    )
                }
                if (question.options.isNotEmpty()) {
                    question.options.forEach { option ->
                        val selected = otherSelected[question.id] != true &&
                            answers[question.id] == option.label
                        OutlinedButton(
                            onClick = {
                                otherSelected = otherSelected + (question.id to false)
                                answers = answers + (question.id to option.label)
                                if (permissionPrompt && request.questions.size == 1) {
                                    onSubmit(mapOf(question.id to option.label))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = AndyShape.Interactive,
                        ) {
                            Text(
                                option.label + if (selected) " ✓" else "",
                                color = if (selected) tokens.accent else tokens.palette.textPrimary,
                            )
                        }
                    }
                    if (!permissionPrompt) {
                        val otherOn = otherSelected[question.id] == true
                        OutlinedButton(
                            onClick = {
                                otherSelected = otherSelected + (question.id to true)
                                answers = answers + (question.id to "")
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = AndyShape.Interactive,
                        ) {
                            Text(
                                "Other" + if (otherOn) " ✓" else "",
                                color = if (otherOn) tokens.accent else tokens.palette.textPrimary,
                            )
                        }
                        if (otherOn) {
                            MobileField(
                                label = "Your answer",
                                value = answers[question.id].orEmpty(),
                                onValueChange = { answers = answers + (question.id to it) },
                                placeholder = question.question,
                            )
                        }
                    }
                } else {
                    MobileField(
                        label = "Answer",
                        value = answers[question.id].orEmpty(),
                        onValueChange = { answers = answers + (question.id to it) },
                        placeholder = question.question,
                    )
                }
            }
            if (!permissionPrompt || request.questions.any { it.options.isEmpty() } || request.questions.size > 1) {
                Button(
                    onClick = { onSubmit(answers) },
                    enabled = request.questions.all { answers[it.id].orEmpty().isNotBlank() },
                    shape = AndyShape.Interactive,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Submit")
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("provider login", text))
}

private fun providerLoginNotice(
    result: ProviderLoginResponse,
    recovery: ProviderAuthRecoveryDto,
): String {
    val command = result.command.ifBlank { recovery.command }
    return when {
        result.opened ->
            result.message.ifBlank {
                "Opened Terminal on your Mac. Switch to that computer, finish sign-in, then retry here."
            }
        else ->
            listOfNotNull(
                result.message.takeIf { it.isNotBlank() },
                "On your Mac run: $command",
            ).joinToString(" — ")
    }
}
