// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GitHubReleaseSourceTest {
    private val api = "https://api.github.com/repos/${GitHubReleaseSource.REPOSITORY}"
    private val http = FakeUpdateHttp()
    private val source = GitHubReleaseSource(http)

    private fun releaseJson(
        tag: String,
        prerelease: Boolean,
        publishedAt: String,
        withMeta: Boolean = true,
        body: String = "## What's changed\\n\\n- fix\\n\\n## Checksum\\n\\nabc",
    ): String {
        val apk = "pass-android-$tag.apk"
        val base = "https://github.com/download/$tag"
        val meta = if (withMeta) """,{"name":"release-meta.json","size":80,"browser_download_url":"$base/release-meta.json"}""" else ""
        return """
            {"tag_name":"$tag","body":"$body","draft":false,"prerelease":$prerelease,"published_at":"$publishedAt",
             "assets":[{"name":"$apk","size":6400000,"browser_download_url":"$base/$apk"},
                       {"name":"$apk.sha256","size":90,"browser_download_url":"$base/$apk.sha256"}$meta]}
            """.trimIndent()
    }

    private fun serveMeta(
        tag: String,
        versionCode: Long,
        versionName: String,
    ) {
        http.texts["https://github.com/download/$tag/release-meta.json"] =
            """{"versionCode":$versionCode,"versionName":"$versionName","apk":"pass-android-$tag.apk"}"""
    }

    @Test
    fun `stable reads the latest release and its metadata`() =
        runTest {
            http.texts["$api/releases/latest"] = releaseJson("v0.4.0", prerelease = false, publishedAt = "2026-11-28T00:00:00Z")
            serveMeta("v0.4.0", 26112800, "0.4.0")

            val releases = source.releases(UpdateChannel.STABLE)

            val only = releases.single()
            assertEquals(26112800, only.versionCode)
            assertEquals("0.4.0", only.versionName)
            assertEquals("https://github.com/download/v0.4.0/pass-android-v0.4.0.apk", only.apkUrl)
            assertEquals("https://github.com/download/v0.4.0/pass-android-v0.4.0.apk.sha256", only.sha256Url)
            assertEquals(6400000, only.apkSizeBytes)
            assertEquals("## What's changed\n\n- fix", only.notes)
        }

    @Test
    fun `a release without metadata, such as v0_3_0, is skipped`() =
        runTest {
            http.texts["$api/releases/latest"] =
                releaseJson("v0.3.0", prerelease = false, publishedAt = "2026-11-01T00:00:00Z", withMeta = false)

            assertTrue(source.releases(UpdateChannel.STABLE).isEmpty())
        }

    @Test
    fun `stable has no releases when GitHub has no latest release`() =
        runTest {
            http.texts.clear()
            val notFound =
                object : UpdateHttp by http {
                    override suspend fun getText(
                        url: String,
                        accept: String?,
                    ): String = throw HttpStatusException(404, url)
                }

            assertTrue(GitHubReleaseSource(notFound).releases(UpdateChannel.STABLE).isEmpty())
        }

    @Test
    fun `nightly reads prereleases and the newest stable release`() =
        runTest {
            http.texts["$api/releases?per_page=30"] =
                "[" +
                listOf(
                    releaseJson("nightly-26112814", prerelease = true, publishedAt = "2026-11-28T14:00:00Z"),
                    releaseJson("v0.4.0", prerelease = false, publishedAt = "2026-11-28T00:00:00Z"),
                    releaseJson("v0.3.0", prerelease = false, publishedAt = "2026-11-01T00:00:00Z", withMeta = false),
                ).joinToString(",") +
                "]"
            serveMeta("nightly-26112814", 26112814, "0.4.0-nightly.26112814")
            serveMeta("v0.4.0", 26112800, "0.4.0")

            val releases = source.releases(UpdateChannel.NIGHTLY)

            assertEquals(listOf(26112814L, 26112800L), releases.map { it.versionCode })
            assertEquals(listOf(true, false), releases.map { it.prerelease })
        }

    @Test
    fun `releaseNotes drops the install and checksum sections`() {
        val body = "## What's changed\r\n\r\n- a\r\n\r\n## Download / Install\r\n\r\n1. open\r\n\r\n## Checksum\r\n\r\nabc"
        assertEquals("## What's changed\n\n- a", releaseNotes(body))
        assertEquals("", releaseNotes(null))
    }
}
