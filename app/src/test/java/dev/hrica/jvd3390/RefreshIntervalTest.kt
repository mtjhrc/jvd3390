package dev.hrica.jvd3390

import org.junit.Assert.assertEquals
import org.junit.Test

class RefreshIntervalTest {
    @Test
    fun belowMinimumUsesTheScheduledInterval() {
        assertEquals(MIN_REFRESH_MINUTES, normalizeRefreshMinutes(5))
        assertEquals("15 min", formatRefreshInterval(5))
    }

    @Test
    fun partialHoursAreNotTruncated() {
        assertEquals("1 h 30 min", formatRefreshInterval(90))
        assertEquals("2 h", formatRefreshInterval(120))
    }

    @Test
    fun persistenceRangeCannotWrap() {
        assertEquals(MAX_REFRESH_MINUTES, normalizeRefreshMinutes(Long.MAX_VALUE))
        assertEquals(MIN_REFRESH_MINUTES, normalizeRefreshMinutes(Long.MIN_VALUE))
    }
}
