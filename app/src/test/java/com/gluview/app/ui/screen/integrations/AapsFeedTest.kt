package com.gluview.app.ui.screen.integrations

import com.gluview.app.data.aaps.AapsLiveStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class AapsFeedTest {
    private val now = 1_800_000_000_000L
    private fun status(glucoseAt: Long?) = AapsLiveStatus.parse(
        buildMap { put("iob", 1.0); glucoseAt?.let { put("glucoseTimeStamp", it) } }, now)

    @Test fun ok_when_aaps_uses_the_last_reading_sent() {
        assertEquals(AapsFeed.OK, aapsFeed(status(now - 60_000L), now - 60_000L))
        assertEquals(AapsFeed.OK, aapsFeed(status(now - 90_000L), now - 60_000L)) // 1 min de folga
    }

    @Test fun behind_when_aaps_is_on_an_older_reading() {
        assertEquals(AapsFeed.BEHIND, aapsFeed(status(now - 15 * 60_000L), now - 60_000L))
    }

    @Test fun unknown_without_data_to_compare() {
        assertEquals(AapsFeed.UNKNOWN, aapsFeed(null, now))
        assertEquals(AapsFeed.UNKNOWN, aapsFeed(status(null), now))
        assertEquals(AapsFeed.UNKNOWN, aapsFeed(status(now), 0L))
    }
}
