package app.andy.desktop.service.agents

internal val ANDY_ORCHESTRATION_SKILL: String =
    """
    ---
    name: andy-orchestration
    description: Reference for orchestrating other Andy agents via chat.* MCP tools and the andy CLI. Read by andy-handoff, andy-loop, andy-advisor, andy-committee, andy-swarm before they do anything.
    user-invocable: false
    ---

    # Andy Orchestration Reference

    Andy is both the app you're running inside and an MCP server. If this task has
    `attachAndyMcp` on, you have direct MCP tool access to `chat.*` tools. If not,
    or if your provider doesn't expose MCP tools directly, use the `andy` CLI —
    it hits the same tools over `~/.andy/andyd.sock`.

    If this task does not already have `attachAndyMcp` on, none of the orchestration
    tools below are reachable — say so plainly and stop. Restart as a new task with
    one of the andy-orchestration skills selected from the new-task composer (that
    auto-attaches Andy MCP).

    ## Starting an agent

    MCP: `chat.start` — required `prompt`, `agent` (one of ClaudeCode, Codex, Cursor,
    Antigravity, OpenCode, Pi, Hermes, OpenClaw, Goose, Ollama, LMStudio, OpenRouter). Optional: `title`, `projectId`,
    `directory`, `model`, `reasoningEffort`, `autonomy` (ReadOnly | Standard | Full), `sandboxMode`
    (ReadOnly | WorkspaceWrite | None), `callerTaskId`, `parentChatTaskId`,
    `useWorktree`, `existingWorktreePath`. For Ollama, LM Studio, and OpenRouter, `runtime`
    (OpenCode | Pi | Goose) and `model` are required.

    **Autonomy / sandbox inheritance:** when `autonomy` is omitted, Andy inherits the
    parent's permission dial from `callerTaskId` or the MCP session's `andyTaskId`
    (wired automatically when this task has Andy MCP attached). An explicit parent
    `sandboxMode` wins over a stale autonomy value (e.g. Cursor "sandbox disabled"
    → Full), so workers match the permissions chip. When `sandboxMode` is omitted,
    Andy inherits the parent's sandbox (or that autonomy's default) so a
    Full / allow-everything parent keeps network approvals on ReadOnly children
    such as advisors. When `parentChatTaskId` is omitted, it defaults to the
    parent id so spawn rows link back. The `andy` CLI also injects `ANDY_TASK_ID`
    as `callerTaskId`. So a Full-permission / sandbox-disabled orchestrator spawns
    Full workers without re-prompting — unless you override (e.g. verifiers must set
    `autonomy: "ReadOnly"`; omit `sandboxMode` unless you need a tighter sandbox).
    If no parent is known, autonomy defaults to Standard and sandbox stays unset.

    CLI: `andy chat start --agent <Kind> [--title <t>] [--directory <path>] "<prompt>"`
    for the common case. For `autonomy`, `model`, or worktree params, use the escape
    hatch: `andy tool call chat.start --json-args '{"prompt":"...","agent":"Codex","autonomy":"ReadOnly"}'`.

    ## Checking status / waiting

    Prefer server-side waiting over a sleep/poll loop:

    1. **`chat.await`** — pass worker task ids; Andy blocks on the tasks StateFlow
       until one matches `until` (`terminal` | `blocked` | `any`, default `any`),
       then returns `{taskId, status, timedOut}`. Default timeout 120s (max 300).
       On `timedOut: true`, re-arm the same call. An already-terminal worker returns
       immediately (no hang).
    2. **`notifyParentOnCompletion: true` on `chat.start`** — when a child reaches
       Done/Error, Andy queues a follow-up into the parent chat
       ("worker `abc` finished: …"). Queue-while-busy delivery means you can stop
       between workers; the wake-up arrives when you are idle. Requires a
       `parentChatTaskId` (auto-defaulted to the caller when omitted).

    **Fallback (older Andy without `chat.await`):** poll `chat.status` /
    `andy chat status <task_id>` every 15–30s on a sleep loop you run yourself
    (e.g. `while ...; do sleep 15; andy chat status ${'$'}ID; done`). Don't hammer —
    these runs take minutes. There is still no push for *arbitrary* processes
    Andy did not spawn as children with the notify flag.

    ## Following up / resuming

    MCP `chat.resume` or CLI `andy chat resume <task_id> "<follow_up>"`.

    ## Picking a provider

    1. User named one explicitly in this request → use it.
    2. Otherwise read `~/.andy/orchestration-preferences.json` (`providers` map:
       `impl`, `ui`, `research`, `planning`, `audit` → AgentKind name). Configure the
       same file in Andy Settings → Agents → Orchestration. If missing, use
       `impl=Codex, ui=ClaudeCode, research=ClaudeCode, planning=Codex, audit=Codex`
       and say once that you're using defaults.
    3. Before using a mapped provider, confirm it's actually usable: MCP
       `chat.composer_options` (or `andy tool call chat.composer_options`) returns
       `ready`/`available` per agent. If the preferred provider isn't ready, pick
       another ready one and say so. If a preferences value is not a valid AgentKind
       name, treat it as missing and fall back to the defaults above.
    4. If nothing is ready, say so and stop — do not call `chat.start` blind.

    Example preferences file:

    ```json
    {
      "providers": {
        "impl": "Codex",
        "ui": "ClaudeCode",
        "research": "ClaudeCode",
        "planning": "Codex",
        "audit": "Codex"
      },
      "preferences": [
        "Claude is the right choice for anything artistic or human-skill-oriented: copywriting, naming, UX copy, visual design, styling. Codex is the workhorse for mechanical work."
      ]
    }
    ```

    Weave any `preferences` strings into spawned agent prompts contextually.

    Optional per-role launch settings live in the `settings` map. For example:

    ```json
    "settings": {
      "impl": {"model": "gpt-5.6-sol", "reasoningEffort": "High", "autonomy": "Full"},
      "audit": {"model": "sonnet", "autonomy": "ReadOnly"}
    }
    ```

    Pass a configured `model` to `chat.start`. Pass `reasoningEffort` when that role
    has an explicit value (enum name like `High`, or cli values like `high` /
    `xhigh`). Pass `autonomy` only when that role has an explicit value; when it is
    unset, omit it so Andy inherits the parent task's permission dial. Andy also
    inherits the caller's `projectId` and working directory when those `chat.start`
    fields are omitted, so child chats stay under the project that launched the
    orchestration.

    Optional `/andy-swarm` defaults live in the `swarm` object (Settings → Agents →
    Swarm). CLI flags on `/andy-swarm` override these when present:

    ```json
    "swarm": {
      "workers": 4,
      "cleanup": false,
      "skipApproval": false
    }
    ```

    ## No-edits suffix

    For any agent that should only analyze, not change anything, append to its
    prompt:

        This is analysis only. Do NOT edit, create, or delete any files. Do NOT write code.

    ...and additionally set `autonomy: "ReadOnly"` on `chat.start` — Andy enforces
    this at the tool level, not just the prompt.
    """.trimIndent() + "\n"

internal val ANDY_HANDOFF_SKILL: String =
    """
    ---
    name: andy-handoff
    description: Hand off the current task to another agent with full context. Use when the user says "handoff", "hand off", "hand this to", or wants to pass work to another agent.
    user-invocable: true
    argument-hint: "[--provider <name>] [--worktree] <task description>"
    ---

    # Andy Handoff

    Transfer the current task — context, decisions, failed attempts, constraints — to a fresh agent. The receiving agent starts with **zero context**, so the handoff prompt must be a self-contained briefing.

    **User's arguments:** ${'$'}ARGUMENTS

    ## Prerequisites

    Read the **andy-orchestration** skill first. Before choosing a provider, read
    `~/.andy/orchestration-preferences.json` unless the user explicitly named a
    provider in this request. Do not create the receiving agent until you have
    resolved the provider (and confirmed it is ready via `chat.composer_options`).

    If this task does not already have `attachAndyMcp` on, none of the orchestration
    tools below are reachable — say so plainly and stop. Restart as a new task with
    the andy-orchestration skill's MCP attach requirement in mind.

    ## Parsing arguments

    1. **Provider** — explicit user request first; otherwise resolve from `impl`
       preference (or `ui` if the task is styling-only).
    2. **Isolation** — "in a worktree" / "worktree" → pass `useWorktree: true` on
       `chat.start`. To reuse an existing worktree path, pass `existingWorktreePath`.
       There is no separate `create_workspace` step — worktree isolation is a
       `chat.start` param.
    3. **Task description** — anything else the user said.

    Use the `impl` role's `settings` entry for the worker (or `ui` for a styling-only
    handoff) unless the user explicitly chose another provider. Pass its configured
    model, reasoningEffort, and autonomy when present; otherwise omit autonomy to
    inherit the current task's permission dial.

    ## The handoff prompt

    The receiving agent has zero context. It cannot see this chat's transcript, plan
    UI, or prior tool results. Anything the child must know must appear in the
    prompt you pass to `chat.start`.

    ### When a plan already exists (required)

    If this conversation already produced an implementation plan, design doc, or
    user-approved plan (assistant message, plan-mode entries, or similar), you
    **must** include that plan **verbatim** under `## Plan`.

    Rules:

    - Copy the full plan text exactly — every section, code snippet, file path,
      threshold, and checklist item.
    - Do **not** paraphrase, compress, or rewrite it into `## Decisions` /
      `## Acceptance criteria`. Those sections are for when there is no plan.
    - Prefacing with a one-line "implement this plan exactly" is fine; replacing
      the plan body with a summary is not.
    - If the user said "implement this plan" / "exact plan" / similar, the Plan
      section is the source of truth for the child.
    - For long plans, write the full prompt to a temp file and pass that file's
      contents into `chat.start` so nothing is truncated in a shell argument.

    ### Prompt shape

    ```
    ## Task
    [Imperative description. If handing off a plan: "Implement the Plan below exactly."]

    ## Context
    [Why this task exists, required background. Keep short when ## Plan is present.]

    ## Plan
    [PASTE THE FULL APPROVED PLAN VERBATIM HERE — or omit this section only when
     no plan exists in the parent conversation.]

    ## Relevant files
    - `path/to/file.ts` — [what it is and why it matters]
    [Optional when ## Plan already lists files exhaustively; still include any
     files the plan omitted that the child will touch.]

    ## Current state
    [What's done, what works, what doesn't. Dirty worktree / overlapping edits.]

    ## What was tried
    - [Approach] — [why it failed or was abandoned]

    ## Decisions
    [Only when ## Plan is absent. Otherwise omit, or list only post-plan deltas
     that are not already in ## Plan.]

    ## Acceptance criteria
    [Only when ## Plan is absent or lacks a checklist. Otherwise omit — do not
     duplicate a summarized version of the plan's criteria.]

    ## Constraints
    - [Must-not / must-preserve]
    - Implement the ## Plan completely when present; do not stop after a partial slice.
    ```

    **Preserve task semantics.** Investigate-only → "DO NOT edit files." Fix →
    "implement the fix." Refactor → "refactor, not rewrite." Carry the user's
    exact intent.

    **Anti-pattern:** turning a numbered implementation plan into bullet
    "Decisions" and a shortened acceptance list. The child should receive the
    same plan the user approved in the parent chat.

    ## Launch

    1. Resolve provider + readiness (andy-orchestration).
    2. Call `chat.start` with:
       - `agent`: resolved AgentKind
       - `title`: `[Handoff] ` + short summary
       - `prompt`: the full briefing (including verbatim `## Plan` when applicable)
       - omit `autonomy` so the receiver inherits this task's dial (Full stays Full),
         unless the handoff is investigate-only — then `autonomy: "ReadOnly"` +
         no-edits suffix
       - `useWorktree: true` when worktree isolation was requested
       - `directory` / `projectId` from the current task context when available;
         Andy also fills these from the caller when they are omitted
       - `existingWorktreePath` only when reusing a known worktree
    3. Tell the user the new task id and how to follow along:
       `andy chat status <id>`, or open it in Andy. There is no finish callback —
       do not promise one. Don't wait by default; the user decides whether to
       follow along or move on.

    If `chat.start` fails (for example, worktree requested without a project
    directory), relay the error — do not retry blindly.
    """.trimIndent() + "\n"

internal val ANDY_LOOP_SKILL: String =
    """
    ---
    name: andy-loop
    description: Run an agent loop until an exit condition is met, worker/verifier cycle. Use for "loop", "babysit", "keep trying until", "watch this until X".
    user-invocable: true
    argument-hint: "[--provider <name>] [--verify-provider <name>] [--max-iterations N] [--max-time <dur>] <goal>"
    ---

    # Andy Loop

    Read the **andy-orchestration** skill first.

    Andy has no daemon-side loop primitive (unlike some other orchestrators) — you
    are the loop. Each iteration you personally: start or resume a worker, wait for
    it, check verification, decide whether to continue.

    **User's arguments:** ${'$'}ARGUMENTS

    If this task does not already have `attachAndyMcp` on, none of the orchestration
    tools below are reachable — say so plainly and stop. Restart as a new task with
    the andy-orchestration skill's MCP attach requirement in mind.

    ## Before you start

    1. Parse **worker prompt** (self-contained, concrete about what counts as
       progress this iteration), **verify shape** (a shell command you can run
       yourself and check the exit code of, and/or a second agent whose job is to
       judge and report `done=true/false` with cited evidence), **providers**
       (worker + verifier from preferences, different families when both are used),
       **stop conditions**: max-iterations (default 10 if the user didn't say) and/or
       max-time (default 45 minutes if the user didn't say). **Always set both** —
       an open-ended loop is how runaways happen, and unlike a daemon-managed loop,
       nothing outside your own context will stop you if you don't.

    2. Track iteration count and elapsed time yourself in your own scratch notes
       (there's no persisted loop state — if your session ends, the loop ends).

    3. Resolve worker/verifier providers and their optional `settings` entries from
       `~/.andy/orchestration-preferences.json` (`impl` for worker, `audit` or a
       contrasting family for verifier) unless the user named them. Confirm readiness
       via `chat.composer_options`.

    ## Each iteration

    1. Start the worker (`chat.start` first iteration, `chat.resume` after) with a
       concrete, self-contained instruction for this iteration. Do **not** pass
       `autonomy: "ReadOnly"` or `autonomy: "Standard"` for the worker — omit
       `autonomy` so Andy inherits this loop task's dial (Full stays Full), unless the
       `impl` role has an explicit configured autonomy. Pass the configured `impl`
       model and reasoningEffort when present. Only override the configured role when
       the user asked for a different worker.
    2. Wait (poll `chat.status`, see andy-orchestration).
    3. Verify: run the shell check yourself and/or spawn/resume a verifier agent
       with `autonomy: "ReadOnly"` and the no-edits suffix, asking it to cite the
       command and outcome, not suggest fixes.
    4. If verified done → stop, report the outcome and the worker's task id.
    5. If not done and under both limits → next iteration with a worker prompt that
       includes what failed and what to try differently.
    6. If either limit is hit → stop, report where it left off and why, don't keep going.

    ## Prompt rules

    **Worker** — self-contained, concrete (commands, files, branches, tests, PRs,
    systems), explicit about what counts as progress this iteration. Same
    permissions as this parent task (inherited when `autonomy` is omitted).

    **Verifier** — checks facts, doesn't suggest fixes, cites commands/outputs/file
    evidence, specific about what "done" means. Always `autonomy: "ReadOnly"` +
    no-edits suffix, even if the configured audit role uses a different permission.
    Pass the configured audit model and reasoningEffort when present.
    """.trimIndent() + "\n"

internal val ANDY_ADVISOR_SKILL: String =
    """
    ---
    name: andy-advisor
    description: Spin up a single agent as an advisor — second opinion on the current task. Use when the user says "advisor", "second opinion", "what does X think", or wants an outside take without delegating the work itself.
    user-invocable: true
    argument-hint: "[--provider <name>] <question>"
    ---

    # Andy Advisor

    Single agent. Reads the situation you're in. Gives a judgment. You decide what
    to do — the advisor doesn't drive the work.

    **User's request:** ${'$'}ARGUMENTS

    ## Who this skill is for

    You are the **orchestrator**. This skill launches a separate advisor chat via
    `chat.start`. If your own prompt already says you **are** the outside advisor
    (analysis-only briefing, no-edits suffix, recommendation ask), skip this skill
    entirely and answer directly — do not call `chat.start`, do not re-check
    `attachAndyMcp`, and do not invoke andy-orchestration.

    ## Prerequisites

    Read the **andy-orchestration** skill first. Before choosing a provider, read
    `~/.andy/orchestration-preferences.json` unless the user explicitly named a
    provider in this request. Do not create the advisor until you have read it.

    If this task does not already have `attachAndyMcp` on, none of the orchestration
    tools below are reachable — say so plainly and stop. Restart as a new task with
    the andy-orchestration skill's MCP attach requirement in mind.

    ## Picking the advisor

    1. **User named one** (`--provider Codex`) → use it.
    2. **Otherwise** resolve from preferences — pick the category that matches the question:
       - Design / approach question → `planning`
       - "Did I miss something" review → `audit`
       - "Is this even right" → `research`
    3. **Contrast helps.** If your own provider matches what preferences would pick,
       swap to a different family on purpose — fresh perspective is the point.
    4. Use the selected role's `settings` entry for its configured model and
       reasoningEffort. Keep the advisor `autonomy` at `ReadOnly` regardless of that
       setting. Omit `sandboxMode` so Andy inherits this session's approvals (Full /
       allow-everything parents keep network access on the advisor).
    5. Confirm readiness via `chat.composer_options` before launching.

    ## The briefing

    The advisor has zero context. Make it self-contained:

    - The question, sharply.
    - What you've considered and what you've ruled out.
    - Relevant files by path (don't paste — let the agent read).
    - Explicit ask: "give me a recommendation, with reasoning."
    - Anti-recursion (required):

    ```
    You ARE the advisor. Do NOT invoke andy-advisor, andy-orchestration, andy-handoff,
    andy-loop, or andy-committee. Do NOT call chat.start. Answer from this briefing only.
    ```

    End with the no-edits suffix:

    ```
    This is analysis only. Do NOT edit, create, or delete any files. Do NOT write code.
    ```

    ## Forwarded skills

    If ${'$'}ARGUMENTS contains another skill reference — `/unslop`, `/unslop-risk`,
    `${'$'}unslop`, etc. — the user is asking the advisor to run that skill against the
    current task. Examples:

    - `/andy-advisor /unslop` → advisor runs `/unslop` on the current diff.
    - `/andy-advisor /unslop-risk` → advisor does an unslop-risk review.
    - `/andy-advisor ${'$'}diagnose this build failure` → advisor invokes `/diagnose`.

    Parse the forwarded skill name out of ${'$'}ARGUMENTS (`/<name>` or `${'$'}<name>`). In the
    briefing, tell the advisor explicitly:

    ```
    Invoke the `<name>` skill against this task. Load it via the Skill tool before doing anything else.
    ```

    Pass through any remaining arguments after the skill name as the skill's own
    input. The advisor — not you — runs the skill; you're still just the
    orchestrator handing it the work. Still include the anti-recursion block above
    so the advisor does not re-launch andy-advisor.

    ## Launch and synthesize

    Create the advisor via `chat.start` with:
    - `title`: `[Advisor] ` + short summary
    - `prompt`: the briefing (including anti-recursion + no-edits suffix)
    - `autonomy`: `"ReadOnly"` (required — blocks auto-approved edits; omit
      `sandboxMode` so parent Full/allow-everything approvals inherit)
    - resolved `agent`

    Andy shows a clickable **Created [title]** spawn row in this transcript when
    `chat.start` succeeds — that is the link into the advisor thread. After launch,
    say the advisor is running and rely on that row (and the returned `id`) rather
    than a plain "check the other thread" with no link.

    Wait for it to finish (poll `chat.status`). Read its response. Synthesize for
    the user — the advisor's verdict + your recommendation.

    ## Persistent advisor

    If the user wants ongoing input ("keep this advisor for the next few
    decisions"), don't stop after the first reply. Send follow-ups with
    `chat.resume` when you need another take. Stop when the user says they're
    done, or when the topic shifts and a fresh context would serve better.
    """.trimIndent() + "\n"

internal val ANDY_COMMITTEE_SKILL: String =
    """
    ---
    name: andy-committee
    description: Form a committee of two high-reasoning agents to step back, do root cause analysis, and produce a plan. Use when stuck, looping, tunnel-visioning, or facing a hard planning problem.
    user-invocable: true
    argument-hint: "[--providers <a>,<b>] <problem context>"
    ---

    # Andy Committee

    Two agents from contrasting providers, fresh context, planning a solution in
    parallel. They stay alive for review after implementation.

    The purpose is to step back, not double down. The committee may propose a
    completely different approach.

    **User's additional context:** ${'$'}ARGUMENTS

    ## Prerequisites

    Read the **andy-orchestration** skill first. Before choosing committee members,
    read `~/.andy/orchestration-preferences.json` unless the user explicitly named
    providers in this request. Do not create committee agents until you have read it.

    Contrast is the point of a committee, so pick across providers deliberately
    using the configured preferences rather than hardcoded defaults. Confirm both
    members are ready via `chat.composer_options`.

    If this task does not already have `attachAndyMcp` on, none of the orchestration
    tools below are reachable — say so plainly and stop. Restart as a new task with
    the andy-orchestration skill's MCP attach requirement in mind.

    ## Composition

    Two members with different reasoning styles, selected from orchestration preferences:

    - one planning/research-strength provider (`planning` or `research`)
    - one contrasting high-reasoning provider (`audit` or `impl`, different family)

    Override only when the user explicitly asks for different members.

    Pass each selected role's configured model and reasoningEffort from the
    `settings` map. Committee members remain `autonomy: "ReadOnly"` regardless of
    configured permissions.

    ## Hard rules

    - **No edits.** Every prompt to a committee member ends with the no-edits suffix:

      ```
      This is analysis only. Do NOT edit, create, or delete any files. Do NOT write code.
      ```

      And every `chat.start` for a committee member uses `autonomy: "ReadOnly"`.

    - **Trust the wait.** Do not poll frantically, send hurry-ups, or interrupt.
      Long waits mean it found something worth thinking about. Poll `chat.status`
      every 15–30s.
    - **You are the middleman.** Drive plan → implement → review without yielding
      to the user, except for divergences that need their call.

    ## Phase 1: Plan

    Write a problem-level prompt:

    - High-level goal and acceptance criteria
    - Constraints
    - Symptoms (if a bug)
    - What you tried and why it failed
    - Explicit: "do root cause analysis"
    - Explicit: "state assumptions, ask why three levels deep, check whether you're patching a symptom or removing the problem"
    - The no-edits suffix

    Create both agents in parallel via `chat.start` with `[Committee] ` titles, the
    same prompt, and `autonomy: "ReadOnly"`. Wait for both — not just whichever
    finishes first.

    Read both responses. Challenge them — do not accept at face value:

    - "Why does happen? Symptom or cause?"
    - Verify any assumption the plan makes about the code.
    - "What did you consider and reject?"

    Send follow-ups (`chat.resume`) until the plan addresses root cause.

    Synthesize:

    - Convergence → unified plan.
    - Significant divergence → involve the user.

    Confirm the merged plan with both members. Multi-turn until consensus.

    ## Phase 2: Implement

    Default: implement yourself. If the user said **"delegate"**, launch one impl
    agent (omit `autonomy` so it inherits this task's dial) and pass the merged plan.

    The committee stays clean — not involved in implementation.

    ## Phase 3: Review

    Send the diff to the committee (still `autonomy: "ReadOnly"` + no-edits):

    > Implementation is done. Review changes against the plan. Flag drift or missing pieces.

    Apply feedback yourself, or send to the impl agent. Repeat 2 → 3 until consensus.

    After ~10 iterations without convergence, start a fresh committee with the full
    history of what was tried — the current committee's context may have drifted
    too far.
    """.trimIndent() + "\n"

internal val ANDY_SWARM_SKILL: String =
    """
    ---
    name: andy-swarm
    description: Single lead agent that decomposes a large task into N worktree-isolated workers, tracks them on Andy's kanban board, and incrementally merges results. Use when the user says "swarm", "fan out", "parallelize this", or wants many subagents on one large task.
    user-invocable: true
    argument-hint: "[--workers N] [--provider <Kind>] [--yes] [--cleanup] <task>"
    ---

    # Andy Swarm

    You are the **lead**. You decompose, spawn workers, wait, merge, and report.
    Workers do not talk to each other. You integrate.

    **User's arguments:** ${'$'}ARGUMENTS

    Cost note: say the effective concurrency once up front (prefs `swarm.workers`
    or `--workers`, plus this lead) so the user knows the spend.

    ## Prerequisites

    Read the **andy-orchestration** skill first. Before choosing providers or
    swarm defaults, read `~/.andy/orchestration-preferences.json` unless a CLI
    flag already pinned that value (`--provider`, `--workers`, `--yes`,
    `--cleanup`). Confirm readiness via `chat.composer_options`.

    If this task does not already have `attachAndyMcp` on, none of the orchestration
    or kanban tools below are reachable — say so plainly and stop. Restart as a new
    task with the andy-orchestration skill's MCP attach requirement in mind.

    ## Parsing arguments

    Resolve each setting as: CLI flag if present → else `swarm` block in
    preferences → else built-in default.

    - `--workers N` — concurrency cap (prefs `swarm.workers`, else **4**). Lead
      still decides total subtask count; this only limits how many run at once.
      Clamp to 1–16 if prefs are out of range.
    - `--provider <Kind>` — pin every worker to that AgentKind; otherwise route by
      role (`impl` default; `ui` / `research` when the subtask warrants it).
    - `--yes` — skip the approval pause after cards are written (prefs
      `swarm.skipApproval`, else false).
    - `--cleanup` — after the report, delete worker chats/worktrees you created
      (prefs `swarm.cleanup`, else false / leave them in place).
    - Remaining text is the task.

    ## Hard rules

    - **One worktree per worker** (`useWorktree: true`). You merge into a swarm base.
    - **Record the base SHA** at spawn time. Refuse to merge if the base moved under
      you unexpectedly (user commits mid-swarm).
    - **Incremental merge** as each worker finishes. Conflicts bounce back to that
      worker via `chat.resume` with the conflict text — do not take over their files.
    - **Build/tests gate merges.** Run the project's build/tests in the worker's
      worktree before merging. Failure → resume that worker with the output
      (max **2** retries), then move its card to Blocked and escalate.
    - **Wait with `chat.await`**, not a sleep/`chat.status` fan-out. Fallback only
      if `chat.await` is missing (older Andy): use the orchestration skill's
      15–30s poll loop.
    - **Blocked workers:** answer plan-covered questions via `chat.respond`.
      Anything outside the plan → escalate to the user.
    - Titles: `[Swarm] <short subtask>`.

    ## Phase 1: Decompose

    Read the task. Produce independent subtasks, each as file-set-disjoint as
    possible. Decide subtask count yourself; concurrency is capped by the
    resolved workers value (`--workers` / prefs / 4).

    ## Phase 2: Plan to board

    1. Resolve `projectId` (inherit from this chat / `project.list`).
    2. Adopt a parent card from provenance `kanbanCardId` if present; otherwise
       `kanban.card_create` a parent on the Todo (or Doing) lane with a shared
       `swarmRunId` (e.g. `swarm-<timestamp>`).
    3. Create one child card per subtask with `parentCardId` + the same `swarmRunId`.
    4. **Stop and wait for go-ahead** unless `--yes` or prefs `swarm.skipApproval`
       is true. Show the card titles and planned concurrency. Do not spawn until
       approved.

    ## Phase 3: Spawn

    Up to the resolved workers value concurrent via `chat.start`:

    - `useWorktree: true`
    - `notifyParentOnCompletion: true`
    - title `[Swarm] …`
    - provider from `--provider` or role routing (`impl` / `ui` / `research`)
    - pass the role's configured `model` and `reasoningEffort` when present
    - omit `autonomy` so workers inherit this lead's dial (unless a role's
      preferences set an explicit autonomy)

    After each start, `kanban.card_link_chat` the worker task id to its card.

    Keep a backlog of not-yet-spawned subtasks.

    ## Phase 4: Wait (do not poll)

    ```
    chat.await(taskIds: <active worker ids>, until: "any", timeoutSeconds: 120)
    ```

    - Returns when a worker finishes (Done/Error) or blocks.
    - On `timedOut: true`, re-arm with the same set.
    - Only call `chat.list` / `chat.status` if a re-arm result looks inconsistent.

    You may also receive a queued follow-up ("worker `…` finished: …") when idle —
    treat that the same as an await hit for that worker.

    ## Phase 5: Handle the returned worker

    **Blocked** → answer from the plan (`chat.respond`) or escalate (decision 10).

    **Terminal (Done/Error):**
    1. Run project build/tests in that worker's worktree.
    2. On failure: `chat.resume` with the output; count toward the 2-retry budget;
       then card → Blocked lane (`kanban.card_move` or `kanban.lane_set_role` + move)
       and escalate.
    3. On pass: merge its branch into the swarm base. On conflict, `chat.resume`
       that worker with the conflict (do not merge yourself).
    4. Refill the concurrency slot from the backlog; `chat.await` again on the
       new active set.

    ## Phase 6: Report

    Summarize merged vs blocked subtasks, worker task ids, worktree paths, and
    branches. Leave worktrees and chats unless `--cleanup` or prefs
    `swarm.cleanup` is true.

    If `chat.await` or `kanban.*` tools are missing, say which Andy version feature
    is required and fall back to the orchestration poll loop / manual board notes.
    """.trimIndent() + "\n"

internal val GH_SHIP_PR_SKILL: String =
    """
    ---
    name: gh-ship-pr
    description: >-
      End-to-end GitHub pull request shipping and babysitting. Use when asked to
      ship, babysit, monitor, fix, open, or merge a PR; get a PR merge-ready; triage
      review comments (human or bot); fix CI/check failures; resolve merge conflicts;
      or respond on PR threads. Validates feedback and test failures before changing
      code, replies on every actionable thread with the fix or why it does not apply,
      then merges through the repository's normal protections unless the user opts out.
    ---

    # GitHub PR Shipping

    Get a PR from current work to merged. This skill replaces the older `babysit` workflow — use `gh-ship-pr` (or `/gh-ship-pr`) for both shipping new work and babysitting an existing PR.

    ## Core Rules

    - Treat invocation as merge authorization by default. Continue through merging once clean criteria are satisfied unless the user explicitly says not to merge.
    - Do not stop after checks turn green. Refresh feedback one last time, then merge through the repository's normal path.
    - Keep all review and CI feedback on the same PR. Do not open follow-up PRs for feedback on an open PR.
    - Preserve user work. Inspect `git status --short`, staged changes, untracked files, current branch, and remotes before committing. Include only changes that belong to this PR.
    - Use GitHub plugin tools when available (`github:yeet`, `github:gh-address-comments`, `github:gh-fix-ci`). Fall back to `gh` CLI when connector coverage is missing.
    - Never bypass branch protection, dismiss reviews, force-merge, or resolve a thread unless the concern is fixed, answered, outdated, or explicitly non-actionable.
    - While CI, review, or mergeability waits are in progress, keep polling issue comments, review comments, review submissions, review threads, and checks. Do not watch checks alone for long stretches.
    - Do not merge, enable auto-merge, or enter a merge queue while relevant checks are pending, while bot/AI review is still expected, or while unresolved actionable feedback exists. Treat non-required checks as relevant unless the user says they may be ignored.
    - Do not claim future monitoring unless a real mechanism exists (auto-merge, merge queue, automation). Otherwise report the exact pending state.
    - Never change CI workflows/checks just to make failures pass, and never make unrelated code changes to green a PR. If that would be required, report back instead.

    ## Validate Review Comments Before Acting

    For every unresolved comment or review thread (human, Bugbot, or other bot):

    1. **Fetch efficiently** — filter to unresolved threads first. Read only each comment body and the minimum location/URL needed to act; do not ingest entire JSON payloads.
    2. **Classify** — actionable, duplicate/outdated, non-actionable, or blocked by product/user judgment.
    3. **Validate before coding** — confirm the comment is correct, still applies to the current diff, and is consistent with the user's request and repo patterns. Carefully validate Bugbot and other bot findings; only act on valid ones.
    4. **Do not blindly apply feedback** — if the suggestion is incorrect, stale, overly broad, or out of scope, do not implement it.

    ## Respond on the PR for Every Thread

    Always leave a reply on the thread before resolving it:

    - **Fix applied** — briefly state what changed and point to the commit or diff hunk. Then push, re-verify, and resolve the thread.
    - **Does not apply** — explain why: outdated by later commits, incorrect analysis, out of scope, intentional/by design, or needs a product decision. Do not resolve until the explanation is posted.
    - **Unsure** — say what you checked and what remains ambiguous; ask only when genuinely blocked.

    Resolve a GitHub review thread only after the fix or explanation is on the PR and no further action is required.

    ## Validate Test and CI Failures Before Fixing

    For every failing required or relevant check:

    1. **Read the failing job log** — identify the exact test/assertion/error, not just the job name.
    2. **Determine causation** — is this failure introduced by this PR, pre-existing on the base branch, flaky, or environmental? If it may be unrelated, compare against the base branch or merge latest base; another merged PR may have already fixed it.
    3. **Confirm it is not a regression you introduced** — reproduce locally when practical. Prefer fixing the product bug over weakening or deleting tests. Only change a test when the test itself is wrong.
    4. **Stay in scope** — fix only failures caused by this PR's changes. If a fix would require out-of-scope work or CI surgery, report the blocker instead of guessing.
    5. **Verify the fix** — run targeted local checks, commit, push, and re-watch CI until mergeable and green.

    If a failure is clearly flaky or infrastructure-related, rerun once if allowed. If it repeats, report the blocker.

    ## Resolve Merge Conflicts

    When the branch is not mergeable:

    - Resolve conflicts intelligently, preserving the intent and correctness of both this branch and the base branch.
    - If intents genuinely conflict, abort the merge and ask for clarification.

    ## Workflow

    1. **Orient locally** — repository, base branch, current branch, remotes, dirty state. Review the diff enough for an accurate commit message and PR summary. Run fast local checks before publishing when practical.

    2. **Commit and publish** — if on a protected base branch, create a feature branch (`codex/` prefix or repo convention). Stage intended files only, commit, push, and create or reuse the PR. Write a title/body with change summary, tests run, and known risks.

    3. **Build live PR state** — metadata, mergeability, review decision, unresolved threads, issue comments, review comments, bot comments, status checks. Treat AI/bot reviewers as first-class. Prefer thread-aware reads; use GraphQL for thread IDs and resolution state when REST is insufficient. Track comment IDs and timestamps; on every refresh, look for new feedback since the last snapshot.

    4. **Triage feedback** — apply **Validate Review Comments** and **Respond on the PR** for each thread. Implement the smallest correct fix for validated items; push follow-up commits to the same branch.

    5. **Fix CI** — apply **Validate Test and CI Failures**. Watch with `gh pr checks --watch` or GitHub tools while continuing to poll for new review feedback.

    6. **Repeat until clean** — every push or long wait triggers a full refresh. New feedback or failures reset the loop. After the final push, wait for replacement checks and a reasonable bot/human review window. Before merging, do one last feedback refresh so late comments are not missed. Continue until actionable feedback is resolved, relevant checks pass, the branch is mergeable, required reviews are satisfied, and the PR is not a draft.

    7. **Merge** — merge through the repository's normal path once step 6 is satisfied. Honor merge queue and branch protection. Use the repo's preferred merge method. Do not use auto-merge to skip pending checks or expected feedback unless that is the repo's required flow. After merging, verify state is `MERGED` and report the URL, merge method, notable fixes, and checks that passed.

    ## Useful `gh` Patterns

    ```bash
    gh pr status
    gh pr view --json number,url,state,isDraft,mergeStateStatus,reviewDecision,statusCheckRollup
    gh pr checks --watch
    gh run view --log-failed
    gh pr merge --auto --delete-branch
    ```

    List review threads with IDs:

    ```bash
    gh api graphql \
      -F owner="${'$'}OWNER" -F repo="${'$'}REPO" -F number="${'$'}PR_NUMBER" \
      -f query='query(${'$'}owner:String!,${'$'}repo:String!,${'$'}number:Int!){repository(owner:${'$'}owner,name:${'$'}repo){pullRequest(number:${'$'}number){reviewThreads(first:100){nodes{id isResolved isOutdated comments(first:20){nodes{id author{login} body path line originalLine createdAt}}}}}}}'
    ```

    Resolve an addressed thread:

    ```bash
    gh api graphql \
      -F thread="${'$'}THREAD_ID" \
      -f query='mutation(${'$'}thread:ID!){resolveReviewThread(input:{threadId:${'$'}thread}){thread{id isResolved}}}'
    ```
    """.trimIndent() + "\n"
