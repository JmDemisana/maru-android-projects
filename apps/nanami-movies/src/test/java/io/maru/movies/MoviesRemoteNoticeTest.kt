package io.maru.movies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoviesRemoteNoticeTest {

    @Test
    fun pickMatchingNoticeRespectsAppTargetingChannelVersionAndPriority() {
        val raw = """
            {
              "schemaVersion": 1,
              "notices": [
                {
                  "id": "anime-only",
                  "active": true,
                  "apps": ["anime-android"],
                  "mode": "announcement",
                  "title": "Anime Only",
                  "message": "Ignored by Movies"
                },
                {
                  "id": "movies-announce",
                  "active": true,
                  "apps": ["movies-android"],
                  "channels": ["rotator", "stable"],
                  "mode": "announcement",
                  "dismissible": true,
                  "showOnce": true,
                  "title": "Hello Movies",
                  "message": "General announcement",
                  "bullets": ["First bullet"]
                },
                {
                  "id": "movies-force",
                  "active": true,
                  "apps": ["movies-android"],
                  "channels": ["stable"],
                  "maxVersion": "1.0.2",
                  "mode": "force_update",
                  "dismissible": false,
                  "title": "Required Movies Update",
                  "message": "Please update immediately.",
                  "primaryAction": { "label": "Update Now", "type": "trigger_update" }
                }
              ]
            }
        """.trimIndent()

        // Stable 1.0.2 matches both announce and force_update -> force_update wins priority.
        val stableHit = MoviesRemoteNoticeManager.pickMatchingNotice(
            rawJson = raw,
            appId = "movies-android",
            channel = "stable",
            versionName = "1.0.2",
            versionCode = 1200L,
            dismissedIds = emptySet(),
            nowEpochSec = 1_700_000_000L,
        )
        assertNotNull(stableHit)
        assertEquals("movies-force", stableHit!!.id)
        assertTrue(stableHit.isForceUpdate)
        assertFalse(stableHit.dismissible)

        // Rotator channel skips stable-only force_update and returns the announcement.
        val rotatorHit = MoviesRemoteNoticeManager.pickMatchingNotice(
            rawJson = raw,
            appId = "movies-android",
            channel = "rotator",
            versionName = "1.0.2-rotator.1",
            versionCode = 1200L,
            dismissedIds = emptySet(),
            nowEpochSec = 1_700_000_000L,
        )
        assertNotNull(rotatorHit)
        assertEquals("movies-announce", rotatorHit!!.id)
        assertFalse(rotatorHit.isForceUpdate)

        // Dismissed showOnce announcement is suppressed.
        val dismissedHit = MoviesRemoteNoticeManager.pickMatchingNotice(
            rawJson = raw,
            appId = "movies-android",
            channel = "rotator",
            versionName = "1.0.2-rotator.1",
            versionCode = 1200L,
            dismissedIds = setOf("movies-announce"),
            nowEpochSec = 1_700_000_000L,
        )
        assertNull(dismissedHit)

        // Stable 1.0.3 exceeds maxVersion 1.0.2 -> skips force_update and gets announcement.
        val newerStable = MoviesRemoteNoticeManager.pickMatchingNotice(
            rawJson = raw,
            appId = "movies-android",
            channel = "stable",
            versionName = "1.0.3",
            versionCode = 1205L,
            dismissedIds = emptySet(),
            nowEpochSec = 1_700_000_000L,
        )
        assertNotNull(newerStable)
        assertEquals("movies-announce", newerStable!!.id)
    }

    @Test
    fun pickMatchingNoticeSkipsExpiredAndHandlesMalformedJsonGracefully() {
        val expired = """
            {
              "notices": [
                {
                  "id": "old-banner",
                  "active": true,
                  "apps": ["all"],
                  "mode": "announcement",
                  "title": "Expired",
                  "message": "Gone",
                  "expiresAt": "2020-01-01T00:00:00Z"
                }
              ]
            }
        """.trimIndent()
        assertNull(
            MoviesRemoteNoticeManager.pickMatchingNotice(
                rawJson = expired,
                appId = "movies-android",
                channel = "stable",
                versionName = "1.0.2",
                versionCode = 100L,
                dismissedIds = emptySet(),
                nowEpochSec = 1_700_000_000L,
            ),
        )
        assertNull(
            MoviesRemoteNoticeManager.pickMatchingNotice(
                rawJson = "not-json",
                appId = "movies-android",
                channel = "stable",
                versionName = "1.0.2",
                versionCode = 100L,
                dismissedIds = emptySet(),
            ),
        )
    }

    @Test
    fun movieSegmentAtAllowsCreditsExtendingPastDuration() {
        val credits = MovieSegment(
            type = MovieSegmentType.CREDITS,
            start = 1_320_000L,
            end = 1_450_000L,
        )
        val duration = 1_400_000L
        assertTrue(credits.at(position = 1_350_000L, duration = duration))
        assertFalse(credits.at(position = 1_319_000L, duration = duration))
        assertFalse(credits.at(position = 1_400_000L, duration = duration))

        val introBeyond = MovieSegment(
            type = MovieSegmentType.INTRO,
            start = 10_000L,
            end = 1_500_000L,
        )
        assertFalse(introBeyond.at(position = 20_000L, duration = duration))
    }

    @Test
    fun buildMovieClipDisplayNameFormatsMoviesSeriesAndSetsCleanly() {
        val movie = MovieTitle(kind = MovieKind.MOVIE, imdbId = "tt1375666", title = "Inception: Special!")
        assertEquals(
            "NanamiMovies_Inception_Special_01m05s-01m20s.mp4",
            buildMovieClipDisplayName(movie, episode = null, setNumber = null, startMs = 65_000L, endMs = 80_000L),
        )

        val show = MovieTitle(kind = MovieKind.SERIES, imdbId = "tt0852863", title = "Phineas & Ferb")
        val ep = MovieEpisode(id = "tt0852863:1:3", title = "Flop Starz", season = 1, episode = 3)
        assertEquals(
            "NanamiMovies_Phineas_Ferb_S01E03_00m10s-00m25s.mp4",
            buildMovieClipDisplayName(show, episode = ep, setNumber = null, startMs = 10_000L, endMs = 25_000L),
        )
        assertEquals(
            "NanamiMovies_Phineas_Ferb_S01_Set02_00m10s-00m25s.mp4",
            buildMovieClipDisplayName(show, episode = ep, setNumber = 2, startMs = 10_000L, endMs = 25_000L),
        )
    }
}
