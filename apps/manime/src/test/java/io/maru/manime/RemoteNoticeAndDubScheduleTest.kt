package io.maru.manime

import io.maru.manime.extensions.AniScheduleRepository
import io.maru.manime.extensions.formatReleaseCountdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteNoticeAndDubScheduleTest {

    @Test
    fun remoteNoticePrioritizesForceUpdateAndRespectsTargeting() {
        val raw = """
            {
              "schemaVersion": 1,
              "notices": [
                {
                  "id": "inactive-notice",
                  "active": false,
                  "apps": ["anime-android"],
                  "title": "Hidden",
                  "message": "Should not match"
                },
                {
                  "id": "movies-only",
                  "active": true,
                  "apps": ["movies-android"],
                  "title": "Movies Only",
                  "message": "Wrong app"
                },
                {
                  "id": "ann-1",
                  "active": true,
                  "apps": ["anime-android"],
                  "channels": ["stable", "rotator"],
                  "mode": "announcement",
                  "dismissible": true,
                  "showOnce": true,
                  "title": "New Feature",
                  "message": "Dual dub timers are live!"
                },
                {
                  "id": "force-old-builds",
                  "active": true,
                  "apps": ["anime-android"],
                  "channels": ["stable"],
                  "mode": "force_update",
                  "maxVersion": "2.1.5",
                  "title": "Update Required",
                  "message": "Please update to continue."
                }
              ]
            }
        """.trimIndent()

        // On stable 2.1.5 -> force_update wins over announcement
        val forced = RemoteNoticeManager.pickMatchingNotice(
            rawJson = raw,
            appId = "anime-android",
            channel = "stable",
            versionName = "2.1.5",
            versionCode = 215,
            dismissedIds = setOf("force-old-builds"), // force_update ignores dismissedIds!
            nowEpochSec = 1_800_000_000L
        )
        assertNotNull(forced)
        assertEquals("force-old-builds", forced?.id)
        assertTrue(forced?.isForceUpdate == true)
        assertFalse(forced?.dismissible == true)

        // On stable 2.2.0 -> force_update no longer matches, announcement shows
        val ann = RemoteNoticeManager.pickMatchingNotice(
            rawJson = raw,
            appId = "anime-android",
            channel = "stable",
            versionName = "2.2.0",
            versionCode = 220,
            dismissedIds = emptySet(),
            nowEpochSec = 1_800_000_000L
        )
        assertEquals("ann-1", ann?.id)
        assertTrue(ann?.dismissible == true)

        // Once dismissed, showOnce announcement hides cleanly
        val afterDismiss = RemoteNoticeManager.pickMatchingNotice(
            rawJson = raw,
            appId = "anime-android",
            channel = "stable",
            versionName = "2.2.0",
            versionCode = 220,
            dismissedIds = setOf("ann-1"),
            nowEpochSec = 1_800_000_000L
        )
        assertNull(afterDismiss)
    }

    @Test
    fun semverComparisonHandlesStableAndRotatorVersions() {
        assertTrue(RemoteNoticeManager.compareSemver("2.1.5", "2.1.6") < 0)
        assertTrue(RemoteNoticeManager.compareSemver("2.2.0", "2.1.9") > 0)
        assertEquals(0, RemoteNoticeManager.compareSemver("v2.1.5", "2.1.5"))
        assertTrue(RemoteNoticeManager.compareSemver("2.1.5-rotator.12", "2.1.5") < 0)
        assertTrue(RemoteNoticeManager.compareSemver("2.1.5-rotator.12", "2.1.5-rotator.13") < 0)
    }

    @Test
    fun aniScheduleParsesUpcomingDubAndUndubbedEpisodes() {
        val nowSec = 1_750_000_000L
        val twoDaysLaterIso = java.time.Instant.ofEpochSecond(nowSec + 2L * 86_400L + 3L * 3_600L).toString()
        val scheduleJson = """
            [
              {
                "episodeNumber": 9,
                "episodeDate": "$twoDaysLaterIso",
                "unaired": false,
                "episodes": 12,
                "media": {
                  "media": {
                    "id": 12345,
                    "idMal": 54321,
                    "episodes": 12
                  }
                }
              }
            ]
        """.trimIndent()

        val parsed = AniScheduleRepository.parseDubSchedules(scheduleJson, null, nowSec)
        assertEquals(1, parsed.size)
        val info = parsed.first()
        assertEquals(12345, info.anilistId)
        assertEquals(54321, info.malId)
        assertEquals(8, info.dubbedUpToEpisode)
        assertFalse(info.isEpisodeKnownUndubbed(8))
        assertTrue(info.isEpisodeKnownUndubbed(9))
        assertTrue(info.isEpisodeKnownUndubbed(10))
        assertEquals("Dub Ep 9 • in 2d 3h", info.upcomingDubCountdownLabel(nowSec))
    }

    @Test
    fun formatReleaseCountdownFormatsCleanly() {
        val now = 1_750_000_000L
        assertNull(formatReleaseCountdown(now - 10L, now))
        assertEquals("in 3d 5h", formatReleaseCountdown(now + 3L * 86_400L + 5L * 3_600L, now))
        assertEquals("in 4h 20m", formatReleaseCountdown(now + 4L * 3_600L + 20L * 60L, now))
        assertEquals("in 12m", formatReleaseCountdown(now + 12L * 60L, now))
    }
}
