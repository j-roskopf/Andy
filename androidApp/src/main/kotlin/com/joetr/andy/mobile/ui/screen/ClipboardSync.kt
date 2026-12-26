// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) ClipboardSync.kt.
package com.joetr.andy.mobile.ui.screen

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.text.Html
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.FileProvider
import com.joetr.andy.mobile.data.screen.RemoteScreenSession
import com.joetr.andy.mobile.data.screen.ScreenSessionState
import com.joetr.andy.mobile.data.screen.SharedClip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Bidirectional clipboard sync while streaming (text, HTML, PNG/JPEG for Apple High Performance;
 * plain text for legacy RFB).
 *
 * Security & privacy:
 * - Never sends clips flagged `ClipDescription.EXTRA_IS_SENSITIVE` (password managers).
 * - Deduplicates echoes both ways and persists handled clip timestamps across sessions so
 *   a clip written from the Mac is never echoed back.
 */
@Composable
fun ClipboardSyncEffect(session: RemoteScreenSession?, enabled: Boolean) {
    if (!enabled || session == null) return
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val state = remember(session) { ClipboardSyncState(context) }
    val windowInfo = LocalWindowInfo.current
    val scope = rememberCoroutineScope()

    // Mac -> Phone
    LaunchedEffect(session) {
        session.remoteClipboardChanges.collect {
            val clip = try {
                session.remoteClipboard()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return@collect
            if (clip.signature == state.lastRemote) return@collect
            state.lastRemote = clip.signature
            if (clip.signature == state.lastSent) return@collect
            val data = withContext(Dispatchers.IO) { phoneClip(context, clip) } ?: return@collect
            clipboard?.setPrimaryClip(data)
            state.ownTimestamp = clipboard?.primaryClipDescription?.timestamp
        }
    }

    // Phone -> Mac
    fun sendIfNew() {
        val mgr = clipboard ?: return
        val description = mgr.primaryClipDescription ?: return
        val timestamp = description.timestamp
        if (timestamp == state.ownTimestamp || timestamp == state.checkedTimestamp || timestamp == state.sendingTimestamp) {
            return
        }
        if (description.isSensitiveClip()) {
            state.checkedTimestamp = timestamp
            return
        }
        val hasText = description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
        val hasImage = description.hasMimeType("image/*")
        if (!hasText && !hasImage) {
            state.checkedTimestamp = timestamp
            return
        }
        val data = mgr.primaryClip ?: return
        state.sendingTimestamp = timestamp
        scope.launch {
            try {
                val clip = withContext(Dispatchers.IO) { macClip(context, data, description) } ?: return@launch
                if (clip.signature != state.lastSent && clip.signature != state.lastRemote) {
                    state.lastSent = clip.signature
                    session.sendClipboard(clip)
                }
                if (session.state.value is ScreenSessionState.Streaming) {
                    state.checkedTimestamp = timestamp
                }
            } finally {
                if (state.sendingTimestamp == timestamp) state.sendingTimestamp = null
            }
        }
    }

    LaunchedEffect(session) {
        snapshotFlow { windowInfo.isWindowFocused }.filter { it }.collect { sendIfNew() }
    }
    DisposableEffect(session) {
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            if (windowInfo.isWindowFocused) sendIfNew()
        }
        clipboard?.addPrimaryClipChangedListener(listener)
        onDispose { clipboard?.removePrimaryClipChangedListener(listener) }
    }
}

private class ClipboardSyncState(context: Context) {
    var lastRemote: String? = null
    var lastSent: String? = null
    var sendingTimestamp: Long? = null

    private val prefs = context.applicationContext.getSharedPreferences(
        "andy_screen_clipboard",
        Context.MODE_PRIVATE,
    )

    var ownTimestamp: Long?
        get() = prefs.getLong("own", -1L).takeIf { it >= 0L }
        set(value) {
            prefs.edit().putLong("own", value ?: -1L).apply()
        }

    var checkedTimestamp: Long?
        get() = prefs.getLong("checked", -1L).takeIf { it >= 0L }
        set(value) {
            prefs.edit().putLong("checked", value ?: -1L).apply()
        }
}

private fun phoneClip(context: Context, clip: SharedClip): ClipData? {
    val html = clip.html?.takeIf { it.isNotBlank() }
    val text = clip.text?.takeIf { it.isNotEmpty() }
        ?: html?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_COMPACT).toString().trim() }
    val uri = clip.image?.let {
        saveClipImage(context, it, if (clip.imageType == SharedClip.JPEG) "jpg" else "png")
    }
    val types = buildList {
        if (text != null) add(ClipDescription.MIMETYPE_TEXT_PLAIN)
        if (html != null) add(ClipDescription.MIMETYPE_TEXT_HTML)
        if (uri != null) add(if (clip.imageType == SharedClip.JPEG) "image/jpeg" else "image/png")
    }
    if (types.isEmpty()) return null
    return ClipData(ClipDescription("Copied on Mac", types.toTypedArray()), ClipData.Item(text, html, null, uri))
}

private fun saveClipImage(context: Context, bytes: ByteArray, extension: String): Uri? = runCatching {
    val folder = File(context.cacheDir, "clipboard").apply { mkdirs() }
    folder.listFiles()?.forEach { it.delete() }
    val file = File(folder, "mac-clip-${System.currentTimeMillis()}.$extension")
    file.writeBytes(bytes)
    FileProvider.getUriForFile(context, "${context.packageName}.clipboard", file)
}.getOrNull()

private fun macClip(context: Context, data: ClipData, description: ClipDescription): SharedClip? {
    var text: String? = null
    var html: String? = null
    var image: Pair<String, ByteArray>? = null
    for (index in 0 until data.itemCount) {
        val item = data.getItemAt(index)
        if (html == null) html = item.htmlText?.takeIf { it.isNotEmpty() }
        if (image == null && item.uri != null) image = readImage(context, item.uri, description)
        if (text == null) {
            val plain = item.text?.toString()
                ?: if (item.uri == null) item.coerceToText(context)?.toString() else null
            text = plain?.takeIf { it.isNotEmpty() }
        }
    }
    val clip = SharedClip(text, html, image?.second, image?.first)
    return clip.takeUnless { it.isEmpty }
}

private fun readImage(context: Context, uri: Uri, description: ClipDescription): Pair<String, ByteArray>? = runCatching {
    val resolver = context.contentResolver
    val type = resolver.getType(uri)
        ?: (0 until description.mimeTypeCount).map(description::getMimeType).firstOrNull { it.startsWith("image/") }
    if (type == null || !type.startsWith("image/")) return null
    val bytes = resolver.openInputStream(uri)?.use { input ->
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            buffer.write(chunk, 0, read)
            if (buffer.size() > MAX_IMAGE_BYTES) return null
        }
        buffer.toByteArray()
    } ?: return null
    when (type) {
        "image/png" -> SharedClip.PNG to bytes
        "image/jpeg" -> SharedClip.JPEG to bytes
        else -> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val png = ByteArrayOutputStream().also {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }.toByteArray()
            SharedClip.PNG to png
        }
    }
}.getOrNull()

internal fun ClipDescription.isSensitiveClip(): Boolean {
    val extras: PersistableBundle = extras ?: return false
    val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ClipDescription.EXTRA_IS_SENSITIVE
    } else {
        "android.content.extra.IS_SENSITIVE"
    }
    return extras.getBoolean(key, false)
}

private const val MAX_IMAGE_BYTES = 20 * 1024 * 1024
