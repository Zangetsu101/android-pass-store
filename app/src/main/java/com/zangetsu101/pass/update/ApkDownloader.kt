// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Named

/** The downloaded APK does not match the SHA-256 that the release publishes. The APK is deleted. */
class ChecksumMismatchException : IOException("sha-256 mismatch")

/** Downloads a release APK into [updatesDir] and verifies it against the release's `.sha256` asset. */
class ApkDownloader
    @Inject
    constructor(
        private val http: UpdateHttp,
        @Named("updatesDir") private val updatesDir: File,
        @Named("IoDispatcher") private val io: CoroutineDispatcher,
    ) {
        /**
         * Returns the verified APK. Throws [ChecksumMismatchException] when the hash differs,
         * and [IOException] when a download fails. The APK never stays on disk after a failure.
         */
        suspend fun download(
            release: AppRelease,
            onProgress: (fraction: Float) -> Unit,
            onVerifying: () -> Unit,
        ): File {
            val expected =
                parseSha256(http.getText(release.sha256Url))
                    ?: throw IOException("${release.sha256Url} holds no SHA-256")
            val apk = withContext(io) { prepareTarget(release) }
            try {
                http.download(release.apkUrl, apk) { written, total ->
                    val size = if (total > 0) total else release.apkSizeBytes
                    if (size > 0) onProgress((written.toFloat() / size).coerceIn(0f, 1f))
                }
                onVerifying()
                val actual = withContext(io) { sha256(apk) }
                if (!actual.equals(expected, ignoreCase = true)) throw ChecksumMismatchException()
                return apk
            } catch (failure: Throwable) {
                apk.delete()
                throw failure
            }
        }

        private fun prepareTarget(release: AppRelease): File {
            updatesDir.mkdirs()
            // An earlier run may have left an APK behind if the process died mid-download.
            updatesDir.listFiles()?.forEach { it.delete() }
            return File(updatesDir, "pass-android-${release.versionCode}.apk")
        }
    }

/** Reads the hash from `sha256sum` output: `<64 hex digits>  <file name>`. */
internal fun parseSha256(text: String): String? =
    text
        .trim()
        .split(Regex("\\s+"), limit = 2)
        .firstOrNull()
        ?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }

internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
