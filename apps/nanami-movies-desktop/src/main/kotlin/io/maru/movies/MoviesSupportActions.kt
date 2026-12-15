package io.maru.movies

import android.content.Context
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.movies.desktop.MoviesDesktopBuildInfo
import io.maru.movies.desktop.engine.MoviesDesktopPlatform
import io.maru.movies.desktop.engine.MoviesDesktopStore
import kotlinx.coroutines.launch

@Composable
internal fun MoviesSupportActions(context: Context) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var pendingRelease by remember { mutableStateOf<MoviesUpdate?>(null) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!statusText.isNullOrBlank()) {
            Text(
                text = statusText!!,
                color = if (pendingRelease != null) NetflixMatchGreen else NetflixRed,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (installing) {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                color = NetflixRed,
                trackColor = NetflixSurface,
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(99.dp))
            )
        }

        val rel = pendingRelease
        if (rel != null) {
            Button(
                onClick = {
                    if (installing) return@Button
                    installing = true
                    statusText = "Downloading ${formatMoviesVersionLabel(rel.name)}..."
                    scope.launch {
                        runCatching {
                            MoviesUpdater.download(context, rel) { p -> progress = p }
                        }.onSuccess {
                            statusText = "Launching installer for ${formatMoviesVersionLabel(rel.name)}..."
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
                colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White)
            ) {
                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Install ${formatMoviesVersionLabel(rel.name)}", fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
            }
        } else {
            Button(
                onClick = {
                    if (checking) return@Button
                    checking = true
                    statusText = "Checking for updates..."
                    scope.launch {
                        val found = runCatching { MoviesUpdater.checkStableUpdate() }.getOrNull()
                        checking = false
                        pendingRelease = found
                        statusText = if (found != null) "Update ready: ${formatMoviesVersionLabel(found.name)}"
                        else "You're up to date (${formatMoviesVersionLabel(MoviesDesktopBuildInfo.VERSION_NAME)})"
                    }
                },
                enabled = !checking,
                modifier = Modifier.fillMaxWidth().height(42.dp).nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                shape = RoundedCornerShape(6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White)
            ) {
                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (checking) "Checking..." else "Check for Updates", fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
            }
        }

        OutlinedButton(
            onClick = { MoviesDesktopPlatform.revealInExplorer(MoviesDesktopStore.appDataDir()) },
            modifier = Modifier.fillMaxWidth().height(40.dp).nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp),
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(1.dp, NetflixBorder)
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = NetflixMatchGreen, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(8.dp))
            Text("Open Desktop Data & Downloads Folder", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(
                onClick = {
                    if (checking || installing) return@TextButton
                    checking = true
                    statusText = "Checking latest Rotator build..."
                    scope.launch {
                        val found = runCatching { MoviesUpdater.checkRotatorUpdate() }.getOrNull()
                        checking = false
                        pendingRelease = found
                        statusText = if (found != null) "Rotator build ready: ${formatMoviesVersionLabel(found.name)}"
                        else "Already on latest Rotator (${formatMoviesVersionLabel(MoviesDesktopBuildInfo.VERSION_NAME)})"
                    }
                },
                enabled = !checking && !installing,
                modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp, focusedScale = 1f)
            ) {
                Text(
                    text = "Install Latest Rotator (Testing)",
                    color = NetflixTextMuted.copy(alpha = 0.78f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
