package app.andy.desktop.service

import app.andy.model.HostFileDocument
import app.andy.model.HostFileEntry
import app.andy.model.HostFileInspection
import app.andy.model.HostFileSaveResult
import app.andy.model.HostIndexStatus
import app.andy.model.HostSearchMatchKind
import app.andy.model.HostSearchMode
import app.andy.model.HostSearchResult
import app.andy.service.CommandResult
import app.andy.service.HostFileService
import io.methvin.watcher.DirectoryChangeEvent
import io.methvin.watcher.DirectoryWatcher
import io.methvin.watcher.visitor.FileTreeVisitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.name

class DesktopHostFileService(
    private val indexDir: File = File(System.getProperty("user.home"), ".andy/file-index"),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val revealFile: (File) -> Unit = ::revealHostFileInFileManager,
) : HostFileService {
    private val roots = ConcurrentHashMap<String, RootIndex>()
    private val statuses = ConcurrentHashMap<String, MutableStateFlow<HostIndexStatus>>()
    private val watchers = ConcurrentHashMap<String, WatchHandle>()

    override suspend fun list(path: String): List<HostFileEntry> = withContext(Dispatchers.IO) {
        val dir = resolveHostFile(path)
        dir.listFiles()
            ?.map { it.toHostFileEntry() }
            ?.sortedWith(compareByDescending<HostFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            .orEmpty()
    }

    override suspend fun read(path: String): HostFileDocument = withContext(Dispatchers.IO) {
        val file = resolveHostFile(path)
        val bytes = file.readBytes()
        val charset = detectCharset(bytes)
        HostFileDocument(
            path = file.absolutePath,
            content = bytes.toString(charset),
            modifiedMillis = file.lastModified(),
            sizeBytes = file.length(),
            charset = charset.name(),
            languageHint = languageHintForFile(file),
        )
    }

    override suspend fun inspect(path: String): HostFileInspection = withContext(Dispatchers.IO) {
        val file = resolveHostFile(path)
        if (!file.exists()) return@withContext HostFileInspection.Missing
        val resolvedPath = file.absolutePath
        if (file.isDirectory) return@withContext HostFileInspection.Directory(resolvedPath)
        if (!file.isFile) return@withContext HostFileInspection.NonText(resolvedPath)
        if (isKnownNonTextExtension(file.extension)) return@withContext HostFileInspection.NonText(resolvedPath)
        val sample = runCatching { readFileHeaderSample(file, BinaryProbeSampleBytes) }.getOrNull()
            ?: return@withContext HostFileInspection.NonText(resolvedPath)
        if (looksNonTextSample(sample, truncated = file.length() > sample.size)) {
            HostFileInspection.NonText(resolvedPath)
        } else {
            HostFileInspection.Text(resolvedPath)
        }
    }

    override suspend fun revealInFileManager(path: String): CommandResult = withContext(Dispatchers.IO) {
        val file = resolveHostFile(path)
        if (!file.exists()) return@withContext CommandResult.failure("File not found: ${file.absolutePath}")
        runCatching {
            revealFile(file)
            CommandResult.success(file.absolutePath)
        }.getOrElse {
            CommandResult.failure(it.message ?: "Reveal failed")
        }
    }

    override suspend fun save(path: String, content: String, expectedModifiedMillis: Long): HostFileSaveResult = withContext(Dispatchers.IO) {
        val file = resolveHostFile(path)
        if (file.exists() && expectedModifiedMillis > 0L && file.lastModified() != expectedModifiedMillis) {
            return@withContext HostFileSaveResult.Conflict(file.lastModified())
        }
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile ?: File("."), ".${file.name}.andy-${System.nanoTime()}.tmp")
            temp.writeText(content, StandardCharsets.UTF_8)
            moveReplacing(temp.toPath(), file.toPath())
            refreshFileInIndexes(file.toPath())
            HostFileSaveResult.Saved(file.lastModified())
        }.getOrElse {
            HostFileSaveResult.Failed(it.message ?: "Save failed")
        }
    }

    override suspend fun indexStatus(root: String): HostIndexStatus = withContext(Dispatchers.IO) {
        val normalized = normalizeRoot(root)
        rootStatus(normalized).value.also {
            if (it.indexedFiles == 0 && !it.indexing) loadIndex(normalized)
        }
    }

    override fun indexRoot(root: String): Flow<HostIndexStatus> = channelFlow {
        val normalized = normalizeRoot(root)
        val status = rootStatus(normalized)
        val collector = launch { status.collect(::send) }
        val indexer = launch { rebuildIndex(normalized) }
        startWatcher(normalized)
        awaitClose {
            collector.cancel()
            indexer.cancel()
            watchers.remove(normalized)?.close()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun search(query: String, mode: HostSearchMode, roots: List<String>, limit: Int): List<HostSearchResult> = withContext(Dispatchers.IO) {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return@withContext emptyList()
        roots.asSequence()
            .map(::normalizeRoot)
            .map { loadIndex(it) }
            .flatMap { index -> searchIndex(index, terms, mode).asSequence() }
            .take(limit.coerceAtLeast(1))
            .toList()
    }

    private suspend fun rebuildIndex(root: String) = withContext(Dispatchers.IO) {
        val rootFile = File(root)
        val status = rootStatus(root)
        if (!rootFile.isDirectory) {
            status.value = HostIndexStatus(root, 0, 0, indexing = false, message = "Root missing", updatedAtMillis = System.currentTimeMillis())
            return@withContext
        }
        status.value = status.value.copy(indexing = true, message = "Indexing", updatedAtMillis = System.currentTimeMillis())
        val entries = mutableMapOf<String, IndexedFile>()
        var bytes = 0L
        rootFile.toPath().walkIndexedFiles { path ->
            val file = path.toStableAbsolutePath().toFile()
            bytes += file.length()
            val indexed = indexFile(root, file)
            entries[indexed.path] = indexed
            if (entries.size % 250 == 0) {
                status.value = HostIndexStatus(root, entries.size, bytes, indexing = true, message = "Indexing ${entries.size} files", updatedAtMillis = System.currentTimeMillis())
            }
        }
        val index = RootIndex(root, entries)
        roots[root] = index
        saveIndex(index)
        status.value = HostIndexStatus(root, entries.size, bytes, indexing = false, message = "Indexed ${entries.size} files", updatedAtMillis = System.currentTimeMillis())
    }

    private fun searchIndex(index: RootIndex, terms: List<String>, mode: HostSearchMode): List<HostSearchResult> {
        val results = mutableListOf<HostSearchResult>()
        if (mode == HostSearchMode.FileName || mode == HostSearchMode.Combined) {
            index.files.values.asSequence()
                .filter { file -> terms.all { file.pathTokens.contains(it) || file.nameTokens.contains(it) || file.name.lowercase().contains(it) } }
                .sortedBy { it.relativePath.length }
                .forEach { file ->
                    results += HostSearchResult(file.path, index.root, HostSearchMatchKind.FileName, preview = file.relativePath)
                }
        }
        if (mode == HostSearchMode.Content || mode == HostSearchMode.Combined) {
            index.files.values.asSequence()
                .filter { it.contentLines.isNotEmpty() }
                .forEach { file ->
                    file.contentLines.firstOrNull { line -> terms.all { line.textLower.contains(it) } }?.let { line ->
                        results += HostSearchResult(file.path, index.root, HostSearchMatchKind.Content, line.lineNumber, line.textLower.indexOf(terms.first()).takeIf { it >= 0 }?.plus(1), line.text)
                    }
                }
        }
        return results.distinctBy { "${it.kind}:${it.path}:${it.lineNumber}" }
    }

    private fun indexFile(root: String, file: File): IndexedFile {
        val stablePath = file.toPath().toStableAbsolutePath()
        val relative = runCatching {
            File(root).toPath().toStableAbsolutePath().relativize(stablePath).toString()
        }.getOrDefault(file.name)
        val textLines = runCatching {
            val bytes = file.readBytes()
            if (bytes.size > MaxIndexedBytes || looksBinary(bytes)) emptyList() else bytes.toString(detectCharset(bytes)).lineSequence()
                .take(MaxIndexedLines)
                .mapIndexed { index, line -> IndexedLine(index + 1, line.take(MaxPreviewChars), line.lowercase().take(MaxPreviewChars)) }
                .filter { it.text.isNotBlank() }
                .toList()
        }.getOrDefault(emptyList())
        val name = file.name
        return IndexedFile(
            path = stablePath.toString(),
            relativePath = relative,
            name = name,
            modifiedMillis = file.lastModified(),
            sizeBytes = file.length(),
            extension = file.extension,
            languageHint = languageHintForFile(file),
            nameTokens = tokenize(name),
            pathTokens = tokenize(relative),
            contentLines = textLines,
        )
    }

    private fun startWatcher(root: String) {
        watchers[root]?.close()
        val rootPath = File(root).toPath()
        if (!rootPath.isDirectory()) return
        val events = Channel<Path>(Channel.UNLIMITED)
        val watcher = runCatching {
            DirectoryWatcher.builder()
                .paths(listOf(rootPath))
                // Skip hashing: init otherwise reads every file under the root on the caller thread.
                .fileHashing(false)
                // Prune excluded trees during registration (library has no include/exclude API).
                .fileTreeVisitor(ExcludingFileTreeVisitor)
                .listener { event ->
                    if (event.eventType() == DirectoryChangeEvent.EventType.OVERFLOW) return@listener
                    val path = event.path() ?: return@listener
                    if (shouldExclude(path)) return@listener
                    events.trySend(path)
                }
                .build()
        }.getOrNull() ?: return
        // watchAsync() blocks until registration finishes — keep that off the UI collector thread.
        val job = scope.launch {
            val watchFuture = runCatching { watcher.watchAsync() }.getOrElse {
                runCatching { watcher.close() }
                return@launch
            }
            try {
                while (isActive) {
                    val batch = linkedSetOf(events.receive())
                    delay(350)
                    while (true) {
                        val next = events.tryReceive().getOrNull() ?: break
                        batch.add(next)
                    }
                    batch.forEach { refreshPath(root, it) }
                }
            } finally {
                events.close()
                watchFuture.cancel(true)
            }
        }
        watchers[root] = WatchHandle(watcher, job)
    }

    private fun refreshPath(root: String, path: Path) {
        val index = roots[root] ?: loadIndex(root)
        // FSEvents (via directory-watcher) often yields /private/var/... while File.absolutePath is /var/...
        val normalized = path.toStableAbsolutePath()
        val file = normalized.toFile()
        val key = normalized.toString()
        if (!file.exists() || shouldExclude(normalized)) {
            index.files.remove(key)
            removeIndexedDescendants(index, normalized)
        } else if (file.isFile) {
            index.files[key] = indexFile(root, file)
        }
        saveIndex(index)
        rootStatus(root).value = HostIndexStatus(root, index.files.size, index.files.values.sumOf { it.sizeBytes }, indexing = false, message = "Updated ${file.name}", updatedAtMillis = System.currentTimeMillis())
    }

    private fun refreshFileInIndexes(path: Path) {
        val normalized = path.toStableAbsolutePath()
        roots.keys.forEach { root ->
            if (normalized.startsWith(File(root).toPath().toStableAbsolutePath())) {
                refreshPath(root, normalized)
            }
        }
    }

    private fun loadIndex(root: String): RootIndex {
        roots[root]?.let { return it }
        val file = indexFileFor(root)
        val entries = ConcurrentHashMap<String, IndexedFile>()
        if (file.isFile) {
            file.useLines { lines ->
                lines.drop(1).forEach { line ->
                    decodeIndexedFile(line)?.let { entries[it.path] = it }
                }
            }
        }
        val index = RootIndex(root, entries)
        roots[root] = index
        rootStatus(root).value = HostIndexStatus(root, entries.size, entries.values.sumOf { it.sizeBytes }, indexing = false, message = if (entries.isEmpty()) "Not indexed" else "Loaded ${entries.size} files", updatedAtMillis = System.currentTimeMillis())
        return index
    }

    private fun saveIndex(index: RootIndex) {
        indexDir.mkdirs()
        val file = indexFileFor(index.root)
        file.printWriter().use { writer ->
            writer.println("andy-index-v1")
            index.files.values.sortedBy { it.path }.forEach { writer.println(encodeIndexedFile(it)) }
        }
    }

    private fun removeIndexedDescendants(index: RootIndex, path: Path) {
        val normalized = path.toStableAbsolutePath()
        index.files.keys.removeIf { indexedPath ->
            Path.of(indexedPath).toStableAbsolutePath().startsWith(normalized)
        }
    }

    private fun encodeIndexedFile(file: IndexedFile): String {
        val lines = file.contentLines.joinToString("\u001e") {
            "${it.lineNumber}\u001f${encodeField(it.text)}"
        }
        return listOf(
            file.path,
            file.relativePath,
            file.name,
            file.modifiedMillis.toString(),
            file.sizeBytes.toString(),
            file.extension,
            file.languageHint,
            file.nameTokens.joinToString(" "),
            file.pathTokens.joinToString(" "),
            lines,
        ).joinToString("\t") { encodeField(it) }
    }

    private fun decodeIndexedFile(line: String): IndexedFile? {
        val parts = line.split('\t').map(::decodeField)
        if (parts.size < 10) return null
        val contentLines = parts[9].split('\u001e')
            .filter { it.isNotBlank() }
            .mapNotNull { encodedLine ->
                val pieces = encodedLine.split('\u001f', limit = 2)
                val number = pieces.firstOrNull()?.toIntOrNull() ?: return@mapNotNull null
                val text = pieces.getOrNull(1)?.let(::decodeField).orEmpty()
                IndexedLine(number, text, text.lowercase())
            }
        return IndexedFile(
            path = parts[0],
            relativePath = parts[1],
            name = parts[2],
            modifiedMillis = parts[3].toLongOrNull() ?: 0L,
            sizeBytes = parts[4].toLongOrNull() ?: 0L,
            extension = parts[5],
            languageHint = parts[6],
            nameTokens = parts[7].split(' ').filter { it.isNotBlank() }.toSet(),
            pathTokens = parts[8].split(' ').filter { it.isNotBlank() }.toSet(),
            contentLines = contentLines,
        )
    }

    private fun rootStatus(root: String): MutableStateFlow<HostIndexStatus> = statuses.getOrPut(root) {
        MutableStateFlow(HostIndexStatus(root, 0, 0, indexing = false, message = "Not indexed", updatedAtMillis = System.currentTimeMillis()))
    }

    private fun indexFileFor(root: String): File = File(indexDir, "${sha256(root)}.tsv")

    private data class RootIndex(val root: String, val files: MutableMap<String, IndexedFile>)

    private data class IndexedFile(
        val path: String,
        val relativePath: String,
        val name: String,
        val modifiedMillis: Long,
        val sizeBytes: Long,
        val extension: String,
        val languageHint: String,
        val nameTokens: Set<String>,
        val pathTokens: Set<String>,
        val contentLines: List<IndexedLine>,
    )

    private data class IndexedLine(val lineNumber: Int, val text: String, val textLower: String)

    private data class WatchHandle(val watcher: DirectoryWatcher, val job: Job) {
        fun close() {
            job.cancel()
            runCatching { watcher.close() }
        }
    }

    companion object {
        private const val MaxIndexedBytes = 1_000_000
        private const val MaxIndexedLines = 8_000
        private const val MaxPreviewChars = 500
        private const val BinaryProbeSampleBytes = 8_192
    }
}

private val ExcludedNames = setOf(
    ".git", ".gradle", "build", "node_modules", ".idea", ".cache", "target", "dist",
    "out", ".next", ".nuxt", ".venv", "venv", "__pycache__", ".tox", ".parcel-cache",
)

private fun Path.walkIndexedFiles(onFile: (Path) -> Unit) {
    if (!exists()) return
    Files.walkFileTree(this, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            return if (dir != this@walkIndexedFiles && dir.name in ExcludedNames) {
                FileVisitResult.SKIP_SUBTREE
            } else {
                FileVisitResult.CONTINUE
            }
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isRegularFile && file.name !in ExcludedNames) onFile(file)
            return FileVisitResult.CONTINUE
        }
    })
}

private fun shouldExclude(path: Path): Boolean = path.asSequence().any { it.name in ExcludedNames }

/**
 * DirectoryWatcher registration visitor that skips the same excluded directory names as indexing.
 * Without this, watchAsync() walks (and previously hashed) node_modules/.git/build/etc.
 */
private object ExcludingFileTreeVisitor : FileTreeVisitor {
    override fun recursiveVisitFiles(
        file: Path,
        onDirectory: FileTreeVisitor.Callback,
        onFile: FileTreeVisitor.Callback,
    ) {
        if (!file.exists()) return
        Files.walkFileTree(file, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                return if (dir != file && dir.name in ExcludedNames) {
                    FileVisitResult.SKIP_SUBTREE
                } else {
                    onDirectory.call(dir)
                    FileVisitResult.CONTINUE
                }
            }

            override fun visitFile(visited: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (visited.name !in ExcludedNames) onFile.call(visited)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(visited: Path, exc: IOException): FileVisitResult =
                FileVisitResult.CONTINUE
        })
    }
}

private val isMacOs: Boolean =
    System.getProperty("os.name").orEmpty().contains("mac", ignoreCase = true)

/** macOS keeps /tmp, /var, and /etc as symlinks into /private; FSEvents reports the /private form. */
private val MacOsPrivateAliasPrefixes = listOf("/private/tmp", "/private/var", "/private/etc")

/**
 * Collapse macOS FSEvents `/private/{tmp,var,etc}` paths to the symlink form so watcher events
 * match indexed keys. Leaves real `/private/...` paths alone on Linux and for non-alias macOS paths.
 */
private fun Path.toStableAbsolutePath(): Path {
    val absolute = toAbsolutePath().normalize().toString()
    if (!isMacOs) return Path.of(absolute)
    for (prefix in MacOsPrivateAliasPrefixes) {
        if (absolute == prefix || absolute.startsWith("$prefix/")) {
            return Path.of(absolute.removePrefix("/private"))
        }
    }
    return Path.of(absolute)
}

private fun moveReplacing(source: Path, target: Path) {
    try {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun File.toHostFileEntry(): HostFileEntry = HostFileEntry(
    path = absolutePath,
    name = name,
    isDirectory = isDirectory,
    sizeBytes = if (isFile) length() else 0L,
    modifiedMillis = lastModified(),
    extension = extension,
    languageHint = languageHintForFile(this),
)

private fun languageHintForFile(file: File): String {
    val lowerName = file.name.lowercase()
    return when (lowerName) {
        "dockerfile", "containerfile" -> "dockerfile"
        "makefile" -> "makefile"
        ".env" -> "properties"
        else -> languageHint(file.extension)
    }
}

private fun normalizeRoot(root: String): String =
    File(root.ifBlank { System.getProperty("user.home") })
        .absoluteFile
        .normalize()
        .toPath()
        .toStableAbsolutePath()
        .toString()

private fun tokenize(value: String): Set<String> = value.lowercase()
    .split(Regex("[^a-z0-9_.$-]+|(?=[A-Z])"))
    .map { it.trim('.', '-', '_') }
    .filter { it.length >= 2 }
    .toSet()

private fun resolveHostFile(path: String): File {
    val home = System.getProperty("user.home").orEmpty()
    val expanded = when {
        home.isBlank() -> path
        path == "~" -> home
        path.startsWith("~/") || path.startsWith("~\\") -> home.trimEnd('/', '\\') + path.substring(1)
        else -> path
    }
    return File(expanded)
}

private fun revealHostFileInFileManager(file: File) {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val desktop = if (Desktop.isDesktopSupported()) Desktop.getDesktop() else null
    when {
        os.contains("mac") -> {
            if (file.isDirectory) {
                if (desktop != null && desktop.isSupported(Desktop.Action.OPEN) && runCatching { desktop.open(file) }.isSuccess) return
                ProcessBuilder("open", file.absolutePath).start()
            } else {
                if (desktop != null && desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR) && runCatching { desktop.browseFileDirectory(file) }.isSuccess) return
                ProcessBuilder("open", "-R", file.absolutePath).start()
            }
        }
        os.contains("win") -> {
            if (file.isDirectory) {
                if (desktop != null && desktop.isSupported(Desktop.Action.OPEN) && runCatching { desktop.open(file) }.isSuccess) return
                ProcessBuilder("explorer.exe", file.absolutePath).start()
            } else {
                if (desktop != null && desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR) && runCatching { desktop.browseFileDirectory(file) }.isSuccess) return
                ProcessBuilder("explorer.exe", "/select,", file.absolutePath).start()
            }
        }
        else -> {
            val target = if (file.isDirectory) file else (file.parentFile ?: file)
            if (!file.isDirectory && desktop != null && desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR) && runCatching { desktop.browseFileDirectory(file) }.isSuccess) return
            if (desktop != null && desktop.isSupported(Desktop.Action.OPEN) && runCatching { desktop.open(target) }.isSuccess) return
            ProcessBuilder("xdg-open", target.absolutePath).start()
        }
    }
}

private fun readFileHeaderSample(file: File, maxBytes: Int): ByteArray {
    file.inputStream().use { input ->
        val buffer = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val read = input.read(buffer, total, maxBytes - total)
            if (read < 0) break
            total += read
        }
        return if (total == buffer.size) buffer else buffer.copyOf(total)
    }
}

/** Extensions that are unambiguously non-text (images, media, PDFs, office docs, archives, binaries, DBs). */
private val KnownNonTextExtensions = setOf(
    // Raster images
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "icns", "tif", "tiff", "heic", "heif", "avif", "psd",
    // Documents & e-books (PDFs often begin with several KB of ASCII before binary streams)
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "pages", "numbers", "epub", "mobi",
    // Audio & video
    "mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma", "aiff", "aif", "mid", "midi",
    "mp4", "mov", "avi", "mkv", "webm", "m4v", "wmv", "flv", "3gp", "mpeg", "mpg",
    // Archives & installers
    "zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst", "lz4", "lzma", "cab",
    "jar", "war", "ear", "apk", "aab", "aar", "ipa", "dmg", "pkg", "deb", "rpm", "msi", "appimage", "iso", "img",
    "whl", "nupkg", "xpi", "crx",
    // Executables, bytecode & libraries
    "exe", "dll", "so", "dylib", "a", "o", "obj", "lib", "class", "dex", "odex", "vdex", "wasm", "pyc", "pyo", "klib", "rlib",
    // Fonts
    "ttf", "otf", "woff", "woff2", "eot",
    // Databases, traces, ML weights & binary data
    "sqlite", "sqlite3", "db", "db-wal", "db-shm", "realm", "hprof", "perfetto-trace",
    "parquet", "avro", "orc", "arrow", "feather", "pkl", "pickle", "npy", "npz", "pt", "pth", "onnx", "tflite", "safetensors", "gguf",
    "jks", "keystore", "p12", "pfx", "der", "mobileprovision", "bin",
)

internal fun isKnownNonTextExtension(extension: String): Boolean =
    extension.lowercase() in KnownNonTextExtensions

internal fun looksNonTextSample(bytes: ByteArray, truncated: Boolean = false): Boolean {
    if (bytes.isEmpty()) return false
    // PDFs often start with several KB of ASCII headers before compressed streams.
    if (bytes.size >= 5 &&
        bytes[0] == '%'.code.toByte() &&
        bytes[1] == 'P'.code.toByte() &&
        bytes[2] == 'D'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[4] == '-'.code.toByte()
    ) {
        return true
    }
    if (bytes.any { it == 0.toByte() }) return true

    val end = if (truncated) trimIncompleteTrailingUtf8(bytes) else bytes.size
    if (end <= 0) return false

    var suspiciousBytes = 0
    var i = 0
    while (i < end) {
        val b0 = bytes[i].toInt() and 0xFF
        when {
            b0 < 0x80 -> {
                if (isSuspiciousControlByte(b0)) suspiciousBytes++
                i++
            }
            b0 in 0xC2..0xDF -> {
                if (i + 1 < end && isUtf8Continuation(bytes[i + 1])) {
                    i += 2
                } else {
                    suspiciousBytes++
                    i++
                }
            }
            b0 in 0xE0..0xEF -> {
                if (i + 2 < end && isValid3ByteUtf8(b0, bytes[i + 1], bytes[i + 2])) {
                    i += 3
                } else {
                    suspiciousBytes++
                    i++
                }
            }
            b0 in 0xF0..0xF4 -> {
                if (i + 3 < end && isValid4ByteUtf8(b0, bytes[i + 1], bytes[i + 2], bytes[i + 3])) {
                    i += 4
                } else {
                    suspiciousBytes++
                    i++
                }
            }
            else -> {
                suspiciousBytes++
                i++
            }
        }
    }
    return suspiciousBytes * 20 > end
}

private fun trimIncompleteTrailingUtf8(bytes: ByteArray): Int {
    val start = maxOf(0, bytes.size - 3)
    for (pos in start until bytes.size) {
        val b = bytes[pos].toInt() and 0xFF
        val expected = when (b) {
            in 0xC2..0xDF -> 2
            in 0xE0..0xEF -> 3
            in 0xF0..0xF4 -> 4
            else -> 0
        }
        if (expected > 0 && pos + expected > bytes.size) {
            var allContinuation = true
            for (k in pos + 1 until bytes.size) {
                if (!isUtf8Continuation(bytes[k])) {
                    allContinuation = false
                    break
                }
            }
            if (allContinuation) return pos
        }
    }
    return bytes.size
}

private fun isUtf8Continuation(b: Byte): Boolean = (b.toInt() and 0xC0) == 0x80

private fun isValid3ByteUtf8(b0: Int, b1Byte: Byte, b2Byte: Byte): Boolean {
    val b1 = b1Byte.toInt() and 0xFF
    val b2 = b2Byte.toInt() and 0xFF
    if ((b2 and 0xC0) != 0x80) return false
    return when (b0) {
        0xE0 -> b1 in 0xA0..0xBF
        0xED -> b1 in 0x80..0x9F
        else -> b1 in 0x80..0xBF
    }
}

private fun isValid4ByteUtf8(b0: Int, b1Byte: Byte, b2Byte: Byte, b3Byte: Byte): Boolean {
    val b1 = b1Byte.toInt() and 0xFF
    val b2 = b2Byte.toInt() and 0xFF
    val b3 = b3Byte.toInt() and 0xFF
    if ((b2 and 0xC0) != 0x80 || (b3 and 0xC0) != 0x80) return false
    return when (b0) {
        0xF0 -> b1 in 0x90..0xBF
        0xF4 -> b1 in 0x80..0x8F
        else -> b1 in 0x80..0xBF
    }
}

private fun isSuspiciousControlByte(b: Int): Boolean =
    (b in 0x01..0x08) || (b in 0x0E..0x1A) || (b in 0x1C..0x1F) || b == 0x7F

private fun looksBinary(bytes: ByteArray): Boolean = bytes.take(4096).any { it == 0.toByte() }

private fun detectCharset(bytes: ByteArray): Charset = when {
    bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> StandardCharsets.UTF_8
    else -> StandardCharsets.UTF_8
}

private fun languageHint(extension: String): String = when (extension.lowercase()) {
    "kt", "kts" -> "kotlin"
    "java" -> "java"
    "gradle", "groovy" -> "groovy"
    "js", "jsx", "mjs", "cjs" -> "javascript"
    "ts", "tsx" -> "typescript"
    "json" -> "json"
    "xml" -> "xml"
    "html", "htm" -> "html"
    "css", "scss", "sass" -> "css"
    "md", "markdown" -> "markdown"
    "py" -> "python"
    "rb" -> "ruby"
    "rs" -> "rust"
    "go" -> "go"
    "c", "h" -> "c"
    "cpp", "cc", "cxx", "hpp" -> "cpp"
    "sh", "bash", "zsh" -> "shell"
    "yml", "yaml" -> "yaml"
    "toml" -> "toml"
    "sql" -> "sql"
    "properties", "props" -> "properties"
    "ini", "conf", "cfg" -> "ini"
    "dockerfile" -> "dockerfile"
    "mk", "mak" -> "makefile"
    "csv" -> "csv"
    else -> "text"
}

private fun encodeField(value: String): String = Base64.getEncoder().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

private fun decodeField(value: String): String = String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8)

private fun sha256(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}
