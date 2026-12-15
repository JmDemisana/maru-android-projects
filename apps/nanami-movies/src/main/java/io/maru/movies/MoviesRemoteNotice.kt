package io.maru.movies

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.maru.manime.readResponse
import io.maru.manime.tv.isDesktopDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

internal data class MoviesRemoteNoticeAction(
    val label: String,
    val type: String, // "dismiss" | "trigger_update" | "open_url"
    val url: String? = null,
)

internal data class MoviesRemoteNotice(
    val id: String,
    val mode: String, // "announcement" | "soft_update" | "force_update"
    val dismissible: Boolean,
    val showOnce: Boolean,
    val title: String,
    val message: String,
    val bullets: List<String>,
    val primaryAction: MoviesRemoteNoticeAction?,
    val secondaryAction: MoviesRemoteNoticeAction?,
) {
    val isForceUpdate: Boolean get() = mode.equals("force_update", ignoreCase = true) || !dismissible
}

/**
 * Lightweight zero-backend remote announcement & force-update controller backed by
 * static JSON on Cloudflare Pages (`https://maruchan.pages.dev/apps/remote-notice.json`).
 * Strictly fail-open offline so downloaded movies & episodes always stay playable offline.
 */
internal object MoviesRemoteNoticeManager {
    private fun appId(): String = if (isDesktopDevice()) "movies-desktop" else "movies-android"
    private val NOTICE_URLS = listOf(
        "https://maruchan.pages.dev/apps/remote-notice.json",
        "https://raw.githubusercontent.com/JmDemisana/maru-website-cloudflare/main/public/apps/remote-notice.json",
    )
    const val RELEASES_FALLBACK_URL = "https://github.com/JmDemisana/maru-android-projects/releases"

    private val client = OkHttpClient.Builder()
        .callTimeout(6, TimeUnit.SECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun fetchActiveNotice(
        context: Context,
        dismissedIds: Set<String>,
    ): MoviesRemoteNotice? = withContext(Dispatchers.IO) {
        val versionName = MoviesUpdater.installedVersionName(context)
        val versionCode = MoviesUpdater.installedCode(context)
        val channel = if (MoviesUpdater.isRotatorChannel(context)) "rotator" else "stable"
        val nowEpochSec = System.currentTimeMillis() / 1000L

        for (url in NOTICE_URLS) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "NanamiMovies/$versionName")
                    .header("Cache-Control", "no-cache")
                    .build()
                val raw = client.newCall(req).readResponse { resp ->
                    if (!resp.isSuccessful) return@readResponse null
                    resp.body?.string()
                } ?: continue
                return@withContext pickMatchingNotice(
                    rawJson = raw,
                    appId = appId(),
                    channel = channel,
                    versionName = versionName,
                    versionCode = versionCode,
                    dismissedIds = dismissedIds,
                    nowEpochSec = nowEpochSec,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Try fallback URL or fail open offline
            }
        }
        null
    }

    internal fun pickMatchingNotice(
        rawJson: String,
        appId: String,
        channel: String,
        versionName: String,
        versionCode: Long,
        dismissedIds: Set<String>,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): MoviesRemoteNotice? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val arr = root.optJSONArray("notices") ?: return null
        val matched = mutableListOf<MoviesRemoteNotice>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optBoolean("active", false)) continue
            val id = obj.optString("id", "").trim()
            val title = obj.optString("title", "").trim()
            val message = obj.optString("message", "").trim()
            if (id.isEmpty() || (title.isEmpty() && message.isEmpty())) continue

            val appsArr = obj.optJSONArray("apps")
            val apps = (0 until (appsArr?.length() ?: 0))
                .mapNotNull { appsArr?.optString(it)?.trim()?.lowercase() }
            if (apps.isNotEmpty() && appId.lowercase() !in apps && "all" !in apps) continue

            val chArr = obj.optJSONArray("channels")
            val channels = (0 until (chArr?.length() ?: 0))
                .mapNotNull { chArr?.optString(it)?.trim()?.lowercase() }
            if (channels.isNotEmpty() && channel.lowercase() !in channels && "all" !in channels) continue

            val expiresAt = obj.optString("expiresAt", "").trim().takeIf { it.isNotEmpty() }
                ?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() }
            if (expiresAt != null && nowEpochSec > expiresAt) continue

            val minVer = obj.optString("minVersion", "").trim().takeIf { it.isNotEmpty() && it != "null" }
            val maxVer = obj.optString("maxVersion", "").trim().takeIf { it.isNotEmpty() && it != "null" }
            if (minVer != null && compareSemver(versionName, minVer) < 0) continue
            if (maxVer != null && compareSemver(versionName, maxVer) > 0) continue

            val minCode = obj.optLong("minVersionCode", -1L)
            val maxCode = obj.optLong("maxVersionCode", -1L)
            if (minCode > 0L && versionCode in 1 until minCode) continue
            if (maxCode > 0L && versionCode > maxCode) continue

            val mode = obj.optString("mode", "announcement").trim().lowercase()
            val dismissible = if (mode == "force_update") false else obj.optBoolean("dismissible", true)
            val showOnce = if (!dismissible) false else obj.optBoolean("showOnce", true)
            if (dismissible && showOnce && id in dismissedIds) continue

            val bulletsArr = obj.optJSONArray("bullets")
            val bullets = buildList {
                if (bulletsArr != null) {
                    for (j in 0 until bulletsArr.length()) {
                        bulletsArr.optString(j).trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }
            matched += MoviesRemoteNotice(
                id = id,
                mode = mode,
                dismissible = dismissible,
                showOnce = showOnce,
                title = title.ifEmpty { "Notice" },
                message = message,
                bullets = bullets,
                primaryAction = parseAction(obj.optJSONObject("primaryAction")),
                secondaryAction = parseAction(obj.optJSONObject("secondaryAction")),
            )
        }
        return matched.firstOrNull { it.isForceUpdate } ?: matched.firstOrNull()
    }

    private fun parseAction(obj: JSONObject?): MoviesRemoteNoticeAction? {
        if (obj == null) return null
        val label = obj.optString("label", "").trim()
        val type = obj.optString("type", "dismiss").trim().lowercase()
        val rawUrl = obj.optString("url", "").trim().takeIf { it.startsWith("https://", ignoreCase = true) }
        if (label.isEmpty()) return null
        if (type == "open_url" && rawUrl == null) return null
        return MoviesRemoteNoticeAction(label = label, type = type, url = rawUrl)
    }

    internal fun compareSemver(a: String, b: String): Int {
        fun parse(v: String): List<Long> {
            val clean = v.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            val core = clean.substringBefore('-')
            val pre = clean.substringAfter('-', "")
            val nums = core.split('.').map { it.toLongOrNull() ?: 0L }
            val major = nums.getOrElse(0) { 0L }
            val minor = nums.getOrElse(1) { 0L }
            val patch = nums.getOrElse(2) { 0L }
            val stableFlag = if (pre.isEmpty()) 1L else 0L
            val preNum = pre.split('.', '-', '_').lastOrNull()?.toLongOrNull() ?: 0L
            return listOf(major, minor, patch, stableFlag, preNum)
        }
        val pa = parse(a)
        val pb = parse(b)
        for (i in pa.indices) {
            val cmp = pa[i].compareTo(pb[i])
            if (cmp != 0) return cmp
        }
        return 0
    }

    fun openSafeHttpsUrl(context: Context, url: String) {
        if (!url.startsWith("https://", ignoreCase = true)) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

@Composable
internal fun MoviesRemoteNoticeDialog(
    notice: MoviesRemoteNotice,
    isUpdating: Boolean,
    updateStatus: String?,
    onTriggerUpdate: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (notice.dismissible) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = notice.dismissible,
            dismissOnClickOutside = notice.dismissible,
            usePlatformDefaultWidth = false,
        ),
    ) {
        val isUpdateNotice = notice.isForceUpdate || notice.mode == "soft_update"
        val accent = if (notice.isForceUpdate) NetflixRed else NetflixMatchGreen
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(12.dp),
            color = NetflixSurface,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.75f)),
            shadowElevation = 18.dp,
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = accent.copy(alpha = 0.16f),
                    ) {
                        Icon(
                            imageVector = if (isUpdateNotice) Icons.Default.SystemUpdate else Icons.Default.Campaign,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.padding(8.dp).size(22.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = notice.title,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        if (notice.isForceUpdate) {
                            Text(
                                text = "Required Update",
                                color = NetflixRed,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }

                if (notice.message.isNotBlank()) {
                    Text(
                        text = notice.message,
                        color = Color(0xFFDCE0EC),
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                    )
                }

                if (notice.bullets.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        notice.bullets.forEach { bullet ->
                            Text(
                                text = "• $bullet",
                                color = Color(0xFFC8CDD8),
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                }

                if (isUpdating) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = NetflixRed,
                        trackColor = NetflixBorder,
                    )
                }
                if (!updateStatus.isNullOrBlank()) {
                    Text(text = updateStatus, color = NetflixTextMuted, fontSize = 12.sp)
                }

                val primary = notice.primaryAction
                val secondary = notice.secondaryAction
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (primary != null) {
                        Button(
                            enabled = !isUpdating,
                            onClick = {
                                when (primary.type) {
                                    "trigger_update" -> onTriggerUpdate()
                                    "open_url" -> primary.url?.let(onOpenUrl)
                                    else -> if (notice.dismissible) onDismiss()
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NetflixRed,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(primary.label, fontWeight = FontWeight.ExtraBold)
                        }
                    } else if (notice.isForceUpdate) {
                        Button(
                            enabled = !isUpdating,
                            onClick = onTriggerUpdate,
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                        ) {
                            Text("Update Now", fontWeight = FontWeight.ExtraBold)
                        }
                    }

                    if (secondary != null) {
                        OutlinedButton(
                            enabled = !isUpdating,
                            onClick = {
                                when (secondary.type) {
                                    "trigger_update" -> onTriggerUpdate()
                                    "open_url" -> secondary.url?.let(onOpenUrl)
                                    else -> if (notice.dismissible) onDismiss()
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(42.dp),
                            border = BorderStroke(1.dp, NetflixBorder),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(secondary.label, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    } else if (notice.isForceUpdate) {
                        TextButton(
                            onClick = { onOpenUrl(MoviesRemoteNoticeManager.RELEASES_FALLBACK_URL) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open Releases Page", color = NetflixTextMuted, fontSize = 12.5.sp)
                        }
                    } else if (notice.dismissible && primary?.type != "dismiss") {
                        TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                            Text("Dismiss", color = NetflixTextMuted)
                        }
                    }
                }
            }
        }
    }
}
