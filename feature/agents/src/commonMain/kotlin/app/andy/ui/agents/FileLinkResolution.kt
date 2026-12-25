package app.andy.ui.agents

import app.andy.model.HostFileDocument
import app.andy.model.HostFileInspection
import app.andy.model.HostSearchMode
import app.andy.service.HostFileService

/** One-shot request to preview a markdown file link, jumped to from assistant/tool text. */
internal data class FileLinkPreviewState(
    val requestedPath: String,
    val loading: Boolean = true,
    val document: HostFileDocument? = null,
    /** Unsaved edits typed into the preview editor, kept across failed saves so they are never lost. */
    val draft: String? = null,
    val error: String? = null,
    /** Side-pane header label — "Skill" when opened from a transcript skill link. */
    val title: String = "Code",
)

/** Outcome of resolving a clicked markdown file link. */
internal sealed interface FileLinkResolution {
    /** File exists and is renderable as text/code — open in Andy's preview pane. */
    data class OpenInViewer(val state: FileLinkPreviewState) : FileLinkResolution

    /** File exists and is non-text or a directory — reveal in the platform Finder / Explorer. */
    data class RevealExternally(val path: String) : FileLinkResolution

    /** Link could not be resolved or read. */
    data class Error(val state: FileLinkPreviewState) : FileLinkResolution
}

private val WindowsDriveRegex = Regex("""^[A-Za-z]:[\\/]""")
private val WindowsFileUriLeadSlashRegex = Regex("""^/[A-Za-z]:[\\/]""")
private val TrailingLineColRegex = Regex("""^(.*):(\d+)(?::(\d+))?$""")
private val PercentEncodedRegex = Regex("""%[0-9A-Fa-f]{2}""")

internal fun isAbsoluteHostPath(path: String): Boolean =
    path.startsWith("/") || path == "~" || path.startsWith("~/") || path.startsWith("~\\") || WindowsDriveRegex.containsMatchIn(path)

/**
 * Extracts normalized candidate filesystem paths from a markdown link href, handling
 * `file://` URIs (including percent-encoded spaces and Windows `/C:/...` paths),
 * `#L10`-style fragments, and `:line(:col)` suffixes.
 */
internal fun extractFileLinkPaths(uri: String): List<String> {
    val trimmed = uri.trim()
    if (trimmed.isEmpty()) return emptyList()
    val withoutFragment = trimmed.substringBefore('#').trim()
    if (withoutFragment.isEmpty()) return emptyList()

    val basePaths = LinkedHashSet<String>()
    if (withoutFragment.startsWith("file:", ignoreCase = true)) {
        val withoutQuery = withoutFragment.substringBefore('?')
        val afterScheme = withoutQuery.substring("file:".length)
        val isLocalHostUri = withoutQuery.startsWith("file://localhost/", ignoreCase = true)
        val rawPath = when {
            isLocalHostUri -> withoutQuery.substring("file://localhost".length)
            afterScheme.startsWith("//") -> afterScheme.substring(2)
            else -> afterScheme
        }
        if (rawPath.isNotBlank()) {
            val decoded = percentDecodeUtf8(rawPath)
            val normalized = when {
                // Preserve URI authority as a Windows UNC path (e.g. file://server/share/file.pdf).
                afterScheme.startsWith("//") &&
                    !isLocalHostUri &&
                    !decoded.startsWith("/") &&
                    !WindowsDriveRegex.containsMatchIn(decoded) -> "//$decoded"
                WindowsFileUriLeadSlashRegex.containsMatchIn(decoded) -> decoded.drop(1)
                else -> decoded
            }
            if (normalized.isNotBlank()) basePaths.add(normalized)
        }
    } else {
        basePaths.add(withoutFragment)
        if (PercentEncodedRegex.containsMatchIn(withoutFragment)) {
            val decoded = percentDecodeUtf8(withoutFragment)
            if (decoded.isNotBlank()) basePaths.add(decoded)
        }
    }

    val expanded = LinkedHashSet<String>()
    for (path in basePaths) {
        expanded.add(path)
        val match = TrailingLineColRegex.matchEntire(path)
        if (match != null) {
            val stripped = match.groupValues[1]
            if (stripped.isNotBlank() && !stripped.matches(Regex("""^[A-Za-z]$"""))) {
                expanded.add(stripped)
            }
        }
    }
    return expanded.toList()
}

/**
 * Resolves a clicked markdown file link against the task's project directories.
 * Renderable text/code files return [FileLinkResolution.OpenInViewer]; non-text files
 * and directories return [FileLinkResolution.RevealExternally] so they open in the
 * platform Finder / Explorer instead of rendering binary gibberish.
 */
internal suspend fun resolveFileLink(
    hostFiles: HostFileService,
    roots: List<String>,
    uri: String,
    title: String = "Code",
): FileLinkResolution {
    val cleanedPaths = extractFileLinkPaths(uri)
    val primaryCleaned = cleanedPaths.firstOrNull()
        ?: return FileLinkResolution.Error(
            FileLinkPreviewState(requestedPath = uri, loading = false, error = "Not a file link.", title = title),
        )

    val candidates = LinkedHashSet<String>()
    for (cleaned in cleanedPaths) {
        if (isAbsoluteHostPath(cleaned)) {
            candidates.add(cleaned)
        } else {
            roots.forEach { root ->
                candidates.add(root.trimEnd('/', '\\') + "/" + cleaned.trimStart('/', '\\'))
            }
        }
    }

    for (candidate in candidates) {
        resolveInspectedPath(hostFiles, candidate, title)?.let { return it }
    }

    val fileNames = cleanedPaths
        .map { it.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') }
        .filter { it.isNotBlank() }
        .distinct()
    for (fileName in fileNames) {
        val hit = runCatching {
            hostFiles.search(fileName, HostSearchMode.FileName, roots.ifEmpty { listOf(".") }, limit = 5)
                .firstOrNull { it.path.substringAfterLast('/').substringAfterLast('\\') == fileName }
        }.getOrNull()
        if (hit != null) {
            resolveInspectedPath(hostFiles, hit.path, title)?.let { return it }
        }
    }

    return FileLinkResolution.Error(
        FileLinkPreviewState(
            requestedPath = primaryCleaned,
            loading = false,
            error = "Could not find \"$primaryCleaned\" in this task's project.",
            title = title,
        ),
    )
}

private suspend fun resolveInspectedPath(
    hostFiles: HostFileService,
    path: String,
    title: String,
): FileLinkResolution? {
    val inspection = runCatching { hostFiles.inspect(path) }.getOrDefault(HostFileInspection.Missing)
    return when (inspection) {
        HostFileInspection.Missing -> null
        is HostFileInspection.Directory -> FileLinkResolution.RevealExternally(inspection.path)
        is HostFileInspection.NonText -> FileLinkResolution.RevealExternally(inspection.path)
        is HostFileInspection.Text -> {
            runCatching { hostFiles.read(inspection.path) }.fold(
                onSuccess = { doc ->
                    FileLinkResolution.OpenInViewer(
                        FileLinkPreviewState(
                            requestedPath = doc.path,
                            loading = false,
                            document = doc,
                            title = title,
                        ),
                    )
                },
                onFailure = { error ->
                    FileLinkResolution.Error(
                        FileLinkPreviewState(
                            requestedPath = inspection.path,
                            loading = false,
                            error = error.message ?: "Could not read \"${inspection.path}\".",
                            title = title,
                        ),
                    )
                },
            )
        }
    }
}

internal fun percentDecodeUtf8(input: String): String {
    if ('%' !in input) return input
    val out = StringBuilder(input.length)
    val pending = ArrayList<Byte>()
    fun flushPending() {
        if (pending.isNotEmpty()) {
            out.append(pending.toByteArray().decodeToString())
            pending.clear()
        }
    }
    var i = 0
    while (i < input.length) {
        val ch = input[i]
        if (ch == '%' && i + 2 < input.length) {
            val hi = hexDigit(input[i + 1])
            val lo = hexDigit(input[i + 2])
            if (hi >= 0 && lo >= 0) {
                pending.add(((hi shl 4) or lo).toByte())
                i += 3
                continue
            }
        }
        flushPending()
        out.append(ch)
        i++
    }
    flushPending()
    return out.toString()
}

private fun hexDigit(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}
