package app.andy.ui.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.model.KnownHost
import app.andy.service.AgentRunService
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyPalette
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.TextSecondary

/** Active `#token` at the end of the composer text, if any. */
data class ComposerHostMention(val start: Int, val end: Int, val query: String)

private val COMPOSER_HOST_MENTION_TOKEN = Regex("""(?:^|\s)#([A-Za-z0-9._@:-]*)$""")

/** Distinct tint for `#host` mentions alongside `/command` (Green), `/skill` (Cyan), and `@file` (Yellow). */
val ComposerHostTokenColor: Color
    get() = if (AndyColors.isLight) Color(0xFF6D28D9) else AndyPalette.Lavender

/**
 * Detects a trailing, in-progress `#token` at the end of the composer text —
 * mirrors [findComposerFileMention] for remote host references.
 */
fun findComposerHostMention(text: String): ComposerHostMention? {
    val match = COMPOSER_HOST_MENTION_TOKEN.find(text) ?: return null
    val tokenStart = match.range.first + if (match.value.startsWith('#')) 0 else 1
    return ComposerHostMention(start = tokenStart, end = text.length, query = match.groupValues[1])
}

/**
 * Observes [AgentRunService.knownHosts] and refreshes discovery when a `#` host mention becomes active
 * (or on initial mount when the cache is empty).
 */
@Composable
fun composerKnownHosts(
    agentRuns: AgentRunService,
    active: Boolean,
): List<KnownHost> {
    val hosts by agentRuns.knownHosts.collectAsState()
    LaunchedEffect(agentRuns) {
        if (agentRuns.knownHosts.value.isEmpty()) {
            agentRuns.refreshKnownHosts()
        }
    }
    LaunchedEffect(agentRuns, active) {
        if (active) {
            agentRuns.refreshKnownHosts()
        }
    }
    return hosts
}

fun insertHostMention(prompt: String, mention: ComposerHostMention, host: KnownHost): TextFieldValue {
    val insertion = "#${host.token} "
    return TextFieldValue(
        text = prompt.replaceRange(mention.start, mention.end, insertion),
        selection = TextRange(mention.start + insertion.length),
    )
}

fun KnownHost.menuSubtitle(): String = buildList {
    if (displayName.isNotBlank() && !displayName.equals(token, ignoreCase = true)) {
        add(displayName)
    }
    add(sshTarget)
    address?.takeIf { it.isNotBlank() && !it.equals(sshTarget, ignoreCase = true) }?.let(::add)
    os?.takeIf { it.isNotBlank() }?.let(::add)
}.joinToString(" · ")

@Composable
fun ComposerHostMentionMenuContent(host: KnownHost) {
    val sourceLabel = host.sources.joinToString(" · ") { it.label }
    val subtitle = host.menuSubtitle()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "#${host.token}",
                color = ComposerHostTokenColor,
                fontFamily = MonoFont,
                fontSize = 12.sp,
            )
            if (sourceLabel.isNotBlank()) {
                Text(
                    sourceLabel,
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 10.sp,
                )
            }
        }
        if (subtitle.isNotBlank()) {
            Text(
                subtitle,
                color = TextSecondary,
                fontFamily = MonoFont,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
