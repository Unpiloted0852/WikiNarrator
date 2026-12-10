package org.wikipedia.update

import org.hamcrest.CoreMatchers.equalTo
import org.hamcrest.MatcherAssert.assertThat
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun newerVersionsAreRecognized() {
        assertThat(AppUpdater.isNewer("1.0.1", "1.0.0"), equalTo(true))
        assertThat(AppUpdater.isNewer("1.10.0", "1.9.3"), equalTo(true))
        assertThat(AppUpdater.isNewer("2.0", "1.9.9"), equalTo(true))
    }

    @Test
    fun sameOrOlderVersionsAreNotUpdates() {
        assertThat(AppUpdater.isNewer("1.0.0", "1.0.0"), equalTo(false))
        assertThat(AppUpdater.isNewer("1.0", "1.0.0"), equalTo(false))
        assertThat(AppUpdater.isNewer("1.9.3", "1.10.0"), equalTo(false))
    }
}
