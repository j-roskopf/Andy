package app.andy.desktop.service.agents

import app.andy.model.KnownHost
import app.andy.model.KnownHostSource
import app.andy.model.sanitizeKnownHostToken
import app.andy.service.WorkspaceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.StringReader
import java.nio.file.FileSystems
import java.util.Properties
import java.util.concurrent.TimeUnit

private val KnownHostJson = Json { ignoreUnknownKeys = true }
private const val TAILSCALE_CACHE_TTL_MS = 15_000L
private const val TAILSCALE_TIMEOUT_SECONDS = 3L

/**
 * Discovers remote hosts accessible from this machine by combining:
 * 1. Andy's saved SSH targets & aliases ([app.andy.model.WorkspaceState.savedSshTargets]),
 * 2. Concrete `Host` entries in `~/.ssh/config` (including `Include` files), and
 * 3. Online Tailscale peers from `tailscale status --json` (when `tailscale` is installed).
 */
class KnownHostDiscovery(
    private val workspaceStore: WorkspaceStore,
    private val sshConfigFile: File = File(System.getProperty("user.home"), ".ssh/config"),
    private val tailscaleStatusReader: suspend () -> String? = ::readLocalTailscaleStatusJson,
    private val tailscaleCacheTtlMs: Long = TAILSCALE_CACHE_TTL_MS,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    private val tailscaleMutex = Mutex()
    private var cachedTailscaleHosts: List<KnownHost> = emptyList()
    private var cachedTailscaleAtMillis: Long = Long.MIN_VALUE

    suspend fun discover(forceRefresh: Boolean = false): List<KnownHost> = withContext(Dispatchers.IO) {
        val workspace = runCatching { workspaceStore.load() }.getOrNull()
        val saved = parseSavedSshHosts(
            savedTargets = workspace?.savedSshTargets.orEmpty(),
            targetAliases = workspace?.sshTargetAliases.orEmpty(),
        )
        val sshConfig = readSshConfigFile(sshConfigFile)
        val tailscale = loadTailscaleHosts(forceRefresh)
        mergeKnownHosts(savedSsh = saved, sshConfig = sshConfig, tailscale = tailscale)
    }

    private suspend fun loadTailscaleHosts(forceRefresh: Boolean): List<KnownHost> = tailscaleMutex.withLock {
        val now = clockMillis()
        if (!forceRefresh && cachedTailscaleAtMillis != Long.MIN_VALUE && (now - cachedTailscaleAtMillis) < tailscaleCacheTtlMs) {
            return@withLock cachedTailscaleHosts
        }
        val raw = runCatching { tailscaleStatusReader() }.getOrNull()
        val parsed = raw?.let(::parseTailscaleStatusJson).orEmpty()
        cachedTailscaleHosts = parsed
        cachedTailscaleAtMillis = clockMillis()
        parsed
    }
}

fun parseSavedSshHosts(
    savedTargets: List<String>,
    targetAliases: Map<String, String>,
): List<KnownHost> = savedTargets.mapNotNull { rawTarget ->
    val target = rawTarget.trim()
    if (target.isEmpty()) return@mapNotNull null
    val hasAt = '@' in target
    val user = if (hasAt) target.substringBefore('@').trim().takeIf { it.isNotEmpty() } else null
    val hostPart = if (hasAt) target.substringAfter('@').trim() else target
    val alias = targetAliases[target]?.trim()?.takeIf { it.isNotEmpty() }
    val token = sanitizeKnownHostToken(alias ?: hostPart).ifBlank { sanitizeKnownHostToken(target) }
    if (token.isEmpty()) return@mapNotNull null
    KnownHost(
        token = token,
        displayName = alias ?: target,
        sshTarget = target,
        address = null,
        user = user,
        port = null,
        os = null,
        sources = listOf(KnownHostSource.SavedSsh),
    )
}

/** Extracts `savedSshTargets` and `sshTargetAlias.*` from raw `~/.andy/workspace.properties` text. */
fun parseWorkspacePropertiesSavedSshHosts(propertiesContent: String): List<KnownHost> {
    if (propertiesContent.isBlank()) return emptyList()
    val props = Properties()
    runCatching { props.load(StringReader(propertiesContent)) }.onFailure { return emptyList() }
    val targets = props.getProperty("savedSshTargets").orEmpty()
        .lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (targets.isEmpty()) return emptyList()
    val aliases = linkedMapOf<String, String>()
    val count = props.getProperty("sshTargetAlias.count")?.toIntOrNull() ?: 0
    for (i in 0 until count) {
        val k = props.getProperty("sshTargetAlias.$i.k")?.trim().orEmpty()
        val v = props.getProperty("sshTargetAlias.$i.v")?.trim().orEmpty()
        if (k.isNotEmpty() && v.isNotEmpty()) aliases[k] = v
    }
    return parseSavedSshHosts(targets, aliases)
}

internal fun readSshConfigFile(configFile: File): List<KnownHost> {
    if (!configFile.isFile || !configFile.canRead()) return emptyList()
    val content = runCatching { configFile.readText() }.getOrNull() ?: return emptyList()
    return parseSshConfig(
        content = content,
        baseDir = configFile.parentFile,
        visited = mutableSetOf(runCatching { configFile.canonicalPath }.getOrDefault(configFile.absolutePath)),
    )
}

private class MutableSshHostEntry(
    val alias: String,
    var hostName: String? = null,
    var user: String? = null,
    var port: Int? = null,
)

fun parseSshConfig(
    content: String,
    baseDir: File? = null,
    maxDepth: Int = 3,
    visited: MutableSet<String> = mutableSetOf(),
): List<KnownHost> {
    val entries = linkedMapOf<String, MutableSshHostEntry>()
    parseSshConfigInto(content, baseDir, maxDepth, visited, entries)
    return entries.values.mapNotNull { entry ->
        val token = sanitizeKnownHostToken(entry.alias)
        if (token.isEmpty()) return@mapNotNull null
        KnownHost(
            token = token,
            displayName = entry.alias,
            sshTarget = entry.alias,
            address = entry.hostName?.takeIf { !it.equals(entry.alias, ignoreCase = true) },
            user = entry.user,
            port = entry.port,
            os = null,
            sources = listOf(KnownHostSource.SshConfig),
        )
    }
}

private fun parseSshConfigInto(
    content: String,
    baseDir: File?,
    remainingDepth: Int,
    visited: MutableSet<String>,
    entries: LinkedHashMap<String, MutableSshHostEntry>,
) {
    var activeEntries: List<MutableSshHostEntry> = emptyList()
    content.lineSequence().forEach { rawLine ->
        val line = stripSshComment(rawLine).trim()
        if (line.isEmpty()) return@forEach
        val (keyword, value) = splitSshDirective(line) ?: return@forEach
        when (keyword.lowercase()) {
            "include" -> {
                if (remainingDepth > 0 && baseDir != null) {
                    tokenizeSshValues(value).forEach { pattern ->
                        resolveSshIncludeFiles(pattern, baseDir).forEach { included ->
                            val canonical = runCatching { included.canonicalPath }.getOrDefault(included.absolutePath)
                            if (included.isFile && included.canRead() && visited.add(canonical)) {
                                val text = runCatching { included.readText() }.getOrNull() ?: return@forEach
                                parseSshConfigInto(text, baseDir, remainingDepth - 1, visited, entries)
                            }
                        }
                    }
                }
            }
            "host" -> {
                activeEntries = tokenizeSshValues(value).mapNotNull { pattern ->
                    if (pattern.isEmpty() || '*' in pattern || '?' in pattern || pattern.startsWith('!')) {
                        return@mapNotNull null
                    }
                    entries.getOrPut(pattern.lowercase()) { MutableSshHostEntry(alias = pattern) }
                }
            }
            "match" -> {
                activeEntries = emptyList()
            }
            "hostname" -> {
                val hostName = tokenizeSshValues(value).firstOrNull()?.takeIf { it.isNotBlank() } ?: return@forEach
                activeEntries.forEach { if (it.hostName == null) it.hostName = hostName }
            }
            "user" -> {
                val user = tokenizeSshValues(value).firstOrNull()?.takeIf { it.isNotBlank() } ?: return@forEach
                activeEntries.forEach { if (it.user == null) it.user = user }
            }
            "port" -> {
                val port = tokenizeSshValues(value).firstOrNull()?.toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: return@forEach
                activeEntries.forEach { if (it.port == null) it.port = port }
            }
        }
    }
}

private fun stripSshComment(line: String): String {
    var inQuotes = false
    for (i in line.indices) {
        val c = line[i]
        if (c == '"') inQuotes = !inQuotes
        else if (c == '#' && !inQuotes) return line.substring(0, i)
    }
    return line
}

private fun splitSshDirective(line: String): Pair<String, String>? {
    val eqIndex = line.indexOf('=')
    val wsIndex = line.indexOfFirst { it == ' ' || it == '\t' }
    val splitAt = when {
        eqIndex > 0 && (wsIndex < 0 || eqIndex < wsIndex) -> eqIndex
        wsIndex > 0 -> wsIndex
        else -> return null
    }
    val key = line.substring(0, splitAt).trim()
    val value = line.substring(splitAt + 1).trimStart(' ', '\t', '=').trim()
    if (key.isEmpty() || value.isEmpty()) return null
    return key to value
}

private fun tokenizeSshValues(value: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var inQuotes = false
    for (c in value) {
        when {
            c == '"' -> inQuotes = !inQuotes
            !inQuotes && (c == ' ' || c == '\t') -> {
                if (current.isNotEmpty()) {
                    result += current.toString()
                    current.clear()
                }
            }
            else -> current.append(c)
        }
    }
    if (current.isNotEmpty()) result += current.toString()
    return result
}

private fun resolveSshIncludeFiles(pattern: String, baseDir: File): List<File> {
    val expanded = when {
        pattern.startsWith("~/") -> File(System.getProperty("user.home"), pattern.removePrefix("~/")).path
        pattern.startsWith("/") -> pattern
        else -> File(baseDir, pattern).path
    }
    val direct = File(expanded)
    if ('*' !in expanded && '?' !in expanded) {
        return if (direct.isFile) listOf(direct) else emptyList()
    }
    val parent = direct.parentFile ?: return emptyList()
    if (!parent.isDirectory) return emptyList()
    val matcher = runCatching {
        FileSystems.getDefault().getPathMatcher("glob:${direct.name}")
    }.getOrNull() ?: return emptyList()
    return parent.listFiles()
        ?.filter { it.isFile && matcher.matches(it.toPath().fileName) }
        ?.sortedBy { it.name }
        .orEmpty()
}

fun parseTailscaleStatusJson(rawJson: String): List<KnownHost> {
    val root = runCatching { KnownHostJson.parseToJsonElement(rawJson).jsonObject }.getOrNull()
        ?: return emptyList()
    val backendState = root["BackendState"]?.jsonPrimitive?.contentOrNull
    if (backendState != null && !backendState.equals("Running", ignoreCase = true)) {
        return emptyList()
    }
    val selfId = root["Self"]?.jsonObject?.get("ID")?.jsonPrimitive?.contentOrNull
    val peers = root["Peer"]?.jsonObject ?: return emptyList()
    return peers.values.mapNotNull { element ->
        val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
        val online = obj["Online"]?.jsonPrimitive?.booleanOrNull == true
        if (!online) return@mapNotNull null
        val id = obj["ID"]?.jsonPrimitive?.contentOrNull
        if (selfId != null && id == selfId) return@mapNotNull null
        val dnsName = obj["DNSName"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().trimEnd('.')
        if (dnsName.lowercase().endsWith(".mullvad.ts.net")) return@mapNotNull null
        val hostName = obj["HostName"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val ips = obj["TailscaleIPs"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() }.orEmpty()
        val ipv4 = ips.firstOrNull { ':' !in it } ?: ips.firstOrNull()
        val os = obj["OS"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        val shortName = dnsName.substringBefore('.').takeIf { it.isNotBlank() } ?: hostName
        val token = sanitizeKnownHostToken(shortName)
        val sshTarget = dnsName.ifBlank { ipv4 ?: hostName }
        if (token.isEmpty() || sshTarget.isEmpty()) return@mapNotNull null
        KnownHost(
            token = token,
            displayName = shortName.ifBlank { sshTarget },
            sshTarget = sshTarget,
            address = ipv4?.takeIf { !it.equals(sshTarget, ignoreCase = true) },
            user = null,
            port = null,
            os = os,
            sources = listOf(KnownHostSource.Tailscale),
        )
    }.sortedBy { it.token.lowercase() }
}

fun mergeKnownHosts(
    savedSsh: List<KnownHost>,
    sshConfig: List<KnownHost>,
    tailscale: List<KnownHost>,
): List<KnownHost> {
    val merged = savedSsh.toMutableList()

    sshConfig.forEach { cfg ->
        val cfgKey = cfg.sshTarget.lowercase()
        val existingIdx = merged.indexOfFirst { existing ->
            val target = existing.sshTarget.lowercase()
            val hostPart = target.substringAfter('@')
            target == cfgKey || hostPart == cfgKey
        }
        if (existingIdx >= 0) {
            val existing = merged[existingIdx]
            merged[existingIdx] = existing.copy(
                address = existing.address ?: cfg.address,
                user = existing.user ?: cfg.user,
                port = existing.port ?: cfg.port,
                sources = (existing.sources + cfg.sources).distinct(),
            )
        } else {
            merged += cfg
        }
    }

    tailscale.forEach { ts ->
        val tsKeys = buildSet {
            add(ts.token.lowercase())
            add(ts.sshTarget.lowercase())
            add(ts.sshTarget.substringBefore('.').lowercase())
            ts.address?.lowercase()?.takeIf { it.isNotBlank() }?.let(::add)
        }
        val existingIdx = merged.indexOfFirst { existing ->
            val target = existing.sshTarget.lowercase()
            val hostPart = target.substringAfter('@')
            val existingKeys = buildSet {
                add(existing.token.lowercase())
                add(target)
                add(hostPart)
                add(hostPart.substringBefore('.'))
                existing.address?.lowercase()?.takeIf { it.isNotBlank() }?.let { addr ->
                    add(addr)
                    add(addr.substringBefore('.'))
                }
            }
            existingKeys.any { it in tsKeys }
        }
        if (existingIdx >= 0) {
            val existing = merged[existingIdx]
            val mergedAddr = existing.address
                ?: ts.address
                ?: ts.sshTarget.takeIf { !it.equals(existing.sshTarget, ignoreCase = true) }
            merged[existingIdx] = existing.copy(
                address = mergedAddr,
                os = existing.os ?: ts.os,
                sources = (existing.sources + ts.sources).distinct(),
            )
        } else {
            merged += ts
        }
    }

    // Ensure every host has a unique case-insensitive `#token`.
    val usedTokens = mutableSetOf<String>()
    return merged.map { host ->
        val base = host.token
        if (usedTokens.add(base.lowercase())) {
            host
        } else {
            val targetToken = sanitizeKnownHostToken(host.sshTarget)
            val chosen = if (targetToken.isNotEmpty() && usedTokens.add(targetToken.lowercase())) {
                targetToken
            } else {
                var n = 2
                while (!usedTokens.add("${base}-$n".lowercase())) n++
                "$base-$n"
            }
            host.copy(token = chosen)
        }
    }
}

internal fun findTailscaleBinary(
    isWindows: Boolean = System.getProperty("os.name").contains("win", ignoreCase = true),
    pathEnv: String? = System.getenv("PATH"),
    programFiles: String? = System.getenv("ProgramFiles"),
): String? {
    val candidates = buildList {
        add("/Applications/Tailscale.app/Contents/MacOS/Tailscale")
        add("/opt/homebrew/bin/tailscale")
        add("/usr/local/bin/tailscale")
        add("/usr/bin/tailscale")
        if (isWindows) {
            programFiles?.takeIf { it.isNotBlank() }?.let {
                add(File(it, "Tailscale/tailscale.exe").path)
            }
            add("C:\\Program Files\\Tailscale\\tailscale.exe")
        }
    }
    val exeNames = if (isWindows) listOf("tailscale.exe", "tailscale") else listOf("tailscale")
    val pathDirs = pathEnv.orEmpty().split(File.pathSeparatorChar)
    for (dir in pathDirs) {
        if (dir.isBlank()) continue
        for (name in exeNames) {
            val f = File(dir, name)
            if (f.isFile && f.canExecute()) return f.absolutePath
        }
    }
    return candidates.firstOrNull { path -> File(path).let { f -> f.isFile && f.canExecute() } }
}

private fun readLocalTailscaleStatusJson(): String? {
    val binary = findTailscaleBinary() ?: return null
    val process = runCatching {
        ProcessBuilder(binary, "status", "--json")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
    }.getOrNull() ?: return null
    return readProcessStdoutBounded(process, TAILSCALE_TIMEOUT_SECONDS)
}

/**
 * Reads process stdout on a daemon thread while enforcing [timeoutSeconds] on process exit.
 * Reading inline with `readText()` before `waitFor` would block forever if the child hangs
 * while keeping stdout open, bypassing the timeout.
 */
internal fun readProcessStdoutBounded(process: Process, timeoutSeconds: Long): String? {
    return try {
        runCatching { process.outputStream.close() }
        val output = StringBuffer()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().use { stream -> output.append(stream.readText()) }
            }
        }, "andy-process-stdout").apply { isDaemon = true }
        reader.start()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(1, TimeUnit.SECONDS)
            reader.join(1_000)
            null
        } else {
            reader.join(1_000)
            if (process.exitValue() == 0) output.toString() else null
        }
    } catch (_: Exception) {
        process.destroyForcibly()
        null
    } finally {
        runCatching { process.inputStream.close() }
    }
}
