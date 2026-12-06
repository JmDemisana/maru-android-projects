package io.maru.movies

import io.maru.manime.extensions.StremioStreamResult
import java.util.Locale

internal data class MultiEpisodePart(
    val partNumber: Int,
    val episodeNumber: Int,
    val title: String? = null,
)

internal data class MultiEpisodeCoverage(
    val season: Int,
    val fileEpisodes: List<Int>,
    val parts: List<MultiEpisodePart>,
    val segmentLabel: String? = null,
) {
    val episodes: List<Int> get() = parts.map { it.episodeNumber }.distinct()
    val isMultiEpisode: Boolean get() = parts.size >= 2
    val firstEpisode: Int get() = fileEpisodes.minOrNull() ?: parts.first().episodeNumber
    val lastEpisode: Int get() = fileEpisodes.maxOrNull() ?: parts.last().episodeNumber

    fun partIndexOf(episodeNumber: Int): Int? =
        parts.indexOfFirst { it.episodeNumber == episodeNumber }.takeIf { it >= 0 }
            ?: fileEpisodes.indexOf(episodeNumber).takeIf { it >= 0 }

    fun activePartIndex(positionMs: Long, durationMs: Long): Int {
        if (parts.size <= 1 || durationMs <= 0L) return 0
        return ((positionMs.coerceAtLeast(0L).toDouble() / durationMs.toDouble()) * parts.size)
            .toInt()
            .coerceIn(0, parts.size - 1)
    }

    fun activePart(positionMs: Long, durationMs: Long): MultiEpisodePart? =
        parts.getOrNull(activePartIndex(positionMs, durationMs))

    fun completedEpisodesAt(positionMs: Long, durationMs: Long, completionPercent: Int): List<Int> {
        if (!isMultiEpisode || durationMs <= 0L || positionMs <= 0L) return emptyList()
        val ratio = completionPercent.coerceIn(10, 100) / 100.0
        val partCount = parts.size
        val partLen = durationMs.toDouble() / partCount.toDouble()
        return parts.mapIndexedNotNull { idx, part ->
            val partStart = partLen * idx
            val perPartEnd = partStart + partLen * ratio
            val requiredPos = if (idx == partCount - 1) minOf(perPartEnd, durationMs.toDouble() * ratio) else perPartEnd
            if (positionMs.toDouble() >= requiredPos) part.episodeNumber else null
        }.distinct()
    }

    fun rangeLabel(): String = when {
        fileEpisodes.isEmpty() -> ""
        fileEpisodes.size == 1 -> "S${season}:E${fileEpisodes.first()}"
        else -> "S${season}:E${fileEpisodes.first()}-E${fileEpisodes.last()}"
    }

    fun badgeLabel(): String = "${parts.size}-in-1 · ${rangeLabel()}"

    fun liveNowLabel(positionMs: Long, durationMs: Long): String {
        val part = activePart(positionMs, durationMs)
        val partTitle = part?.title?.takeIf { it.isNotBlank() && !it.equals("Episode ${part.episodeNumber}", true) }
        return when {
            part != null && partTitle != null ->
                "${parts.size}-in-1 · Part ${part.partNumber}: $partTitle"
            part != null ->
                "${parts.size}-in-1 · Part ${part.partNumber} (S${season}:E${part.episodeNumber})"
            else -> badgeLabel()
        }
    }
}

private val videoExtRegex = Regex("(?i)\\.(mkv|mp4|webm|m4v|avi|ts|mov)$")
private val metadataLinePrefix = Regex("^[👤💾⚙️🇬🇧🇷🇺🇺🇦🇪🇸🇫🇷🇩🇪🇮🇹🇯🇵🇨🇳🇰🇷🇵🇹🇵🇱🇹🇷]")
private val extraFolderRegex = Regex("(?i)(?:^|[/\\\\])(?:featurettes?|extras?|bonus|specials?|deleted[ ._\\-]?scenes?|shorts?|samples?|trailers?)(?:[/\\\\]|$)")
private val sampleFileRegex = Regex("(?i)(?:^|[ ._\\-/\\\\])sample(?:[ ._\\-]|\\.(?:mkv|mp4|avi|webm)$)")

// Explicit multi-episode patterns on a single video filename:
// 1) S01E01-E02, S01E01 - E02, S01E01-02, S01E01-E03, S01E01+E02, S01E01 & E02
private val seasonEpRangeRegex = Regex(
    "(?i)(?:^|[^a-z0-9])s0*(\\d{1,3})[ ._\\-]*e0*(\\d{1,3})\\s*(?:[-–+&]|to)\\s*(?:e0*)?(\\d{1,3})(?!\\d)"
)

// 2) Chained S01E01E02 / S01E01E02E03
private val seasonEpChainedRegex = Regex(
    "(?i)(?:^|[^a-z0-9])s0*(\\d{1,3})((?:[ ._\\-]*e0*\\d{1,3}){2,4})(?!\\d)"
)
private val singleEpTokenRegex = Regex("(?i)e0*(\\d{1,3})")

// 3) 1x01-02, 1x01-1x02, 1x01x02
private val crossEpRangeRegex = Regex(
    "(?i)(?:^|[^a-z0-9])0*(\\d{1,3})x0*(\\d{1,3})\\s*(?:[-–+&]|x)\\s*(?:0*(\\d{1,3})x)?0*(\\d{1,3})(?!\\d)"
)

// 4) Segment letters: S01E01ab, S01E01abc
private val segmentLettersRegex = Regex(
    "(?i)(?:^|[^a-z0-9])s0*(\\d{1,3})[ ._\\-]*e0*(\\d{1,3})([a-d]{2,4})(?![a-z0-9])"
)

// Trailing release/quality metadata cutoffs when extracting a readable segment title from a filename
private val releaseMetadataCutoff = Regex(
    "(?i)(?:\\s*\\(\\s*(?:2160p|1080p|720p|480p|360p|4k|web|hdtv|bluray|bdrip|dvdrip|dsnp|amzn|nf|hulu|x264|x265|hevc|av1).*|\\s*\\[.*|\\b(?:2160p|1080p|720p|480p|360p|4k|web[- .]?dl|webrip|hdtv|bluray|bdrip|dvdrip|dsnp|amzn|x264|x265|h[ .]?264|h[ .]?265|hevc|aac\\s*2\\.?0|ddp\\s*5\\.?1|eac3|ac3|10bit|opus|rus|eng)\\b.*)"
)

private val segmentSplitRegex = Regex("\\s*(?:&|\\+|/|\\s-\\s|\\s–\\s)\\s*")

internal fun extractStreamVideoFilename(source: StremioStreamResult): String? {
    source.filename?.trim()?.takeIf(String::isNotBlank)?.let { raw ->
        return raw.substringAfterLast('/').substringAfterLast('\\').trim()
    }
    val lines = source.title.orEmpty()
        .lineSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .filterNot { metadataLinePrefix.containsMatchIn(it) }
        .toList()
    if (lines.isEmpty()) return null
    val videoLine = lines.firstOrNull { videoExtRegex.containsMatchIn(it) }
        ?: if (lines.size >= 2) lines[1] else lines[0]
    return videoLine.substringAfterLast('/').substringAfterLast('\\').trim().takeIf(String::isNotBlank)
}

internal fun extractStreamFullPath(source: StremioStreamResult): String {
    source.filename?.trim()?.takeIf(String::isNotBlank)?.let { return it }
    val lines = source.title.orEmpty()
        .lineSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .filterNot { metadataLinePrefix.containsMatchIn(it) }
        .toList()
    return lines.firstOrNull { videoExtRegex.containsMatchIn(it) }
        ?: lines.getOrNull(1)
        ?: lines.firstOrNull().orEmpty()
}

internal fun isBonusExtraStream(source: StremioStreamResult, requestedEpisode: MovieEpisode?): Boolean {
    if (requestedEpisode == null || requestedEpisode.season <= 0) return false
    val path = extractStreamFullPath(source)
    if (path.isBlank()) return false
    if (extraFolderRegex.containsMatchIn(path)) return true
    val fileName = path.substringAfterLast('/').substringAfterLast('\\')
    return sampleFileRegex.containsMatchIn(fileName)
}

internal fun streamDedupKey(source: StremioStreamResult): String? {
    val hash = source.infoHash?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 40 }
    if (hash != null) {
        return "bt:$hash:${source.fileIdx ?: -1}"
    }
    val url = source.httpUri()?.toString()?.trim()?.takeIf(String::isNotBlank)
    return url?.let { "url:$it" }
}

internal fun detectMultiEpisodeCoverage(
    source: StremioStreamResult?,
    requestedEpisode: MovieEpisode?,
    seasonEpisodes: List<MovieEpisode> = emptyList(),
): MultiEpisodeCoverage? {
    if (source == null || requestedEpisode == null || requestedEpisode.season <= 0) return null
    val fileName = extractStreamVideoFilename(source) ?: return null
    return detectMultiEpisodeFromFilename(fileName, requestedEpisode, seasonEpisodes)
}

internal fun detectMultiEpisodeFromFilename(
    fileName: String,
    requestedEpisode: MovieEpisode,
    seasonEpisodes: List<MovieEpisode> = emptyList(),
): MultiEpisodeCoverage? {
    val cleanFile = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
    if (cleanFile.isBlank()) return null
    val sameSeason = seasonEpisodes
        .filter { it.season == requestedEpisode.season }
        .sortedBy { it.episode }

    // 1. Explicit range: S01E01-E02, S01E01-02, S01E01-E03, S01E01+E02
    seasonEpRangeRegex.find(cleanFile)?.let { match ->
        val season = match.groupValues[1].toIntOrNull()
        val start = match.groupValues[2].toIntOrNull()
        val end = match.groupValues[3].toIntOrNull()
        if (season == requestedEpisode.season && start != null && end != null && end > start && end - start in 1..3 &&
            requestedEpisode.episode in start..end
        ) {
            val fileEps = (start..end).toList()
            val label = extractSegmentLabel(cleanFile, match.range.last + 1)
            val parts = buildPartsForExplicitRange(fileEps, label, sameSeason)
            return MultiEpisodeCoverage(season, fileEps, parts, label)
        }
    }

    // 2. Chained episodes: S01E01E02, S01E01E02E03
    seasonEpChainedRegex.find(cleanFile)?.let { match ->
        val season = match.groupValues[1].toIntOrNull()
        val nums = singleEpTokenRegex.findAll(match.groupValues[2])
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .distinct()
            .sorted()
            .toList()
        if (season == requestedEpisode.season && nums.size in 2..4 &&
            nums.last() - nums.first() in 1..3 &&
            requestedEpisode.episode in nums.first()..nums.last()
        ) {
            val fileEps = (nums.first()..nums.last()).toList()
            val label = extractSegmentLabel(cleanFile, match.range.last + 1)
            val parts = buildPartsForExplicitRange(fileEps, label, sameSeason)
            return MultiEpisodeCoverage(season, fileEps, parts, label)
        }
    }

    // 3. Cross format: 1x01-02, 1x01-1x02, 1x01x02
    crossEpRangeRegex.find(cleanFile)?.let { match ->
        val season = match.groupValues[1].toIntOrNull()
        val start = match.groupValues[2].toIntOrNull()
        val secondSeason = match.groupValues[3].toIntOrNull()
        val end = match.groupValues[4].toIntOrNull()
        if (season == requestedEpisode.season &&
            (secondSeason == null || secondSeason == season) &&
            start != null && end != null && end > start && end - start in 1..3 &&
            requestedEpisode.episode in start..end
        ) {
            val fileEps = (start..end).toList()
            val label = extractSegmentLabel(cleanFile, match.range.last + 1)
            val parts = buildPartsForExplicitRange(fileEps, label, sameSeason)
            return MultiEpisodeCoverage(season, fileEps, parts, label)
        }
    }

    // 4. Title-based multi-segment match inside the filename (catches "S01E01 Space Chicken - Steak Night.mkv",
    //    "S01E01 Anne or Beast - Best Fronds.mkv", "Phineas.and.Ferb.S01E01.Rollercoaster.-.Candace.Loses.Her.Head.mkv")
    if (sameSeason.size >= 2) {
        val normFile = normalizeEpisodeTitleKey(cleanFile.replace(videoExtRegex, ""))
        if (normFile.length >= 8) {
            val matchedWithIndex = sameSeason.mapNotNull { ep ->
                val normTitle = normalizeEpisodeTitleKey(ep.title)
                if (normTitle.length < 5 || normTitle.startsWith("episode ")) return@mapNotNull null
                val pos = normFile.indexOf(normTitle)
                if (pos >= 0) ep to pos else null
            }.sortedBy { it.second }
            // Drop any shorter title that is a substring inside a longer matched title at overlapping positions
            val filtered = matchedWithIndex.filter { (ep, pos) ->
                val key = normalizeEpisodeTitleKey(ep.title)
                matchedWithIndex.none { (other, otherPos) ->
                    other.episode != ep.episode &&
                        otherPos <= pos &&
                        otherPos + normalizeEpisodeTitleKey(other.title).length >= pos + key.length
                }
            }.map { it.first }

            if (filtered.size in 2..4 && filtered.any { it.episode == requestedEpisode.episode }) {
                val sortedNums = filtered.map { it.episode }.sorted()
                val fileEps = if (sortedNums.last() - sortedNums.first() in 1..3) {
                    (sortedNums.first()..sortedNums.last()).toList()
                } else {
                    (requestedEpisode.episode until requestedEpisode.episode + filtered.size).toList()
                }
                val parts = filtered.mapIndexed { idx, ep ->
                    MultiEpisodePart(partNumber = idx + 1, episodeNumber = ep.episode, title = ep.title)
                }
                val label = filtered.joinToString(" & ") { it.title }
                return MultiEpisodeCoverage(requestedEpisode.season, fileEps, parts, label)
            }
        }
    }

    // 5. Segment letter pack fallback when episode number aligns at start: S01E01ab -> [1, 2], S01E01abc -> [1, 2, 3]
    segmentLettersRegex.find(cleanFile)?.let { match ->
        val season = match.groupValues[1].toIntOrNull()
        val baseEp = match.groupValues[2].toIntOrNull()
        val letters = match.groupValues[3].lowercase(Locale.ROOT)
        val expected = "abcd".take(letters.length)
        if (season == requestedEpisode.season && baseEp == requestedEpisode.episode && letters == expected && baseEp == 1) {
            val fileEps = (baseEp until baseEp + letters.length).toList()
            val label = extractSegmentLabel(cleanFile, match.range.last + 1)
            val parts = buildPartsForExplicitRange(fileEps, label, sameSeason)
            return MultiEpisodeCoverage(season, fileEps, parts, label)
        }
    }

    return null
}

private fun buildPartsForExplicitRange(
    fileEps: List<Int>,
    segmentLabel: String?,
    sameSeason: List<MovieEpisode>,
): List<MultiEpisodePart> {
    val byNum = sameSeason.associateBy { it.episode }
    val pieces = segmentLabel
        ?.split(segmentSplitRegex)
        ?.map(String::trim)
        ?.filter(String::isNotBlank)
        .orEmpty()

    if (pieces.size == fileEps.size) {
        val usedEpisodeNums = mutableSetOf<Int>()
        return pieces.mapIndexed { idx, piece ->
            val matchedEp = matchSeasonEpisodeByTitle(piece, sameSeason, usedEpisodeNums)
            val epNum = matchedEp?.episode ?: fileEps[idx]
            usedEpisodeNums.add(epNum)
            MultiEpisodePart(
                partNumber = idx + 1,
                episodeNumber = epNum,
                title = matchedEp?.title ?: piece,
            )
        }
    }

    return fileEps.mapIndexed { idx, epNum ->
        val meta = byNum[epNum]
        MultiEpisodePart(
            partNumber = idx + 1,
            episodeNumber = epNum,
            title = meta?.title?.takeIf { it.isNotBlank() && !it.equals("Episode $epNum", true) },
        )
    }
}

private fun matchSeasonEpisodeByTitle(
    segmentText: String,
    sameSeason: List<MovieEpisode>,
    alreadyUsed: Set<Int>,
): MovieEpisode? {
    val normSeg = normalizeEpisodeTitleKey(segmentText)
    if (normSeg.length < 3) return null
    val candidates = sameSeason.filter { it.episode !in alreadyUsed }
    candidates.firstOrNull { normalizeEpisodeTitleKey(it.title) == normSeg }?.let { return it }
    if (normSeg.length >= 5) {
        candidates.firstOrNull { ep ->
            val normTitle = normalizeEpisodeTitleKey(ep.title)
            normTitle.length >= 5 && (normTitle.contains(normSeg) || normSeg.contains(normTitle))
        }?.let { return it }
    }
    return null
}

/**
 * Matches either an exact single-episode file (S01E02 / 1x02) or a multi-episode file covering
 * the requested episode (S01E01-E02, S01E01E02, S01E01-03, 1x01-02).
 */
internal fun matchesTorrentFileForEpisode(fileName: String, season: Int, episode: Int): Boolean {
    val cleanFile = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
    val exactPattern = Regex(
        "(?i)(?:^|[^a-z0-9])(?:s0*$season[ ._\\-]*e0*$episode|0*${season}x0*$episode)(?!\\d)"
    )
    if (exactPattern.containsMatchIn(cleanFile)) return true
    val probe = MovieEpisode(id = "probe:$season:$episode", title = "", season = season, episode = episode)
    val coverage = detectMultiEpisodeFromFilename(cleanFile, probe)
    return coverage != null && episode in coverage.fileEpisodes
}

internal fun resolveNextEpisodeSkippingCoverage(
    episodes: List<MovieEpisode>,
    currentEpisode: MovieEpisode?,
    coverage: MultiEpisodeCoverage?,
): MovieEpisode? {
    if (currentEpisode == null) return null
    val available = episodes.filter { it.available && (it.season > 0 || currentEpisode.season == 0) }
    val currentIdx = available.indexOfFirst { it.id == currentEpisode.id }
    if (currentIdx < 0) return null
    if (coverage == null || !coverage.isMultiEpisode || coverage.season != currentEpisode.season) {
        return available.getOrNull(currentIdx + 1)
    }
    val coveredFileSet = coverage.fileEpisodes.toSet()
    val lastCovered = coverage.lastEpisode
    return available.drop(currentIdx + 1).firstOrNull { candidate ->
        candidate.season != currentEpisode.season ||
            (candidate.episode > lastCovered && candidate.episode !in coveredFileSet)
    }
}

internal fun resolvePreviousEpisodeSkippingCoverage(
    episodes: List<MovieEpisode>,
    currentEpisode: MovieEpisode?,
    coverage: MultiEpisodeCoverage?,
): MovieEpisode? {
    if (currentEpisode == null) return null
    val available = episodes.filter { it.available && (it.season > 0 || currentEpisode.season == 0) }
    val currentIdx = available.indexOfFirst { it.id == currentEpisode.id }
    if (currentIdx <= 0) return null
    if (coverage == null || !coverage.isMultiEpisode || coverage.season != currentEpisode.season) {
        return available.getOrNull(currentIdx - 1)
    }
    val firstCovered = coverage.firstEpisode
    val coveredFileSet = coverage.fileEpisodes.toSet()
    return available.take(currentIdx).lastOrNull { candidate ->
        candidate.season != currentEpisode.season ||
            (candidate.episode < firstCovered && candidate.episode !in coveredFileSet)
    }
}

internal fun partStartPositionMs(durationMs: Long, partIndex: Int, totalParts: Int): Long {
    if (durationMs <= 0L || totalParts <= 1 || partIndex <= 0) return 0L
    val clamped = partIndex.coerceIn(0, totalParts - 1)
    return (durationMs * clamped) / totalParts
}

private fun extractSegmentLabel(fileName: String, afterIndex: Int): String? {
    if (afterIndex >= fileName.length) return null
    val tail = fileName.substring(afterIndex)
        .replace(videoExtRegex, "")
        .replace(releaseMetadataCutoff, "")
        .trim()
        .trimStart('-', '–', '_', '.', ' ')
        .trimEnd('-', '–', '_', '.', ' ')
    if (tail.isBlank()) return null
    val cleaned = if (!tail.contains(' ') && tail.contains('.')) {
        tail.replace('.', ' ')
    } else {
        tail
    }.replace(Regex("\\s{2,}"), " ").trim()
    return cleaned.takeIf { it.length >= 3 && it.any(Char::isLetter) }
}

private fun normalizeEpisodeTitleKey(text: String): String = text
    .lowercase(Locale.ROOT)
    .replace("'", "")
    .replace("’", "")
    .replace(Regex("[^a-z0-9]+"), " ")
    .trim()
