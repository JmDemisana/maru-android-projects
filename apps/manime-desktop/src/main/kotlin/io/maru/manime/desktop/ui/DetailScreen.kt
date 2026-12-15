package io.maru.manime.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.maru.manime.*
import io.maru.manime.desktop.NanamiDesktopController
import io.maru.manime.desktop.UndubbedPromptState
import io.maru.manime.desktop.engine.DesktopDownloadState
import io.maru.manime.desktop.engine.DesktopOfflineEpisode
import io.maru.manime.desktop.engine.DesktopStore
import io.maru.manime.desktop.engine.DesktopTorrentEngine
import io.maru.manime.extensions.CrunchyEpisodeMeta
import io.maru.manime.extensions.DubScheduleInfo
import io.maru.manime.extensions.formatReleaseCountdown
import java.util.Locale

@Composable
fun SeriesDetailScreen(
    controller: NanamiDesktopController,
    hasMiniplayer: Boolean
) {
    val state by controller.detailState.collectAsState()
    val detail = state ?: return
    val prefs by controller.prefs.collectAsState()
    val downloads by controller.downloads.collectAsState()
    val knownDubs by KnownDubRegistry.dubbedIds.collectAsState()

    val media = detail.media
    val isDubbed = media.hasEnglishDub || media.mediaId in knownDubs
    val advisory = remember(media) { deriveContentAdvisory(media.isAdult, media.genres, media.tags) }
    val downloadsByEp = remember(downloads, media.mediaId) {
        downloads.filter { it.mediaId == media.mediaId }.associateBy { it.episodeNumber }
    }

    var rightTab by remember(media.mediaId) { mutableStateOf("EPISODES") }
    var showListEditor by remember { mutableStateOf(false) }
    var showBatchDialog by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
        // Ambient blurred hero backdrop (matches Tauri aesthetic!)
        CrossfadeImage(
            model = media.bannerUrl ?: media.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .blur(48.dp)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
                .background(
                    Brush.verticalGradient(
                        0f to Color(0xBB08090C),
                        0.6f to Color(0xE808090C),
                        1f to CrunchyBgBlack
                    )
                )
        )

        // Widescreen 2-column split (Left: Poster, CTA, Countdowns, Audio Split; Right: Tabs + Episodes/Overview)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = if (hasMiniplayer) 94.dp else 18.dp),
            horizontalArrangement = Arrangement.spacedBy(26.dp)
        ) {
            // LEFT COLUMN (Fixed 350dp scrollable metadata & primary controls)
            Column(
                modifier = Modifier
                    .width(350.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
                    CrossfadeImage(
                        model = media.coverUrl,
                        contentDescription = media.title,
                        modifier = Modifier
                            .width(122.dp)
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = media.title,
                            color = Color.White,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Black,
                            lineHeight = 25.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaLine = buildList {
                            media.averageScore?.takeIf { it > 0 }?.let { add(String.format(Locale.US, "★ %.1f", it / 10.0)) }
                            media.format?.let(::add)
                            media.seasonYear?.let { add(it.toString()) }
                            media.episodes?.let { add("$it eps") }
                        }.joinToString(" • ")
                        Text(metaLine, color = MaruTextMuted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)

                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isDubbed) CrunchyTeal.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, if (isDubbed) CrunchyTeal.copy(alpha = 0.55f) else CrunchyBorder)
                        ) {
                            Text(
                                text = if (isDubbed) "Dub | Sub Available" else "Subtitled",
                                color = if (isDubbed) CrunchyTeal else Color(0xFFD5D8E4),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                // Dual Sub & English Dub Countdown Strip (AniList nextAiring + AniSchedule Dub ETA!)
                DualCountdownStrip(media = media, dubSchedule = detail.dubSchedule)

                // Primary Watch / Resume button
                val resumeEpNum = (media.progress + 1).coerceIn(1, detail.episodes.size.coerceAtLeast(1))
                val targetEp = detail.episodes.firstOrNull { it.episodeNumber == resumeEpNum }
                    ?: detail.episodes.firstOrNull()
                    ?: CrunchyEpisodeMeta(episodeNumber = 1, title = "Episode 1")

                Button(
                    onClick = {
                        controller.playEpisodeWithDubCheck(
                            media = media,
                            episodes = detail.episodes.ifEmpty { listOf(targetEp) },
                            episode = targetEp,
                            mappings = detail.mappings,
                            dubSchedule = detail.dubSchedule
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (media.progress > 0) "Resume Episode ${targetEp.episodeNumber}" else "Start Watching E${targetEp.episodeNumber}",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 14.5.sp
                    )
                }

                // List Entry + Batch Download Row
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    val inList = !media.listStatus.isNullOrBlank()
                    OutlinedButton(
                        onClick = { showListEditor = true },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, if (inList) CrunchyOrange.copy(alpha = 0.7f) else CrunchyBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (inList) CrunchyOrange.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.05f),
                            contentColor = Color.White
                        ),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) {
                        Icon(if (inList) Icons.Filled.BookmarkAdded else Icons.Filled.BookmarkAdd, contentDescription = null, tint = if (inList) CrunchyOrange else Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = media.listStatus?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "Add to List",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    OutlinedButton(
                        onClick = { showBatchDialog = true },
                        enabled = detail.episodes.isNotEmpty(),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.55f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = CrunchyTeal.copy(alpha = 0.10f),
                            contentColor = CrunchyTeal
                        ),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Batch", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Audio Split Selector (Subtitled / English Dub)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.055f))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("SUB" to "Subtitled", "DUB" to "English Dub").forEach { (id, label) ->
                        val active = prefs.preferredAudio == id
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (active) CrunchyOrange else Color.Transparent)
                                .clickable { DesktopStore.update { it.copy(preferredAudio = id) } }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                color = if (active) Color.Black else MaruTextMuted,
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Content Advisory Card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.045f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Content Rating", color = MaruTextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        CrunchyAdvisoryRow(advisory = advisory)
                    }
                }

                // Genre Pills
                if (media.genres.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        media.genres.forEach { g ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color.White.copy(alpha = 0.07f),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                            ) {
                                Text(g, color = Color(0xFFDDE0EA), fontSize = 11.5.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                            }
                        }
                    }
                }
            }

            // RIGHT COLUMN (Tabs: Episodes | Overview & Cast | Similar)
            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    listOf(
                        "EPISODES" to "Episodes (${detail.episodes.size})",
                        "OVERVIEW" to "Overview & Cast",
                        "SIMILAR" to "More Like This"
                    ).forEach { (id, label) ->
                        val active = rightTab == id
                        Column(
                            modifier = Modifier.clickable { rightTab = id }.padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = label,
                                color = if (active) CrunchyOrange else MaruTextMuted,
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .width(50.dp)
                                    .height(2.5.dp)
                                    .background(if (active) CrunchyOrange else Color.Transparent, CircleShape)
                            )
                        }
                    }
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

                when (rightTab) {
                    "EPISODES" -> {
                        if (detail.loading && detail.episodes.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = CrunchyOrange)
                            }
                        } else if (detail.episodes.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("No aired episodes available yet.", color = MaruTextMuted, fontSize = 14.sp)
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(detail.episodes, key = { it.episodeNumber }) { ep ->
                                    DetailEpisodeRow(
                                        media = media,
                                        episode = ep,
                                        watched = ep.episodeNumber <= media.progress,
                                        dubSchedule = detail.dubSchedule,
                                        prefersDub = prefs.preferredAudio == "DUB",
                                        downloadEntry = downloadsByEp[ep.episodeNumber],
                                        onPlay = {
                                            controller.playEpisodeWithDubCheck(
                                                media = media,
                                                episodes = detail.episodes,
                                                episode = ep,
                                                mappings = detail.mappings,
                                                dubSchedule = detail.dubSchedule
                                            )
                                        },
                                        onDownload = {
                                            DesktopTorrentEngine.enqueueDownload(
                                                media = media,
                                                episodeNum = ep.episodeNumber,
                                                episodeTitle = ep.title,
                                                thumbnailUrl = ep.thumbnail
                                            )
                                            controller.showToast("Queued Episode ${ep.episodeNumber} for download")
                                        },
                                        onPauseDownload = {
                                            DesktopTorrentEngine.pauseDownload(media.mediaId, ep.episodeNumber)
                                        },
                                        onResumeDownload = { dl ->
                                            DesktopTorrentEngine.resumeDownload(dl)
                                        },
                                        onDeleteDownload = {
                                            DesktopTorrentEngine.removeDownload(media.mediaId, ep.episodeNumber)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    "OVERVIEW" -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Synopsis", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                                    val cleanSyn = remember(media.description) {
                                        media.description.orEmpty().replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                                            .replace(Regex("<[^>]+>"), "").trim()
                                    }
                                    Text(
                                        text = cleanSyn.ifBlank { "No synopsis available." },
                                        color = Color(0xFFDDE0EA),
                                        fontSize = 14.sp,
                                        lineHeight = 22.sp
                                    )
                                }
                            }
                            if (detail.friends.isNotEmpty()) {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Friends Watching", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                                        detail.friends.forEach { fr ->
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(CrunchyCardBg)
                                                    .padding(10.dp)
                                            ) {
                                                CrossfadeImage(fr.userAvatar, fr.userName, Modifier.size(30.dp).clip(CircleShape))
                                                Text(fr.userName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                                Spacer(Modifier.weight(1f))
                                                Text(
                                                    listOfNotNull(fr.status, fr.progress).joinToString(" • "),
                                                    color = CrunchyTeal,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (detail.cast.isNotEmpty()) {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("Characters & Voice Cast", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                                        detail.cast.take(12).forEach { member ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(CrunchyCardBg)
                                                    .padding(10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                CrossfadeImage(member.characterImage, member.characterName, Modifier.size(44.dp).clip(CircleShape))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(member.characterName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                                    Text(member.role.orEmpty(), color = MaruTextMuted, fontSize = 11.5.sp)
                                                }
                                                val va = if (prefs.preferredAudio == "DUB") member.englishVa ?: member.japaneseVa else member.japaneseVa ?: member.englishVa
                                                if (va != null) {
                                                    Column(horizontalAlignment = Alignment.End) {
                                                        Text(va.name, color = Color(0xFFE0E3EC), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                                        Text(va.language, color = CrunchyTeal, fontSize = 11.sp)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    "SIMILAR" -> {
                        if (detail.similar.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("No recommendations found.", color = MaruTextMuted)
                            }
                        } else {
                            LazyRow(
                                contentPadding = PaddingValues(vertical = 18.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                items(detail.similar, key = { it.mediaId }) { item ->
                                    PosterCard(
                                        media = item,
                                        onClick = { controller.openSeriesDetail(item) },
                                        modifier = Modifier.width(164.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showListEditor) {
        ListEditorDialog(
            media = media,
            onDismiss = { showListEditor = false },
            onSave = { st, prog, sc, notes ->
                showListEditor = false
                controller.saveListEntry(media, st, prog, sc, notes)
            },
            onDelete = {
                showListEditor = false
                controller.deleteListEntry(media)
            }
        )
    }

    if (showBatchDialog) {
        BatchDownloadDialog(
            media = media,
            episodes = detail.episodes,
            dubSchedule = detail.dubSchedule,
            prefersDub = prefs.preferredAudio == "DUB",
            onDismiss = { showBatchDialog = false },
            onStart = { selectedEps ->
                showBatchDialog = false
                selectedEps.forEach { ep ->
                    DesktopTorrentEngine.enqueueDownload(
                        media = media,
                        episodeNum = ep.episodeNumber,
                        episodeTitle = ep.title,
                        thumbnailUrl = ep.thumbnail
                    )
                }
                controller.showToast("Queued ${selectedEps.size} episode(s) for download")
            }
        )
    }
}

@Composable
private fun DualCountdownStrip(media: AnimeMedia, dubSchedule: DubScheduleInfo?) {
    val subCountdown = remember(media.nextEpisode, media.nextEpisodeAt) {
        val at = media.nextEpisodeAt ?: return@remember null
        val fmt = formatReleaseCountdown(at) ?: return@remember null
        val ep = media.nextEpisode
        if (ep != null) "Sub Ep $ep • $fmt" else "Next Ep • $fmt"
    }
    val dubCountdown = remember(dubSchedule) { dubSchedule?.upcomingDubCountdownLabel() }

    if (subCountdown == null && dubCountdown == null) return

    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        if (subCountdown != null) {
            Surface(
                shape = RoundedCornerShape(9.dp),
                color = CrunchyOrange.copy(alpha = 0.13f),
                border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.40f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(shape = RoundedCornerShape(4.dp), color = CrunchyOrange) {
                        Text("SUB", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                    Text(subCountdown, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (dubCountdown != null) {
            Surface(
                shape = RoundedCornerShape(9.dp),
                color = CrunchyTeal.copy(alpha = 0.13f),
                border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(shape = RoundedCornerShape(4.dp), color = CrunchyTeal) {
                        Text("DUB", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                    Text(dubCountdown, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun DetailEpisodeRow(
    media: AnimeMedia,
    episode: CrunchyEpisodeMeta,
    watched: Boolean,
    dubSchedule: DubScheduleInfo?,
    prefersDub: Boolean,
    downloadEntry: DesktopOfflineEpisode?,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: (DesktopOfflineEpisode) -> Unit,
    onDeleteDownload: () -> Unit
) {
    val isKnownUndubbed = prefersDub && dubSchedule?.isEpisodeKnownUndubbed(episode.episodeNumber) == true
    val isNextDub = dubSchedule?.nextDubEpisode == episode.episodeNumber

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.035f))
            .clickable(onClick = onPlay)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .width(156.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(CrunchyCardBg)
        ) {
            CrossfadeImage(
                model = episode.thumbnail ?: media.bannerUrl ?: media.coverUrl,
                contentDescription = episode.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color(0xCC000000),
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
            ) {
                Text(
                    text = "E${episode.episodeNumber}",
                    color = Color.White,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            if (downloadEntry?.isCompleted == true) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = CrunchyTeal,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                ) {
                    Text("OFFLINE", color = Color.Black, fontSize = 9.5.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                }
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "${episode.episodeNumber}. ${episode.title}",
                    color = Color.White,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (watched) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Watched", tint = CrunchyTeal, modifier = Modifier.size(16.dp))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                episode.durationMinutes?.let { Text("${it}m", color = MaruTextMuted, fontSize = 11.5.sp) }
                if (isKnownUndubbed) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color.White.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                    ) {
                        Text("SUB ONLY", color = Color(0xFFD4D8E5), fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                    }
                    if (isNextDub) {
                        dubSchedule?.upcomingDubCountdownLabel()?.let { eta ->
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = CrunchyTeal.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.45f))
                            ) {
                                Text(eta, color = CrunchyTeal, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                            }
                        }
                    }
                }
            }

            if (!episode.overview.isNullOrBlank()) {
                Text(
                    text = episode.overview!!,
                    color = Color(0xFFAEB3C2),
                    fontSize = 12.5.sp,
                    lineHeight = 17.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Per-episode Download / Pause / Resume / Delete pill
        when {
            downloadEntry == null -> {
                OutlinedButton(
                    onClick = onDownload,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, CrunchyBorder),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Icon(Icons.Filled.Download, contentDescription = "Download", tint = Color.White, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
            downloadEntry.isCompleted -> {
                IconButton(onClick = onDeleteDownload) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove Offline", tint = Color(0xFFFF8A80))
                }
            }
            downloadEntry.state == DesktopDownloadState.DOWNLOADING || downloadEntry.state == DesktopDownloadState.QUEUED -> {
                OutlinedButton(
                    onClick = onPauseDownload,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.65f)),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text("${downloadEntry.progressPercent}% • Pause", color = CrunchyOrange, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
            else -> {
                OutlinedButton(
                    onClick = { onResumeDownload(downloadEntry) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, CrunchyGold.copy(alpha = 0.65f)),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text("Resume (${downloadEntry.progressPercent}%)", color = CrunchyGold, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun ListEditorDialog(
    media: AnimeMedia,
    onDismiss: () -> Unit,
    onSave: (String, Int, Double?, String?) -> Unit,
    onDelete: () -> Unit
) {
    var status by remember { mutableStateOf(media.listStatus ?: "CURRENT") }
    var progress by remember { mutableStateOf(media.progress) }
    var scoreText by remember { mutableStateOf(media.score?.toString().orEmpty()) }
    var notes by remember { mutableStateOf(media.notes.orEmpty()) }
    val maxEps = media.episodes ?: 9999

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = CrunchySurface,
            border = BorderStroke(1.dp, CrunchyBorder),
            modifier = Modifier.width(440.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Edit List Entry", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                Text(media.title, color = CrunchyOrange, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)

                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("CURRENT" to "Watching", "PLANNING" to "Plan", "COMPLETED" to "Done", "PAUSED" to "Paused", "DROPPED" to "Dropped").forEach { (id, label) ->
                        FilterChipBox(label, status == id) { status = id }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Progress:", color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = { progress = (progress - 1).coerceAtLeast(0) }) { Text("-", color = Color.White) }
                    Text("$progress / ${media.episodes ?: "?"}", color = CrunchyOrange, fontWeight = FontWeight.ExtraBold)
                    OutlinedButton(onClick = { progress = (progress + 1).coerceAtMost(maxEps) }) { Text("+", color = Color.White) }
                }

                OutlinedTextField(
                    value = scoreText,
                    onValueChange = { scoreText = it },
                    label = { Text("Score (0-10 or 0-100)", color = MaruTextMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = CrunchyOrange, unfocusedBorderColor = CrunchyBorder, focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes", color = MaruTextMuted) },
                    minLines = 2,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = CrunchyOrange, unfocusedBorderColor = CrunchyBorder, focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (!media.listStatus.isNullOrBlank()) {
                        TextButton(onClick = onDelete) { Text("Remove", color = Color(0xFFFF8A80)) }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel", color = MaruTextMuted) }
                    Button(
                        onClick = { onSave(status, progress, scoreText.toDoubleOrNull(), notes.takeIf { it.isNotBlank() }) },
                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                    ) { Text("Save", fontWeight = FontWeight.ExtraBold) }
                }
            }
        }
    }
}

@Composable
private fun BatchDownloadDialog(
    media: AnimeMedia,
    episodes: List<CrunchyEpisodeMeta>,
    dubSchedule: DubScheduleInfo?,
    prefersDub: Boolean,
    onDismiss: () -> Unit,
    onStart: (List<CrunchyEpisodeMeta>) -> Unit
) {
    var skipUndubbed by remember { mutableStateOf(prefersDub && dubSchedule?.dubbedUpToEpisode != null) }
    val eligible = remember(episodes, skipUndubbed, dubSchedule) {
        if (skipUndubbed && dubSchedule != null) episodes.filterNot { dubSchedule.isEpisodeKnownUndubbed(it.episodeNumber) }
        else episodes
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = CrunchySurface,
            border = BorderStroke(1.dp, CrunchyBorder),
            modifier = Modifier.width(420.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Batch Download Episodes", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    "Queue ${eligible.size} episode(s) of ${media.title} for offline playback.",
                    color = MaruTextMuted,
                    fontSize = 13.sp
                )
                if (dubSchedule?.dubbedUpToEpisode != null) {
                    GlassFeatureRow(
                        label = "Skip undubbed episodes",
                        subtitle = "Dub currently available through Ep ${dubSchedule.dubbedUpToEpisode}",
                        checked = skipUndubbed,
                        onCheckedChange = { skipUndubbed = it }
                    )
                }
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss) { Text("Cancel", color = MaruTextMuted) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onStart(eligible) },
                        enabled = eligible.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                    ) { Text("Download ${eligible.size} Eps", fontWeight = FontWeight.ExtraBold) }
                }
            }
        }
    }
}

@Composable
fun UndubbedEpisodeDialog(
    prompt: UndubbedPromptState,
    onWatchSubtitled: () -> Unit,
    onDismiss: () -> Unit
) {
    val eta = prompt.dubSchedule?.upcomingDubCountdownLabel()
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = CrunchySurface,
            border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.65f)),
            modifier = Modifier.width(430.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("English Dub Not Out Yet", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    text = "Episode ${prompt.episode.episodeNumber} of ${prompt.media.title} is currently Subtitled only." +
                        if (eta != null) "\nUpcoming schedule: $eta" else "",
                    color = Color(0xFFDDE0EA),
                    fontSize = 13.5.sp,
                    lineHeight = 19.5.sp
                )
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss) { Text("Wait for Dub", color = MaruTextMuted) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onWatchSubtitled,
                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                    ) { Text("Watch Subtitled", fontWeight = FontWeight.ExtraBold) }
                }
            }
        }
    }
}
