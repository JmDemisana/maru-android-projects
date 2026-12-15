package io.maru.movies.desktop

import android.content.Context
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.movies.MovieEpisode
import io.maru.movies.MoviesPreferences
import io.maru.movies.MoviesRemoteNoticeManager
import io.maru.movies.desktop.engine.MoviesDesktopUpdater
import io.maru.movies.desktop.ui.formatMoviesClockSec
import io.maru.movies.downloadKey
import org.junit.Assert.*
import org.junit.Test

class MoviesDesktopCoreTest {

    @Test
    fun desktopSharedPreferencesPreservesTypedValues() {
        val ctx = Context()
        val prefs = ctx.getSharedPreferences("movies_desktop_unit_test", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("str_key", "NanamiMovies")
            .putBoolean("bool_key", true)
            .putInt("int_key", 42)
            .putLong("long_key", 9876543210L)
            .putFloat("float_key", 1.25f)
            .putStringSet("set_key", setOf("sub", "dub"))
            .commit()

        assertEquals("NanamiMovies", prefs.getString("str_key", null))
        assertTrue(prefs.getBoolean("bool_key", false))
        assertEquals(42, prefs.getInt("int_key", 0))
        assertEquals(9876543210L, prefs.getLong("long_key", 0L))
        assertEquals(1.25f, prefs.getFloat("float_key", 0f), 0.001f)
        assertEquals(setOf("sub", "dub"), prefs.getStringSet("set_key", emptySet()))

        MoviesPreferences.setPlaybackSpeed(ctx, 1.5f)
        assertEquals(1.5f, MoviesPreferences.playbackSpeed(ctx), 0.001f)
        MoviesPreferences.setSubtitleBlackFill(ctx, true)
        assertTrue(MoviesPreferences.subtitleBlackFill(ctx))
    }

    @Test
    fun semverAndRemoteNoticeMatchDesktopTarget() {
        assertTrue(MoviesDesktopUpdater.compareSemver("1.2.0", "1.1.0") > 0)
        assertTrue(MoviesDesktopUpdater.compareSemver("1.1.0", "1.1.0-rotator.4") > 0)
        assertTrue(MoviesDesktopUpdater.compareSemver("1.1.0-rotator.5", "1.1.0-rotator.4") > 0)

        val payload = """
            {
              "notices": [
                {
                  "id": "movies-desk-1",
                  "active": true,
                  "apps": ["movies-desktop"],
                  "channels": ["rotator"],
                  "mode": "announcement",
                  "title": "Desktop Parity",
                  "message": "Nanami Movies Desktop KMP is live!"
                }
              ]
            }
        """.trimIndent()
        val picked = MoviesRemoteNoticeManager.pickMatchingNotice(
            rawJson = payload,
            appId = "movies-desktop",
            channel = "rotator",
            versionName = "1.1.0-rotator.1",
            versionCode = 1101L,
            dismissedIds = emptySet()
        )
        assertNotNull(picked)
        assertEquals("movies-desk-1", picked!!.id)
    }

    @Test
    fun downloadKeysClockFormattingAndTrackParsingWork() {
        assertEquals("tt1234567", downloadKey("tt1234567", null))
        val ep = MovieEpisode(id = "tt1234567:2:5", title = "Ep 5", season = 2, episode = 5)
        assertEquals("tt1234567:s2:e5", downloadKey("tt1234567", ep))

        assertEquals("4:05", formatMoviesClockSec(245.0))
        assertEquals("1:02:03", formatMoviesClockSec(3723.0))

        val tracks = LibMpvPlayer.parseTrackList(
            """[{"id":1,"type":"audio","lang":"eng","title":"English","selected":true},{"id":1,"type":"sub","lang":"eng","title":"English SDH","selected":true}]"""
        )
        assertEquals(1, tracks.count { it.type == "audio" })
        assertEquals(1, tracks.count { it.type == "sub" })
    }
}
