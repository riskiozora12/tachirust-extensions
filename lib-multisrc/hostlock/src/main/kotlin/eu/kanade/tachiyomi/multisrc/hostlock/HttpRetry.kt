package eu.kanade.tachiyomi.multisrc.hostlock

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

/**
 * Shared bounded retry for transient HTTP failures (28 Dec 2026,
 * audit EXT-B1-004): a single 500/503 from a flaky source used to fail
 * the whole screen even though an immediate retry usually worked
 * (MirrorKomik lesson). Deliberately conservative:
 *
 *  - only GET/HEAD are replayed; POST (search forms, AJAX) runs once,
 *    so nothing is ever submitted twice;
 *  - only 429/500/502/503/504 retry, at most [maxAttempts] total;
 *  - Retry-After is honoured: if the server asks to wait longer than
 *    [MAX_RETRY_AFTER_MS] we fail at once instead of hammering early
 *    or freezing the reader;
 *  - otherwise exponential backoff 1s, 2s with small jitter;
 *  - network IOExceptions are NOT retried here (offline is offline;
 *    the host already surfaces it), and cancellation cancels the call.
 *
 * Success returns the open [Response] (caller closes it, same contract
 * as extensions-lib awaitSuccess). Final failure throws [IOException]
 * carrying the HTTP code and URL.
 */
suspend fun Call.awaitSuccessRetry(maxAttempts: Int = 3): Response {
    val method = request().method
    val retryableMethod = method == "GET" || method == "HEAD"
    var attempt = 0
    while (true) {
        attempt++
        val response = (if (attempt == 1) this else clone()).awaitResponse()
        if (response.isSuccessful) return response
        val code = response.code
        val url = response.request.url
        val retryAfterMs = parseRetryAfterMs(response.header("Retry-After"))
        // Audit G-01: challenge detection only ran on HTTP 200, so a
        // 403/503 Cloudflare page surfaced as a generic HTTP error and
        // the user was never told to open WebView. Peek the body of a
        // final failure for challenge markers.
        val challenge = code in setOf(403, 503) && runCatching {
            val head = response.peekBody(32_768).string().lowercase(Locale.ROOT)
            "just a moment" in head || "cf-challenge" in head ||
                "attention required" in head || "challenge-platform" in head
        }.getOrDefault(false)
        response.close()
        val canRetry = retryableMethod &&
            code in RETRYABLE_CODES &&
            attempt < maxAttempts &&
            (retryAfterMs == null || retryAfterMs <= MAX_RETRY_AFTER_MS)
        if (!canRetry) {
            if (challenge) {
                throw IOException("Cloudflare challenge — HTTP $code — $url")
            }
            throw IOException("HTTP $code — $url")
        }
        delay(retryAfterMs ?: (1_000L shl (attempt - 1)) + Random.nextLong(0, 250))
    }
}

private val RETRYABLE_CODES = setOf(429, 500, 502, 503, 504)
private const val MAX_RETRY_AFTER_MS = 15_000L

/** Retry-After as delta-seconds or HTTP-date; null when absent/garbled. */
internal fun parseRetryAfterMs(value: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    raw.toLongOrNull()?.let { return (it * 1_000L).coerceAtLeast(0L) }
    return try {
        val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        val at = format.parse(raw)?.time ?: return null
        (at - nowMs).coerceAtLeast(0L)
    } catch (e: Exception) {
        null
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}
