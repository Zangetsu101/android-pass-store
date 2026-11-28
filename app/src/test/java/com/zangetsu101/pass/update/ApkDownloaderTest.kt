// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

class ApkDownloaderTest {
    @TempDir
    lateinit var updatesDir: File

    private val http = FakeUpdateHttp()
    private val target = release(26112800)
    private val apkBytes = "signed apk".toByteArray()

    private fun downloader() = ApkDownloader(http, updatesDir, UnconfinedTestDispatcher())

    @Test
    fun `returns the APK when its SHA-256 matches the published hash`() =
        runTest {
            http.serve(target, apkBytes)
            var verifying = false

            val apk = downloader().download(target, onProgress = {}, onVerifying = { verifying = true })

            assertArrayEquals(apkBytes, apk.readBytes())
            assertTrue(verifying)
        }

    @Test
    fun `deletes the APK when its SHA-256 does not match`() =
        runTest {
            http.serve(target, apkBytes, publishedHashOf = "another apk".toByteArray())

            assertThrows<ChecksumMismatchException> {
                downloader().download(target, onProgress = {}, onVerifying = {})
            }
            assertEquals(0, updatesDir.listFiles()!!.size)
        }

    @Test
    fun `does not download the APK when the hash file holds no SHA-256`() =
        runTest {
            http.serve(target, apkBytes)
            http.texts[target.sha256Url] = "not a hash"

            assertThrows<IOException> { downloader().download(target, onProgress = {}, onVerifying = {}) }
            assertTrue(target.apkUrl !in http.requests)
        }

    @Test
    fun `a failed download leaves no APK`() =
        runTest {
            http.serve(target, apkBytes)
            http.files.remove(target.apkUrl)

            assertThrows<IOException> { downloader().download(target, onProgress = {}, onVerifying = {}) }
            assertEquals(0, updatesDir.listFiles()!!.size)
        }

    @Test
    fun `removes an APK that an earlier run left behind`() =
        runTest {
            File(updatesDir, "pass-android-1.apk").writeText("stale")
            http.serve(target, apkBytes)

            val apk = downloader().download(target, onProgress = {}, onVerifying = {})

            assertEquals(listOf(apk.name), updatesDir.listFiles()!!.map { it.name })
        }

    @Test
    fun `parseSha256 reads sha256sum output`() {
        val hash = "a".repeat(64)
        assertEquals(hash, parseSha256("$hash  pass-android-0.4.0.apk\n"))
        assertEquals(hash, parseSha256(hash))
        assertNull(parseSha256("abc  file.apk"))
        assertNull(parseSha256(""))
    }
}
