// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Named
import kotlin.coroutines.coroutineContext

class HttpStatusException(
    val status: Int,
    url: String,
) : IOException("HTTP $status for $url")

/** The HTTPS calls the updater makes. A fake replaces it in tests. */
interface UpdateHttp {
    suspend fun getText(
        url: String,
        accept: String? = null,
    ): String

    /** Writes the body of [url] to [target] and reports bytes written and the total (-1 if unknown). */
    suspend fun download(
        url: String,
        target: File,
        onProgress: (written: Long, total: Long) -> Unit,
    )
}

class UrlConnectionUpdateHttp
    @Inject
    constructor(
        @Named("IoDispatcher") private val io: CoroutineDispatcher,
    ) : UpdateHttp {
        override suspend fun getText(
            url: String,
            accept: String?,
        ): String =
            withContext(io) {
                val connection = open(url, accept)
                try {
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
            }

        override suspend fun download(
            url: String,
            target: File,
            onProgress: (written: Long, total: Long) -> Unit,
        ) = withContext(io) {
            val connection = open(url, accept = null)
            try {
                val total = connection.contentLengthLong
                connection.inputStream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var written = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            onProgress(written, total)
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        }

        private fun open(
            url: String,
            accept: String?,
        ): HttpURLConnection {
            if (!url.startsWith("https://")) throw IOException("Refusing a non-HTTPS update URL: $url")
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "pass-android")
            accept?.let { connection.setRequestProperty("Accept", it) }
            val status = connection.responseCode
            if (status !in 200..299) {
                connection.disconnect()
                throw HttpStatusException(status, url)
            }
            return connection
        }

        private companion object {
            const val TIMEOUT_MS = 20_000
            const val BUFFER_SIZE = 64 * 1024
        }
    }
