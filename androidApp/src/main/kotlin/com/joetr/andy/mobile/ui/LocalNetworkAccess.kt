package com.joetr.andy.mobile.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.andy.ui.components.Card
import app.andy.ui.components.CardVariant
import app.andy.ui.components.OutlinedButton
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.andyTokens
import com.joetr.andy.mobile.data.LocalNetworkPermission

class LocalNetworkAccess(
    val granted: Boolean,
    val request: () -> Unit,
)

/**
 * Tracks and requests Android 17's `ACCESS_LOCAL_NETWORK` runtime permission.
 * Re-checks on resume so a grant or revocation in system settings takes effect.
 */
@Composable
fun rememberLocalNetworkAccess(): LocalNetworkAccess {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(LocalNetworkPermission.isGranted(context)) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { result ->
        granted = result || LocalNetworkPermission.isGranted(context)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = LocalNetworkPermission.isGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        if (!granted && LocalNetworkPermission.shouldAutoRequest(context)) {
            LocalNetworkPermission.markAutoRequested(context)
            launcher.launch(LocalNetworkPermission.NAME)
        }
    }
    return LocalNetworkAccess(granted) {
        if (!LocalNetworkPermission.isRequired()) {
            granted = true
        } else {
            launcher.launch(LocalNetworkPermission.NAME)
        }
    }
}

@Composable
fun LocalNetworkAccessCard(
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = andyTokens()
    Card(
        modifier = modifier.fillMaxWidth(),
        variant = CardVariant.Default,
        shape = AndyShape.Sheet,
        backgroundColor = tokens.palette.surfaceRaised,
        borderColor = tokens.palette.borderMedium,
        contentPadding = PaddingValues(AndySpace.Space4),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
    ) {
        Text(
            text = "Allow local network access",
            style = MaterialTheme.typography.titleSmall,
            fontFamily = DisplayFont,
            fontWeight = FontWeight.SemiBold,
            color = tokens.palette.textPrimary,
        )
        Text(
            text = "Android 17 needs your permission to find nearby Macs over Bonjour and connect to LAN hosts.",
            style = MaterialTheme.typography.bodySmall,
            color = tokens.palette.textSecondary,
        )
        OutlinedButton(onClick = onAllow, shape = AndyShape.Interactive) {
            Text("Allow local network")
        }
    }
}
