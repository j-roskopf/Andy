package app.andy.ui.actions

import app.andy.ui.components.Lucide

/** Project-scoped destinations available from the floating project navigator. */
enum class ProjectCanvas(val label: String, val icon: String) {
    Chat("Chat", Lucide.MessageSquare),
    Timeline("Timeline", Lucide.AlignJustify),
    Tasks("Tasks", Lucide.Check),
    Artifacts("Artifacts", Lucide.Folder),
    Automations("Automations", Lucide.RefreshCw),
    Kanban("Kanban", Lucide.LayoutGrid),
    Runbook("Runbook", Lucide.FileText),
    Scratchpad("Scratchpad", Lucide.Pencil),
    Worktrees("Worktrees", Lucide.GitBranch),
    ;

    val key: String get() = name.lowercase()

    companion object {
        fun fromKey(key: String?): ProjectCanvas? =
            entries.firstOrNull { it.key == key?.lowercase() }
    }
}
