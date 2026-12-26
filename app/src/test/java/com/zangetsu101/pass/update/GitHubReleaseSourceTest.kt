// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class GitHubReleaseSourceTest {
    private val http = FakeUpdateHttp()
    private val source = GitHubReleaseSource(http)

    /** A release with the three assets that CI uploads. Its metadata gives versionCode [versionCode]. */
    private fun ciRelease(
        tag: String,
        versionCode: Long,
        novemberDay: Int,
        prerelease: Boolean = false,
        draft: Boolean = false,
        withMeta: Boolean = true,
        withApk: Boolean = true,
        withChecksum: Boolean = true,
        metaApk: String? = "pass-android-$tag.apk",
        apk: String = "pass-android-$tag.apk",
        meta: String = releaseMeta(versionCode, "name of $tag", metaApk),
    ): JsonObject {
        val base = "https://github.com/download/$tag"
        http.text("$base/release-meta.json", meta)
        return releaseJson(
            tag = tag,
            publishedAt = "2026-11-%02dT00:00:00Z".format(novemberDay),
            prerelease = prerelease,
            draft = draft,
            body = "## What's changed\n\n- fix\n\n## Download / Install\n\n1. open\n\n## Checksum\n\nabc",
            assets =
                listOfNotNull(
                    Asset("notes.txt", "$base/notes.txt"),
                    Asset(apk, "$base/$apk", size = 6_400_000).takeIf { withApk },
                    Asset("$apk.sha256", "$base/$apk.sha256").takeIf { withChecksum },
                    Asset("release-meta.json", "$base/release-meta.json").takeIf { withMeta },
                ),
        )
    }

    private suspend fun stableVersionCodes() = source.releases(UpdateChannel.STABLE).map { it.versionCode }

    private suspend fun nightlyVersionCodes() = source.releases(UpdateChannel.NIGHTLY).map { it.versionCode }

    @Test
    fun `stable reads the latest release and its metadata`() =
        runTest {
            http.listReleases(ciRelease("v0.4.0", 26112800, novemberDay = 28))

            val releases = source.releases(UpdateChannel.STABLE)

            assertEquals(
                listOf(
                    AppRelease(
                        versionCode = 26112800,
                        versionName = "name of v0.4.0",
                        tag = "v0.4.0",
                        prerelease = false,
                        notes = "## What's changed\n\n- fix",
                        apkUrl = "https://github.com/download/v0.4.0/pass-android-v0.4.0.apk",
                        apkSizeBytes = 6_400_000,
                        sha256Url = "https://github.com/download/v0.4.0/pass-android-v0.4.0.apk.sha256",
                    ),
                ),
                releases,
            )
        }

    @Test
    fun `stable reads up to five newest stable releases and skips prereleases and drafts`() =
        runTest {
            http.listReleases(
                *(1..6).map { day -> ciRelease("v0.$day.0", day.toLong(), novemberDay = day) }.toTypedArray(),
                ciRelease("nightly-26112814", 26112814, novemberDay = 7, prerelease = true),
                ciRelease("v0.7.0", 7, novemberDay = 8, draft = true),
            )

            assertEquals(listOf(6L, 5L, 4L, 3L, 2L), stableVersionCodes())
        }

    @Test
    fun `stable resolves metadata requests within a batch concurrently`() =
        runTest {
            http.listReleases(
                ciRelease("v0.5.0", 5, novemberDay = 5),
                ciRelease("v0.4.0", 4, novemberDay = 4),
            )
            var inFlight = 0
            val bothStarted = CompletableDeferred<Unit>()
            val concurrentHttp =
                object : UpdateHttp by http {
                    override suspend fun getText(
                        url: String,
                        accept: String?,
                    ): String {
                        if (url.endsWith("/release-meta.json")) {
                            if (++inFlight == 2) bothStarted.complete(Unit)
                            bothStarted.await()
                        }
                        return http.getText(url, accept)
                    }
                }

            val releases = GitHubReleaseSource(concurrentHttp).releases(UpdateChannel.STABLE)

            assertEquals(listOf(5L, 4L), releases.map { it.versionCode })
        }

    @Test
    fun `stable skips unusable releases without losing slots`() =
        runTest {
            http.listReleases(
                ciRelease("v0.7.0", 7, novemberDay = 7),
                ciRelease("v0.6.0", 6, novemberDay = 6, withMeta = false),
                ciRelease("v0.5.0", 5, novemberDay = 5),
                ciRelease("v0.4.0", 4, novemberDay = 4),
                ciRelease("v0.3.0", 3, novemberDay = 3),
                ciRelease("v0.2.0", 2, novemberDay = 2),
                ciRelease("v0.1.0", 1, novemberDay = 1),
            )

            assertEquals(listOf(7L, 5L, 4L, 3L, 2L), stableVersionCodes())
        }

    @Test
    fun `stable falls back to latest release when page 1 has no stable release`() =
        runTest {
            http.listReleases(ciRelease("nightly-26112814", 26112814, novemberDay = 28, prerelease = true))
            http.latestRelease(ciRelease("v0.4.0", 26112800, novemberDay = 1))

            assertEquals(listOf(26112800L), stableVersionCodes())
        }

    @Test
    fun `stable has no releases when GitHub has no published releases`() =
        runTest {
            http.listReleases()

            assertEquals(emptyList<AppRelease>(), source.releases(UpdateChannel.STABLE))
        }

    @Test
    fun `stable fails when GitHub answers the release list with an error`() =
        runTest {
            http.status("$GITHUB_API/releases?per_page=30", 500)

            assertEquals(500, assertThrows<HttpStatusException> { source.releases(UpdateChannel.STABLE) }.status)
        }

    @Test
    fun `stable fails when the latest release fallback returns an error other than 404`() =
        runTest {
            http.listReleases(ciRelease("nightly-26112814", 26112814, novemberDay = 28, prerelease = true))
            http.status("$GITHUB_API/releases/latest", 500)

            assertEquals(500, assertThrows<HttpStatusException> { source.releases(UpdateChannel.STABLE) }.status)
        }

    @Test
    fun `a release without metadata, such as v0_3_0, is skipped without falling back to latest`() =
        runTest {
            http.listReleases(ciRelease("v0.3.0", 0, novemberDay = 1, withMeta = false))
            http.status("$GITHUB_API/releases/latest", 500)

            assertEquals(emptyList<AppRelease>(), source.releases(UpdateChannel.STABLE))
        }

    @Test
    fun `a release with malformed metadata is skipped`() =
        runTest {
            http.listReleases(
                ciRelease("nightly-26112814", 26112814, novemberDay = 28, prerelease = true, meta = "{\"versionName\":"),
                ciRelease("nightly-26112714", 26112714, novemberDay = 27, prerelease = true),
                ciRelease("v0.4.0", 26112800, novemberDay = 26),
            )

            assertEquals(listOf(26112714L, 26112800L), nightlyVersionCodes())
        }

    @Test
    fun `a release without a SHA-256 asset is skipped`() =
        runTest {
            http.listReleases(ciRelease("v0.4.0", 26112800, novemberDay = 28, withChecksum = false))

            assertEquals(emptyList<AppRelease>(), source.releases(UpdateChannel.STABLE))
        }

    @Test
    fun `a release without an APK asset is skipped`() =
        runTest {
            http.listReleases(ciRelease("v0.4.0", 26112800, novemberDay = 28, withApk = false))

            assertEquals(emptyList<AppRelease>(), source.releases(UpdateChannel.STABLE))
        }

    @Test
    fun `the first APK is used when the metadata names no asset of the release`() =
        runTest {
            http.listReleases(ciRelease("v0.4.0", 26112800, novemberDay = 28, metaApk = "renamed.apk", apk = "app-release.apk"))

            val release = source.releases(UpdateChannel.STABLE).single()

            assertEquals("https://github.com/download/v0.4.0/app-release.apk", release.apkUrl)
            assertEquals("https://github.com/download/v0.4.0/app-release.apk.sha256", release.sha256Url)
        }

    @Test
    fun `nightly reads the newest releases including interleaved stable releases`() =
        runTest {
            http.listReleases(
                ciRelease("v0.3.0", 26110100, novemberDay = 1),
                ciRelease("nightly-26112714", 26112714, novemberDay = 27, prerelease = true),
                ciRelease("v0.4.0", 26112800, novemberDay = 28),
                ciRelease("nightly-26112814", 26112814, novemberDay = 29, prerelease = true),
            )

            assertEquals(listOf(26112814L, 26112800L, 26112714L, 26110100L), nightlyVersionCodes())
        }

    @Test
    fun `nightly skips drafts`() =
        runTest {
            http.listReleases(
                ciRelease("nightly-26112814", 26112814, novemberDay = 29, prerelease = true, draft = true),
                ciRelease("v0.5.0", 26112900, novemberDay = 28, draft = true),
                ciRelease("v0.4.0", 26112800, novemberDay = 27),
            )

            assertEquals(listOf(26112800L), nightlyVersionCodes())
        }

    @Test
    fun `nightly keeps the five newest releases when a stable release is already among them`() =
        runTest {
            http.listReleases(
                ciRelease("v0.3.0", 26110100, novemberDay = 1),
                *(2..5).map { day -> ciRelease("nightly-$day", day.toLong(), novemberDay = day, prerelease = true) }.toTypedArray(),
                ciRelease("v0.4.0", 26112800, novemberDay = 6),
                ciRelease("nightly-7", 7L, novemberDay = 7, prerelease = true),
            )

            assertEquals(listOf(7L, 26112800L, 5L, 4L, 3L), nightlyVersionCodes())
        }

    @Test
    fun `nightly appends the newest stable release when the five newest are all prereleases`() =
        runTest {
            http.listReleases(
                ciRelease("v0.4.0", 26112800, novemberDay = 1),
                *(2..6).map { day -> ciRelease("nightly-$day", day.toLong(), novemberDay = day, prerelease = true) }.toTypedArray(),
            )

            assertEquals(listOf(6L, 5L, 4L, 3L, 2L, 26112800L), nightlyVersionCodes())
        }

    @Test
    fun `nightly fallback skips older prereleases to append the newest stable release`() =
        runTest {
            http.listReleases(
                ciRelease("v0.4.0", 26112800, novemberDay = 1),
                *(2..7).map { day -> ciRelease("nightly-$day", day.toLong(), novemberDay = day, prerelease = true) }.toTypedArray(),
            )

            assertEquals(listOf(7L, 6L, 5L, 4L, 3L, 26112800L), nightlyVersionCodes())
        }

    @Test
    fun `nightly fallback skips unusable stable releases to find an older usable stable release`() =
        runTest {
            http.listReleases(
                ciRelease("v0.4.0", 26112800, novemberDay = 1),
                ciRelease("v0.5.0", 26112900, novemberDay = 2, withMeta = false),
                *(3..7).map { day -> ciRelease("nightly-$day", day.toLong(), novemberDay = day, prerelease = true) }.toTypedArray(),
            )

            assertEquals(listOf(7L, 6L, 5L, 4L, 3L, 26112800L), nightlyVersionCodes())
        }

    @Test
    fun `nightly reads the latest release when page 1 has no stable release`() =
        runTest {
            http.listReleases(ciRelease("nightly-26112814", 26112814, novemberDay = 28, prerelease = true))
            http.latestRelease(ciRelease("v0.4.0", 26112800, novemberDay = 1))

            assertEquals(listOf(26112814L, 26112800L), nightlyVersionCodes())
        }

    @Test
    fun `releaseNotes drops the install and checksum sections`() {
        val body = "## What's changed\r\n\r\n- a\r\n\r\n## Download / Install\r\n\r\n1. open\r\n\r\n## Checksum\r\n\r\nabc"
        assertEquals("## What's changed\n\n- a", releaseNotes(body))
        assertEquals("", releaseNotes(null))
    }
}
