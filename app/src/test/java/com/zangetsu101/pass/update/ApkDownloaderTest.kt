// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.io.IOException

class ApkDownloaderTest {
    @TempDir
    lateinit var updatesDir: File

    private val http = FakeUpdateHttp(bufferSize = 100)
    private val target = release(26112800)
    private val apkBytes = "signed apk".toByteArray()
    private val largeApk = ByteArray(400) { it.toByte() }

    private fun downloader() = ApkDownloader(http, updatesDir, UnconfinedTestDispatcher())

    private suspend fun download(
        release: AppRelease = target,
        onProgress: (Float) -> Unit = {},
    ) = downloader().download(release, onProgress, onVerifying = {})

    @Test
    fun `returns the APK and verifies it when its SHA-256 matches the published hash`() =
        runTest {
            http.serve(target, apkBytes)
            var verifyingAfter: Int? = null
            val progress = mutableListOf<Float>()

            val apk = downloader().download(target, onProgress = { progress += it }, onVerifying = { verifyingAfter = progress.size })

            assertArrayEquals(apkBytes, apk.readBytes())
            assertEquals(1, verifyingAfter)
        }

    @Test
    fun `accepts a published hash in uppercase`() =
        runTest {
            http.file(target.apkUrl, apkBytes)
            http.text(target.sha256Url, sha256Hex(apkBytes).uppercase() + "  pass-android.apk\n")

            assertArrayEquals(apkBytes, download().readBytes())
        }

    @Test
    fun `deletes the APK when its SHA-256 does not match`() =
        runTest {
            http.serve(target, apkBytes, hashedBytes = "another apk".toByteArray())

            assertThrows<ChecksumMismatchException> { download() }
            assertEquals(0, updatesDir.listFiles()!!.size)
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("hashFilesWithoutSha256")
    fun `does not download the APK when the hash file holds no SHA-256`(
        case: String,
        published: String,
    ) = runTest {
        http.file(target.apkUrl, apkBytes)
        http.text(target.sha256Url, "$published  pass-android.apk\n")
        File(updatesDir, "pass-android-1.apk").writeText("stale")

        val failure = assertThrows<IOException> { download() }

        assertEquals(IOException::class, failure::class)
        assertEquals(listOf("pass-android-1.apk"), updatesDir.list()!!.toList())
    }

    @Test
    fun `a connection that closes during the download leaves no APK`() =
        runTest {
            http.serve(target, largeApk)
            http.brokenFile(target.apkUrl, largeApk, sentBytes = 250)

            assertThrows<IOException> { download() }
            assertEquals(0, updatesDir.listFiles()!!.size)
        }

    @Test
    fun `a cancelled download leaves no APK`() =
        runTest {
            http.serve(target, largeApk)

            val job = launch { download(onProgress = { cancel() }) }
            job.join()

            assertTrue(job.isCancelled)
            assertEquals(0, updatesDir.listFiles()!!.size)
        }

    @Test
    fun `progress is the share of the HTTP total`() =
        runTest {
            http.serve(target, largeApk)
            val progress = mutableListOf<Float>()

            download(release(26112800, apkSizeBytes = 800), onProgress = { progress += it })

            assertEquals(listOf(0.25f, 0.5f, 0.75f, 1f), progress)
        }

    @Test
    fun `progress uses the release size when the HTTP total is unknown and stops at 1`() =
        runTest {
            val release = release(26112800, apkSizeBytes = 200)
            http.serve(release, largeApk)
            http.file(release.apkUrl, largeApk, lengthKnown = false)
            val progress = mutableListOf<Float>()

            download(release, onProgress = { progress += it })

            assertEquals(listOf(0.5f, 1f, 1f, 1f), progress)
        }

    @Test
    fun `no progress is reported when no size is known`() =
        runTest {
            http.serve(target, largeApk)
            http.file(target.apkUrl, largeApk, lengthKnown = false)
            val progress = mutableListOf<Float>()

            val apk = download(onProgress = { progress += it })

            assertArrayEquals(largeApk, apk.readBytes())
            assertEquals(emptyList<Float>(), progress)
        }

    @Test
    fun `removes an APK that an earlier run left behind`() =
        runTest {
            File(updatesDir, "pass-android-1.apk").writeText("stale")
            http.serve(target, apkBytes)

            download()

            assertEquals(listOf("pass-android-26112800.apk"), updatesDir.list()!!.toList())
            assertFalse(File(updatesDir, "pass-android-1.apk").exists())
        }

    @Test
    fun `reads a bare hash with no file name`() =
        runTest {
            http.file(target.apkUrl, apkBytes)
            http.text(target.sha256Url, sha256Hex(apkBytes))

            assertArrayEquals(apkBytes, download().readBytes())
        }

    companion object {
        private val hash = sha256Hex("signed apk".toByteArray())

        @JvmStatic
        fun hashFilesWithoutSha256() =
            listOf(
                arguments("an empty file", ""),
                arguments("a word", "abc"),
                arguments("63 hex digits", hash.dropLast(1)),
                arguments("65 hex digits", hash + "0"),
                arguments("64 characters that are not hex", "g".repeat(64)),
            )
    }
}
