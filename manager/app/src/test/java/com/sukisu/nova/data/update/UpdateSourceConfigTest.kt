package com.sukisu.nova.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSourceConfigTest {

    @Test
    fun defaultSourceReadsTheSukiSUReleaseFeed() {
        val source = UpdateSourceDefaults.DEFAULT

        assertEquals(UpdateSourcePlatform.GITEA_FORGEJO, source.platform)
        assertEquals(
            "https://git.nya.shirkneko.top:20003/api/v1/repos/shirkneko/SukiSU/releases/latest",
            source.releasesApiUrl(UpdateSourceDefaults.STABLE_ENDPOINT),
        )
        assertEquals(
            "https://git.nya.shirkneko.top:20003/api/v1/repos/shirkneko/SukiSU/releases/tags/manager-ci",
            source.releasesApiUrl("tags/${UpdateSourceDefaults.CI_TAG}"),
        )
        assertEquals(
            "https://git.nya.shirkneko.top:20003/shirkneko/SukiSU/releases/download/",
            source.downloadUrlPrefix(),
        )
    }

    @Test
    fun devTagReadsItsOwnRelease() {
        assertEquals(
            "https://git.nya.shirkneko.top:20003/api/v1/repos/shirkneko/SukiSU/releases/tags/manager-dev",
            UpdateSourceDefaults.DEFAULT.releasesApiUrl("tags/manager-dev"),
        )
    }

    @Test
    fun theBuiltInSourceIsTheDefault() {
        assertEquals(listOf(UpdateSourceDefaults.DEFAULT), UpdateSourceDefaults.BUILTIN_SOURCES)
        assertTrue(UpdateSourceDefaults.isBuiltinId(UpdateSourceDefaults.DEFAULT_ID))
    }
}
