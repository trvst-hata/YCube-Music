package com.ytmkmp.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.compression.ContentEncoding

actual fun createPlatformHttpClient(): HttpClient = HttpClient(OkHttp) {
    install(ContentEncoding) {
        gzip()
        deflate()
    }
    engine {
        config {
            followRedirects(true)
        }
    }
}
