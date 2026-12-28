package app.andy.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class SubagentStatus(val label: String) {
    Queued("Queued"),
    Running("Running"),
    NeedsInput("Needs input"),
    Done("Done"),
    Failed("Failed"),
    ;

    val isActive: Boolean
        get() = this == Queued || this == Running || this == NeedsInput
}

/**
 * Unified representation of a subagent spawned by a chat, whether backed by an Andy child
 * [AgentTask] (via `chat.start` / `parentChatTaskId`) or a provider-native subagent tool call
 * (Claude Code `Agent`/`Task`, Cursor `Task`/`Subagent`, Codex `spawn_agent`, etc.).
 */
data class SubagentEntry(
    val id: String,
    val name: String,
    val type: String?,
    val instructionsPreview: String,
    val instructions: String,
    val output: String? = null,
    val rawDetail: String? = null,
    val status: SubagentStatus,
    val errorMessage: String? = null,
    val startedAtMillis: Long? = null,
    val endedAtMillis: Long? = null,
    val toolCallId: String? = null,
    val linkedTaskId: String? = null,
    val linkedProjectId: String? = null,
    val linkedAgent: AgentKind? = null,
    val modelLabel: String? = null,
    val branchName: String? = null,
)

data class SubagentSummary(
    val entries: List<SubagentEntry>,
    /**
     * Spawn results that could not be unambiguously matched to one outstanding spawn call.
     * Kept out of [entries] so agent counts stay accurate while their output remains visible.
     */
    val unpairedResults: List<SubagentEntry> = emptyList(),
) {
    val totalCount: Int get() = entries.size
    val isEmpty: Boolean get() = entries.isEmpty()
    val isNotEmpty: Boolean get() = entries.isNotEmpty()
    val runningCount: Int get() = entries.count { it.status == SubagentStatus.Running || it.status == SubagentStatus.Queued }
    val needsInputCount: Int get() = entries.count { it.status == SubagentStatus.NeedsInput }
    val doneCount: Int get() = entries.count { it.status == SubagentStatus.Done }
    val failedCount: Int get() = entries.count { it.status == SubagentStatus.Failed }
    val hasActive: Boolean get() = runningCount > 0 || needsInputCount > 0

    val badgeLabel: String
        get() = when (totalCount) {
            1 -> "1 agent"
            else -> "$totalCount agents"
        }

    /** Short live status summary shown alongside [badgeLabel] in the chat window. */
    val statusHint: String?
        get() = when {
            entries.isEmpty() -> null
            needsInputCount > 0 && runningCount > 0 -> "$runningCount running · $needsInputCount needs input"
            needsInputCount > 0 -> "$needsInputCount needs input"
            runningCount > 0 -> "$runningCount running"
            failedCount == totalCount -> if (totalCount == 1) "failed" else "$failedCount failed"
            failedCount > 0 -> "$doneCount done · $failedCount failed"
            else -> "done"
        }

    /** Longer breakdown used in the Subagents side-pane header. */
    val headerSubtitle: String
        get() {
            if (entries.isEmpty()) return "No subagents"
            val parts = buildList {
                if (runningCount > 0) add("$runningCount running")
                if (needsInputCount > 0) add("$needsInputCount needs input")
                if (doneCount > 0) add("$doneCount done")
                if (failedCount > 0) add("$failedCount failed")
            }
            return if (parts.isEmpty()) badgeLabel else "$badgeLabel · ${parts.joinToString(", ")}"
        }
}

object AgentSubagents {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val inputHeaderRegex = Regex("""(?m)^### Input\s*$""")
    private val outputHeaderRegex = Regex("""(?m)^### Output\s*$""")
    private val instructionKeys = listOf("prompt", "instructions", "message", "description")
    private val markdownBulletStartRegex = Regex("""^- \*\*([^*:]+):\*\*\s*(.*)$""")
    private val fenceLineRegex = Regex("""^(`{3,}|~{3,})""")

    fun collect(
        events: List<AgentEvent>,
        knownTasks: List<AgentTask>,
        currentTaskId: String?,
    ): SubagentSummary {
        val tasksById = knownTasks.associateBy { it.id }
        val unmatchedResults = events
            .filterIsInstance<AgentEvent.ToolResult>()
            .filter { AgentSpawnPresentation.isAgentSpawn(it.toolName, it.summary, it.detail) }
            .toMutableList()

        val entries = mutableListOf<SubagentEntry>()
        val seenIds = mutableSetOf<String>()
        val linkedTaskIds = mutableSetOf<String>()

        val spawnCalls = events
            .filterIsInstance<AgentEvent.ToolCall>()
            .filter { AgentSpawnPresentation.isAgentSpawn(it.toolName, it.summary, it.detail) }

        var unpairedCallCount = spawnCalls.size
        val unpairedByName = spawnCalls
            .groupingBy { it.toolName.lowercase() }
            .eachCount()
            .toMutableMap()
        spawnCalls.forEachIndexed { index, call ->
            val nameKey = call.toolName.lowercase()
            val resultIndex = pairResultIndex(
                call = call,
                results = unmatchedResults,
                unpairedCallCount = unpairedCallCount,
                unpairedSameNameCount = unpairedByName[nameKey] ?: 0,
            )
            val pairedResult = if (resultIndex != null) unmatchedResults.removeAt(resultIndex) else null
            if (pairedResult != null) {
                unpairedCallCount--
                unpairedByName[nameKey] = (unpairedByName[nameKey] ?: 1) - 1
            }

            val combinedSummary = listOf(call.summary, pairedResult?.summary.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString("\n")
            val combinedDetail = listOf(call.detail, pairedResult?.detail.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString("\n")

            val parsed = AgentSpawnPresentation.parse(call.toolName, combinedSummary, combinedDetail)
            val resolvedTaskId = AgentSpawnPresentation.resolveTaskId(
                spawn = parsed,
                candidates = knownTasks,
                excludeTaskId = currentTaskId,
            )
            val linkedTask = resolvedTaskId?.let { tasksById[it] }

            val entry = if (linkedTask != null) {
                linkedTaskIds += linkedTask.id
                entryFromTask(
                    task = linkedTask,
                    parsed = parsed,
                    toolCallId = call.toolCallId,
                )
            } else {
                entryFromToolCall(
                    call = call,
                    pairedResult = pairedResult,
                    parsed = parsed,
                    index = index,
                )
            }
            if (seenIds.add(entry.id)) {
                entries += entry
            }
        }

        val fallbackChildren = AgentSpawnPresentation.childrenOfParent(currentTaskId, knownTasks)
            .filter { it.id !in linkedTaskIds }
        fallbackChildren.forEach { child ->
            val entry = entryFromTask(
                task = child,
                parsed = AgentSpawnPresentation.fromTask(child),
                toolCallId = null,
            )
            if (seenIds.add(entry.id)) {
                entries += entry
            }
        }

        val unpairedResultEntries = unmatchedResults
            .mapIndexed { index, result -> index to result }
            .filter { (_, result) ->
                val resultTaskId = AgentSpawnPresentation.parse(result.toolName, result.summary, result.detail).taskId
                // If a child chat entry already represents this task, its status/output is already shown.
                resultTaskId == null || resultTaskId !in seenIds
            }
            .map { (index, result) -> entryFromUnpairedResult(result, index) }

        return SubagentSummary(entries = entries, unpairedResults = unpairedResultEntries)
    }

    fun statusOf(task: AgentTask): SubagentStatus = when {
        task.needsInput || task.status == AgentStatus.Blocked -> SubagentStatus.NeedsInput
        task.isQueued -> SubagentStatus.Queued
        task.status == AgentStatus.Working -> SubagentStatus.Running
        task.status == AgentStatus.Error -> SubagentStatus.Failed
        task.status == AgentStatus.Done -> SubagentStatus.Done
        else -> SubagentStatus.Queued
    }

    private fun entryFromTask(
        task: AgentTask,
        parsed: AgentSpawnPresentation.Spawn,
        toolCallId: String?,
    ): SubagentEntry {
        val fullPrompt = task.prompt.trim().ifBlank { parsed.instructions }
        val preview = firstMeaningfulLine(fullPrompt).ifBlank { parsed.instructions }
        val name = task.title.trim().ifBlank { parsed.name }.ifBlank { "agent" }
        val type = parsed.type?.takeIf { it.isNotBlank() } ?: task.agent.cliName
        val model = task.model?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        return SubagentEntry(
            id = task.id,
            name = name,
            type = type,
            instructionsPreview = preview,
            instructions = fullPrompt,
            output = task.completedResultText?.takeIf { it.isNotBlank() },
            rawDetail = null,
            status = statusOf(task),
            errorMessage = task.errorMessage?.takeIf { it.isNotBlank() },
            startedAtMillis = task.startedAtMillis ?: task.createdAtMillis,
            endedAtMillis = task.finishedAtMillis,
            toolCallId = toolCallId,
            linkedTaskId = task.id,
            linkedProjectId = task.projectId,
            linkedAgent = task.agent,
            modelLabel = model,
            branchName = task.branchName?.takeIf { it.isNotBlank() },
        )
    }

    private fun entryFromToolCall(
        call: AgentEvent.ToolCall,
        pairedResult: AgentEvent.ToolResult?,
        parsed: AgentSpawnPresentation.Spawn,
        index: Int,
    ): SubagentEntry {
        val (inputSection, detailOutputSection) = splitInputAndOutput(call.detail)
        val resultOutput = pairedResult?.detail?.trim()?.takeIf { it.isNotBlank() }
        val output = resultOutput ?: detailOutputSection?.takeIf { it.isNotBlank() }

        val fullInstructions = extractFullInstructions(inputSection)
            ?: extractFullInstructions(call.detail)
            ?: extractFullInstructions(call.summary)
            ?: parsed.instructions

        val preview = parsed.instructions.ifBlank { firstMeaningfulLine(fullInstructions) }
        val isFailed = call.state == AgentToolState.Failed || pairedResult?.isError == true
        val status = when {
            isFailed -> SubagentStatus.Failed
            pairedResult != null || call.state == AgentToolState.Completed -> SubagentStatus.Done
            call.state == AgentToolState.InProgress -> SubagentStatus.Running
            else -> SubagentStatus.Queued
        }
        val errorMessage = if (isFailed) {
            pairedResult?.detail?.takeIf { it.isNotBlank() }
                ?: pairedResult?.summary?.takeIf { it.isNotBlank() }
                ?: output
                ?: call.detail.takeIf { it.isNotBlank() }
                ?: "Subagent failed"
        } else {
            null
        }
        val id = call.toolCallId?.takeIf { it.isNotBlank() } ?: "spawn-$index-${call.atMillis}"
        return SubagentEntry(
            id = id,
            name = parsed.name,
            type = parsed.type,
            instructionsPreview = preview,
            instructions = fullInstructions,
            output = output?.takeUnless { isFailed && it == errorMessage },
            rawDetail = call.detail.trim().takeIf { it.isNotBlank() },
            status = status,
            errorMessage = errorMessage,
            startedAtMillis = call.startedAtMillis ?: call.atMillis,
            endedAtMillis = call.endedAtMillis ?: pairedResult?.atMillis,
            toolCallId = call.toolCallId,
        )
    }

    private fun entryFromUnpairedResult(
        result: AgentEvent.ToolResult,
        index: Int,
    ): SubagentEntry {
        val parsed = AgentSpawnPresentation.parse(result.toolName, result.summary, result.detail)
        val text = result.detail.trim().takeIf { it.isNotBlank() }
            ?: result.summary.trim()
        return SubagentEntry(
            id = "result-$index-${result.atMillis}",
            name = parsed.name.ifBlank { result.toolName?.trim().orEmpty().ifBlank { "Subagent result" } },
            type = parsed.type,
            instructionsPreview = parsed.instructions.ifBlank { firstMeaningfulLine(result.summary) },
            instructions = parsed.instructions,
            output = text.takeIf { it.isNotBlank() && !result.isError },
            rawDetail = result.detail.trim().takeIf { it.isNotBlank() },
            status = if (result.isError) SubagentStatus.Failed else SubagentStatus.Done,
            errorMessage = if (result.isError) text.ifBlank { "Subagent failed" } else null,
            startedAtMillis = null,
            endedAtMillis = result.atMillis,
            toolCallId = null,
        )
    }

    private fun pairResultIndex(
        call: AgentEvent.ToolCall,
        results: List<AgentEvent.ToolResult>,
        unpairedCallCount: Int,
        unpairedSameNameCount: Int,
    ): Int? {
        val nameMatches = results.indices.filter { index ->
            results[index].toolName.equals(call.toolName, ignoreCase = true)
        }
        // Same-name spawn calls can finish out of order, so only trust a sole name match when
        // no other call with that tool name is still awaiting a result.
        if (nameMatches.size == 1 && unpairedSameNameCount == 1) return nameMatches.single()
        // Only fall back to a lone unnamed result when this is the sole spawn call still lacking a
        // result. Never pair a result with a different known tool name or guess between multiple
        // outstanding calls, which would cross-link parallel spawn calls.
        if (
            nameMatches.isEmpty() &&
            results.size == 1 &&
            unpairedCallCount == 1 &&
            results[0].toolName.isNullOrBlank()
        ) {
            return 0
        }
        return null
    }

    internal fun splitInputAndOutput(detail: String): Pair<String, String?> {
        val trimmed = detail.trim()
        if (trimmed.isEmpty()) return "" to null

        val sepIndex = trimmed.indexOf(AcpToolCallPresentation.DetailSeparator)
        if (sepIndex >= 0) {
            val input = trimmed.substring(0, sepIndex).trim()
            val output = trimmed.substring(sepIndex + AcpToolCallPresentation.DetailSeparator.length).trim()
            return input to output.takeIf { it.isNotBlank() }
        }

        val outputMatch = outputHeaderRegex.find(trimmed)
        if (outputMatch != null) {
            val beforeOutput = trimmed.substring(0, outputMatch.range.first).trim()
            val input = inputHeaderRegex.replaceFirst(beforeOutput, "").trim()
            val output = trimmed.substring(outputMatch.range.last + 1).trim()
            return input to output.takeIf { it.isNotBlank() }
        }

        return trimmed to null
    }

    internal fun extractFullInstructions(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        // 1. Direct JSON payload (whole blob or JSON line)
        parseJsonObject(trimmed)?.let { obj ->
            instructionKeys.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            }?.let { return it }
        }
        trimmed.lineSequence().forEach { line ->
            val candidate = line.trim()
            if (candidate.startsWith("{")) {
                parseJsonObject(candidate)?.let { obj ->
                    instructionKeys.firstNotNullOfOrNull { key ->
                        (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                    }?.let { return it }
                }
            }
        }

        // 2. Rendered markdown bullets from AcpToolCallPresentation.renderJsonMarkdown:
        //    "- **prompt:** ...\n  ```\n  multi-line prompt\n  ```"
        extractMarkdownField(trimmed, instructionKeys)?.let { return it }

        return null
    }

    private fun extractMarkdownField(text: String, keys: List<String>): String? {
        val lines = text.replace("\r\n", "\n").split('\n')
        val extracted = linkedMapOf<String, String>()
        var i = 0
        while (i < lines.size) {
            val match = markdownBulletStartRegex.matchEntire(lines[i])
            if (match == null) {
                i++
                continue
            }
            val key = match.groupValues[1].trim().lowercase().replace(' ', '_')
            val inlineValue = match.groupValues[2].trim()
            val bodyLines = mutableListOf<String>()
            if (inlineValue.isNotBlank()) bodyLines += inlineValue
            var j = i + 1
            while (j < lines.size && !markdownBulletStartRegex.matches(lines[j]) && !lines[j].startsWith("### ")) {
                bodyLines += lines[j].removePrefix("  ")
                j++
            }
            val cleaned = stripSingleCodeFence(bodyLines.joinToString("\n").trim())
            if (cleaned.isNotBlank() && !extracted.containsKey(key)) {
                extracted[key] = cleaned
            }
            i = j
        }
        return keys.firstNotNullOfOrNull { key -> extracted[key] }
    }

    private fun stripSingleCodeFence(text: String): String {
        val lines = text.split('\n')
        if (lines.size < 2) return text
        val first = lines.first().trim()
        val last = lines.last().trim()
        val openFence = fenceLineRegex.find(first)?.groupValues?.getOrNull(1) ?: return text
        if (last == openFence || (last.all { it == openFence[0] } && last.length >= openFence.length)) {
            return lines.subList(1, lines.size - 1).joinToString("\n").trim()
        }
        return text
    }

    private fun parseJsonObject(text: String): JsonObject? {
        if (!text.startsWith("{")) return null
        return runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
    }

    private fun firstMeaningfulLine(text: String): String =
        text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
}
