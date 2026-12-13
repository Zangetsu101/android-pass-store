// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.update

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/**
 * Runs [UpdateHttpContract] against [UrlConnectionUpdateHttp] and a local HTTPS server from the JDK.
 * Local unit tests run on the JDK, so this checks the JDK `HttpsURLConnection`, not the one in Android.
 * The server uses the self-signed certificate for 127.0.0.1 in `update/localhost.p12`.
 * The client trusts only that certificate on 127.0.0.1. Other code in the same JVM, such as the Robolectric download
 * of Android jars, keeps the default trust for every other host.
 */
class UrlConnectionUpdateHttpContractTest : UpdateHttpContract() {
    private val routes = ConcurrentHashMap<String, (HttpExchange) -> Unit>()
    private val sslContext = localhostSslContext()
    private lateinit var server: HttpsServer
    private lateinit var insecureServer: HttpServer
    private lateinit var defaultSocketFactory: SSLSocketFactory
    private var serverRunning = false

    override val http = UrlConnectionUpdateHttp(Dispatchers.IO)

    @BeforeEach
    fun startServers() {
        server =
            HttpsServer.create(loopback(), 0).apply {
                httpsConfigurator = HttpsConfigurator(sslContext)
                createContext("/", ::respond)
                start()
            }
        serverRunning = true
        insecureServer =
            HttpServer.create(loopback(), 0).apply {
                createContext("/", ::respond)
                start()
            }
        defaultSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(LoopbackSocketFactory(sslContext.socketFactory, defaultSocketFactory))
    }

    @AfterEach
    fun stopServers() {
        HttpsURLConnection.setDefaultSSLSocketFactory(defaultSocketFactory)
        if (serverRunning) server.stop(0)
        insecureServer.stop(0)
    }

    override fun url(path: String) = "https://127.0.0.1:${server.address.port}$path"

    override fun insecureUrl(path: String) = "http://127.0.0.1:${insecureServer.address.port}$path"

    override fun serveText(
        path: String,
        body: String,
        accept: String?,
    ) {
        routes[path] = { exchange ->
            if (accept != null && exchange.requestHeaders.getFirst("Accept") != accept) {
                exchange.sendResponseHeaders(406, -1)
            } else {
                exchange.sendBody(body.toByteArray(), lengthKnown = true)
            }
        }
    }

    override fun serveFile(
        path: String,
        bytes: ByteArray,
        lengthKnown: Boolean,
    ) {
        routes[path] = { it.sendBody(bytes, lengthKnown) }
    }

    override fun serveBrokenFile(
        path: String,
        bytes: ByteArray,
        sentBytes: Int,
    ) {
        routes[path] = { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(bytes, 0, sentBytes)
            exchange.responseBody.flush()
            // The handler throws before it closes the exchange, so the server drops the connection before the last chunk.
            throw IOException("connection dropped")
        }
    }

    override fun serveStatus(
        path: String,
        status: Int,
    ) {
        routes[path] = { it.sendResponseHeaders(status, -1) }
    }

    override fun goOffline() {
        server.stop(0)
        serverRunning = false
    }

    private fun respond(exchange: HttpExchange) {
        val route = routes[exchange.requestURI.path]
        if (route == null) exchange.sendResponseHeaders(404, -1) else route(exchange)
        exchange.close()
    }

    private fun HttpExchange.sendBody(
        bytes: ByteArray,
        lengthKnown: Boolean,
    ) {
        // A length of 0 makes the server send the body in chunks, with no Content-Length.
        sendResponseHeaders(200, if (lengthKnown) bytes.size.toLong() else 0)
        responseBody.write(bytes)
    }

    private fun loopback() = InetSocketAddress(InetAddress.getLoopbackAddress(), 0)

    private fun localhostSslContext(): SSLContext {
        val password = "test-only".toCharArray()
        val keyStore =
            KeyStore.getInstance("PKCS12").apply {
                UrlConnectionUpdateHttpContractTest::class.java.getResourceAsStream("/update/localhost.p12")!!.use { load(it, password) }
            }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, password) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keyStore) }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trust.trustManagers, null) }
    }
}

/**
 * Uses [loopback] for TLS to 127.0.0.1 and [fallback] for every other host.
 * The JDK asks first for an unconnected socket, when it does not know the host yet. This factory gives a plain socket,
 * so the JDK then adds TLS with `createSocket(socket, host, port, autoClose)`, which knows the host.
 */
private class LoopbackSocketFactory(
    private val loopback: SSLSocketFactory,
    private val fallback: SSLSocketFactory,
) : SSLSocketFactory() {
    private fun pick(host: String?) = if (host == "127.0.0.1") loopback else fallback

    override fun getDefaultCipherSuites(): Array<String> = fallback.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = fallback.supportedCipherSuites

    override fun createSocket(): Socket = Socket()

    override fun createSocket(
        socket: Socket,
        host: String?,
        port: Int,
        autoClose: Boolean,
    ): Socket = pick(host).createSocket(socket, host, port, autoClose)

    override fun createSocket(
        host: String,
        port: Int,
    ): Socket = pick(host).createSocket(host, port)

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int,
    ): Socket = pick(host).createSocket(host, port, localHost, localPort)

    override fun createSocket(
        host: InetAddress,
        port: Int,
    ): Socket = pick(host.hostAddress).createSocket(host, port)

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket = pick(address.hostAddress).createSocket(address, port, localAddress, localPort)
}
