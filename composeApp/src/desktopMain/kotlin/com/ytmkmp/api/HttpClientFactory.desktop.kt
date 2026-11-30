package com.ytmkmp.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.compression.ContentEncoding

actual fun createPlatformHttpClient(): HttpClient = HttpClient(CIO) {
    install(ContentEncoding) {
        gzip()
        deflate()
    }
}
