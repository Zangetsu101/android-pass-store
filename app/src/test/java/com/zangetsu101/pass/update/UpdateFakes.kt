// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

const val GITHUB_API = "https://api.github.com/repos/Zangetsu101/android-pass-store"
const val GITHUB_JSON = "application/vnd.github+json"

fun release(
    versionCode: Long,
    prerelease: Boolean = false,
    versionName: String = if (prerelease) "0.3.0-nightly.$versionCode" else "0.$versionCode.0",
    apkSizeBytes: Long = 0,
) = AppRelease(
    versionCode = versionCode,
    versionName = versionName,
    tag = if (prerelease) "nightly-$versionCode" else "v$versionName",
    prerelease = prerelease,
    notes = "notes for $versionName",
    apkUrl = "https://example.test/$versionCode.apk",
    apkSizeBytes = apkSizeBytes,
    sha256Url = "https://example.test/$versionCode.apk.sha256",
)

fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Serves bodies by URL like [UrlConnectionUpdateHttp] does over HTTPS. `UpdateHttpContract` runs the same
 * tests on both. A URL that the fake does not serve answers 404.
 */
class FakeUpdateHttp(
    private val bufferSize: Int = 64 * 1024,
) : UpdateHttp {
    private val routes = mutableMapOf<String, Route>()
    private var offline = false

    fun text(
        url: String,
        body: String,
        accept: String? = null,
    ) {
        routes[url] = Route(body = body.toByteArray(), accept = accept)
    }

    /** With [lengthKnown] false, the response has no Content-Length, so the download reports a total of -1. */
    fun file(
        url: String,
        bytes: ByteArray,
        lengthKnown: Boolean = true,
    ) {
        routes[url] = Route(body = bytes, lengthKnown = lengthKnown)
    }

    /** The connection closes after [sentBytes] of [bytes]. The response has no Content-Length, as in `UpdateHttpContract`. */
    fun brokenFile(
        url: String,
        bytes: ByteArray,
        sentBytes: Int,
    ) {
        routes[url] = Route(body = bytes, lengthKnown = false, sentBytes = sentBytes)
    }

    fun status(
        url: String,
        status: Int,
    ) {
        routes[url] = Route(status = status)
    }

    /**
     * Stops the response of [url] until the test completes the returned gate. A text stops before its body.
     * A download stops after it writes [afterBytes] and reports them.
     */
    fun hold(
        url: String,
        afterBytes: Int = 0,
    ): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        routes[url] = routes.getValue(url).copy(hold = Hold(afterBytes, gate))
        return gate
    }

    /** Every request fails as when the device has no network. */
    fun goOffline() {
        offline = true
    }

    /** Publishes [apk] for [release] with a `sha256sum` line for [hashedBytes]. */
    fun serve(
        release: AppRelease,
        apk: ByteArray,
        hashedBytes: ByteArray = apk,
    ) {
        file(release.apkUrl, apk)
        text(release.sha256Url, "${sha256Hex(hashedBytes)}  pass-android.apk\n")
    }

    override suspend fun getText(
        url: String,
        accept: String?,
    ): String {
        val route = respond(url, accept)
        route.hold?.gate?.await()
        return route.body.decodeToString()
    }

    override suspend fun download(
        url: String,
        target: File,
        onProgress: (written: Long, total: Long) -> Unit,
    ) {
        val route = respond(url, accept = null)
        val total = if (route.lengthKnown) route.body.size.toLong() else -1L
        target.outputStream().use { output ->
            var written = 0
            route.awaitHold(written)
            while (written < route.sentBytes) {
                currentCoroutineContext().ensureActive()
                val end = minOf(written + bufferSize, route.sentBytes)
                output.write(route.body, written, end - written)
                written = end
                onProgress(written.toLong(), total)
                route.awaitHold(written)
            }
        }
        if (route.sentBytes < route.body.size) throw IOException("connection closed")
    }

    private fun respond(
        url: String,
        accept: String?,
    ): Route {
        if (!url.startsWith("https://")) throw IOException("Refusing a non-HTTPS update URL: $url")
        if (offline) throw IOException("no network")
        val route = routes[url] ?: throw HttpStatusException(404, url)
        if (route.accept != null && route.accept != accept) throw HttpStatusException(406, url)
        if (route.status !in 200..299) throw HttpStatusException(route.status, url)
        return route
    }

    private data class Hold(
        val afterBytes: Int,
        val gate: CompletableDeferred<Unit>,
    )

    private data class Route(
        val status: Int = 200,
        val body: ByteArray = ByteArray(0),
        val accept: String? = null,
        val lengthKnown: Boolean = true,
        val sentBytes: Int = body.size,
        val hold: Hold? = null,
    ) {
        suspend fun awaitHold(written: Int) {
            if (hold != null && written >= hold.afterBytes) hold.gate.await()
        }
    }
}

data class Asset(
    val name: String,
    val url: String,
    val size: Long = 0,
)

/** A release in the JSON form of the GitHub releases API. */
fun releaseJson(
    tag: String,
    publishedAt: String,
    assets: List<Asset>,
    prerelease: Boolean = false,
    draft: Boolean = false,
    body: String = "",
): JsonObject =
    buildJsonObject {
        put("tag_name", tag)
        put("body", body)
        put("draft", draft)
        put("prerelease", prerelease)
        put("published_at", publishedAt)
        putJsonArray("assets") {
            assets.forEach {
                addJsonObject {
                    put("name", it.name)
                    put("size", it.size)
                    put("browser_download_url", it.url)
                }
            }
        }
    }

/** The `release-meta.json` asset that CI writes. */
fun releaseMeta(
    versionCode: Long,
    versionName: String,
    apk: String?,
): String =
    buildJsonObject {
        put("versionCode", versionCode)
        put("versionName", versionName)
        apk?.let { put("apk", it) }
    }.toString()

/** Serves [releases] on page 1 of the releases list, as GitHub does. */
fun FakeUpdateHttp.listReleases(vararg releases: JsonObject) {
    text("$GITHUB_API/releases?per_page=30", JsonArray(releases.toList()).toString(), GITHUB_JSON)
}

fun FakeUpdateHttp.latestRelease(release: JsonObject) {
    text("$GITHUB_API/releases/latest", release.toString(), GITHUB_JSON)
}

/**
 * Publishes each release on GitHub with the three assets that CI uploads, and serves [apk] with its hash.
 * A newer versionCode has a later publish time. The newest stable release is the latest release.
 */
fun FakeUpdateHttp.publishOnGitHub(
    vararg releases: AppRelease,
    apk: ByteArray = "signed apk".toByteArray(),
) {
    val published =
        releases.map { release ->
            val apkName = release.apkUrl.substringAfterLast('/')
            val metaUrl = "https://example.test/${release.versionCode}/release-meta.json"
            text(metaUrl, releaseMeta(release.versionCode, release.versionName, apkName))
            serve(release, apk)
            release to
                releaseJson(
                    tag = release.tag,
                    publishedAt = Instant.ofEpochSecond(release.versionCode).toString(),
                    prerelease = release.prerelease,
                    body = release.notes,
                    assets =
                        listOf(
                            Asset(apkName, release.apkUrl, release.apkSizeBytes),
                            Asset("$apkName.sha256", release.sha256Url),
                            Asset("release-meta.json", metaUrl),
                        ),
                )
        }
    listReleases(*published.map { it.second }.toTypedArray())
    published.filterNot { it.first.prerelease }.maxByOrNull { it.first.versionCode }?.let { latestRelease(it.second) }
}

class FakeApkInstaller : ApkInstaller {
    var canInstall = true
    var failure: Exception? = null
    val installed = mutableListOf<File>()

    override fun canRequestInstalls(): Boolean = canInstall

    override suspend fun install(apk: File) {
        failure?.let { throw it }
        installed += apk
    }
}

class FakeClock(
    var nowMs: Long,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId?): Clock = this

    override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
}
