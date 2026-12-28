package app.andy.desktop.service.remote

import app.andy.desktop.service.DesktopActionConfigStore
import app.andy.model.KnownHost
import app.andy.service.RemoteHostBridgeService
import app.andy.service.RemoteHostExecResult
import app.andy.service.RemoteHostProject
import app.andy.service.RemoteHostProjectsResult
import app.andy.terminal.TmuxAndy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Desktop/daemon implementation of [RemoteHostBridgeService] backing internal Andy MCP tools
 * (`host.exec`, `host.mcp_call`, `host.projects`).
 *
 * Uses Andy's 3-tier non-interactive SSH authentication so agents never see passwords or shell
 * out to keychain/askpass hacks:
 * 1. An already-open ControlMaster / forwarded `andyd.sock` (from [DesktopRemoteSessionService] or
 *    this bridge's warm tunnel pool),
 * 2. Andy's saved OS keychain password via [SshCredentialStore] + private [SshScanAskpass],
 * 3. `BatchMode=yes` (SSH keys, `~/.ssh/config`, or Tailscale SSH).
 */
class DesktopRemoteHostBridgeService(
    private val activeControlPathFor: (String) -> File? = { null },
    private val activeAndydSocketFor: (String) -> File? = { null },
    private val credentialLoader: (String) -> String? = SshCredentialStore::load,
) : RemoteHostBridgeService {
    private val json = Json { ignoreUnknownKeys = true }
    private val tunnelSeq = AtomicLong(1)
    private val tunnelMutexes = ConcurrentHashMap<String, Mutex>()
    private val warmTunnels = ConcurrentHashMap<String, BridgeTunnel>()

    private data class BridgeTunnel(
        val target: String,
        val process: Process,
        val localAndydSock: File,
        val controlPath: File,
    ) {
        fun isAlive(): Boolean = process.isAlive && localAndydSock.exists()
    }

    init {
        Runtime.getRuntime().addShutdownHook(
            Thread {
                warmTunnels.keys.toList().forEach(::destroyBridgeTunnel)
            },
        )
    }

    override suspend fun exec(
        host: KnownHost,
        command: String,
        cwd: String?,
        timeoutSeconds: Int,
    ): Result<RemoteHostExecResult> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmedCmd = command.trim()
            require(trimmedCmd.isNotEmpty()) { "command is required" }
            val effectiveCommand = if (!cwd.isNullOrBlank()) {
                "cd ${TmuxAndy.shellQuote(cwd.trim())} && $trimmedCmd"
            } else {
                trimmedCmd
            }
            val result = runSshCommand(
                target = host.sshTarget,
                remoteCommand = effectiveCommand,
                timeoutSeconds = timeoutSeconds.coerceIn(5, 300),
            )
            RemoteHostExecResult(
                host = host,
                exitCode = result.exitCode,
                stdout = result.stdout,
                stderr = result.stderr,
            )
        }
    }

    override suspend fun mcpCall(
        host: KnownHost,
        tool: String,
        argumentsJson: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val toolName = tool.trim()
            require(toolName.isNotEmpty()) { "tool is required" }
            val parsedArgs: Map<String, JsonElement> = if (argumentsJson.isBlank()) {
                emptyMap()
            } else {
                val element = json.parseToJsonElement(argumentsJson)
                require(element is JsonObject) { "arguments must be a JSON object" }
                element
            }
            val sock = ensureAndydSocket(host.sshTarget)
            try {
                AndydMcpClient(sock, clientName = "andy-host-bridge").callToolText(toolName, parsedArgs)
            } catch (firstError: Exception) {
                // Stale warm tunnel — drop it once and retry with a fresh forward.
                val existing = warmTunnels[host.sshTarget]
                if (existing != null && existing.localAndydSock == sock) {
                    destroyBridgeTunnel(host.sshTarget)
                    val refreshedSock = ensureAndydSocket(host.sshTarget)
                    AndydMcpClient(refreshedSock, clientName = "andy-host-bridge")
                        .callToolText(toolName, parsedArgs)
                } else {
                    throw firstError
                }
            }
        }
    }

    override suspend fun listProjects(host: KnownHost): Result<RemoteHostProjectsResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val byId = linkedMapOf<String, RemoteHostProject>()
                var andydRunning = false
                var warning: String? = null
                var tomlSucceeded = false
                var sshError: String? = null

                // 1. Query remote `andyd` over MCP tunnel for composer_options + workflow task counts.
                val composerResult = mcpCall(host, "chat.composer_options", "{}")
                if (composerResult.isSuccess) {
                    andydRunning = true
                    parseComposerOptionsProjects(composerResult.getOrThrow()).forEach { proj ->
                        byId[proj.id] = proj
                    }
                    mcpCall(host, "project.list", "{}").onSuccess { raw ->
                        parseProjectListCounts(raw).forEach { (id, count) ->
                            val existing = byId[id]
                            byId[id] = if (existing != null) {
                                existing.copy(taskCount = count)
                            } else {
                                RemoteHostProject(id = id, name = id, directory = "", taskCount = count)
                            }
                        }
                    }
                } else {
                    warning = composerResult.exceptionOrNull()?.message
                }

                // 2. Also read remote `~/.andy/actions.toml` (works even if `andyd` is stopped, and
                //    supplies configured display names & contextDirs).
                val tomlRead = runCatching {
                    runSshCommand(
                        target = host.sshTarget,
                        remoteCommand = "if [ -f \"\$HOME/.andy/actions.toml\" ]; then cat \"\$HOME/.andy/actions.toml\"; fi",
                        timeoutSeconds = 20,
                    )
                }.getOrNull()
                if (tomlRead != null && tomlRead.exitCode == 0) {
                    tomlSucceeded = true
                    val text = tomlRead.stdout.trim()
                    if (text.isNotEmpty()) {
                        runCatching { DesktopActionConfigStore.parseToml(text) }.onSuccess { config ->
                            config.projects.forEach { proj ->
                                val existing = byId[proj.id]
                                byId[proj.id] = RemoteHostProject(
                                    id = proj.id,
                                    name = proj.name.ifBlank { existing?.name ?: proj.id },
                                    directory = proj.contextDir.ifBlank { existing?.directory.orEmpty() },
                                    taskCount = existing?.taskCount,
                                )
                            }
                        }
                    }
                } else if (tomlRead != null) {
                    sshError = formatSshAuthHint(
                        host.sshTarget,
                        tomlRead.stderr.ifBlank { tomlRead.stdout }.trim().ifBlank { "exit ${tomlRead.exitCode}" },
                    )
                }

                if (!andydRunning && !tomlSucceeded) {
                    error(sshError ?: warning ?: "Unable to connect to ${host.sshTarget}")
                }
                RemoteHostProjectsResult(
                    host = host,
                    projects = byId.values.sortedBy { it.name.lowercase() },
                    andydRunning = andydRunning,
                    warning = if (andydRunning) null else warning,
                )
            }
        }

    internal fun parseComposerOptionsProjects(rawJson: String): List<RemoteHostProject> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["projects"]?.jsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty()) return@mapNotNull null
            val label = obj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { id }
            val dir = obj["directory"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            RemoteHostProject(id = id, name = label, directory = dir)
        }
    }

    internal fun parseProjectListCounts(rawJson: String): Map<String, Int> {
        val arr = runCatching { json.parseToJsonElement(rawJson).jsonArray }.getOrNull() ?: return emptyMap()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["projectId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val count = obj["taskCount"]?.jsonPrimitive?.intOrNull
            if (id.isEmpty() || count == null) null else id to count
        }.toMap()
    }

    private suspend fun ensureAndydSocket(target: String): File {
        activeAndydSocketFor(target)?.takeIf { it.exists() }?.let { return it }
        warmTunnels[target]?.takeIf { it.isAlive() }?.let { return it.localAndydSock }

        val lock = tunnelMutexes.computeIfAbsent(target) { Mutex() }
        return lock.withLock {
            activeAndydSocketFor(target)?.takeIf { it.exists() }?.let { return@withLock it }
            warmTunnels[target]?.takeIf { it.isAlive() }?.let { return@withLock it.localAndydSock }
            destroyBridgeTunnel(target)

            val remoteSock = resolveRemoteAndydSocket(target)
            val dir = File("/tmp", "andy-hb-${ProcessHandle.current().pid()}").also { it.mkdirs() }
            val seq = tunnelSeq.getAndIncrement()
            val key = SshProcess.targetKey(target)
            val localSock = File(dir, "$key-$seq.a").also { it.delete() }
            val controlPath = File(dir, "$key-$seq.c").also { it.delete() }

            val existingMux = activeControlPathFor(target)?.takeIf { it.exists() }
            val savedSecret = if (existingMux == null) {
                runCatching { credentialLoader(target) }.getOrNull()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val askpass = savedSecret?.let { SshScanAskpass.open(it) }
            try {
                val cmd = buildList {
                    add("ssh")
                    add("-N")
                    when {
                        existingMux != null -> addAll(SshProcess.batchOptions(existingMux, connectTimeoutSeconds = 15))
                        askpass != null -> {
                            addAll(SshProcess.masterOptions(controlPath))
                        }
                        else -> {
                            addAll(SshProcess.masterOptions(controlPath))
                            add("-o")
                            add("BatchMode=yes")
                        }
                    }
                    add("-o")
                    add("ExitOnForwardFailure=yes")
                    add("-o")
                    add("ServerAliveInterval=15")
                    add("-o")
                    add("ServerAliveCountMax=3")
                    add("-L")
                    add("${localSock.absolutePath}:$remoteSock")
                    add(target)
                }
                val builder = SshProcess.processBuilder(cmd, askpass = false).redirectErrorStream(true)
                if (askpass != null) {
                    builder.environment().putAll(askpass.environment)
                    builder.redirectInput(ProcessBuilder.Redirect.PIPE)
                }
                val process = builder.start()
                val errBuffer = StringBuffer()
                Thread(
                    {
                        runCatching {
                            process.inputStream.bufferedReader().use { r ->
                                val buf = CharArray(1024)
                                while (true) {
                                    val n = r.read(buf)
                                    if (n < 0) break
                                    if (errBuffer.length < 4096) errBuffer.append(buf, 0, n)
                                }
                            }
                        }
                    },
                    "andy-host-bridge-ssh-$key",
                ).apply { isDaemon = true }.start()

                val deadline = System.currentTimeMillis() + 8_000L
                while (System.currentTimeMillis() < deadline) {
                    if (localSock.exists()) break
                    if (!process.isAlive) break
                    Thread.sleep(50)
                }
                if (!localSock.exists() || !process.isAlive) {
                    runCatching { process.destroyForcibly() }
                    localSock.delete()
                    controlPath.delete()
                    val detail = errBuffer.toString().trim().ifBlank { "SSH tunnel failed" }
                    error(formatSshAuthHint(target, detail))
                }
                val tunnel = BridgeTunnel(
                    target = target,
                    process = process,
                    localAndydSock = localSock,
                    controlPath = existingMux ?: controlPath,
                )
                warmTunnels[target] = tunnel
                localSock
            } finally {
                askpass?.close()
            }
        }
    }

    private fun resolveRemoteAndydSocket(target: String): String {
        val probe = "ANDY_SOCK=\"\$HOME/.andy/andyd.sock\"; " +
            "if [ ! -S \"\$ANDY_SOCK\" ]; then echo \"andyd_missing:\$ANDY_SOCK\" >&2; exit 2; fi; " +
            "printf '%s\\n' \"\$ANDY_SOCK\""
        val result = runSshCommand(target, probe, timeoutSeconds = 15)
        if (result.exitCode == 2 || result.stderr.contains("andyd_missing")) {
            error(
                "Remote andyd is not running on $target (~/.andy/andyd.sock missing). " +
                    "Use host.exec for shell commands or start andyd on $target.",
            )
        }
        if (result.exitCode != 0) {
            error(formatSshAuthHint(target, result.stderr.ifBlank { result.stdout }.trim().ifBlank { "exit ${result.exitCode}" }))
        }
        val path = result.stdout.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?: error("Could not resolve ~/.andy/andyd.sock on $target")
        return path
    }

    private fun currentMuxFor(target: String): File? =
        activeControlPathFor(target)?.takeIf { it.exists() }
            ?: warmTunnels[target]?.takeIf { it.isAlive() }?.controlPath?.takeIf { it.exists() }

    private data class RawSshResult(val exitCode: Int, val stdout: String, val stderr: String)

    private fun runSshCommand(
        target: String,
        remoteCommand: String,
        timeoutSeconds: Int,
    ): RawSshResult {
        val mux = currentMuxFor(target)
        if (mux != null) {
            return execSshOnce(target, SshProcess.batchOptions(mux), emptyMap(), remoteCommand, timeoutSeconds)
        }
        val savedSecret = runCatching { credentialLoader(target) }.getOrNull()
        if (!savedSecret.isNullOrEmpty()) {
            SshScanAskpass.open(savedSecret)?.use { askpass ->
                return execSshOnce(
                    target = target,
                    options = SshProcess.credentialProbeOptions(null),
                    env = askpass.environment,
                    remoteCommand = remoteCommand,
                    timeoutSeconds = timeoutSeconds,
                )
            }
        }
        return execSshOnce(target, SshProcess.batchOptions(null), emptyMap(), remoteCommand, timeoutSeconds)
    }

    private fun execSshOnce(
        target: String,
        options: List<String>,
        env: Map<String, String>,
        remoteCommand: String,
        timeoutSeconds: Int,
    ): RawSshResult {
        val cmd = buildList {
            add("ssh")
            addAll(options)
            add(target)
            add(remoteCommand)
        }
        val builder = SshProcess.processBuilder(cmd, askpass = false).redirectErrorStream(false)
        if (env.isNotEmpty()) {
            builder.environment().putAll(env)
            builder.redirectInput(ProcessBuilder.Redirect.PIPE)
        }
        val process = builder.start()
        val stdoutSink = StringBuffer()
        val stderrSink = StringBuffer()
        val outReader = Thread { process.inputStream.bufferedReader().use { stdoutSink.append(it.readText()) } }
        val errReader = Thread { process.errorStream.bufferedReader().use { stderrSink.append(it.readText()) } }
        outReader.start()
        errReader.start()
        val finished = process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
        }
        outReader.join(5_000)
        errReader.join(5_000)
        val stdout = stdoutSink.toString()
        val stderr = stderrSink.toString()
        return if (!finished) {
            RawSshResult(-1, stdout, stderr.ifBlank { "timed out after ${timeoutSeconds}s" })
        } else {
            RawSshResult(process.exitValue(), stdout, stderr)
        }
    }

    private fun formatSshAuthHint(target: String, detail: String): String =
        if (detail.contains("Permission denied", ignoreCase = true) ||
            detail.contains("Authentication failed", ignoreCase = true)
        ) {
            "$detail. Connect to $target once in Andy's Host switcher with 'Remember password' enabled, or configure SSH keys."
        } else {
            detail
        }

    private fun destroyBridgeTunnel(target: String) {
        warmTunnels.remove(target)?.let { tunnel ->
            runCatching { tunnel.process.destroyForcibly() }
            runCatching {
                if (activeControlPathFor(target) != tunnel.controlPath) {
                    SshProcess.exitMaster(tunnel.controlPath)
                }
            }
            runCatching { tunnel.localAndydSock.delete() }
        }
    }
}
