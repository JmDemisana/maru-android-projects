package io.maru.movies

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.tv.nanamiFocusHighlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun MoviesSupportActions(context: Context) {
    val scope = rememberCoroutineScope()
    val diagState by MoviesDiagnosticsService.state.collectAsState()
    var checkingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<MoviesUpdate?>(null) }
    var availableAllowSameCode by remember { mutableStateOf(false) }
    var availableIsRotatorPrompt by remember { mutableStateOf(false) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var downloadedLabel by remember { mutableStateOf<String?>(null) }
    var downloadingUpdate by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf<String?>(null) }

    fun installApk(apk: File) {
        try {
            updateStatus = if (MoviesUpdater.install(context, apk)) {
                "Finish installing in Android's package installer."
            } else {
                "Allow installs from Nanami Movies in Android settings, then tap Install Update again."
            }
        } catch (_: Exception) {
            updateStatus = "Couldn't open Android's installer. Check again to download a fresh update."
        }
    }

    fun startDownload(update: MoviesUpdate, allowSameCode: Boolean) {
        scope.launch {
            downloadingUpdate = true
            downloadedApk = null
            downloadedLabel = null
            updateStatus = "Downloading & verifying ${formatMoviesVersionLabel(update.name)}…"
            try {
                val apk = MoviesUpdater.download(context, update, allowSameCode = allowSameCode)
                downloadedApk = apk
                downloadedLabel = formatMoviesVersionLabel(update.name)
                installApk(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateStatus = e.message ?: "Update download failed."
            } finally {
                downloadingUpdate = false
            }
        }
    }

    availableUpdate?.let { release ->
        AlertDialog(
            onDismissRequest = { availableUpdate = null },
            containerColor = NetflixSurface,
            title = {
                Text(
                    text = if (availableIsRotatorPrompt) {
                        "Install ${formatMoviesVersionLabel(release.name)}?"
                    } else {
                        "Nanami Movies ${formatMoviesVersionLabel(release.name)}"
                    },
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = if (availableIsRotatorPrompt) {
                        "Rotator builds are pre-release testing builds straight from the latest changes and may contain unfinished tweaks. Download and open Android's installer?"
                    } else {
                        "Download the signed update and open Android's installer?"
                    },
                    color = NetflixTextMuted,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val allowSame = availableAllowSameCode
                        availableUpdate = null
                        startDownload(release, allowSameCode = allowSame)
                    },
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp),
                ) {
                    Text(
                        text = if (availableIsRotatorPrompt) "Install Rotator" else "Download Update",
                        color = NetflixRed,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { availableUpdate = null },
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp),
                ) {
                    Text(if (availableIsRotatorPrompt) "Cancel" else "Later", color = Color.White)
                }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                enabled = !checkingUpdate && !downloadingUpdate && diagState.current == null,
                onClick = {
                    val apk = downloadedApk?.takeIf(File::isFile)
                    if (apk != null) {
                        installApk(apk)
                        return@OutlinedButton
                    }
                    scope.launch {
                        checkingUpdate = true
                        updateStatus = "Checking for updates…"
                        try {
                            val next = MoviesUpdater.checkStableUpdate()
                            val currentCode = MoviesUpdater.installedCode(context)
                            when {
                                next == null -> updateStatus = "No release update has been published yet."
                                next.code <= currentCode -> {
                                    updateStatus = if (MoviesUpdater.isRotatorChannel(context)) {
                                        "You're on ${formatMoviesVersionLabel(MoviesUpdater.installedVersionName(context))} (ahead of ${formatMoviesVersionLabel(next.name)})."
                                    } else {
                                        "You're on the latest version (${formatMoviesVersionLabel(next.name)})."
                                    }
                                }
                                else -> {
                                    availableAllowSameCode = false
                                    availableIsRotatorPrompt = false
                                    availableUpdate = next
                                    updateStatus = "Update available: ${formatMoviesVersionLabel(next.name)}"
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            updateStatus = e.message ?: "Couldn't check for updates."
                        } finally {
                            checkingUpdate = false
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                border = BorderStroke(1.dp, NetflixBorder),
                shape = RoundedCornerShape(4.dp),
            ) {
                Text(
                    text = when {
                        checkingUpdate -> "Checking…"
                        downloadedApk?.isFile == true -> downloadedLabel?.let { "Install $it" } ?: "Install Update"
                        else -> "Check for Updates"
                    },
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }

            OutlinedButton(
                enabled = diagState.current == null && !downloadingUpdate,
                onClick = { MoviesDiagnosticsService.start(context) },
                modifier = Modifier
                    .weight(1f)
                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                border = BorderStroke(1.dp, NetflixBorder),
                shape = RoundedCornerShape(4.dp),
            ) {
                Text(
                    text = if (diagState.current != null) "Checking (${diagState.checked}/${diagState.total})…" else "Generate Log Dump",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }

        // Low-emphasis muted Rotator button
        TextButton(
            enabled = !checkingUpdate && !downloadingUpdate && diagState.current == null,
            onClick = {
                downloadedApk = null
                downloadedLabel = null
                scope.launch {
                    checkingUpdate = true
                    updateStatus = "Checking latest Rotator build…"
                    try {
                        val release = MoviesUpdater.checkRotatorUpdate()
                        val currentCode = MoviesUpdater.installedCode(context)
                        when {
                            release == null -> updateStatus = "No Rotator build has been published yet."
                            release.code == currentCode ->
                                updateStatus = "Already on latest ${formatMoviesVersionLabel(release.name)}."
                            release.code < currentCode ->
                                updateStatus = "Installed build (#$currentCode) is already newer than latest ${formatMoviesVersionLabel(release.name)} (#${release.code})."
                            else -> {
                                availableAllowSameCode = false
                                availableIsRotatorPrompt = true
                                availableUpdate = release
                                updateStatus = "${formatMoviesVersionLabel(release.name)} is ready to install."
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        updateStatus = "Couldn't fetch the latest Rotator build. Try again."
                    } finally {
                        checkingUpdate = false
                    }
                }
            },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
        ) {
            Text(
                text = "Install Latest Rotator (Testing)",
                color = NetflixTextMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        if (checkingUpdate || downloadingUpdate) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = NetflixRed,
                trackColor = NetflixBorder,
            )
        }

        updateStatus?.let { msg ->
            Text(msg, fontSize = 12.sp, color = NetflixTextMuted)
        }

        if (diagState.current != null) {
            LinearProgressIndicator(
                progress = { (diagState.checked.toFloat() / diagState.total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = NetflixRed,
                trackColor = NetflixBorder,
            )
        }

        diagState.report?.let { report ->
            OutlinedButton(
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Nanami Movies Diagnostics", report))
                    Toast.makeText(context, "Diagnostics copied to clipboard", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                border = BorderStroke(1.dp, NetflixRed),
                shape = RoundedCornerShape(4.dp),
            ) {
                Text("Copy Generated Log Dump to Clipboard", color = NetflixRed, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}
