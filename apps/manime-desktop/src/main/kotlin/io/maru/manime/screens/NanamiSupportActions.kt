package io.maru.manime.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.desktop.DesktopBuildInfo
import io.maru.manime.desktop.engine.DesktopPlatform
import io.maru.manime.desktop.engine.DesktopStore
import io.maru.manime.tv.nanamiFocusHighlight
import kotlinx.coroutines.launch

@Composable
internal fun NanamiSupportActions() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var pendingRelease by remember { mutableStateOf<NanamiRelease?>(null) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!statusText.isNullOrBlank()) {
            Text(
                text = statusText!!,
                color = if (pendingRelease != null) CrunchyTeal else CrunchyOrange,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (installing) {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                color = CrunchyOrange,
                trackColor = CrunchySurface,
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(99.dp))
            )
        }

        val rel = pendingRelease
        if (rel != null) {
            Button(
                onClick = {
                    if (installing) return@Button
                    installing = true
                    statusText = "Downloading ${formatNanamiVersionLabel(rel.version)}..."
                    scope.launch {
                        runCatching {
                            NanamiUpdater.download(context, rel) { p -> progress = p }
                        }.onSuccess {
                            statusText = "Launching installer for ${formatNanamiVersionLabel(rel.version)}..."
                            System.exit(0)
                        }.onFailure { err ->
                            installing = false
                            statusText = "Install failed: ${err.message ?: "Error"}"
                        }
                    }
                },
                enabled = !installing,
                modifier = Modifier.fillMaxWidth().height(42.dp).nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                shape = RoundedCornerShape(6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
            ) {
                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Install ${formatNanamiVersionLabel(rel.version)}", fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
            }
        } else {
            Button(
                onClick = {
                    if (checking) return@Button
                    checking = true
                    statusText = "Checking for updates..."
                    scope.launch {
                        val found = runCatching { NanamiUpdater.checkStableUpdate() }.getOrNull()
                        checking = false
                        pendingRelease = found
                        statusText = if (found != null) "Update ready: ${formatNanamiVersionLabel(found.version)}"
                        else "You're up to date (${formatNanamiVersionLabel(DesktopBuildInfo.VERSION_NAME)})"
                    }
                },
                enabled = !checking,
                modifier = Modifier.fillMaxWidth().height(42.dp).nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                shape = RoundedCornerShape(6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
            ) {
                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (checking) "Checking..." else "Check for Updates", fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
            }
        }

        OutlinedButton(
            onClick = { DesktopPlatform.revealInExplorer(DesktopStore.appDataDir()) },
            modifier = Modifier.fillMaxWidth().height(40.dp).nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp),
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(1.dp, CrunchyBorder)
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = CrunchyTeal, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(8.dp))
            Text("Open Desktop Data & Downloads Folder", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        // Muted subtle Rotator button matching Android's exact styling!
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(
                onClick = {
                    if (checking || installing) return@TextButton
                    checking = true
                    statusText = "Checking latest Rotator build..."
                    scope.launch {
                        val found = runCatching { NanamiUpdater.checkRotatorUpdate() }.getOrNull()
                        checking = false
                        pendingRelease = found
                        statusText = if (found != null) "Rotator build ready: ${formatNanamiVersionLabel(found.version)}"
                        else "Already on latest Rotator (${formatNanamiVersionLabel(DesktopBuildInfo.VERSION_NAME)})"
                    }
                },
                enabled = !checking && !installing,
                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp, focusedScale = 1f)
            ) {
                Text(
                    text = "Install Latest Rotator (Testing)",
                    color = MaruTextMuted.copy(alpha = 0.78f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
