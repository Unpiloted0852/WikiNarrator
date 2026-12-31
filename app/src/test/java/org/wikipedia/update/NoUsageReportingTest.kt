package org.wikipedia.update

import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.wikipedia.BuildConfig

class NoUsageReportingTest {
    @Test
    fun narratorNeverReportsUsage() {
        assumeTrue(BuildConfig.FLAVOR == "narrator")
        assertFalse(BuildConfig.USAGE_REPORTING)
    }
}
