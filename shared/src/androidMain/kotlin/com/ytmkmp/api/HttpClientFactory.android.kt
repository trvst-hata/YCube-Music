package com.ytmkmp.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding

actual fun createPlatformHttpClient(): HttpClient = HttpClient(OkHttp) {
    install(ContentEncoding) {
        gzip()
        deflate()
    }
    install(HttpTimeout) {
        connectTimeoutMillis = 10_000L
        requestTimeoutMillis = 30_000L
        socketTimeoutMillis = 30_000L
    }
    engine {
        config {
            followRedirects(true)
        }
    }
}
