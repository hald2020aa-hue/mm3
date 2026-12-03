package com.nn7.grabit.newpipe

import com.nn7.grabit.Cookies
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * NewPipe HTTP adapter. Cookie values are read only from the encrypted per-site store and are
 * never logged or persisted in plaintext beyond the short-lived request file.
 * Adapted from YTDLnis NewPipeDownloaderImpl (GPL-3.0).
 */
class NewPipeDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    override fun execute(request: Request): Response {
        val host = runCatching { URI(request.url()).host.orEmpty().lowercase() }.getOrDefault("")
        val cookieUse = if (isYoutubeHost(host) || isGoogleHost(host)) {
            runCatching { Cookies.prepare(request.url()) }.getOrNull()
        } else null

        try {
            val body = request.dataToSend()?.toRequestBody()
            val builder = okhttp3.Request.Builder()
                .url(request.url())
                .method(request.httpMethod(), body)
                .header("User-Agent", USER_AGENT)

            request.headers().forEach { (name, values) ->
                if (values.size > 1) {
                    builder.removeHeader(name)
                    values.forEach { builder.addHeader(name, it) }
                } else if (values.size == 1) {
                    builder.header(name, values[0])
                }
            }

            val cookieMap = cookieUse?.file?.let { readNetscapeCookies(it) }.orEmpty()
            if (cookieMap.isNotEmpty() && (isYoutubeHost(host) || isGoogleHost(host))) {
                val existing = request.headers().entries
                    .firstOrNull { it.key.equals("Cookie", ignoreCase = true) }
                    ?.value.orEmpty()
                    .flatMap { it.split(';') }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !cookieMap.containsKey(it.substringBefore('=')) }
                val merged = existing + cookieMap.map { "${it.key}=${it.value}" }
                builder.header("Cookie", merged.joinToString("; "))

                if (isYoutubeHost(host) && request.url().contains("/youtubei/")) {
                    val sapisid = cookieMap["SAPISID"] ?: cookieMap["__Secure-3PAPISID"]
                    if (sapisid != null) {
                        val origin = "https://www.youtube.com"
                        val timestamp = System.currentTimeMillis() / 1000
                        val digest = MessageDigest.getInstance("SHA-1")
                            .digest("$timestamp $sapisid $origin".toByteArray())
                            .joinToString("") { "%02x".format(it) }
                        builder.header("Authorization", "SAPISIDHASH ${timestamp}_$digest")
                        builder.header("X-Goog-AuthUser", "0")
                        builder.header("X-Origin", origin)
                        builder.header("Origin", origin)
                    }
                }
            }

            return client.newCall(builder.build()).execute().use { response ->
                if (response.code == 429) throw ReCaptchaException("reCaptcha challenge requested", request.url())
                val responseBody = response.body?.string().orEmpty()
                Response(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    responseBody,
                    response.request.url.toString()
                )
            }
        } finally {
            Cookies.cleanup(cookieUse)
        }
    }

    private fun readNetscapeCookies(file: java.io.File): Map<String, String> = runCatching {
        file.useLines { lines ->
            lines.map { it.trim() }
                .map { it.removePrefix("#HttpOnly_") }
                .filter { it.isNotEmpty() && !it.startsWith('#') }
                .map { it.split('\t') }
                .filter { it.size >= 7 }
                .associate { it[5] to it[6] }
        }
    }.getOrDefault(emptyMap())

    private fun isYoutubeHost(host: String) = host == "youtube.com" || host.endsWith(".youtube.com")
    private fun isGoogleHost(host: String) = host == "google.com" || host.endsWith(".google.com")

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }
}
