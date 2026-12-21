package com.github.darmoise.lictor.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** [Http] on HttpURLConnection. Redirects are not followed; the scheme comes from the base URL. */
internal class HttpUrlTransport(
    private val baseUrl: String,
    private val connectTimeoutMillis: Int = 10_000,
    private val readTimeoutMillis: Int = 15_000,
) : Http {
    private val base = baseUrl.trimEnd('/')

    override fun post(path: String, jsonBody: String): HttpResult {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        if (bytes.size >= MAX_REQUEST_BYTES) throw IOException("request too large")
        return call("POST", path, bytes)
    }

    override fun get(path: String): HttpResult = call("GET", path, null)

    private fun call(method: String, path: String, body: ByteArray?): HttpResult {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMillis
            conn.readTimeout = readTimeoutMillis
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "lictor-android")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                // No streaming mode: with it the JVM drops the error body of 401 answers. The body is small.
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            val stream: InputStream? = if (status >= 400) conn.errorStream else conn.inputStream
            val text = if (stream == null) "" else stream.use { readLimited(it) }
            return HttpResult(status, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun readLimited(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > MAX_RESPONSE_BYTES) throw IOException("response too large")
            out.write(buf, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    internal companion object {
        const val MAX_RESPONSE_BYTES = 64 * 1024
        const val MAX_REQUEST_BYTES = 16 * 1024
    }
}
