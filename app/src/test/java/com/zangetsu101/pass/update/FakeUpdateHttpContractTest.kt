// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

class FakeUpdateHttpContractTest : UpdateHttpContract() {
    override val http = FakeUpdateHttp()

    override fun url(path: String) = "https://example.test$path"

    override fun insecureUrl(path: String) = "http://example.test$path"

    override fun serveText(
        path: String,
        body: String,
        accept: String?,
    ) {
        http.text(url(path), body, accept)
        http.text(insecureUrl(path), body, accept)
    }

    override fun serveFile(
        path: String,
        bytes: ByteArray,
        lengthKnown: Boolean,
    ) {
        http.file(url(path), bytes, lengthKnown)
        http.file(insecureUrl(path), bytes, lengthKnown)
    }

    override fun serveBrokenFile(
        path: String,
        bytes: ByteArray,
        sentBytes: Int,
    ) {
        http.brokenFile(url(path), bytes, sentBytes)
    }

    override fun serveStatus(
        path: String,
        status: Int,
    ) {
        http.status(url(path), status)
    }

    override fun goOffline() = http.goOffline()
}
