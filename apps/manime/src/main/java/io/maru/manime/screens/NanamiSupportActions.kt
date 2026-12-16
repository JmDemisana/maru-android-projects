package io.maru.manime.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.maru.manime.CrunchyBorder
import io.maru.manime.CrunchyOrange
import io.maru.manime.CrunchyTeal
import io.maru.manime.MaruTextMuted
import io.maru.manime.NanamiRelease
import io.maru.manime.NanamiUpdater
import io.maru.manime.formatNanamiVersionLabel
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.tv.nanamiFocusHighlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun NanamiSupportActions() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val diagnostics by TorrentStreamService.diagnosticState.collectAsStateWithLifecycle()
    var clipboardStatus by remember(diagnostics.report) { mutableStateOf<String?>(null) }
    var confirmDiagnostics by remember { mutableStateOf(false) }

    var updateBusy by remember { mutableStateOf(false) }
    var updateText by remember { mutableStateOf<String?>(null) }
    var availableUpdate by remember { mutableStateOf<NanamiRelease?>(null) }
    var availableAllowSameCode by remember { mutableStateOf(false) }
    var availableIsRotatorPrompt by remember { mutableStateOf(false) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var downloadedLabel by remember { mutableStateOf<String?>(null) }

    fun install(apk: File) {
        try {
            updateText = if (NanamiUpdater.openInstaller(context, apk)) {
                "Finish installing in Android's package installer."
            } else {
                "Allow installs from Nanami Anime in Android settings, then tap Install Update."
            }
        } catch (_: Exception) {
            updateText = "Couldn't open the Android installer. Check again to download a fresh update."
        }
    }

    fun startDownloadAndInstall(release: NanamiRelease, allowSameCode: Boolean) {
        updateBusy = true
        downloadedApk = null
        downloadedLabel = null
        updateText = "Downloading and verifying ${formatNanamiVersionLabel(release.version)}…"
        scope.launch {
            try {
                val apk = NanamiUpdater.download(context, release, allowSameCode = allowSameCode)
                downloadedApk = apk
                downloadedLabel = formatNanamiVersionLabel(release.version)
                install(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateText = if (e is IllegalStateException || e is IllegalArgumentException) {
                    e.message ?: "Couldn't verify the update."
                } else {
                    "Couldn't download the update. Try again."
                }
            } finally {
                updateBusy = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(
            onClick = { confirmDiagnostics = true },
            enabled = !diagnostics.isRunning && !updateBusy,
            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
        ) {
            Text("Generate Log Dump")
        }
        Text(
            "This dump will continue even if the app is on another page, another anime, or minimized.",
            style = MaterialTheme.typography.bodySmall,
            color = MaruTextMuted
        )
        if (diagnostics.isRunning) {
            val progress = diagnostics.progress
            if (progress == null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CrunchyTeal, trackColor = CrunchyBorder)
            } else {
                LinearProgressIndicator(
                    progress = { progress.completed.toFloat() / progress.total },
                    modifier = Modifier.fillMaxWidth(),
                    color = CrunchyTeal,
                    trackColor = CrunchyBorder
                )
            }
            Text(
                if (progress == null) "Preparing checks…"
                else "${progress.completed} of ${progress.total} checks complete · ${progress.label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaruTextMuted
            )
            TextButton(
                onClick = { TorrentStreamService.cancelLogDump(context) },
                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
            ) { Text("Cancel checks") }
        } else {
            (clipboardStatus ?: diagnostics.status)?.let { Text(it, color = MaruTextMuted) }
        }
        OutlinedButton(
            onClick = {
                val report = diagnostics.report ?: return@OutlinedButton
                val clip = ClipData.newPlainText("Nanami Anime diagnostics", report)
                if (Build.VERSION.SDK_INT >= 33) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                clipboardStatus = try {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                        ?: error("Clipboard unavailable")
                    clipboard.setPrimaryClip(clip)
                    "Log dump copied."
                } catch (_: Exception) {
                    "Couldn't copy the log dump. Try again."
                }
            },
            enabled = diagnostics.report != null && !diagnostics.isRunning,
            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
        ) {
            Text("Copy Generated Log Dump to Clipboard")
        }

        OutlinedButton(
            onClick = {
                val apk = downloadedApk?.takeIf(File::isFile)
                if (apk != null) {
                    install(apk)
                } else {
                    downloadedApk = null
                    downloadedLabel = null
                    updateBusy = true
                    updateText = "Checking for updates…"
                    scope.launch {
                        try {
                            val release = NanamiUpdater.checkStableUpdate()
                            val currentCode = NanamiUpdater.installedCode(context)
                            updateText = when {
                                release == null -> "No release update has been published yet."
                                release.code <= currentCode -> {
                                    if (NanamiUpdater.isRotatorChannel(context)) {
                                        "You're on ${formatNanamiVersionLabel(NanamiUpdater.installedVersionName(context))} (ahead of ${formatNanamiVersionLabel(release.version)})."
                                    } else {
                                        "Nanami Anime is up to date (${formatNanamiVersionLabel(release.version)})."
                                    }
                                }
                                else -> {
                                    availableAllowSameCode = false
                                    availableIsRotatorPrompt = false
                                    availableUpdate = release
                                    "Nanami Anime ${formatNanamiVersionLabel(release.version)} is available."
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            updateText = "Couldn't check for updates. Try again."
                        } finally {
                            updateBusy = false
                        }
                    }
                }
            },
            enabled = !updateBusy && !diagnostics.isRunning,
            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
        ) {
            Text(
                if (downloadedApk?.isFile == true) {
                    downloadedLabel?.let { "Install $it" } ?: "Install Update"
                } else {
                    "Check for Updates"
                }
            )
        }

        TextButton(
            onClick = {
                downloadedApk = null
                downloadedLabel = null
                updateBusy = true
                updateText = "Checking latest Rotator build…"
                scope.launch {
                    try {
                        val release = NanamiUpdater.checkRotatorUpdate()
                        val currentCode = NanamiUpdater.installedCode(context)
                        when {
                            release == null -> {
                                updateText = "No Rotator build has been published yet."
                            }
                            release.code == currentCode -> {
                                updateText = "Already on latest ${formatNanamiVersionLabel(release.version)}."
                            }
                            release.code < currentCode -> {
                                updateText = "Installed build (#$currentCode) is already newer than latest ${formatNanamiVersionLabel(release.version)} (#${release.code})."
                            }
                            else -> {
                                availableAllowSameCode = false
                                availableIsRotatorPrompt = true
                                availableUpdate = release
                                updateText = "${formatNanamiVersionLabel(release.version)} is ready to install."
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        updateText = "Couldn't fetch the latest Rotator build. Try again."
                    } finally {
                        updateBusy = false
                    }
                }
            },
            enabled = !updateBusy && !diagnostics.isRunning,
            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
        ) {
            Text(
                text = "Install Latest Rotator (Testing)",
                color = MaruTextMuted,
                style = MaterialTheme.typography.bodySmall
            )
        }

        if (updateBusy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = CrunchyOrange,
                trackColor = CrunchyBorder
            )
        }
        updateText?.let { Text(it, color = MaruTextMuted) }
    }

    if (confirmDiagnostics) {
        AlertDialog(
            onDismissRequest = { confirmDiagnostics = false },
            title = { Text("Run diagnostic checks?") },
            text = {
                Text("Nanami collects device details and checks app services. The report stays on your device and excludes account names and tokens.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiagnostics = false
                        clipboardStatus = null
                        TorrentStreamService.generateLogDump(context)
                    },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                ) { Text("Generate") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDiagnostics = false },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                ) { Text("Cancel") }
            }
        )
    }

    availableUpdate?.let { release ->
        AlertDialog(
            onDismissRequest = { availableUpdate = null },
            title = {
                Text(
                    if (availableIsRotatorPrompt) "Install ${formatNanamiVersionLabel(release.version)}?"
                    else "Nanami Anime ${formatNanamiVersionLabel(release.version)}"
                )
            },
            text = {
                Text(
                    if (availableIsRotatorPrompt) {
                        "Rotator builds are pre-release testing builds straight from the latest changes and may contain unfinished tweaks. Download and open Android's installer?"
                    } else {
                        "Download the signed update and open Android's installer?"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val allowSame = availableAllowSameCode
                        availableUpdate = null
                        startDownloadAndInstall(release, allowSameCode = allowSame)
                    },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                ) {
                    Text(if (availableIsRotatorPrompt) "Install Rotator" else "Download Update")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { availableUpdate = null },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                ) {
                    Text(if (availableIsRotatorPrompt) "Cancel" else "Later")
                }
            }
        )
    }
}
