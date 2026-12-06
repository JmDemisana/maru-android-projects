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
    fun detectsPhineasAndFerbRealSegmentEpisodesAndBuildsCombinedCardGroups() {
        val season = listOf(
            ep(1, 1, "Rollercoaster"),
            ep(1, 2, "Lawn Gnome Beach Party of Terror!"),
            ep(1, 3, "Flop Starz"),
            ep(1, 4, "The Fast and The Phineas"),
            ep(1, 5, "Lights, Candace, Action!"),
            ep(1, 6, "Raging Bully"),
            ep(1, 7, "Candace Loses Her Head"),
        )
        val source1 = stream(
            title = "Phineas and Ferb (2007) Season 1-4 S01-S04 Extras (1080p WEB-DL\n" +
                "Season 1/Phineas and Ferb - S01E01-E02 - Rollercoaster & Candace Loses Her Head (1080p WEB-DL x265 HEVC 10bit AAC 2.0 RCVR) [UTR].mkv\n" +
                "👤 174 💾 199.07 MB ⚙️ ThePirateBay"
        )
        val source2 = stream(
            title = "Phineas and Ferb (2007) Season 1-4 S01-S04 Extras (1080p WEB-DL\n" +
                "Season 1/Phineas and Ferb - S01E03-E04 - The Fast and the Phineas & Lawn Gnome Beach Party of Terror (1080p WEB-DL x265 HEVC 10bit AAC 2.0 RCVR) [UTR].mkv\n" +
                "👤 174 💾 199.07 MB ⚙️ ThePirateBay"
        )
        val cov1 = detectMultiEpisodeCoverage(source1, season[0], season)
        val cov2 = detectMultiEpisodeCoverage(source2, season[2], season)
        assertNotNull(cov1)
        assertNotNull(cov2)
        assertEquals(listOf(1, 2), cov1!!.fileEpisodes)
        assertEquals(listOf(1, 7), cov1.episodes)
        assertEquals("2-in-1 · E1 + E7", cov1.cardEpisodesBadge())
        assertEquals("2-in-1 · Rollercoaster & Candace Loses Her Head", cov1.combinedTitleLabel())

        assertEquals(listOf(3, 4), cov2!!.fileEpisodes)
        assertEquals(listOf(4, 2), cov2.episodes)
        assertEquals("2-in-1 · The Fast and The Phineas & Lawn Gnome Beach Party of Terror!", cov2.combinedTitleLabel())

        // Combined Episode Card Groups: Card 1 = [E1, E7] (plays E1), Card 2 = [E4, E2] (plays E3), rest single
        val groups = buildEpisodeCardGroups(season, mapOf(1 to cov1, 3 to cov2))
        assertEquals(5, groups.size)
        assertEquals(1, groups[0].playEpisode.episode)
        assertEquals(listOf(1, 7), groups[0].episodes.map { it.episode })
        assertEquals(3, groups[1].playEpisode.episode)
        assertEquals(listOf(4, 2), groups[1].episodes.map { it.episode })
        // Remaining episodes E3, E5, E6 appear once each with zero duplicates!
        val allEpNums = groups.flatMap { it.episodes }.map { it.episode }
        assertEquals(7, allEpNums.size)
        assertEquals(7, allEpNums.toSet().size)

        // Next episode skips fileEpisodes [1, 2] -> jumps to E3!
        assertEquals(3, resolveNextEpisodeSkippingCoverage(season, season[0], cov1)?.episode)
    }

    @Test
    fun detectsNonAdjacentTitleOnlyPhineasAndFerbFile() {
        val season = listOf(
            ep(1, 1, "Rollercoaster"),
            ep(1, 2, "Lawn Gnome Beach Party of Terror!"),
            ep(1, 7, "Candace Loses Her Head"),
        )
        val source = stream(
            title = "Phineas.and.Ferb.S01.1080p.WEB-DL\n" +
                "Phineas.and.Ferb.S01E01.Rollercoaster.-.Candace.Loses.Her.Head.WEB-DL.h264.1080p.AAC.2.0-Pikanet128.mkv\n" +
                "👤 12 💾 668 MB"
        )
        val coverage = detectMultiEpisodeCoverage(source, season[0], season)
        assertNotNull(coverage)
        assertEquals(listOf(1, 7), coverage!!.episodes)
        assertEquals(listOf(1, 2), coverage.fileEpisodes)
        assertEquals("Rollercoaster", coverage.parts[0].title)
        assertEquals("Candace Loses Her Head", coverage.parts[1].title)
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
        assertEquals("2-in-1 · S1:E1-E2", cov1?.combinedTitleLabel())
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
        assertEquals("3-in-1 · S1:E1-E3", coverage.badgeLabel())
        assertEquals("3-in-1 · E1 + E2 + E3", coverage.cardEpisodesBadge())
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
        val cov12 = MultiEpisodeCoverage(
            season = 1,
            fileEpisodes = listOf(1, 2),
            parts = listOf(MultiEpisodePart(1, 1), MultiEpisodePart(2, 2)),
        )
        val cov34 = MultiEpisodeCoverage(
            season = 1,
            fileEpisodes = listOf(3, 4),
            parts = listOf(MultiEpisodePart(1, 3), MultiEpisodePart(2, 4)),
        )

        assertEquals(3, resolveNextEpisodeSkippingCoverage(season, season[0], cov12)?.episode)
        assertEquals(3, resolveNextEpisodeSkippingCoverage(season, season[1], cov12)?.episode)
        assertNull(resolvePreviousEpisodeSkippingCoverage(season, season[1], cov12))
        assertEquals(2, resolvePreviousEpisodeSkippingCoverage(season, season[3], cov34)?.episode)
    }

    @Test
    fun enrichesUntitledTopMultiEpisodeStreamFromNamedSibling() {
        val season = listOf(
            ep(1, 1, "Rollercoaster"),
            ep(1, 2, "Lawn Gnome Beach Party of Terror!"),
            ep(1, 7, "Candace Loses Her Head"),
        )
        val untitled = stream(
            title = "Phineas.And.Ferb.S01\nPhineas.And.Ferb.S01E01E02.1080p.DSNP.WEB-DL.mkv\n👤 90 💾 1.3 GB"
        )
        val named = stream(
            title = "Phineas and Ferb S01\nPhineas and Ferb - S01E01-E02 - Rollercoaster & Candace Loses Her Head (1080p).mkv\n👤 60 💾 200 MB"
        )
        val best = detectBestMultiEpisodeCoverage(listOf(untitled, named), season[0], season)
        assertNotNull(best)
        assertEquals(listOf(1, 7), best!!.episodes)
        assertEquals("2-in-1 · Rollercoaster & Candace Loses Her Head", best.combinedTitleLabel())
    }

    @Test
    fun matchesBoyfriendFrom27000BcAndStandaloneRemappedSpecials() {
        val season = listOf(
            ep(1, 13, "Are You My Mummy?"),
            ep(1, 21, "It's About Time!"),
            ep(1, 29, "Boyfriend from 27,000 B.C"),
            ep(1, 30, "Voyage to the Bottom of Buford"),
            ep(1, 33, "Traffic Cam Caper"),
            ep(1, 34, "Got Game?"),
        )
        val bfSource = stream(
            title = "Phineas and Ferb S01\nPhineas and Ferb - S01E33-E34 - Boyfriend From 27000 BC & Voyage to the Bottom of Buford (1080p).mkv\n👤 12"
        )
        val bfCov = detectMultiEpisodeCoverage(bfSource, season[4], season)
        assertNotNull(bfCov)
        assertEquals(listOf(29, 30), bfCov!!.episodes)

        val specialSource = stream(
            title = "Phineas and Ferb S01\nPhineas and Ferb - S01E13 - Its About Time (1080p).mkv\n👤 34"
        )
        val specialCov = detectSingleSlotRemap(listOf(specialSource), season[0], season)
        assertNotNull(specialCov)
        assertTrue(specialCov!!.isRemapped)
        assertFalse(specialCov.isMultiEpisode)
        assertEquals(listOf(13), specialCov.fileEpisodes)
        assertEquals(listOf(21), specialCov.episodes)
        assertEquals("S1:E21 · It's About Time!", specialCov.combinedTitleLabel())

        val groups = buildEpisodeCardGroups(season, mapOf(13 to specialCov, 33 to bfCov))
        val setFor13 = groups.first { it.playEpisode.episode == 13 }
        assertEquals(listOf(21), setFor13.episodes.map { it.episode })
        val setFor33 = groups.first { it.playEpisode.episode == 33 }
        assertEquals(listOf(29, 30), setFor33.episodes.map { it.episode })
        assertEquals("Set 7 · It's About Time!", specialCov.combinedTitleLabel(7))
        assertEquals("Set 19 · Boyfriend from 27,000 B.C & Voyage to the Bottom of Buford", bfCov.combinedTitleLabel(19))
    }

    @Test
    fun navigatesSetToSetUsingCachedGroupsAcrossStandaloneSpecials() {
        val season = listOf(
            ep(1, 11, "Tree to Get Ready"),
            ep(1, 12, "It's About Time!"),
            ep(1, 13, "Jerk De Soleil"),
            ep(1, 14, "Toy to the World"),
            ep(1, 15, "Get That Bigfoot Outta My Face!"),
        )
        val cov6 = MultiEpisodeCoverage(
            season = 1,
            fileEpisodes = listOf(11, 12),
            parts = listOf(
                MultiEpisodePart(1, 11, "Tree to Get Ready"),
                MultiEpisodePart(2, 15, "Get That Bigfoot Outta My Face!"),
            ),
        )
        val cov7 = MultiEpisodeCoverage(
            season = 1,
            fileEpisodes = listOf(13),
            parts = listOf(MultiEpisodePart(1, 12, "It's About Time!")),
            segmentLabel = "It's About Time!",
        )
        val cov8 = MultiEpisodeCoverage(
            season = 1,
            fileEpisodes = listOf(14, 15),
            parts = listOf(
                MultiEpisodePart(1, 13, "Jerk De Soleil"),
                MultiEpisodePart(2, 14, "Toy to the World"),
            ),
        )
        val groups = buildEpisodeCardGroups(season, mapOf(11 to cov6, 13 to cov7, 14 to cov8))
        val ep11 = season.first { it.episode == 11 }
        val ep13 = season.first { it.episode == 13 }
        val ep14 = season.first { it.episode == 14 }

        assertEquals(3, groups.size)
        assertEquals(13, resolveNextEpisodeSkippingCoverage(season, ep11, cov6, groups)?.episode)
        assertEquals(14, resolveNextEpisodeSkippingCoverage(season, ep13, cov7, groups)?.episode)
        assertEquals(13, resolvePreviousEpisodeSkippingCoverage(season, ep14, cov8, groups)?.episode)
        assertEquals(11, resolvePreviousEpisodeSkippingCoverage(season, ep13, cov7, groups)?.episode)
    }
}
