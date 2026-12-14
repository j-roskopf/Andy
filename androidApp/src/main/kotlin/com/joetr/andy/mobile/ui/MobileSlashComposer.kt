package com.joetr.andy.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.andyTokens
import com.joetr.andy.mobile.data.networkaccess.NetworkAccessClient
import com.joetr.andy.mobile.data.networkaccess.SlashCommandDto

/** Active `/token` at the end of the composer text, if any. */
data class ActiveSlashToken(val start: Int, val end: Int, val query: String)

fun findActiveSlashToken(text: String): ActiveSlashToken? {
    val match = Regex("""(?:^|\s)/([^\s]*)$""").find(text) ?: return null
    val group = match.groups[1] ?: return null
    val tokenStart = match.range.first + if (match.value.startsWith('/')) 0 else 1
    return ActiveSlashToken(
        start = tokenStart,
        end = text.length,
        query = group.value,
    )
}

fun insertSlashCommand(text: String, token: ActiveSlashToken, name: String): String {
    val insertion = "/$name "
    return text.replaceRange(token.start, token.end, insertion)
}

/**
 * Filters and ranks slash commands and skills for the mobile autocomplete list.
 * Keeps all matches visible in the scrollable sheet (instead of truncating to a small fixed cap)
 * so typing `/` or a short prefix never hides skills further down the list.
 */
fun filterSlashCommands(commands: List<SlashCommandDto>, query: String): List<SlashCommandDto> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return commands
    return commands
        .mapIndexedNotNull { index, command ->
            val name = command.name.lowercase()
            val description = command.description.lowercase()
            val rank = when {
                name == q -> 0
                name.startsWith(q) -> 1
                name.contains(q) -> 2
                description.contains(q) -> 3
                else -> return@mapIndexedNotNull null
            }
            Triple(rank, index, command)
        }
        .sortedWith(compareBy<Triple<Int, Int, SlashCommandDto>> { it.first }.thenBy { it.second })
        .map { it.third }
}

@Composable
fun rememberSlashCommands(
    client: NetworkAccessClient,
    agentId: String,
    projectDirectory: String? = null,
    projectId: String? = null,
    runtime: String? = null,
    taskId: String? = null,
): List<SlashCommandDto> {
    var commands by remember(agentId) { mutableStateOf<List<SlashCommandDto>>(emptyList()) }
    LaunchedEffect(agentId, projectDirectory, projectId, runtime, taskId) {
        if (agentId.isBlank()) {
            commands = emptyList()
            return@LaunchedEffect
        }
        commands = runCatching {
            client.listSlashCommands(
                agent = agentId,
                directory = projectDirectory,
                projectId = projectId,
                runtime = runtime,
                taskId = taskId,
            )
        }.getOrDefault(emptyList())
    }
    return commands
}

@Composable
fun SlashCommandSuggestions(
    query: String,
    commands: List<SlashCommandDto>,
    onSelect: (SlashCommandDto) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    val filtered = remember(query, commands) {
        filterSlashCommands(commands, query)
    }
    if (filtered.isEmpty()) return
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .clip(AndyShape.Sheet)
            .border(1.dp, tokens.palette.borderMedium, AndyShape.Sheet)
            .background(tokens.palette.surfaceRaised)
            .verticalScroll(rememberScrollState())
            .padding(vertical = AndySpace.Space1),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space1),
    ) {
        filtered.forEach { command ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(command) }
                    .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "/${command.name}",
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = MonoFont,
                        color = if (command.isSkill) tokens.accent else tokens.success,
                    )
                    if (command.isSkill) {
                        Text(
                            "skill",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.palette.textTertiary,
                        )
                    }
                }
                if (command.description.isNotBlank()) {
                    Text(
                        command.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.palette.textTertiary,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}
