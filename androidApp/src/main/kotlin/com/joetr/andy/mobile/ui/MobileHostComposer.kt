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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.andy.model.KnownHost
import app.andy.model.filterKnownHosts
import app.andy.ui.theme.AndyPalette
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.andyTokens
import com.joetr.andy.mobile.data.networkaccess.NetworkAccessClient

/** Active `#token` at the end of the mobile composer text, if any. */
data class ActiveHostToken(val start: Int, val end: Int, val query: String)

private val MOBILE_HOST_TOKEN = Regex("""(?:^|\s)#([A-Za-z0-9._@:-]*)$""")
private val MOBILE_HOST_SPAN = Regex("""(?:^|\s)(#([A-Za-z0-9._@:-]+))(?=$|\s|[.,;:!?)\]}'">])""")

@Composable
fun mobileHostTokenColor(): Color {
    val tokens = andyTokens()
    return if (tokens.isLight) Color(0xFF6D28D9) else AndyPalette.Lavender
}

fun annotateMobileHostTokens(
    text: String,
    hostTokens: Set<String>,
    hostColor: Color,
): AnnotatedString {
    if (text.isEmpty() || hostTokens.isEmpty() || '#' !in text) return AnnotatedString(text)
    val lowerHosts = hostTokens.mapTo(hashSetOf()) { it.lowercase() }
    return buildAnnotatedString {
        append(text)
        MOBILE_HOST_SPAN.findAll(text).forEach { match ->
            val name = match.groupValues[2].trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '"', '\'')
            if (name.isEmpty() || name.lowercase() !in lowerHosts) return@forEach
            val end = match.range.last + 1 - (match.groupValues[2].length - name.length)
            val start = end - (name.length + 1)
            if (start >= 0 && start < end) {
                addStyle(
                    SpanStyle(
                        color = hostColor,
                        background = hostColor.copy(alpha = 0.16f),
                    ),
                    start = start,
                    end = end,
                )
            }
        }
    }
}

fun mobileHostTokenTransformation(
    hostTokens: Set<String>,
    hostColor: Color,
): VisualTransformation {
    if (hostTokens.isEmpty()) return VisualTransformation.None
    return VisualTransformation { text ->
        TransformedText(
            text = annotateMobileHostTokens(text.text, hostTokens, hostColor),
            offsetMapping = OffsetMapping.Identity,
        )
    }
}

fun findActiveHostToken(text: String): ActiveHostToken? {
    val match = MOBILE_HOST_TOKEN.find(text) ?: return null
    val group = match.groups[1] ?: return null
    val tokenStart = match.range.first + if (match.value.startsWith('#')) 0 else 1
    return ActiveHostToken(
        start = tokenStart,
        end = text.length,
        query = group.value,
    )
}

fun insertHostMention(text: String, token: ActiveHostToken, hostToken: String): String {
    val insertion = "#$hostToken "
    return text.replaceRange(token.start, token.end, insertion)
}

@Composable
fun rememberKnownHosts(
    client: NetworkAccessClient,
    active: Boolean = false,
): List<KnownHost> {
    var hosts by remember(client) { mutableStateOf<List<KnownHost>>(emptyList()) }
    LaunchedEffect(client) {
        hosts = runCatching {
            client.listKnownHosts(refresh = false).map { it.toKnownHost() }
        }.getOrDefault(emptyList())
    }
    LaunchedEffect(client, active) {
        if (active) {
            runCatching {
                client.listKnownHosts(refresh = true).map { it.toKnownHost() }
            }.onSuccess { refreshed ->
                hosts = refreshed
            }
        }
    }
    return hosts
}

@Composable
fun HostMentionSuggestions(
    query: String,
    hosts: List<KnownHost>,
    onSelect: (KnownHost) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    val filtered = remember(query, hosts) { filterKnownHosts(hosts, query) }
    val tokenColor = if (tokens.isLight) Color(0xFF6D28D9) else AndyPalette.Lavender
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .clip(AndyShape.Menu)
            .border(1.dp, tokens.palette.borderMedium, AndyShape.Menu)
            .background(tokens.palette.surfacePopover)
            .verticalScroll(rememberScrollState())
            .padding(vertical = AndySpace.Space1),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space1),
    ) {
        if (filtered.isEmpty()) {
            Text(
                if (hosts.isEmpty()) {
                    "No remote hosts known to this machine"
                } else {
                    "No hosts matching #$query"
                },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.palette.textTertiary,
                modifier = Modifier.padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
            )
            return@Column
        }
        filtered.forEach { host ->
            val sourceLabel = host.sources.joinToString(" · ") { it.label }
            val subtitle = buildList {
                if (host.displayName.isNotBlank() && !host.displayName.equals(host.token, ignoreCase = true)) {
                    add(host.displayName)
                }
                add(host.sshTarget)
                host.address?.takeIf { it.isNotBlank() && !it.equals(host.sshTarget, ignoreCase = true) }?.let(::add)
                host.os?.takeIf { it.isNotBlank() }?.let(::add)
            }.joinToString(" · ")
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(host) }
                    .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "#${host.token}",
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = MonoFont,
                        color = tokenColor,
                    )
                    if (sourceLabel.isNotBlank()) {
                        Text(
                            sourceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.palette.textTertiary,
                        )
                    }
                }
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonoFont,
                        color = tokens.palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
