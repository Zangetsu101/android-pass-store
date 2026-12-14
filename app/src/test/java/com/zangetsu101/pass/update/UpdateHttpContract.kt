// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

/**
 * The HTTP behavior that the updater tests take from [FakeUpdateHttp].
 * Each subclass serves a path on an HTTPS URL from [url], and the same path over plain HTTP on [insecureUrl].
 */
abstract class UpdateHttpContract {
    @TempDir
    lateinit var dir: File

    protected abstract val http: UpdateHttp

    protected abstract fun url(path: String): String

    protected abstract fun insecureUrl(path: String): String

    protected abstract fun serveText(
        path: String,
        body: String,
        accept: String? = null,
    )

    protected abstract fun serveFile(
        path: String,
        bytes: ByteArray,
        lengthKnown: Boolean = true,
    )

    /**
     * The connection closes after [sentBytes] of [bytes], in a response without a Content-Length.
     * The JDK client reads a body that is shorter than its Content-Length as complete.
     * The Android client fails on such a body. A body in chunks fails on both clients.
     */
    protected abstract fun serveBrokenFile(
        path: String,
        bytes: ByteArray,
        sentBytes: Int,
    )

    protected abstract fun serveStatus(
        path: String,
        status: Int,
    )

    protected abstract fun goOffline()

    private val target get() = File(dir, "body.bin")

    /** Larger than the 64 KiB buffer of the real adapter. */
    private val large = ByteArray(200_000) { (it % 251).toByte() }

    @Test
    fun `getText returns the body`() =
        runTest {
            serveText("/notes.txt", "hello")

            assertEquals("hello", http.getText(url("/notes.txt")))
        }

    @Test
    fun `getText sends the accept type that the server asks for`() =
        runTest {
            serveText("/api", "{}", accept = "application/vnd.github+json")

            assertEquals("{}", http.getText(url("/api"), accept = "application/vnd.github+json"))
            val refused = assertThrows<HttpStatusException> { http.getText(url("/api")) }
            assertEquals(406, refused.status)
        }

    @Test
    fun `a path that the server does not serve fails with status 404`() =
        runTest {
            val failure = assertThrows<HttpStatusException> { http.getText(url("/missing")) }

            assertEquals(404, failure.status)
        }

    @Test
    fun `a status that is not 2xx fails with that status`() =
        runTest {
            serveStatus("/limited", 403)
            serveStatus("/broken", 500)

            assertEquals(403, assertThrows<HttpStatusException> { http.getText(url("/limited")) }.status)
            assertEquals(500, assertThrows<HttpStatusException> { http.download(url("/broken"), target) { _, _ -> } }.status)
        }

    @Test
    fun `a URL that is not HTTPS is refused before a request`() =
        runTest {
            serveText("/notes.txt", "hello")
            serveFile("/app.apk", large)

            val text = assertThrows<IOException> { http.getText(insecureUrl("/notes.txt")) }
            val file = assertThrows<IOException> { http.download(insecureUrl("/app.apk"), target) { _, _ -> } }

            assertFalse(text is HttpStatusException)
            assertFalse(file is HttpStatusException)
            assertFalse(target.exists())
        }

    @Test
    fun `a request without a network fails with an IOException that has no status`() =
        runTest {
            serveText("/notes.txt", "hello")
            goOffline()

            val failure = assertThrows<IOException> { http.getText(url("/notes.txt")) }

            assertFalse(failure is HttpStatusException)
        }

    @Test
    fun `a download writes the body and reports the bytes and the total`() =
        runTest {
            serveFile("/small.apk", "signed apk".toByteArray())
            val progress = mutableListOf<Pair<Long, Long>>()

            http.download(url("/small.apk"), target) { written, total -> progress += written to total }

            assertEquals("signed apk", target.readText())
            assertEquals(listOf(10L to 10L), progress)
        }

    @Test
    fun `a large download reports progress for each buffer`() =
        runTest {
            serveFile("/large.apk", large)
            val written = mutableListOf<Long>()

            http.download(url("/large.apk"), target) { bytes, _ -> written += bytes }

            assertArrayEquals(large, target.readBytes())
            assertTrue(written.size >= 4, "progress calls: $written")
            assertEquals(written.sorted().distinct(), written)
            assertEquals(200_000L, written.last())
        }

    @Test
    fun `a download without a Content-Length reports a total of -1`() =
        runTest {
            serveFile("/chunked.apk", large, lengthKnown = false)
            val totals = mutableSetOf<Long>()

            http.download(url("/chunked.apk"), target) { _, total -> totals += total }

            assertArrayEquals(large, target.readBytes())
            assertEquals(setOf(-1L), totals)
        }

    @Test
    fun `a connection that closes during a download fails and leaves the bytes it wrote`() =
        runTest {
            serveBrokenFile("/broken.apk", large, sentBytes = 100_000)
            var lastWritten = 0L

            assertThrows<IOException> { http.download(url("/broken.apk"), target) { written, _ -> lastWritten = written } }

            assertTrue(lastWritten in 1..100_000, "written: $lastWritten")
            assertEquals(lastWritten, target.length())
        }

    @Test
    fun `a cancelled download stops after the current buffer`() =
        runTest {
            serveFile("/large.apk", large)
            var calls = 0

            val job =
                launch {
                    http.download(url("/large.apk"), target) { _, _ ->
                        calls++
                        cancel()
                    }
                }
            job.join()

            assertTrue(job.isCancelled)
            assertEquals(1, calls)
            assertTrue(target.length() in 1 until 200_000, "length: ${target.length()}")
        }
}
