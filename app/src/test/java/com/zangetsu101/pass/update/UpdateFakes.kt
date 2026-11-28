// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

fun release(
    versionCode: Long,
    prerelease: Boolean = false,
    versionName: String = if (prerelease) "0.3.0-nightly.$versionCode" else "0.$versionCode.0",
) = AppRelease(
    versionCode = versionCode,
    versionName = versionName,
    tag = if (prerelease) "nightly-$versionCode" else "v$versionName",
    prerelease = prerelease,
    notes = "notes for $versionName",
    apkUrl = "https://example.test/$versionCode.apk",
    apkSizeBytes = 0,
    sha256Url = "https://example.test/$versionCode.apk.sha256",
)

fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Serves fixed bodies by URL. A URL without a body fails like a device that is offline. */
class FakeUpdateHttp : UpdateHttp {
    val texts = mutableMapOf<String, String>()
    val files = mutableMapOf<String, ByteArray>()
    val requests = mutableListOf<String>()

    override suspend fun getText(
        url: String,
        accept: String?,
    ): String {
        requests += url
        return texts[url] ?: throw IOException("offline")
    }

    override suspend fun download(
        url: String,
        target: File,
        onProgress: (written: Long, total: Long) -> Unit,
    ) {
        requests += url
        val bytes = files[url] ?: throw IOException("offline")
        target.writeBytes(bytes)
        onProgress(bytes.size.toLong(), bytes.size.toLong())
    }

    /** Publishes [apk] for [release] with a `sha256sum` line that matches [publishedHashOf]. */
    fun serve(
        release: AppRelease,
        apk: ByteArray,
        publishedHashOf: ByteArray = apk,
    ) {
        files[release.apkUrl] = apk
        texts[release.sha256Url] = "${sha256Hex(publishedHashOf)}  pass-android.apk\n"
    }
}

class FakeReleaseSource : ReleaseSource {
    var releases: List<AppRelease> = emptyList()
    var failure: Exception? = null
    val requestedChannels = mutableListOf<UpdateChannel>()

    override suspend fun releases(channel: UpdateChannel): List<AppRelease> {
        requestedChannels += channel
        failure?.let { throw it }
        return releases
    }
}

class FakeApkInstaller : ApkInstaller {
    var canInstall = true
    val installed = mutableListOf<File>()

    override fun canRequestInstalls(): Boolean = canInstall

    override suspend fun install(apk: File) {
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
