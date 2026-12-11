package com.dreamfly.hookit.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicCoinDestinationTest {
    private val openUrl = "qqmusic://qq.com/ui/openUrl?p=%7B%7D"

    @Test fun acceptsVerifiedQqMusicCoinPagesInsideTheWebLaunchRoute() {
        assertTrue(MusicCoinDestination.matches(openUrl) { "https://i2.y.qq.com/n3/coin_center/pages/client_v1/index.html?ADTAG=SYT" })
        assertTrue(MusicCoinDestination.matches(openUrl) { "https://i2.y.qq.com/n3/client/pages/points_center/index_v2.html?ADTAG=vipshanp" })
    }

    @Test fun directHttpsAndOtherRoutesPreserveTheHostsOwnHandling() {
        for (link in listOf(null, "", "qqmusic://qq.com/musicworld/openGame?p=%7B%7D",
            "https://i2.y.qq.com/n3/coin_center/", "qqmusic://qq.com/ui%2fopenUrl?p=%7B%7D",
            "qqmusic://qq.com.example/ui/openUrl?p=%7B%7D", "qqmusic://qq.com@evil.example/ui/openUrl?p=%7B%7D")) {
            assertFalse(link, MusicCoinDestination.matches(link) { error("Unexpected web route") })
        }
    }

    @Test fun rejectsUnrelatedOrNonCanonicalWebDestinations() {
        for (url in listOf(null, "https://y.qq.com/m/client/cd_shelf/index.html",
            "https://i2.y.qq.com.example/n3/coin_center/", "https://i2.y.qq.com/n3/coin_center/../../other/",
            "https://i2.y.qq.com/n3/coin_center/%2e%2e/other/", "http://i2.y.qq.com/n3/coin_center/")) {
            assertFalse(url, MusicCoinDestination.matches(openUrl) { url })
        }
    }
}
