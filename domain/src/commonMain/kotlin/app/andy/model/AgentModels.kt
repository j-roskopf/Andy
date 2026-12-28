package app.andy.model

enum class AgentKind(val label: String, val cliName: String) {
    ClaudeCode("Claude Code", "claude"),
    Codex("Codex", "codex"),
    Cursor("Cursor", "cursor-agent"),
    Antigravity("Antigravity", "agy"),
    OpenCode("OpenCode", "opencode"),
    Pi("Pi", "pi"),
    Hermes("Hermes", "hermes"),
    OpenClaw("OpenClaw", "openclaw"),
    Goose("Goose", "goose"),
    Ollama("Ollama", "ollama"),
    LMStudio("LM Studio", "lmstudio"),
    OpenRouter("OpenRouter", "openrouter"),
}

/** The transport that owns a task's provider conversation. Persisted per task. */
enum class AgentLaneKind {
    Terminal,
    Acp,
}

/** Providers with a first-party or registry ACP adapter. */
val AgentKind.acpSupported: Boolean
    get() = when (this) {
        AgentKind.ClaudeCode,
        AgentKind.Codex,
        AgentKind.Cursor,
        AgentKind.Antigravity,
        AgentKind.OpenCode,
        AgentKind.Pi,
        AgentKind.Goose,
        AgentKind.Ollama,
        AgentKind.LMStudio,
        AgentKind.OpenRouter,
        -> true
        AgentKind.Hermes, AgentKind.OpenClaw -> false
    }

/**
 * ACP capability assumed for daemons that predate `acpSupported` reporting.
 *
 * Such daemons cannot run a lane added after they shipped, so a GUI must not offer one
 * just because its own build knows about it. Antigravity is the only lane this excludes.
 */
val AgentKind.acpSupportedWithoutDaemonMetadata: Boolean
    get() = acpSupported && this != AgentKind.Antigravity

/** Providers with vendor lifecycle/status hook support. */
val AgentKind.hooksSupported: Boolean
    get() = when (this) {
        AgentKind.ClaudeCode,
        AgentKind.Codex,
        AgentKind.Cursor,
        AgentKind.OpenCode,
        AgentKind.Pi,
        -> true
        AgentKind.Antigravity,
        AgentKind.Hermes,
        AgentKind.OpenClaw,
        AgentKind.Goose,
        AgentKind.Ollama,
        AgentKind.LMStudio,
        AgentKind.OpenRouter,
        -> false
    }

/**
 * Lane for newly-created tasks; persisted tasks never re-derive this value.
 * ACP-capable providers always stay on [AgentLaneKind.Acp] (no terminal demotion).
 */
fun AgentKind.defaultLane(): AgentLaneKind =
    if (acpSupported) AgentLaneKind.Acp else AgentLaneKind.Terminal

/** Unified autonomy dial; each adapter maps it to vendor-specific flags. */
enum class AgentAutonomy(val label: String) {
    ReadOnly("read-only"),
    Standard("standard"),
    Full("full"),
}

/**
 * A provider-specific execution safety choice, kept separate from the cross-provider autonomy dial.
 * Each adapter maps the value to the most precise sandbox or permission control its CLI offers.
 */
enum class AgentSandboxMode(val label: String) {
    ReadOnly("read-only"),
    WorkspaceWrite("workspace write"),
    None("no sandbox"),
}

fun AgentAutonomy.defaultSandboxMode(): AgentSandboxMode = when (this) {
    AgentAutonomy.ReadOnly -> AgentSandboxMode.ReadOnly
    AgentAutonomy.Standard -> AgentSandboxMode.WorkspaceWrite
    AgentAutonomy.Full -> AgentSandboxMode.None
}

/** Inverse of [AgentAutonomy.defaultSandboxMode] — the permissions chip is the source of truth. */
fun AgentSandboxMode.toAutonomy(): AgentAutonomy = when (this) {
    AgentSandboxMode.ReadOnly -> AgentAutonomy.ReadOnly
    AgentSandboxMode.WorkspaceWrite -> AgentAutonomy.Standard
    AgentSandboxMode.None -> AgentAutonomy.Full
}

/**
 * Autonomy implied by this task's visible permission setting.
 * When [AgentTask.sandboxMode] is set (including contradictory legacy pairs like
 * ReadOnly + sandbox disabled), sandbox wins so spawned children match the chip.
 */
fun AgentTask.permissionAutonomy(): AgentAutonomy =
    sandboxMode?.toAutonomy() ?: autonomy

/** Sandbox/permission mode implied for inheritance when a child omits `sandboxMode`. */
fun AgentTask.permissionSandbox(): AgentSandboxMode =
    sandboxMode ?: autonomy.defaultSandboxMode()

/** Align sticky provider defaults so autonomy matches an explicit sandbox choice. */
fun AgentProviderDefaults.withAlignedPermissions(): AgentProviderDefaults {
    val mode = sandboxMode ?: return this
    return copy(autonomy = mode.toAutonomy())
}

/** Align a launch draft the same way the composer permissions chip does. */
fun AgentTaskDraft.withAlignedPermissions(): AgentTaskDraft {
    val mode = sandboxMode ?: return this
    return copy(autonomy = mode.toAutonomy())
}

fun AgentKind.sandboxControlLabel(): String = when (this) {
    AgentKind.Codex, AgentKind.Cursor -> "sandbox"
    AgentKind.ClaudeCode, AgentKind.Antigravity, AgentKind.OpenCode, AgentKind.Pi,
    AgentKind.Hermes, AgentKind.OpenClaw, AgentKind.Goose,
    AgentKind.Ollama, AgentKind.LMStudio, AgentKind.OpenRouter -> "approvals"
}

fun AgentSandboxMode.labelFor(agent: AgentKind): String = when (agent) {
    AgentKind.Codex -> label
    AgentKind.ClaudeCode -> when (this) {
        AgentSandboxMode.ReadOnly -> "plan"
        AgentSandboxMode.WorkspaceWrite -> "accept edits"
        AgentSandboxMode.None -> "skip permissions"
    }
    AgentKind.Cursor -> when (this) {
        AgentSandboxMode.ReadOnly -> "plan + sandbox"
        AgentSandboxMode.WorkspaceWrite -> "sandbox enabled"
        AgentSandboxMode.None -> "sandbox disabled"
    }
    AgentKind.Antigravity -> when (this) {
        AgentSandboxMode.ReadOnly -> "plan + sandbox"
        AgentSandboxMode.WorkspaceWrite -> "accept edits"
        AgentSandboxMode.None -> "skip permissions"
    }
    AgentKind.OpenCode -> when (this) {
        AgentSandboxMode.ReadOnly -> "plan"
        AgentSandboxMode.WorkspaceWrite -> "ask on tools"
        AgentSandboxMode.None -> "auto-approve"
    }
    AgentKind.Pi -> when (this) {
        AgentSandboxMode.ReadOnly -> "read-only prompt"
        AgentSandboxMode.WorkspaceWrite -> "standard"
        AgentSandboxMode.None -> "unrestricted"
    }
    AgentKind.Hermes -> when (this) {
        AgentSandboxMode.ReadOnly -> "read-only prompt"
        AgentSandboxMode.WorkspaceWrite -> "standard"
        AgentSandboxMode.None -> "yolo"
    }
    AgentKind.OpenClaw -> when (this) {
        AgentSandboxMode.ReadOnly -> "approval prompt"
        AgentSandboxMode.WorkspaceWrite -> "ask on tools"
        AgentSandboxMode.None -> "auto-approve where allowed"
    }
    AgentKind.Goose -> when (this) {
        AgentSandboxMode.ReadOnly -> "chat (no tools)"
        AgentSandboxMode.WorkspaceWrite -> "approve tools"
        AgentSandboxMode.None -> "auto"
    }
    AgentKind.Ollama, AgentKind.LMStudio, AgentKind.OpenRouter -> labelFor(AgentKind.OpenCode)
}

fun AgentSandboxMode.descriptionFor(agent: AgentKind): String = when (agent) {
    AgentKind.Codex -> when (this) {
        AgentSandboxMode.ReadOnly -> "Codex can inspect files but cannot modify the workspace."
        AgentSandboxMode.WorkspaceWrite -> "Codex can edit the workspace, but network access remains sandboxed."
        AgentSandboxMode.None -> "No sandbox: Codex can use your host permissions, including network tools such as GitHub."
    }
    AgentKind.ClaudeCode -> when (this) {
        AgentSandboxMode.ReadOnly -> "Claude Code runs in plan mode."
        AgentSandboxMode.WorkspaceWrite -> "Claude Code accepts edits while retaining permission checks."
        AgentSandboxMode.None -> "Claude Code has no filesystem sandbox flag; this skips its permission checks."
    }
    AgentKind.Cursor -> when (this) {
        AgentSandboxMode.ReadOnly -> "Cursor runs in plan mode with its sandbox enabled."
        AgentSandboxMode.WorkspaceWrite -> "Cursor's CLI sandbox is explicitly enabled."
        AgentSandboxMode.None -> "Cursor's CLI sandbox is explicitly disabled."
    }
    AgentKind.Antigravity -> when (this) {
        AgentSandboxMode.ReadOnly -> "Antigravity runs in plan mode with terminal sandboxing enabled."
        AgentSandboxMode.WorkspaceWrite -> "Antigravity accepts edits without its plan-mode sandbox."
        AgentSandboxMode.None -> "Antigravity skips its permission checks."
    }
    AgentKind.OpenCode -> when (this) {
        AgentSandboxMode.ReadOnly -> "OpenCode runs its plan agent and keeps edit tools restricted."
        AgentSandboxMode.WorkspaceWrite -> "OpenCode asks before running tools that change the workspace."
        AgentSandboxMode.None -> "OpenCode auto-approves tool use (yolo / --auto)."
    }
    AgentKind.Pi -> when (this) {
        AgentSandboxMode.ReadOnly -> "Pi has no native sandbox; Andy asks it to inspect only and write a plan."
        AgentSandboxMode.WorkspaceWrite -> "Pi runs with its default tools (read, write, edit, bash)."
        AgentSandboxMode.None -> "Pi runs unrestricted; there is no native permission UI to skip."
    }
    AgentKind.Hermes -> when (this) {
        AgentSandboxMode.ReadOnly -> "Hermes receives a read-only instruction and restricted toolsets."
        AgentSandboxMode.WorkspaceWrite -> "Hermes uses its standard toolsets and approval behavior."
        AgentSandboxMode.None -> "Hermes runs with --yolo; provider-side safeguards still apply."
    }
    AgentKind.OpenClaw -> when (this) {
        AgentSandboxMode.ReadOnly -> "OpenClaw receives a read-only instruction."
        AgentSandboxMode.WorkspaceWrite -> "OpenClaw keeps its native approval prompts."
        AgentSandboxMode.None -> "OpenClaw auto-approves where local mode allows; it does not silently bypass safeguards."
    }
    AgentKind.Goose -> when (this) {
        AgentSandboxMode.ReadOnly -> "Goose runs in chat mode: it can inspect and reply, but tools stay off."
        AgentSandboxMode.WorkspaceWrite -> "Goose asks before running tools that change the workspace."
        AgentSandboxMode.None -> "Goose auto-approves tool use (GOOSE_MODE=auto)."
    }
    AgentKind.Ollama, AgentKind.LMStudio, AgentKind.OpenRouter ->
        descriptionFor(AgentKind.OpenCode).replace("OpenCode", agent.label)
}

/**
 * The effort requested from a provider. Not every provider supports every value;
 * [AgentModelCatalog] exposes only the combinations documented for its CLI.
 */
enum class AgentReasoningEffort(val label: String, val cliValue: String) {
    None("none", "none"),
    Minimal("minimal", "minimal"),
    Low("low", "low"),
    Medium("medium", "medium"),
    High("high", "high"),
    ExtraHigh("extra high", "xhigh"),
    Max("max", "max"),
    Ultracode("ultracode", "ultracode"),
}

/** Claude Code aliases that accept the full effort dial Andy exposes. */
private val ClaudeCodeEfforts = listOf(
    AgentReasoningEffort.Low,
    AgentReasoningEffort.Medium,
    AgentReasoningEffort.High,
    AgentReasoningEffort.ExtraHigh,
    AgentReasoningEffort.Max,
    AgentReasoningEffort.Ultracode,
)

private val ClaudeCodeHaikuEfforts = listOf(
    AgentReasoningEffort.Low,
    AgentReasoningEffort.Medium,
    AgentReasoningEffort.High,
)

private val ClaudeCodeHaiku55Efforts = listOf(
    AgentReasoningEffort.Low,
    AgentReasoningEffort.Medium,
    AgentReasoningEffort.High,
    AgentReasoningEffort.ExtraHigh,
    AgentReasoningEffort.Max,
)

/** Codex's GPT-6 family rescales low→max for the CLI's fixed effort dial. */
private val CodexGpt6Efforts = listOf(
    AgentReasoningEffort.Low,
    AgentReasoningEffort.Medium,
    AgentReasoningEffort.High,
    AgentReasoningEffort.ExtraHigh,
    AgentReasoningEffort.Max,
)

/** Pi's `openai-codex` models expose the full thinking dial. */
private val PiCodexEfforts = listOf(
    AgentReasoningEffort.None,
    AgentReasoningEffort.Minimal,
    AgentReasoningEffort.Low,
    AgentReasoningEffort.Medium,
    AgentReasoningEffort.High,
    AgentReasoningEffort.ExtraHigh,
    AgentReasoningEffort.Max,
)

/** Cursor's Claude models accept low→max plus the fast tier. */
private val CursorClaudeEfforts = listOf(
    AgentReasoningEffort.Low,
    AgentReasoningEffort.Medium,
    AgentReasoningEffort.High,
    AgentReasoningEffort.ExtraHigh,
    AgentReasoningEffort.Max,
)

/** Primary Claude Code models shown before the "More models" submenu in Claude Code itself. */
const val ClaudeCodePrimaryModelCount = 6

data class AgentModelOption(
    /** Model identifier passed to the provider CLI, before any provider-specific variant syntax. */
    val id: String,
    val label: String,
    val efforts: List<AgentReasoningEffort>,
    val supportsFastMode: Boolean = false,
    /** True when the provider CLI only advertises a `*-fast` slug for this base model. */
    val fastRequired: Boolean = false,
    /**
     * Provider-specific effort suffix tokens when they differ from [AgentReasoningEffort.cliValue]
     * (for example Cursor's `extra-high` vs Codex's `xhigh`).
     */
    val effortTokens: Map<AgentReasoningEffort, String> = emptyMap(),
) {
    /** Preferred effort when the CLI requires a suffix and the user left effort unset. */
    fun preferredEffort(): AgentReasoningEffort? =
        efforts.firstOrNull { it == AgentReasoningEffort.High } ?: efforts.firstOrNull()

    fun effortToken(effort: AgentReasoningEffort): String =
        effortTokens[effort] ?: effort.cliValue
}

/**
 * Offline fallback catalog for providers that cannot list models, plus a safety net when a
 * probe fails. Live lists from [AgentRunService.providerModels] take precedence in the UI.
 */
object AgentModelCatalog {
    private var liveDiscovered: Map<AgentKind, List<AgentModelOption>> = emptyMap()

    /** Latest successful provider probes; used when composing CLI model ids. */
    fun discovered(): Map<AgentKind, List<AgentModelOption>> = liveDiscovered

    fun publishDiscovered(models: Map<AgentKind, List<AgentModelOption>>) {
        liveDiscovered = models
    }

    fun options(agent: AgentKind): List<AgentModelOption> = when (agent) {
        AgentKind.Codex -> listOf(
            AgentModelOption("gpt-6.3-astra", "GPT-6.3 Astra", CodexGpt6Efforts),
            AgentModelOption("gpt-6.2-sol", "GPT-6.2 Sol", CodexGpt6Efforts),
            AgentModelOption("gpt-6.1-terra", "GPT-6.1 Terra", CodexGpt6Efforts),
            AgentModelOption("gpt-6-luna", "GPT-6 Luna", CodexGpt6Efforts),
            AgentModelOption("gpt-6.2-astra", "GPT-6.2 Astra", CodexGpt6Efforts),
            AgentModelOption("gpt-6-astra", "GPT-6 Astra", CodexGpt6Efforts),
            AgentModelOption("gpt-6.1-sol", "GPT-6.1 Sol", CodexGpt6Efforts),
            AgentModelOption("gpt-6-sol", "GPT-6 Sol", CodexGpt6Efforts),
            AgentModelOption("gpt-5.6-sol", "GPT-5.6 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max)),
            AgentModelOption("gpt-5.6-terra", "GPT-5.6 Terra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gpt-5.6-luna", "GPT-5.6 Luna", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gpt-5.5", "GPT-5.5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh)),
            AgentModelOption("gpt-5.2-codex", "GPT-5.2-Codex", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh)),
        )
        AgentKind.ClaudeCode -> listOf(
            AgentModelOption("claude-opus-5-6", "Opus 5.6", ClaudeCodeEfforts),
            AgentModelOption("claude-opus-5-5", "Opus 5.5", ClaudeCodeEfforts),
            AgentModelOption("claude-sonnet-5-6", "Sonnet 5.6", ClaudeCodeEfforts),
            AgentModelOption("claude-sonnet-5-5", "Sonnet 5.5", ClaudeCodeEfforts),
            AgentModelOption("claude-fable-5-2", "Fable 5.2", ClaudeCodeEfforts),
            AgentModelOption("claude-haiku-5-5", "Haiku 5.5", ClaudeCodeHaiku55Efforts),
            AgentModelOption("claude-fable-5-1", "Fable 5.1", ClaudeCodeEfforts),
            AgentModelOption("claude-haiku-4-5", "Haiku 4.5", ClaudeCodeHaikuEfforts),
            AgentModelOption("claude-sonnet-5", "Sonnet 5", ClaudeCodeEfforts),
            AgentModelOption("claude-opus-5", "Opus 5", ClaudeCodeEfforts),
            AgentModelOption("claude-fable-5", "Fable 5", ClaudeCodeEfforts),
            AgentModelOption("claude-opus-4-8", "Opus 4.8", ClaudeCodeEfforts),
            AgentModelOption("claude-opus-4-7", "Opus 4.7", ClaudeCodeEfforts),
            AgentModelOption("claude-opus-4-6", "Opus 4.6", ClaudeCodeEfforts),
            AgentModelOption("claude-sonnet-4-6", "Sonnet 4.6", ClaudeCodeEfforts),
        )
        AgentKind.Cursor -> listOf(
            AgentModelOption("auto", "Auto", emptyList()),
            AgentModelOption("composer-2.5", "Composer 2.5", emptyList(), supportsFastMode = true),
            AgentModelOption("claude-opus-5-6", "Opus 5.6", CursorClaudeEfforts),
            AgentModelOption("claude-opus-5-5", "Opus 5.5", CursorClaudeEfforts, supportsFastMode = true),
            AgentModelOption("claude-sonnet-5-6", "Sonnet 5.6", CursorClaudeEfforts),
            AgentModelOption("claude-sonnet-5-5", "Sonnet 5.5", CursorClaudeEfforts),
            AgentModelOption("claude-fable-5-2", "Fable 5.2", CursorClaudeEfforts, supportsFastMode = true),
            AgentModelOption("claude-opus-5", "Opus 5", CursorClaudeEfforts, supportsFastMode = true),
            AgentModelOption("claude-fable-5-1", "Fable 5.1", CursorClaudeEfforts, supportsFastMode = true),
            AgentModelOption("claude-fable-5", "Fable 5", CursorClaudeEfforts, supportsFastMode = true),
            AgentModelOption("claude-sonnet-5", "Sonnet 5", CursorClaudeEfforts, supportsFastMode = true),
            AgentModelOption("claude-opus-4-8", "Opus 4.8", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh), supportsFastMode = true),
            AgentModelOption("gpt-6.3-astra", "GPT-6.3 Astra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-6.2-sol", "GPT-6.2 Sol", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-6.2-astra", "GPT-6.2 Astra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-6.1-sol", "GPT-6.1 Sol", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-6.1-terra", "GPT-6.1 Terra", listOf(AgentReasoningEffort.None, AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-6-luna", "GPT-6 Luna", listOf(AgentReasoningEffort.None, AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-6-sol", "GPT-6 Sol", listOf(AgentReasoningEffort.None, AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-6-astra", "GPT-6 Astra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh, AgentReasoningEffort.Max), supportsFastMode = true),
            AgentModelOption("gpt-5.6-sol", "GPT-5.6 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh), supportsFastMode = true),
            AgentModelOption("gpt-5.6-terra", "GPT-5.6 Terra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh), supportsFastMode = true),
            AgentModelOption("gpt-5.6-luna", "GPT-5.6 Luna", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High, AgentReasoningEffort.ExtraHigh), supportsFastMode = true),
            AgentModelOption("gemini-3.8-flash", "Gemini 3.8 Flash", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gemini-3.7-flash", "Gemini 3.7 Flash", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gemini-3.1-pro", "Gemini 3.1 Pro", emptyList()),
            AgentModelOption("cursor-grok-4.7", "Grok 4.7", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High), supportsFastMode = true),
            AgentModelOption("cursor-grok-4.6", "Grok 4.6", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High), supportsFastMode = true),
            AgentModelOption("cursor-grok-4.5", "Grok 4.5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High), supportsFastMode = true),
        )
        AgentKind.Antigravity -> listOf(
            AgentModelOption("gemini-3.8-flash", "Gemini 3.8 Flash", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gemini-3.7-flash", "Gemini 3.7 Flash", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gemini-3.6-flash", "Gemini 3.6 Flash", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gemini-3.5-flash", "Gemini 3.5 Flash", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("gemini-3.1-pro", "Gemini 3.1 Pro", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.High)),
            AgentModelOption("claude-opus-5-5", "Claude Opus 5.5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("claude-sonnet-5-5", "Claude Sonnet 5.5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("claude-sonnet-4-6", "Claude Sonnet 4.6", emptyList()),
            AgentModelOption("claude-opus-4-6-thinking", "Claude Opus 4.6", emptyList()),
            AgentModelOption("gpt-oss-120b", "GPT-OSS 120B", listOf(AgentReasoningEffort.Medium)),
        )
        AgentKind.OpenCode -> listOf(
            AgentModelOption("opencode/gpt-5.4-mini", "GPT-5.4 Mini (Zen)", emptyList()),
            AgentModelOption("anthropic/claude-opus-5-6", "Claude Opus 5.6", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-sonnet-5-6", "Claude Sonnet 5.6", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-opus-5-5", "Claude Opus 5.5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-sonnet-5-5", "Claude Sonnet 5.5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-fable-5-2", "Claude Fable 5.2", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-haiku-5-5", "Claude Haiku 5.5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-fable-5-1", "Claude Fable 5.1", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-sonnet-5", "Claude Sonnet 5", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-opus-4-8", "Claude Opus 4.8", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.3-astra", "GPT-6.3 Astra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.2-sol", "GPT-6.2 Sol", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.2-astra", "GPT-6.2 Astra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.1-terra", "GPT-6.1 Terra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.1-sol", "GPT-6.1 Sol", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6-luna", "GPT-6 Luna", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6-sol", "GPT-6 Sol", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6-astra", "GPT-6 Astra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-5.6-sol", "GPT-5.6 Sol", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-5.6-terra", "GPT-5.6 Terra", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-5.6-luna", "GPT-5.6 Luna", listOf(AgentReasoningEffort.Low, AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-5.5", "GPT-5.5", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("google/gemini-3.1-pro", "Gemini 3.1 Pro", emptyList()),
        )
        AgentKind.Pi -> listOf(
            AgentModelOption("openai-codex/gpt-6.3-astra", "GPT-6.3 Astra (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-6.2-sol", "GPT-6.2 Sol (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-6.2-astra", "GPT-6.2 Astra (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-6.1-terra", "GPT-6.1 Terra (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-6.1-sol", "GPT-6.1 Sol (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-6-astra", "GPT-6 Astra (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-6-sol", "GPT-6 Sol (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-6-luna", "GPT-6 Luna (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-5.6-sol", "GPT-5.6 Sol (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-5.6-terra", "GPT-5.6 Terra (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-5.6-luna", "GPT-5.6 Luna (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-5.5", "GPT-5.5 (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-5.4", "GPT-5.4 (openai-codex)", PiCodexEfforts),
            AgentModelOption("openai-codex/gpt-5.4-mini", "GPT-5.4 Mini (openai-codex)", PiCodexEfforts),
            AgentModelOption("anthropic/claude-opus-5-6", "Claude Opus 5.6", PiCodexEfforts),
            AgentModelOption("anthropic/claude-sonnet-5-6", "Claude Sonnet 5.6", PiCodexEfforts),
            AgentModelOption("anthropic/claude-sonnet-5-5", "Claude Sonnet 5.5", PiCodexEfforts),
            AgentModelOption("anthropic/claude-fable-5-2", "Claude Fable 5.2", PiCodexEfforts),
            AgentModelOption("anthropic/claude-haiku-5-5", "Claude Haiku 5.5", PiCodexEfforts),
            AgentModelOption(
                "anthropic/claude-sonnet-4-5",
                "Claude Sonnet 4.5",
                PiCodexEfforts,
            ),
            AgentModelOption("google/gemini-2.5-pro", "Gemini 2.5 Pro", emptyList()),
        )
        AgentKind.Hermes -> listOf(
            AgentModelOption("anthropic/claude-opus-5-6", "Claude Opus 5.6", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-sonnet-5-6", "Claude Sonnet 5.6", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-fable-5-2", "Claude Fable 5.2", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-haiku-5-5", "Claude Haiku 5.5", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-sonnet-5-5", "Claude Sonnet 5.5", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-opus-5-5", "Claude Opus 5.5", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-sonnet-5", "Claude Sonnet 5", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-sonnet-4", "Claude Sonnet 4", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.3-astra", "GPT-6.3 Astra", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.2-sol", "GPT-6.2 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.2-astra", "GPT-6.2 Astra", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.1-terra", "GPT-6.1 Terra", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.1-sol", "GPT-6.1 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6-luna", "GPT-6 Luna", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6-sol", "GPT-6 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6-astra", "GPT-6 Astra", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-5.6-sol", "GPT-5.6 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-5.5", "GPT-5.5", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
        )
        AgentKind.OpenClaw -> listOf(
            AgentModelOption("openai/gpt-6.3-astra", "GPT-6.3 Astra", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.2-sol", "GPT-6.2 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6.1-terra", "GPT-6.1 Terra", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-6-luna", "GPT-6 Luna", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("openai/gpt-5.6-sol", "GPT-5.6 Sol", listOf(AgentReasoningEffort.Medium, AgentReasoningEffort.High)),
            AgentModelOption("anthropic/claude-opus-5-6", "Claude Opus 5.6", emptyList()),
            AgentModelOption("anthropic/claude-sonnet-5-6", "Claude Sonnet 5.6", emptyList()),
            AgentModelOption("anthropic/claude-sonnet-4-6", "Claude Sonnet 4.6", emptyList()),
        )
        AgentKind.Goose -> listOf(
            AgentModelOption("anthropic/claude-opus-5-6", "Claude Opus 5.6", emptyList()),
            AgentModelOption("anthropic/claude-sonnet-5-6", "Claude Sonnet 5.6", emptyList()),
            AgentModelOption("anthropic/claude-fable-5-2", "Claude Fable 5.2", emptyList()),
            AgentModelOption("anthropic/claude-haiku-5-5", "Claude Haiku 5.5", emptyList()),
            AgentModelOption("anthropic/claude-sonnet-5-5", "Claude Sonnet 5.5", emptyList()),
            AgentModelOption("anthropic/claude-opus-5-5", "Claude Opus 5.5", emptyList()),
            AgentModelOption("anthropic/claude-sonnet-4-5", "Claude Sonnet 4.5", emptyList()),
            AgentModelOption("anthropic/claude-opus-4-6", "Claude Opus 4.6", emptyList()),
            AgentModelOption("openai/gpt-6.3-astra", "GPT-6.3 Astra", emptyList()),
            AgentModelOption("openai/gpt-6.2-sol", "GPT-6.2 Sol", emptyList()),
            AgentModelOption("openai/gpt-6.1-terra", "GPT-6.1 Terra", emptyList()),
            AgentModelOption("openai/gpt-6.1-sol", "GPT-6.1 Sol", emptyList()),
            AgentModelOption("openai/gpt-6-luna", "GPT-6 Luna", emptyList()),
            AgentModelOption("openai/gpt-6-astra", "GPT-6 Astra", emptyList()),
            AgentModelOption("openai/gpt-5.4", "GPT-5.4", emptyList()),
            AgentModelOption("google/gemini-2.5-pro", "Gemini 2.5 Pro", emptyList()),
        )
        AgentKind.Ollama, AgentKind.LMStudio, AgentKind.OpenRouter -> emptyList()
    }

    fun options(agent: AgentKind, discovered: Map<AgentKind, List<AgentModelOption>>): List<AgentModelOption> =
        discovered[agent]?.takeIf { it.isNotEmpty() } ?: options(agent)

    fun option(agent: AgentKind, id: String?, discovered: Map<AgentKind, List<AgentModelOption>> = emptyMap()): AgentModelOption? =
        id?.let { modelId ->
            val normalized = normalizeModelId(agent, modelId)
            options(agent, discovered).firstOrNull { it.id == normalized }
                ?: options(agent).firstOrNull { it.id == normalized }
        }
}

/** Normalize persisted catalog labels / full variants to the base model id Andy stores. */
internal fun normalizeModelId(agent: AgentKind, selected: String): String = when (agent) {
    AgentKind.ClaudeCode -> claudeModelBaseId(selected)
    AgentKind.Cursor -> cursorModelBaseId(selected)
    AgentKind.Antigravity -> antigravityModelBaseId(selected)
    else -> selected
}

/**
 * Map legacy Claude Code alias ids and display labels to the versioned model ids Andy stores.
 * Aliases still work when passed directly to the CLI; normalization keeps catalog lookups stable.
 */
internal fun claudeModelBaseId(selected: String): String = when (selected) {
    "Opus", "opus" -> "claude-opus-5-6"
    "Sonnet", "sonnet" -> "claude-sonnet-5-6"
    "Haiku", "haiku" -> "claude-haiku-5-5"
    "Fable", "fable" -> "claude-fable-5-2"
    "Opus 5.6", "claude-opus-5-6" -> "claude-opus-5-6"
    "Opus 5.5", "claude-opus-5-5" -> "claude-opus-5-5"
    "Sonnet 5.6", "claude-sonnet-5-6" -> "claude-sonnet-5-6"
    "Sonnet 5.5", "claude-sonnet-5-5" -> "claude-sonnet-5-5"
    "Fable 5.2", "claude-fable-5-2" -> "claude-fable-5-2"
    "Fable 5.1", "claude-fable-5-1" -> "claude-fable-5-1"
    "Haiku 5.5", "claude-haiku-5-5" -> "claude-haiku-5-5"
    "Opus 5", "claude-opus-5" -> "claude-opus-5"
    "Sonnet 5", "claude-sonnet-5" -> "claude-sonnet-5"
    "Haiku 4.5", "claude-haiku-4-5", "claude-haiku-4-5-20251001" -> "claude-haiku-4-5"
    "Fable 5", "claude-fable-5" -> "claude-fable-5"
    "Opus 4.8", "claude-opus-4-8" -> "claude-opus-4-8"
    "Opus 4.7", "claude-opus-4-7" -> "claude-opus-4-7"
    "Opus 4.6", "claude-opus-4-6" -> "claude-opus-4-6"
    "Sonnet 4.6", "claude-sonnet-4-6" -> "claude-sonnet-4-6"
    else -> selected
}

/**
 * Cursor CLI model IDs are kebab-case slugs (`cursor-grok-4.5-high-fast`), not display names.
 * Map legacy catalog labels so persisted tasks/defaults still resolve.
 */
internal fun cursorModelBaseId(selected: String): String = when (selected) {
    "Auto", "auto" -> "auto"
    "Composer 2.5", "composer-2.5" -> "composer-2.5"
    "Opus 5.6", "claude-opus-5-6" -> "claude-opus-5-6"
    "Opus 5.5", "claude-opus-5-5" -> "claude-opus-5-5"
    "Sonnet 5.6", "claude-sonnet-5-6" -> "claude-sonnet-5-6"
    "Sonnet 5.5", "claude-sonnet-5-5" -> "claude-sonnet-5-5"
    "Fable 5.2", "claude-fable-5-2" -> "claude-fable-5-2"
    "Opus 5", "claude-opus-5" -> "claude-opus-5"
    "Fable 5.1", "claude-fable-5-1" -> "claude-fable-5-1"
    "Fable 5", "claude-fable-5" -> "claude-fable-5"
    "Sonnet 5", "claude-sonnet-5" -> "claude-sonnet-5"
    "Opus 4.8", "claude-opus-4-8" -> "claude-opus-4-8"
    "GPT-6.3 Astra", "gpt-6.3-astra" -> "gpt-6.3-astra"
    "GPT-6.2 Sol", "gpt-6.2-sol" -> "gpt-6.2-sol"
    "GPT-6.2 Astra", "gpt-6.2-astra" -> "gpt-6.2-astra"
    "GPT-6.1 Sol", "gpt-6.1-sol" -> "gpt-6.1-sol"
    "GPT-6.1 Terra", "gpt-6.1-terra" -> "gpt-6.1-terra"
    "GPT-6 Luna", "gpt-6-luna" -> "gpt-6-luna"
    "GPT-6 Sol", "gpt-6-sol" -> "gpt-6-sol"
    "GPT-6 Astra", "gpt-6-astra" -> "gpt-6-astra"
    "GPT-5.6 Sol", "gpt-5.6-sol" -> "gpt-5.6-sol"
    "GPT-5.6 Terra", "gpt-5.6-terra" -> "gpt-5.6-terra"
    "GPT-5.6 Luna", "gpt-5.6-luna" -> "gpt-5.6-luna"
    "Gemini 3.8 Flash", "gemini-3.8-flash" -> "gemini-3.8-flash"
    "Gemini 3.7 Flash", "gemini-3.7-flash" -> "gemini-3.7-flash"
    "Gemini 3.1 Pro", "gemini-3.1-pro" -> "gemini-3.1-pro"
    "Grok 4.7", "cursor-grok-4.7" -> "cursor-grok-4.7"
    "Grok 4.6", "cursor-grok-4.6" -> "cursor-grok-4.6"
    "Grok 4.5", "cursor-grok-4.5" -> "cursor-grok-4.5"
    else -> stripProviderModelVariant(selected).baseId
}

/** Map legacy Antigravity display names and full effort slugs to the base id Andy stores. */
internal fun antigravityModelBaseId(selected: String): String = when (selected) {
    "Gemini 3.8 Flash", "gemini-3.8-flash" -> "gemini-3.8-flash"
    "Gemini 3.7 Flash", "gemini-3.7-flash" -> "gemini-3.7-flash"
    "Gemini 3.6 Flash", "gemini-3.6-flash" -> "gemini-3.6-flash"
    "Gemini 3.5 Flash", "gemini-3.5-flash" -> "gemini-3.5-flash"
    "Gemini 3.1 Pro", "gemini-3.1-pro" -> "gemini-3.1-pro"
    "Claude Opus 5.5", "claude-opus-5-5" -> "claude-opus-5-5"
    "Claude Sonnet 5.5", "claude-sonnet-5-5" -> "claude-sonnet-5-5"
    "Claude Sonnet 4.6", "claude-sonnet-4-6" -> "claude-sonnet-4-6"
    "Claude Opus 4.6", "claude-opus-4-6", "claude-opus-4-6-thinking" -> "claude-opus-4-6-thinking"
    "GPT-OSS 120B", "gpt-oss-120b" -> "gpt-oss-120b"
    else -> stripProviderModelVariant(selected).baseId
}

/**
 * Unified live badge and task lifecycle status.
 *
 * Queued (pre-launch) tasks have [AgentTask.status] null — derive from [AgentTask.isQueued].
 * Recovery/pre-run edge cases use [AgentTask.stoppedByUser], [AgentTask.resumable],
 * and [AgentTask.interrupted] rather than extra enum values.
 */
enum class AgentStatus {
    /** Agent actively running (green). */
    Working,
    /** Paused mid-task, needs input/approval to continue (rust/amber). */
    Blocked,
    /** Turn finished, your move — stable until the next message (cyan). */
    Done,
    /** Crashed / non-zero exit / failed (red). */
    Error,
}

/** Result of mapping a legacy persisted status string to the unified model. */
data class LegacyStatusMigration(
    val status: AgentStatus?,
    val stoppedByUser: Boolean = false,
    val resumable: Boolean = false,
    val interrupted: Boolean = false,
)

/** Maps legacy persisted task status names to the unified model. */
fun migrateLegacyTaskStatus(legacy: String): LegacyStatusMigration = when (legacy) {
    "Queued" -> LegacyStatusMigration(null)
    "Running" -> LegacyStatusMigration(AgentStatus.Working)
    "WaitingForInput" -> LegacyStatusMigration(AgentStatus.Blocked)
    "Completed" -> LegacyStatusMigration(AgentStatus.Done)
    "Failed" -> LegacyStatusMigration(AgentStatus.Error)
    "Stopped" -> LegacyStatusMigration(AgentStatus.Done, stoppedByUser = true)
    "Paused" -> LegacyStatusMigration(AgentStatus.Done, resumable = true)
    "Unknown" -> LegacyStatusMigration(AgentStatus.Error, interrupted = true)
    else -> LegacyStatusMigration(null)
}

/** A follow-up held until the agent's current response completes. */
data class AgentQueuedFollowUp(
    val text: String,
    val imagePaths: List<String> = emptyList(),
    val skills: List<AgentSkill> = emptyList(),
    /** Managed evidence bundle ids (§4) attached to this follow-up, if any. */
    val contextBundleIds: List<String> = emptyList(),
    /** Managed text attachments for this follow-up (descriptors only; never bodies). */
    val attachments: List<AgentAttachment> = emptyList(),
    /** Where this follow-up's contextual action was triggered from, if any. */
    val provenance: AgentContextualProvenance? = null,
)

/** One selectable answer supplied by an agent when it needs a product decision. */
data class AgentUserInputOption(
    val label: String,
    val description: String = "",
)

/** A concise question rendered by Andy as choices plus, when allowed, a freeform answer. */
data class AgentUserInputQuestion(
    val id: String,
    val header: String = "",
    val question: String,
    val options: List<AgentUserInputOption>,
    /**
     * Whether the card offers an "Other" freeform answer. Closed schemas (an enum with no
     * companion field) disable it so an answer can never violate the provider's request.
     */
    val allowFreeform: Boolean = true,
    /** Lets the user pick more than one option; answers are joined with newlines. */
    val multiSelect: Boolean = false,
)

enum class AgentUserInputOrigin {
    Artifact,
    AcpPermission,
    /** ACP form elicitation, e.g. OpenCode's built-in `question` tool. */
    AcpElicitation,
}

/** A persisted decision checkpoint emitted by a provider-neutral agent protocol. */
data class AgentUserInputRequest(
    val id: String,
    val questions: List<AgentUserInputQuestion>,
    val origin: AgentUserInputOrigin = AgentUserInputOrigin.Artifact,
)

data class AgentTask(
    val id: String,
    val title: String,
    val prompt: String,
    val agent: AgentKind,
    /** OpenCode / Pi / Goose when [agent] is Ollama or LM Studio. */
    val localRuntime: LocalAgentRuntime? = null,
    val projectId: String? = null,
    /** Directory the agent process runs in (the worktree path when isolated), if it has project context. */
    val cwd: String? = null,
    /** The project/repo directory the task was created against, if it has project context. */
    val originDir: String? = null,
    val useWorktree: Boolean = false,
    val worktreePath: String? = null,
    val branchName: String? = null,
    val attachAndyMcp: Boolean = false,
    val autonomy: AgentAutonomy = AgentAutonomy.Standard,
    /** Explicit provider sandbox/permission choice. Null preserves the legacy mapping from [autonomy]. */
    val sandboxMode: AgentSandboxMode? = null,
    /** Ask the provider to inspect and propose work without making changes. */
    val planMode: Boolean = false,
    /** ACP-lane only: surface every tool call (including reads) for approval instead of auto-allowing it. */
    val confirmToolCalls: Boolean = false,
    /** Final response from a successful plan-mode run, retained for project workflow handoff. */
    val completedPlanText: String? = null,
    /** A fresh-provider continuation used only when that provider cannot resume its prior session. */
    val continuationPrompt: String? = null,
    /** Null keeps the provider's own default model. */
    val model: String? = null,
    /** Null keeps the provider's own default reasoning level. */
    val reasoningEffort: AgentReasoningEffort? = null,
    /** Cursor-only: request the provider's Fast variant when it has one. */
    val fastMode: Boolean = false,
    /** OpenClaw-only: start in an Andy-scoped session instead of the shared default main session. */
    val openClawNewSession: Boolean = true,
    /** Local images supplied with the original task prompt. */
    val imagePaths: List<String> = emptyList(),
    /** Managed text attachments for the original prompt (descriptors only; never bodies). */
    val attachments: List<AgentAttachment> = emptyList(),
    /** Local skills selected while composing the original prompt. */
    val skills: List<AgentSkill> = emptyList(),
    /** Known remote hosts referenced via `#host` in the original prompt. */
    val hostHints: List<KnownHost> = emptyList(),
    /** A durable objective Andy keeps alongside the provider session. */
    val goal: String? = null,
    /** Follow-ups to send in order after this task's current successful run completes. */
    val queuedFollowUps: List<AgentQueuedFollowUp> = emptyList(),
    /** An explicit decision checkpoint that must be answered before this task can continue. */
    val userInputRequest: AgentUserInputRequest? = null,
    val maxBudgetUsd: Double? = null,
    /** Git tree hash snapshotting the full working tree when the task began; changes are diffed against it. */
    val changeBaselineTree: String? = null,
    /** Immutable repository changes captured when this chat last finished. */
    val completedChanges: AgentThreadChangeSnapshot? = null,
    /** Null while pre-launch ([isQueued]); otherwise the source of truth for badge + notifications. */
    val status: AgentStatus? = null,
    /** User explicitly stopped the run; [status] is [AgentStatus.Done]. */
    val stoppedByUser: Boolean = false,
    /** Idle at prompt when the app quit; [status] is [AgentStatus.Done] and session can resume. */
    val resumable: Boolean = false,
    /** Was active when the app restarted and the process is gone; [status] is [AgentStatus.Error]. */
    val interrupted: Boolean = false,
    /**
     * True when [status] was set from a high-confidence source (hook, file protocol,
     * process exit, question artifact). OS notifications fire only on confident transitions.
     */
    val statusConfident: Boolean = false,
    val vendorSessionId: String? = null,
    /** ACP session ids are a different namespace from vendor CLI session ids. */
    val acpSessionId: String? = null,
    /** Last ACP prompt stop reason, retained for diagnostics and recovery. */
    val stopReason: String? = null,
    /** Bounded, persisted recovery state for a lost ACP provider stream. */
    val connectionRecovery: AgentConnectionRecovery? = null,
    /** Transport lane is fixed at creation (provider default / settings); not switched live. */
    val lane: AgentLaneKind = AgentLaneKind.Terminal,
    val createdAtMillis: Long,
    val startedAtMillis: Long? = null,
    val finishedAtMillis: Long? = null,
    val exitCode: Int? = null,
    val errorMessage: String? = null,
    val totalCostUsd: Double? = null,
    /** Whether [totalCostUsd] is estimated from published token rates rather than reported by the provider. */
    val costIsEstimated: Boolean = false,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    /** Tokens currently retained in the agent's active context window, when the provider reports it. */
    val contextTokens: Long? = null,
    /** Maximum active-context capacity reported by the provider for this chat. */
    val contextWindowTokens: Long? = null,
    /** True after an agent finishes until the chat is opened (or marked read). */
    val unread: Boolean = false,
    /** Hidden from the default chat list until unarchived. */
    val archived: Boolean = false,
    /** True when automatic retention reduced this task's transcript directory to archive.zip. */
    val transcriptCompressed: Boolean = false,
    /** True only for the run that created and may remove [worktreePath]. */
    val ownsWorktree: Boolean = false,
    /** Task id whose worktree branch this task's worktree was forked from. Null for root worktrees and non-worktree tasks. */
    val parentWorktreeTaskId: String? = null,
    /** Chat this side-chat pane was opened from. Independent of worktree parentage. */
    val parentChatTaskId: String? = null,
    /**
     * When true, Andy enqueues a follow-up into [parentChatTaskId] when this task
     * reaches a terminal status (Done/Error). Used by swarm leads so they can stop
     * between workers instead of polling.
     */
    val notifyParentOnCompletion: Boolean = false,
    /** Optional typed project task that launched this raw agent session. */
    val workflowTaskId: String? = null,
    val workflowStage: ProjectWorkflowStage? = null,
    val workflowAttempt: Int? = null,
    /** Most recent follow-up prompt sent to the task (null when only initial prompt exists). */
    val latestPrompt: String? = null,
    /** Final provider response for non-plan workflow stages and completed chats. */
    val completedResultText: String? = null,
    /** Managed evidence bundle ids (§4) attached to this task, if any. Never arbitrary paths. */
    val contextBundleIds: List<String> = emptyList(),
    /** Where this task's contextual action was triggered from, if launched from one. */
    val provenance: AgentContextualProvenance? = null,
    /** Automation that spawned or follows this chat, if any. */
    val automationId: String? = null,
    /** When true, OS/sound notifications skip Done (Failed runs only). */
    val automationNotifyFailedOnly: Boolean = false,
    /** When true, skip OS/sound notifications (Stop when evaluator follow-up). */
    val automationSuppressOsNotify: Boolean = false,
    /**
     * Desktop-only: prompt text pointing at [contextBundleIds] after they were copied into this
     * task's local evidence directory. Recomputed at each launch/resume, so it does not need to
     * survive a restart — null simply omits the hint until the next materialization.
     */
    val evidenceLocalPathsHint: String? = null,
    /**
     * Ephemeral chat: never written to the agent store, artifacts live in a disposable temp
     * directory, and it is hidden from every surface outside this desktop session. Fixed at
     * creation — "keep chat" promotes by clearing this, nothing ever sets it.
     */
    val temporary: Boolean = false,
) {
    /** True only before launch — both [status] and [startedAtMillis] are still unset. */
    val isQueued: Boolean get() = status == null && startedAtMillis == null
    val isActive: Boolean get() = status == AgentStatus.Working || status == AgentStatus.Blocked
    val needsInput: Boolean get() = status == AgentStatus.Blocked || userInputRequest != null
    val notificationTitle: String
        get() {
            val text = latestPrompt?.takeIf { it.isNotBlank() } ?: return title
            val flat = text.replace('\n', ' ').trim()
            return if (flat.length <= 60) flat else flat.take(59) + "…"
        }
}

/** A provider-reported account limit window. Percentages are absent when a CLI only reports its reset time. */
data class AgentQuotaWindow(
    val label: String,
    val remainingFraction: Float? = null,
    val resetAtMillis: Long? = null,
    val detail: String? = null,
)

enum class AgentQuotaSource(val label: String) {
    ProviderQuery("account query"),
    ProviderEvent("agent event"),
}

/** Explicit consent for provider-specific local account sources. All sensitive sources default off. */
data class AgentQuotaAccess(
    val claudeAccountAccess: Boolean = false,
    val cursorAccountAccess: Boolean = false,
    val antigravityAccountAccess: Boolean = false,
) {
    fun allows(agent: AgentKind): Boolean = when (agent) {
        AgentKind.Codex -> true
        AgentKind.ClaudeCode -> claudeAccountAccess
        AgentKind.Cursor -> cursorAccountAccess
        AgentKind.Antigravity -> antigravityAccountAccess
        // Multi-provider auth; no stable quota probe yet.
        AgentKind.OpenCode, AgentKind.Pi, AgentKind.Hermes, AgentKind.OpenClaw, AgentKind.Goose,
        AgentKind.Ollama, AgentKind.LMStudio -> false
        // Key presence is consent; quota comes from GET /api/v1/key.
        AgentKind.OpenRouter -> true
    }

    fun withAccess(agent: AgentKind, enabled: Boolean): AgentQuotaAccess = when (agent) {
        AgentKind.Codex, AgentKind.OpenCode, AgentKind.Pi, AgentKind.Hermes, AgentKind.OpenClaw, AgentKind.Goose,
        AgentKind.Ollama, AgentKind.LMStudio, AgentKind.OpenRouter -> this
        AgentKind.ClaudeCode -> copy(claudeAccountAccess = enabled)
        AgentKind.Cursor -> copy(cursorAccountAccess = enabled)
        AgentKind.Antigravity -> copy(antigravityAccountAccess = enabled)
    }
}

/** The newest live quota data seen from each provider while Andy is running. */
data class AgentProviderQuota(
    val windows: List<AgentQuotaWindow>,
    val updatedAtMillis: Long,
    val source: AgentQuotaSource = AgentQuotaSource.ProviderEvent,
    val accountLabel: String? = null,
    val lifetimeTokens: Long? = null,
    /** Provider-reported daily token buckets, oldest to newest, when that account API exposes them. */
    val providerTokenDays: List<Long> = emptyList(),
)

/** Local activity summary used alongside a provider's live account limits. */
data class AgentUsageOverview(
    val runsLast24Hours: Int,
    val runsLast30Days: Int,
    val tokensLast24Hours: Long,
    val tokensLast30Days: Long,
    val costLast24Hours: Double,
    val costLast30Days: Double,
    val topModel: String?,
    /** Seven oldest-to-newest daily token totals, for the compact activity histogram. */
    val tokenDays: List<Long>,
)

fun agentUsageOverview(tasks: List<AgentTask>, agent: AgentKind, nowMillis: Long): AgentUsageOverview {
    val providerTasks = tasks.filter { it.agent == agent }
    val day = 24L * 60L * 60L * 1000L
    fun tokens(task: AgentTask): Long = (task.inputTokens ?: 0L) + (task.outputTokens ?: 0L)
    fun cost(task: AgentTask): Double = task.totalCostUsd ?: 0.0
    fun inWindow(windowMillis: Long): List<AgentTask> = providerTasks.filter { it.createdAtMillis >= nowMillis - windowMillis }
    val last24 = inWindow(day)
    val last30 = inWindow(day * 30)
    val topModel = last30
        .groupingBy { it.model ?: "provider default" }
        .eachCount()
        .maxByOrNull { it.value }
        ?.key
    return AgentUsageOverview(
        runsLast24Hours = last24.size,
        runsLast30Days = last30.size,
        tokensLast24Hours = last24.sumOf(::tokens),
        tokensLast30Days = last30.sumOf(::tokens),
        costLast24Hours = last24.sumOf(::cost),
        costLast30Days = last30.sumOf(::cost),
        topModel = topModel,
        tokenDays = (6 downTo 0).map { offset ->
            val end = nowMillis - offset * day
            providerTasks.filter { it.createdAtMillis in (end - day) until end }.sumOf(::tokens)
        },
    )
}

data class AgentTaskDraft(
    val title: String,
    val prompt: String,
    val agent: AgentKind,
    /** OpenCode / Pi / Goose when [agent] is Ollama or LM Studio. */
    val localRuntime: LocalAgentRuntime? = null,
    val projectId: String?,
    val directory: String? = null,
    val useWorktree: Boolean = false,
    val attachAndyMcp: Boolean = false,
    val autonomy: AgentAutonomy = AgentAutonomy.Standard,
    val sandboxMode: AgentSandboxMode? = null,
    val planMode: Boolean = false,
    val confirmToolCalls: Boolean = false,
    val model: String? = null,
    val reasoningEffort: AgentReasoningEffort? = null,
    val fastMode: Boolean = false,
    val openClawNewSession: Boolean = true,
    val imagePaths: List<String> = emptyList(),
    /** Managed text attachments staged for launch (descriptors only; never bodies). */
    val attachments: List<AgentAttachment> = emptyList(),
    val skills: List<AgentSkill> = emptyList(),
    val goal: String? = null,
    val maxBudgetUsd: Double? = null,
    /** Reuse an existing workflow worktree instead of creating a new one. */
    val existingWorktreePath: String? = null,
    val existingBranchName: String? = null,
    /** When set (and useWorktree = true), the new worktree forks from this task's branch instead of originDir's current HEAD. */
    val baseWorktreeTaskId: String? = null,
    /**
     * Git ref (branch name) the new worktree forks from when [baseWorktreeTaskId] is unset.
     * Null keeps originDir's current HEAD. Lets a chat build on a branch the user picked without
     * having to check that branch out in the main working tree first.
     */
    val baseRef: String? = null,
    /** Chat this draft is a side chat of, if launched from a dock Chat pane. */
    val parentChatTaskId: String? = null,
    /**
     * When true, Andy notifies [parentChatTaskId] via queued follow-up when this
     * task reaches Done/Error. See [AgentTask.notifyParentOnCompletion].
     */
    val notifyParentOnCompletion: Boolean = false,
    val workflowTaskId: String? = null,
    val workflowStage: ProjectWorkflowStage? = null,
    val workflowAttempt: Int? = null,
    /** Managed evidence bundle ids (§4) to attach to the launched task, if any. */
    val contextBundleIds: List<String> = emptyList(),
    /** Where this task's contextual action was triggered from, if launched from one. */
    val provenance: AgentContextualProvenance? = null,
    /** Optional explicit lane override used by tests and rollout controls. */
    val lane: AgentLaneKind? = null,
    /**
     * Vendor thread/session id to resume instead of starting a fresh conversation.
     * When set, [createAndStart] launches the provider's resume command.
     */
    val vendorSessionId: String? = null,
    val automationId: String? = null,
    val automationNotifyFailedOnly: Boolean = false,
    val automationSuppressOsNotify: Boolean = false,
    /** Launch as an ephemeral chat. See [AgentTask.temporary]. */
    val temporary: Boolean = false,
)

/** A lightweight candidate for the composer's "base on" picker. */
data class WorktreeBaseOption(
    val taskId: String,
    val title: String,
    val branch: String,
    val path: String,
)

/** Local branch listed for the new-chat composer branch popup. */
data class GitBranchInfo(
    val name: String,
    val isCurrent: Boolean,
)

/**
 * Working-tree dirty summary for the composer branch chip / popup.
 * [additions]/[deletions] come from `git diff --numstat HEAD` (tracked changes only);
 * [dirtyFileCount] includes untracked paths from `git status --porcelain`.
 */
data class WorkingTreeStatus(
    val branch: String?,
    val dirtyFileCount: Int,
    val additions: Int,
    val deletions: Int,
) {
    val isDirty: Boolean get() = dirtyFileCount > 0
}

/** One node in the reconciled worktree tree for a repo. */
data class WorktreeNode(
    val path: String,
    val branch: String?,
    val isMain: Boolean,
    val taskId: String?,
    val taskTitle: String?,
    val parentTaskId: String?,
    val tracked: Boolean,
)

/** Outcome of a delete attempt that may be blocked by child worktrees. */
sealed interface WorktreeDeleteOutcome {
    data object Deleted : WorktreeDeleteOutcome
    data class BlockedByChildren(val children: List<WorktreeBaseOption>) : WorktreeDeleteOutcome
}

/** Outcome of applying a worktree branch into a target working tree. */
sealed interface WorktreeMergeOutcome {
    /** Changes applied; HEAD unchanged. */
    data object Applied : WorktreeMergeOutcome
    /**
     * Merge stopped with conflicts; conflict markers remain in the target dir.
     * Caller must leave them for the user or call abort.
     */
    data class Conflicts(val detail: String) : WorktreeMergeOutcome
    /** Failed without leaving a merge in progress. */
    data class Failed(val detail: String) : WorktreeMergeOutcome
}

/** Last-used launch settings, stored independently for each provider. */
data class AgentProviderDefaults(
    val model: String? = null,
    val reasoningEffort: AgentReasoningEffort? = null,
    val fastMode: Boolean = false,
    val openClawNewSession: Boolean = true,
    val autonomy: AgentAutonomy = AgentAutonomy.Standard,
    val sandboxMode: AgentSandboxMode? = null,
    /**
     * Retained for store round-trip only. New chats never restore this — plan mode is
     * opt-in per chat, not a sticky provider default like model/effort.
     */
    val planMode: Boolean = false,
    val confirmToolCalls: Boolean = false,
    val useWorktree: Boolean = false,
    val attachAndyMcp: Boolean = false,
    val maxBudgetUsd: Double? = null,
    /** Explicit provider preference; null keeps the provider's ACP-capable default. */
    val lane: AgentLaneKind? = null,
    /** OpenCode / Pi / Goose when this defaults record is for Ollama or LM Studio. */
    val localRuntime: LocalAgentRuntime? = null,
)

/** A locally installed agent skill that can be attached to a follow-up prompt. */
data class AgentSkill(
    val name: String,
    val description: String,
    /** Absolute path to the skill's SKILL.md, so the agent and chat link use the same source. */
    val path: String,
    /**
     * When false, the skill is kept for provider reference loading but omitted from Andy's
     * composer slash menu (honors SKILL.md `user-invocable: false`).
     */
    val userInvocable: Boolean = true,
)

/** A command implemented by Andy rather than forwarded as literal prompt text to a provider CLI. */
data class AgentNativeSlashCommand(
    val name: String,
    val description: String,
)

/**
 * Interactive CLI slash commands are not available to the non-interactive
 * provider runners Andy uses. Keep this list deliberately limited to commands
 * Andy implements with equivalent, persisted behavior.
 */
object AgentNativeSlashCommands {
    fun forAgent(agent: AgentKind): List<AgentNativeSlashCommand> = when (agent) {
        AgentKind.Codex, AgentKind.ClaudeCode -> listOf(
            AgentNativeSlashCommand("goal", "set or clear this task's persistent goal"),
        )
        else -> emptyList()
    }

    fun supportsGoal(agent: AgentKind): Boolean = agent == AgentKind.Codex || agent == AgentKind.ClaudeCode
}

/** Canonical command name used by Andy's shared slash composer. */
fun String.composerCommandName(): String = trim().trimStart('/', '$')

/** Formats provider and native commands using Andy's shared `/name` convention. */
fun String.composerCommandToken(): String = "/${composerCommandName()}"

/** Andy-native commands plus provider-advertised slash commands for composer autocomplete. */
fun mergedComposerSlashCommands(
    agent: AgentKind,
    providerCommands: List<AgentSlashCommand>,
): List<AgentNativeSlashCommand> =
    (AgentNativeSlashCommands.forAgent(agent) + providerCommands.map { AgentNativeSlashCommand(it.name, it.description) })
        .distinctBy { it.name.normalizedComposerSlashName() }

/**
 * Disk-discovered skills that are not already advertised as provider slash commands.
 * Providers like Claude/Cursor surface installed skills via ACP; listing them again as
 * Andy skills produces green+blue duplicates in the composer menu.
 */
fun composerSkillsForSlashMenu(
    skills: List<AgentSkill>,
    commands: List<AgentNativeSlashCommand>,
): List<AgentSkill> {
    if (skills.isEmpty()) return emptyList()
    val invocable = skills.filter { it.userInvocable }
    if (invocable.isEmpty()) return emptyList()
    if (commands.isEmpty()) return invocable
    val commandNames = commands.mapTo(linkedSetOf()) { it.name.normalizedComposerSlashName() }
    return invocable.filter { it.name.normalizedComposerSlashName() !in commandNames }
}

internal fun String.normalizedComposerSlashName(): String =
    trim().trimStart('/', '$').lowercase()

/** True when [this] references `/skillName` as a standalone slash token. */
fun String.referencesSkillToken(skillName: String): Boolean =
    Regex("(?:^|\\s)/${Regex.escape(skillName)}(?=\\s|$)").containsMatchIn(this)

/** Returns user-invocable skills from [availableSkills] referenced as `/name` tokens in [text]. */
fun selectReferencedSkills(text: String, availableSkills: List<AgentSkill>): List<AgentSkill> {
    if (text.isBlank() || availableSkills.isEmpty()) return emptyList()
    return availableSkills.filter { skill ->
        skill.userInvocable && text.referencesSkillToken(skill.name)
    }
}

/** User-invocable Andy orchestration skills that require Andy MCP attach on new-task submit. */
fun isAndyOrchestrationSkillName(name: String): Boolean =
    name.lowercase() in setOf(
        "andy-handoff",
        "andy-loop",
        "andy-advisor",
        "andy-committee",
        "andy-swarm",
    )

enum class AgentGoalCommandAction { Set, Clear }

data class AgentGoalCommand(
    val action: AgentGoalCommandAction,
    val goal: String? = null,
    /** Any prompt text after the first command line. */
    val remainingPrompt: String = "",
)

/** Parses Andy's native `/goal <objective>` and `/goal clear` syntax. */
fun String.parseAgentGoalCommand(): AgentGoalCommand? {
    val lines = trim().lines()
    val firstLine = lines.firstOrNull()?.trim().orEmpty()
    if (!firstLine.startsWith("/goal") || (firstLine.length > 5 && !firstLine[5].isWhitespace())) return null
    val argument = firstLine.removePrefix("/goal").trim()
    return if (argument.equals("clear", ignoreCase = true)) {
        AgentGoalCommand(AgentGoalCommandAction.Clear, remainingPrompt = lines.drop(1).joinToString("\n").trim())
    } else {
        argument.takeIf { it.isNotBlank() }?.let { goal ->
            AgentGoalCommand(AgentGoalCommandAction.Set, goal, lines.drop(1).joinToString("\n").trim())
        }
    }
}

private val andyLoopInvocation =
    Regex("""^/andy-loop(?=\s|$)""", RegexOption.IGNORE_CASE)

private val andyLoopFlag =
    Regex(
        """(?:^|\s)--(?:provider|verify-provider|max-iterations|max-time)(?:=|\s+)\S+""",
        RegexOption.IGNORE_CASE,
    )

/**
 * Extracts the objective from an `/andy-loop …` invocation after stripping known flags
 * (`--provider`, `--verify-provider`, `--max-iterations`, `--max-time`).
 * Only matches when the prompt itself starts with `/andy-loop`.
 */
fun String.parseAndyLoopGoal(): String? {
    val trimmed = trim()
    val match = andyLoopInvocation.find(trimmed) ?: return null
    var args = trimmed.substring(match.range.last + 1).trim()
    if (args.isEmpty()) return null
    while (true) {
        val stripped = args.replace(andyLoopFlag, " ").replace(Regex("""[ \t]{2,}"""), " ").trim()
        if (stripped == args) break
        args = stripped
    }
    return args.takeIf { it.isNotBlank() }
}

/**
 * Goal to persist for a prompt: explicit `/goal` wins, otherwise the `/andy-loop` objective.
 * `/goal clear` clears even when a loop invocation is also present.
 */
fun String.resolvePersistedTaskGoal(supportsNativeGoalCommand: Boolean): String? {
    if (supportsNativeGoalCommand) {
        parseAgentGoalCommand()?.let { command ->
            return when (command.action) {
                AgentGoalCommandAction.Clear -> null
                AgentGoalCommandAction.Set -> command.goal
            }
        }
    }
    return parseAndyLoopGoal()
}

data class AgentFileChange(
    val path: String,
    val additions: Int,
    val deletions: Int,
)

data class AgentChangeSummary(val files: List<AgentFileChange>) {
    val additions: Int get() = files.sumOf { it.additions }
    val deletions: Int get() = files.sumOf { it.deletions }
}

/** The exact change set produced by a chat, kept so later repository edits do not leak into it. */
data class AgentThreadChangeSnapshot(
    val summary: AgentChangeSummary,
    val diffs: Map<String, AgentFileDiff>,
    /**
     * False when this snapshot came off disk summary-only and [diffs] is therefore empty because
     * it was never read, not because the chat changed nothing. Loading every stored diff at
     * startup costs ~80MB of heap, so the store hydrates [summary] eagerly and leaves [diffs] to
     * an explicit fetch (`AgentRunService.completedDiffs`).
     *
     * Persistence keys off this: an unhydrated snapshot is saved through a statement that splices
     * the stored diffs back, so a save can never blank them. Anything built in-memory from a live
     * working tree is hydrated by definition, which is why this defaults to true.
     */
    val diffsHydrated: Boolean = true,
)

enum class DiffLineKind { Context, Addition, Deletion }

data class DiffLine(
    val kind: DiffLineKind,
    val text: String,
    val oldLineNumber: Int? = null,
    val newLineNumber: Int? = null,
)

data class AgentFileDiff(
    val path: String,
    val lines: List<DiffLine>,
    val additions: Int = lines.count { it.kind == DiffLineKind.Addition },
    val deletions: Int = lines.count { it.kind == DiffLineKind.Deletion },
    val isBinary: Boolean = false,
    val isNewFile: Boolean = false,
)

fun AgentTaskDraft.providerDefaults(): AgentProviderDefaults = AgentProviderDefaults(
    model = model,
    reasoningEffort = reasoningEffort,
    fastMode = fastMode,
    openClawNewSession = openClawNewSession,
    autonomy = autonomy,
    sandboxMode = sandboxMode,
    // Never sticky — see AgentProviderDefaults.planMode.
    planMode = false,
    confirmToolCalls = confirmToolCalls,
    useWorktree = useWorktree,
    attachAndyMcp = attachAndyMcp,
    maxBudgetUsd = maxBudgetUsd,
    localRuntime = localRuntime,
)

fun AgentTask.providerDefaults(): AgentProviderDefaults = AgentProviderDefaults(
    model = model,
    reasoningEffort = reasoningEffort,
    fastMode = fastMode,
    openClawNewSession = openClawNewSession,
    autonomy = autonomy,
    sandboxMode = sandboxMode,
    // Never sticky — see AgentProviderDefaults.planMode.
    planMode = false,
    confirmToolCalls = confirmToolCalls,
    useWorktree = useWorktree,
    attachAndyMcp = attachAndyMcp,
    maxBudgetUsd = maxBudgetUsd,
    localRuntime = localRuntime,
)

/** Provider-specific model string passed by the adapter. */
fun AgentTask.modelForCli(discovered: Map<AgentKind, List<AgentModelOption>> = AgentModelCatalog.discovered()): String? = model?.let { selected ->
    when (agent) {
        AgentKind.Cursor -> {
            val base = cursorModelBaseId(selected)
            val catalog = AgentModelCatalog.option(AgentKind.Cursor, base, discovered)
            buildString {
                append(base)
                // Cursor variants bake effort into the model id; bare bases like cursor-grok-4.5 are rejected.
                val effort = reasoningEffort ?: catalog?.preferredEffort()
                if (effort != null && catalog?.efforts?.isNotEmpty() == true) {
                    append('-').append(catalog.effortToken(effort))
                }
                // Catalog options gate -fast; fast-only models always keep the suffix.
                if (catalog?.supportsFastMode == true && (fastMode || catalog.fastRequired)) append("-fast")
            }
        }
        AgentKind.Antigravity -> antigravityModelBaseId(selected)
        AgentKind.ClaudeCode -> claudeModelBaseId(selected)
        // Pi requires provider/model (e.g. openai-codex/gpt-5.5). A bare provider
        // column from a bad --list-models parse must not be passed as --model.
        AgentKind.Pi -> selected.takeIf { '/' in it }
        AgentKind.Ollama, AgentKind.LMStudio, AgentKind.OpenRouter ->
            prefixedLocalModelId(agent, selected).takeIf { it.isNotBlank() }
        else -> selected
    }
}

fun AgentTask.modelConfigurationLabel(): String = buildList {
    model?.let(::add) ?: add("provider default")
    reasoningEffort?.let { add(it.label) }
    if (fastMode) add("fast")
    if (agent == AgentKind.OpenClaw) add(if (openClawNewSession) "new session" else "main session")
    if (planMode) add("plan")
}.joinToString(" · ")

/** Text-only CLIs receive image paths without rewriting stored user messages. */
fun promptWithImageHints(text: String, imagePaths: List<String>): String = if (imagePaths.isEmpty()) {
    text
} else {
    buildString {
        append(text)
        append("\n\nAttached image file")
        if (imagePaths.size != 1) append('s')
        append(" (inspect these as part of the task):\n")
        imagePaths.forEach { append("- ").append(it).append('\n') }
    }.trimEnd()
}

/** Inline image paths for typing into a live PTY where multiline paste needs two Enters. */
fun promptWithInlineImageHints(text: String, imagePaths: List<String>): String = if (imagePaths.isEmpty()) {
    text
} else {
    val paths = imagePaths.joinToString(", ")
    when {
        text.isBlank() -> "Attached image files (inspect as part of the task): $paths"
        else -> "$text — attached image files (inspect as part of the task): $paths"
    }
}

/** Gives provider CLIs a concrete, portable pointer to the selected local instructions. */
fun promptWithSkillHints(text: String, skills: List<AgentSkill>): String = if (skills.isEmpty()) {
    text
} else {
    buildString {
        append(text)
        append("\n\nUse these local skill instructions before responding:\n")
        skills.distinctBy { it.path }.forEach { skill ->
            append("- ").append(skill.name).append(": ").append(skill.path).append('\n')
        }
    }.trimEnd()
}

private val cliSkillHintsMarker = "\n\nUse these local skill instructions before responding:\n"

/** Strips CLI-only skill path hints Andy appends before sending a turn to a provider. */
fun stripCliSkillHints(text: String): String {
    val markerIndex = text.indexOf(cliSkillHintsMarker)
    return if (markerIndex >= 0) text.substring(0, markerIndex).trimEnd() else text
}

/** True when the composer text is only slash-selected skills (no additional user prose). */
fun isSkillOnlyMessage(text: String, skills: List<AgentSkill>): Boolean {
    if (skills.isEmpty()) return false
    val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return true
    val skillTokens = skills.mapTo(linkedSetOf(String.CASE_INSENSITIVE_ORDER)) { "/${it.name}" }
    return tokens.all { token -> skillTokens.contains(token) }
}

/** Keeps an Andy-native goal visible to each provider without relying on TUI-only slash parsing. */
fun promptWithGoalHint(text: String, goal: String?): String = goal?.takeIf { it.isNotBlank() }?.let { activeGoal ->
    "$text\n\nPersistent task goal: $activeGoal\nKeep this goal in mind throughout the task."
} ?: text

/** Basename for a local file path, tolerating both slash styles. */
fun localPathFileName(path: String): String =
    path.trim().substringAfterLast('/').substringAfterLast('\\')

/** Derives a list title when the composer leaves [AgentTaskDraft.title] blank. */
fun AgentTaskDraft.fallbackTitle(): String = when {
    prompt.isNotBlank() -> prompt.replace('\n', ' ').trim()
    !vendorSessionId.isNullOrBlank() -> agent.importedThreadTitle()
    imagePaths.isNotEmpty() -> {
        val first = localPathFileName(imagePaths.first())
        if (imagePaths.size == 1) first else "$first (+${imagePaths.size - 1})"
    }
    attachments.isNotEmpty() -> {
        val first = attachments.first().displayName
        if (attachments.size == 1) first else "$first (+${attachments.size - 1})"
    }
    else -> ""
}

/** Truncates a single-line title the same way chat creation does for prompt fallbacks. */
fun truncateAgentTitle(text: String, maxLen: Int = 60): String {
    val flat = text.replace('\n', ' ').trim()
    return if (flat.length <= maxLen) flat else flat.take(maxLen - 1) + "…"
}

/** True when [title] matches Andy's auto title derived from [prompt] (blank or truncated). */
fun isPromptDerivedAgentTitle(title: String, prompt: String, maxLen: Int = 60): Boolean {
    val current = title.trim()
    if (current.isBlank()) return true
    val flat = prompt.replace('\n', ' ').trim()
    if (flat.isBlank()) return false
    // Andy's prompt fallback titles can be either:
    // - the full flattened prompt, or
    // - a 60-char ellipsized version, or
    // - a 48-char "no ellipsis" version for chat.* title fallbacks.
    val flat48 = flat.take(48)
    return current == flat || current == flat48 || current == truncateAgentTitle(flat, maxLen)
}

/**
 * Whether a provider session title should replace the Andy chat title.
 * Protects explicit titles (workflow/advisor/user-set) while allowing prompt fallbacks
 * and refinements of a previously adopted provider title.
 */
fun shouldAdoptProviderSessionTitle(
    enabled: Boolean,
    currentTitle: String,
    prompt: String,
    latestPrompt: String?,
    providerTitle: String,
    previousProviderTitle: String? = null,
): Boolean {
    if (!enabled) return false
    val next = providerTitle.trim()
    if (next.isBlank() || next == currentTitle.trim()) return false
    if (isPromptDerivedAgentTitle(currentTitle, prompt)) return true
    if (!latestPrompt.isNullOrBlank() && isPromptDerivedAgentTitle(currentTitle, latestPrompt)) return true
    val previous = previousProviderTitle?.trim().orEmpty()
    return previous.isNotBlank() && currentTitle.trim() == previous
}

private fun promptWithPlanModeHint(text: String, planMode: Boolean, grilling: Boolean = false): String = when {
    !planMode -> text
    grilling -> {
        "$text\n\nPlan mode is active, but grill-me is in progress. Explore and analyze as needed, " +
            "but defer the full implementation plan until shared understanding is reached. " +
            "Do not edit files, apply patches, or run commands that modify the workspace."
    }
    else -> {
        "$text\n\nPlan mode is active. Inspect and analyze the task, then return a concrete implementation plan. " +
            "Do not edit files, apply patches, or run commands that modify the workspace."
    }
}

private fun promptWithGrillMeHint(text: String, skills: List<AgentSkill>, taskId: String): String {
    if (!hasGrillMeSkills(skills)) return text
    return text + "\n\n" + grillMeChatPromptAddendum(".andy/$taskId")
}

private fun composeAgentPrompt(
    text: String,
    skills: List<AgentSkill>,
    taskId: String,
    planMode: Boolean,
    goal: String?,
): String {
    val grilling = hasGrillMeSkills(skills)
    return promptWithGrillMeHint(
        promptWithGoalHint(
            promptWithPlanModeHint(promptWithSkillHints(text, skills), planMode, grilling),
            goal,
        ),
        skills,
        taskId,
    )
}

/** Andy never resolves bundle ids to paths here — that happens at launch time, per adapter/cwd. */
fun promptWithEvidenceHint(text: String, contextBundleIds: List<String>): String = if (contextBundleIds.isEmpty()) {
    text
} else {
    buildString {
        append(text)
        append("\n\nManaged evidence bundle")
        if (contextBundleIds.size != 1) append('s')
        append(" (redacted investigation context under ~/.andy/evidence/):\n")
        contextBundleIds.forEach { append("- ").append(it).append('\n') }
    }.trimEnd()
}

/** Appends resolved local evidence paths (desktop-only) after they were copied for this launch. */
fun promptWithLocalEvidencePathsHint(text: String, hint: String?): String =
    if (hint.isNullOrBlank()) text else text + hint

fun AgentTask.promptForCli(): String = promptWithImageHints(
    promptWithAttachmentHints(
        promptWithHostHints(
            promptWithLocalEvidencePathsHint(
                promptWithEvidenceHint(
                    composeAgentPrompt(continuationPrompt ?: prompt, skills, id, planMode, goal),
                    contextBundleIds,
                ),
                evidenceLocalPathsHint,
            ),
            hostHints,
        ),
        attachments,
    ),
    imagePaths,
)

fun AgentTask.followUpPromptForCli(
    text: String,
    imagePaths: List<String>,
    skills: List<AgentSkill> = this.skills,
    attachments: List<AgentAttachment> = emptyList(),
    hosts: List<KnownHost> = emptyList(),
): String = promptWithImageHints(
    promptWithAttachmentHints(
        promptWithHostHints(
            composeAgentPrompt(text, skills, id, planMode, goal),
            hosts,
        ),
        attachments,
    ),
    imagePaths,
)

/** Prompt and native image argv for a follow-up turn. */
data class FollowUpCliPayload(
    val prompt: String,
    val imagePaths: List<String> = emptyList(),
)

/**
 * Formats a follow-up for provider CLIs. Text-only CLIs receive file paths in the
 * prompt; Codex receives them separately for native `--image` flags.
 */
fun AgentTask.followUpCliPayload(
    text: String,
    imagePaths: List<String>,
    skills: List<AgentSkill> = emptyList(),
    attachments: List<AgentAttachment> = emptyList(),
    hosts: List<KnownHost> = emptyList(),
): FollowUpCliPayload {
    val composed = promptWithAttachmentHints(
        promptWithHostHints(
            composeAgentPrompt(text, skills, id, planMode, goal),
            hosts,
        ),
        attachments,
    )
    return when (agent) {
        AgentKind.Codex -> FollowUpCliPayload(
            prompt = composed,
            imagePaths = imagePaths,
        )
        else -> FollowUpCliPayload(
            prompt = promptWithImageHints(composed, imagePaths),
        )
    }
}

/** Compact prompt for typing into a live interactive PTY from Andy's composer. */
fun AgentTask.followUpPromptForLiveTerminal(
    text: String,
    imagePaths: List<String>,
    skills: List<AgentSkill> = emptyList(),
    attachments: List<AgentAttachment> = emptyList(),
    hosts: List<KnownHost> = emptyList(),
): String = promptWithInlineImageHints(
    promptWithAttachmentHints(
        promptWithInlineHostHints(
            composeAgentPrompt(text, skills, id, planMode, goal),
            hosts,
        ),
        attachments,
    ),
    imagePaths,
)

private data class TokenPrice(val inputUsdPerMillion: Double, val outputUsdPerMillion: Double)

/**
 * Best-effort API-list-price estimate for CLIs that report token counts but no
 * billed total. Subscription credits, cached input, tools, and account-specific
 * pricing can differ, so callers must present this as an estimate.
 */
fun AgentTask.estimatedTokenCostUsd(inputTokens: Long?, outputTokens: Long?): Double? {
    if (inputTokens == null && outputTokens == null) return null
    val price = when (agent) {
        AgentKind.Codex -> TokenPrice(inputUsdPerMillion = 1.25, outputUsdPerMillion = 10.0)
        AgentKind.Cursor -> when {
            model?.equals("auto", ignoreCase = true) == true -> TokenPrice(inputUsdPerMillion = 1.25, outputUsdPerMillion = 6.0)
            model?.contains("opus", ignoreCase = true) == true -> TokenPrice(inputUsdPerMillion = 5.0, outputUsdPerMillion = 25.0)
            model?.contains("gpt", ignoreCase = true) == true || model?.contains("sol", ignoreCase = true) == true ->
                TokenPrice(inputUsdPerMillion = 1.25, outputUsdPerMillion = 10.0)
            else -> null
        }
        // Claude Code reports its billed total; these providers currently report no token usage.
        AgentKind.ClaudeCode, AgentKind.Antigravity, AgentKind.OpenCode, AgentKind.Pi,
        AgentKind.Hermes, AgentKind.OpenClaw, AgentKind.Goose, AgentKind.Ollama, AgentKind.LMStudio,
        AgentKind.OpenRouter -> null
    } ?: return null
    return ((inputTokens ?: 0) * price.inputUsdPerMillion + (outputTokens ?: 0) * price.outputUsdPerMillion) / 1_000_000.0
}

sealed interface AgentEvent {
    val atMillis: Long

    data class SessionStarted(override val atMillis: Long, val sessionId: String?, val model: String?) : AgentEvent
    data class AssistantText(
        override val atMillis: Long,
        val text: String,
        /** True for a fragment that should extend the preceding live message. */
        val isStreamDelta: Boolean = false,
    ) : AgentEvent
    data class Thinking(
        override val atMillis: Long,
        val text: String,
        /** True for a fragment that should extend the preceding live message. */
        val isStreamDelta: Boolean = false,
    ) : AgentEvent
    data class UserMessage(
        override val atMillis: Long,
        val text: String,
        /** Skills explicitly selected in this message, rendered as local links in the transcript. */
        val skills: List<AgentSkill> = emptyList(),
        /** Local image paths attached with this message, shown as thumbnails in the bubble. */
        val imagePaths: List<String> = emptyList(),
        /** Managed text attachments shown as compact rows (descriptors only). */
        val attachments: List<AgentAttachment> = emptyList(),
    ) : AgentEvent
    data class ToolCall(
        override val atMillis: Long,
        val toolName: String,
        val summary: String,
        val detail: String = summary,
        val toolCallId: String? = null,
        val kind: AgentToolKind? = null,
        val state: AgentToolState = AgentToolState.Completed,
        val locations: List<String> = emptyList(),
        /** Inline images returned by the tool (e.g. a screenshot), shown instead of a "[image]" placeholder. */
        val images: List<AgentToolImage> = emptyList(),
        /** When the call was first observed (pending/in-progress). Null for legacy rows recorded before this field existed. */
        val startedAtMillis: Long? = null,
        /** When the call reached a terminal state (completed/failed). Null while pending or for legacy rows. */
        val endedAtMillis: Long? = null,
    ) : AgentEvent
    data class ToolResult(
        override val atMillis: Long,
        val toolName: String?,
        val summary: String,
        val detail: String = summary,
        val isError: Boolean,
        /** Optional live provider-limit metadata, kept with its transcript row. */
        val quotaWindows: List<AgentQuotaWindow> = emptyList(),
    ) : AgentEvent
    data class TaskError(override val atMillis: Long, val message: String) : AgentEvent
    data class TaskResult(
        override val atMillis: Long,
        val success: Boolean,
        val finalText: String?,
        val costUsd: Double? = null,
        val costIsEstimated: Boolean = false,
        val inputTokens: Long? = null,
        val outputTokens: Long? = null,
        val durationMs: Long? = null,
    ) : AgentEvent

    /** A live snapshot of the active conversation context, distinct from per-turn billing usage. */
    data class ContextUsage(
        override val atMillis: Long,
        val usedTokens: Long? = null,
        val windowTokens: Long? = null,
    ) : AgentEvent

    data class PlanUpdate(
        override val atMillis: Long,
        val entries: List<AgentPlanEntry>,
        val markdown: String? = null,
    ) : AgentEvent
    data class ModeChanged(override val atMillis: Long, val modeId: String) : AgentEvent
    data class AvailableCommands(override val atMillis: Long, val commands: List<AgentSlashCommand>) : AgentEvent
    /** Emitted once when an ACP session opens, if the provider advertises switchable modes. */
    data class AvailableModes(
        override val atMillis: Long,
        val modes: List<AgentSessionMode>,
        val currentModeId: String?,
    ) : AgentEvent
    /**
     * Provider-generated session metadata from ACP `session_info_update` (typically a short
     * title summarizing the prompt). Hidden from the transcript; may rename the chat when
     * [app.andy.model.WorkspaceState.agentAdoptProviderSessionTitles] is on.
     */
    data class SessionInfo(override val atMillis: Long, val title: String) : AgentEvent
    data class PermissionRequest(
        override val atMillis: Long,
        val requestId: String,
        val toolName: String,
        val question: String,
        val options: List<AgentUserInputOption>,
    ) : AgentEvent
    data class PermissionResolved(
        override val atMillis: Long,
        val requestId: String,
        val optionId: String,
        val allowed: Boolean,
        /** When set, Andy resolved the permission without a user prompt (policy, stop, queue). */
        val note: String? = null,
    ) : AgentEvent

    /**
     * Inline summary of files edited during a contiguous burst of mutating tool calls.
     * [baselineTree] is the git tree captured before the burst; used to undo this batch.
     */
    data class FileChanges(
        override val atMillis: Long,
        val batchId: String,
        val baselineTree: String,
        val snapshot: AgentThreadChangeSnapshot,
        val undone: Boolean = false,
        /** Display-only merge of back-to-back cards; undo reverts every batch in order. */
        val groupedBatchIds: List<String> = emptyList(),
    ) : AgentEvent

    /** Fallback for stdout lines the adapter could not parse; nothing is dropped. */
    data class Raw(override val atMillis: Long, val line: String) : AgentEvent
}

/** One Cmd+K / search hit from project chat transcript body text. */
data class TranscriptSearchHit(
    val taskId: String,
    val projectId: String?,
    val title: String,
    val projectName: String?,
    val snippet: String,
    val atMillis: Long,
)

/**
 * Wall time from the current turn's user message (or [startedAtMillis]) to [finishedAtMillis].
 */
fun turnWorkedDurationMs(
    events: List<AgentEvent>,
    startedAtMillis: Long?,
    finishedAtMillis: Long?,
): Long? {
    val end = finishedAtMillis ?: return null
    val lastResultIndex = events.indexOfLast { it is AgentEvent.TaskResult }
    val lastUser = events.withIndex().lastOrNull { (index, event) ->
        event is AgentEvent.UserMessage && index > lastResultIndex
    }?.value?.atMillis
    val start = lastUser ?: startedAtMillis ?: return null
    return (end - start).coerceAtLeast(0L)
}

/** Completion row to append after a finished turn. Null when one is already the last event. */
fun turnCompletionResult(
    events: List<AgentEvent>,
    startedAtMillis: Long?,
    finishedAtMillis: Long,
    success: Boolean,
    costUsd: Double? = null,
    costIsEstimated: Boolean = false,
    inputTokens: Long? = null,
    outputTokens: Long? = null,
): AgentEvent.TaskResult? {
    if (events.lastOrNull() is AgentEvent.TaskResult) return null
    return AgentEvent.TaskResult(
        atMillis = finishedAtMillis,
        success = success,
        finalText = null,
        costUsd = costUsd,
        costIsEstimated = costIsEstimated,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        durationMs = turnWorkedDurationMs(events, startedAtMillis, finishedAtMillis),
    )
}

enum class AgentToolKind {
    Read,
    Edit,
    Delete,
    Move,
    Search,
    Execute,
    Think,
    Fetch,
    Other,
}

enum class AgentToolState {
    Pending,
    InProgress,
    Completed,
    Failed,
}

/** An image attached to a tool call/result, carried as a data URI so it decodes without a round trip to disk. */
data class AgentToolImage(val dataUri: String)

data class AgentPlanEntry(
    val content: String,
    val status: String = "pending",
)

data class AgentSlashCommand(
    val name: String,
    val description: String = "",
    val inputHint: String? = null,
)

data class AgentSessionMode(
    val id: String,
    val name: String,
    val description: String? = null,
)

/** True when an ACP provider mode represents read-only planning rather than execution. */
fun AgentSessionMode.looksLikePlanMode(): Boolean {
    val normalizedId = id.trim().lowercase()
    val normalizedName = name.trim().lowercase()
    return normalizedId == "plan" || normalizedName == "plan" ||
        normalizedId.endsWith("-plan") || normalizedName.endsWith(" plan")
}

/**
 * True when the latest ACP [AgentEvent.PlanUpdate] still looks like an unconfirmed plan
 * for the current turn. Cursor can emit Create Plan + plan entries and end the turn
 * without flipping session mode. A later [AgentEvent.UserMessage] (e.g. Implement)
 * means that plan was already acted on, so it no longer counts as awaiting.
 */
fun latestPlanHasPendingEntries(events: List<AgentEvent>): Boolean {
    val planIndex = events.indexOfLast { it is AgentEvent.PlanUpdate }
    if (planIndex < 0) return false
    if (events.withIndex().any { (index, event) -> index > planIndex && event is AgentEvent.UserMessage }) {
        return false
    }
    val plan = events[planIndex] as AgentEvent.PlanUpdate
    if (plan.entries.isEmpty()) {
        // PlanRemoved clears entries; markdown-only plans still count as awaiting.
        return !plan.markdown.isNullOrBlank()
    }
    return plan.entries.any { entry ->
        when (entry.status.trim().lowercase()) {
            "completed", "complete", "done", "cancelled", "canceled", "file" -> false
            else -> true
        }
    }
}

/**
 * ACP providers sometimes emit whitespace-only text chunks. Older builds stored those as
 * [AgentEvent.Raw], which broke stream coalescing and dropped the whitespace itself.
 */
internal fun recoverAcpWhitespaceChunks(events: List<AgentEvent>): List<AgentEvent> {
    val out = mutableListOf<AgentEvent>()
    for (event in events) {
        if (event is AgentEvent.Raw) {
            val text = decodeAcpWhitespaceRaw(event.line) ?: run {
                out += event
                continue
            }
            val channel = out.lastOrNull { it.isStreamCoalesceTransparent().not() }
            when (channel) {
                is AgentEvent.Thinking ->
                    out += AgentEvent.Thinking(event.atMillis, text, isStreamDelta = true)
                else ->
                    out += AgentEvent.AssistantText(event.atMillis, text, isStreamDelta = true)
            }
            continue
        }
        out += event
    }
    return out
}

private val AcpWhitespaceRawPattern =
    Regex("""^Text\(text=(.*), annotations=.*\)$""")

private fun decodeAcpWhitespaceRaw(line: String): String? {
    val raw = AcpWhitespaceRawPattern.matchEntire(line.trim())?.groupValues?.getOrNull(1) ?: return null
    val decoded = buildString {
        var index = 0
        while (index < raw.length) {
            if (raw[index] == '\\' && index + 1 < raw.length) {
                when (raw[index + 1]) {
                    'n' -> append('\n')
                    't' -> append('\t')
                    'r' -> append('\r')
                    else -> append(raw[index + 1])
                }
                index += 2
            } else {
                append(raw[index])
                index++
            }
        }
    }
    return decoded.takeIf { it.isNotEmpty() && it.all(Char::isWhitespace) }
}

private fun AgentEvent.isStreamCoalesceTransparent(): Boolean = when (this) {
    is AgentEvent.Raw,
    is AgentEvent.AvailableCommands,
    is AgentEvent.AvailableModes,
    is AgentEvent.SessionInfo,
    is AgentEvent.ContextUsage,
    -> true
    else -> false
}

private fun AgentEvent.isStreamCoalesceBarrier(): Boolean = when (this) {
    is AgentEvent.UserMessage,
    is AgentEvent.ToolCall,
    is AgentEvent.ToolResult,
    is AgentEvent.TaskError,
    is AgentEvent.TaskResult,
    is AgentEvent.SessionStarted,
    is AgentEvent.PermissionRequest,
    is AgentEvent.PermissionResolved,
    is AgentEvent.PlanUpdate,
    is AgentEvent.ModeChanged,
    -> true
    is AgentEvent.AssistantText -> !isStreamDelta
    is AgentEvent.Thinking -> !isStreamDelta
    else -> false
}

/**
 * Prepare a persisted ACP transcript for in-memory display: recover whitespace-only
 * provider chunks, then fold stream deltas into one row per assistant/thinking turn.
 */
fun coalesceAcpTranscriptEvents(events: List<AgentEvent>): List<AgentEvent> =
    coalesceAgentStreamDeltas(emptyList(), recoverAcpWhitespaceChunks(events))

/**
 * Recover a plan-mode response from chat history when [plan.md] was never written.
 * Prefers provider completion text, then the last substantive assistant message.
 */
fun planTextFromAcpTranscript(events: List<AgentEvent>): String? {
    val display = coalesceAcpTranscriptEvents(events).filterNot { event ->
        event is AgentEvent.AvailableCommands ||
            event is AgentEvent.AvailableModes ||
            event is AgentEvent.SessionInfo ||
            event is AgentEvent.Raw
    }
    display.filterIsInstance<AgentEvent.PlanUpdate>()
        .mapNotNull { it.markdown?.trim()?.takeIf(String::isNotBlank) }
        .lastOrNull()
        ?.let { return it }
    display.filterIsInstance<AgentEvent.PlanUpdate>()
        .mapNotNull { update ->
            update.entries.map { it.content.trim() }.filter { it.isNotBlank() }.joinToString("\n").takeIf { it.isNotBlank() }
        }
        .lastOrNull()
        ?.let { return it }
    display.filterIsInstance<AgentEvent.TaskResult>()
        .mapNotNull { it.finalText?.trim()?.takeIf(String::isNotBlank) }
        .lastOrNull()
        ?.let { return it }
    return display.filterIndexed { index, event ->
        val completion = display.getOrNull(index + 1) as? AgentEvent.TaskResult
        event !is AgentEvent.AssistantText || completion?.finalText?.trim() != event.text.trim()
    }
        .filterIsInstance<AgentEvent.AssistantText>()
        .map { it.text.trim() }
        .lastOrNull { it.isNotBlank() }
}

/**
 * Merge stream deltas into one live message. Transparent events such as whitespace-only ACP
 * chunks stored as [AgentEvent.Raw] must not split a provider response into separate bubbles.
 * Keep the original [AgentEvent.atMillis] so transcript LazyColumn keys stay stable while text
 * grows — rewriting the timestamp every token remounts the bubble.
 */
fun coalesceAgentStreamDeltas(
    existing: List<AgentEvent>,
    incoming: List<AgentEvent>,
): List<AgentEvent> = incoming.fold(existing) { transcript, event ->
    when {
        event is AgentEvent.AssistantText && event.isStreamDelta ->
            mergeStreamDelta(transcript, event)
        event is AgentEvent.Thinking && event.isStreamDelta ->
            mergeStreamDelta(transcript, event)
        event is AgentEvent.PlanUpdate ->
            mergePlanUpdate(sealOpenStreamDeltas(transcript), event)
        event.isStreamCoalesceTransparent() ->
            // Transparent events (whitespace ACP chunks, command/session bookkeeping) must not
            // split a live provider response — leave open deltas unsealed so the next delta
            // still merges into the same bubble.
            transcript + event
        else -> sealOpenStreamDeltas(transcript) + event
    }
}

/** Mark open assistant/thinking stream rows as final so UI can switch to markdown. */
private fun sealOpenStreamDeltas(transcript: List<AgentEvent>): List<AgentEvent> {
    var changed = false
    val out = transcript.toMutableList()
    for (i in out.indices) {
        when (val event = out[i]) {
            is AgentEvent.AssistantText -> if (event.isStreamDelta) {
                out[i] = event.copy(isStreamDelta = false)
                changed = true
            }
            is AgentEvent.Thinking -> if (event.isStreamDelta) {
                out[i] = event.copy(isStreamDelta = false)
                changed = true
            }
            else -> Unit
        }
    }
    return if (changed) out else transcript
}

/**
 * A provider re-sends its plan in full every time it revises one, so back-to-back
 * [AgentEvent.PlanUpdate]s are snapshots of the same plan rather than distinct turns.
 * Replace the previous snapshot in place so the transcript shows only the latest.
 */
private fun mergePlanUpdate(
    transcript: List<AgentEvent>,
    event: AgentEvent.PlanUpdate,
): List<AgentEvent> {
    val index = transcript.indices.lastOrNull { !transcript[it].isStreamCoalesceTransparent() }
        ?: return transcript + event
    if (transcript[index] !is AgentEvent.PlanUpdate) return transcript + event
    return transcript.toMutableList().also { it[index] = event }
}

private fun mergeStreamDelta(
    transcript: List<AgentEvent>,
    event: AgentEvent.AssistantText,
): List<AgentEvent> {
    val index = transcript.indexOfLast { it is AgentEvent.AssistantText && it.isStreamDelta }
    if (index < 0) return transcript + event
    if (transcript.subList(index + 1, transcript.size).any { it.isStreamCoalesceBarrier() }) {
        return transcript + event
    }
    val previous = transcript[index] as AgentEvent.AssistantText
    return transcript.toMutableList().also {
        it[index] = previous.copy(text = previous.text + event.text)
    }
}

private fun mergeStreamDelta(
    transcript: List<AgentEvent>,
    event: AgentEvent.Thinking,
): List<AgentEvent> {
    val index = transcript.indexOfLast { it is AgentEvent.Thinking && it.isStreamDelta }
    if (index < 0) return transcript + event
    if (transcript.subList(index + 1, transcript.size).any { it.isStreamCoalesceBarrier() }) {
        return transcript + event
    }
    val previous = transcript[index] as AgentEvent.Thinking
    return transcript.toMutableList().also {
        it[index] = previous.copy(text = previous.text + event.text)
    }
}

data class AgentCliStatus(
    val kind: AgentKind,
    val binaryPath: String? = null,
    val version: String? = null,
    /** Whether the ACP lane can launch independently of the vendor CLI binary. */
    val acpReady: Boolean = false,
    /**
     * Daemon-reported ACP capability. Null means "use this build's [AgentKind.acpSupported]";
     * a GUI attached to an older daemon must not offer a lane that daemon cannot run.
     */
    val acpSupported: Boolean? = null,
    /** A setup issue detected before starting a task, phrased for the Agents UI. */
    val issue: AgentCliIssue? = null,
) {
    val available: Boolean get() = binaryPath != null
    /** Whether Andy can safely start a task with this CLI. */
    val ready: Boolean get() = (available || acpReady) && (issue?.blocksTasks != true || acpReady)
}

/**
 * An actionable local-installation problem. This deliberately holds user-facing
 * copy instead of leaking a provider process error into a task transcript.
 */
data class AgentCliIssue(
    val title: String,
    val detail: String,
    val repairCommand: String? = null,
    val blocksTasks: Boolean = false,
)
