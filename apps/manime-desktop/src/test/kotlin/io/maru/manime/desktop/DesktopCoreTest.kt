package io.maru.manime.desktop

import io.maru.manime.desktop.engine.DesktopPreferences
import io.maru.manime.desktop.engine.DesktopRemoteNoticeManager
import io.maru.manime.desktop.engine.DesktopStore
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.manime.desktop.engine.SavedAniListAccount
import io.maru.manime.desktop.ui.formatClockSec
import io.maru.manime.extensions.HentaiCityResolver
import io.maru.manime.extensions.HentaiGasmResolver
import io.maru.manime.torrent.torrentEpisodeNumber
import org.junit.Assert.*
import org.junit.Test

class DesktopCoreTest {

    @Test
    fun preferencesRoundTripPreservesAccountsAndSettings() {
        val original = DesktopPreferences(
            preferredAudio = "DUB",
            preferredQuality = "4K",
            autoSkipOp = true,
            autoSkipEd = true,
            autoNext = false,
            hideNsfw = false,
            subtitleScale = 1.35f,
            subtitleMarginY = 40,
            volume = 125,
            muted = true,
            activeAccountUserId = 42,
            accounts = listOf(
                SavedAniListAccount(42, "MaruSenpai", "https://example.com/a.png", "tok_123", "POINT_10_DECIMAL")
            ),
            resumePositionsMs = mapOf("101:3" to 420_000L)
        )
        val decoded = DesktopStore.decodePreferences(DesktopStore.encodePreferences(original))
        assertEquals("DUB", decoded.preferredAudio)
        assertEquals("4K", decoded.preferredQuality)
        assertTrue(decoded.autoSkipOp)
        assertFalse(decoded.hideNsfw)
        assertEquals(125, decoded.volume)
        assertTrue(decoded.muted)
        assertEquals(42, decoded.activeAccount?.userId)
        assertEquals("MaruSenpai", decoded.activeAccount?.username)
        assertEquals(420_000L, decoded.resumePositionsMs["101:3"])
    }

    @Test
    fun mpvTrackListParserExtractsAudioAndSubtitles() {
        val json = """
            [
              {"id":1,"type":"video","codec":"h264","selected":true},
              {"id":1,"type":"audio","lang":"jpn","title":"Japanese","selected":false},
              {"id":2,"type":"audio","lang":"eng","title":"English Dub","selected":true},
              {"id":1,"type":"sub","lang":"eng","title":"English [Signs & Songs]","external":false,"selected":true},
              {"id":2,"type":"sub","lang":"eng","title":"Hstream ASS","external":true,"external-filename":"https://example.com/e1.ass","selected":false}
            ]
        """.trimIndent()
        val tracks = LibMpvPlayer.parseTrackList(json)
        val audio = tracks.filter { it.type == "audio" }
        val subs = tracks.filter { it.type == "sub" }
        assertEquals(2, audio.size)
        assertEquals(2, subs.size)
        assertTrue(audio.first { it.id == 2 }.selected)
        assertTrue(subs.first { it.id == 2 }.external)
    }

    @Test
    fun remoteNoticeTargetsAnimeDesktopAndPrioritizesForceUpdate() {
        val payload = """
            {
              "notices": [
                {
                  "id": "ann-1",
                  "active": true,
                  "apps": ["anime-desktop"],
                  "channels": ["all"],
                  "mode": "announcement",
                  "title": "Hello",
                  "message": "Welcome to KMP"
                },
                {
                  "id": "force-1",
                  "active": true,
                  "apps": ["anime-desktop"],
                  "channels": ["rotator"],
                  "mode": "force_update",
                  "maxVersion": "2.3.0-rotator.999",
                  "title": "Critical Fix",
                  "message": "Please update"
                }
              ]
            }
        """.trimIndent()
        val picked = DesktopRemoteNoticeManager.pickMatchingNotice(
            rawJson = payload,
            appId = "anime-desktop",
            channel = "rotator",
            versionName = "2.3.0-rotator.1",
            dismissedIds = emptySet()
        )
        assertNotNull(picked)
        assertEquals("force-1", picked!!.id)
        assertTrue(picked.isForceUpdate)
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
}
