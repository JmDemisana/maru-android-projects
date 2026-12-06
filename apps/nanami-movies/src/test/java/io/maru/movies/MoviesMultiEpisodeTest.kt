package io.maru.movies

import io.maru.manime.extensions.StremioStreamResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoviesMultiEpisodeTest {

    private fun ep(season: Int, episode: Int, title: String = "Episode $episode") = MovieEpisode(
        id = "tt0852863:$season:$episode",
        title = title,
        season = season,
        episode = episode,
    )

    private fun stream(title: String, filename: String? = null, hash: String? = null, fileIdx: Int? = null) =
        StremioStreamResult(
            name = "Torrentio\n1080p",
            title = title,
            url = null,
            infoHash = hash,
            fileIdx = fileIdx,
            filename = filename,
        )

    @Test
    fun detectsPhineasAndFerbDashRangeAndSegmentLabel() {
        val source = stream(
            title = "Phineas and Ferb (2007) Season 1-4 S01-S04 Extras (1080p WEB-DL\n" +
                "Season 1/Phineas and Ferb - S01E01-E02 - Rollercoaster & Candace Loses Her Head (1080p WEB-DL x265 HEVC 10bit AAC 2.0 RCVR) [UTR].mkv\n" +
                "👤 174 💾 199.07 MB ⚙️ ThePirateBay"
        )
        val coverage = detectMultiEpisodeCoverage(source, ep(1, 1, "Rollercoaster"))
        assertNotNull(coverage)
        assertEquals(listOf(1, 2), coverage!!.episodes)
        assertEquals("Rollercoaster & Candace Loses Her Head", coverage.segmentLabel)
        assertEquals("2-in-1 · S1:E1-E2", coverage.badgeLabel())
    }

    @Test
    fun detectsChainedS01E01E02FormatForBothEpisode1AndEpisode2() {
        val source = stream(
            title = "Phineas.And.Ferb.S01.1080p.DSNP.WEBRip.AAC2.0.x264-PHOENiX\n" +
                "Phineas.And.Ferb.S01E01E02.1080p.DSNP.WEB-DL.AAC2.0.H.264-PHOENiX.mkv\n" +
                "👤 45 💾 1.36 GB ⚙️ 1337x"
        )
        val cov1 = detectMultiEpisodeCoverage(source, ep(1, 1))
        val cov2 = detectMultiEpisodeCoverage(source, ep(1, 2))
        assertEquals(listOf(1, 2), cov1?.episodes)
        assertEquals(listOf(1, 2), cov2?.episodes)
        assertEquals(0, cov1?.partIndexOf(1))
        assertEquals(1, cov2?.partIndexOf(2))
    }

    @Test
    fun detectsThreeInOneSpongeBobFile() {
        val source = stream(
            title = "SpongeBob SquarePants (1999) Season 1 S01 (1080p AMZN WEB-DL x265 HEVC 10bit EAC3 2.0 RCVR) [QxR]\n" +
                "SpongeBob SquarePants (1999) - S01E01-E03 - Help Wanted & Reef Blower & Tea at the Treedome (1080p AMZN WEB-DL x265 RCVR).mkv\n" +
                "👤 195 💾 481.96 MB ⚙️ 1337x"
        )
        val coverage = detectMultiEpisodeCoverage(source, ep(1, 2, "Reef Blower"))
        assertNotNull(coverage)
        assertEquals(listOf(1, 2, 3), coverage!!.episodes)
        assertEquals(1, coverage.partIndexOf(2))
        assertEquals("3-in-1 · S1:E1-E3", coverage.badgeLabel())
    }

    @Test
    fun detectsTitleBasedCombinedEpisodesLikeAmphibiaAndBigCityGreens() {
        val amphibiaSeason = listOf(
            ep(1, 1, "Anne or Beast?"),
            ep(1, 2, "Best Fronds"),
            ep(1, 3, "Cane Crazy"),
        )
        val amphibiaSource = stream(
            title = "Amphibia (2019) S01 (1080p DSNP WEB-DL AV1)\nS01E01 Anne or Beast - Best Fronds.mkv\n👤 23 💾 260 MB"
        )
        val cov = detectMultiEpisodeCoverage(amphibiaSource, amphibiaSeason[0], amphibiaSeason)
        assertNotNull(cov)
        assertEquals(listOf(1, 2), cov!!.episodes)
        assertEquals("Anne or Beast? & Best Fronds", cov.segmentLabel)

        val bcgSeason = listOf(
            ep(1, 1, "Space Chicken"),
            ep(1, 2, "Steak Night"),
            ep(1, 3, "Cricket Versus"),
        )
        val bcgSource = stream(
            title = "Big City Greens / Season 1\nBig.City.Greens.S01E01.Space.Chicken.-.Steak.Night.1080p.WEBRip.Rus.Eng.mkv\n👤 14 💾 814 MB"
        )
        val bcgCov = detectMultiEpisodeCoverage(bcgSource, bcgSeason[0], bcgSeason)
        assertNotNull(bcgCov)
        assertEquals(listOf(1, 2), bcgCov!!.episodes)
    }

    @Test
    fun ignoresSeasonPackRangeInPackHeaderWhenEpisodeFileIsSingle() {
        val source = stream(
            title = "Phineas and Ferb S01E01-S04E48\n" +
                "Season 1/Amphibia.S01E01.Anne.or.Beast.1080p.AMZN.WEBRip.mkv\n" +
                "👤 49 💾 217 MB"
        )
        val cov = detectMultiEpisodeCoverage(source, ep(1, 1, "Anne or Beast?"))
        assertNull(cov)
    }

    @Test
    fun flagsBonusFeaturetteStreams() {
        val extra = stream(
            title = "Amphibia (2019) Season 1 S01 + Extras\n" +
                "Featurettes/Chibi Tiny Tales/Episode 2 - Quit Bugging Me.mkv\n" +
                "👤 22 💾 8.14 MB"
        )
        val normal = stream(
            title = "Amphibia.S01.1080p\n" +
                "Amphibia.S01E02.Best.Fronds.1080p.mkv\n" +
                "👤 49 💾 243 MB"
        )
        assertTrue(isBonusExtraStream(extra, ep(1, 2)))
        assertFalse(isBonusExtraStream(normal, ep(1, 2)))
    }

    @Test
    fun matchesTorrentFilenameForSecondHalfOfMultiEpisodeFile() {
        assertTrue(matchesTorrentFileForEpisode("Phineas and Ferb - S01E01-E02 - Rollercoaster.mkv", 1, 2))
        assertTrue(matchesTorrentFileForEpisode("Phineas.And.Ferb.S01E01E02.1080p.mkv", 1, 2))
        assertTrue(matchesTorrentFileForEpisode("SpongeBob - S01E01-E03.mkv", 1, 2))
        assertFalse(matchesTorrentFileForEpisode("Phineas and Ferb - S01E03-E04.mkv", 1, 2))
    }

    @Test
    fun skipsCoveredEpisodesForNextAndPreviousNavigation() {
        val season = (1..6).map { ep(1, it) }
        val cov12 = MultiEpisodeCoverage(1, listOf(1, 2))
        val cov34 = MultiEpisodeCoverage(1, listOf(3, 4))

        // Watching E1 inside E1-E2 -> Next jumps directly to E3 (skipping E2!)
        assertEquals(3, resolveNextEpisodeSkippingCoverage(season, season[0], cov12)?.episode)
        // Watching E2 inside E1-E2 -> Next jumps to E3, Prev does not replay E1 (none before E1)
        assertEquals(3, resolveNextEpisodeSkippingCoverage(season, season[1], cov12)?.episode)
        assertNull(resolvePreviousEpisodeSkippingCoverage(season, season[1], cov12))
        // Watching E4 inside E3-E4 -> Prev skips E3 and goes to E2
        assertEquals(2, resolvePreviousEpisodeSkippingCoverage(season, season[3], cov34)?.episode)
    }

    @Test
    fun computesMidpointPartStartPosition() {
        val dur = 22 * 60_000L
        assertEquals(0L, partStartPositionMs(dur, 0, 2))
        assertEquals(11 * 60_000L, partStartPositionMs(dur, 1, 2))
        assertEquals(14 * 60_000L, partStartPositionMs(21 * 60_000L, 2, 3))
    }
}
