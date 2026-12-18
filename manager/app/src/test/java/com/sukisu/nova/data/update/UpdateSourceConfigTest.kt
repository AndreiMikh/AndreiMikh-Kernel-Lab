package com.sukisu.nova.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSourceConfigTest {

    @Test
    fun defaultSourceReadsTheCodebergReleaseFeed() {
        val source = UpdateSourceDefaults.DEFAULT

        assertEquals(UpdateSourcePlatform.GITEA_FORGEJO, source.platform)
        assertEquals(
            "https://codeberg.org/api/v1/repos/zako_nya/SukiSU/releases/latest",
            source.releasesApiUrl(UpdateSourceDefaults.STABLE_ENDPOINT),
        )
        assertEquals(
            "https://codeberg.org/api/v1/repos/zako_nya/SukiSU/releases/tags/manager-ci",
            source.releasesApiUrl("tags/${UpdateSourceDefaults.CI_TAG}"),
        )
        assertEquals(
            "https://codeberg.org/zako_nya/SukiSU/releases/download/",
            source.downloadUrlPrefix(),
        )
    }

    @Test
    fun devTagReadsItsOwnRelease() {
        assertEquals(
            "https://codeberg.org/api/v1/repos/zako_nya/SukiSU/releases/tags/manager-dev",
            UpdateSourceDefaults.DEFAULT.releasesApiUrl("tags/manager-dev"),
        )
    }

    @Test
    fun theBuiltInSourceIsTheDefault() {
        assertEquals(listOf(UpdateSourceDefaults.DEFAULT), UpdateSourceDefaults.BUILTIN_SOURCES)
        assertTrue(UpdateSourceDefaults.isBuiltinId(UpdateSourceDefaults.CODEBERG_ID))
    }
}
