package app.andy.service

import app.andy.model.KnownHost

/** Output from running a command on a remote [KnownHost] via Andy's internal SSH bridge. */
data class RemoteHostExecResult(
    val host: KnownHost,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

/** Project entry discovered on a remote [KnownHost] (from `~/.andy/actions.toml` and/or remote `andyd`). */
data class RemoteHostProject(
    val id: String,
    val name: String,
    val directory: String,
    val taskCount: Int? = null,
)

/** Combined project inventory from a remote [KnownHost]. */
data class RemoteHostProjectsResult(
    val host: KnownHost,
    val projects: List<RemoteHostProject>,
    val andydRunning: Boolean,
    val warning: String? = null,
)

/**
 * Internal bridge used by Andy MCP tools (`host.exec`, `host.mcp_call`, `host.projects`) to
 * interact with remote [KnownHost] machines using Andy's own SSH sessions, saved keychain
 * credentials (via private askpass — never exposed to agents), and tunneled remote `andyd.sock`.
 */
interface RemoteHostBridgeService {
    suspend fun exec(
        host: KnownHost,
        command: String,
        cwd: String? = null,
        timeoutSeconds: Int = 60,
    ): Result<RemoteHostExecResult>

    /** Calls an MCP [tool] on the remote host's `andyd` over an Andy-managed SSH tunnel. */
    suspend fun mcpCall(
        host: KnownHost,
        tool: String,
        argumentsJson: String = "{}",
    ): Result<String>

    /** Lists Andy projects on [host] from `~/.andy/actions.toml` and/or remote `andyd`. */
    suspend fun listProjects(host: KnownHost): Result<RemoteHostProjectsResult>
}

object UnavailableRemoteHostBridgeService : RemoteHostBridgeService {
    private val unavailable = IllegalStateException(
        "Remote host bridge requires Andy Desktop / andyd on macOS or Linux.",
    )

    override suspend fun exec(
        host: KnownHost,
        command: String,
        cwd: String?,
        timeoutSeconds: Int,
    ): Result<RemoteHostExecResult> = Result.failure(unavailable)

    override suspend fun mcpCall(
        host: KnownHost,
        tool: String,
        argumentsJson: String,
    ): Result<String> = Result.failure(unavailable)

    override suspend fun listProjects(host: KnownHost): Result<RemoteHostProjectsResult> =
        Result.failure(unavailable)
}
