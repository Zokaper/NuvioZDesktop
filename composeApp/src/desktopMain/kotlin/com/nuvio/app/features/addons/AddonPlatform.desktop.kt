package com.nuvio.app.features.addons

import com.nuvio.app.core.build.appUserAgent
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.network.DesktopIPv4FirstDns
import com.nuvio.app.core.network.InternetAnswers
import com.nuvio.app.core.network.ThroughputWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.network_empty_response_body
import nuvio.composeapp.generated.resources.network_request_failed_http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.jetbrains.compose.resources.getString
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

internal actual object AddonStorage {
    private val store = DesktopStorage.store("nuvio_addons")
    private val json = Json { ignoreUnknownKeys = true }

    actual fun loadInstalledAddonUrls(profileId: Int): List<String> =
        store.getString("installed_addon_urls_$profileId")
            ?.let { payload -> runCatching { json.decodeFromString<List<String>>(payload) }.getOrNull() }
            ?: emptyList()

    actual fun saveInstalledAddonUrls(profileId: Int, urls: List<String>) {
        store.putString("installed_addon_urls_$profileId", json.encodeToString(urls))
    }

    actual fun loadAddonEnabledStates(profileId: Int): Map<String, Boolean> =
        store.getString("addon_enabled_states_$profileId")
            ?.let { payload -> runCatching { json.decodeFromString<Map<String, Boolean>>(payload) }.getOrNull() }
            ?: emptyMap()

    actual fun saveAddonEnabledStates(profileId: Int, states: Map<String, Boolean>) {
        store.putString("addon_enabled_states_$profileId", json.encodeToString(states))
    }
}

internal val desktopHttpClient = OkHttpClient.Builder()
    .dns(DesktopIPv4FirstDns())
    .connectTimeout(60, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(true)
    .addInterceptor { chain ->
        val request = chain.request()
        if (request.header("User-Agent") == null) {
            chain.proceed(request.newBuilder().header("User-Agent", appUserAgent).build())
        } else {
            chain.proceed(request)
        }
    }
    // Z: anything that answers from the internet is proof that it is there (OfflineNotice).
    .addNetworkInterceptor { chain -> chain.proceed(chain.request()).also { InternetAnswers.heardFrom(chain.request().url.host) } }
    .build()

private const val truncationSuffix = "\n...[truncated]"

actual suspend fun httpGetText(url: String): String =
    executeTextRequest(
        method = "GET",
        url = url,
        headers = mapOf("Accept" to "application/json"),
    )

actual suspend fun httpPostJson(url: String, body: String): String =
    executeTextRequest(
        method = "POST",
        url = url,
        headers = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ),
        body = body,
    )

actual suspend fun httpGetTextWithHeaders(
    url: String,
    headers: Map<String, String>,
): String =
    executeTextRequest(
        method = "GET",
        url = url,
        headers = mapOf("Accept" to "application/json") + headers,
    )

actual suspend fun httpPostJsonWithHeaders(
    url: String,
    body: String,
    headers: Map<String, String>,
): String =
    executeTextRequest(
        method = "POST",
        url = url,
        headers = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ) + headers,
        body = body,
    )

actual suspend fun httpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    followRedirects: Boolean,
    maxResponseBodyBytes: Int,
    bodyBytes: ByteArray?,
): RawHttpResponse = withContext(Dispatchers.IO) {
    val client = if (followRedirects) {
        desktopHttpClient
    } else {
        desktopHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    val request = buildDesktopRequest(method, url, headers, body, bodyBytes)

    client.newCall(request).execute().use { response ->
        RawHttpResponse(
            status = response.code,
            statusText = response.message,
            url = response.request.url.toString(),
            body = readResponseBodyLimited(response.body, maxResponseBodyBytes),
            headers = response.headers.toMultimap().mapValues { (_, values) ->
                values.joinToString(",")
            }.mapKeys { (name, _) ->
                name.lowercase()
            },
        )
    }
}

private suspend fun executeTextRequest(
    method: String,
    url: String,
    headers: Map<String, String> = emptyMap(),
    body: String = "",
): String = withContext(Dispatchers.IO) {
    val request = buildDesktopRequest(method, url, headers, body)
    desktopHttpClient.newCall(request).execute().use { response ->
        val payload = readResponseBody(response.body)
        if (!response.isSuccessful) {
            error(runBlocking { getString(Res.string.network_request_failed_http, response.code) })
        }
        if (payload.isBlank()) {
            throw IllegalStateException(runBlocking { getString(Res.string.network_empty_response_body) })
        }
        payload
    }
}

private fun buildDesktopRequest(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    bodyBytes: ByteArray? = null,
): Request {
    val normalizedMethod = method.trim().uppercase().ifBlank { "GET" }
    val sanitizedHeaders = headers.withoutAcceptEncoding()
    val builder = Request.Builder().url(url.encodeUnsafeHttpUrlCharacters())
    sanitizedHeaders.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank()) {
            builder.header(key, value)
        }
    }

    return if (requestAllowsBody(normalizedMethod)) {
        val contentType = sanitizedHeaders.getHeaderIgnoreCase("Content-Type")
            ?: if (normalizedMethod == "POST") "application/x-www-form-urlencoded" else "application/json"
        builder.method(
            normalizedMethod,
            (bodyBytes ?: body.toByteArray(Charsets.UTF_8)).toRequestBody(contentType.toMediaType()),
        )
    } else {
        builder.method(normalizedMethod, null)
    }.build()
}

private fun requestAllowsBody(method: String): Boolean =
    when (method.uppercase()) {
        "POST", "PUT", "PATCH", "DELETE" -> true
        else -> false
    }

private fun Map<String, String>.withoutAcceptEncoding(): Map<String, String> =
    entries
        .filterNot { (key, _) -> key.equals("Accept-Encoding", ignoreCase = true) }
        .associate { (key, value) -> key to value }

private fun Map<String, String>.getHeaderIgnoreCase(name: String): String? =
    entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value

private data class LimitedReadResult(
    val bytes: ByteArray,
    val truncated: Boolean,
)

private fun readAtMostBytes(stream: InputStream, maxBytes: Int): LimitedReadResult {
    val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
    val buffer = ByteArray(8 * 1024)
    var remaining = maxBytes
    var truncated = false

    while (remaining > 0) {
        val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
        if (read <= 0) break
        out.write(buffer, 0, read)
        remaining -= read
    }

    if (remaining == 0) {
        truncated = stream.read() != -1
    }

    return LimitedReadResult(out.toByteArray(), truncated)
}

private fun readResponseBodyLimited(body: ResponseBody?, maxBytes: Int): String {
    if (body == null) return ""
    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val readResult = body.byteStream().use { stream ->
        readAtMostBytes(stream, maxBytes.coerceAtLeast(0))
    }
    val decoded = runCatching {
        String(readResult.bytes, charset)
    }.getOrElse {
        String(readResult.bytes, Charsets.UTF_8)
    }
    return if (readResult.truncated) decoded + truncationSuffix else decoded
}

private fun readResponseBody(body: ResponseBody?): String {
    if (body == null) return ""
    val bytes = body.bytes()
    return runCatching {
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        String(bytes, charset)
    }.getOrElse {
        String(bytes, Charsets.UTF_8)
    }
}

actual suspend fun httpMeasureThroughput(
    url: String,
    headers: Map<String, String>,
    maxBytes: Long,
    maxMillis: Long,
    stopAboveMbps: Double?,
): ThroughputSample = withContext(Dispatchers.IO) {
    val builder = Request.Builder().url(url)
    headers.withoutAcceptEncoding().forEach { (key, value) ->
        builder.header(key, value)
    }
    // Both deliberate, and both would silently ruin the number: a compressed body times
    // compressed bytes, and an open-ended GET would keep pulling a multi-gigabyte file long
    // after the measurement is over.
    builder.header("Accept-Encoding", "identity")
    if (maxBytes > 0L) builder.header("Range", "bytes=0-${maxBytes - 1}")

    // Before the call, not after it: `execute` already blocks until the response headers are
    // in, so a clock started inside the body reader would report a time-to-first-byte of
    // nearly zero for a host that took two seconds to answer.
    val startNs = System.nanoTime()
    desktopHttpClient.newCall(builder.get().build()).execute().use { response ->
        if (response.code !in 200..299) {
            return@withContext ThroughputSample(response.code, bytes = 0L, transferMs = 0L, ttfbMs = 0L)
        }
        measureBodyThroughput(
            body = response.body,
            status = response.code,
            startNs = startNs,
            maxBytes = maxBytes,
            maxMillis = maxMillis,
            stopAboveMbps = stopAboveMbps,
        )
    }
}

/**
 * Streams the body, counting bytes and timing them from the first one.
 *
 * Takes a nullable [ResponseBody] rather than dereferencing `response.body` at the call site:
 * OkHttp's accessor is non-null on one of these two source sets and nullable on the other, and
 * `response.body.byteStream()` compiles on Android while failing the desktop build outright.
 * Every other body reader in this file takes the nullable type for the same reason.
 */
private fun measureBodyThroughput(
    body: ResponseBody?,
    status: Int,
    startNs: Long,
    maxBytes: Long,
    maxMillis: Long,
    stopAboveMbps: Double?,
): ThroughputSample {
    val stream = body?.byteStream()
        ?: return ThroughputSample(status, bytes = 0L, transferMs = 0L, ttfbMs = 0L)
    val buffer = ByteArray(READ_CHUNK_BYTES)
    var firstByteNs = 0L
    var measuredBytes = 0L
    var lastNs = 0L
    val window = ThroughputWindow()
    stream.use {
        while (measuredBytes < maxBytes) {
            val read = it.read(buffer)
            if (read <= 0) break
            lastNs = System.nanoTime()
            if (firstByteNs == 0L) {
                // The chunk that starts the clock is not counted - its own transfer time is
                // exactly what has not been measured yet.
                firstByteNs = lastNs
                continue
            }
            measuredBytes += read
            val transferMs = (lastNs - firstByteNs) / 1_000_000L
            window.record(elapsedMs = transferMs, cumulativeBytes = measuredBytes)
            if (transferMs >= maxMillis) break
            // Judged on the windowed rate, not the cumulative mean. The mean carries TCP slow
            // start, so it lags the real rate and this exit fired late on a fast line - which is
            // the one case it exists to shorten - and on a slow line it could not fire at all.
            if (stopAboveMbps != null && (window.peakMbps ?: 0.0) > stopAboveMbps) break
        }
    }
    return ThroughputSample(
        status = status,
        bytes = measuredBytes,
        transferMs = if (firstByteNs == 0L) 0L else (lastNs - firstByteNs) / 1_000_000L,
        ttfbMs = if (firstByteNs == 0L) 0L else (firstByteNs - startNs) / 1_000_000L,
        peakWindowMbps = window.peakMbps,
        sustainedMbps = window.sustainedMbps,
    )
}

private const val READ_CHUNK_BYTES = 64 * 1024
