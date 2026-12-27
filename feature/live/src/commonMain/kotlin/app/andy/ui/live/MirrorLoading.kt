package app.andy.ui.live
import app.andy.ui.components.Spinner
import app.andy.ui.components.SpinnerSize

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.service.MirrorBackendKind
import app.andy.service.MirrorFrame
import app.andy.service.MirrorSession
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextSecondary

internal fun hasMirrorPresentation(frame: MirrorFrame?, session: MirrorSession?): Boolean {
    val width = session?.width?.takeIf { it > 1 } ?: frame?.width?.takeIf { it > 1 }
    val height = session?.height?.takeIf { it > 1 } ?: frame?.height?.takeIf { it > 1 }
    return width != null && height != null
}

/** True once pixels are actually being presented, not just when stream metadata is known. */
internal fun hasMirrorRendered(frame: MirrorFrame?, session: MirrorSession?): Boolean {
    if (!hasMirrorPresentation(frame, session)) return false
    if (session?.backend?.isHardwareBacked == true) {
        return session.readyForPresentation ||
            session.stats.framesPresented > 0 ||
            session.stats.displayedFps > 0f
    }
    if (session?.backend?.kind == MirrorBackendKind.LegacyCpu) {
        // Compose mirror metadata strips ARGB from state; frame numbers still advance on CPU.
        return (frame?.frameNumber ?: 0L) > 0L || session.stats.framesPresented > 0L
    }
    val hasCpuPixels = frame?.let { candidate ->
        candidate.width > 1 &&
            candidate.height > 1 &&
            candidate.argb.size >= candidate.width * candidate.height
    } == true
    return hasCpuPixels || (session?.stats?.framesPresented ?: 0L) > 0L
}

internal fun isMirrorSurfaceLoading(
    serial: String?,
    frame: MirrorFrame?,
    session: MirrorSession?,
    mirrorStatus: String,
): Boolean {
    if (serial == null) return false
    if (session?.deviceLocked == true) return false
    if (session?.failureReason != null) return false
    if (hasMirrorRendered(frame, session)) return false
    if (mirrorStatus.equals("Disconnected", ignoreCase = true) && session == null) return true
    if (mirrorStatus.contains("disconnect", ignoreCase = true)) return false
    return true
}

@Composable
internal fun MirrorLoadingOverlay(
    status: String,
    modifier: Modifier = Modifier,
) {
    val label = status.trim().takeIf {
        it.isNotEmpty() && !it.equals("disconnected", ignoreCase = true)
    } ?: "Starting mirror…"
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Spinner(spinnerSize = SpinnerSize.Xl)
            Text(label, color = TextSecondary, fontFamily = MonoFont, fontSize = 12.sp)
        }
    }
}

/**
 * Opaque dark screen shown whenever the mirrored Android device's display is off.
 * Rendered in place of [app.andy.MirrorVideoSurface] so no stale last frame from the device is
 * visible; a screen-on lock screen keeps streaming normally.
 */
@Composable
internal fun MirrorLockedOverlay(
    cornerRadius: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(cornerRadius))
            .background(Color(0xFF0A0A0A)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LucideIcon(
                path = Lucide.Lock,
                tint = TextSecondary,
                modifier = Modifier.size(36.dp),
                contentDescription = "Device locked",
            )
            Text(
                "Device locked",
                color = TextSecondary,
                fontFamily = MonoFont,
                fontSize = 12.sp,
            )
        }
    }
}
