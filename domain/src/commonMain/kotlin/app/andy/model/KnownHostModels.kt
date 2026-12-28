package app.andy.model

/** Where a known remote host entry was discovered on the machine executing agent tasks. */
enum class KnownHostSource(val label: String) {
    SavedSsh("Saved"),
    SshConfig("SSH config"),
    Tailscale("Tailscale"),
}

/**
 * A remote host that the current agent-execution machine knows about and can reach (typically over SSH).
 *
 * Referenced in chat messages as `#[token]` (e.g., `build X on #otherHost`).
 */
data class KnownHost(
    /** Identifier inserted after `#` in chat prompts (no whitespace). */
    val token: String,
    /** Human-facing label (alias from Andy Host switcher, SSH alias, or Tailscale hostname). */
    val displayName: String,
    /** Target passed to `ssh` (e.g. `ada@garden-box`, `buildbox`, `mac-mini.tail123.ts.net`). */
    val sshTarget: String,
    /** Resolved hostname or IP when known (from `~/.ssh/config` `HostName` or Tailscale). */
    val address: String? = null,
    /** SSH username when known (from `user@host` or `~/.ssh/config` `User`). */
    val user: String? = null,
    /** Non-default SSH port when configured in `~/.ssh/config`. */
    val port: Int? = null,
    /** Remote OS when reported (e.g., from Tailscale `OS`). */
    val os: String? = null,
    /** Discovery sources that contributed to this host, ordered by precedence. */
    val sources: List<KnownHostSource> = emptyList(),
)

/**
 * Normalizes an arbitrary host alias or address into a whitespace-free `#token`.
 * Preserves case so aliases like `otherHost` stay readable when inserted.
 */
fun sanitizeKnownHostToken(raw: String): String =
    raw.trim()
        .removePrefix("#")
        .replace(Regex("""\s+"""), "-")
        .replace(Regex("""[^A-Za-z0-9._@:-]"""), "")
        .trim('-')

/**
 * Resolves a host reference (e.g. `#100.119.214.51`, `100.119.214.51`, `Garden`, `joeroskopf@100.119.214.51`)
 * against [knownHosts], matching by token, sshTarget, host part, displayName, or address (case-insensitive).
 */
fun resolveKnownHost(reference: String, knownHosts: List<KnownHost>): KnownHost? {
    val cleaned = reference.trim().removePrefix("#").trim()
    if (cleaned.isEmpty() || knownHosts.isEmpty()) return null
    val key = cleaned.lowercase()
    return knownHosts.firstOrNull { it.token.equals(key, ignoreCase = true) }
        ?: knownHosts.firstOrNull { it.sshTarget.equals(key, ignoreCase = true) }
        ?: knownHosts.firstOrNull { it.displayName.equals(key, ignoreCase = true) }
        ?: knownHosts.firstOrNull { it.sshTarget.substringAfter('@').equals(key, ignoreCase = true) }
        ?: knownHosts.firstOrNull { it.address?.equals(key, ignoreCase = true) == true }
}

/**
 * Extracts `#token` mentions from [text] and resolves them against [knownHosts] (case-insensitive),
 * preserving first-seen order without duplicates. Tolerates trailing sentence punctuation such as
 * `build X on #otherHost.`.
 */
fun findReferencedKnownHosts(text: String, knownHosts: List<KnownHost>): List<KnownHost> {
    if (text.isEmpty() || knownHosts.isEmpty() || '#' !in text) return emptyList()
    val byToken = linkedMapOf<String, KnownHost>()
    val byTarget = linkedMapOf<String, KnownHost>()
    knownHosts.forEach { host ->
        byToken.getOrPut(host.token.lowercase()) { host }
        byTarget.getOrPut(host.sshTarget.lowercase()) { host }
    }
    val matches = mutableListOf<KnownHost>()
    val seen = mutableSetOf<String>()
    HOST_MENTION_IN_TEXT.findAll(text).forEach { match ->
        val raw = match.groupValues[1].trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '"', '\'')
        if (raw.isEmpty()) return@forEach
        val key = raw.lowercase()
        val host = byToken[key] ?: byTarget[key] ?: return@forEach
        if (seen.add(host.token.lowercase())) {
            matches += host
        }
    }
    return matches
}

private val HOST_MENTION_IN_TEXT = Regex("""(?:^|\s)#([A-Za-z0-9._@:-]+)(?=$|\s|[.,;:!?)\]}'">])""")

/**
 * Filters and ranks [hosts] for `#query` autocomplete menus.
 * Keeps all matches visible when [query] is blank.
 */
fun filterKnownHosts(hosts: List<KnownHost>, query: String): List<KnownHost> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return hosts
    return hosts
        .mapIndexedNotNull { index, host ->
            val token = host.token.lowercase()
            val name = host.displayName.lowercase()
            val target = host.sshTarget.lowercase()
            val address = host.address?.lowercase().orEmpty()
            val rank = when {
                token == q -> 0
                token.startsWith(q) -> 1
                name.startsWith(q) -> 2
                target.startsWith(q) -> 3
                token.contains(q) || name.contains(q) || target.contains(q) || address.contains(q) -> 4
                else -> return@mapIndexedNotNull null
            }
            Triple(rank, index, host)
        }
        .sortedWith(compareBy<Triple<Int, Int, KnownHost>> { it.first }.thenBy { it.second })
        .map { it.third }
}

/** Concise one-line connection summary for a [KnownHost] shown in menus and hints. */
fun KnownHost.connectionSummary(): String {
    val details = buildList {
        val addr = address?.takeIf { it.isNotBlank() && !it.equals(sshTarget, ignoreCase = true) }
        val userPart = user?.takeIf {
            it.isNotBlank() && !sshTarget.startsWith("$it@", ignoreCase = true)
        }
        if (addr != null) add("host: $addr")
        if (userPart != null) add("user: $userPart")
        if (port != null && port != 22) add("port: $port")
        os?.takeIf { it.isNotBlank() }?.let { add(it) }
    }
    return if (details.isEmpty()) {
        "target=$sshTarget"
    } else {
        "target=$sshTarget (${details.joinToString(", ")})"
    }
}

/**
 * Appends resolved remote-host guidance for `#host` mentions before sending a turn to an agent,
 * directing it to Andy's internal MCP tools (`host.projects`, `host.mcp_call`, `host.exec`) which
 * reuse Andy's saved SSH credentials and remote `andyd` tunnels without exposing secrets.
 */
fun promptWithHostHints(text: String, hosts: List<KnownHost>): String = if (hosts.isEmpty()) {
    text
} else {
    buildString {
        append(text)
        append("\n\nReferenced remote host")
        if (hosts.size != 1) append('s')
        append(
            " — use Andy's built-in MCP tools (`host.projects`, `host.mcp_call`, `host.exec`, `host.list`) " +
                "which automatically handle Andy's saved SSH credentials and remote `andyd` tunnels " +
                "(do not shell out to `ssh`, `tailscale`, or the OS keychain directly):\n",
        )
        hosts.distinctBy { it.token.lowercase() }.forEach { host ->
            append("- #").append(host.token)
            if (host.displayName.isNotBlank() && !host.displayName.equals(host.token, ignoreCase = true)) {
                append(" (").append(host.displayName).append(')')
            }
            append(": ").append(host.connectionSummary()).append('\n')
        }
    }.trimEnd()
}

/** Single-line host hint variant for typing into a live interactive PTY. */
fun promptWithInlineHostHints(text: String, hosts: List<KnownHost>): String = if (hosts.isEmpty()) {
    text
} else {
    val summary = hosts.distinctBy { it.token.lowercase() }.joinToString("; ") { host ->
        "#${host.token} (${host.connectionSummary()})"
    }
    when {
        text.isBlank() ->
            "Referenced remote hosts (use Andy MCP host.projects / host.mcp_call / host.exec): $summary"
        else ->
            "$text — referenced remote hosts (use Andy MCP host.projects / host.mcp_call / host.exec): $summary"
    }
}
