package io.maru.manime.desktop

import android.content.Context
import io.maru.manime.ANILIST_RATE_LIMIT_MESSAGE
import io.maru.manime.AniListRequestException
import io.maru.manime.AniListUser
import io.maru.manime.MAnimePrefs
import io.maru.manime.RemoteNoticeManager
import io.maru.manime.describeAniListFailure
import io.maru.manime.describeAniListSearchFailure
import io.maru.manime.formatNanamiVersionLabel
import io.maru.manime.desktop.engine.DesktopUpdater
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.manime.desktop.ui.formatClockSec
import io.maru.manime.extensions.HentaiCityResolver
import io.maru.manime.extensions.HentaiGasmResolver
import io.maru.manime.torrent.torrentEpisodeNumber
import io.maru.manime.tv.NanamiTheaterModeState
import io.maru.manime.tv.TheaterNavAction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DesktopCoreTest {

    @Test
    fun desktopMAnimePrefsMatchesAndroidApi() = runBlocking {
        val prefs = MAnimePrefs(Context())
        prefs.setPreferredAudio("DUB")
        prefs.setPreferredQuality("4K")
        prefs.setAutoSkipIntro(true)
        assertEquals("DUB", prefs.preferredAudio.first())
        assertEquals("4K", prefs.preferredQuality.first())
        assertTrue(prefs.autoSkipIntro.first())
        val viewer = AniListUser(id = 42, name = "MaruSenpai", avatarUrl = null, scoreFormat = "POINT_10_DECIMAL")
        prefs.setAnilistSession("tok_abc", viewer)
        assertEquals("MaruSenpai", prefs.anilistSession.first().username)
        prefs.useGuestMode()
        assertEquals("", prefs.anilistToken.first())
    }

    @Test
    fun mpvTrackListParserExtractsAudioAndSubtitles() {
        val json = """
            [
              {"id":1,"type":"video","codec":"h264","selected":true},
              {"id":1,"type":"audio","lang":"jpn","title":"Japanese","selected":false},
              {"id":2,"type":"audio","lang":"eng","title":"English Dub","selected":true},
              {"id":1,"type":"sub","lang":"eng","title":"English","external":false,"selected":true},
              {"id":2,"type":"sub","lang":"eng","title":"Hstream ASS","external":true,"selected":false}
            ]
        """.trimIndent()
        val tracks = LibMpvPlayer.parseTrackList(json)
        assertEquals(2, tracks.count { it.type == "audio" })
        assertEquals(2, tracks.count { it.type == "sub" })
        assertTrue(tracks.first { it.type == "audio" && it.id == 2 }.selected)
    }

    @Test
    fun remoteNoticeAndSemverWorkIdenticallyToAndroid() {
        assertTrue(DesktopUpdater.compareSemver("2.3.1", "2.3.0") > 0)
        assertTrue(DesktopUpdater.compareSemver("2.3.0", "2.3.0-rotator.9") > 0)
        assertTrue(DesktopUpdater.compareSemver("20", "2.2.3") > 0)
        assertTrue(DesktopUpdater.compareSemver("21-rotator.01", "20") > 0)
        assertTrue(DesktopUpdater.compareSemver("21-rotator.02", "21-rotator.01") > 0)
        assertTrue(DesktopUpdater.compareSemver("21", "21-rotator.02") > 0)
        assertTrue(DesktopUpdater.compareSemver("22", "20") > 0)
        assertEquals("Release 20", formatNanamiVersionLabel("20"))
        assertEquals("Rotator 21-01", formatNanamiVersionLabel("21-rotator.01"))
        assertEquals("Rotator 21-12", formatNanamiVersionLabel("21-rotator.12"))
        val payload = """
            {
              "notices": [
                {
                  "id": "ann-1",
                  "active": true,
                  "apps": ["all"],
                  "channels": ["all"],
                  "mode": "announcement",
                  "title": "Hello",
                  "message": "1:1 KMP Parity"
                }
              ]
            }
        """.trimIndent()
        val picked = RemoteNoticeManager.pickMatchingNotice(
            rawJson = payload,
            appId = "anime-android",
            channel = "rotator",
            versionName = "2.3.0-rotator.3",
            versionCode = 2303L,
            dismissedIds = emptySet()
        )
        assertNotNull(picked)
        assertEquals("ann-1", picked!!.id)
    }

    @Test
    fun sharedAndroidResolversAndTorrentHelpersCompileInDesktop() {
        assertEquals(17, torrentEpisodeNumber("[SubsPlease] Sailor Moon - 17 (1080p).mkv"))
        assertEquals("4:05", formatClockSec(245.0))
        assertEquals("1:02:03", formatClockSec(3723.0))
        val parsedGasm = HentaiGasmResolver.parseTitleAndEpisode("Overflow Episode 2 Subbed")
        assertEquals(2, parsedGasm.episode)
        assertFalse(parsedGasm.isRaw)
        val (_, cityEp) = HentaiCityResolver.parseTitleAndEpisode("Overflow Episode 2")
        assertEquals(2, cityEp)
    }

    @Test
    fun aniListRateLimitMessagesAreFriendlyAndConsistent() {
        val rateLimitErr = AniListRequestException(429, "Too Many Requests", retryAfterSeconds = 45)
        assertEquals(
            ANILIST_RATE_LIMIT_MESSAGE,
            describeAniListFailure(rateLimitErr, "Fallback")
        )
        assertEquals(
            ANILIST_RATE_LIMIT_MESSAGE,
            describeAniListSearchFailure(rateLimitErr)
        )
        assertEquals(
            "$ANILIST_RATE_LIMIT_MESSAGE\nTrying again in 30s…",
            describeAniListSearchFailure(rateLimitErr, countdownSeconds = 30)
        )
    }

    @Test
    fun theaterModeRequiresSameKeyConfirmationAndExitsOnClick() {
        NanamiTheaterModeState.resetForTests()
        assertFalse(NanamiTheaterModeState.isTheaterMode.value)
        assertEquals(
            TheaterNavAction.ARMED_PROMPT,
            NanamiTheaterModeState.onNavigationKeyPressed("KEY_DOWN", "↓", nowMs = 1_000L)
        )
        assertFalse(NanamiTheaterModeState.isTheaterMode.value)
        // Different key re-arms without entering yet
        assertEquals(
            TheaterNavAction.ARMED_PROMPT,
            NanamiTheaterModeState.onNavigationKeyPressed("KEY_RIGHT", "→", nowMs = 1_500L)
        )
        assertFalse(NanamiTheaterModeState.isTheaterMode.value)
        // Same key within 4s confirms Theater Mode
        assertEquals(
            TheaterNavAction.ENTERED_THEATER,
            NanamiTheaterModeState.onNavigationKeyPressed("KEY_RIGHT", "→", nowMs = 2_000L)
        )
        assertTrue(NanamiTheaterModeState.isTheaterMode.value)
        assertEquals(
            TheaterNavAction.ALREADY_IN_THEATER,
            NanamiTheaterModeState.onNavigationKeyPressed("KEY_DOWN", "↓", nowMs = 2_500L)
        )
        // Mouse click cleanly exits Theater Mode
        NanamiTheaterModeState.exitTheaterMode()
        assertFalse(NanamiTheaterModeState.isTheaterMode.value)
    }
}
