package io.maru.manime

import io.maru.manime.extensions.CrunchyEpisodeMeta

data class ActiveAnimePlayback(
    val media: AnimeMedia,
    val episodeNum: Int,
    val episodeTitle: String,
    val initialAudioMode: String,
    val hasEnglishDub: Boolean = true,
    val episodes: List<CrunchyEpisodeMeta> = emptyList(),
    val isSingleStandalone: Boolean = false,
    val offlineOnly: Boolean = false,
    val lastPlayableEpisode: Int? = media.latestAiredEpisode
)
