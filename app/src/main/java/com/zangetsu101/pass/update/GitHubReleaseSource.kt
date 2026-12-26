// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import javax.inject.Inject

/** Lists the releases that can update the app on a channel. */
interface ReleaseSource {
    suspend fun releases(channel: UpdateChannel): List<AppRelease>
}

/**
 * Reads releases of the GitHub repository. Each usable release has three assets that
 * CI uploads: the APK, `<apk>.sha256`, and [META_ASSET], which holds the versionCode.
 * A release without them, such as v0.3.0, is skipped.
 */
class GitHubReleaseSource
    @Inject
    constructor(
        private val http: UpdateHttp,
    ) : ReleaseSource {
        private val json = Json { ignoreUnknownKeys = true }

        override suspend fun releases(channel: UpdateChannel): List<AppRelease> {
            val published =
                parse<List<GitHubRelease>>(http.getText("$API/releases?per_page=30", GITHUB_JSON))
                    .filterNot { it.draft }
                    .sortedByDescending { it.publishedAt.orEmpty() }
            val candidates =
                when (channel) {
                    UpdateChannel.STABLE -> published.filterNot { it.prerelease }
                    UpdateChannel.NIGHTLY -> published
                }
            val (resolved, visited) = resolveUpTo(candidates, MAX_RELEASE_NOTES)
            if (resolved.any { !it.prerelease }) return resolved
            // Nightly releases can push every stable release off page 1 or past the newest MAX_RELEASE_NOTES.
            val fallbackStable =
                candidates
                    .drop(visited)
                    .filterNot { it.prerelease }
                    .firstNotNullOfOrNull { resolve(it) }
                    ?: if (published.none { !it.prerelease }) latestStable()?.let { resolve(it) } else null
            return resolved + listOfNotNull(fallbackStable)
        }

        private suspend fun resolveUpTo(
            candidates: List<GitHubRelease>,
            limit: Int,
        ): Pair<List<AppRelease>, Int> {
            val resolved = mutableListOf<AppRelease>()
            var visited = 0
            while (resolved.size < limit && visited < candidates.size) {
                val end = minOf(visited + (limit - resolved.size), candidates.size)
                val batch = candidates.subList(visited, end)
                visited = end
                val batchResolved = coroutineScope { batch.map { async { resolve(it) } }.awaitAll() }
                resolved += batchResolved.filterNotNull()
            }
            return resolved to visited
        }

        private suspend fun latestStable(): GitHubRelease? =
            try {
                parse<GitHubRelease>(http.getText("$API/releases/latest", GITHUB_JSON))
            } catch (notFound: HttpStatusException) {
                // GitHub answers 404 when the repository has no published stable release.
                if (notFound.status == 404) null else throw notFound
            }

        /** Returns null for a release that lacks one of the three assets or has malformed metadata. */
        private suspend fun resolve(release: GitHubRelease): AppRelease? {
            val metaAsset = release.assets.firstOrNull { it.name == META_ASSET } ?: return null
            val meta =
                try {
                    parse<ReleaseMeta>(http.getText(metaAsset.downloadUrl))
                } catch (_: SerializationException) {
                    return null
                }
            val apk =
                release.assets.firstOrNull { it.name == meta.apk }
                    ?: release.assets.firstOrNull { it.name.endsWith(".apk") }
                    ?: return null
            val checksum = release.assets.firstOrNull { it.name == "${apk.name}.sha256" } ?: return null
            return AppRelease(
                versionCode = meta.versionCode,
                versionName = meta.versionName,
                tag = release.tagName,
                prerelease = release.prerelease,
                notes = releaseNotes(release.body),
                apkUrl = apk.downloadUrl,
                apkSizeBytes = apk.size,
                sha256Url = checksum.downloadUrl,
            )
        }

        private inline fun <reified T> parse(text: String): T = json.decodeFromString(text)

        companion object {
            const val REPOSITORY = "Zangetsu101/android-pass-store"
            const val META_ASSET = "release-meta.json"
            private const val API = "https://api.github.com/repos/$REPOSITORY"
            private const val GITHUB_JSON = "application/vnd.github+json"
        }
    }

/** Keeps what changed and drops the install and checksum sections that release.yml appends. */
internal fun releaseNotes(body: String?): String =
    body
        .orEmpty()
        .replace("\r\n", "\n")
        .substringBefore("## Download / Install")
        .substringBefore("## Checksum")
        .trim()

@Serializable
private data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
private data class GitHubAsset(
    val name: String,
    val size: Long = 0,
    @SerialName("browser_download_url") val downloadUrl: String,
)

/** Written by .github/workflows/build-apk.yml. */
@Serializable
private data class ReleaseMeta(
    val versionCode: Long,
    val versionName: String,
    val apk: String? = null,
)
