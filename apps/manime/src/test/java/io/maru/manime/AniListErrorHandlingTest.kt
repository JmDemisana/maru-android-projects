package io.maru.manime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class AniListErrorHandlingTest {

    @Test
    fun parseAniListRetryAfterRespectsHeaderResetAndDefault() {
        assertEquals(60, parseAniListRetryAfterSeconds("60", null, nowSec = 1_000L))
        assertEquals(45, parseAniListRetryAfterSeconds(null, "1045", nowSec = 1_000L))
        assertEquals(90, parseAniListRetryAfterSeconds(null, null, nowSec = 1_000L))
        assertEquals(180, parseAniListRetryAfterSeconds("999", null, nowSec = 1_000L))
    }

    @Test
    fun describeAniListSearchFailureReportsExactCauses() {
        val rateLimited = AniListRequestException(429, "Too Many Requests", retryAfterSeconds = 90)
        assertEquals(
            ANILIST_RATE_LIMIT_MESSAGE,
            describeAniListSearchFailure(rateLimited)
        )
        assertEquals(
            "$ANILIST_RATE_LIMIT_MESSAGE\nTrying again in 42s…",
            describeAniListSearchFailure(rateLimited, countdownSeconds = 42)
        )
        assertEquals(
            ANILIST_RATE_LIMIT_MESSAGE,
            describeAniListFailure(rateLimited, "Couldn't load Home right now.")
        )

        val slowNet = describeAniListSearchFailure(SocketTimeoutException("timeout"))
        assertTrue(slowNet.contains("network might be too slow", ignoreCase = true))

        val offline = describeAniListSearchFailure(UnknownHostException("graphql.anilist.co"))
        assertTrue(offline.contains("internet connection", ignoreCase = true))

        val outage = describeAniListSearchFailure(AniListRequestException(503, "Service Unavailable"))
        assertTrue(outage.contains("HTTP 503"))
    }
}
