package io.maru.manime.desktop.engine

import io.maru.manime.AniListUser
import io.maru.manime.AnimeMedia
import io.maru.manime.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

data class SavedAniListAccount(
    val userId: Int,
    val username: String,
    val avatarUrl: String?,
    val token: String,
    val scoreFormat: String = "POINT_100"
)

data class GuestListEntry(
    val mediaId: Int,
    val title: String,
    val coverUrl: String?,
    val episodes: Int?,
    val format: String?,
    val status: String?,
    val season: String?,
    val seasonYear: Int?,
    val averageScore: Int?,
    val isAdult: Boolean,
    val listStatus: String, // CURRENT | PLANNING | COMPLETED | PAUSED | DROPPED
    val progress: Int,
    val score: Double?,
    val notes: String?,
    val updatedAt: Long
) {
    fun toAnimeMedia(): AnimeMedia = AnimeMedia(
        mediaId = mediaId,
        title = title,
        titleEnglish = title,
        titleRomaji = title,
        coverUrl = coverUrl,
        bannerUrl = null,
        accentColor = null,
        episodes = episodes,
        format = format,
        status = status,
        season = season,
        seasonYear = seasonYear,
        averageScore = averageScore,
        genres = emptyList(),
        description = null,
        siteUrl = null,
        isAdult = isAdult,
        nextEpisode = null,
        nextEpisodeAt = null,
        externalLinks = emptyList(),
        listEntryId = null,
        listStatus = listStatus,
        progress = progress,
        score = score,
        notes = notes,
        isPrivate = false,
        updatedAt = updatedAt
    )
}

data class DesktopPreferences(
    val preferredAudio: String = "SUB", // SUB | DUB
    val preferredQuality: String = "1080p", // 1080p | 720p | 4K
    val autoSkipOp: Boolean = false,
    val autoSkipEd: Boolean = false,
    val autoNext: Boolean = true,
    val hideNsfw: Boolean = true,
    val subtitleScale: Float = 1.0f,
    val subtitleMarginY: Int = 26,
    val subtitleColorHex: String = "#FFFFFF",
    val subtitleBgOpacity: Float = 0.45f,
    val defaultSpeed: Double = 1.0,
    val volume: Int = 100,
    val muted: Boolean = false,
    val drawerOpen: Boolean = true,
    val torrentSpeedLimitKbps: Int = 0,
    val downloadDir: String = "",
    val lastSeenWhatsNewVersion: String = "",
    val dismissedNoticeIds: Set<String> = emptySet(),
    val activeAccountUserId: Int? = null,
    val accounts: List<SavedAniListAccount> = emptyList(),
    val guestEntries: Map<Int, GuestListEntry> = emptyMap(),
    val resumePositionsMs: Map<String, Long> = emptyMap(), // "mediaId:ep" -> posMs
    val seriesSourcePrefs: Map<Int, String> = emptyMap() // mediaId -> PlaybackSourcePreference.encode()
) {
    val activeAccount: SavedAniListAccount?
        get() = accounts.firstOrNull { it.userId == activeAccountUserId } ?: accounts.firstOrNull()
}

object DesktopStore {
    private val ioLock = Any()
    private val _prefs = MutableStateFlow(DesktopPreferences())
    val prefs: StateFlow<DesktopPreferences> = _prefs.asStateFlow()

    fun appDataDir(): File {
        val base = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home")
        return File(base, "NanamiAnime").also { it.mkdirs() }
    }

    fun defaultDownloadsDir(): File {
        val configured = _prefs.value.downloadDir.trim()
        if (configured.isNotEmpty()) {
            return File(configured).also { it.mkdirs() }
        }
        val home = System.getProperty("user.home") ?: "."
        return File(File(home, "Videos"), "Nanami Anime/Downloads").also { it.mkdirs() }
    }

    fun clipsDir(): File {
        val home = System.getProperty("user.home") ?: "."
        return File(File(home, "Videos"), "Nanami Anime/Clips").also { it.mkdirs() }
    }

    private fun stateFile(): File = File(appDataDir(), "state.json")

    fun load() {
        synchronized(ioLock) {
            val file = stateFile()
            if (!file.isFile) {
                _prefs.value = DesktopPreferences(downloadDir = defaultDownloadsDir().absolutePath)
                return
            }
            runCatching {
                val json = JSONObject(file.readText(Charsets.UTF_8))
                _prefs.value = decodePreferences(json)
            }.onFailure {
                _prefs.value = DesktopPreferences(downloadDir = defaultDownloadsDir().absolutePath)
            }
        }
    }

    fun update(transform: (DesktopPreferences) -> DesktopPreferences) {
        synchronized(ioLock) {
            val updated = transform(_prefs.value)
            _prefs.value = updated
            runCatching { persistAtomic(stateFile(), encodePreferences(updated)) }
        }
    }

    fun saveAccount(user: AniListUser, token: String) {
        update { cur ->
            val account = SavedAniListAccount(
                userId = user.id,
                username = user.name,
                avatarUrl = user.avatarUrl,
                token = token,
                scoreFormat = user.scoreFormat
            )
            val others = cur.accounts.filterNot { it.userId == user.id }
            cur.copy(
                activeAccountUserId = user.id,
                accounts = listOf(account) + others
            )
        }
    }

    fun removeAccount(userId: Int) {
        update { cur ->
            val remaining = cur.accounts.filterNot { it.userId == userId }
            val nextActive = if (cur.activeAccountUserId == userId) remaining.firstOrNull()?.userId else cur.activeAccountUserId
            cur.copy(accounts = remaining, activeAccountUserId = nextActive)
        }
    }

    fun saveGuestEntry(media: AnimeMedia, status: String, progress: Int, score: Double?, notes: String?) {
        update { cur ->
            val entry = GuestListEntry(
                mediaId = media.mediaId,
                title = media.title,
                coverUrl = media.coverUrl,
                episodes = media.episodes,
                format = media.format,
                status = media.status,
                season = media.season,
                seasonYear = media.seasonYear,
                averageScore = media.averageScore,
                isAdult = media.isAdult,
                listStatus = status,
                progress = progress,
                score = score,
                notes = notes,
                updatedAt = System.currentTimeMillis() / 1000L
            )
            cur.copy(guestEntries = cur.guestEntries + (media.mediaId to entry))
        }
    }

    fun removeGuestEntry(mediaId: Int) {
        update { cur -> cur.copy(guestEntries = cur.guestEntries - mediaId) }
    }

    fun saveResumePosition(mediaId: Int, episodeNum: Int, positionMs: Long, durationMs: Long) {
        if (mediaId <= 0 || episodeNum <= 0) return
        val key = "$mediaId:$episodeNum"
        update { cur ->
            val next = cur.resumePositionsMs.toMutableMap()
            if (durationMs > 0L && positionMs >= (durationMs * 0.92).toLong()) {
                next.remove(key)
            } else if (positionMs > 4_000L) {
                next[key] = positionMs
                if (next.size > 400) {
                    val oldest = next.keys.first()
                    next.remove(oldest)
                }
            }
            cur.copy(resumePositionsMs = next)
        }
    }

    fun getResumePositionMs(mediaId: Int, episodeNum: Int): Long =
        _prefs.value.resumePositionsMs["$mediaId:$episodeNum"] ?: 0L

    internal fun encodePreferences(p: DesktopPreferences): JSONObject = JSONObject().apply {
        put("preferredAudio", p.preferredAudio)
        put("preferredQuality", p.preferredQuality)
        put("autoSkipOp", p.autoSkipOp)
        put("autoSkipEd", p.autoSkipEd)
        put("autoNext", p.autoNext)
        put("hideNsfw", p.hideNsfw)
        put("subtitleScale", p.subtitleScale.toDouble())
        put("subtitleMarginY", p.subtitleMarginY)
        put("subtitleColorHex", p.subtitleColorHex)
        put("subtitleBgOpacity", p.subtitleBgOpacity.toDouble())
        put("defaultSpeed", p.defaultSpeed)
        put("volume", p.volume)
        put("muted", p.muted)
        put("drawerOpen", p.drawerOpen)
        put("torrentSpeedLimitKbps", p.torrentSpeedLimitKbps)
        put("downloadDir", p.downloadDir)
        put("lastSeenWhatsNewVersion", p.lastSeenWhatsNewVersion)
        put("dismissedNoticeIds", JSONArray(p.dismissedNoticeIds.toList()))
        if (p.activeAccountUserId != null) put("activeAccountUserId", p.activeAccountUserId)
        put("accounts", JSONArray().apply {
            for (acc in p.accounts) {
                put(JSONObject().apply {
                    put("userId", acc.userId)
                    put("username", acc.username)
                    if (acc.avatarUrl != null) put("avatarUrl", acc.avatarUrl)
                    put("token", acc.token)
                    put("scoreFormat", acc.scoreFormat)
                })
            }
        })
        put("guestEntries", JSONArray().apply {
            for (e in p.guestEntries.values) {
                put(JSONObject().apply {
                    put("mediaId", e.mediaId)
                    put("title", e.title)
                    if (e.coverUrl != null) put("coverUrl", e.coverUrl)
                    if (e.episodes != null) put("episodes", e.episodes)
                    if (e.format != null) put("format", e.format)
                    if (e.status != null) put("status", e.status)
                    if (e.season != null) put("season", e.season)
                    if (e.seasonYear != null) put("seasonYear", e.seasonYear)
                    if (e.averageScore != null) put("averageScore", e.averageScore)
                    put("isAdult", e.isAdult)
                    put("listStatus", e.listStatus)
                    put("progress", e.progress)
                    if (e.score != null) put("score", e.score)
                    if (e.notes != null) put("notes", e.notes)
                    put("updatedAt", e.updatedAt)
                })
            }
        })
        put("resumePositionsMs", JSONObject().apply {
            for ((k, v) in p.resumePositionsMs) put(k, v)
        })
        put("seriesSourcePrefs", JSONObject().apply {
            for ((k, v) in p.seriesSourcePrefs) put(k.toString(), v)
        })
    }

    internal fun decodePreferences(json: JSONObject): DesktopPreferences {
        val accounts = mutableListOf<SavedAniListAccount>()
        val accArr = json.optJSONArray("accounts")
        if (accArr != null) {
            for (i in 0 until accArr.length()) {
                val o = accArr.optJSONObject(i) ?: continue
                val id = o.optInt("userId", 0)
                val token = o.optString("token", "")
                if (id > 0 && token.isNotBlank()) {
                    accounts += SavedAniListAccount(
                        userId = id,
                        username = o.optString("username", "User"),
                        avatarUrl = o.optString("avatarUrl", "").takeIf { it.isNotBlank() && it != "null" },
                        token = token,
                        scoreFormat = o.optString("scoreFormat", "POINT_100")
                    )
                }
            }
        }
        val guestEntries = LinkedHashMap<Int, GuestListEntry>()
        val gArr = json.optJSONArray("guestEntries")
        if (gArr != null) {
            for (i in 0 until gArr.length()) {
                val o = gArr.optJSONObject(i) ?: continue
                val id = o.optInt("mediaId", 0)
                if (id <= 0) continue
                guestEntries[id] = GuestListEntry(
                    mediaId = id,
                    title = o.optString("title", "Anime"),
                    coverUrl = o.optString("coverUrl", "").takeIf { it.isNotBlank() && it != "null" },
                    episodes = if (o.has("episodes") && !o.isNull("episodes")) o.optInt("episodes") else null,
                    format = o.optString("format", "").takeIf { it.isNotBlank() && it != "null" },
                    status = o.optString("status", "").takeIf { it.isNotBlank() && it != "null" },
                    season = o.optString("season", "").takeIf { it.isNotBlank() && it != "null" },
                    seasonYear = if (o.has("seasonYear") && !o.isNull("seasonYear")) o.optInt("seasonYear") else null,
                    averageScore = if (o.has("averageScore") && !o.isNull("averageScore")) o.optInt("averageScore") else null,
                    isAdult = o.optBoolean("isAdult", false),
                    listStatus = o.optString("listStatus", "CURRENT"),
                    progress = o.optInt("progress", 0),
                    score = if (o.has("score") && !o.isNull("score")) o.optDouble("score") else null,
                    notes = o.optString("notes", "").takeIf { it.isNotBlank() && it != "null" },
                    updatedAt = o.optLong("updatedAt", 0L)
                )
            }
        }
        val resumeMap = LinkedHashMap<String, Long>()
        json.optJSONObject("resumePositionsMs")?.let { obj ->
            for (k in obj.keys()) {
                val v = obj.optLong(k, 0L)
                if (v > 0L) resumeMap[k] = v
            }
        }
        val srcPrefs = LinkedHashMap<Int, String>()
        json.optJSONObject("seriesSourcePrefs")?.let { obj ->
            for (k in obj.keys()) {
                val id = k.toIntOrNull() ?: continue
                val v = obj.optString(k, "")
                if (v.isNotBlank()) srcPrefs[id] = v
            }
        }
        val dismissed = linkedSetOf<String>()
        json.optJSONArray("dismissedNoticeIds")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(dismissed::add)
            }
        }
        return DesktopPreferences(
            preferredAudio = json.optString("preferredAudio", "SUB").ifBlank { "SUB" },
            preferredQuality = json.optString("preferredQuality", "1080p").ifBlank { "1080p" },
            autoSkipOp = json.optBoolean("autoSkipOp", false),
            autoSkipEd = json.optBoolean("autoSkipEd", false),
            autoNext = json.optBoolean("autoNext", true),
            hideNsfw = json.optBoolean("hideNsfw", true),
            subtitleScale = json.optDouble("subtitleScale", 1.0).toFloat().coerceIn(0.6f, 2.0f),
            subtitleMarginY = json.optInt("subtitleMarginY", 26).coerceIn(0, 120),
            subtitleColorHex = json.optString("subtitleColorHex", "#FFFFFF").ifBlank { "#FFFFFF" },
            subtitleBgOpacity = json.optDouble("subtitleBgOpacity", 0.45).toFloat().coerceIn(0f, 1f),
            defaultSpeed = json.optDouble("defaultSpeed", 1.0).coerceIn(0.5, 2.0),
            volume = json.optInt("volume", 100).coerceIn(0, 150),
            muted = json.optBoolean("muted", false),
            drawerOpen = json.optBoolean("drawerOpen", true),
            torrentSpeedLimitKbps = json.optInt("torrentSpeedLimitKbps", 0).coerceAtLeast(0),
            downloadDir = json.optString("downloadDir", ""),
            lastSeenWhatsNewVersion = json.optString("lastSeenWhatsNewVersion", ""),
            dismissedNoticeIds = dismissed,
            activeAccountUserId = if (json.has("activeAccountUserId") && !json.isNull("activeAccountUserId")) {
                json.optInt("activeAccountUserId")
            } else null,
            accounts = accounts,
            guestEntries = guestEntries,
            resumePositionsMs = resumeMap,
            seriesSourcePrefs = srcPrefs
        )
    }

    private fun persistAtomic(file: File, json: JSONObject) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.toString(2), Charsets.UTF_8)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

data class DesktopRemoteNoticeAction(
    val label: String,
    val type: String,
    val url: String? = null
)

data class DesktopRemoteNotice(
    val id: String,
    val mode: String,
    val dismissible: Boolean,
    val showOnce: Boolean,
    val title: String,
    val message: String,
    val bullets: List<String>,
    val primaryAction: DesktopRemoteNoticeAction?,
    val secondaryAction: DesktopRemoteNoticeAction?
) {
    val isForceUpdate: Boolean get() = mode.equals("force_update", ignoreCase = true) || !dismissible
}

object DesktopRemoteNoticeManager {
    private const val APP_ID = "anime-desktop"
    private val NOTICE_URLS = listOf(
        "https://maruchan.pages.dev/apps/remote-notice.json",
        "https://raw.githubusercontent.com/JmDemisana/maru-website-cloudflare/main/public/apps/remote-notice.json"
    )
    const val RELEASES_URL = "https://github.com/JmDemisana/maru-multiplatform-projects/releases"

    private val client = OkHttpClient.Builder()
        .callTimeout(6, TimeUnit.SECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun fetchActiveNotice(
        versionName: String,
        channel: String,
        dismissedIds: Set<String>
    ): DesktopRemoteNotice? = withContext(Dispatchers.IO) {
        val nowSec = System.currentTimeMillis() / 1000L
        for (url in NOTICE_URLS) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "NanamiAnimeDesktop/$versionName")
                    .header("Cache-Control", "no-cache")
                    .build()
                val raw = client.newCall(req).readResponse { resp ->
                    if (!resp.isSuccessful) null else resp.body?.string()
                } ?: continue
                return@withContext pickMatchingNotice(raw, APP_ID, channel, versionName, dismissedIds, nowSec)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        null
    }

    internal fun pickMatchingNotice(
        rawJson: String,
        appId: String,
        channel: String,
        versionName: String,
        dismissedIds: Set<String>,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): DesktopRemoteNotice? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val arr = root.optJSONArray("notices") ?: return null
        val matched = mutableListOf<DesktopRemoteNotice>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optBoolean("active", false)) continue
            val id = obj.optString("id", "").trim()
            val title = obj.optString("title", "").trim()
            val message = obj.optString("message", "").trim()
            if (id.isEmpty() || (title.isEmpty() && message.isEmpty())) continue

            val appsArr = obj.optJSONArray("apps")
            val apps = (0 until (appsArr?.length() ?: 0)).mapNotNull { appsArr?.optString(it)?.trim()?.lowercase() }
            if (apps.isNotEmpty() && appId.lowercase() !in apps && "all" !in apps) continue

            val chArr = obj.optJSONArray("channels")
            val channels = (0 until (chArr?.length() ?: 0)).mapNotNull { chArr?.optString(it)?.trim()?.lowercase() }
            if (channels.isNotEmpty() && channel.lowercase() !in channels && "all" !in channels) continue

            val expiresAt = obj.optString("expiresAt", "").trim().takeIf { it.isNotEmpty() }
                ?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() }
            if (expiresAt != null && nowEpochSec > expiresAt) continue

            val minVer = obj.optString("minVersion", "").trim().takeIf { it.isNotEmpty() && it != "null" }
            val maxVer = obj.optString("maxVersion", "").trim().takeIf { it.isNotEmpty() && it != "null" }
            if (minVer != null && compareSemver(versionName, minVer) < 0) continue
            if (maxVer != null && compareSemver(versionName, maxVer) > 0) continue

            val mode = obj.optString("mode", "announcement").trim().lowercase()
            val dismissible = if (mode == "force_update") false else obj.optBoolean("dismissible", true)
            val showOnce = if (!dismissible) false else obj.optBoolean("showOnce", true)
            if (dismissible && showOnce && id in dismissedIds) continue

            val bullets = buildList {
                val bArr = obj.optJSONArray("bullets")
                if (bArr != null) {
                    for (j in 0 until bArr.length()) {
                        bArr.optString(j).trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }
            matched += DesktopRemoteNotice(
                id = id,
                mode = mode,
                dismissible = dismissible,
                showOnce = showOnce,
                title = title.ifEmpty { "Notice" },
                message = message,
                bullets = bullets,
                primaryAction = parseAction(obj.optJSONObject("primaryAction")),
                secondaryAction = parseAction(obj.optJSONObject("secondaryAction"))
            )
        }
        return matched.firstOrNull { it.isForceUpdate } ?: matched.firstOrNull()
    }

    private fun parseAction(obj: JSONObject?): DesktopRemoteNoticeAction? {
        if (obj == null) return null
        val label = obj.optString("label", "").trim()
        val type = obj.optString("type", "dismiss").trim().lowercase()
        val url = obj.optString("url", "").trim().takeIf { it.startsWith("https://", ignoreCase = true) }
        if (label.isEmpty()) return null
        if (type == "open_url" && url == null) return null
        return DesktopRemoteNoticeAction(label, type, url)
    }

    internal fun compareSemver(a: String, b: String): Int {
        fun parse(v: String): List<Long> {
            val clean = v.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            val core = clean.substringBefore('-')
            val pre = clean.substringAfter('-', "")
            val nums = core.split('.').map { it.toLongOrNull() ?: 0L }
            val stableFlag = if (pre.isEmpty()) 1L else 0L
            val preNum = pre.split('.', '-', '_').lastOrNull()?.toLongOrNull() ?: 0L
            return listOf(
                nums.getOrElse(0) { 0L },
                nums.getOrElse(1) { 0L },
                nums.getOrElse(2) { 0L },
                stableFlag,
                preNum
            )
        }
        val pa = parse(a)
        val pb = parse(b)
        for (i in pa.indices) {
            val cmp = pa[i].compareTo(pb[i])
            if (cmp != 0) return cmp
        }
        return 0
    }
}

data class DesktopReleaseCheck(
    val available: Boolean,
    val tag: String,
    val version: String,
    val downloadUrl: String?,
    val expectedSha256: String?,
    val notes: String?
)

object DesktopUpdater {
    private const val REPO = "JmDemisana/maru-multiplatform-projects"
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun checkForUpdate(
        currentVersion: String,
        rotatorChannel: Boolean
    ): DesktopReleaseCheck = withContext(Dispatchers.IO) {
        val tag = if (rotatorChannel) "nanami-anime-desktop-rotator" else "nanami-anime-desktop-latest"
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/tags/$tag")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "NanamiAnimeDesktop/$currentVersion")
            .build()
        val body = client.newCall(req).readResponse { resp ->
            if (!resp.isSuccessful) error("Release check returned HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val json = JSONObject(body)
        val assets = json.optJSONArray("assets") ?: JSONArray()
        var exeUrl: String? = null
        var updateJsonUrl: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            val url = a.optString("browser_download_url", "")
            if (name.endsWith("-setup.exe", ignoreCase = true) || name.endsWith(".exe", ignoreCase = true)) {
                exeUrl = url
            } else if (name.equals("update.json", ignoreCase = true)) {
                updateJsonUrl = url
            }
        }
        var remoteVersion = json.optString("name", "").substringAfter('(').substringBefore(')').trim()
        var expectedSha: String? = null
        if (!updateJsonUrl.isNullOrBlank()) {
            runCatching {
                val metaRaw = client.newCall(
                    Request.Builder().url(updateJsonUrl).header("User-Agent", "NanamiAnimeDesktop/$currentVersion").build()
                ).readResponse { if (it.isSuccessful) it.body?.string() else null }
                if (!metaRaw.isNullOrBlank()) {
                    val meta = JSONObject(metaRaw)
                    meta.optString("version", "").takeIf { it.isNotBlank() }?.let { remoteVersion = it }
                    meta.optString("sha256", "").takeIf { it.length == 64 }?.let { expectedSha = it.lowercase() }
                }
            }
        }
        val newer = if (rotatorChannel) {
            remoteVersion.isNotBlank() && remoteVersion != currentVersion
        } else {
            remoteVersion.isNotBlank() && DesktopRemoteNoticeManager.compareSemver(remoteVersion, currentVersion) > 0
        }
        DesktopReleaseCheck(
            available = newer && !exeUrl.isNullOrBlank(),
            tag = tag,
            version = remoteVersion.ifBlank { tag },
            downloadUrl = exeUrl,
            expectedSha256 = expectedSha,
            notes = json.optString("body", "").takeIf { it.isNotBlank() }
        )
    }

    suspend fun downloadAndRunInstaller(
        downloadUrl: String,
        expectedSha256: String?,
        onProgress: (Int, String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "NanamiAnimeUpdate").also { it.mkdirs() }
        val installer = File(tempDir, "NanamiAnime-update-setup.exe")
        onProgress(5, "Downloading installer...")
        val req = Request.Builder().url(downloadUrl).header("User-Agent", "NanamiAnimeDesktop").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
            val body = resp.body ?: error("Empty installer body")
            val total = body.contentLength()
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            body.byteStream().use { input ->
                installer.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val pct = ((downloaded * 90L) / total).toInt().coerceIn(5, 95)
                            onProgress(pct, "Downloading update ($pct%)...")
                        }
                    }
                }
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                installer.delete()
                error("Installer SHA-256 verification failed.")
            }
        }
        onProgress(100, "Launching installer...")
        ProcessBuilder(installer.absolutePath, "/S").start()
        true
    }
}
